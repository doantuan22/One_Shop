package com.oneshop.service.inventory.batch;

import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.InventoryMovement;
import com.oneshop.entity.InventoryMovementType;
import com.oneshop.repository.InventoryMovementRepository;
import com.oneshop.repository.StoreProductBatchRepository;
import com.oneshop.repository.StoreProductRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "oneshop.fefo.sweep.enabled", havingValue = "true", matchIfMissing = true)
public class BatchExpirySweepJob {
    private static final Logger log = LoggerFactory.getLogger(BatchExpirySweepJob.class);

    private final BatchInventoryService inventory;
    private final StoreProductRepository products;
    private final StoreProductBatchRepository batches;
    private final InventoryMovementRepository movements;
    private final TransactionTemplate transaction;

    public BatchExpirySweepJob(BatchInventoryService inventory, StoreProductRepository products,
                               StoreProductBatchRepository batches, InventoryMovementRepository movements,
                               PlatformTransactionManager manager) {
        this.movements = movements;
        this.inventory = inventory;
        this.products = products;
        this.batches = batches;
        this.transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(cron = "${oneshop.fefo.sweep.cron:0 1 0 * * *}")
    public void sweep() {
        for (Long id : inventory.findQuantityMismatches()) {
            try {
                transaction.executeWithoutResult(status -> reconcile(id));
            } catch (RuntimeException ex) {
                log.error("FEFO expiry sweep failed for storeProductId={}", id, ex);
            }
        }
        for (Long id : inventory.findQuantityMismatches()) {
            log.warn("FEFO quantity mismatch: storeProductId={}", id);
        }
    }

    private void reconcile(Long id) {
        var stock = products.findByIdForUpdate(id).orElseThrow();
        var cutoff = inventory.minimumSellableExpiryDate();
        long expired = batches.findByStoreProductIdOrderByExpiryDateAscIdAsc(id).stream()
                .filter(b -> b.getCondition() == BatchCondition.SEALED && b.getExpiryDate().isBefore(cutoff))
                .mapToLong(b -> b.getQty()).sum();
        if (expired == 0) {
            return;
        }
        long sellable = batches.sumSellable(id, cutoff);
        if (sellable < stock.getReservedQuantity()) {
            log.error("FEFO expiry blocked: storeProductId={} sellable={} reserved={}",
                    id, sellable, stock.getReservedQuantity());
            return;
        }
        // Expiry can only explain a decrease, bounded by the remaining out-of-date units.
        if (sellable < stock.getQuantity() && stock.getQuantity() - sellable <= expired) {
            var movement = new InventoryMovement();
            movement.setStoreProduct(stock);
            movement.setType(InventoryMovementType.STOCK_ADJUST);
            movement.setQuantityBefore(stock.getQuantity());
            movement.setQuantityChange((int) sellable - stock.getQuantity());
            movement.setQuantityAfter((int) sellable);
            movement.setNote("FEFO: loại tồn có hạn sử dụng trước " + cutoff);
            stock.setQuantity((int) sellable);
            movements.save(movement);
        }
    }
}
