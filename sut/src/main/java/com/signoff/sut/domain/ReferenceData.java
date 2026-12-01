package com.signoff.sut.domain;

import com.signoff.sut.config.FaultInjector;
import com.signoff.sut.config.FaultInjector.Fault;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

/**
 * Product catalogue and discount codes. In a real go-live this is the data
 * migration nobody remembers to run, which is why MISSING_SEED exists: when
 * that fault fires at (re)seed time the discount codes are simply not loaded.
 */
@Component
public class ReferenceData {

    /** Prices picked so tests can hit exact edge cases (3.75 * 0.18 = 0.675 tests rounding). */
    private static final Map<String, BigDecimal> CATALOGUE = Map.of(
            "WIDGET-A", new BigDecimal("25.00"),
            "WIDGET-B", new BigDecimal("12.50"),
            "GADGET-X", new BigDecimal("199.99"),
            "CABLE-1", new BigDecimal("3.75"));

    /** Fixed-amount discounts: with a fixed amount, "before tax" and "after tax" give different totals. */
    private static final Map<String, BigDecimal> DISCOUNT_CODES = Map.of(
            "FLAT10", new BigDecimal("10.00"),
            "FLAT50", new BigDecimal("50.00"));

    private final FaultInjector faults;
    private volatile Map<String, BigDecimal> discountCodes = Map.of();

    public ReferenceData(FaultInjector faults) {
        this.faults = faults;
        reseed();
    }

    /** Loads reference data, unless the MISSING_SEED fault says the load "failed". */
    public void reseed() {
        discountCodes = faults.fires(Fault.MISSING_SEED) ? Map.of() : DISCOUNT_CODES;
    }

    public Optional<BigDecimal> price(String sku) {
        return Optional.ofNullable(CATALOGUE.get(sku));
    }

    public Optional<BigDecimal> discount(String code) {
        return Optional.ofNullable(discountCodes.get(code));
    }

    public boolean discountCodesLoaded() {
        return !discountCodes.isEmpty();
    }
}
