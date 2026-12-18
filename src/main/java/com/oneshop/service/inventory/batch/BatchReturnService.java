package com.oneshop.service.inventory.batch;

import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.InventoryMovement;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderItem;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreProductBatch;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderItemRepository;
import com.oneshop.repository.StoreProductBatchRepository;
import com.oneshop.repository.StoreProductRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class BatchReturnService {
    private final EntityManager em;
    private final StoreProductRepository products;
    private final StoreProductBatchRepository batches;
    private final OrderItemRepository items;
    private final BatchInventoryService inventory;

    public BatchReturnService(EntityManager em, StoreProductRepository products, StoreProductBatchRepository batches,
                              OrderItemRepository items, BatchInventoryService inventory) {
        this.em = em;
        this.products = products;
        this.batches = batches;
        this.items = items;
        this.inventory = inventory;
    }

    /** Caller holds the product lock. Only sellable allocations generate positive stock movements. */
    public List<BatchAllocation> restoreSealed(Long orderId, StoreProduct stock, int quantity) {
        var cutoff = inventory.minimumSellableExpiryDate();
        List<BatchAllocation> sellable = new ArrayList<>();
        for (var allocation : sources(orderId, stock.getId(), quantity)) {
            increment(allocation.batch(), allocation.quantity());
            if (!allocation.expiryDate().isBefore(cutoff)) {
                sellable.add(allocation);
            }
        }
        return sellable;
    }

    public void quarantineFulfillment(OrderFulfillment fulfillment, OrderReturnCondition condition) {
        var lines = items.findByFulfillmentIdInOrderByIdAsc(List.of(fulfillment.getId()));
        lines.stream().sorted(Comparator.comparing((OrderItem line) -> line.getStoreProduct().getId()))
                .forEach(line -> quarantine(fulfillment.getOrder().getId(), line.getStoreProduct().getId(),
                        fulfillment.getStore().getId(), line.getQuantity(), condition));
    }

    public void quarantine(Long orderId, Long productId, Long storeId, int quantity, OrderReturnCondition condition) {
        if (quantity <= 0 || condition == null || condition == OrderReturnCondition.SEALED) {
            throw new BadRequestException("Dòng hàng cách ly không hợp lệ.");
        }
        StoreProduct stock = products.findByIdForUpdate(productId).orElseThrow();
        if (!stock.getStore().getId().equals(storeId)) {
            throw new BadRequestException("Sản phẩm hoàn không thuộc chi nhánh đã giao hàng.");
        }
        if (!inventory.isBatchManaged(productId)) {
            return;
        }
        BatchCondition target = BatchCondition.valueOf(condition.name());
        // Never resync sellable stock on disposal, even if a sweep is pending.
        for (var allocation : sources(orderId, productId, quantity)) {
            StoreProductBatch row = batches.findForUpdateByStoreProductIdAndLotNoAndCondition(
                    productId, allocation.lotNo(), target).orElseGet(() -> {
                var batch = new StoreProductBatch();
                batch.setStoreProduct(stock);
                batch.setCondition(target);
                batch.setLotNo(allocation.lotNo());
                batch.setExpiryDate(allocation.expiryDate());
                return batch;
            });
            increment(row, allocation.quantity());
            batches.save(row);
        }
    }

    private List<BatchAllocation> sources(Long orderId, Long productId, int quantity) {
        // Net prior partial restorations against the original FEFO picks, in pick order.
        var movements = em.createQuery("""
                select m from InventoryMovement m
                where m.referenceOrder.id = :order and m.storeProduct.id = :product
                  and m.batch is not null order by m.id
                """, InventoryMovement.class)
                .setParameter("order", orderId).setParameter("product", productId).getResultList();
        Map<Long, Integer> outstanding = new LinkedHashMap<>();
        for (var movement : movements) {
            outstanding.merge(movement.getBatch().getId(), -movement.getQuantityChange(), Integer::sum);
        }
        List<BatchAllocation> result = new ArrayList<>();
        for (var entry : outstanding.entrySet()) {
            if (entry.getValue() <= 0) {
                continue;
            }
            var source = em.find(StoreProductBatch.class, entry.getKey(), LockModeType.PESSIMISTIC_WRITE);
            int take = Math.min(quantity, entry.getValue());
            result.add(new BatchAllocation(source, take));
            quantity -= take;
            if (quantity == 0) {
                return result;
            }
        }
        // A pre-batch sale may lack traceability. Prefer the nearest sellable lot.
        var candidates = batches.findSellableForUpdate(productId, inventory.minimumSellableExpiryDate());
        StoreProductBatch fallback = candidates.isEmpty()
                ? batches.findByStoreProductIdOrderByExpiryDateAscIdAsc(productId).stream()
                    .filter(b -> b.getCondition() == BatchCondition.SEALED).findFirst()
                    .orElseThrow(() -> new BadRequestException("Không có lô SEALED để nhận hàng hoàn."))
                : candidates.getFirst();
        result.add(new BatchAllocation(fallback, quantity));
        return result;
    }

    private void increment(StoreProductBatch row, int quantity) {
        try {
            row.setQty(Math.addExact(row.getQty(), quantity));
        } catch (ArithmeticException ex) {
            throw new BadRequestException("quantity", "Số lượng lô vượt giới hạn cho phép.");
        }
    }
}
