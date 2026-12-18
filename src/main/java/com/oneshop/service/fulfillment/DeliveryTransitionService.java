package com.oneshop.service.fulfillment;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderFulfillmentStatusHistory;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderFulfillmentStatusHistoryRepository;
import com.oneshop.service.PaymentDeadlinePolicy;
import com.oneshop.service.PaymentService;
import com.oneshop.service.notification.OrderNotificationPublisher;
import com.oneshop.service.payment.OrderStatusWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** Shared delivery outcomes. Callers authorize the event and lock the order, then its fulfillment. */
@Service
public class DeliveryTransitionService {
    private static final int MIN_REASON = 5;
    static final int MAX_REASON = 500;
    private final OrderFulfillmentRepository fulfillments;
    private final OrderFulfillmentStatusHistoryRepository histories;
    private final PaymentService payments;
    private final OrderStatusAggregator aggregator;
    private final PaymentDeadlinePolicy gate;
    private final OrderStatusWriter statusWriter;

    public DeliveryTransitionService(OrderFulfillmentRepository fulfillments,
                                     OrderFulfillmentStatusHistoryRepository histories, PaymentService payments,
                                     OrderStatusAggregator aggregator, PaymentDeadlinePolicy gate,
                                     OrderStatusWriter statusWriter) {
        this.fulfillments = fulfillments;
        this.histories = histories;
        this.payments = payments;
        this.aggregator = aggregator;
        this.gate = gate;
        this.statusWriter = statusWriter;
    }

    private OrderNotificationPublisher notifications;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOrderNotificationPublisher(OrderNotificationPublisher notifications) {
        this.notifications = notifications;
    }

    /** A system event has a null actor. The payment check must run before changing SHIPPING. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void applyLocked(Order order, OrderFulfillment f, FulfillmentAction action, String input, User actor) {
        if (action != FulfillmentAction.COMPLETE_DELIVERY && action != FulfillmentAction.FAIL_DELIVERY) {
            throw new IllegalArgumentException("Expected a delivery outcome");
        }
        if (!f.getOrder().getId().equals(order.getId())) {
            throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                    "Dữ liệu phần giao không nhất quán. Vui lòng tải lại trang.");
        }
        requireAllowed(order, f, action);
        OrderFulfillmentStatus targetStatus = action.getTo();
        String historyNote = action.getLabel();
        if (action == FulfillmentAction.COMPLETE_DELIVERY) {
            LocalDateTime now = gate.now().withNano(0);
            if (order.getPaymentMethod() == PaymentMethod.COD) {
                payments.recordOfflineCollected(order, f); // before the status changes: it checks SHIPPING
            }
            f.setCompletedAt(now);
        } else {
            String reason = reason(input);
            if (f.getDeliveryAttempts() <= 0) {
                f.setDeliveryAttempts(1);
            }
            boolean rts = f.getDeliveryAttempts() >= f.getMaxDeliveryAttempts();
            targetStatus = rts ? OrderFulfillmentStatus.RETURNING : OrderFulfillmentStatus.FAILED;
            f.setNote(reason);
            historyNote = historyNote + " · Lần " + f.getDeliveryAttempts() + "/" + f.getMaxDeliveryAttempts()
                    + (rts ? " · Vượt giới hạn giao lại, chuyển hoàn kho (RTS)" : "") + " · " + reason;
        }
        recordStep(order, f, targetStatus, actor, historyNote);
    }

    void requireAllowed(Order order, OrderFulfillment f, FulfillmentAction action) {
        requireWorkableForAction(order, action);
        if (!action.appliesTo(f.getFulfillmentType()) || f.getStatus() != action.getFrom()) {
            throw new FulfillmentConflictException(FulfillmentConflictException.STATUS_CHANGED,
                    "Trạng thái phần giao đã thay đổi hoặc không phù hợp với thao tác. Vui lòng tải lại trang.");
        }
        requireMethodMatchesType(order, f);
        if (action.isRecoveryOrRts()) {
            requirePaymentReadyForRecovery(order);
        }
    }

    void recordStep(Order order, OrderFulfillment f, OrderFulfillmentStatus targetStatus, User actor,
                    String historyNote) {
        OrderFulfillmentStatusHistory entry = new OrderFulfillmentStatusHistory();
        entry.setFulfillment(f);
        entry.setOldStatus(f.getStatus());
        entry.setNewStatus(targetStatus);
        entry.setChangedBy(actor);
        entry.setNote(OrderStatusWriter.abbreviate(historyNote));
        f.setStatus(targetStatus);
        fulfillments.saveAndFlush(f);
        histories.save(entry);
        OrderStatus orderTarget = settleOrderAfterStep(order, actor,
                "Tổng hợp từ phần giao #" + f.getId() + ": " + historyNote);
        if (notifications != null && (targetStatus == OrderFulfillmentStatus.READY_FOR_PICKUP
                || targetStatus == OrderFulfillmentStatus.SHIPPING
                || targetStatus == OrderFulfillmentStatus.COMPLETED)
                && !coveredByOrderStatus(targetStatus, orderTarget)) {
            notifications.publishFulfillmentStatus(order, targetStatus);
        }
    }

    /** The order-level event published for this same step already tells the customer about this change. */
    private static boolean coveredByOrderStatus(OrderFulfillmentStatus fulfillmentStatus, OrderStatus orderStatus) {
        if (orderStatus == null) {
            return false;
        }
        return switch (fulfillmentStatus) {
            case SHIPPING -> orderStatus == OrderStatus.SHIPPING;
            case COMPLETED -> orderStatus == OrderStatus.COMPLETED || orderStatus == OrderStatus.PARTIALLY_COMPLETED;
            default -> false;
        };
    }

    /** The payment gate: the Order decides whether any of its Fulfillments may move (DEC-15, DEC-17, DEC-21). */
    void requireWorkableForAction(Order order, FulfillmentAction action) {
        if (action.isRecoveryOrRts()) {
            OrderStatus status = order.getOrderStatus();
            if (status == OrderStatus.CANCELLED) {
                throw new FulfillmentConflictException(FulfillmentConflictException.ORDER_CANCELLED,
                        blockedMessage(FulfillmentConflictException.ORDER_CANCELLED));
            }
            if (status == OrderStatus.PENDING_PAYMENT) {
                throw new FulfillmentConflictException(FulfillmentConflictException.PAYMENT_PENDING,
                        blockedMessage(FulfillmentConflictException.PAYMENT_PENDING));
            }
            return;
        }
        String blocked = blockedCode(order);
        if (blocked != null) {
            throw new FulfillmentConflictException(blocked, blockedMessage(blocked));
        }
    }

    void requirePaymentReadyForRecovery(Order order) {
        boolean ok = order.getPaymentMethod() == PaymentMethod.ONLINE
                ? order.getPaymentStatus() == OrderPaymentStatus.PAID
                : order.getPaymentStatus() == OrderPaymentStatus.UNPAID;
        if (!ok) {
            throw new FulfillmentConflictException(FulfillmentConflictException.PAYMENT_NOT_VERIFIED,
                    "Trạng thái thanh toán của đơn không phù hợp để giao lại hoặc hoàn kho.");
        }
    }

    OrderStatus settleOrderAfterStep(Order order, User actor, String note) {
        if (order.getOrderStatus() == OrderStatus.NEEDS_ATTENTION) {
            OrderStatus target = OrderStatusAggregator.derive(
                    fulfillments.findStatusesByOrderId(order.getId()),
                    order.getPaymentStatus() == OrderPaymentStatus.PAID);
            if (target == null || target == OrderStatus.NEEDS_ATTENTION) {
                statusWriter.audit(order, actor, note);
                return null;
            }
            statusWriter.writeResolved(order, target, actor, note);
            return target;
        }
        return aggregator.recompute(order, actor, note);
    }

    String blockedCode(Order order) {
        OrderStatus status = order.getOrderStatus();
        if (status == OrderStatus.CANCELLED) {
            return FulfillmentConflictException.ORDER_CANCELLED;
        }
        if (status == OrderStatus.NEEDS_ATTENTION) {
            return FulfillmentConflictException.ORDER_NEEDS_ATTENTION;
        }
        if (status == OrderStatus.PENDING_PAYMENT) {
            return FulfillmentConflictException.PAYMENT_PENDING;
        }
        if (!gate.allowsFulfillmentWork(order)) {
            return FulfillmentConflictException.PAYMENT_NOT_VERIFIED;
        }
        return null;
    }

    static String blockedMessage(String code) {
        return switch (code) {
            case FulfillmentConflictException.ORDER_CANCELLED -> "Đơn hàng đã bị hủy; không thể xử lý phần giao.";
            case FulfillmentConflictException.ORDER_NEEDS_ATTENTION ->
                    "Đơn hàng đang chờ quản trị viên xử lý ngoại lệ; chưa thể thao tác.";
            case FulfillmentConflictException.PAYMENT_PENDING ->
                    "Đơn hàng đang chờ thanh toán; chưa thể chuẩn bị hàng.";
            default -> "Thanh toán của đơn hàng chưa được xác nhận; chưa thể xử lý phần giao.";
        };
    }

    static void requireMethodMatchesType(Order order, OrderFulfillment f) {
        PaymentMethod method = order.getPaymentMethod();
        boolean valid = f.getFulfillmentType() == FulfillmentType.DELIVERY
                ? method == PaymentMethod.COD || method == PaymentMethod.ONLINE
                : method == PaymentMethod.PAY_AT_STORE || method == PaymentMethod.ONLINE;
        if (!valid || order.getFulfillmentType() != f.getFulfillmentType()) {
            throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                    "Phương thức thanh toán không phù hợp với hình thức nhận hàng của phần giao.");
        }
    }

    static String reason(String input) {
        String value = input == null ? "" : input.strip();
        if (value.length() < MIN_REASON || value.length() > MAX_REASON) {
            throw new BadRequestException("reason", "Vui lòng nhập lý do từ " + MIN_REASON + " đến " + MAX_REASON + " ký tự.");
        }
        return value;
    }

}
