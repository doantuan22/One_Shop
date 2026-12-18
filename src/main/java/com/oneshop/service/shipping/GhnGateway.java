package com.oneshop.service.shipping;

import com.oneshop.entity.ShippingCarrier;
import org.springframework.stereotype.Component;

@Component
public class GhnGateway extends UnconfiguredGateway {
    @Override
    public ShippingCarrier carrier() { return ShippingCarrier.GHN; }
}
