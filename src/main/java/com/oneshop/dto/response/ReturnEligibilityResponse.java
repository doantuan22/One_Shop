package com.oneshop.dto.response;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Whether the Customer may ask to return an Order now.
 *
 * @param allowed        the request form may be shown and submitted
 * @param message        why not (Vietnamese, safe for the Customer); {@code null} when allowed
 * @param receivedAt     completion time of the latest Fulfillment (start of the 7-day window); {@code null} when unknown
 * @param deadline       last moment a request is accepted; {@code null} when unknown
 * @param refundAmount   maximum goods refund excluding shipping; {@code null} when unknown
 * @param requiresBankAccount the refund is paid manually (COD / payOS), so the form must collect the refund bank account
 */
public record ReturnEligibilityResponse(boolean allowed, String message, LocalDateTime receivedAt,
                                        LocalDateTime deadline, BigDecimal refundAmount, List<Line> lines,
                                        boolean requiresBankAccount) {

    public record Line(Long id, String productName, int quantity, BigDecimal netSubtotal) {}

    public static ReturnEligibilityResponse blocked(String message) {
        return blocked(message, null, null);
    }

    public static ReturnEligibilityResponse blocked(String message, LocalDateTime receivedAt, LocalDateTime deadline) {
        return new ReturnEligibilityResponse(false, message, receivedAt, deadline, null, List.of(), false);
    }
}
