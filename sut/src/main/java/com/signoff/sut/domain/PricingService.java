package com.signoff.sut.domain;

import com.signoff.sut.config.BugToggles;
import com.signoff.sut.domain.Model.Totals;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The pricing rule from the requirements: subtract the discount, then add 18%
 * tax on what is left, rounding money HALF_UP to 2 decimal places.
 */
@Service
public class PricingService {

    static final BigDecimal TAX_RATE = new BigDecimal("0.18");

    private final BugToggles bugs;

    public PricingService(BugToggles bugs) {
        this.bugs = bugs;
    }

    public Totals price(BigDecimal subtotal, BigDecimal requestedDiscount) {
        RoundingMode rounding = bugs.on("B03") ? RoundingMode.HALF_DOWN : RoundingMode.HALF_UP;
        BigDecimal sub = subtotal.setScale(2, rounding);
        // A discount can never make the order negative.
        BigDecimal discount = requestedDiscount.min(sub).setScale(2, rounding);

        if (bugs.on("B01")) {
            // B01: tax is charged on the full amount and the discount is taken off afterwards.
            BigDecimal tax = sub.multiply(TAX_RATE).setScale(2, rounding);
            return new Totals(sub, discount, tax, sub.add(tax).subtract(discount));
        }
        BigDecimal net = sub.subtract(discount);
        BigDecimal tax = net.multiply(TAX_RATE).setScale(2, rounding);
        return new Totals(sub, discount, tax, net.add(tax));
    }
}
