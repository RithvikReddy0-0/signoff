package com.signoff.sut;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.sut.config.BugToggles;
import com.signoff.sut.config.FaultInjector;
import com.signoff.sut.domain.OrderToCashService;
import com.signoff.sut.domain.ReferenceData;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Shared helpers: every test starts from an empty store with no bugs and no faults. */
@SpringBootTest
@AutoConfigureMockMvc
abstract class SutTestSupport {

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected ObjectMapper json;
    @Autowired
    protected BugToggles bugs;
    @Autowired
    protected FaultInjector faults;
    @Autowired
    protected ReferenceData referenceData;
    @Autowired
    protected OrderToCashService service;

    protected String token;

    @BeforeEach
    void cleanState() throws Exception {
        bugs.set(List.of());
        faults.set(Map.of());
        referenceData.reseed();
        service.reset();
        token = tokenFor("uat-client", "uat-secret");
    }

    protected String tokenFor(String id, String secret) throws Exception {
        MvcResult r = mvc.perform(post("/auth/token").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("clientId", id, "clientSecret", secret)))).andReturn();
        return json.readTree(r.getResponse().getContentAsString()).path("access_token").asText();
    }

    protected MvcResult call(MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header("Authorization", "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        }
        return mvc.perform(req).andReturn();
    }

    protected MvcResult postJson(String path, Object body) throws Exception {
        return call(post(path), body);
    }

    protected MvcResult getJson(String path) throws Exception {
        return call(get(path), null);
    }

    protected JsonNode body(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString());
    }

    protected long createCustomer(String email, String creditLimit) throws Exception {
        MvcResult r = postJson("/customers", Map.of("name", "Test Co", "email", email, "creditLimit", creditLimit));
        return body(r).path("id").asLong();
    }

    protected MvcResult placeOrder(long customerId, String sku, int qty, String discountCode) throws Exception {
        Map<String, Object> order = new java.util.HashMap<>();
        order.put("customerId", customerId);
        order.put("lines", List.of(Map.of("sku", sku, "quantity", qty)));
        if (discountCode != null) {
            order.put("discountCode", discountCode);
        }
        return postJson("/orders", order);
    }

    protected long newOrderId(long customerId) throws Exception {
        return body(placeOrder(customerId, "WIDGET-A", 1, null)).path("id").asLong();
    }

    protected int moveTo(long orderId, String status) throws Exception {
        return postJson("/orders/" + orderId + "/status", Map.of("status", status)).getResponse().getStatus();
    }
}
