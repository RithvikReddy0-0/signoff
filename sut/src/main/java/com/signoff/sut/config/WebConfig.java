package com.signoff.sut.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.signoff.sut.auth.TokenService;
import com.signoff.sut.config.FaultInjector.Fault;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Two interceptors sit in front of the business endpoints:
 * 1. faults (latency and 503) run first, like a flaky load balancer would;
 * 2. bearer-token authentication.
 * Admin, auth and health endpoints are excluded so the test harness can always reach them.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private static final String[] OPEN_PATHS = {"/auth/**", "/__admin/**", "/actuator/**", "/error"};

    private final FaultInjector faults;
    private final TokenService tokens;
    private final ObjectMapper json;

    public WebConfig(FaultInjector faults, TokenService tokens, ObjectMapper json) {
        this.faults = faults;
        this.tokens = tokens;
        this.json = json;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new FaultInterceptor()).addPathPatterns("/**")
                .excludePathPatterns("/__admin/**", "/actuator/**", "/error");
        registry.addInterceptor(new AuthInterceptor()).addPathPatterns("/**").excludePathPatterns(OPEN_PATHS);
    }

    private void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), Map.of("error", code, "message", message));
    }

    class FaultInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
            if (faults.fires(Fault.LATENCY)) {
                // 2-8 s: anything above the client's 5 s timeout shows up as a timeout.
                Thread.sleep(ThreadLocalRandom.current().nextLong(2000, 8001));
            }
            if (faults.fires(Fault.HTTP_503)) {
                reject(res, 503, "SERVICE_UNAVAILABLE", "Upstream service temporarily unavailable");
                return false;
            }
            return true;
        }
    }

    class AuthInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws Exception {
            String header = req.getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ")) {
                reject(res, 401, "UNAUTHENTICATED", "A bearer token is required");
                return false;
            }
            switch (tokens.check(header.substring(7).trim())) {
                case VALID -> {
                    return true;
                }
                case EXPIRED -> reject(res, 401, "TOKEN_EXPIRED", "The access token has expired");
                default -> reject(res, 401, "INVALID_TOKEN", "The access token is not recognised");
            }
            return false;
        }
    }
}
