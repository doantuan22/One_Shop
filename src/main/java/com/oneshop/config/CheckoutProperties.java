package com.oneshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Switches and business values of the V3 checkout ({@code oneshop.checkout.*}).
 *
 * <p>Regional fees and thresholds live in shipping_regions. UNDECIDED closes delivery.
 *
 * <p>{@code online-enabled}: ONLINE checkout (one Order, one Payment, N Fulfillments). BE-05 (timeout, reconciliation,
 * cancel/restore, refund simulation) now exists, so it is {@code true} by default; the {@code prod} profile sets it to
 * {@code false} because the mock gateway never runs there and an ONLINE Order could not be paid.
 */
@ConfigurationProperties(prefix = "oneshop.checkout")
public class CheckoutProperties {

    /** Which sources may supply a delivery address. */
    public enum DeliveryServiceAreaPolicy {
        /** Fail-closed switch: DELIVERY checkout is refused. */
        UNDECIDED,
        /** Only central WAREHOUSE facilities with {@code delivery_enabled} serve online delivery orders. */
        WAREHOUSE_ONLY,
        /** Legacy property value kept for configuration compatibility; enforced as warehouse-only. */
        ALL_DELIVERY_ENABLED_STORES
    }

    /** How the shipping fee of a DELIVERY Order is decided (spec OPEN-03, decided). */
    public enum ShippingFeePolicy {
        /** Fail-closed switch: DELIVERY checkout is refused. */
        UNDECIDED,
        REGIONAL,
        /** Legacy switch name; now uses regional rates too. */
        FIXED_PER_ORDER
    }

    private DeliveryServiceAreaPolicy deliveryServiceAreaPolicy = DeliveryServiceAreaPolicy.WAREHOUSE_ONLY;
    private ShippingFeePolicy shippingFeePolicy = ShippingFeePolicy.REGIONAL;
    private boolean onlineEnabled = true;

    public DeliveryServiceAreaPolicy getDeliveryServiceAreaPolicy() {
        return deliveryServiceAreaPolicy;
    }

    public void setDeliveryServiceAreaPolicy(DeliveryServiceAreaPolicy deliveryServiceAreaPolicy) {
        this.deliveryServiceAreaPolicy = deliveryServiceAreaPolicy;
    }

    public ShippingFeePolicy getShippingFeePolicy() {
        return shippingFeePolicy;
    }

    public void setShippingFeePolicy(ShippingFeePolicy shippingFeePolicy) {
        this.shippingFeePolicy = shippingFeePolicy;
    }

    public boolean isOnlineEnabled() {
        return onlineEnabled;
    }

    public void setOnlineEnabled(boolean onlineEnabled) {
        this.onlineEnabled = onlineEnabled;
    }
}
