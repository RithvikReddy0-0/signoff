package com.signoff.sut.api;

import com.signoff.sut.config.BugToggles;
import com.signoff.sut.domain.Model;
import com.signoff.sut.domain.Model.Customer;
import com.signoff.sut.domain.Model.Invoice;
import com.signoff.sut.domain.Model.Order;
import com.signoff.sut.domain.Model.Refund;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns domain objects into JSON-ready maps. Building the maps by hand keeps the
 * response contract in one place, which is also where B09 and B12 live.
 */
@Component
public class Views {

    private final BugToggles bugs;
    private final ZoneId serverZone;

    public Views(BugToggles bugs, @Value("${sut.server-zone:Asia/Kolkata}") String serverZone) {
        this.bugs = bugs;
        this.serverZone = ZoneId.of(serverZone);
    }

    public Map<String, Object> customer(Customer c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.id());
        m.put("name", c.name());
        m.put("email", c.email());
        m.put("creditLimit", c.creditLimit());
        m.put("currency", Model.CURRENCY);
        return m;
    }

    public Map<String, Object> order(Order o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.id);
        m.put("customerId", o.customerId);
        m.put("status", o.status.name());
        m.put("lines", o.lines.stream().map(l -> {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("sku", l.sku());
            line.put("quantity", l.quantity());
            line.put("unitPrice", l.unitPrice());
            line.put("lineTotal", l.lineTotal());
            return line;
        }).toList());
        m.put("discountCode", o.discountCode);
        m.put("subtotal", o.totals.subtotal());
        m.put("discount", o.totals.discount());
        m.put("tax", o.totals.tax());
        m.put("total", o.totals.total());
        m.put("currency", Model.CURRENCY);
        m.put("createdAt", timestamp(o.createdAt));
        return m;
    }

    /** The single-order view; B09 drops the currency field here only. */
    public Map<String, Object> orderDetail(Order o) {
        Map<String, Object> m = order(o);
        if (bugs.on("B09")) {
            m.remove("currency");
        }
        return m;
    }

    public Map<String, Object> invoice(Invoice i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", i.id);
        m.put("orderId", i.orderId);
        m.put("subtotal", i.totals.subtotal());
        m.put("discount", i.totals.discount());
        m.put("tax", i.totals.tax());
        m.put("total", i.totals.total());
        m.put("refundedTotal", i.refundedTotal);
        m.put("currency", Model.CURRENCY);
        m.put("issuedAt", timestamp(i.issuedAt));
        return m;
    }

    public Map<String, Object> refund(Refund r, Invoice i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("invoiceId", r.invoiceId());
        m.put("amount", r.amount());
        m.put("refundedTotal", i.refundedTotal);
        m.put("remaining", i.totals.total().subtract(i.refundedTotal));
        return m;
    }

    public List<Map<String, Object>> orders(List<Order> orders) {
        return orders.stream().map(this::order).toList();
    }

    /** Correct: ISO-8601 in UTC ("...Z"). B12: the server's own time zone leaks out. */
    String timestamp(Instant instant) {
        if (bugs.on("B12")) {
            return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(instant.atZone(serverZone).toOffsetDateTime());
        }
        return DateTimeFormatter.ISO_INSTANT.format(instant);
    }
}
