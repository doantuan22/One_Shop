package com.oneshop;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.support.ResourcePropertySource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentProductionDefaultsTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"mock-gateway", "momo-mock", "vnpay-mock"})
    void productionContextRejectsEachSimulationProvider(String name) {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(MockConfig.class, com.oneshop.service.payment.MockPaymentGateway.class)
                .withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("prod"))
                .withPropertyValues("oneshop.payment.mock-gateway-enabled=false", "oneshop.payment." + name + "-enabled=true")
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasRootCauseMessage("Mock payment providers are forbidden in prod"));
    }

    @org.springframework.boot.context.properties.EnableConfigurationProperties(com.oneshop.config.PaymentProperties.class)
    static class MockConfig {}

    @Test
    void productionDisablesMockGatewayAndOnlineCheckoutUnlessExplicitlyOverridden() throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new MapPropertySource("environment", Map.of()));
        sources.addLast(new ResourcePropertySource("classpath:application-prod.properties"));
        sources.addLast(new ResourcePropertySource("classpath:application.properties"));
        var resolver = new PropertySourcesPropertyResolver(sources);

        assertThat(resolver.getProperty("oneshop.payment.mock-gateway-enabled")).isEqualTo("false");
        assertThat(resolver.getProperty("oneshop.checkout.online-enabled")).isEqualTo("false");
        assertThat(resolver.getProperty("oneshop.payment.timeout-worker-enabled")).isEqualTo("true");
    }
}
