package com.signoff.sut.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** The order-to-cash data model, kept in one file because it is small. */
public final class Model {

    private Model() {
    }

    public static final String CURRENCY = "USD";

    public enum OrderStatus { CREATED, CONFIRMED, SHIPPED, DELIVERED, CANCELLED }

    public record Customer(long id, String name, String email, BigDecimal creditLimit) {
    }

    public record OrderLine(String sku, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {
    }

    /** Totals of an order or invoice. Discount is a fixed amount off. */
    public record Totals(BigDecimal subtotal, BigDecimal discount, BigDecimal tax, BigDecimal total) {
    }

    /** Mutable only in its status; everything else is fixed when the order is captured. */
    public static final class Order {
        public final long id;
        public final long customerId;
        public final List<OrderLine> lines;
        public final String discountCode;
        public final Totals totals;
        public final Instant createdAt;
        public volatile OrderStatus status = OrderStatus.CREATED;

        public Order(long id, long customerId, List<OrderLine> lines, String discountCode,
                     Totals totals, Instant createdAt) {
            this.id = id;
            this.customerId = customerId;
            this.lines = List.copyOf(lines);
            this.discountCode = discountCode;
            this.totals = totals;
            this.createdAt = createdAt;
        }
    }

    public static final class Invoice {
        public final long id;
        public final long orderId;
        public final Totals totals;
        public final Instant issuedAt;
        public BigDecimal refundedTotal = BigDecimal.ZERO.setScale(2);

        public Invoice(long id, long orderId, Totals totals, Instant issuedAt) {
            this.id = id;
            this.orderId = orderId;
            this.totals = totals;
            this.issuedAt = issuedAt;
        }
    }

    public record Refund(long id, long invoiceId, BigDecimal amount) {
    }
}
