package com.oneshop.service.payment;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.Payment;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.PaymentStatus;
import com.oneshop.entity.StockReservation;
import com.oneshop.entity.User;
import com.oneshop.exception.PaymentConflictException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.PaymentRepository;
import com.oneshop.repository.StockReservationRepository;
import com.oneshop.service.PaymentDeadlinePolicy;
import com.oneshop.service.inventory.StockReservationService;
import com.oneshop.service.inventory.StockReservationService.Result;
import com.oneshop.service.inventory.batch.BatchInventoryService;
import com.oneshop.service.payment.payos.PayosMath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The one engine that turns what the gateway says into the state of an ONLINE Order (BE-05 tasks A, B, F). Every
 * entry point takes the Order write lock first, re-reads the payment rows and decides there; nothing is decided from
 * the browser, from the scheduler's moment, or from state read before the lock.
 *
 * <p>Decision table (deadline = {@code created_at + 15 min}, reconciliation deadline = deadline + 15 min):
 *
 * <pre>
 * verification   Order PENDING_PAYMENT / NEEDS_ATTENTION (payment case)
 * SUCCESS             -> consume active or reacquire expired stock; refund if unavailable
 * FAILED              -> CANCELLED + release, payment_status FAILED
 * NOT_PAID            -> before deadline: wait; at/after: CANCELLED + expire
 * UNKNOWN             -> expire stock at deadline, reconcile then escalate to NEEDS_ATTENTION
 * CANCELLED + money   -> reopen only timeout cancellations with sufficient stock; otherwise refund
 * </pre>
 */
@Service
public class PaymentReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconciliationService.class);

    /** What a person's browser asked the demo gateway to enact (never a payment status). */
    public enum SimulatedResult { SUCCESS, FAILED, UNKNOWN }

    public enum Trigger { CUSTOMER_CALLBACK, TIMEOUT_SCAN, CUSTOMER_CANCEL, ADMIN_RECHECK, ADMIN_GATEWAY,
        /** a signature-verified provider webhook */ PROVIDER_WEBHOOK,
        /** the customer came back from the provider's page (display only; the provider is queried) */ CUSTOMER_RETURN }

    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final PaymentGatewayRegistry gateways;
    private final PaymentDeadlinePolicy deadlines;
    private final OrderStatusWriter writer;
    private final OrderCancellationService cancellation;
    private final RefundService refunds;
    private final StockReservationService reservations;
    private StockReservationRepository stockReservations;
    private BatchInventoryService batchInventory;

    public PaymentReconciliationService(OrderRepository orders, PaymentRepository payments, PaymentGatewayRegistry gateways,
                                        PaymentDeadlinePolicy deadlines, OrderStatusWriter writer,
                                        OrderCancellationService cancellation, RefundService refunds,
                                        StockReservationService reservations) {
        this.reservations = reservations;
        this.orders = orders;
        this.payments = payments;
        this.gateways = gateways;
        this.deadlines = deadlines;
        this.writer = writer;
        this.cancellation = cancellation;
        this.refunds = refunds;
    }

    @Autowired(required = false)
    void setStockReservations(StockReservationRepository stockReservations) {
        this.stockReservations = stockReservations;
    }

    @Autowired(required = false)
    void setBatchInventory(BatchInventoryService batchInventory) {
        this.batchInventory = batchInventory;
    }

    // ------------------------------------------------------------------ customer simulation (gateway callback)

    /**
     * The demo gateway enacts a scenario for the customer's own attempt and the backend verifies the ledger. The
     * browser chose a scenario, not a result: {@code paid_at}, the amount and the status come from the server.
     */
    @Transactional
    public PaymentOutcome simulate(String customerEmail, Long orderId, Long paymentId, SimulatedResult scenario) {
        Order order = lockOwnOrder(customerEmail, orderId);
        if (order.getPaymentMethod() != PaymentMethod.ONLINE) {
            throw new PaymentConflictException(PaymentConflictException.NOT_A_PAYMENT_CASE,
                    "Đơn hàng này không sử dụng thanh toán trực tuyến.");
        }
        Payment attempt = payments.findByIdAndOrderId(paymentId, orderId)
                .filter(p -> p.getMethod() == PaymentMethod.ONLINE)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lần thanh toán của đơn hàng này."));
        PaymentGateway gateway = gateways.forAttempt(attempt);
        if (attempt.isRealMoneyGateway() || !gateway.enabled()) {
            throw new PaymentConflictException(PaymentConflictException.GATEWAY_DISABLED,
                    "Cổng thanh toán không được bật trong môi trường này.");
        }
        requireMatchingCollection(order, attempt);
        LocalDateTime now = deadlines.now().withNano(0);
        LedgerState state = MockLedger.stateOf(attempt);

        if (state == LedgerState.SETTLED || order.getPaymentStatus() == OrderPaymentStatus.PAID) {
            return PaymentOutcome.ALREADY_PAID; // duplicate callback: no second SUCCESS, no history
        }
        OrderStatus status = order.getOrderStatus();
        if (attempt.getProvider() != null && attempt.getProvider().isQrMock()
                && (status != OrderStatus.PENDING_PAYMENT || !deadlines.isPayableNow(order)
                || attempt.getExpiresAt() == null || !deadlines.now().isBefore(attempt.getExpiresAt())
                || scenario == SimulatedResult.UNKNOWN)) {
            throw new PaymentConflictException(PaymentConflictException.PAYMENT_NOT_PAYABLE,
                    "Mã QR không còn hiệu lực hoặc kịch bản không hợp lệ.");
        }
        if (status == OrderStatus.CANCELLED) {
            if (scenario == SimulatedResult.SUCCESS) {
                return recordLateCollection(order, attempt, now, null, Trigger.CUSTOMER_CALLBACK);
            }
            return PaymentOutcome.ALREADY_CANCELLED;
        }
        if (status != OrderStatus.PENDING_PAYMENT && status != OrderStatus.NEEDS_ATTENTION) {
            throw new PaymentConflictException(PaymentConflictException.PAYMENT_NOT_PAYABLE,
                    "Đơn hàng không còn chờ thanh toán trực tuyến.");
        }
        switch (state) {
            case IN_DOUBT -> throw new PaymentConflictException(PaymentConflictException.PAYMENT_RECONCILING,
                    "Kết quả thanh toán đang được đối soát; chưa thể thanh toán lại.");
            case AWAITING -> {
                switch (scenario) {
                    case SUCCESS -> gateway.capture(attempt, now);
                    case FAILED -> gateway.decline(attempt);
                    case UNKNOWN -> gateway.markInDoubt(attempt, now);
                }
                payments.saveAndFlush(attempt);
            }
            default -> { /* CAPTURED / DECLINED: the ledger already holds the answer; apply it below */ }
        }
        PaymentOutcome outcome = reconcileLocked(order, Trigger.CUSTOMER_CALLBACK, null);
        if (outcome == PaymentOutcome.AWAITING && MockLedger.stateOf(attempt) == LedgerState.IN_DOUBT) {
            return PaymentOutcome.IN_DOUBT_RECORDED;
        }
        return outcome;
    }

    // ------------------------------------------------------------------ system / admin entry

    /** Re-verifies one Order under its lock (timeout worker, restart recovery). */
    @Transactional
    public PaymentOutcome reconcile(Long orderId, Trigger trigger) {
        Order order = orders.findByIdForUpdate(orderId).orElse(null);
        if (order == null) {
            return PaymentOutcome.NOT_APPLICABLE;
        }
        return reconcileLocked(order, trigger, null);
    }

    // ------------------------------------------------------------------ the engine

    /** Provider unavailable: release only the expired hold, without guessing the payment result. */
    @Transactional
    public void expireStock(Long orderId) {
        orders.findByIdForUpdate(orderId)
                .filter(o -> o.getPaymentMethod() == PaymentMethod.ONLINE && o.getPaymentStatus() == OrderPaymentStatus.UNPAID)
                .filter(o -> !deadlines.now().isBefore(reservations.deadline(o, deadlines.paymentDeadline(o))))
                .ifPresent(o -> reservations.release(o, true));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentOutcome reconcileLocked(Order order, Trigger trigger, User actor) {
        if (order.getPaymentMethod() != PaymentMethod.ONLINE) {
            return PaymentOutcome.NOT_APPLICABLE;
        }
        OrderStatus status = order.getOrderStatus();
        List<Payment> rows = payments.findForLockedOrder(order.getId());
        GatewayVerification verification = verify(order, rows);
        LocalDateTime now = deadlines.now();

        if (status == OrderStatus.CANCELLED) {
            return lateOnCancelled(order, rows, verification, actor, trigger);
        }
        boolean paymentCase = status == OrderStatus.PENDING_PAYMENT
                || (status == OrderStatus.NEEDS_ATTENTION && order.getPaymentStatus() == OrderPaymentStatus.UNPAID);
        if (!paymentCase) {
            if (order.getPaymentStatus() == OrderPaymentStatus.PAID) {
                // money that arrived on another link of an already paid Order is owed back
                if (refunds.requestUnmatchedMoney(order, rows, null) > 0) {
                    writer.audit(order, actor, note("DUPLICATE_PAYMENT", trigger,
                            "kết quả", "nhận thêm tiền trên đơn đã thanh toán; chờ hoàn tiền thủ công"));
                } else if (trigger == Trigger.PROVIDER_WEBHOOK && hasExcessOnCollectedPayos(rows)) {
                    writer.audit(order, actor, note("DUPLICATE_PAYMENT", trigger,
                            "kết quả", "nhận thêm tiền trên cùng link payOS đã thu; cần đối soát hoàn chênh lệch"));
                }
                return PaymentOutcome.ALREADY_PAID;
            }
            return PaymentOutcome.NOT_APPLICABLE;
        }

        LocalDateTime deadline = reservations.deadline(order, deadlines.paymentDeadline(order));
        switch (verification.result()) {
            case SUCCESS -> {
                Payment row = rowOf(rows, verification);
                LocalDateTime at = verification.capturedAt();
                requireMatchingCollection(order, row);
                Result stock = stockReservations != null && batchInventory != null
                        ? reservations.consume(order, () -> hasSellableBatches(order))
                        : reservations.consume(order);
                if (stock == Result.CONSUMED_STOCK || (stock == Result.LEGACY && at != null && at.isBefore(deadline))) {
                    return confirm(order, row, at, actor, trigger, verification);
                }
                return cancelForLatePayment(order, row, at, actor, trigger, verification, deadline);
            }
            case FAILED -> {
                cancellation.cancelAndRestore(order,
                        "Hoàn tồn do thanh toán ONLINE thất bại - Order #" + order.getId(),
                        note("PAYMENT_FAILED", trigger, "ref", verification.reference(),
                                "kết quả", "cổng xác thực thất bại, không thu tiền"),
                        actor, OrderPaymentStatus.FAILED);
                return PaymentOutcome.CANCELLED_PAYMENT_FAILED;
            }
            case NOT_PAID -> {
                if (now.isBefore(deadline)) {
                    return PaymentOutcome.AWAITING;
                }
                if (trigger == Trigger.CUSTOMER_CANCEL) {
                    return PaymentOutcome.AWAITING; // let the caller perform an explicit, non-revivable cancellation
                }
                cancellation.cancelForTimeout(order,
                        "Hoàn tồn do quá hạn thanh toán ONLINE - Order #" + order.getId(),
                        note("PAYMENT_TIMEOUT", trigger, "ref", verification.reference(),
                                "kết quả", "hết hạn, cổng xác nhận chưa thu tiền", "hạn", deadline),
                        actor);
                return PaymentOutcome.CANCELLED_TIMEOUT;
            }
            default -> { // UNKNOWN
                if (now.isBefore(deadline)) {
                    return PaymentOutcome.AWAITING;
                }
                reservations.release(order, true);
                LocalDateTime reconciliationEnd = deadlines.reconciliationDeadline(order);
                if (now.isBefore(reconciliationEnd)) {
                    return PaymentOutcome.RECONCILING;
                }
                if (status == OrderStatus.PENDING_PAYMENT) {
                    writer.write(order, OrderStatus.NEEDS_ATTENTION, actor,
                            note("RECONCILIATION_TIMEOUT", trigger, "ref", verification.reference(),
                                    "kết quả", "UNKNOWN sau cửa sổ đối soát", "hạn", deadline,
                                    "đối soát đến", reconciliationEnd));
                    return PaymentOutcome.NEEDS_ATTENTION;
                }
                return PaymentOutcome.NEEDS_ATTENTION; // already waiting for an administrator
            }
        }
    }

    // ------------------------------------------------------------------ outcomes

    private PaymentOutcome confirm(Order order, Payment row, LocalDateTime at, User actor, Trigger trigger,
                                   GatewayVerification verification) {
        gateways.forAttempt(row).applyCollected(row, at);
        payments.saveAndFlush(row);
        order.setPaymentStatus(OrderPaymentStatus.PAID);
        writer.write(order, OrderStatus.CONFIRMED, actor,
                note("PAYMENT_CONFIRMED", trigger, "ref", verification.reference(),
                        "thu lúc", at, "kết quả", "đã thu, đủ hàng"));
        return PaymentOutcome.CONFIRMED;
    }

    private static void requireMatchingCollection(Order order, Payment row) {
        if (row == null || row.getOrder() == null || !order.getId().equals(row.getOrder().getId())
                || row.getMethod() != PaymentMethod.ONLINE || row.getAmount() == null
                || row.getAmount().compareTo(order.getTotalAmount()) != 0) {
            throw new BadRequestException("Bằng chứng thanh toán không khớp đơn hàng, phương thức hoặc số tiền.");
        }
    }

    private PaymentOutcome cancelForLatePayment(Order order, Payment row, LocalDateTime at, User actor,
                                                Trigger trigger, GatewayVerification verification,
                                                LocalDateTime deadline) {
        if (row != null) {
            // the money is collected: keep it as evidence, never confirm
            gateways.forAttempt(row).applyCollected(row, at == null ? deadlines.now().withNano(0) : at);
            payments.saveAndFlush(row);
        }
        cancellation.cancelAndRestore(order,
                "Hoàn tồn do thanh toán ONLINE sau hạn - Order #" + order.getId(),
                note("LATE_PAYMENT", trigger, "ref", verification.reference(), "thu lúc", at, "hạn", deadline,
                        "kết quả", "thu sau hạn: hủy đơn, hoàn tiền"),
                actor, OrderPaymentStatus.PAID);
        refunds.simulate(order, "Khoản thu sau hạn thanh toán; hoàn tiền");
        return PaymentOutcome.CANCELLED_LATE_PAYMENT;
    }

    /** A collection on a cancelled order, including a provider webhook racing the timeout worker. */
    private PaymentOutcome lateOnCancelled(Order order, List<Payment> rows, GatewayVerification verification,
                                           User actor, Trigger trigger) {
        // a provider (payOS) names the attempt it was paid on; that attempt becomes the Order's one collected payment
        Long collectedId = null;
        if (verification.result() == GatewayVerification.Result.SUCCESS && verification.paymentId() != null) {
            Payment named = rowOf(rows, verification);
            if (named != null && named.getStatus() != PaymentStatus.SUCCESS) {
                requireMatchingCollection(order, named);
                gateways.forAttempt(named).applyCollected(named, verification.capturedAt() != null ? verification.capturedAt()
                        : deadlines.now().withNano(0));
                payments.saveAndFlush(named);
            }
            collectedId = verification.paymentId();
        }
        // money that is not that payment (a partial / excess transfer, a second link) is owed back too
        if (refunds.requestUnmatchedMoney(order, rows, collectedId) > 0) {
            writer.audit(order, actor, note("UNMATCHED_PAYMENT", trigger,
                    "kết quả", "nhận tiền không khớp trên đơn đã hủy; chờ hoàn tiền thủ công"));
        }
        // a CAPTURED (unapplied) attempt on a cancelled Order cannot normally exist; handle it like a late collection
        Payment unapplied = rows.stream().filter(p -> MockLedger.stateOf(p) == LedgerState.CAPTURED).findFirst()
                .orElse(null);
        if (unapplied != null) {
            unapplied.setStatus(PaymentStatus.SUCCESS);
            unapplied.setTransactionCode(MockLedger.reference(unapplied.getTransactionCode()));
            payments.saveAndFlush(unapplied);
        }
        boolean collected = rows.stream().anyMatch(p -> p.getMethod() == PaymentMethod.ONLINE
                && p.getStatus() == PaymentStatus.SUCCESS);
        if (!collected) {
            return PaymentOutcome.ALREADY_CANCELLED;
        }
        if (verification.result() == GatewayVerification.Result.SUCCESS
                && cancellation.reopenExpired(order, actor, note("LATE_PAYMENT_CONFIRMED", trigger,
                        "ref", verification.reference(), "thu lúc", verification.capturedAt()))) {
            return PaymentOutcome.CONFIRMED;
        }
        if (order.getPaymentStatus() != OrderPaymentStatus.REFUNDED) {
            if (order.getPaymentStatus() != OrderPaymentStatus.PAID) {
                order.setPaymentStatus(OrderPaymentStatus.PAID);
                orders.saveAndFlush(order);
            }
            RefundService.Result refund = refunds.simulate(order, "Khoản thu trên đơn đã hủy; hoàn tiền");
            if (refund != RefundService.Result.ALREADY_REQUESTED) { // a repeated check must not repeat the history
                writer.audit(order, actor, note("LATE_PAYMENT", trigger, "ref", verification.reference(),
                        "thu lúc", verification.capturedAt(), "kết quả", "đơn đã hủy, hoàn tiền"));
            }
        }
        return PaymentOutcome.LATE_PAYMENT_REFUNDED;
    }

    private PaymentOutcome recordLateCollection(Order order, Payment attempt, LocalDateTime at, User actor,
                                                Trigger trigger) {
        String reference = MockLedger.reference(attempt.getTransactionCode());
        List<Payment> rows = payments.findForLockedOrder(order.getId());
        boolean recorded = rows.stream().anyMatch(p -> p.getStatus() == PaymentStatus.SUCCESS
                && reference.equals(MockLedger.reference(p.getTransactionCode())));
        if (!recorded) {
            Payment collected = new Payment();
            collected.setOrder(order);
            collected.setMethod(PaymentMethod.ONLINE);
            collected.setProvider(attempt.getProvider());
            collected.setProviderOrderCode(java.util.concurrent.ThreadLocalRandom.current().nextLong(1, 1L << 53));
            collected.setAmount(order.getTotalAmount());
            collected.setStatus(PaymentStatus.SUCCESS);
            collected.setTransactionCode(reference);
            collected.setPaidAt(at.withNano(0));
            payments.saveAndFlush(collected);
        }
        if (!recorded && cancellation.reopenExpired(order, actor, note("LATE_PAYMENT_CONFIRMED", trigger,
                "ref", reference, "thu lúc", at))) {
            return PaymentOutcome.CONFIRMED;
        }
        if (order.getPaymentStatus() != OrderPaymentStatus.REFUNDED) {
            order.setPaymentStatus(OrderPaymentStatus.PAID);
            orders.saveAndFlush(order);
            refunds.simulate(order, "Khoản thu đến sau khi đơn đã hủy; hoàn tiền");
            writer.audit(order, actor, note("LATE_PAYMENT", trigger, "ref", reference, "thu lúc", at,
                    "kết quả", "đơn đã hủy, ghi nhận một lần và hoàn tiền"));
        }
        return PaymentOutcome.LATE_PAYMENT_REFUNDED;
    }

    /** The gateway's current answer for an Order whose lock the caller holds. */
    @Transactional(propagation = Propagation.MANDATORY)
    public GatewayVerification currentVerification(Order lockedOrder) {
        return verify(lockedOrder, payments.findForLockedOrder(lockedOrder.getId()));
    }

    // ------------------------------------------------------------------ helpers

    /** A gateway that cannot answer is UNKNOWN, never FAILED (a timeout is not a decline). */
    private GatewayVerification verify(Order order, List<Payment> rows) {
        try {
            return gateways.verify(order, rows);
        } catch (RuntimeException ex) {
            log.warn("Gateway verification of order {} failed: {}", order.getId(), ex.toString());
            String reference = rows.isEmpty() ? null : MockLedger.reference(rows.get(0).getTransactionCode());
            return GatewayVerification.unknown(reference);
        }
    }

    private Order lockOwnOrder(String email, Long orderId) {
        // PK-only lock first, then ownership: no user join that would lock unrelated rows on MySQL
        Order order = orders.findByIdForUpdate(orderId).orElseThrow(PaymentReconciliationService::notFound);
        if (!order.getUser().getEmail().equals(email)) {
            throw notFound();
        }
        return order;
    }

    private static Payment rowOf(List<Payment> rows, GatewayVerification verification) {
        if (verification.paymentId() != null) { // a provider that names the row (payOS)
            return rows.stream().filter(p -> verification.paymentId().equals(p.getId())
                    && p.getMethod() == PaymentMethod.ONLINE).findFirst().orElse(null);
        }
        String reference = verification.reference();
        return rows.stream().filter(p -> reference != null
                && reference.equals(MockLedger.reference(p.getTransactionCode()))
                && p.getMethod() == PaymentMethod.ONLINE
                && (MockLedger.stateOf(p) == LedgerState.CAPTURED || MockLedger.stateOf(p) == LedgerState.SETTLED))
                .findFirst().orElse(null);
    }

    private boolean hasSellableBatches(Order order) {
        if (stockReservations == null || batchInventory == null) {
            return true;
        }
        // Runs inside StockReservationService.consume after StoreProduct rows are locked, before any deduction.
        for (StockReservation line : stockReservations.findByOrderIdOrderByStoreProductId(order.getId())) {
            Long storeProductId = line.getStoreProductId();
            if (batchInventory.isBatchManaged(storeProductId)
                    && batchInventory.sellableTotal(storeProductId) < line.getQuantity()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasExcessOnCollectedPayos(List<Payment> rows) {
        for (Payment row : rows) {
            if (row.isRealMoneyGateway() && row.getStatus() == PaymentStatus.SUCCESS
                    && row.getProviderAmountPaid() != null) {
                Long expected = PayosMath.exactVnd(row.getAmount());
                if (expected != null && row.getProviderAmountPaid() > expected) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Không tìm thấy đơn hàng của bạn.");
    }

    /** {@code [TAG] nguồn=…; key=value; …} (the schema note is 500 characters; the writer abbreviates). */
    static String note(String tag, Trigger trigger, Object... pairs) {
        StringBuilder text = new StringBuilder("[").append(tag).append("] nguồn=").append(trigger);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                text.append("; ").append(pairs[i]).append('=').append(pairs[i + 1]);
            }
        }
        return text.toString();
    }
}
