package com.signoff.engine.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/**
 * Calls the Python triage service. If it is down or answers nonsense, the
 * failure simply stays untriaged: the readiness package then treats it as a
 * DEFECT needing review, so an outage can never make a release look better.
 */
@Component
public class TriageClient {

    private static final Logger log = LoggerFactory.getLogger(TriageClient.class);

    public record Prediction(String predictedClass, double confidence, String modelVersion) {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final String baseUrl;

    public TriageClient(ObjectMapper json, @Value("${signoff.triage.url:}") String baseUrl) {
        this.json = json;
        this.baseUrl = baseUrl;
    }

    /** @param payload the failure detail plus outcome / retry info, as sent by RunService */
    public Optional<Prediction> classify(JsonNode payload) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return Optional.empty();
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/triage"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                log.warn("Triage service returned {}: {}", res.statusCode(), res.body());
                return Optional.empty();
            }
            JsonNode body = json.readTree(res.body());
            String cls = body.path("class").asText();
            if (!cls.matches("DEFECT|BAD_TEST|ENVIRONMENT")) {
                log.warn("Triage service returned unknown class {}", cls);
                return Optional.empty();
            }
            return Optional.of(new Prediction(cls, body.path("confidence").asDouble(),
                    body.path("model_version").asText("unknown")));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("Triage service unavailable: {}", e.toString());
            return Optional.empty();
        }
    }
}
