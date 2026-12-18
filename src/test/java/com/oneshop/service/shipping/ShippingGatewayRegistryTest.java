package com.oneshop.service.shipping;

import com.oneshop.config.ShippingProperties;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.ShipmentStatus;
import com.oneshop.entity.ShippingCarrier;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShippingGatewayRegistryTest {
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ShippingProperties.class)
    @Import({ShippingGatewayRegistry.class, MockGateway.class, GhnGateway.class, GhtkGateway.class})
    static class Config {}

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
            .withUserConfiguration(Config.class);
    private final ApplicationContextRunner enabled = runner.withPropertyValues(
            "oneshop.shipping.mock-gateway-enabled=true", "oneshop.shipping.mock-webhook-secret=test-key");

    @Test
    void disabledByDefaultIncludingProd() {
        runner.withPropertyValues("spring.profiles.active=prod").run(context -> {
            ShippingGatewayRegistry registry = context.getBean(ShippingGatewayRegistry.class);
            for (ShippingCarrier carrier : ShippingCarrier.values()) {
                assertThat(registry.available(carrier)).isFalse();
                assertThatThrownBy(() -> registry.forCarrier(carrier))
                        .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining(carrier.name());
            }
            assertThatThrownBy(() -> context.getBean(MockGateway.class).cancel("MOCK-1"))
                    .isInstanceOf(UnsupportedOperationException.class);
        });
    }

    @Test
    void vendorStubsRejectAllOperations() {
        for (ShippingGateway gateway : List.of(new GhnGateway(), new GhtkGateway())) {
            assertThat(gateway.enabled()).isFalse();
            assertThatThrownBy(() -> gateway.createShipment(new OrderFulfillment(), BigDecimal.ZERO))
                    .isInstanceOf(UnsupportedOperationException.class).hasMessageContaining("vendor contract");
            assertThatThrownBy(() -> gateway.cancel("tracking")).isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> gateway.parseAndVerifyWebhook(new byte[0], new HttpHeaders()))
                    .isInstanceOf(UnsupportedOperationException.class);
        }
    }

    @Test
    void rejectsDuplicateCarrier() {
        assertThatThrownBy(() -> new ShippingGatewayRegistry(List.of(new GhnGateway(), new GhnGateway())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GHN");
    }

    @Test
    void rejectsEnabledMockAtStartupWithProdAmongProfiles() {
        enabled.withPropertyValues("spring.profiles.active=cloud,prod").run(context ->
                assertThat(context.getStartupFailure()).hasRootCauseMessage("Mock shipping gateway is forbidden in prod"));
    }

    @Test
    void requiresWebhookSecretWhenEnabled() {
        runner.withPropertyValues("oneshop.shipping.mock-gateway-enabled=true").run(context ->
                assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "Mock shipping requires oneshop.shipping.mock-webhook-secret"));
    }

    @Test
    void resolvesOnlyEnabledMockAndCreatesTrackingCode() {
        enabled.run(context -> {
            ShippingGatewayRegistry registry = context.getBean(ShippingGatewayRegistry.class);
            assertThat(registry.available(ShippingCarrier.GHN)).isFalse();
            assertThat(registry.available(ShippingCarrier.GHTK)).isFalse();
            ShippingGateway gateway = registry.forCarrier(ShippingCarrier.MOCK);
            assertThat(gateway).isSameAs(context.getBean(MockGateway.class));
            var shipment = gateway.createShipment(new OrderFulfillment(), BigDecimal.ZERO);
            assertThat(shipment.trackingCode()).startsWith("MOCK-").hasSizeLessThanOrEqualTo(80);
            gateway.cancel(shipment.trackingCode());
        });
    }

    @Test
    void verifiesExactBodyBeforeMappingEvent() {
        enabled.run(context -> {
            MockGateway mock = context.getBean(MockGateway.class);
            String body = """
                    {"externalEventId":"evt-1","trackingCode":"MOCK-1","status":"DELIVERED","occurredAt":"2026-12-18T13:00:00"}""";
            HttpHeaders headers = new HttpHeaders();
            assertThatThrownBy(() -> mock.parseAndVerifyWebhook(body.getBytes(UTF_8), headers))
                    .isInstanceOf(SecurityException.class);
            headers.set("X-Mock-Signature", "65a82439fec4ea5f14182f51f5b7f58eb0f408b7f7e70a8b08f7e4c7e4874afa");
            assertThatThrownBy(() -> mock.parseAndVerifyWebhook((body + " ").getBytes(UTF_8), headers))
                    .isInstanceOf(SecurityException.class);
            assertThat(mock.parseAndVerifyWebhook(body.getBytes(UTF_8), headers))
                    .isEqualTo(new VerifiedShipmentEvent(ShippingCarrier.MOCK, "evt-1", "MOCK-1",
                            "DELIVERED", ShipmentStatus.DELIVERED, LocalDateTime.parse("2026-12-18T13:00:00")));
        });
    }
}
