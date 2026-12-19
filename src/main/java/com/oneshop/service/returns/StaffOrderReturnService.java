package com.oneshop.service.returns;

import com.oneshop.dto.response.StaffReturnItemResponse;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderReturn;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.OrderReturnImage;
import com.oneshop.entity.OrderReturnItem;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.entity.ReturnDisposition;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderReturnItemRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.StaffStoreScopeService;
import com.oneshop.service.inventory.batch.BatchReturnService;
import com.oneshop.service.notification.OrderNotificationPublisher;
import com.oneshop.service.payment.PartialRefundService;
import com.oneshop.service.query.Paging;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Staff receive their own lines. After all receipts, each inspection records a condition.
 * The final inspection and refund request share the Order lock and transaction.
 */
@Service
@PreAuthorize("hasAnyRole('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF')")
@Transactional(readOnly = true)
public class StaffOrderReturnService {

    public static final int MAX_NOTE = 400;

    private final OrderReturnItemRepository items;
    private final OrderRepository orders;
    private final UserRepository users;
    private final StaffStoreScopeService scope;
    private final InventoryService inventory;
    private final BatchReturnService batchReturns;
    private final Clock clock;
    private final PartialRefundService refunds;

    public StaffOrderReturnService(OrderReturnItemRepository items, OrderRepository orders, UserRepository users,
                                   StaffStoreScopeService scope, InventoryService inventory, Clock clock,
                                   PartialRefundService refunds, BatchReturnService batchReturns) {
        this.items = items;
        this.orders = orders;
        this.users = users;
        this.scope = scope;
        this.inventory = inventory;
        this.batchReturns = batchReturns;
        this.clock = clock;
        this.refunds = refunds;
    }

    private OrderNotificationPublisher notifications;

    @Autowired(required = false)
    void setOrderNotificationPublisher(OrderNotificationPublisher notifications) {
        this.notifications = notifications;
    }

    /** @param disposition PENDING for lines waiting for a decision, another value for that outcome, null for all */
    public Page<StaffReturnItemResponse> list(ReturnDisposition disposition, int page) {
        return items.findForStores(scope.getAssignedStoreIds(), disposition, Paging.page(page, 20)).map(this::view);
    }

    /** Lines of approved returns still waiting for the Staff of the assigned Stores. */
    public long waitingCount() {
        return items.countWaitingForStores(scope.getAssignedStoreIds());
    }

    @Transactional
    public StaffReturnItemResponse receive(Long returnItemId, String staffEmail) {
        User staff = requireStaff(staffEmail);
        OrderReturnItem item = lockItem(returnItemId);
        OrderReturn request = item.getOrderReturn();
        if (request.getStatus() != OrderReturnStatus.APPROVED || item.getReceivedAt() != null) {
            throw new BadRequestException("Không thể nhận dòng hàng này.");
        }
        item.receive(staff, LocalDateTime.now(clock).withNano(0));
        items.flush();
        if (!items.existsByOrderReturnIdAndReceivedAtIsNull(request.getId())) {
            request.setStatus(OrderReturnStatus.RECEIVED);
            if (notifications != null) {
                notifications.publishReturnStatus(request.getOrder(), request.getId(), OrderReturnStatus.RECEIVED);
            }
        }
        return view(item);
    }

    private OrderReturnItem lockItem(Long id) {
        Long orderId = items.findOrderIdById(id).orElseThrow(StaffOrderReturnService::notFound);
        orders.findByIdForUpdate(orderId).orElseThrow(StaffOrderReturnService::notFound);
        OrderReturnItem item = items.findByIdForUpdate(id).orElseThrow(StaffOrderReturnService::notFound);
        scope.requireAssignedStore(item.getStore().getId());
        return item;
    }

    @Transactional
    public StaffReturnItemResponse inspect(Long returnItemId, OrderReturnCondition condition, boolean reject,
                                           String note, String staffEmail) {
        if (condition == null) {
            throw new BadRequestException("condition", "Vui lòng chọn tình trạng hàng.");
        }
        String cleanNote = note == null ? "" : note.trim();
        if (cleanNote.length() > MAX_NOTE || (reject && cleanNote.length() < AdminOrderReturnService.MIN_NOTE)) {
            throw new BadRequestException("note", "Vui lòng kiểm tra ghi chú.");
        }
        User staff = requireStaff(staffEmail);
        OrderReturnItem item = lockItem(returnItemId);
        OrderReturn request = item.getOrderReturn();
        Order order = request.getOrder();
        if (item.getDisposition() != ReturnDisposition.PENDING) {
            throw new FulfillmentConflictException(FulfillmentConflictException.RETURN_ALREADY_HANDLED,
                    "Dòng hàng hoàn này đã được xử lý trước đó; không có thay đổi nào được thực hiện lại.");
        }
        if (request.getStatus() != OrderReturnStatus.RECEIVED || item.getReceivedAt() == null) {
            throw new BadRequestException("Cần nhận đủ hàng trước khi kiểm tra.");
        }

        LocalDateTime now = LocalDateTime.now(clock).withNano(0);
        // A rejected return is never put back into sellable stock, even when the goods still look sealed.
        ReturnDisposition target = condition == OrderReturnCondition.SEALED && !reject
                ? ReturnDisposition.RESTOCKED : ReturnDisposition.DISPOSED;
        item.setCondition(condition);
        item.setDisposition(target);
        item.setHandledBy(staff);
        item.setHandledAt(now);
        item.setHandleNote(cleanNote.isEmpty() ? null : cleanNote);
        items.saveAndFlush(item);

        if (target == ReturnDisposition.RESTOCKED) {
            String stockNote = "Nhập lại kho do khách trả hàng - Order #" + order.getId() + " (yêu cầu trả hàng #"
                    + request.getId() + ")" + (cleanNote.isEmpty() ? "" : ": " + cleanNote);
            inventory.restoreReturnedItem(order, item.getStoreProduct().getId(), item.getStore().getId(),
                    item.getQuantity(), staff, stockNote.length() > 500 ? stockNote.substring(0, 500) : stockNote);
        } else if (!reject || condition != OrderReturnCondition.SEALED) {
            batchReturns.quarantine(order.getId(), item.getStoreProduct().getId(), item.getStore().getId(),
                    item.getQuantity(), condition);
        }
        if (items.countByOrderReturnIdAndDisposition(request.getId(), ReturnDisposition.PENDING) == 0) {
            request.setStatus(OrderReturnStatus.INSPECTED);
            request.setInspectedAt(now);
            items.flush();
            if (reject) {
                request.setReviewNote(cleanNote);
                request.setStatus(OrderReturnStatus.REJECTED);
                if (notifications != null) {
                    notifications.publishReturnStatus(order, request.getId(), OrderReturnStatus.REJECTED);
                }
            } else {
                refunds.refundReturn(order, request, "Hoàn tiền hàng trả lại - yêu cầu trả hàng #" + request.getId());
                if (notifications != null && request.getStatus() == OrderReturnStatus.INSPECTED) {
                    notifications.publishReturnStatus(order, request.getId(), OrderReturnStatus.INSPECTED);
                }
            }
        } else if (reject) {
            throw new BadRequestException("Chỉ từ chối sau khi kiểm tra đủ hàng.");
        }
        return view(item);
    }

    // ------------------------------------------------------------------ helpers

    private StaffReturnItemResponse view(OrderReturnItem item) {
        OrderReturn request = item.getOrderReturn();
        return new StaffReturnItemResponse(item.getId(), request.getId(), request.getOrder().getId(),
                item.getStore().getName(), item.getProductName(), item.getStoreProduct().getProduct().getSku(),
                item.getQuantity(), item.getSubtotal(), item.getStoreProduct().getQuantity(), request.getReason(),
                request.getImages().stream().map(OrderReturnImage::getImageUrl).toList(), request.getReviewedAt(),
                item.getDisposition(),
                item.getHandledBy() == null ? null : item.getHandledBy().getFullName(), item.getHandledAt(),
                item.getHandleNote(), item.getReceivedAt(), request.getStatus(), item.getCondition());
    }

    private User requireStaff(String email) {
        return users.findByEmail(email)
                .filter(u -> u.isActive() && u.getRole().getName() != null && u.getRole().getName().isStaff())
                .orElseThrow(() -> new AccessDeniedException("Chỉ nhân viên được xử lý hàng hoàn."));
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Không tìm thấy dòng hàng hoàn.");
    }
}
