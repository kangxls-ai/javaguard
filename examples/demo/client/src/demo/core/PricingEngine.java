package demo.core;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** A small business algorithm chosen for selective obfuscation. */
public final class PricingEngine {
    private BigDecimal unitPrice = new BigDecimal("99.00");

    public BigDecimal quote(int quantity) {
        if (quantity < 1 || quantity > 10000) throw new IllegalArgumentException("Invalid quantity");
        return applyTierDiscount(unitPrice.multiply(BigDecimal.valueOf(quantity)), quantity)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal applyTierDiscount(BigDecimal subtotal, int quantity) {
        return quantity >= 10 ? subtotal.multiply(new BigDecimal("0.95")) : subtotal;
    }

    public String description() { return marker(); }
    private String marker() { return "PRICING_ENGINE_READY"; }
}
