package com.signoff.sut.auth;

import com.signoff.sut.config.FaultInjector;
import com.signoff.sut.config.FaultInjector.Fault;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Issues and checks opaque bearer tokens. Credentials are fixed test values from configuration. */
@Service
public class TokenService {

    public record Token(String value, Instant expiresAt) {
    }

    public enum Check { VALID, EXPIRED, UNKNOWN }

    private final Map<String, Instant> tokens = new ConcurrentHashMap<>();
    private final FaultInjector faults;
    private final Clock clock;
    private final String clientId;
    private final String clientSecret;
    private final Duration ttl;

    public TokenService(FaultInjector faults, Clock clock,
                        @Value("${sut.auth.client-id:uat-client}") String clientId,
                        @Value("${sut.auth.client-secret:uat-secret}") String clientSecret,
                        @Value("${sut.auth.token-ttl-minutes:30}") long ttlMinutes) {
        this.faults = faults;
        this.clock = clock;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.ttl = Duration.ofMinutes(ttlMinutes);
    }

    public Optional<Token> issue(String id, String secret) {
        if (!clientId.equals(id) || !clientSecret.equals(secret)) {
            return Optional.empty();
        }
        // TOKEN_EXPIRY fault: the identity provider hands out a token that is already stale.
        Duration life = faults.fires(Fault.TOKEN_EXPIRY) ? Duration.ZERO : ttl;
        Token token = new Token(UUID.randomUUID().toString(), clock.instant().plus(life));
        tokens.put(token.value(), token.expiresAt());
        return Optional.of(token);
    }

    public Check check(String value) {
        Instant expiry = tokens.get(value);
        if (expiry == null) {
            return Check.UNKNOWN;
        }
        return clock.instant().isBefore(expiry) ? Check.VALID : Check.EXPIRED;
    }

    public long ttlSeconds() {
        return ttl.toSeconds();
    }
}
