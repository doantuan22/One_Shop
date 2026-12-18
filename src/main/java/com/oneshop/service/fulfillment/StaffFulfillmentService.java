package com.oneshop.service.fulfillment;

import com.oneshop.dto.response.FulfillmentDetailResponse;
import com.oneshop.dto.response.FulfillmentHistoryResponse;
import com.oneshop.dto.response.FulfillmentQueueItemResponse;
import com.oneshop.dto.response.OrderItemResponse;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderFulfillmentStatusHistory;
import com.oneshop.entity.OrderItem;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderFulfillmentStatusHistoryRepository;
import com.oneshop.repository.OrderItemRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.OrderTransitionPolicy;
import com.oneshop.service.PaymentDeadlinePolicy;
import com.oneshop.service.PaymentService;
import com.oneshop.service.PickupCodeService;
import com.oneshop.service.StaffStoreScopeService;
import com.oneshop.service.payment.OrderStatusWriter;
import com.oneshop.service.payment.PartialRefundService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Staff operations on Fulfillments (V3-BE-04). The unit of work is one {@code order_fulfillments} row; its Store, not
 * {@code orders.store_id}, decides who may see and change it, and the Store must be one of the Staff's ACTIVE
 * assignments. Staff never change an Order: {@link OrderStatusAggregator} derives it in the same transaction.
 *
 * <p>Write path, always in this order: authorize the Store of the Fulfillment, lock the Order, lock the Fulfillment,
 * re-check the Store on the locked row, check the payment gate and the state machine, apply side effects (pickup code,
 * offline payment collection), write status and history, recompute the Order. Any refusal throws before the first
 * write, or rolls everything back, so a refused step never leaves a half-done change. Nothing here touches
 * {@code store_products} or {@code inventory_movements}: stock was deducted when the Order was created.
 */
@Service
public class StaffFulfillmentService {

    public static final int PAGE_SIZE = 20;
    private static final List<OrderFulfillmentStatus> OPEN_STATUSES = List.of(OrderFulfillmentStatus.CONFIRMED,
            OrderFulfillmentStatus.PREPARING, OrderFulfillmentStatus.PACKED, OrderFulfillmentStatus.SHIPPING,
            OrderFulfillmentStatus.READY_FOR_PICKUP);
    private static final List<OrderFulfillmentStatus> QUEUE_OPEN_STATUSES = List.of(OrderFulfillmentStatus.CONFIRMED,
            OrderFulfillmentStatus.PREPARING, OrderFulfillmentStatus.PACKED, OrderFulfillmentStatus.SHIPPING,
            OrderFulfillmentStatus.READY_FOR_PICKUP, OrderFulfillmentStatus.FAILED, OrderFulfillmentStatus.RETURNING);
    private static final Pattern TRACKING = Pattern.compile("[A-Za-z0-9._\\-]{3,50}");
    private static final LocalDateTime MIN_TIME = LocalDateTime.of(1900, 1, 1, 0, 0);
    private static final LocalDateTime MAX_TIME = LocalDateTime.of(9000, 1, 1, 0, 0);
    private static final int MIN_REASON = 5;
    private static final int MAX_REASON = 500;
    private static final int MAX_RTS_NOTE = 400;
    private static final int CODE_ATTEMPTS = 8;

    private final StaffStoreScopeService scope;
    private final OrderRepository orders;
    private final OrderFulfillmentRepository fulfillments;
    private final OrderFulfillmentStatusHistoryRepository histories;
    private final OrderItemRepository items;
    private final UserRepository users;
    private final PaymentService payments;
    private final PickupCodeService codes;
    private final PickupAttemptLimiter limiter;
    private final OrderStatusAggregator aggregator;
    private final PaymentDeadlinePolicy gate;
    private final OrderTransitionPolicy policy;
    private final InventoryService inventory;
    private final PartialRefundService refunds;
    private final OrderStatusWriter statusWriter;

    public StaffFulfillmentService(StaffStoreScopeService scope, OrderRepository orders,
                                   OrderFulfillmentRepository fulfillments,
                                   OrderFulfillmentStatusHistoryRepository histories, OrderItemRepository items,
                                   UserRepository users, PaymentService payments, PickupCodeService codes,
                                   PickupAttemptLimiter limiter, OrderStatusAggregator aggregator,
                                   PaymentDeadlinePolicy gate, OrderTransitionPolicy policy,
                                   InventoryService inventory, PartialRefundService refunds,
                                   OrderStatusWriter statusWriter) {
        this.scope = scope;
        this.orders = orders;
        this.fulfillments = fulfillments;
        this.histories = histories;
        this.items = items;
        this.users = users;
        this.payments = payments;
        this.codes = codes;
        this.limiter = limiter;
        this.aggregator = aggregator;
        this.gate = gate;
        this.policy = policy;
        this.inventory = inventory;
        this.refunds = refunds;
        this.statusWriter = statusWriter;
    }

    // ------------------------------------------------------------------------------------------------ reads

    @Transactional(readOnly = true)
    public Page<FulfillmentQueueItemResponse> getQueue(FulfillmentQueueFilter filter, int page) {
        // 2-arg entry point: the exact shape the queue page uses without a customer keyword.
        return getQueue(filter, page, null);
    }

    /** Queue of the assigned Stores narrowed by an optional customer keyword (name / e-mail / receiver). */
    @Transactional(readOnly = true)
    public Page<FulfillmentQueueItemResponse> getQueue(FulfillmentQueueFilter filter, int page, String customer) {
        FulfillmentQueueFilter f = filter == null ? FulfillmentQueueFilter.none() : filter;
        List<Long> assigned = scope.getAssignedStoreIds();
        List<Long> storeIds = assigned;
        if (f.storeId() != null) {
            if (!assigned.contains(f.storeId())) {
                throw new AccessDeniedException("Bạn không được phân công tại chi nhánh này.");
            }
            storeIds = List.of(f.storeId());
        }
        Collection<OrderFulfillmentStatus> statuses = f.status() != null ? List.of(f.status())
                : f.openOnly() ? QUEUE_OPEN_STATUSES : List.of(OrderFulfillmentStatus.values());
        Collection<FulfillmentType> types = f.type() != null ? List.of(f.type())
                : List.of(FulfillmentType.values());
        var range = com.oneshop.service.query.SqlDayRange.of(f.from(), f.to());
        LocalDateTime from = f.from() == null ? MIN_TIME : range.fromInclusive();
        LocalDateTime to = f.to() == null ? MAX_TIME : range.toExclusive();
        var words = com.oneshop.service.search.TextSearch.words(customer);
        if (!words.isEmpty()) {
            var matched = fulfillments.searchForStaff(storeIds, statuses, types,
                            f.orderId() == null ? 0L : f.orderId(), from, to, "",
                            org.springframework.data.domain.Pageable.unpaged())
                    .getContent().stream()
                    .filter(row -> com.oneshop.service.search.TextSearch.matchesAll(words, row.getOrder().getUser().getFullName(),
                            row.getOrder().getUser().getEmail(), row.getOrder().getReceiverName(),
                            row.getOrder().getReceiverPhone()))
                    .toList();
            return toQueueItems(com.oneshop.service.search.TextSearch.slice(matched, com.oneshop.service.query.Paging.page(page, PAGE_SIZE)));
        }
        String pattern = likePattern(customer);
        Page<OrderFulfillment> rows = fulfillments.searchForStaff(storeIds, statuses, types,
                f.orderId() == null ? 0L : f.orderId(), from, to,
                pattern, com.oneshop.service.query.Paging.page(page, PAGE_SIZE));
        return toQueueItems(rows);
    }

    /** lower-case contains pattern with ! as the escape character; empty for an empty or blank keyword. */
    private static String likePattern(String customer) {
        var text = customer == null ? "" : customer.trim().toLowerCase();
        if (text.isEmpty()) {
            return "";
        }
        return "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    /** The most recent Fulfillments of the given (already authorized) Stores, for the dashboard. */
    @Transactional(readOnly = true)
    public List<FulfillmentQueueItemResponse> getRecent(Collection<Long> storeIds, int size) {
        if (storeIds == null || storeIds.isEmpty()) {
            return List.of();
        }
        return toQueueItems(fulfillments.searchForStaff(storeIds, QUEUE_OPEN_STATUSES,
                List.of(FulfillmentType.values()), 0L, MIN_TIME, MAX_TIME, com.oneshop.service.query.Paging.page(0, size))).getContent();
    }

    @Transactional(readOnly = true)
    public FulfillmentDetailResponse getFulfillment(Long fulfillmentId) {
        List<Long> assigned = scope.getAssignedStoreIds();
        requireInScope(fulfillmentId, assigned);
        OrderFulfillment f = fulfillments.findByIdAndStoreIdIn(fulfillmentId, assigned)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy phần giao hàng."));
        Order order = f.getOrder();
        List<OrderItem> lines = items.findByFulfillmentIdInOrderByIdAsc(List.of(f.getId()));
        FulfillmentQueueItemResponse summary = toItem(f, lines);
        BigDecimal subtotal = lines.stream().map(OrderItem::getSubtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean collecting = order.getPaymentStatus() == OrderPaymentStatus.UNPAID
                && order.getPaymentMethod() != PaymentMethod.ONLINE
                && summary.actions().stream().anyMatch(FulfillmentAction::isCompletion);
        List<FulfillmentHistoryResponse> history = histories.findByFulfillmentIdOrderByChangedAtAscIdAsc(f.getId())
                .stream().map(h -> new FulfillmentHistoryResponse(h.getOldStatus(), h.getNewStatus(),
                        h.getChangedBy() == null ? "Hệ thống" : h.getChangedBy().getFullName(), redactPickupCode(h.getNote(), f),
                        h.getChangedAt())).toList();
        boolean delivery = f.getFulfillmentType() == FulfillmentType.DELIVERY;
        return new FulfillmentDetailResponse(summary, order.getReceiverPhone(),
                delivery ? order.getShippingAddress() : null, f.getTrackingCode(), f.getPickupCode() != null,
                subtotal, collecting ? order.getTotalAmount() : null, collecting ? order.getTotalAmount() : null,
                redactPickupCode(f.getNote(), f), redactPickupCode(f.getCancelReason(), f), f.getPreparedAt(), f.getPackedAt(), f.getShippedAt(), f.getReadyAt(),
                f.getCompletedAt(), lines.stream().map(i -> new OrderItemResponse(i.getProductName(),
                        i.getUnitPrice(), i.getQuantity(), i.getSubtotal())).toList(), history);
    }

    private static String redactPickupCode(String text, OrderFulfillment fulfillment) {
        String code = fulfillment.getPickupCode();
        return text == null || code == null || code.isBlank() ? text : text.replace(code, "[đã ẩn mã nhận]");
    }

    // ----------------------------------------------------------------------------------------------- writes

    /**
     * @param input tracking code for SHIP (required), pickup code for COMPLETE_PICKUP (required), reason for the
     *              failure/RTS actions, optional note for REDELIVER, or condition ("SEALED"/"OPENED"/"DAMAGED") for
     *              COMPLETE_RTS; ignored otherwise
     */
    @Transactional
    public void perform(Long fulfillmentId, FulfillmentAction action, String input) {
        if (action == null) {
            throw new BadRequestException("Thiếu thao tác xử lý.");
        }
        if (action == FulfillmentAction.COMPLETE_RTS) {
            ParsedRtsInput parsed = parseRtsInput(input);
            confirmRtsReturn(fulfillmentId, parsed.condition(), parsed.note());
            return;
        }
        if (fulfillmentId == null) {
            throw new ResourceNotFoundException("Không tìm thấy phần giao hàng.");
        }
        List<Long> assigned = scope.getAssignedStoreIds(); // fails closed for an unassigned or invalid account
        OrderFulfillmentRepository.FulfillmentKey key = requireInScope(fulfillmentId, assigned);

        // Lock order is Order, then Fulfillment: the same order every other writer (cancel, payment) uses.
        Order order = orders.findByIdForUpdate(key.getOrderId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng."));
        OrderFulfillment f = fulfillments.findByIdForUpdate(fulfillmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy phần giao hàng."));
        if (!f.getOrder().getId().equals(order.getId())) {
            throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                    "Dữ liệu phần giao không nhất quán. Vui lòng tải lại trang.");
        }
        scope.requireAssignedStore(f.getStore().getId()); // the locked row's actual Store, before any write
        User actor = currentStaff();

        requireWorkableForAction(order, action);
        if (!action.appliesTo(f.getFulfillmentType()) || f.getStatus() != action.getFrom()) {
            throw new FulfillmentConflictException(FulfillmentConflictException.STATUS_CHANGED,
                    "Trạng thái phần giao đã thay đổi hoặc không phù hợp với thao tác. Vui lòng tải lại trang.");
        }
        requireMethodMatchesType(order, f);
        if (action.isRecoveryOrRts()) {
            requirePaymentReadyForRecovery(order);
        }

        OrderFulfillmentStatus targetStatus = action.getTo();
        String historyNote = action.getLabel();
        LocalDateTime now = gate.now().withNano(0);
        switch (action) {
            case PREPARE -> f.setPreparedAt(now);
            case PACK -> f.setPackedAt(now);
            case SHIP -> {
                if (f.getDeliveryAttempts() >= f.getMaxDeliveryAttempts()) {
                    throw new FulfillmentConflictException(FulfillmentConflictException.MAX_DELIVERY_ATTEMPTS_EXCEEDED,
                            "Đã vượt quá số lần giao hàng tối đa (" + f.getDeliveryAttempts() + "/"
                                    + f.getMaxDeliveryAttempts() + ").");
                }
                String tracking = requiredTrackingCode(input);
                f.setDeliveryAttempts(f.getDeliveryAttempts() + 1);
                f.setShippedAt(now);
                f.setTrackingCode(tracking);
                historyNote = historyNote + " · Lần giao " + f.getDeliveryAttempts() + "/"
                        + f.getMaxDeliveryAttempts() + " · Mã vận đơn " + tracking;
            }
            case MARK_READY -> {
                if (f.getPickupCode() != null || f.getReadyAt() != null) {
                    throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                            "Thông tin nhận hàng đã tồn tại không nhất quán. Vui lòng tải lại trang.");
                }
                f.setPickupCode(newPickupCode(f.getStore().getId()));
                f.setReadyAt(now);
            }
            case COMPLETE_DELIVERY -> {
                if (order.getPaymentMethod() == PaymentMethod.COD) {
                    payments.recordOfflineCollected(order, f); // before the status changes: it checks SHIPPING
                }
                f.setCompletedAt(now);
            }
            case COMPLETE_PICKUP -> {
                limiter.requireNotLocked(f.getId());
                try {
                    codes.verify(input, f.getPickupCode());
                } catch (BadRequestException wrongCode) {
                    limiter.recordFailure(f.getId());
                    throw wrongCode; // nothing has been written yet; payment is untouched
                }
                if (f.getReadyAt() == null || f.getPickedUpAt() != null) {
                    throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                            "Thông tin nhận hàng không nhất quán. Vui lòng tải lại trang.");
                }
                if (order.getPaymentMethod() == PaymentMethod.PAY_AT_STORE) {
                    payments.recordOfflineCollected(order, f);
                }
                f.setPickedUpAt(now);
                f.setCompletedAt(now);
                limiter.reset(f.getId());
            }
            case FAIL_DELIVERY -> {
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
            case FAIL_PICKUP -> {
                String reason = reason(input);
                f.setNote(reason);
                historyNote = historyNote + " · " + reason;
            }
            case REDELIVER -> {
                if (f.getStore().getStatus() != ActiveStatus.ACTIVE || !f.getStore().isDeliveryEnabled()) {
                    throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                            "Kho/chi nhánh hiện không hoạt động hoặc không hỗ trợ giao hàng.");
                }
                if (!policy.canFulfillmentRedeliver(f.getStatus(), f.getFulfillmentType(),
                        f.getDeliveryAttempts(), f.getMaxDeliveryAttempts())) {
                    throw new FulfillmentConflictException(FulfillmentConflictException.MAX_DELIVERY_ATTEMPTS_EXCEEDED,
                            "Đã đạt số lần giao tối đa (" + f.getDeliveryAttempts() + "/"
                                    + f.getMaxDeliveryAttempts() + "); vui lòng chuyển hoàn kho (RTS).");
                }
                String note = optionalReason(input);
                f.setShippedAt(null);
                f.setTrackingCode(null);
                f.setNote(note);
                historyNote = historyNote + " · Chuẩn bị giao lần " + (f.getDeliveryAttempts() + 1) + "/"
                        + f.getMaxDeliveryAttempts() + (note == null ? "" : " · " + note);
            }
            case START_RTS -> {
                String reason = reason(input);
                f.setNote(reason);
                historyNote = historyNote + " · " + reason;
            }
            case COMPLETE_RTS -> throw new IllegalStateException("Handled above");
        }

        OrderFulfillmentStatusHistory entry = new OrderFulfillmentStatusHistory();
        entry.setFulfillment(f);
        entry.setOldStatus(f.getStatus());
        entry.setNewStatus(targetStatus);
        entry.setChangedBy(actor);
        entry.setNote(OrderStatusWriter.abbreviate(historyNote));
        f.setStatus(targetStatus);
        fulfillments.saveAndFlush(f);
        histories.save(entry);
        settleOrderAfterStep(order, actor, "Tổng hợp từ phần giao #" + f.getId() + ": " + historyNote);
    }

    /**
     * Warehouse staff confirms an RTS (Return To Sender) package arrived back at the warehouse and inspects it.
     * Strictly separate from customer RMA ({@code order_returns}): {@code SEALED} stock is restored to sellable
     * {@code store_products.quantity}, the fulfillment moves {@code RETURNING -> CANCELLED}, the Order becomes
     * {@code CANCELLED}, and a paid {@code ONLINE} Order receives a refund / manual refund request (COD needs none).
     */
    @Transactional
    public void confirmRtsReturn(Long fulfillmentId, OrderReturnCondition condition, String note) {
        if (fulfillmentId == null) {
            throw new ResourceNotFoundException("Không tìm thấy phần giao hàng.");
        }
        if (condition == null) {
            throw new BadRequestException("condition", "Vui lòng chọn tình trạng hàng hoàn về kho.");
        }
        String cleanNote = rtsNote(note, condition);

        List<Long> assigned = scope.getAssignedStoreIds();
        OrderFulfillmentRepository.FulfillmentKey key = requireInScope(fulfillmentId, assigned);

        Order order = orders.findByIdForUpdate(key.getOrderId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy đơn hàng."));
        List<OrderFulfillment> allParts = fulfillments.findByOrderIdForUpdate(order.getId());
        OrderFulfillment f = allParts.stream().filter(p -> p.getId().equals(fulfillmentId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy phần giao hàng."));
        scope.requireAssignedStore(f.getStore().getId());
        User actor = currentStaff();

        requireWorkableForAction(order, FulfillmentAction.COMPLETE_RTS);
        if (f.getFulfillmentType() != FulfillmentType.DELIVERY || f.getStatus() != OrderFulfillmentStatus.RETURNING) {
            throw new FulfillmentConflictException(FulfillmentConflictException.STATUS_CHANGED,
                    "Phần giao không ở trạng thái đang hoàn kho (RETURNING). Vui lòng tải lại trang.");
        }
        requireMethodMatchesType(order, f);
        requirePaymentReadyForRecovery(order);

        if (condition == OrderReturnCondition.SEALED) {
            inventory.restoreForUndeliverableFulfillment(order, f, OrderStatusWriter.abbreviate(
                    "Hoàn tồn RTS (nguyên seal) phần giao #" + f.getId() + " - Order #" + order.getId()), actor);
        }

        LocalDateTime now = gate.now().withNano(0);
        String historyNote = "[RTS_INSPECT][CONDITION:" + condition.name() + "] " + actor.getFullName() + ": "
                + cleanNote;
        OrderFulfillmentStatusHistory entry = new OrderFulfillmentStatusHistory();
        entry.setFulfillment(f);
        entry.setOldStatus(f.getStatus());
        entry.setNewStatus(OrderFulfillmentStatus.CANCELLED);
        entry.setChangedBy(actor);
        entry.setNote(OrderStatusWriter.abbreviate(historyNote));

        f.setStatus(OrderFulfillmentStatus.CANCELLED);
        f.setCancelledAt(now);
        f.setCancelReason(OrderStatusWriter.abbreviate(AdminFulfillmentExceptionService.UNDELIVERABLE_PREFIX + cleanNote));
        f.setNote(OrderStatusWriter.abbreviate(historyNote));
        fulfillments.saveAndFlush(f);
        histories.save(entry);

        PartialRefundService.Result refund = null;
        if (order.getPaymentMethod() == PaymentMethod.ONLINE && order.getPaymentStatus() == OrderPaymentStatus.PAID) {
            refund = refunds.refundUndeliverable(order, f, allParts, actor,
                    "Hoàn tiền RTS: phần giao #" + f.getId() + " hoàn về kho. " + cleanNote);
        }

        String orderNote = "[RTS_COMPLETED] Phần giao #" + f.getId() + " hoàn về kho (" + condition.name() + "): "
                + cleanNote + (refund == null || refund.status() == PartialRefundService.Status.NOT_APPLICABLE ? ""
                : " · hoàn tiền " + refund.total().toPlainString());
        settleOrderAfterStep(order, actor, orderNote);
    }

    /**
     * The generic "hand over" step of the plan: completes a DELIVERY Fulfillment (SHIPPING → COMPLETED) or a
     * STORE_PICKUP Fulfillment (READY_FOR_PICKUP → COMPLETED, pickup code required). Same rules as the two explicit
     * completion actions; the type is read from the Fulfillment, never from the request.
     */
    @Transactional
    public void handover(Long fulfillmentId, String pickupCode) {
        if (fulfillmentId == null) {
            throw new ResourceNotFoundException("Không tìm thấy phần giao hàng.");
        }
        OrderFulfillmentRepository.FulfillmentKey key = requireInScope(fulfillmentId, scope.getAssignedStoreIds());
        if (key.getFulfillmentType() == FulfillmentType.STORE_PICKUP) {
            perform(fulfillmentId, FulfillmentAction.COMPLETE_PICKUP, pickupCode);
        } else {
            perform(fulfillmentId, FulfillmentAction.COMPLETE_DELIVERY, null);
        }
    }

    // ---------------------------------------------------------------------------------------------- helpers

    /** 404 for an unknown id, 403 for a Fulfillment of a Store the Staff is not assigned to. */
    private OrderFulfillmentRepository.FulfillmentKey requireInScope(Long fulfillmentId, Collection<Long> assigned) {
        if (fulfillmentId == null) {
            throw new ResourceNotFoundException("Không tìm thấy phần giao hàng.");
        }
        OrderFulfillmentRepository.FulfillmentKey key = fulfillments.findKeyById(fulfillmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy phần giao hàng."));
        if (!assigned.contains(key.getStoreId())) {
            throw new AccessDeniedException("Bạn không được phân công xử lý phần giao hàng của chi nhánh này.");
        }
        return key;
    }

    private User currentStaff() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return users.findByEmail(auth.getName())
                .filter(u -> u.isActive() && u.getRole().getName() != null && u.getRole().getName().isStaff())
                .orElseThrow(() -> new AccessDeniedException("Tài khoản nhân viên không hợp lệ."));
    }

    /** The payment gate: the Order decides whether any of its Fulfillments may move (DEC-15, DEC-17, DEC-21). */
    private void requireWorkableForAction(Order order, FulfillmentAction action) {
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

    private void requirePaymentReadyForRecovery(Order order) {
        boolean ok = order.getPaymentMethod() == PaymentMethod.ONLINE
                ? order.getPaymentStatus() == OrderPaymentStatus.PAID
                : order.getPaymentStatus() == OrderPaymentStatus.UNPAID;
        if (!ok) {
            throw new FulfillmentConflictException(FulfillmentConflictException.PAYMENT_NOT_VERIFIED,
                    "Trạng thái thanh toán của đơn không phù hợp để giao lại hoặc hoàn kho.");
        }
    }

    private void settleOrderAfterStep(Order order, User actor, String note) {
        if (order.getOrderStatus() == OrderStatus.NEEDS_ATTENTION) {
            OrderStatus target = OrderStatusAggregator.derive(
                    fulfillments.findStatusesByOrderId(order.getId()),
                    order.getPaymentStatus() == OrderPaymentStatus.PAID);
            if (target == null || target == OrderStatus.NEEDS_ATTENTION) {
                statusWriter.audit(order, actor, note);
            } else {
                statusWriter.writeResolved(order, target, actor, note);
            }
            return;
        }
        aggregator.recompute(order, actor, note);
    }

    private String blockedCode(Order order) {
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

    private static String blockedMessage(String code) {
        return switch (code) {
            case FulfillmentConflictException.ORDER_CANCELLED -> "Đơn hàng đã bị hủy; không thể xử lý phần giao.";
            case FulfillmentConflictException.ORDER_NEEDS_ATTENTION ->
                    "Đơn hàng đang chờ quản trị viên xử lý ngoại lệ; chưa thể thao tác.";
            case FulfillmentConflictException.PAYMENT_PENDING ->
                    "Đơn hàng đang chờ thanh toán; chưa thể chuẩn bị hàng.";
            default -> "Thanh toán của đơn hàng chưa được xác nhận; chưa thể xử lý phần giao.";
        };
    }

    private static void requireMethodMatchesType(Order order, OrderFulfillment f) {
        PaymentMethod method = order.getPaymentMethod();
        boolean valid = f.getFulfillmentType() == FulfillmentType.DELIVERY
                ? method == PaymentMethod.COD || method == PaymentMethod.ONLINE
                : method == PaymentMethod.PAY_AT_STORE || method == PaymentMethod.ONLINE;
        if (!valid || order.getFulfillmentType() != f.getFulfillmentType()) {
            throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                    "Phương thức thanh toán không phù hợp với hình thức nhận hàng của phần giao.");
        }
    }

    private String newPickupCode(Long storeId) {
        for (int i = 0; i < CODE_ATTEMPTS; i++) {
            String candidate = codes.generate();
            if (!fulfillments.existsByStoreIdAndPickupCode(storeId, candidate)) {
                return candidate;
            }
        }
        throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                "Chưa tạo được mã nhận hàng. Vui lòng thử lại.");
    }

    private static String requiredTrackingCode(String input) {
        if (input == null || input.isBlank()) {
            throw new BadRequestException("trackingCode", "Vui lòng nhập mã vận đơn khi bàn giao vận chuyển.");
        }
        String value = input.strip();
        if (!TRACKING.matcher(value).matches()) {
            throw new BadRequestException("trackingCode", "Mã vận đơn chỉ gồm 3-50 ký tự chữ, số, '.', '_' hoặc '-'.");
        }
        return value;
    }

    private static String reason(String input) {
        String value = input == null ? "" : input.strip();
        if (value.length() < MIN_REASON || value.length() > MAX_REASON) {
            throw new BadRequestException("reason", "Vui lòng nhập lý do từ " + MIN_REASON + " đến " + MAX_REASON + " ký tự.");
        }
        return value;
    }

    private static String optionalReason(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String value = input.strip();
        if (value.length() > MAX_REASON) {
            throw new BadRequestException("reason", "Ghi chú tối đa " + MAX_REASON + " ký tự.");
        }
        return value;
    }

    private static String rtsNote(String input, OrderReturnCondition condition) {
        if (input == null || input.isBlank()) {
            return "Đã nhận hàng hoàn về kho (" + condition.name() + ")";
        }
        String value = input.strip();
        if (value.length() > MAX_RTS_NOTE) {
            throw new BadRequestException("reason", "Ghi chú kiểm hàng RTS tối đa " + MAX_RTS_NOTE + " ký tự.");
        }
        return value;
    }

    private record ParsedRtsInput(OrderReturnCondition condition, String note) {
    }

    private static ParsedRtsInput parseRtsInput(String input) {
        if (input == null || input.isBlank()) {
            throw new BadRequestException("condition", "Vui lòng chọn tình trạng hàng hoàn về kho.");
        }
        String trimmed = input.strip();
        int sep = trimmed.indexOf(':');
        String condPart = (sep < 0 ? trimmed : trimmed.substring(0, sep)).trim();
        String notePart = sep < 0 ? null : trimmed.substring(sep + 1).trim();
        for (OrderReturnCondition c : OrderReturnCondition.values()) {
            if (c.name().equalsIgnoreCase(condPart)) {
                return new ParsedRtsInput(c, notePart);
            }
        }
        throw new BadRequestException("condition", "Tình trạng hàng hoàn không hợp lệ.");
    }

    private Page<FulfillmentQueueItemResponse> toQueueItems(Page<OrderFulfillment> rows) {
        List<Long> ids = rows.getContent().stream().map(OrderFulfillment::getId).toList();
        Map<Long, List<OrderItem>> byPart = ids.isEmpty() ? Map.of() : items.findByFulfillmentIdInOrderByIdAsc(ids)
                .stream().collect(Collectors.groupingBy(i -> i.getFulfillment().getId(), LinkedHashMap::new,
                        Collectors.toList()));
        return rows.map(f -> toItem(f, byPart.getOrDefault(f.getId(), List.of())));
    }

    private FulfillmentQueueItemResponse toItem(OrderFulfillment f, List<OrderItem> lines) {
        Order order = f.getOrder();
        boolean normalOpen = OPEN_STATUSES.contains(f.getStatus());
        String blockedCode = normalOpen ? blockedCode(order) : null;
        List<FulfillmentAction> actions;
        if (normalOpen) {
            actions = blockedCode != null ? List.of()
                    : Arrays.stream(FulfillmentAction.values())
                    .filter(a -> a.appliesTo(f.getFulfillmentType()) && a.getFrom() == f.getStatus()).toList();
        } else if ((f.getStatus() == OrderFulfillmentStatus.FAILED || f.getStatus() == OrderFulfillmentStatus.RETURNING)
                && f.getFulfillmentType() == FulfillmentType.DELIVERY
                && order.getOrderStatus() != OrderStatus.CANCELLED
                && order.getOrderStatus() != OrderStatus.PENDING_PAYMENT
                && (order.getPaymentMethod() == PaymentMethod.ONLINE
                ? order.getPaymentStatus() == OrderPaymentStatus.PAID
                : order.getPaymentStatus() == OrderPaymentStatus.UNPAID)) {
            actions = Arrays.stream(FulfillmentAction.values())
                    .filter(a -> a.appliesTo(f.getFulfillmentType()) && a.getFrom() == f.getStatus())
                    .filter(a -> a != FulfillmentAction.REDELIVER
                            || policy.canFulfillmentRedeliver(f.getStatus(), f.getFulfillmentType(),
                            f.getDeliveryAttempts(), f.getMaxDeliveryAttempts()))
                    .toList();
        } else {
            actions = List.of();
        }
        return new FulfillmentQueueItemResponse(f.getId(), order.getId(), f.getStore().getId(),
                f.getStore().getName(), f.getFulfillmentType(), f.getStatus(), order.getOrderStatus(),
                order.getPaymentMethod(), order.getPaymentStatus(), order.getUser().getFullName(),
                order.getReceiverName(), lines.size(), lines.stream().mapToInt(OrderItem::getQuantity).sum(),
                f.getAssignedAt(), actions, blockedCode == null ? null : blockedMessage(blockedCode),
                f.getDeliveryAttempts(), f.getMaxDeliveryAttempts());
    }

    /** Open statuses, for counters and tests. */
    public static Set<OrderFulfillmentStatus> openStatuses() {
        return Set.copyOf(OPEN_STATUSES);
    }

    /** First day of a date range filter given as text (invalid text means "no bound"). */
    public static LocalDate parseDate(String text) {
        try {
            if (text == null || text.isBlank()) return null;
            LocalDate date = LocalDate.parse(text.strip());
            // Keep both JDBC bounds representable, including to.plusDays(1); invalid text already means no bound.
            return date.isBefore(MIN_TIME.toLocalDate()) || !date.isBefore(MAX_TIME.toLocalDate()) ? null : date;
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }
}
