package com.oneshop.service.shipping;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.oneshop.config.ShippingProperties;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.ShipmentStatus;
import com.oneshop.entity.ShippingCarrier;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigDecimal;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class MockGateway implements ShippingGateway {
    private final ObjectMapper mapper;
    private final SecretKeySpec key;

    public MockGateway(ShippingProperties properties, Environment environment, ObjectMapper mapper) {
        this.mapper = mapper;
        if (!properties.isMockGatewayEnabled()) {
            key = null;
            return;
        }
        if (environment.matchesProfiles("prod")) {
            throw new IllegalStateException("Mock shipping gateway is forbidden in prod");
        }
        String secret = properties.getMockWebhookSecret();
        if (!StringUtils.hasText(secret)) {
            throw new IllegalStateException("Mock shipping requires oneshop.shipping.mock-webhook-secret");
        }
        key = new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256");
    }

    @Override
    public ShippingCarrier carrier() { return ShippingCarrier.MOCK; }

    @Override
    public boolean enabled() { return key != null; }

    @Override
    public CreatedShipment createShipment(OrderFulfillment fulfillment, BigDecimal codAmount) {
        requireEnabled();
        String code = "MOCK-" + UUID.randomUUID();
        return new CreatedShipment(code, code, BigDecimal.ZERO, null);
    }

    @Override
    public void cancel(String trackingCode) {
        requireEnabled();
        // Stateless carrier: acknowledge idempotently; the caller owns the shipment lifecycle.
    }

    /** X-Mock-Signature: lowercase hex HMAC-SHA256 of the exact JSON body. */
    @Override
    public VerifiedShipmentEvent parseAndVerifyWebhook(byte[] body, HttpHeaders headers) {
        requireEnabled();
        String signature = headers.getFirst("X-Mock-Signature");
        if (signature == null || body == null || !MessageDigest.isEqual(sign(body), signature.getBytes(UTF_8))) {
            throw new SecurityException("Invalid mock shipping signature");
        }
        Webhook event;
        try {
            event = mapper.readValue(body, Webhook.class);
        } catch (IOException e) {
            throw new IllegalArgumentException("Malformed mock shipment event", e);
        }
        if (event == null || !StringUtils.hasText(event.externalEventId()) || event.externalEventId().length() > 128
                || !StringUtils.hasText(event.trackingCode()) || event.trackingCode().length() > 80
                || !StringUtils.hasText(event.status())) {
            throw new IllegalArgumentException("Invalid mock shipment event");
        }
        return new VerifiedShipmentEvent(carrier(), event.externalEventId(), event.trackingCode(),
                event.status(), ShipmentStatus.valueOf(event.status()), event.occurredAt());
    }

    private byte[] sign(byte[] body) {
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(body)).getBytes(UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot verify mock shipping signature", e);
        }
    }

    private void requireEnabled() {
        if (!enabled()) {
            throw new UnsupportedOperationException("Mock shipping gateway disabled");
        }
    }

    private record Webhook(String externalEventId, String trackingCode, String status, LocalDateTime occurredAt) {}
}
