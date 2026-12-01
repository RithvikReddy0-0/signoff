package com.signoff.sut.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Environment problems that are NOT defects in the system: slow responses,
 * an unavailable service, short-lived tokens, missing reference data.
 * Each fault has a probability in [0, 1]. Configured with
 * {@code SUT_FAULTS=LATENCY:0.1,HTTP_503:0.05} or the admin endpoint.
 */
@Component
public class FaultInjector {

    public enum Fault { LATENCY, HTTP_503, TOKEN_EXPIRY, MISSING_SEED }

    private volatile Map<Fault, Double> probabilities = new EnumMap<>(Fault.class);

    public FaultInjector(@Value("${SUT_FAULTS:}") String initial) {
        set(parse(initial));
    }

    /** Rolls the dice for one fault. A fault that is not configured never fires. */
    public boolean fires(Fault fault) {
        double p = probabilities.getOrDefault(fault, 0.0);
        return p > 0 && ThreadLocalRandom.current().nextDouble() < p;
    }

    public void set(Map<Fault, Double> faults) {
        Map<Fault, Double> copy = new EnumMap<>(Fault.class);
        faults.forEach((fault, p) -> {
            if (p == null || p < 0 || p > 1) {
                throw new IllegalArgumentException("Probability for " + fault + " must be between 0 and 1");
            }
            copy.put(fault, p);
        });
        probabilities = copy;
    }

    public Map<Fault, Double> current() {
        return new EnumMap<>(probabilities);
    }

    /** Parses "LATENCY:0.2,HTTP_503". A fault without a probability means 1.0 (always). */
    public static Map<Fault, Double> parse(String csv) {
        Map<Fault, Double> result = new EnumMap<>(Fault.class);
        if (csv == null || csv.isBlank()) {
            return result;
        }
        for (String part : csv.split(",")) {
            String item = part.trim();
            if (item.isEmpty()) {
                continue;
            }
            String[] kv = item.split(":");
            Fault fault = Fault.valueOf(kv[0].trim().toUpperCase());
            double p = kv.length > 1 ? Double.parseDouble(kv[1].trim()) : 1.0;
            result.put(fault, p);
        }
        return result;
    }
}
