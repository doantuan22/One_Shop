package com.oneshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/**
 * COD anti-fraud policy settings ({@code oneshop.cod.*}).
 */
@ConfigurationProperties(prefix = "oneshop.cod")
public class CodProperties {

    /** Maximum order total (VND) allowed for COD without extra verification. */
    private BigDecimal maxAmount = new BigDecimal("5000000");

    public BigDecimal getMaxAmount() {
        return maxAmount;
    }

    public void setMaxAmount(BigDecimal maxAmount) {
        if (maxAmount != null && maxAmount.signum() < 0) {
            throw new IllegalArgumentException("oneshop.cod.max-amount must be >= 0");
        }
        this.maxAmount = maxAmount;
    }
}
