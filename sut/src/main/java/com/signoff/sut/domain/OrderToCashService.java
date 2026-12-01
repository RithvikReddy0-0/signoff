package com.signoff.sut.domain;

import com.signoff.sut.api.ApiException;
import com.signoff.sut.config.BugToggles;
import com.signoff.sut.domain.Model.Customer;
import com.signoff.sut.domain.Model.Invoice;
import com.signoff.sut.domain.Model.Order;
import com.signoff.sut.domain.Model.OrderLine;
import com.signoff.sut.domain.Model.OrderStatus;
import com.signoff.sut.domain.Model.Refund;
import com.signoff.sut.domain.Model.Totals;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static com.signoff.sut.domain.Model.OrderStatus.CANCELLED;
import static com.signoff.sut.domain.Model.OrderStatus.CONFIRMED;
import static com.signoff.sut.domain.Model.OrderStatus.CREATED;
import static com.signoff.sut.domain.Model.OrderStatus.DELIVERED;
import static com.signoff.sut.domain.Model.OrderStatus.SHIPPED;

/**
 * All business rules of the order-to-cash flow. Data lives in memory: the SUT is
 * a stand-in, and keeping it storage-free makes every rule visible in this class.
 * Methods are synchronized because rules such as "credit limit" and "refund
 * ceiling" read-then-write shared state.
 */
@Service
public class OrderToCashService {

    /** Allowed status changes. Cancelling is only possible before the goods leave the warehouse. */
    private static final Map<OrderStatus, Set<OrderStatus>> TRANSITIONS = Map.of(
            CREATED, EnumSet.of(CONFIRMED, CANCELLED),
            CONFIRMED, EnumSet.of(SHIPPED, CANCELLED),
            SHIPPED, EnumSet.of(DELIVERED),
            DELIVERED, EnumSet.noneOf(OrderStatus.class),
            CANCELLED, EnumSet.noneOf(OrderStatus.class));

    private final BugToggles bugs;
    private final PricingService pricing;
    private final ReferenceData referenceData;
    private final Clock clock;

    private final AtomicLong ids = new AtomicLong(1000);
    private final Map<Long, Customer> customers = new ConcurrentHashMap<>();
    private final Map<Long, Order> orders = new ConcurrentHashMap<>();
    private final Map<Long, Invoice> invoices = new ConcurrentHashMap<>();
    private final Map<Long, Refund> refunds = new ConcurrentHashMap<>();
    private final Map<String, Long> idempotencyKeys = new ConcurrentHashMap<>();

    public OrderToCashService(BugToggles bugs, PricingService pricing, ReferenceData referenceData, Clock clock) {
        this.bugs = bugs;
        this.pricing = pricing;
        this.referenceData = referenceData;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- customers

    public synchronized Customer createCustomer(String name, String email, BigDecimal creditLimit) {
        if (name == null || name.isBlank()) {
            throw ApiException.badRequest("INVALID_NAME", "Customer name is required");
        }
        if (email == null || !email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw ApiException.badRequest("INVALID_EMAIL", "A valid email address is required");
        }
        if (creditLimit == null || creditLimit.signum() < 0) {
            throw ApiException.badRequest("INVALID_CREDIT_LIMIT", "Credit limit must be zero or more");
        }
        boolean duplicate = customers.values().stream().anyMatch(c -> c.email().equalsIgnoreCase(email));
        if (duplicate) {
            throw ApiException.conflict("DUPLICATE_EMAIL", "A customer with this email already exists");
        }
        Customer customer = new Customer(ids.incrementAndGet(), name.trim(), email.trim(), creditLimit.setScale(2));
        customers.put(customer.id(), customer);
        return customer;
    }

    public Customer customer(long id) {
        return Optional.ofNullable(customers.get(id)).orElseThrow(() -> ApiException.notFound("Customer"));
    }

    public List<Customer> customersByEmail(String email) {
        // B10: lookups only match when the capitalisation is identical.
        return customers.values().stream()
                .filter(c -> bugs.on("B10") ? c.email().equals(email) : c.email().equalsIgnoreCase(email))
                .sorted(Comparator.comparingLong(Customer::id))
                .toList();
    }

    // ---------------------------------------------------------------- orders

    public record LineRequest(String sku, Integer quantity) {
    }

    /** Result of placing an order: the order, and whether it was a replay of an earlier request. */
    public record Placed(Order order, boolean replayed) {
    }

    public synchronized Placed placeOrder(Long customerId, List<LineRequest> lineRequests,
                                          String discountCode, String idempotencyKey) {
        boolean honourKey = idempotencyKey != null && !idempotencyKey.isBlank() && !bugs.on("B04");
        if (honourKey && idempotencyKeys.containsKey(idempotencyKey)) {
            return new Placed(orders.get(idempotencyKeys.get(idempotencyKey)), true);
        }
        if (customerId == null) {
            throw ApiException.badRequest("INVALID_CUSTOMER", "customerId is required");
        }
        Customer customer = Optional.ofNullable(customers.get(customerId))
                .orElseThrow(() -> ApiException.unprocessable("UNKNOWN_CUSTOMER", "Customer does not exist"));
        if (lineRequests == null || lineRequests.isEmpty()) {
            throw ApiException.badRequest("NO_LINES", "An order needs at least one line");
        }

        List<OrderLine> lines = new ArrayList<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        for (LineRequest req : lineRequests) {
            int qty = req.quantity() == null ? 0 : req.quantity();
            // B06: only zero is rejected, so negative quantities slip through.
            boolean invalidQty = bugs.on("B06") ? qty == 0 : qty < 1;
            if (invalidQty) {
                throw ApiException.badRequest("INVALID_QUANTITY", "Quantity must be a positive whole number");
            }
            BigDecimal price = referenceData.price(req.sku())
                    .orElseThrow(() -> ApiException.unprocessable("UNKNOWN_SKU", "Unknown product " + req.sku()));
            BigDecimal lineTotal = price.multiply(BigDecimal.valueOf(qty));
            lines.add(new OrderLine(req.sku(), qty, price, lineTotal));
            subtotal = subtotal.add(lineTotal);
        }

        BigDecimal discount = BigDecimal.ZERO;
        if (discountCode != null && !discountCode.isBlank()) {
            discount = referenceData.discount(discountCode)
                    .orElseThrow(() -> ApiException.unprocessable("UNKNOWN_DISCOUNT_CODE",
                            "Discount code " + discountCode + " is not valid"));
        }
        Totals totals = pricing.price(subtotal, discount);

        BigDecimal exposure = orders.values().stream()
                .filter(o -> o.customerId == customer.id() && o.status != CANCELLED)
                .map(o -> o.totals.total())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal afterOrder = exposure.add(totals.total());
        // Correct rule: allowed up to and INCLUDING the limit. B02 makes "exactly at the limit" fail.
        boolean withinLimit = bugs.on("B02")
                ? afterOrder.compareTo(customer.creditLimit()) < 0
                : afterOrder.compareTo(customer.creditLimit()) <= 0;
        if (!withinLimit) {
            throw ApiException.unprocessable("CREDIT_LIMIT_EXCEEDED",
                    "Order total would exceed the customer's credit limit");
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Order order = new Order(ids.incrementAndGet(), customer.id(), lines,
                discount.signum() > 0 ? discountCode : null, totals, now);
        orders.put(order.id, order);
        if (honourKey) {
            idempotencyKeys.put(idempotencyKey, order.id);
        }
        return new Placed(order, false);
    }

    public Order order(long id) {
        return Optional.ofNullable(orders.get(id)).orElseThrow(() -> ApiException.notFound("Order"));
    }

    public record Page(List<Order> items, int page, int size, int totalItems) {
    }

    public Page orders(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.badRequest("INVALID_PAGE", "page must be >= 0 and size between 1 and 100");
        }
        List<Order> all = orders.values().stream().sorted(Comparator.comparingLong(o -> o.id)).toList();
        int from = Math.min(page * size, all.size());
        int to = Math.min(from + size, all.size());
        List<Order> items = new ArrayList<>(all.subList(from, to));
        if (bugs.on("B07") && !items.isEmpty()) {
            // B07: an off-by-one in the page window loses the last order of every page.
            items.remove(items.size() - 1);
        }
        return new Page(items, page, size, all.size());
    }

    public synchronized Order changeStatus(long orderId, String target) {
        Order order = order(orderId);
        OrderStatus next;
        try {
            next = OrderStatus.valueOf(target == null ? "" : target.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("INVALID_STATUS", "Unknown status " + target);
        }
        boolean allowed = TRANSITIONS.get(order.status).contains(next)
                // B05: a shipped order can still be cancelled.
                || (bugs.on("B05") && order.status == SHIPPED && next == CANCELLED);
        if (!allowed) {
            throw ApiException.conflict("INVALID_TRANSITION",
                    "Cannot move order from " + order.status + " to " + next);
        }
        order.status = next;
        return order;
    }

    // ---------------------------------------------------------------- invoices and refunds

    public synchronized Invoice invoice(long orderId) {
        Order order = order(orderId);
        if (order.status == CANCELLED) {
            throw ApiException.conflict("ORDER_CANCELLED", "A cancelled order cannot be invoiced");
        }
        boolean alreadyInvoiced = invoices.values().stream().anyMatch(i -> i.orderId == orderId);
        if (alreadyInvoiced) {
            throw ApiException.conflict("ALREADY_INVOICED", "This order already has an invoice");
        }
        // Totals are recalculated at invoicing time with the same rule as the order.
        Totals totals = pricing.price(order.totals.subtotal(), order.totals.discount());
        Invoice invoice = new Invoice(ids.incrementAndGet(), orderId, totals,
                clock.instant().truncatedTo(ChronoUnit.SECONDS));
        invoices.put(invoice.id, invoice);
        return invoice;
    }

    public Invoice invoiceById(long id) {
        return Optional.ofNullable(invoices.get(id)).orElseThrow(() -> ApiException.notFound("Invoice"));
    }

    public synchronized Refund refund(long invoiceId, BigDecimal amount) {
        Invoice invoice = invoiceById(invoiceId);
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2) {
            throw ApiException.badRequest("INVALID_AMOUNT", "Refund amount must be positive with at most 2 decimals");
        }
        BigDecimal newTotal = invoice.refundedTotal.add(amount);
        // B11: the ceiling check is missing, so refunds can add up to more than was invoiced.
        if (!bugs.on("B11") && newTotal.compareTo(invoice.totals.total()) > 0) {
            throw ApiException.unprocessable("REFUND_EXCEEDS_INVOICE",
                    "Total refunds cannot exceed the invoice total");
        }
        invoice.refundedTotal = newTotal.setScale(2);
        Refund refund = new Refund(ids.incrementAndGet(), invoiceId, amount.setScale(2));
        refunds.put(refund.id(), refund);
        return refund;
    }

    // ---------------------------------------------------------------- admin support

    public synchronized void reset() {
        customers.clear();
        orders.clear();
        invoices.clear();
        refunds.clear();
        idempotencyKeys.clear();
    }

    public List<Customer> allCustomers() {
        return customers.values().stream().sorted(Comparator.comparingLong(Customer::id)).toList();
    }

    public List<Order> allOrders() {
        return orders.values().stream().sorted(Comparator.comparingLong(o -> o.id)).toList();
    }

    public List<Invoice> allInvoices() {
        return invoices.values().stream().sorted(Comparator.comparingLong(i -> i.id)).toList();
    }

    public List<Refund> allRefunds() {
        return refunds.values().stream().sorted(Comparator.comparingLong(Refund::id)).toList();
    }
}
