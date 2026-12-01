package com.signoff.sut.auth;

import com.signoff.sut.api.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@RestController
public class AuthController {

    private final TokenService tokens;

    public AuthController(TokenService tokens) {
        this.tokens = tokens;
    }

    public record TokenRequest(String clientId, String clientSecret) {
    }

    @PostMapping("/auth/token")
    public Map<String, Object> token(@RequestBody TokenRequest req) {
        TokenService.Token token = tokens.issue(req.clientId(), req.clientSecret())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CLIENT",
                        "Unknown client or wrong secret"));
        long expiresIn = Math.max(0, Duration.between(Instant.now(), token.expiresAt()).toSeconds());
        return Map.of("access_token", token.value(), "token_type", "Bearer", "expires_in", expiresIn);
    }
}
