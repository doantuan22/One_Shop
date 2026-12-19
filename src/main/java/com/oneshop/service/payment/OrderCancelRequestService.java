package com.oneshop.service.payment;

import com.oneshop.dto.response.OrderCancelRequestResponse;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderCancelRequest;
import com.oneshop.entity.OrderCancelRequestStatus;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.exception.PaymentConflictException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.OrderCancelRequestRepository;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.StaffStoreScopeService;
import com.oneshop.service.notification.OrderNotificationPublisher;
import com.oneshop.service.query.Paging;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * D5: after a Store started preparing (PREPARING / PACKED / READY_FOR_PICKUP) a customer can no longer self-cancel;
 * instead the customer files one {@code CANCEL_REQUESTED} request per Order. A manager, admin or eligible CS agent (never the
 * requester, four-eyes) approves or rejects it. Approval cancels the Order, restores stock, releases a promotion use
 * through {@link OrderStatusWriter}/{@code PromotionReleaseService}, and for a paid ONLINE Order requests a full refund.
 */
@Service
public class OrderCancelRequestService {

    public enum Decision { APPROVED, ALREADY_APPROVED, REJECTED, ALREADY_REJECTED }

    private static final int PAGE_SIZE = 20;
    private static final int MAX_TEXT = 500;
    private static final String DEFAULT_REASON = "Khách yêu cầu hủy đơn hàng";
    /**
     * The Order may still be cancelled after preparation started: parts that already left the shelf
     * (SHIPPING, COMPLETED, FAILED, RETURNING) are never accepted.
     */
    private static final Set<OrderFulfillmentStatus> CANCELLABLE_PARTS = EnumSet.of(
            OrderFulfillmentStatus.CONFIRMED, OrderFulfillmentStatus.PREPARING, OrderFulfillmentStatus.PACKED,
            OrderFulfillmentStatus.READY_FOR_PICKUP);
    private static final Set<OrderFulfillmentStatus> STARTED_PARTS = EnumSet.of(
            OrderFulfillmentStatus.PREPARING, OrderFulfillmentStatus.PACKED, OrderFulfillmentStatus.READY_FOR_PICKUP);

    private final OrderCancelRequestRepository requests;
    private final OrderRepository orders;
    private final OrderFulfillmentRepository fulfillments;
    private final UserRepository users;
    private final OrderCancellationService cancellation;
    private final RefundService refunds;
    private final Clock clock;
    private final StaffStoreScopeService scope;

    public OrderCancelRequestService(OrderCancelRequestRepository requests, OrderRepository orders,
                                     OrderFulfillmentRepository fulfillments, UserRepository users,
                                     OrderCancellationService cancellation, RefundService refunds, Clock clock,
                                     StaffStoreScopeService scope) {
        this.scope = scope;
        this.requests = requests;
        this.orders = orders;
        this.fulfillments = fulfillments;
        this.users = users;
        this.cancellation = cancellation;
        this.refunds = refunds;
        this.clock = clock;
    }

    private OrderNotificationPublisher notifications;

    @Autowired(required = false)
    void setOrderNotificationPublisher(OrderNotificationPublisher notifications) {
        this.notifications = notifications;
    }

    // ------------------------------------------------------------------ customer

    @Transactional
    public OrderCancelRequestResponse request(String customerEmail, Long orderId, String reason) {
        User customer = requireCustomer(customerEmail);
        if (orderId == null) {
            throw notFound();
        }
        Order order = orders.findByIdForUpdate(orderId)
                .filter(o -> o.getUser().getId().equals(customer.getId()))
                .orElseThrow(OrderCancelRequestService::notFound);
        if (order.getOrderStatus() == OrderStatus.CANCELLED) {
            throw new FulfillmentConflictException(FulfillmentConflictException.ORDER_CANCELLED,
                    "Đơn hàng đã được hủy.");
        }
        List<OrderFulfillment> parts = fulfillments.findByOrderIdForUpdate(orderId);
        Optional<OrderCancelRequest> pending = requests.findFirstByOrderIdAndStatusOrderByIdDesc(orderId,
                OrderCancelRequestStatus.CANCEL_REQUESTED);
        if (pending.isPresent()) {
            return toResponse(pending.get());
        }
        if (!requestable(parts)) {
            throw new FulfillmentConflictException(FulfillmentConflictException.CANCEL_REQUEST_NOT_ALLOWED,
                    "Chỉ gửi được yêu cầu hủy khi đơn đang được cửa hàng chuẩn bị hoặc đã đóng gói.");
        }
        OrderCancelRequest row = new OrderCancelRequest();
        row.setOrder(order);
        row.setRequestedBy(customer);
        row.setStatus(OrderCancelRequestStatus.CANCEL_REQUESTED);
        row.setReason(reasonText(reason, DEFAULT_REASON));
        row.setRequestedAt(LocalDateTime.now(clock).withNano(0));
        requests.saveAndFlush(row);
        return toResponse(row);
    }

    @Transactional(readOnly = true)
    public Optional<OrderCancelRequestResponse> latestForCustomer(String customerEmail, Long orderId) {
        User customer = requireCustomer(customerEmail);
        if (orderId == null || orders.findByIdAndUserId(orderId, customer.getId()).isEmpty()) {
            return Optional.empty();
        }
        return requests.findFirstByOrderIdOrderByIdDesc(orderId).map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public boolean canRequest(String customerEmail, Long orderId) {
        User customer = requireCustomer(customerEmail);
        if (orderId == null) {
            return false;
        }
        Optional<Order> order = orders.findByIdAndUserId(orderId, customer.getId());
        if (order.isEmpty() || order.get().getOrderStatus() == OrderStatus.CANCELLED) {
            return false;
        }
        if (requests.findFirstByOrderIdAndStatusOrderByIdDesc(orderId, OrderCancelRequestStatus.CANCEL_REQUESTED)
                .isPresent()) {
            return false;
        }
        return requestable(fulfillments.findByOrderIdOrderByAssignedAtAscIdAsc(orderId));
    }

    // ------------------------------------------------------------------ decisions

    @Transactional
    public Decision approve(Long requestId, String actorEmail, String note) {
        User actor = requireDecider(actorEmail);
        if (requestId == null) {
            throw notFoundRequest();
        }
        Long orderId = requests.findOrderIdById(requestId).orElseThrow(OrderCancelRequestService::notFoundRequest);
        Order order = orders.findByIdForUpdate(orderId)
                .orElseThrow(OrderCancelRequestService::notFoundRequest);
        OrderCancelRequest request = requests.findByIdForUpdate(requestId)
                .orElseThrow(OrderCancelRequestService::notFoundRequest);
        if (!request.getOrder().getId().equals(order.getId())) {
            throw new FulfillmentConflictException(FulfillmentConflictException.INCONSISTENT_FULFILLMENT,
                    "Yêu cầu hủy không thuộc đơn hàng cần duyệt.");
        }
        List<OrderFulfillment> parts = fulfillments.findByOrderIdForUpdate(orderId);
        if (actor.getRole().getName() == RoleName.WAREHOUSE_MANAGER) {
            checkParts(request, parts);
        }
        if (actor.getRole().getName() == RoleName.CS_AGENT && !csApprovable(order)) {
            throw new AccessDeniedException("CSKH chỉ được duyệt hủy đơn trả khi nhận hàng hoặc tại cửa hàng chưa thu tiền.");
        }
        if (request.getStatus() == OrderCancelRequestStatus.APPROVED) {
            return Decision.ALREADY_APPROVED;
        }
        if (request.getStatus() == OrderCancelRequestStatus.REJECTED) {
            throw new FulfillmentConflictException(FulfillmentConflictException.CANCEL_REQUEST_ALREADY_DECIDED,
                    "Yêu cầu hủy đơn đã bị từ chối.");
        }
        requireFourEyes(actor, request);
        if (order.getOrderStatus() == OrderStatus.CANCELLED) {
            throw new FulfillmentConflictException(FulfillmentConflictException.ORDER_CANCELLED,
                    "Đơn hàng đã được hủy.");
        }
        if (!requestable(parts)) {
            throw new FulfillmentConflictException(FulfillmentConflictException.CANCEL_REQUEST_NOT_ALLOWED,
                    "Đơn hàng không còn ở trạng thái có thể hủy sau khi chuẩn bị hàng.");
        }
        OrderPaymentStatus paymentStatusAfter = order.getPaymentStatus();
        if (order.getPaymentMethod() == PaymentMethod.ONLINE) {
            if (paymentStatusAfter != OrderPaymentStatus.PAID) {
                throw new PaymentConflictException(PaymentConflictException.PAYMENT_NOT_PAYABLE,
                        "Đơn hàng trực tuyến chưa có thanh toán thành công để hoàn tiền.");
            }
        } else if (paymentStatusAfter != OrderPaymentStatus.UNPAID) {
            throw new PaymentConflictException(PaymentConflictException.PAYMENT_NOT_PAYABLE,
                    "Đơn hàng đã thu tiền khi đang chuẩn bị nên không thể hủy theo luồng này.");
        }
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        cancellation.cancelApprovedAfterPreparation(order,
                "Hoàn tồn do duyệt yêu cầu hủy đơn - Order #" + orderId,
                "Duyệt yêu cầu hủy đơn sau khi cửa hàng bắt đầu chuẩn bị hàng", actor, paymentStatusAfter);
        if (order.getPaymentMethod() == PaymentMethod.ONLINE && paymentStatusAfter == OrderPaymentStatus.PAID) {
            refunds.simulate(order, "Hủy đơn sau khi duyệt yêu cầu hủy; hoàn tiền toàn phần");
        }
        request.setStatus(OrderCancelRequestStatus.APPROVED);
        request.setDecidedBy(actor);
        request.setDecidedAt(now);
        request.setDecisionNote(noteText(note));
        requests.saveAndFlush(request);
        if (notifications != null) {
            notifications.publishCancelRequestDecision(order, OrderCancelRequestStatus.APPROVED);
        }
        return Decision.APPROVED;
    }

    @Transactional
    public Decision reject(Long requestId, String actorEmail, String note) {
        User actor = requireDecider(actorEmail);
        if (requestId == null) {
            throw notFoundRequest();
        }
        Long orderId = requests.findOrderIdById(requestId).orElseThrow(OrderCancelRequestService::notFoundRequest);
        Order order = orders.findByIdForUpdate(orderId).orElseThrow(OrderCancelRequestService::notFoundRequest);
        OrderCancelRequest request = requests.findByIdForUpdate(requestId)
                .orElseThrow(OrderCancelRequestService::notFoundRequest);
        if (actor.getRole().getName() == RoleName.WAREHOUSE_MANAGER) {
            checkParts(request, fulfillments.findByOrderIdForUpdate(orderId));
        }
        if (request.getStatus() == OrderCancelRequestStatus.REJECTED) {
            return Decision.ALREADY_REJECTED;
        }
        if (request.getStatus() == OrderCancelRequestStatus.APPROVED) {
            throw new FulfillmentConflictException(FulfillmentConflictException.CANCEL_REQUEST_ALREADY_DECIDED,
                    "Yêu cầu hủy đơn đã được duyệt.");
        }
        requireFourEyes(actor, request);
        request.setStatus(OrderCancelRequestStatus.REJECTED);
        request.setDecidedBy(actor);
        request.setDecidedAt(LocalDateTime.now(clock).withNano(0));
        request.setDecisionNote(noteText(note));
        requests.saveAndFlush(request);
        if (notifications != null) {
            notifications.publishCancelRequestDecision(order, OrderCancelRequestStatus.REJECTED);
        }
        return Decision.REJECTED;
    }

    // ------------------------------------------------------------------ reads

    public record CsRequest(Long id, Long orderId, String reason, LocalDateTime requestedAt, boolean canApprove) {}

    @Transactional(readOnly = true)
    public Page<CsRequest> pendingForCs(int page) {
        return requests.search(OrderCancelRequestStatus.CANCEL_REQUESTED, Paging.page(page, PAGE_SIZE))
                .map(r -> new CsRequest(r.getId(), r.getOrder().getId(), r.getReason(), r.getRequestedAt(),
                        csApprovable(r.getOrder())));
    }

    private static boolean csApprovable(Order order) {
        return (order.getPaymentMethod() == PaymentMethod.COD || order.getPaymentMethod() == PaymentMethod.PAY_AT_STORE)
                && order.getPaymentStatus() == OrderPaymentStatus.UNPAID;
    }

    @Transactional(readOnly = true)
    public Page<OrderCancelRequestResponse> list(OrderCancelRequestStatus status, int page) {
        if (warehouseManager()) {
            return requests.searchScoped(status, scope.getAssignedStoreIds(), Paging.page(page, PAGE_SIZE))
                    .map(this::toResponse);
        }
        return requests.search(status, Paging.page(page, PAGE_SIZE)).map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public OrderCancelRequestResponse get(Long id) {
        var request = requests.findById(id).orElseThrow(OrderCancelRequestService::notFoundRequest);
        if (warehouseManager()) {
            checkParts(request, fulfillments.findByOrderIdOrderByAssignedAtAscIdAsc(request.getOrder().getId()));
        }
        return toResponse(request);
    }

    @Transactional(readOnly = true)
    public long pendingCount() {
        if (warehouseManager()) {
            return requests.countScoped(OrderCancelRequestStatus.CANCEL_REQUESTED, scope.getAssignedStoreIds());
        }
        return requests.countByStatus(OrderCancelRequestStatus.CANCEL_REQUESTED);
    }

    private static boolean warehouseManager() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> RoleName.WAREHOUSE_MANAGER.authority().equals(a.getAuthority()));
    }

    private void checkParts(OrderCancelRequest request, List<OrderFulfillment> parts) {
        var stores = scope.getAssignedStoreIds();
        var relevant = parts.stream().filter(p -> request.getStatus() == OrderCancelRequestStatus.APPROVED
                || p.getStatus() != OrderFulfillmentStatus.CANCELLED).toList();
        if (relevant.isEmpty() || relevant.stream().anyMatch(p -> !stores.contains(p.getStore().getId()))) {
            throw new AccessDeniedException("Đơn hàng ngoài phạm vi kho được phân công.");
        }
    }

    // ------------------------------------------------------------------ rules

    private static boolean requestable(List<OrderFulfillment> parts) {
        if (parts == null || parts.isEmpty()) {
            return false;
        }
        boolean started = false;
        boolean live = false;
        for (OrderFulfillment part : parts) {
            if (part.getStatus() == OrderFulfillmentStatus.CANCELLED) {
                continue;
            }
            live = true;
            if (!CANCELLABLE_PARTS.contains(part.getStatus())) {
                return false;
            }
            if (STARTED_PARTS.contains(part.getStatus())) {
                started = true;
            }
        }
        return live && started;
    }

    private OrderCancelRequestResponse toResponse(OrderCancelRequest row) {
        return new OrderCancelRequestResponse(row.getId(), row.getOrder().getId(), row.getStatus(), row.getReason(),
                row.getRequestedBy() == null ? null : row.getRequestedBy().getFullName(), row.getRequestedAt(),
                row.getDecidedBy() == null ? null : row.getDecidedBy().getFullName(), row.getDecidedAt(),
                row.getDecisionNote());
    }

    private User requireCustomer(String email) {
        return users.findByEmail(email)
                .filter(u -> u.isActive() && u.getRole().getName() == RoleName.CUSTOMER)
                .orElseThrow(() -> new AccessDeniedException("Tài khoản khách hàng không hợp lệ."));
    }

    /** CS approval also requires the locked order to be offline and unpaid. */
    private User requireDecider(String email) {
        User actor = users.findByEmail(email)
                .filter(u -> u.isActive() && u.getRole() != null
                        && (u.getRole().getName() == RoleName.WAREHOUSE_MANAGER
                        || u.getRole().getName() == RoleName.CS_AGENT
                        || u.getRole().getName() == RoleName.ADMIN))
                .orElseThrow(() -> new AccessDeniedException(
                        "Tài khoản không được xử lý yêu cầu hủy đơn."));
        boolean warehouse = warehouseManager();
        if (warehouse != (actor.getRole().getName() == RoleName.WAREHOUSE_MANAGER)
                || (warehouse && !actor.getEmail().equalsIgnoreCase(
                        SecurityContextHolder.getContext().getAuthentication().getName()))) {
            throw new AccessDeniedException("Tài khoản quản lý kho không hợp lệ.");
        }
        return actor;
    }

    private static void requireFourEyes(User actor, OrderCancelRequest request) {
        if (request.getRequestedBy() != null && actor.getId() != null
                && actor.getId().equals(request.getRequestedBy().getId())) {
            throw new AccessDeniedException("Người duyệt phải khác người gửi yêu cầu hủy đơn.");
        }
    }

    private static String reasonText(String reason, String fallback) {
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) {
            text = fallback;
        }
        if (text.length() > MAX_TEXT) {
            throw new BadRequestException("reason", "Lý do tối đa 500 ký tự.");
        }
        return text;
    }

    private static String noteText(String note) {
        if (note == null) {
            return null;
        }
        String text = note.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > MAX_TEXT) {
            throw new BadRequestException("note", "Ghi chú tối đa 500 ký tự.");
        }
        return text;
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Không tìm thấy đơn hàng của bạn.");
    }

    private static ResourceNotFoundException notFoundRequest() {
        return new ResourceNotFoundException("Không tìm thấy yêu cầu hủy đơn hàng.");
    }
}
