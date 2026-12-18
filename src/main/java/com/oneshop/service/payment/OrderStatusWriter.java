package com.oneshop.service.payment;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.OrderStatusHistory;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderStatusHistoryRepository;
import com.oneshop.service.notification.OrderNotificationPublisher;
import com.oneshop.service.promotion.PromotionReleaseService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;

/**
 * The only writer of the payment-domain Order transitions (BE-05). It enforces the allowed edges, writes the status
 * and its history row (actor + note) in the caller's transaction, and never skips the history. The caller holds the
 * Order write lock.
 *
 * <pre>
 * PENDING_PAYMENT -> CONFIRMED | CANCELLED | NEEDS_ATTENTION
 * NEEDS_ATTENTION -> CONFIRMED | CANCELLED     (Admin or a conclusive reconciliation result)
 * CONFIRMED       -> CANCELLED                 (customer cancel before PREPARING)
 * CANCELLED       -> only via reconfirmExpired after reacquiring expired stock
 * </pre>
 */
@Component
public class OrderStatusWriter {

    static final int NOTE_MAX = 500;

    private static final Map<OrderStatus, Set<OrderStatus>> EDGES = Map.of(
            OrderStatus.PENDING_PAYMENT, Set.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED, OrderStatus.NEEDS_ATTENTION),
            OrderStatus.NEEDS_ATTENTION, Set.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED),
            OrderStatus.CONFIRMED, Set.of(OrderStatus.CANCELLED));

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository histories;

    public OrderStatusWriter(OrderRepository orders, OrderStatusHistoryRepository histories) {
        this.orders = orders;
        this.histories = histories;
    }

    /** A cancelled Order gives its promotion use back (setter injection keeps the two-argument constructor usable). */
    private PromotionReleaseService promotionRelease;

    @Autowired(required = false)
    void setPromotionRelease(PromotionReleaseService promotionRelease) {
        this.promotionRelease = promotionRelease;
    }

    private void releasePromotion(Order order, OrderStatus target) {
        if (target == OrderStatus.CANCELLED && promotionRelease != null) {
            promotionRelease.releaseIfCancelled(order);
        }
    }

    /** Setter injection keeps the two-argument constructor usable without a publisher in unit tests. */
    private OrderNotificationPublisher notifications;

    @Autowired(required = false)
    void setOrderNotificationPublisher(OrderNotificationPublisher notifications) {
        this.notifications = notifications;
    }

    private void notifyStatus(Order order, OrderStatus target) {
        if (notifications != null) {
            notifications.publishOrderStatus(order, target);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void write(Order lockedOrder, OrderStatus target, User actor, String note) {
        OrderStatus current = lockedOrder.getOrderStatus();
        if (!EDGES.getOrDefault(current, Set.of()).contains(target)) {
            throw new BadRequestException("Chuyển trạng thái đơn hàng không hợp lệ: " + current + " → " + target + ".");
        }
        persist(lockedOrder, target, actor, note);
    }

    /**
     * D5: an approved customer cancel request after preparation started moves a PROCESSING (or still CONFIRMED)
     * Order to CANCELLED, restoring stock / releasing the voucher in the same caller transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void writeApprovedCancellation(Order lockedOrder, User actor, String note) {
        OrderStatus current = lockedOrder.getOrderStatus();
        if (current != OrderStatus.PROCESSING && current != OrderStatus.CONFIRMED) {
            throw new BadRequestException("Chuyển trạng thái đơn hàng không hợp lệ: " + current + " → CANCELLED.");
        }
        persist(lockedOrder, OrderStatus.CANCELLED, actor, note);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void reconfirmExpired(Order order, User actor, String note) {
        if (order.getOrderStatus() != OrderStatus.CANCELLED
                || order.getPaymentStatus() != com.oneshop.entity.OrderPaymentStatus.PAID) {
            throw new IllegalStateException("Expected paid timeout cancellation");
        }
        persist(order, OrderStatus.CONFIRMED, actor, note);
    }

    private void persist(Order lockedOrder, OrderStatus target, User actor, String note) {
        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(lockedOrder);
        history.setOldStatus(lockedOrder.getOrderStatus());
        history.setNewStatus(target);
        history.setChangedBy(actor);
        history.setNote(abbreviate(note));
        lockedOrder.setOrderStatus(target);
        orders.saveAndFlush(lockedOrder);
        histories.save(history);
        releasePromotion(lockedOrder, target);
        notifyStatus(lockedOrder, target);
    }

    /**
     * OPEN-10: an Administrator has resolved the last FAILED Fulfillment, so the Order leaves NEEDS_ATTENTION for the
     * status its Fulfillments now derive (never an arbitrary one: the target comes from the aggregation rule, and
     * only these edges exist).
     */
    private static final Set<OrderStatus> RESOLVED_TARGETS = Set.of(OrderStatus.CONFIRMED, OrderStatus.PROCESSING,
            OrderStatus.SHIPPING, OrderStatus.PARTIALLY_COMPLETED, OrderStatus.COMPLETED, OrderStatus.CANCELLED);

    @Transactional(propagation = Propagation.MANDATORY)
    public void writeResolved(Order lockedOrder, OrderStatus target, User actor, String note) {
        if (lockedOrder.getOrderStatus() != OrderStatus.NEEDS_ATTENTION || !RESOLVED_TARGETS.contains(target)) {
            throw new BadRequestException("Chuyển trạng thái đơn hàng không hợp lệ: " + lockedOrder.getOrderStatus() + " → " + target + ".");
        }
        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(lockedOrder);
        history.setOldStatus(lockedOrder.getOrderStatus());
        history.setNewStatus(target);
        history.setChangedBy(actor);
        history.setNote(abbreviate(note));
        lockedOrder.setOrderStatus(target);
        orders.saveAndFlush(lockedOrder);
        histories.save(history);
        releasePromotion(lockedOrder, target);
        notifyStatus(lockedOrder, target);
    }

    /** An audit row for an action that changed no status (for example an Admin re-check that found nothing new). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void audit(Order lockedOrder, User actor, String note) {
        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(lockedOrder);
        history.setOldStatus(lockedOrder.getOrderStatus());
        history.setNewStatus(lockedOrder.getOrderStatus());
        history.setChangedBy(actor);
        history.setNote(abbreviate(note));
        histories.save(history);
    }

    /** {@code note} is 500 characters in the schema; evidence beyond that is abbreviated, never an error. */
    public static String abbreviate(String note) {
        if (note == null) {
            return null;
        }
        return note.length() <= NOTE_MAX ? note : note.substring(0, NOTE_MAX - 1) + "…";
    }
}
