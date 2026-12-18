package com.oneshop.service.shipping;

import com.oneshop.entity.ShippingCarrier;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;

@Component
public class ShippingGatewayRegistry {
    private final EnumMap<ShippingCarrier, ShippingGateway> gateways = new EnumMap<>(ShippingCarrier.class);

    public ShippingGatewayRegistry(List<ShippingGateway> beans) {
        for (ShippingGateway gateway : beans) {
            if (gateways.put(gateway.carrier(), gateway) != null) {
                throw new IllegalStateException("Duplicate shipping carrier " + gateway.carrier());
            }
        }
    }

    public boolean available(ShippingCarrier carrier) {
        ShippingGateway gateway = gateways.get(carrier);
        return gateway != null && gateway.enabled();
    }

    public ShippingGateway forCarrier(ShippingCarrier carrier) {
        if (!available(carrier)) {
            throw new UnsupportedOperationException("Shipping gateway disabled or unavailable: " + carrier);
        }
        return gateways.get(carrier);
    }
}
