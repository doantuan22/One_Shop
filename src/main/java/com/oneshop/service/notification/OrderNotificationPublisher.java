package com.oneshop.service.notification;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.HashSet;
import java.util.Set;

/**
 * Snapshots the recipient inside the caller's transaction (Order.user is LAZY) and publishes an immutable
 * {@link OrderNotificationEvent}. Nothing is published when notifications are off, the Order has no owner with an
 * e-mail address, or the same Order already published that status in the current transaction.
 */
@Component
public class OrderNotificationPublisher {

    private final ApplicationEventPublisher events;
    private final boolean enabled;
    private final Object dedupeKey = new Object();

    public OrderNotificationPublisher(ApplicationEventPublisher events,
                                      @Value("${oneshop.notification.enabled:true}") boolean enabled) {
        this.events = events;
        this.enabled = enabled;
    }

    public void publishOrderStatus(Order order, OrderStatus status) {
        if (status != null) {
            publish(order, status.name(), OrderNotificationEvent.Kind.ORDER_STATUS);
        }
    }

    public void publishFulfillmentStatus(Order order, OrderFulfillmentStatus status) {
        if (status != null) {
            publish(order, status.name(), OrderNotificationEvent.Kind.FULFILLMENT);
        }
    }

    private void publish(Order order, String newStatus, OrderNotificationEvent.Kind kind) {
        if (!enabled || order == null || order.getId() == null) {
            return;
        }
        User user = order.getUser();
        if (user == null) {
            return;
        }
        String email = user.getEmail();
        if (email == null || email.isBlank()) {
            return;
        }
        long orderId = order.getId();
        if (!firstInTransaction(orderId, newStatus)) {
            return;
        }
        String text = "Đơn hàng #" + orderId + " " + statusLabel(newStatus) + ".";
        events.publishEvent(new OrderNotificationEvent(orderId, email.trim(), user.getFullName(), newStatus, kind,
                text));
    }

    /** An Order status and a fulfillment milestone can carry the same name in one transaction; send it once. */
    private boolean firstInTransaction(long orderId, String newStatus) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return true;
        }
        @SuppressWarnings("unchecked")
        Set<String> seen = (Set<String>) TransactionSynchronizationManager.getResource(dedupeKey);
        if (seen == null) {
            Set<String> fresh = new HashSet<>();
            TransactionSynchronizationManager.bindResource(dedupeKey, fresh);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(dedupeKey);
                }
            });
            seen = fresh;
        }
        return seen.add(orderId + ":" + newStatus);
    }

    private static String statusLabel(String newStatus) {
        return switch (newStatus) {
            case "PENDING_PAYMENT" -> "đang chờ thanh toán";
            case "CONFIRMED" -> "đã được xác nhận";
            case "PROCESSING" -> "đang được xử lý";
            case "PREPARING" -> "đang được chuẩn bị";
            case "PACKED" -> "đã được đóng gói";
            case "SHIPPING" -> "đang được giao đến quý khách";
            case "READY_FOR_PICKUP" -> "sẵn sàng để nhận tại cửa hàng";
            case "PARTIALLY_COMPLETED" -> "đã hoàn thành một phần";
            case "COMPLETED" -> "đã hoàn thành";
            case "CANCELLED" -> "đã bị hủy";
            case "NEEDS_ATTENTION" -> "đang được bộ phận hỗ trợ kiểm tra";
            default -> "đã được cập nhật";
        };
    }
}
