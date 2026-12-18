package com.oneshop.service.allocation;

import com.oneshop.config.CheckoutProperties;
import com.oneshop.entity.Store;
import com.oneshop.entity.StoreType;
import org.springframework.stereotype.Component;

/**
 * STANDARD delivery uses only ACTIVE warehouses with {@code deliveryEnabled = true}.
 * Express checkout separately checks local retail eligibility and the time cutoff.
 */
@Component
public class DeliveryServiceAreaPolicy {

    private final CheckoutProperties properties;

    public DeliveryServiceAreaPolicy(CheckoutProperties properties) {
        this.properties = properties;
    }

    /** False only while the fail-closed switch is set. */
    public boolean isDecided() {
        return properties.getDeliveryServiceAreaPolicy() != CheckoutProperties.DeliveryServiceAreaPolicy.UNDECIDED;
    }

    /** Only ACTIVE warehouses with {@code deliveryEnabled} can serve a STANDARD delivery order. */
    public boolean canServe(Store store, String shippingAddress) {
        if (store == null) {
            return false;
        }
        return canServe(store.isActive(), store.getStoreType(), store.isDeliveryEnabled(), shippingAddress);
    }

    public boolean canServe(boolean active, StoreType storeType, boolean deliveryEnabled, String shippingAddress) {
        return switch (properties.getDeliveryServiceAreaPolicy()) {
            case WAREHOUSE_ONLY, ALL_DELIVERY_ENABLED_STORES ->
                    active && storeType == StoreType.WAREHOUSE && deliveryEnabled;
            case UNDECIDED -> false;
        };
    }
}
