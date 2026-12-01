package com.signoff.sut.api;

import com.signoff.sut.config.BugToggles;
import com.signoff.sut.domain.Model.Invoice;
import com.signoff.sut.domain.Model.Order;
import com.signoff.sut.domain.Model.Refund;
import com.signoff.sut.domain.OrderToCashService;
import com.signoff.sut.domain.OrderToCashService.LineRequest;
import com.signoff.sut.domain.OrderToCashService.Page;
import com.signoff.sut.domain.OrderToCashService.Placed;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** HTTP layer only: parse the request, call the service, shape the response. */
@RestController
public class OrderToCashController {

    private final OrderToCashService service;
    private final Views views;
    private final BugToggles bugs;

    public OrderToCashController(OrderToCashService service, Views views, BugToggles bugs) {
        this.service = service;
        this.views = views;
        this.bugs = bugs;
    }

    public record CustomerRequest(String name, String email, BigDecimal creditLimit) {
    }

    public record OrderRequest(Long customerId, List<LineRequest> lines, String discountCode) {
    }

    public record StatusRequest(String status) {
    }

    public record RefundRequest(BigDecimal amount) {
    }

    @PostMapping("/customers")
    public ResponseEntity<Map<String, Object>> createCustomer(@RequestBody CustomerRequest req) {
        var customer = service.createCustomer(req.name(), req.email(), req.creditLimit());
        return ResponseEntity.created(URI.create("/customers/" + customer.id())).body(views.customer(customer));
    }

    @GetMapping("/customers/{id}")
    public Map<String, Object> customer(@PathVariable long id) {
        return views.customer(service.customer(id));
    }

    @GetMapping("/customers")
    public List<Map<String, Object>> customersByEmail(@RequestParam String email) {
        return service.customersByEmail(email).stream().map(views::customer).toList();
    }

    @PostMapping("/orders")
    public ResponseEntity<Map<String, Object>> placeOrder(
            @RequestBody OrderRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        Placed placed = service.placeOrder(req.customerId(), req.lines(), req.discountCode(), idempotencyKey);
        // B08: the API reports 200 OK instead of 201 Created for a new order.
        HttpStatus status = bugs.on("B08") ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .location(URI.create("/orders/" + placed.order().id))
                .header("Idempotent-Replayed", String.valueOf(placed.replayed()))
                .body(views.order(placed.order()));
    }

    @GetMapping("/orders/{id}")
    public Map<String, Object> order(@PathVariable long id) {
        return views.orderDetail(service.order(id));
    }

    @GetMapping("/orders")
    public Map<String, Object> orders(@RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "20") int size) {
        Page result = service.orders(page, size);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", views.orders(result.items()));
        body.put("page", result.page());
        body.put("size", result.size());
        body.put("totalItems", result.totalItems());
        return body;
    }

    @PostMapping("/orders/{id}/status")
    public Map<String, Object> changeStatus(@PathVariable long id, @RequestBody StatusRequest req) {
        Order order = service.changeStatus(id, req.status());
        return views.orderDetail(order);
    }

    @PostMapping("/orders/{id}/invoice")
    public ResponseEntity<Map<String, Object>> invoice(@PathVariable long id) {
        Invoice invoice = service.invoice(id);
        return ResponseEntity.created(URI.create("/invoices/" + invoice.id)).body(views.invoice(invoice));
    }

    @GetMapping("/invoices/{id}")
    public Map<String, Object> invoiceById(@PathVariable long id) {
        return views.invoice(service.invoiceById(id));
    }

    @PostMapping("/invoices/{id}/refunds")
    public ResponseEntity<Map<String, Object>> refund(@PathVariable long id, @RequestBody RefundRequest req) {
        Refund refund = service.refund(id, req.amount());
        return ResponseEntity.status(HttpStatus.CREATED).body(views.refund(refund, service.invoiceById(id)));
    }
}
