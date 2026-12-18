package com.oneshop.service.notification;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderCancelRequestStatus;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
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
            publish(order, status.name(), OrderNotificationEvent.Kind.ORDER_STATUS, null);
        }
    }

    public void publishFulfillmentStatus(Order order, OrderFulfillmentStatus status) {
        if (status != null && order != null && order.getId() != null) {
            String text = "Một phần đơn hàng #" + order.getId() + " " + statusLabel(status.name()) + ".";
            publish(order, status.name(), OrderNotificationEvent.Kind.FULFILLMENT, text);
        }
    }

    /** A return request or decision; the text never carries the internal review note or bank account. */
    public void publishReturnStatus(Order order, Long returnId, OrderReturnStatus status) {
        if (status == null || order == null || order.getId() == null) {
            return;
        }
        String text = "Yêu cầu trả hàng #" + returnId + " của đơn hàng #" + order.getId() + " "
                + returnLabel(status) + ".";
        publish(order, status.name(), OrderNotificationEvent.Kind.RETURN, text);
    }

    /** A refund confirmed or fully paid out; the text never carries the bank account or the internal note. */
    public void publishRefundConfirmed(Order order, Long refundId, BigDecimal amount) {
        if (order == null || order.getId() == null) {
            return;
        }
        String money = amount == null ? "" : " " + amount.stripTrailingZeros().toPlainString() + " đ";
        String text = "Khoản hoàn tiền" + money + (refundId == null ? "" : " #" + refundId)
                + " của đơn hàng #" + order.getId() + " đã được xác nhận.";
        publish(order, "CONFIRMED", OrderNotificationEvent.Kind.REFUND, text);
    }

    public void publishFullyRefunded(Order order) {
        if (order == null || order.getId() == null) {
            return;
        }
        String text = "Đơn hàng #" + order.getId() + " đã được hoàn tiền toàn bộ.";
        publish(order, "REFUNDED", OrderNotificationEvent.Kind.REFUND, text);
    }

    /** A cancel request decision; the text never carries the internal decision note. */
    public void publishCancelRequestDecision(Order order, OrderCancelRequestStatus status) {
        if (status == null || order == null || order.getId() == null) {
            return;
        }
        String label = status == OrderCancelRequestStatus.APPROVED
                ? "đã được duyệt" : status == OrderCancelRequestStatus.REJECTED
                ? "đã bị từ chối" : "đã được ghi nhận";
        String text = "Yêu cầu hủy đơn hàng #" + order.getId() + " " + label + ".";
        publish(order, status.name(), OrderNotificationEvent.Kind.CANCEL_REQUEST, text);
    }

    private void publish(Order order, String newStatus, OrderNotificationEvent.Kind kind, String text) {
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
        if (!firstInTransaction(orderId, kind, newStatus)) {
            return;
        }
        String message = text != null ? text : "Đơn hàng #" + orderId + " " + statusLabel(newStatus) + ".";
        events.publishEvent(new OrderNotificationEvent(orderId, email.trim(), user.getFullName(), newStatus, kind,
                message));
    }

    /** An Order status and a fulfillment milestone can carry the same name in one transaction; send it once. */
    private boolean firstInTransaction(long orderId, OrderNotificationEvent.Kind kind, String newStatus) {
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
        String key = kind == OrderNotificationEvent.Kind.ORDER_STATUS
                || kind == OrderNotificationEvent.Kind.FULFILLMENT
                ? orderId + ":" + newStatus
                : orderId + ":" + kind + ":" + newStatus;
        return seen.add(key);
    }

    private static String returnLabel(OrderReturnStatus status) {
        return switch (status) {
            case REQUESTED -> "đã được ghi nhận và đang chờ duyệt";
            case APPROVED -> "đã được duyệt";
            case RECEIVED -> "đã được tiếp nhận và đang chờ kiểm tra";
            case INSPECTED -> "đã được kiểm tra và đang chờ hoàn tiền";
            case REFUNDED -> "đã được hoàn tiền";
            case REJECTED -> "đã bị từ chối";
        };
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
