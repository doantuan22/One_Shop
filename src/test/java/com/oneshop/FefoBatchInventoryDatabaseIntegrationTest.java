package com.oneshop;

import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.Order;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreProductBatch;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderItemRepository;
import com.oneshop.repository.StoreProductBatchRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.inventory.StockReservationService;
import com.oneshop.service.inventory.batch.BatchAllocation;
import com.oneshop.service.inventory.batch.BatchInventoryService;
import com.oneshop.service.inventory.batch.BatchExpirySweepJob;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.fefo.min-shelf-life-days=30"
})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class FefoBatchInventoryDatabaseIntegrationTest {

    private static final long BATCHED_SP = 1L;
    private static final long LEGACY_SP = 2L;
    private static final long ORDER_ID = 1L;

    @Autowired
    private BatchInventoryService batches;

    @Autowired
    private InventoryService inventory;

    @Autowired
    private StoreProductRepository stores;

    @Autowired
    private StoreProductBatchRepository batchRows;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired BatchExpirySweepJob sweep;
    @Autowired StockReservationService reservations;
    @Autowired OrderItemRepository items;

    @Test
    void rejectsConflictingLotExpiryWithoutChangingExistingUnits() {
        var batch = batches.addBatch(BATCHED_SP, "SAME", today().plusDays(60), 4);
        assertThatThrownBy(() -> batches.addBatch(BATCHED_SP, " SAME ", today().plusDays(90), 1))
                .isInstanceOf(BadRequestException.class);
        assertThat(batch.getQty()).isEqualTo(4);
        assertThat(batch.getExpiryDate()).isEqualTo(today().plusDays(60));
    }

    @Test
    void rejectsBatchConversionBelowReservations() {
        var stock = lock(BATCHED_SP);
        stock.setReservedQuantity(2);
        int before = stock.getQuantity();
        assertThatThrownBy(() -> batches.addBatch(BATCHED_SP, "LOW", today().plusDays(60), 1))
                .isInstanceOf(BadRequestException.class);
        assertThat(stock.getQuantity()).isEqualTo(before);
    }

    @Test
    void returnsSplitAcrossOriginalLotsEvenAfterEarlierReceipt() {
        var first = batches.addBatch(BATCHED_SP, "FIRST", today().plusDays(60), 1);
        var next = batches.addBatch(BATCHED_SP, "NEXT", today().plusDays(70), 4);
        inventory.deductForOrder(lock(BATCHED_SP), 3, order());
        var earlier = batches.addBatch(BATCHED_SP, "NEW", today().plusDays(40), 2);
        var staff = users.findByEmail("staff.thuduc@example.com").orElseThrow();
        inventory.restoreReturnedItem(order(), BATCHED_SP, 1L, 2, staff, "Partial");
        assertThat(first.getQty()).isOne();
        assertThat(next.getQty()).isEqualTo(3);
        inventory.restoreReturnedItem(order(), BATCHED_SP, 1L, 1, staff, "Remaining");
        assertThat(next.getQty()).isEqualTo(4);
        assertThat(earlier.getQty()).isEqualTo(2);
        assertThat(lock(BATCHED_SP).getQuantity()).isEqualTo(7);
    }

    @Test
    void rtsRestoresOriginalLotInsteadOfNewEarlierLot() {
        var part = items.findByOrderId(ORDER_ID).stream()
                .filter(i -> i.getStoreProduct().getId().equals(BATCHED_SP)).findFirst().orElseThrow().getFulfillment();
        var original = batches.addBatch(BATCHED_SP, "ORIGINAL", today().plusDays(60), 3);
        inventory.deductForOrder(lock(BATCHED_SP), 2, order());
        batches.addBatch(BATCHED_SP, "NEW", today().plusDays(40), 2);
        inventory.restoreForUndeliverableFulfillment(order(), part, "RTS sealed");
        assertThat(original.getQty()).isEqualTo(3);
        assertThat(lock(BATCHED_SP).getQuantity()).isEqualTo(5);
    }

    @Test
    void expiredOriginalLotIsNotReclassifiedAsSellableOnReturn() {
        var original = batches.addBatch(BATCHED_SP, "ORIGINAL", today().plusDays(60), 2);
        inventory.deductForOrder(lock(BATCHED_SP), 2, order());
        original.setExpiryDate(today());
        var fresh = batches.addBatch(BATCHED_SP, "FRESH", today().plusDays(90), 5);
        var staff = users.findByEmail("staff.thuduc@example.com").orElseThrow();
        long before = maxMovement();
        inventory.restoreReturnedItem(order(), BATCHED_SP, 1L, 2, staff, "Returned late");
        assertThat(original.getQty()).isEqualTo(2);
        assertThat(fresh.getQty()).isEqualTo(5);
        assertThat(lock(BATCHED_SP).getQuantity()).isEqualTo(5);
        assertThat(maxMovement()).isEqualTo(before);
    }

    @Test
    void lastReservedLotFallsBelowShelfLifeBeforePayment() {
        var batch = batches.addBatch(BATCHED_SP, "LAST", batches.minimumSellableExpiryDate(), 2);
        var stock = lock(BATCHED_SP);
        var order = order();
        reservations.reserve(order, stock, 2, order.getCreatedAt().plusMinutes(30));
        batch.setExpiryDate(batches.minimumSellableExpiryDate().minusDays(1));
        long before = maxMovement();
        assertThat(reservations.consume(order, () -> {
            throw new AssertionError("No promotion recovery before stock validation");
        })).isEqualTo(StockReservationService.Result.UNAVAILABLE);
        assertThat(stock.getReservedQuantity()).isEqualTo(2);
        assertThat(stock.getQuantity()).isEqualTo(2);
        assertThat(batch.getQty()).isEqualTo(2);
        assertThat(maxMovement()).isEqualTo(before);
        assertThat(reservations.release(order, true)).isTrue();
        assertThat(reservations.consume(order)).isEqualTo(StockReservationService.Result.UNAVAILABLE);
        assertThat(stock.getReservedQuantity()).isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void sweepSkipsReservedShortfallAndCommitsOtherProduct() {
        var guard = new SeedGuardV3(jdbc);
        guard.remember();
        try {
            for (long id : List.of(BATCHED_SP, LEGACY_SP)) {
                batches.addBatch(id, "GOOD", batches.minimumSellableExpiryDate(), 2);
                batches.addBatch(id, "OLD", today().plusDays(50), 4);
                jdbc.update("update store_product_batches set expiry_date = ? where store_product_id = ? and lot_no = 'OLD'",
                        today(), id);
            }
            jdbc.update("update store_products set reserved_quantity = 3 where store_product_id = ?", BATCHED_SP);
            long before = maxMovement();
            sweep.sweep();
            sweep.sweep();
            assertThat(jdbc.queryForList("""
                    select store_product_id, type, quantity_before, quantity_change, quantity_after, staff_id, note
                    from inventory_movements where movement_id > ?""", before)).singleElement().satisfies(row -> {
                assertThat(row).containsEntry("store_product_id", LEGACY_SP).containsEntry("type", "STOCK_ADJUST")
                        .containsEntry("quantity_before", 6).containsEntry("quantity_change", -4)
                        .containsEntry("quantity_after", 2).containsEntry("staff_id", null);
                assertThat(row.get("note").toString()).startsWith("FEFO:");
            });
            assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(6);
            assertThat(stores.findById(LEGACY_SP).orElseThrow().getQuantity()).isEqualTo(2);
            assertThat(batches.findQuantityMismatches()).contains(BATCHED_SP).doesNotContain(LEGACY_SP);
        } finally {
            guard.restore();
        }
    }

    private LocalDate today() {
        return LocalDate.now();
    }

    private StoreProduct lock(long storeProductId) {
        return stores.findByIdForUpdate(storeProductId).orElseThrow();
    }

    private Order order() {
        return orders.findById(ORDER_ID).orElseThrow();
    }

    private long maxMovement() {
        return jdbc.queryForObject("select coalesce(max(movement_id), 0) from inventory_movements", Long.class);
    }

    @Test
    @DisplayName("FEFO pick takes the nearest expiry SEALED batch first, then the next expiry")
    void pickFefoAllocatesNearestExpiryFirst() {
        batches.addBatch(BATCHED_SP, "LOT-LATE", today().plusDays(120), 5);
        batches.addBatch(BATCHED_SP, "LOT-EARLY", today().plusDays(50), 3);
        batches.addBatch(BATCHED_SP, "LOT-NEAR", today().plusDays(40), 4);

        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(12);
        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(12);

        List<BatchAllocation> picks = batches.pickFefo(BATCHED_SP, 6);

        assertThat(picks).extracting(BatchAllocation::lotNo).containsExactly("LOT-NEAR", "LOT-EARLY");
        assertThat(picks).extracting(BatchAllocation::quantity).containsExactly(4, 2);
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(BATCHED_SP, "LOT-NEAR", BatchCondition.SEALED)
                .orElseThrow().getQty()).isZero();
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(BATCHED_SP, "LOT-EARLY", BatchCondition.SEALED)
                .orElseThrow().getQty()).isEqualTo(1);
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(BATCHED_SP, "LOT-LATE", BatchCondition.SEALED)
                .orElseThrow().getQty()).isEqualTo(5);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(6);
    }

    @Test
    @DisplayName("deductForOrder uses FEFO picks and records one ORDER movement per batch with batch_id")
    void deductForOrderUsesFefoPicksAndSetsMovementBatch() {
        batches.addBatch(BATCHED_SP, "LOT-LATE", today().plusDays(120), 5);
        batches.addBatch(BATCHED_SP, "LOT-EARLY", today().plusDays(50), 3);
        batches.addBatch(BATCHED_SP, "LOT-NEAR", today().plusDays(40), 4);
        StoreProduct stock = lock(BATCHED_SP);
        long beforeMax = maxMovement();

        inventory.deductForOrder(stock, 6, order());

        assertThat(stock.getQuantity()).isEqualTo(6);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(6);
        var rows = jdbc.queryForList("""
                select b.lot_no, m.type, m.quantity_before, m.quantity_change, m.quantity_after,
                       m.reference_order_id
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ?
                order by m.movement_id""", beforeMax, BATCHED_SP);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("lot_no", "LOT-NEAR").containsEntry("type", "ORDER")
                .containsEntry("quantity_before", 12).containsEntry("quantity_change", -4)
                .containsEntry("quantity_after", 8).containsEntry("reference_order_id", ORDER_ID);
        assertThat(rows.get(1)).containsEntry("lot_no", "LOT-EARLY").containsEntry("type", "ORDER")
                .containsEntry("quantity_before", 8).containsEntry("quantity_change", -2)
                .containsEntry("quantity_after", 6).containsEntry("reference_order_id", ORDER_ID);
    }

    @Test
    @DisplayName("near-expiry SEALED batch below the shelf-life threshold is skipped by FEFO and sellable total")
    void nearExpiryBatchBelowThresholdIsSkipped() {
        StoreProductBatch nearExpiry = batches.addBatch(BATCHED_SP, "LOT-NEAR-EXPIRY", today().plusDays(10), 7);
        batches.addBatch(BATCHED_SP, "LOT-AT-THRESHOLD", today().plusDays(30), 2);
        batches.addBatch(BATCHED_SP, "LOT-GOOD", today().plusDays(60), 3);

        assertThat(batches.minimumSellableExpiryDate()).isEqualTo(today().plusDays(30));
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(5);
        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(5);

        List<BatchAllocation> picks = batches.pickFefo(BATCHED_SP, 5);

        assertThat(picks).extracting(BatchAllocation::lotNo)
                .containsExactly("LOT-AT-THRESHOLD", "LOT-GOOD");
        assertThat(picks).extracting(BatchAllocation::quantity).containsExactly(2, 3);
        assertThat(nearExpiry.getQty()).isEqualTo(7);
        assertThat(batches.sellableTotal(BATCHED_SP)).isZero();
    }

    @Test
    @DisplayName("OPENED and DAMAGED batches are not sellable and never picked by FEFO")
    void openedAndDamagedBatchesAreNotSellable() {
        StoreProductBatch opened = batches.addBatch(BATCHED_SP, "LOT-OPENED", today().plusDays(90), 3,
                BatchCondition.OPENED);
        StoreProductBatch damaged = batches.addBatch(BATCHED_SP, "LOT-DAMAGED", today().plusDays(90), 2,
                BatchCondition.DAMAGED);
        batches.addBatch(BATCHED_SP, "LOT-SEALED", today().plusDays(45), 4, BatchCondition.SEALED);

        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(4);
        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(4);

        List<BatchAllocation> picks = batches.pickFefo(BATCHED_SP, 4);

        assertThat(picks).extracting(BatchAllocation::lotNo).containsExactly("LOT-SEALED");
        assertThat(picks).extracting(BatchAllocation::quantity).containsExactly(4);
        assertThat(opened.getQty()).isEqualTo(3);
        assertThat(damaged.getQty()).isEqualTo(2);
        assertThatThrownBy(() -> batches.pickFefo(BATCHED_SP, 1)).isInstanceOf(BadRequestException.class);
        assertThat(opened.getQty()).isEqualTo(3);
        assertThat(damaged.getQty()).isEqualTo(2);
    }

    @Test
    @DisplayName("insufficient sellable stock is rejected without mutating batches, stock or movements")
    void insufficientSellableStockIsRejected() {
        batches.addBatch(BATCHED_SP, "LOT-SELLABLE", today().plusDays(60), 3);
        batches.addBatch(BATCHED_SP, "LOT-NEAR-EXPIRY", today().plusDays(5), 4);
        StoreProduct stock = lock(BATCHED_SP);
        long beforeMax = maxMovement();

        assertThatThrownBy(() -> batches.pickFefo(BATCHED_SP, 4)).isInstanceOf(BadRequestException.class);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(3);
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(BATCHED_SP, "LOT-SELLABLE", BatchCondition.SEALED)
                .orElseThrow().getQty()).isEqualTo(3);

        assertThatThrownBy(() -> inventory.deductForOrder(stock, 4, order()))
                .isInstanceOf(BadRequestException.class);
        assertThat(stock.getQuantity()).isEqualTo(3);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(3);
        assertThat(maxMovement()).isEqualTo(beforeMax);
    }

    @Test
    @DisplayName("legacy product with zero batches keeps plain quantity behaviour without batch backfill")
    void legacyProductWithZeroBatchesIsUnchanged() {
        assertThat(batches.isBatchManaged(LEGACY_SP)).isFalse();
        assertThat(batches.sellableTotal(LEGACY_SP)).isZero();
        StoreProduct stock = lock(LEGACY_SP);
        int original = stock.getQuantity();
        long beforeMax = maxMovement();

        inventory.deductForOrder(stock, 3, order());

        assertThat(stock.getQuantity()).isEqualTo(original - 3);
        var rows = jdbc.queryForList("""
                select batch_id, type, quantity_before, quantity_change, quantity_after, reference_order_id
                from inventory_movements where movement_id > ? and store_product_id = ?
                order by movement_id""", beforeMax, LEGACY_SP);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("batch_id", null).containsEntry("type", "ORDER")
                .containsEntry("quantity_before", original).containsEntry("quantity_change", -3)
                .containsEntry("quantity_after", original - 3).containsEntry("reference_order_id", ORDER_ID);
        assertThat(batchRows.existsByStoreProductId(LEGACY_SP)).isFalse();

        inventory.adjustStock(LEGACY_SP, original, "admin@example.com", "Legacy adjust");

        assertThat(stores.findById(LEGACY_SP).orElseThrow().getQuantity()).isEqualTo(original);
        var adjustRows = jdbc.queryForList("""
                select batch_id, type, quantity_before, quantity_change, quantity_after
                from inventory_movements
                where movement_id > ? and store_product_id = ? and type = 'STOCK_ADJUST'""", beforeMax, LEGACY_SP);
        assertThat(adjustRows).hasSize(1);
        assertThat(adjustRows.get(0)).containsEntry("batch_id", null).containsEntry("type", "STOCK_ADJUST")
                .containsEntry("quantity_before", original - 3).containsEntry("quantity_change", 3)
                .containsEntry("quantity_after", original);
    }

    @Test
    @DisplayName("adjustStock and restoreReturnedItem maintain quantity == sellable SEALED batch total")
    void adjustAndRestoreMaintainBatchInvariant() {
        batches.addBatch(BATCHED_SP, "LOT-LATE", today().plusDays(120), 5);
        batches.addBatch(BATCHED_SP, "LOT-EARLY", today().plusDays(45), 4);
        long beforeMax = maxMovement();

        inventory.adjustStock(BATCHED_SP, 3, "admin@example.com", "Reduce batch stock");

        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(3);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(3);
        var adjustMoves = jdbc.queryForList("""
                select b.lot_no, m.quantity_change from inventory_movements m
                join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? order by m.movement_id""", beforeMax, BATCHED_SP);
        assertThat(adjustMoves).hasSize(2);
        assertThat(adjustMoves.get(0)).containsEntry("lot_no", "LOT-EARLY").containsEntry("quantity_change", -4);
        assertThat(adjustMoves.get(1)).containsEntry("lot_no", "LOT-LATE").containsEntry("quantity_change", -2);

        inventory.adjustStock(BATCHED_SP, 8, "admin@example.com", "Add batch stock");
        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(8);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(8);

        User staff = users.findByEmail("staff.thuduc@example.com").orElseThrow();
        inventory.restoreReturnedItem(order(), BATCHED_SP, 1L, 2, staff, "Returned sealed");

        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(10);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(10);
        var restoreRow = jdbc.queryForMap("""
                select batch_id, type, quantity_change from inventory_movements
                where store_product_id = ? order by movement_id desc limit 1""", BATCHED_SP);
        assertThat(restoreRow.get("batch_id")).isNotNull();
        assertThat(restoreRow).containsEntry("type", "RETURN_ORDER").containsEntry("quantity_change", 2);
        assertThat(batches.findQuantityMismatches()).doesNotContain(BATCHED_SP);
    }

    @Test
    @DisplayName("restoreForCancelledOrder restores batch-managed lines into a sellable batch and legacy lines as before")
    void restoreForCancelledOrderKeepsInvariantForBatchManagedLine() {
        batches.addBatch(BATCHED_SP, "LOT-1", today().plusDays(60), 3);

        inventory.restoreForCancelledOrder(order());

        assertThat(stores.findById(BATCHED_SP).orElseThrow().getQuantity()).isEqualTo(5);
        assertThat(batches.sellableTotal(BATCHED_SP)).isEqualTo(5);
        assertThat(stores.findById(LEGACY_SP).orElseThrow().getQuantity()).isEqualTo(13);
        var batchRow = jdbc.queryForMap("""
                select batch_id, quantity_change from inventory_movements
                where store_product_id = ? order by movement_id desc limit 1""", BATCHED_SP);
        assertThat(batchRow.get("batch_id")).isNotNull();
        assertThat(batchRow).containsEntry("quantity_change", 2);
        var legacyRow = jdbc.queryForMap("""
                select batch_id, quantity_change from inventory_movements
                where store_product_id = ? order by movement_id desc limit 1""", LEGACY_SP);
        assertThat(legacyRow.get("batch_id")).isNull();
        assertThat(legacyRow).containsEntry("quantity_change", 1);
    }

    @Test
    @DisplayName("reconcile query finds batch-managed products whose quantity differs from sellable batch total")
    void reconcileQueryFindsBatchManagedQuantityMismatch() {
        batches.addBatch(BATCHED_SP, "LOT-1", today().plusDays(60), 4);
        assertThat(batches.findQuantityMismatches()).doesNotContain(BATCHED_SP);

        jdbc.update("update store_products set quantity = quantity + 1 where store_product_id = ?", BATCHED_SP);

        assertThat(batches.findQuantityMismatches()).contains(BATCHED_SP);
        assertThat(batches.findQuantityMismatches()).doesNotContain(LEGACY_SP);
    }
}
