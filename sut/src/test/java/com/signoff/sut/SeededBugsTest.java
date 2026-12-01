package com.signoff.sut;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * One test per seeded bug. Each test first proves the clean SUT follows the
 * requirement, then switches on only that bug and proves the behaviour changes.
 */
class SeededBugsTest extends SutTestSupport {

    private BigDecimal decimal(JsonNode node, String field) {
        return new BigDecimal(node.path(field).asText());
    }

    @Test
    void b01_discountIsAppliedBeforeTax() throws Exception {
        long c = createCustomer("b01@acme.test", "1000");
        // 4 x 25.00 = 100.00, minus 10.00 = 90.00, plus 18% = 106.20
        JsonNode clean = body(placeOrder(c, "WIDGET-A", 4, "FLAT10"));
        assertThat(decimal(clean, "total")).isEqualByComparingTo("106.20");

        bugs.set(List.of("B01"));
        JsonNode buggy = body(placeOrder(c, "WIDGET-A", 4, "FLAT10"));
        assertThat(decimal(buggy, "total")).isEqualByComparingTo("108.00");
    }

    @Test
    void b02_orderExactlyAtCreditLimitIsAccepted() throws Exception {
        // 1 x 25.00 + 18% = 29.50, exactly the limit
        long c = createCustomer("b02@acme.test", "29.50");
        assertThat(placeOrder(c, "WIDGET-A", 1, null).getResponse().getStatus()).isEqualTo(201);

        long c2 = createCustomer("b02b@acme.test", "29.50");
        bugs.set(List.of("B02"));
        assertThat(placeOrder(c2, "WIDGET-A", 1, null).getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void b03_taxRoundsHalfUp() throws Exception {
        long c = createCustomer("b03@acme.test", "1000");
        // 3.75 x 18% = 0.675 -> HALF_UP 0.68, HALF_DOWN 0.67
        long orderId = body(placeOrder(c, "CABLE-1", 1, null)).path("id").asLong();
        JsonNode cleanInvoice = body(postJson("/orders/" + orderId + "/invoice", null));
        assertThat(decimal(cleanInvoice, "tax")).isEqualByComparingTo("0.68");
        assertThat(decimal(cleanInvoice, "total")).isEqualByComparingTo("4.43");

        bugs.set(List.of("B03"));
        long buggyOrder = body(placeOrder(c, "CABLE-1", 1, null)).path("id").asLong();
        JsonNode buggyInvoice = body(postJson("/orders/" + buggyOrder + "/invoice", null));
        assertThat(decimal(buggyInvoice, "tax")).isEqualByComparingTo("0.67");
    }

    @Test
    void b04_idempotencyKeyPreventsDuplicates() throws Exception {
        long c = createCustomer("b04@acme.test", "1000");
        Map<String, Object> order = Map.of("customerId", c, "lines", List.of(Map.of("sku", "WIDGET-B", "quantity", 1)));
        long first = body(call(post("/orders").header("Idempotency-Key", "key-1"), order)).path("id").asLong();
        long second = body(call(post("/orders").header("Idempotency-Key", "key-1"), order)).path("id").asLong();
        assertThat(second).isEqualTo(first);
        assertThat(service.allOrders()).hasSize(1);

        bugs.set(List.of("B04"));
        call(post("/orders").header("Idempotency-Key", "key-2"), order);
        call(post("/orders").header("Idempotency-Key", "key-2"), order);
        assertThat(service.allOrders()).hasSize(3);
    }

    @Test
    void b05_shippedOrderCannotBeCancelled() throws Exception {
        long c = createCustomer("b05@acme.test", "1000");
        long order = newOrderId(c);
        assertThat(moveTo(order, "CONFIRMED")).isEqualTo(200);
        assertThat(moveTo(order, "SHIPPED")).isEqualTo(200);
        assertThat(moveTo(order, "CANCELLED")).isEqualTo(409);

        bugs.set(List.of("B05"));
        assertThat(moveTo(order, "CANCELLED")).isEqualTo(200);
    }

    @Test
    void b06_negativeQuantityIsRejected() throws Exception {
        long c = createCustomer("b06@acme.test", "1000");
        assertThat(placeOrder(c, "WIDGET-A", -2, null).getResponse().getStatus()).isEqualTo(400);

        bugs.set(List.of("B06"));
        assertThat(placeOrder(c, "WIDGET-A", -2, null).getResponse().getStatus()).isEqualTo(201);
    }

    @Test
    void b07_paginationReturnsEveryOrder() throws Exception {
        long c = createCustomer("b07@acme.test", "100000");
        for (int i = 0; i < 5; i++) {
            newOrderId(c);
        }
        JsonNode page0 = body(getJson("/orders?page=0&size=2"));
        assertThat(page0.path("items")).hasSize(2);
        assertThat(page0.path("totalItems").asInt()).isEqualTo(5);

        bugs.set(List.of("B07"));
        assertThat(body(getJson("/orders?page=0&size=2")).path("items")).hasSize(1);
    }

    @Test
    void b08_newOrderReturns201() throws Exception {
        long c = createCustomer("b08@acme.test", "1000");
        assertThat(placeOrder(c, "WIDGET-B", 1, null).getResponse().getStatus()).isEqualTo(201);

        bugs.set(List.of("B08"));
        assertThat(placeOrder(c, "WIDGET-B", 1, null).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void b09_orderDetailsIncludeCurrency() throws Exception {
        long c = createCustomer("b09@acme.test", "1000");
        long order = newOrderId(c);
        assertThat(body(getJson("/orders/" + order)).path("currency").asText()).isEqualTo("USD");

        bugs.set(List.of("B09"));
        assertThat(body(getJson("/orders/" + order)).has("currency")).isFalse();
    }

    @Test
    void b10_emailLookupIgnoresCase() throws Exception {
        createCustomer("Jane.Doe@Acme.test", "1000");
        assertThat(body(getJson("/customers?email=jane.doe@acme.test"))).hasSize(1);

        bugs.set(List.of("B10"));
        assertThat(body(getJson("/customers?email=jane.doe@acme.test"))).isEmpty();
    }

    @Test
    void b11_refundsCannotExceedInvoiceTotal() throws Exception {
        long c = createCustomer("b11@acme.test", "1000");
        long order = newOrderId(c);
        long invoice = body(postJson("/orders/" + order + "/invoice", null)).path("id").asLong();
        // invoice total is 29.50
        assertThat(postJson("/invoices/" + invoice + "/refunds", Map.of("amount", "20.00")).getResponse().getStatus())
                .isEqualTo(201);
        assertThat(postJson("/invoices/" + invoice + "/refunds", Map.of("amount", "10.00")).getResponse().getStatus())
                .isEqualTo(422);

        bugs.set(List.of("B11"));
        assertThat(postJson("/invoices/" + invoice + "/refunds", Map.of("amount", "10.00")).getResponse().getStatus())
                .isEqualTo(201);
    }

    @Test
    void b12_timestampsAreUtc() throws Exception {
        long c = createCustomer("b12@acme.test", "1000");
        long order = newOrderId(c);
        assertThat(body(getJson("/orders/" + order)).path("createdAt").asText()).endsWith("Z");

        bugs.set(List.of("B12"));
        assertThat(body(getJson("/orders/" + order)).path("createdAt").asText()).endsWith("+05:30");
    }

    @Test
    void unknownBugIdIsRejected() throws Exception {
        MvcResult r = mvc.perform(post("/__admin/bugs").contentType("application/json")
                .content("{\"bugs\":[\"B99\"]}")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(400);
    }
}
