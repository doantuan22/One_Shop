package com.oneshop.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;

@Entity
@Table(name = "shipping_regions")
public class ShippingRegion {
    @Id
    @Column(name = "region_code", length = 20)
    private String code;
    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal fee;
    @Column(name = "free_shipping_threshold", nullable = false, precision = 18, scale = 2)
    private BigDecimal threshold;

    protected ShippingRegion() {}

    public ShippingRegion(String code, BigDecimal fee, BigDecimal threshold) {
        this.code = code;
        update(fee, threshold);
    }

    public void update(BigDecimal fee, BigDecimal threshold) {
        if (fee.signum() < 0 || threshold.signum() < 0) throw new IllegalArgumentException("Negative rate");
        this.fee = fee;
        this.threshold = threshold;
    }

    public String getCode() { return code; }
    public BigDecimal getFee() { return fee; }
    public BigDecimal getThreshold() { return threshold; }
}
