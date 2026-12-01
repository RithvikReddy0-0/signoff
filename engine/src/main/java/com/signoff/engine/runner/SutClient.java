package com.signoff.engine.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;

/** HTTP access to the system under test, with the 5 second client timeout from the spec. */
@Component
public class SutClient {

    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** A response, or the reason there is none (timeout / connection error). */
    public record Response(int status, String body, long latencyMs, boolean timedOut, String error) {
        public boolean received() {
            return !timedOut && error == null;
        }
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final ObjectMapper json;
    private final String baseUrl;
    private final String clientId;
    private final String clientSecret;

    public SutClient(ObjectMapper json,
                     @Value("${signoff.sut.base-url}") String baseUrl,
                     @Value("${signoff.sut.client-id:uat-client}") String clientId,
                     @Value("${signoff.sut.client-secret:uat-secret}") String clientSecret) {
        this.json = json;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    public Response send(String method, String path, Map<String, String> headers, JsonNode body) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(TIMEOUT);
        headers.forEach(req::header);
        if (body != null && !body.isNull() && !body.isMissingNode()) {
            req.header("Content-Type", "application/json");
            req.method(method, HttpRequest.BodyPublishers.ofString(body.toString()));
        } else {
            req.method(method, HttpRequest.BodyPublishers.noBody());
        }
        long start = System.nanoTime();
        try {
            HttpResponse<String> res = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(res.statusCode(), res.body(), elapsed(start), false, null);
        } catch (HttpTimeoutException e) {
            return new Response(0, null, elapsed(start), true, "Timed out after " + TIMEOUT.toSeconds() + "s");
        } catch (IOException e) {
            return new Response(0, null, elapsed(start), false, "Connection error: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Response(0, null, elapsed(start), false, "Interrupted");
        }
    }

    /** Fetches a bearer token with the harness credentials. */
    public Response token() {
        JsonNode body = json.valueToTree(Map.of("clientId", clientId, "clientSecret", clientSecret));
        return send("POST", "/auth/token", Map.of(), body);
    }

    public String readToken(Response r) {
        try {
            return json.readTree(r.body()).path("access_token").asText(null);
        } catch (IOException e) {
            return null;
        }
    }

    // --- harness controls (the /__admin endpoints are never fault-injected)

    public void configure(Collection<String> bugs, Map<String, Double> faults) {
        admin("/__admin/reset", Map.of());
        admin("/__admin/bugs", Map.of("bugs", bugs));
        admin("/__admin/faults", Map.of("faults", faults));
    }

    public Response state(String entity, Map<String, String> filter) {
        String query = filter.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
        return send("GET", "/__admin/state/" + enc(entity) + (query.isEmpty() ? "" : "?" + query), Map.of(), null);
    }

    private void admin(String path, Object body) {
        Response r = send("POST", path, Map.of(), json.valueToTree(body));
        if (r.status() != 200) {
            throw new IllegalStateException("SUT admin call " + path + " failed: "
                    + (r.received() ? r.status() + " " + r.body() : r.error()));
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static long elapsed(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
