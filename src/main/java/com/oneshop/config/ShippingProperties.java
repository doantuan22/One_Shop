package com.oneshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "oneshop.shipping")
public class ShippingProperties {
    private boolean mockGatewayEnabled;
    private String mockWebhookSecret;

    public boolean isMockGatewayEnabled() { return mockGatewayEnabled; }
    public void setMockGatewayEnabled(boolean enabled) { mockGatewayEnabled = enabled; }
    public String getMockWebhookSecret() { return mockWebhookSecret; }
    public void setMockWebhookSecret(String secret) { mockWebhookSecret = secret; }
}
