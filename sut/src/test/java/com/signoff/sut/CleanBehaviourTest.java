package com.signoff.sut;

import com.fasterxml.jackson.databind.JsonNode;
import com.signoff.sut.config.FaultInjector;
import com.signoff.sut.config.FaultInjector.Fault;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** The clean SUT (no bugs, no faults) does what the requirements say. */
class CleanBehaviourTest extends SutTestSupport {

    @Test
    void requestsWithoutTokenAreRejected() throws Exception {
        assertThat(mvc.perform(get("/orders")).andReturn().getResponse().getStatus()).isEqualTo(401);
        token = "not-a-real-token";
        assertThat(getJson("/orders").getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void wrongCredentialsGetNoToken() throws Exception {
        assertThat(tokenFor("uat-client", "wrong")).isEmpty();
    }

    @Test
    void customerLifecycle() throws Exception {
        MvcResult created = postJson("/customers", Map.of("name", "Acme", "email", "a@acme.test", "creditLimit", "500"));
        assertThat(created.getResponse().getStatus()).isEqualTo(201);
        long id = body(created).path("id").asLong();
        assertThat(getJson("/customers/" + id).getResponse().getStatus()).isEqualTo(200);
        assertThat(getJson("/customers/999999").getResponse().getStatus()).isEqualTo(404);
        assertThat(postJson("/customers", Map.of("name", "Dup", "email", "A@ACME.test", "creditLimit", "1"))
                .getResponse().getStatus()).isEqualTo(409);
        assertThat(postJson("/customers", Map.of("name", "Bad", "email", "nope", "creditLimit", "1"))
                .getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void orderIsCapturedWithCorrectTotals() throws Exception {
        long c = createCustomer("o@acme.test", "1000");
        MvcResult r = placeOrder(c, "WIDGET-B", 2, null);
        assertThat(r.getResponse().getStatus()).isEqualTo(201);
        JsonNode order = body(r);
        assertThat(order.path("status").asText()).isEqualTo("CREATED");
        assertThat(order.path("subtotal").decimalValue()).isEqualByComparingTo("25.00");
        assertThat(order.path("tax").decimalValue()).isEqualByComparingTo("4.50");
        assertThat(order.path("total").decimalValue()).isEqualByComparingTo("29.50");
        assertThat(order.path("currency").asText()).isEqualTo("USD");
    }

    @Test
    void creditLimitIsEnforced() throws Exception {
        long c = createCustomer("credit@acme.test", "29.49");
        MvcResult r = placeOrder(c, "WIDGET-A", 1, null);
        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(body(r).path("error").asText()).isEqualTo("CREDIT_LIMIT_EXCEEDED");
    }

    @Test
    void invalidOrdersAreRejected() throws Exception {
        long c = createCustomer("inv@acme.test", "1000");
        assertThat(placeOrder(c, "WIDGET-A", 0, null).getResponse().getStatus()).isEqualTo(400);
        assertThat(placeOrder(c, "NO-SUCH-SKU", 1, null).getResponse().getStatus()).isEqualTo(422);
        assertThat(placeOrder(c, "WIDGET-A", 1, "BOGUS").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void statusMachine() throws Exception {
        long c = createCustomer("sm@acme.test", "1000");
        long order = newOrderId(c);
        assertThat(moveTo(order, "SHIPPED")).isEqualTo(409);
        assertThat(moveTo(order, "CONFIRMED")).isEqualTo(200);
        assertThat(moveTo(order, "SHIPPED")).isEqualTo(200);
        assertThat(moveTo(order, "DELIVERED")).isEqualTo(200);
        assertThat(moveTo(order, "CANCELLED")).isEqualTo(409);

        long other = newOrderId(c);
        assertThat(moveTo(other, "CANCELLED")).isEqualTo(200);
        assertThat(postJson("/orders/" + other + "/invoice", null).getResponse().getStatus()).isEqualTo(409);
    }

    @Test
    void invoiceOnlyOnceAndPartialRefunds() throws Exception {
        long c = createCustomer("refund@acme.test", "1000");
        long order = newOrderId(c);
        long invoice = body(postJson("/orders/" + order + "/invoice", null)).path("id").asLong();
        assertThat(postJson("/orders/" + order + "/invoice", null).getResponse().getStatus()).isEqualTo(409);
        JsonNode refund = body(postJson("/invoices/" + invoice + "/refunds", Map.of("amount", "29.50")));
        assertThat(refund.path("remaining").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(postJson("/invoices/" + invoice + "/refunds", Map.of("amount", "0.01")).getResponse().getStatus())
                .isEqualTo(422);
    }

    @Test
    void stateEndpointFiltersRecords() throws Exception {
        long c = createCustomer("state@acme.test", "1000");
        newOrderId(c);
        JsonNode state = body(mvc.perform(get("/__admin/state/orders").param("customerId", String.valueOf(c)))
                .andReturn());
        assertThat(state.path("count").asInt()).isEqualTo(1);
    }

    // ---- faults: environment problems, separate from bugs

    @Test
    void http503FaultReturnsServiceUnavailable() throws Exception {
        faults.set(Map.of(Fault.HTTP_503, 1.0));
        assertThat(getJson("/orders").getResponse().getStatus()).isEqualTo(503);
    }

    @Test
    void tokenExpiryFaultIssuesStaleTokens() throws Exception {
        faults.set(Map.of(Fault.TOKEN_EXPIRY, 1.0));
        token = tokenFor("uat-client", "uat-secret");
        MvcResult r = getJson("/orders");
        assertThat(r.getResponse().getStatus()).isEqualTo(401);
        assertThat(body(r).path("error").asText()).isEqualTo("TOKEN_EXPIRED");
    }

    @Test
    void missingSeedFaultRemovesDiscountCodes() throws Exception {
        faults.set(Map.of(Fault.MISSING_SEED, 1.0));
        referenceData.reseed();
        long c = createCustomer("seed@acme.test", "1000");
        assertThat(placeOrder(c, "WIDGET-A", 1, "FLAT10").getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void faultConfigurationIsParsed() {
        assertThat(FaultInjector.parse("LATENCY:0.25, HTTP_503")).containsEntry(Fault.LATENCY, 0.25)
                .containsEntry(Fault.HTTP_503, 1.0);
        assertThatThrownBy(() -> faults.set(Map.of(Fault.LATENCY, 2.0))).isInstanceOf(IllegalArgumentException.class);
    }
}
