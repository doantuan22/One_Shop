package com.oneshop.service.shipping;

import com.oneshop.entity.OrderFulfillment;
import org.springframework.http.HttpHeaders;

import java.math.BigDecimal;

/** No carrier requests or webhook acceptance until the vendor contract is implemented. */
abstract class UnconfiguredGateway implements ShippingGateway {
    @Override
    public boolean enabled() { return false; }

    @Override
    public CreatedShipment createShipment(OrderFulfillment fulfillment, BigDecimal codAmount) {
        throw unsupported();
    }

    @Override
    public void cancel(String trackingCode) {
        throw unsupported();
    }

    @Override
    public VerifiedShipmentEvent parseAndVerifyWebhook(byte[] body, HttpHeaders headers) {
        throw unsupported();
    }

    private UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException(carrier() + " disabled: vendor contract not configured");
    }
}
