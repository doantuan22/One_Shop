package com.oneshop.service.impl;

import com.oneshop.entity.InventoryMovement;
import com.oneshop.entity.InventoryMovementType;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.OrderItem;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreProductBatch;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.InventoryMovementRepository;
import com.oneshop.repository.OrderItemRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.inventory.batch.BatchAllocation;
import com.oneshop.service.inventory.batch.BatchInventoryService;
import com.oneshop.service.inventory.batch.BatchReturnService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Transactional
public class InventoryServiceImpl implements InventoryService {

    private static final String DEFAULT_ADJUST_NOTE = "Điều chỉnh tồn kho";

    private final StoreProductRepository storeProductRepository;
    private final InventoryMovementRepository movementRepository;
    private final UserRepository userRepository;
    private final OrderItemRepository orderItemRepository;
    private final BatchInventoryService batchInventoryService;
    private final BatchReturnService batchReturns;

    public InventoryServiceImpl(StoreProductRepository storeProductRepository,
                                InventoryMovementRepository movementRepository, UserRepository userRepository,
                                OrderItemRepository orderItemRepository,
                                BatchInventoryService batchInventoryService, BatchReturnService batchReturns) {
        this.storeProductRepository = storeProductRepository;
        this.movementRepository = movementRepository;
        this.userRepository = userRepository;
        this.orderItemRepository = orderItemRepository;
        this.batchInventoryService = batchInventoryService;
        this.batchReturns = batchReturns;
    }

    @Override
    public void adjustStock(Long storeProductId, int newQuantity, String userEmail, String note) {
        if (newQuantity < 0) {
            throw new BadRequestException("quantity", "Tồn kho không được âm");
        }
        StoreProduct storeProduct = storeProductRepository.findByIdForUpdate(storeProductId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm tại chi nhánh #" + storeProductId));
        if (newQuantity < storeProduct.getReservedQuantity()) {
            throw new BadRequestException("quantity", "Tồn kho không được thấp hơn số lượng đang được giữ.");
        }
        int before = storeProduct.getQuantity();
        if (before == newQuantity) {
            return;
        }
        User user = userRepository.findByEmail(userEmail)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + userEmail));
        String movementNote = StringUtils.hasText(note) ? note.trim() : DEFAULT_ADJUST_NOTE;

        if (batchInventoryService.isBatchManaged(storeProductId)) {
            int delta = newQuantity - before;
            if (delta < 0) {
                List<BatchAllocation> picks = batchInventoryService.pickFefo(storeProductId, -delta);
                int running = before;
                for (BatchAllocation pick : picks) {
                    int after = running - pick.quantity();
                    storeProduct.setQuantity(after);
                    saveMovement(storeProduct, pick.batch(), InventoryMovementType.STOCK_ADJUST, running,
                            -pick.quantity(), after, null, user, movementNote);
                    running = after;
                }
                return;
            }
            StoreProductBatch batch = batchInventoryService.addToSellableBatch(storeProductId, delta);
            storeProduct.setQuantity(newQuantity);
            saveMovement(storeProduct, batch, InventoryMovementType.STOCK_ADJUST, before, delta, newQuantity, null,
                    user, movementNote);
            return;
        }

        storeProduct.setQuantity(newQuantity);
        saveMovement(storeProduct, null, InventoryMovementType.STOCK_ADJUST, before, newQuantity - before,
                newQuantity, null, user, movementNote);
    }

    @Override
    public void deductForOrder(StoreProduct lockedStoreProduct, int quantity, Order order) {
        int before = lockedStoreProduct.getQuantity();
        if (quantity <= 0) {
            throw new BadRequestException("quantity", "Số lượng đặt hàng không hợp lệ.");
        }
        // available = quantity - reserved_quantity: a legacy reservation is never eaten by an order, and the stock
        // after the deduction still satisfies reserved_quantity <= quantity (CK_store_products_reserved).
        // Last line of defence in the application; the CHECK constraints are the ones in the database.
        if (quantity > before || quantity > lockedStoreProduct.getAvailableQuantity()) {
            throw new BadRequestException("quantity", "Chi nhánh không đủ hàng cho số lượng đã chọn.");
        }
        int after = before - quantity;
        String note = "Checkout #" + order.getCheckoutSession().getId() + " - Order #" + order.getId();

        if (batchInventoryService.isBatchManaged(lockedStoreProduct.getId())) {
            List<BatchAllocation> picks = batchInventoryService.pickFefo(lockedStoreProduct.getId(), quantity);
            int running = before;
            for (BatchAllocation pick : picks) {
                int next = running - pick.quantity();
                lockedStoreProduct.setQuantity(next);
                saveMovement(lockedStoreProduct, pick.batch(), InventoryMovementType.ORDER, running,
                        -pick.quantity(), next, order, null, note);
                running = next;
            }
            return;
        }

        lockedStoreProduct.setQuantity(after);
        saveMovement(lockedStoreProduct, null, InventoryMovementType.ORDER, before, -quantity, after, order, null,
                note);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreForCancelledOrder(Order order) {
        restoreForCancelledOrder(order, "Hoàn tồn do thanh toán ONLINE thất bại - Order #" + order.getId());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreForCancelledOrder(Order order, String note) {
        restoreForCancelledOrder(order, note, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreForCancelledOrder(Order order, String note, User approver) {
        var live = orderItemRepository.findByOrderId(order.getId()).stream()
                .filter(item -> item.getFulfillment() == null
                        || item.getFulfillment().getStatus() != OrderFulfillmentStatus.CANCELLED)
                .toList();
        restoreLines(order, live, note, approver);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreForUndeliverableFulfillment(Order order, com.oneshop.entity.OrderFulfillment fulfillment,
                                                   String note) {
        restoreForUndeliverableFulfillment(order, fulfillment, note, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreForUndeliverableFulfillment(Order order, com.oneshop.entity.OrderFulfillment fulfillment,
                                                   String note, User actor) {
        if (fulfillment == null || fulfillment.getId() == null || fulfillment.getOrder() == null
                || !fulfillment.getOrder().getId().equals(order.getId())) {
            throw new BadRequestException("Phần giao không thuộc đơn hàng cần hoàn tồn.");
        }
        restoreLines(order, orderItemRepository.findByFulfillmentIdInOrderByIdAsc(List.of(fulfillment.getId())), note,
                actor);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void quarantineFulfillment(com.oneshop.entity.OrderFulfillment fulfillment,
                                      com.oneshop.entity.OrderReturnCondition condition) {
        batchReturns.quarantineFulfillment(fulfillment, condition);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreReturnedItem(Order order, Long storeProductId, Long expectedStoreId, int quantity, User staff,
                                    String note) {
        if (quantity <= 0 || staff == null || order == null || order.getId() == null) {
            throw new BadRequestException("Dòng hàng hoàn không hợp lệ để nhập lại kho.");
        }
        if (!StringUtils.hasText(note) || note.length() > 500) {
            throw new BadRequestException("Ghi chú nhập kho cần có nội dung và tối đa 500 ký tự.");
        }
        StoreProduct stock = storeProductRepository.findByIdForUpdate(storeProductId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sản phẩm tại chi nhánh cần nhập lại kho."));
        if (expectedStoreId == null || !stock.getStore().getId().equals(expectedStoreId)) {
            throw new BadRequestException("Sản phẩm hoàn không thuộc chi nhánh đã giao hàng.");
        }
        restoreStock(stock, quantity, InventoryMovementType.RETURN_ORDER, order, staff, note);
    }

    private void restoreStock(StoreProduct stock, int quantity, InventoryMovementType type,
                              Order order, User actor, String note) {
        if (batchInventoryService.isBatchManaged(stock.getId())) {
            for (var allocation : batchReturns.restoreSealed(order.getId(), stock, quantity)) {
                credit(stock, allocation.batch(), allocation.quantity(), type, order, actor, note);
            }
        } else {
            credit(stock, null, quantity, type, order, actor, note);
        }
    }

    private void credit(StoreProduct stock, StoreProductBatch batch, int quantity, InventoryMovementType type,
                        Order order, User actor, String note) {
        int before = stock.getQuantity();
        int after;
        try {
            after = Math.addExact(before, quantity);
        } catch (ArithmeticException ex) {
            throw new BadRequestException("Tồn kho sau khi nhập lại vượt giới hạn cho phép.");
        }
        stock.setQuantity(after);
        saveMovement(stock, batch, type, before, quantity, after, order, actor, note);
    }

    private void restoreLines(Order order, List<OrderItem> lines, String note, User actor) {
        if (!StringUtils.hasText(note) || note.length() > 500) {
            throw new BadRequestException("Ghi chú hoàn tồn cần có nội dung và tối đa 500 ký tự.");
        }
        List<OrderItem> items = lines.stream()
                .sorted(Comparator.comparing((OrderItem item) -> item.getStoreProduct().getId())
                        .thenComparing(OrderItem::getId)).toList();
        if (items.isEmpty()) {
            throw new BadRequestException("Đơn hàng không có sản phẩm để hoàn tồn.");
        }
        List<Long> ids = items.stream().map(item -> item.getStoreProduct().getId()).distinct().sorted().toList();
        Map<Long, StoreProduct> locked = storeProductRepository.findAllByIdForUpdate(ids).stream()
                .collect(Collectors.toMap(StoreProduct::getId, Function.identity()));
        if (locked.size() != ids.size()) {
            throw new ResourceNotFoundException("Không tìm thấy sản phẩm tại chi nhánh cần hoàn tồn.");
        }
        for (OrderItem item : items) {
            StoreProduct stock = locked.get(item.getStoreProduct().getId());
            // V3: the Store of a line is the Store of its Fulfillment (an Order may have several, or no orders.store_id)
            Long expectedStoreId = item.getFulfillment() != null ? item.getFulfillment().getStore().getId()
                    : order.getStore() != null ? order.getStore().getId() : null;
            if (item.getQuantity() <= 0 || expectedStoreId == null
                    || !stock.getStore().getId().equals(expectedStoreId)) {
                throw new BadRequestException("Sản phẩm hoàn tồn không hợp lệ với chi nhánh của đơn hàng.");
            }
            restoreStock(stock, item.getQuantity(), InventoryMovementType.CANCEL_ORDER, order, actor, note);
        }
    }

    private void saveMovement(StoreProduct storeProduct, StoreProductBatch batch, InventoryMovementType type,
                              int before, int change, int after, Order order, User staff, String note) {
        InventoryMovement movement = new InventoryMovement();
        movement.setStoreProduct(storeProduct);
        movement.setBatch(batch);
        movement.setType(type);
        movement.setQuantityBefore(before);
        movement.setQuantityChange(change);
        movement.setQuantityAfter(after);
        movement.setReferenceOrder(order);
        movement.setStaff(staff);
        movement.setNote(note);
        movementRepository.save(movement);
    }
}
