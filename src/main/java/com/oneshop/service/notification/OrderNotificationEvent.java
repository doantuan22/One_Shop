package com.oneshop.service.notification;

/**
 * Immutable snapshot of an Order status or fulfillment milestone notification. The recipient is captured inside the
 * transaction that changed the status, so the listener never has to touch a LAZY JPA association after commit.
 */
public record OrderNotificationEvent(
        long orderId,
        String recipientEmail,
        String customerName,
        String newStatus,
        Kind kind,
        String text) {

    public enum Kind {
        ORDER_STATUS,
        FULFILLMENT,
        RETURN,
        REFUND,
        CANCEL_REQUEST
    }
}
