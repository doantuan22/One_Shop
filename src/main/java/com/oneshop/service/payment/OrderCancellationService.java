package com.oneshop.service.payment;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderFulfillmentStatusHistory;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.Payment;
import com.oneshop.entity.PaymentStatus;
import com.oneshop.entity.StockReservation;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.repository.InventoryMovementRepository;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderFulfillmentStatusHistoryRepository;
import com.oneshop.repository.PaymentRepository;
import com.oneshop.repository.StockReservationRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.inventory.StockReservationService;
import com.oneshop.service.inventory.batch.BatchInventoryService;
import com.oneshop.service.promotion.PromotionReleaseService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The single "cancel the whole Order and put the stock back" operation shared by the payment timeout, a verified
 * FAILED, a late collection, the customer's cancel and the Admin resolution (plan 5.3 / BE-05 task 7).
 *
 * <p>Inside the caller's transaction, under the Order lock: lock the Fulfillments (ascending id), refuse unless every
 * part is still {@code CONFIRMED}, release stock holds or restore deducted stock (ascending StoreProduct locks,
 * {@code CANCEL_ORDER} movements only for physical changes), cancel the parts, close pending attempts as FAILED and
 * write the Order status with history. It happens only on the transition into CANCELLED; the guards make a second
 * execution impossible (status check, and a movement check against restoring twice).
 */
@Component
public class OrderCancellationService {

    private final OrderFulfillmentRepository fulfillments;
    private final OrderFulfillmentStatusHistoryRepository fulfillmentHistories;
    private final InventoryService inventory;
    private final InventoryMovementRepository movements;
    private final PaymentRepository payments;
    private final OrderStatusWriter statusWriter;
    private final StockReservationService reservations;
    private final PromotionReleaseService promotions;
    private StockReservationRepository stockReservations;
    private BatchInventoryService batchInventory;

    public OrderCancellationService(OrderFulfillmentRepository fulfillments,
                                    OrderFulfillmentStatusHistoryRepository fulfillmentHistories,
                                    InventoryService inventory, InventoryMovementRepository movements,
                                    PaymentRepository payments, OrderStatusWriter statusWriter,
                                    StockReservationService reservations, PromotionReleaseService promotions) {
        this.promotions = promotions;
        this.reservations = reservations;
        this.fulfillments = fulfillments;
        this.fulfillmentHistories = fulfillmentHistories;
        this.inventory = inventory;
        this.movements = movements;
        this.payments = payments;
        this.statusWriter = statusWriter;
    }

    @Autowired(required = false)
    void setStockReservations(StockReservationRepository stockReservations) {
        this.stockReservations = stockReservations;
    }

    @Autowired(required = false)
    void setBatchInventory(BatchInventoryService batchInventory) {
        this.batchInventory = batchInventory;
    }

    private PaymentLinkCanceller linkCanceller;

    /** Present only with a real gateway: the provider link of a closed attempt is cancelled after the commit. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLinkCanceller(PaymentLinkCanceller linkCanceller) {
        this.linkCanceller = linkCanceller;
    }

    /** Caller holds the order lock. A user cancellation or declined payment is never reopened. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean reopenExpired(Order order, User actor, String note) {
        if (order.getOrderStatus() != OrderStatus.CANCELLED || order.getPaymentStatus() != OrderPaymentStatus.FAILED) {
            return false;
        }
        var parts = fulfillments.findByOrderIdForUpdate(order.getId());
        if (parts.size() != 1 || parts.getFirst().getStatus() != OrderFulfillmentStatus.CANCELLED
                || reservations.consume(order, () -> hasSellableBatches(order) && promotions.restoreForReopen(order))
                        != StockReservationService.Result.CONSUMED_STOCK) {
            return false;
        }
        var part = parts.getFirst();
        var entry = new OrderFulfillmentStatusHistory();
        entry.setFulfillment(part);
        entry.setOldStatus(part.getStatus());
        entry.setNewStatus(OrderFulfillmentStatus.CONFIRMED);
        entry.setChangedBy(actor);
        entry.setNote(OrderStatusWriter.abbreviate(note));
        part.setStatus(OrderFulfillmentStatus.CONFIRMED);
        part.setCancelledAt(null);
        part.setCancelReason(null);
        fulfillmentHistories.save(entry);
        order.setPaymentStatus(OrderPaymentStatus.PAID);
        statusWriter.reconfirmExpired(order, actor, note);
        return true;
    }

    /**
     * @param stockNote        movement note ({@code CANCEL_ORDER}); also the Fulfillment cancel reason
     * @param historyNote      note of the Order status history row
     * @param paymentStatusAfter the {@code orders.payment_status} to leave (UNPAID / FAILED / PAID; a refund changes
     *                           it to REFUNDED afterwards)
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelAndRestore(Order lockedOrder, String stockNote, String historyNote, User actor,
                                 OrderPaymentStatus paymentStatusAfter) {
        cancel(lockedOrder, stockNote, historyNote, actor, paymentStatusAfter, false, false);
    }

    /**
     * D5: an approved cancel request may cancel an Order whose fulfillment already started (PREPARING / PACKED /
     * READY_FOR_PICKUP, or a sibling part still CONFIRMED). Stock was already deducted, so it is restored; parts that
     * already left the shelf (SHIPPING / COMPLETED / FAILED / RETURNING) are still refused.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelApprovedAfterPreparation(Order lockedOrder, String stockNote, String historyNote, User actor,
                                               OrderPaymentStatus paymentStatusAfter) {
        cancel(lockedOrder, stockNote, historyNote, actor, paymentStatusAfter, false, true);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelForTimeout(Order order, String stockNote, String historyNote, User actor) {
        cancel(order, stockNote, historyNote, actor, OrderPaymentStatus.FAILED, true, false);
    }

    private void cancel(Order lockedOrder, String stockNote, String historyNote, User actor,
                        OrderPaymentStatus paymentStatusAfter, boolean timeout, boolean allowPrepared) {
        OrderStatus status = lockedOrder.getOrderStatus();
        if (status == OrderStatus.CANCELLED) {
            throw new BadRequestException("Đơn hàng đã được hủy.");
        }
        List<OrderFulfillment> parts = fulfillments.findByOrderIdForUpdate(lockedOrder.getId());
        for (OrderFulfillment part : parts) {
            OrderFulfillmentStatus partStatus = part.getStatus();
            boolean cancellable = allowPrepared
                    ? partStatus == OrderFulfillmentStatus.CONFIRMED || partStatus == OrderFulfillmentStatus.PREPARING
                        || partStatus == OrderFulfillmentStatus.PACKED
                        || partStatus == OrderFulfillmentStatus.READY_FOR_PICKUP
                        || partStatus == OrderFulfillmentStatus.CANCELLED
                    : partStatus == OrderFulfillmentStatus.CONFIRMED || partStatus == OrderFulfillmentStatus.CANCELLED;
            if (!cancellable) {
                // preparation began (or a part failed after it): never cancel half an Order, never restock a part
                // that left the shelf
                throw new FulfillmentConflictException(allowPrepared
                        ? FulfillmentConflictException.CANCEL_REQUEST_NOT_ALLOWED
                        : FulfillmentConflictException.ORDER_ALREADY_PREPARING,
                        "Cửa hàng đã bắt đầu xử lý đơn hàng nên không thể hủy.");
            }
        }
        var liveIds = parts.stream().filter(p -> p.getStatus() != OrderFulfillmentStatus.CANCELLED)
                .map(OrderFulfillment::getId).toList();
        boolean restored = liveIds.size() == parts.size()
                ? movements.hasRestorationForLockedOrder(lockedOrder.getId())
                : liveIds.isEmpty() || movements.restorationForParts(lockedOrder.getId(), liveIds) != 0;
        if (restored) {
            throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                    "Tồn kho của đơn hàng đã được hoàn trước đó.");
        }

        boolean expired = timeout || (paymentStatusAfter == OrderPaymentStatus.PAID && status != OrderStatus.CONFIRMED
                && !allowPrepared);
        if (!reservations.release(lockedOrder, expired)) {
            inventory.restoreForCancelledOrder(lockedOrder, stockNote, allowPrepared ? actor : null);
        }

        LocalDateTime now = LocalDateTime.now().withNano(0);
        for (OrderFulfillment part : parts) {
            if (part.getStatus() == OrderFulfillmentStatus.CANCELLED) {
                continue;
            }
            OrderFulfillmentStatusHistory entry = new OrderFulfillmentStatusHistory();
            entry.setFulfillment(part);
            entry.setOldStatus(part.getStatus());
            entry.setNewStatus(OrderFulfillmentStatus.CANCELLED);
            entry.setChangedBy(actor);
            entry.setNote(OrderStatusWriter.abbreviate(stockNote));
            part.setStatus(OrderFulfillmentStatus.CANCELLED);
            part.setCancelledAt(now);
            part.setCancelReason(OrderStatusWriter.abbreviate(stockNote));
            fulfillmentHistories.save(entry);
        }
        fulfillments.flush();

        // a still-pending attempt is closed as FAILED (the schema has no CANCELLED / EXPIRED); its gateway reference is
        // kept so that a collection that arrives later can still be matched to it
        for (Payment attempt : payments.findForLockedOrder(lockedOrder.getId())) {
            if (attempt.getStatus() == PaymentStatus.PENDING) {
                attempt.setStatus(PaymentStatus.FAILED);
                attempt.setPaidAt(null);
                attempt.setTransactionCode(MockLedger.reference(attempt.getTransactionCode()));
                if (linkCanceller != null) {
                    linkCanceller.cancelAfterCommit(attempt); // closing a link is not a refund and proves nothing about money
                }
            }
        }
        payments.flush();

        lockedOrder.setPaymentStatus(paymentStatusAfter);
        if (allowPrepared) {
            statusWriter.writeApprovedCancellation(lockedOrder, actor, historyNote);
        } else {
            statusWriter.write(lockedOrder, OrderStatus.CANCELLED, actor, historyNote);
        }
    }

    private boolean hasSellableBatches(Order order) {
        if (stockReservations == null || batchInventory == null) {
            return true;
        }
        for (StockReservation line : stockReservations.findByOrderIdOrderByStoreProductId(order.getId())) {
            Long storeProductId = line.getStoreProductId();
            if (batchInventory.isBatchManaged(storeProductId)
                    && batchInventory.sellableTotal(storeProductId) < line.getQuantity()) {
                return false;
            }
        }
        return true;
    }
}
