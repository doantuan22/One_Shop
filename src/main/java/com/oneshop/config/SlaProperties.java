package com.oneshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * SLA stage thresholds in hours ({@code oneshop.sla.*}).
 */
@ConfigurationProperties(prefix = "oneshop.sla")
public class SlaProperties {

    /** Maximum hours allowed in CONFIRMED (after order confirmation/payment) before preparation starts. */
    private int prepareHours = 4;

    /** Maximum hours allowed in PREPARING before packing / ready-for-pickup completes. */
    private int packHours = 4;

    /** Maximum hours allowed in PACKED before carrier handover (SHIP). */
    private int shipHours = 12;

    /** Maximum hours allowed in SHIPPING before delivery completion. */
    private int deliverHours = 48;

    public int getPrepareHours() {
        return prepareHours;
    }

    public void setPrepareHours(int prepareHours) {
        if (prepareHours < 1) {
            throw new IllegalArgumentException("oneshop.sla.prepare-hours must be >= 1");
        }
        this.prepareHours = prepareHours;
    }

    public int getPackHours() {
        return packHours;
    }

    public void setPackHours(int packHours) {
        if (packHours < 1) {
            throw new IllegalArgumentException("oneshop.sla.pack-hours must be >= 1");
        }
        this.packHours = packHours;
    }

    public int getShipHours() {
        return shipHours;
    }

    public void setShipHours(int shipHours) {
        if (shipHours < 1) {
            throw new IllegalArgumentException("oneshop.sla.ship-hours must be >= 1");
        }
        this.shipHours = shipHours;
    }

    public int getDeliverHours() {
        return deliverHours;
    }

    public void setDeliverHours(int deliverHours) {
        if (deliverHours < 1) {
            throw new IllegalArgumentException("oneshop.sla.deliver-hours must be >= 1");
        }
        this.deliverHours = deliverHours;
    }
}
