package com.oneshop.service.shipping;

import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.ShippingCarrier;
import org.springframework.http.HttpHeaders;

import java.math.BigDecimal;

public interface ShippingGateway {
    ShippingCarrier carrier();
    boolean enabled();

    CreatedShipment createShipment(OrderFulfillment fulfillment, BigDecimal codAmount);
    void cancel(String trackingCode);

    /** Authenticate the original request bytes before interpreting carrier data. */
    VerifiedShipmentEvent parseAndVerifyWebhook(byte[] body, HttpHeaders headers);

    record CreatedShipment(String trackingCode, String externalOrderCode, BigDecimal shippingFee, String labelUrl) {}
}
