package com.oneshop.dto.response;

import com.oneshop.entity.OrderCancelRequestStatus;

import java.time.LocalDateTime;

public record OrderCancelRequestResponse(Long id, Long orderId, OrderCancelRequestStatus status, String reason,
                                         String requestedBy, LocalDateTime requestedAt, String decidedBy,
                                         LocalDateTime decidedAt, String decisionNote) {
}
