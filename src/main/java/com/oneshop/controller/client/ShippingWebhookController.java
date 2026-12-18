package com.oneshop.controller.client;

import com.oneshop.entity.ShippingCarrier;
import com.oneshop.service.shipping.ShipmentWebhookService;
import com.oneshop.service.shipping.ShippingGatewayRegistry;
import com.oneshop.service.shipping.VerifiedShipmentEvent;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

@RestController
public class ShippingWebhookController {
    private final ShippingGatewayRegistry gateways;
    private final ShipmentWebhookService webhooks;

    public ShippingWebhookController(ShippingGatewayRegistry gateways, ShipmentWebhookService webhooks) {
        this.gateways = gateways;
        this.webhooks = webhooks;
    }

    @PostMapping("/api/shipping/{carrier}/webhook")
    public ResponseEntity<Void> receive(@PathVariable String carrier, @RequestHeader HttpHeaders headers,
                                        @RequestBody byte[] body) {
        VerifiedShipmentEvent event;
        try {
            ShippingCarrier source = ShippingCarrier.valueOf(carrier.toUpperCase(Locale.ROOT));
            event = gateways.forCarrier(source).parseAndVerifyWebhook(body, headers);
            if (event.carrier() != source) {
                return ResponseEntity.badRequest().build();
            }
        } catch (SecurityException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().build();
        } catch (UnsupportedOperationException ex) {
            return ResponseEntity.notFound().build();
        }
        return webhooks.accept(event) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }
}
