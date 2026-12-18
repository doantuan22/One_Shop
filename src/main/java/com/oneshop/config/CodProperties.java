package com.oneshop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/**
 * COD anti-fraud policy settings ({@code oneshop.cod.*}).
 */
@ConfigurationProperties(prefix = "oneshop.cod")
public class CodProperties {

    /** Maximum order total (VND) allowed for COD without extra verification. */
    private BigDecimal maxAmount = new BigDecimal("5000000");

    /** How long a COD verification code stays valid, in minutes. */
    private int otpValidMinutes = 10;

    /** Minimum seconds between two codes sent to the same account. */
    private int otpResendCooldownSeconds = 60;

    /** How many wrong codes kill the current code. */
    private int otpMaxAttempts = 5;

    /** Maximum codes sent to the same account in one hour. */
    private int otpMaxIssuesPerHour = 5;

    public BigDecimal getMaxAmount() {
        return maxAmount;
    }

    public void setMaxAmount(BigDecimal maxAmount) {
        if (maxAmount != null && maxAmount.signum() < 0) {
            throw new IllegalArgumentException("oneshop.cod.max-amount must be >= 0");
        }
        this.maxAmount = maxAmount;
    }

    public int getOtpValidMinutes() {
        return otpValidMinutes;
    }

    public void setOtpValidMinutes(int otpValidMinutes) {
        if (otpValidMinutes <= 0) {
            throw new IllegalArgumentException("oneshop.cod.otp-valid-minutes must be > 0");
        }
        this.otpValidMinutes = otpValidMinutes;
    }

    public int getOtpResendCooldownSeconds() {
        return otpResendCooldownSeconds;
    }

    public void setOtpResendCooldownSeconds(int otpResendCooldownSeconds) {
        if (otpResendCooldownSeconds < 0) {
            throw new IllegalArgumentException("oneshop.cod.otp-resend-cooldown-seconds must be >= 0");
        }
        this.otpResendCooldownSeconds = otpResendCooldownSeconds;
    }

    public int getOtpMaxAttempts() {
        return otpMaxAttempts;
    }

    public void setOtpMaxAttempts(int otpMaxAttempts) {
        if (otpMaxAttempts <= 0) {
            throw new IllegalArgumentException("oneshop.cod.otp-max-attempts must be > 0");
        }
        this.otpMaxAttempts = otpMaxAttempts;
    }

    public int getOtpMaxIssuesPerHour() {
        return otpMaxIssuesPerHour;
    }

    public void setOtpMaxIssuesPerHour(int otpMaxIssuesPerHour) {
        if (otpMaxIssuesPerHour <= 0) {
            throw new IllegalArgumentException("oneshop.cod.otp-max-issues-per-hour must be > 0");
        }
        this.otpMaxIssuesPerHour = otpMaxIssuesPerHour;
    }
}
