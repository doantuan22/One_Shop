package com.oneshop;

import com.oneshop.dto.request.StockTransferCreateRequest;
import com.oneshop.dto.request.StockTransferItemRequest;
import com.oneshop.entity.BatchCondition;
import com.oneshop.entity.Order;
import com.oneshop.entity.StoreProduct;
import com.oneshop.entity.StoreProductBatch;
import com.oneshop.entity.StockTransferStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.StoreProductBatchRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.inventory.batch.BatchInventoryService;
import com.oneshop.service.transfer.StockTransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.fefo.min-shelf-life-days=30"
})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class FefoStockTransferDatabaseIntegrationTest {

    private static final long WAREHOUSE = 7L;
    private static final long STORE = 1L;
    private static final long PRODUCT = 18L;
    private static final long LEGACY_PRODUCT = 1L;
    private static final String WH_STAFF = "staff.whhcm@example.com";
    private static final String WH_MANAGER = "wh.mgr.b1b@example.com";
    private static final String STORE_MANAGER = "store.mgr.b1b@example.com";

    @Autowired
    private StockTransferService transferService;

    @Autowired
    private BatchInventoryService batches;

    @Autowired
    private InventoryService inventory;

    @Autowired
    private StoreProductRepository storeProducts;

    @Autowired
    private StoreProductBatchRepository batchRows;

    @Autowired
    private OrderRepository orders;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        createStaff(WH_MANAGER, "WAREHOUSE_MANAGER", WAREHOUSE);
        createStaff(STORE_MANAGER, "STORE_MANAGER", STORE);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void createStaff(String email, String roleName, long storeId) {
        long roleId = scalar("select role_id from roles where name = ?", roleName);
        long userId = MySqlFixtures.insert(jdbc,
                "insert into users(role_id, email, user_name, password_hash, full_name, status) "
                        + "values (?, ?, ?, '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', ?, 'ACTIVE')",
                roleId, email, "u_" + UUID.randomUUID().toString().substring(0, 8), email);
        jdbc.update("insert into staff_store_assignments(user_id, store_id, status) values (?, ?, 'ACTIVE')",
                userId, storeId);
    }

    private long scalar(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private int qty(long storeProductId) {
        return jdbc.queryForObject("select quantity from store_products where store_product_id = ?",
                Integer.class, storeProductId);
    }

    private int batchQty(long storeProductId, String lotNo) {
        return batchRows.findByStoreProductIdAndLotNoAndCondition(storeProductId, lotNo, BatchCondition.SEALED)
                .map(StoreProductBatch::getQty).orElse(0);
    }

    private long maxMovement() {
        return scalar("select coalesce(max(movement_id), 0) from inventory_movements");
    }

    private long warehouseStoreProduct(long productId) {
        return scalar("select store_product_id from store_products where store_id = ? and product_id = ?",
                WAREHOUSE, productId);
    }

    private long storeProduct(long storeId, long productId) {
        return scalar("select store_product_id from store_products where store_id = ? and product_id = ?",
                storeId, productId);
    }

    private <T> T as(String email, String role, Supplier<T> action) {
        var previous = SecurityContextHolder.getContext();
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                email, null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
        SecurityContextHolder.setContext(ctx);
        try {
            return action.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private long createApprovedTransfer(long productId, int quantity) {
        var request = new StockTransferCreateRequest(WAREHOUSE, STORE, "B1b FEFO transfer",
                List.of(new StockTransferItemRequest(productId, quantity)));
        var draft = as(STORE_MANAGER, "STORE_MANAGER", () -> transferService.create(request, STORE_MANAGER));
        as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.approve(draft.id(), WH_MANAGER));
        return draft.id();
    }

    private void ship(long transferId) {
        as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(transferId, WH_STAFF));
    }

    private void receive(long transferId) {
        as(STORE_MANAGER, "STORE_MANAGER", () -> transferService.receive(transferId, STORE_MANAGER));
    }

    @Test
    @DisplayName("batch-managed transfer ships nearest expiry first and destination receives matching lots")
    void batchManagedTransferShipsNearestExpiryFirstAndReceivesMatchingLots() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        batches.addBatch(whSp, "LOT-LATE", today.plusDays(120), 5);
        batches.addBatch(whSp, "LOT-EARLY", today.plusDays(50), 3);
        batches.addBatch(whSp, "LOT-NEAR", today.plusDays(40), 4);
        assertThat(batches.isBatchManaged(whSp)).isTrue();
        assertThat(batches.sellableTotal(whSp)).isEqualTo(12);
        long maxMove = maxMovement();

        long transferId = createApprovedTransfer(PRODUCT, 6);
        var shipped = as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(transferId, WH_STAFF));
        assertThat(shipped.status()).isEqualTo(StockTransferStatus.IN_TRANSIT);

        assertThat(qty(whSp)).isEqualTo(6);
        assertThat(batches.sellableTotal(whSp)).isEqualTo(6);
        assertThat(batchQty(whSp, "LOT-NEAR")).isZero();
        assertThat(batchQty(whSp, "LOT-EARLY")).isEqualTo(1);
        assertThat(batchQty(whSp, "LOT-LATE")).isEqualTo(5);

        var outRows = jdbc.queryForList("""
                select b.lot_no, m.quantity_change, m.quantity_before, m.quantity_after
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_OUT'
                order by m.movement_id""", maxMove, whSp);
        assertThat(outRows).hasSize(2);
        assertThat(outRows.get(0)).containsEntry("lot_no", "LOT-NEAR").containsEntry("quantity_change", -4)
                .containsEntry("quantity_before", 12).containsEntry("quantity_after", 8);
        assertThat(outRows.get(1)).containsEntry("lot_no", "LOT-EARLY").containsEntry("quantity_change", -2)
                .containsEntry("quantity_before", 8).containsEntry("quantity_after", 6);
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? and store_product_id = ? "
                + "and type = 'TRANSFER_OUT'", maxMove, whSp)).isEqualTo(2);

        assertThat(scalar("select count(*) from store_products where store_id = ? and product_id = ?",
                STORE, PRODUCT)).isZero();
        var received = as(STORE_MANAGER, "STORE_MANAGER", () -> transferService.receive(transferId, STORE_MANAGER));
        assertThat(received.status()).isEqualTo(StockTransferStatus.RECEIVED);

        long destSp = storeProduct(STORE, PRODUCT);
        assertThat(qty(destSp)).isEqualTo(6);
        assertThat(batches.isBatchManaged(destSp)).isTrue();
        assertThat(batches.sellableTotal(destSp)).isEqualTo(6);
        assertThat(batchQty(destSp, "LOT-NEAR")).isEqualTo(4);
        assertThat(batchQty(destSp, "LOT-EARLY")).isEqualTo(2);
        assertThat(batchQty(destSp, "LOT-LATE")).isZero();
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(destSp, "LOT-NEAR", BatchCondition.SEALED)
                .orElseThrow().getExpiryDate()).isEqualTo(today.plusDays(40));
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(destSp, "LOT-EARLY", BatchCondition.SEALED)
                .orElseThrow().getExpiryDate()).isEqualTo(today.plusDays(50));

        var inRows = jdbc.queryForList("""
                select b.lot_no, m.quantity_change, m.quantity_before, m.quantity_after
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_IN'
                order by m.movement_id""", maxMove, destSp);
        assertThat(inRows).hasSize(2);
        assertThat(inRows.get(0)).containsEntry("lot_no", "LOT-NEAR").containsEntry("quantity_change", 4)
                .containsEntry("quantity_before", 0).containsEntry("quantity_after", 4);
        assertThat(inRows.get(1)).containsEntry("lot_no", "LOT-EARLY").containsEntry("quantity_change", 2)
                .containsEntry("quantity_before", 4).containsEntry("quantity_after", 6);
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp, destSp);
    }

    @Test
    @DisplayName("receiving the same lot on a second transfer merges into the destination batch")
    void receivingSameLotMergesIntoDestinationBatch() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate expiry = LocalDate.now().plusDays(60);
        batches.addBatch(whSp, "LOT-MERGE", expiry, 5);

        long first = createApprovedTransfer(PRODUCT, 2);
        ship(first);
        receive(first);
        long destSp = storeProduct(STORE, PRODUCT);
        assertThat(batchQty(destSp, "LOT-MERGE")).isEqualTo(2);
        assertThat(qty(destSp)).isEqualTo(2);

        long second = createApprovedTransfer(PRODUCT, 3);
        ship(second);
        receive(second);

        assertThat(batchQty(destSp, "LOT-MERGE")).isEqualTo(5);
        assertThat(scalar("select count(*) from store_product_batches where store_product_id = ? "
                + "and lot_no = 'LOT-MERGE' and batch_condition = 'SEALED'", destSp)).isEqualTo(1);
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(destSp, "LOT-MERGE", BatchCondition.SEALED)
                .orElseThrow().getExpiryDate()).isEqualTo(expiry);
        assertThat(qty(destSp)).isEqualTo(5);
        assertThat(batches.sellableTotal(destSp)).isEqualTo(5);
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp, destSp);
    }

    @Test
    @DisplayName("cancelling an IN_TRANSIT batch-managed transfer restores the picked lots to source batches")
    void cancellingBatchManagedTransferRestoresSourceLots() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        batches.addBatch(whSp, "LOT-CANCEL-LATE", today.plusDays(120), 4);
        batches.addBatch(whSp, "LOT-CANCEL-EARLY", today.plusDays(45), 3);
        long maxMove = maxMovement();

        long transferId = createApprovedTransfer(PRODUCT, 5);
        ship(transferId);
        assertThat(qty(whSp)).isEqualTo(2);
        assertThat(batchQty(whSp, "LOT-CANCEL-EARLY")).isZero();
        assertThat(batchQty(whSp, "LOT-CANCEL-LATE")).isEqualTo(2);

        var cancelled = as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.cancel(transferId, "Hủy test FEFO", WH_MANAGER));
        assertThat(cancelled.status()).isEqualTo(StockTransferStatus.CANCELLED);

        assertThat(qty(whSp)).isEqualTo(7);
        assertThat(batches.sellableTotal(whSp)).isEqualTo(7);
        assertThat(batchQty(whSp, "LOT-CANCEL-EARLY")).isEqualTo(3);
        assertThat(batchQty(whSp, "LOT-CANCEL-LATE")).isEqualTo(4);
        assertThat(scalar("select count(*) from store_products where store_id = ? and product_id = ?",
                STORE, PRODUCT)).isZero();

        var outRows = jdbc.queryForList("""
                select b.lot_no, m.quantity_change from inventory_movements m
                join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_OUT'
                order by m.movement_id""", maxMove, whSp);
        assertThat(outRows).hasSize(2);
        assertThat(outRows.get(0)).containsEntry("lot_no", "LOT-CANCEL-EARLY").containsEntry("quantity_change", -3);
        assertThat(outRows.get(1)).containsEntry("lot_no", "LOT-CANCEL-LATE").containsEntry("quantity_change", -2);

        var inRows = jdbc.queryForList("""
                select b.lot_no, m.quantity_change, m.quantity_before, m.quantity_after, m.note
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_IN'
                order by m.movement_id""", maxMove, whSp);
        assertThat(inRows).hasSize(2);
        assertThat(inRows.get(0)).containsEntry("lot_no", "LOT-CANCEL-EARLY").containsEntry("quantity_change", 3)
                .containsEntry("quantity_before", 2).containsEntry("quantity_after", 5);
        assertThat(inRows.get(1)).containsEntry("lot_no", "LOT-CANCEL-LATE").containsEntry("quantity_change", 2)
                .containsEntry("quantity_before", 5).containsEntry("quantity_after", 7);
        assertThat((String) inRows.get(1).get("note")).contains("#" + transferId);
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp);
    }

    @Test
    @DisplayName("cancelling an IN_TRANSIT transfer restores a lot that aged past the shelf-life cutoff as non-sellable")
    void cancellingTransferWithLotExpiredInTransitRestoresLotWithoutCreditingQuantity() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        StoreProductBatch lot = batches.addBatch(whSp, "LOT-EXP-CANCEL", today.plusDays(40), 5);
        long maxMove = maxMovement();

        long transferId = createApprovedTransfer(PRODUCT, 3);
        ship(transferId);
        assertThat(qty(whSp)).isEqualTo(2);
        assertThat(batchQty(whSp, "LOT-EXP-CANCEL")).isEqualTo(2);

        lot.setExpiryDate(today.plusDays(5));
        batchRows.flush();

        var cancelled = as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.cancel(transferId, "Hủy test lô hết hạn", WH_MANAGER));
        assertThat(cancelled.status()).isEqualTo(StockTransferStatus.CANCELLED);

        assertThat(qty(whSp)).isZero();
        assertThat(batches.sellableTotal(whSp)).isZero();
        assertThat(batchQty(whSp, "LOT-EXP-CANCEL")).isEqualTo(5);
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? and store_product_id = ? "
                + "and type = 'TRANSFER_IN'", maxMove, whSp)).isZero();
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? "
                + "and quantity_after <> quantity_before + quantity_change", maxMove)).isZero();
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp);
    }

    @Test
    @DisplayName("receiving a lot that aged past the shelf-life cutoff stores it as non-sellable without crediting stock")
    void receivingLotExpiredInTransitStoresNonSellableLot() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        StoreProductBatch lot = batches.addBatch(whSp, "LOT-EXP-RECV", today.plusDays(40), 5);
        long maxMove = maxMovement();

        long transferId = createApprovedTransfer(PRODUCT, 3);
        ship(transferId);
        lot.setExpiryDate(today.plusDays(5));
        batchRows.flush();

        var received = as(STORE_MANAGER, "STORE_MANAGER", () -> transferService.receive(transferId, STORE_MANAGER));
        assertThat(received.status()).isEqualTo(StockTransferStatus.RECEIVED);

        long destSp = storeProduct(STORE, PRODUCT);
        assertThat(batches.isBatchManaged(destSp)).isTrue();
        assertThat(qty(destSp)).isZero();
        assertThat(batches.sellableTotal(destSp)).isZero();
        assertThat(batchQty(destSp, "LOT-EXP-RECV")).isEqualTo(3);
        assertThat(batchRows.findByStoreProductIdAndLotNoAndCondition(destSp, "LOT-EXP-RECV", BatchCondition.SEALED)
                .orElseThrow().getExpiryDate()).isEqualTo(today.plusDays(5));
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? and store_product_id = ? "
                + "and type = 'TRANSFER_IN'", maxMove, destSp)).isZero();
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? "
                + "and quantity_after <> quantity_before + quantity_change", maxMove)).isZero();
        assertThat(batches.findQuantityMismatches()).doesNotContain(destSp);
    }

    @Test
    @DisplayName("unswept expired SEALED stock at source does not block cancelling an IN_TRANSIT transfer")
    void cancelDoesNotBlockOnUnsweptExpiredStockAtSource() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        StoreProductBatch expired = batches.addBatch(whSp, "LOT-UNSWEPT", today.plusDays(40), 2);
        batches.addBatch(whSp, "LOT-FRESH", today.plusDays(90), 5);
        expired.setExpiryDate(today.plusDays(5));
        batchRows.flush();
        assertThat(qty(whSp)).isEqualTo(7);
        assertThat(batches.sellableTotal(whSp)).isEqualTo(5);

        long transferId = createApprovedTransfer(PRODUCT, 3);
        ship(transferId);
        assertThat(qty(whSp)).isEqualTo(4);
        assertThat(batchQty(whSp, "LOT-FRESH")).isEqualTo(2);
        long maxMoveBeforeCancel = maxMovement();

        var cancelled = as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.cancel(transferId, "Hủy test tồn quá hạn chưa quét", WH_MANAGER));
        assertThat(cancelled.status()).isEqualTo(StockTransferStatus.CANCELLED);

        assertThat(qty(whSp)).isEqualTo(5);
        assertThat(batches.sellableTotal(whSp)).isEqualTo(5);
        assertThat(batchQty(whSp, "LOT-FRESH")).isEqualTo(5);
        assertThat(batchQty(whSp, "LOT-UNSWEPT")).isEqualTo(2);
        var inRows = jdbc.queryForList("""
                select b.lot_no, m.quantity_change, m.quantity_before, m.quantity_after
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_IN'
                order by m.movement_id""", maxMoveBeforeCancel, whSp);
        assertThat(inRows).hasSize(1);
        assertThat(inRows.get(0)).containsEntry("lot_no", "LOT-FRESH").containsEntry("quantity_change", 3)
                .containsEntry("quantity_before", 2).containsEntry("quantity_after", 5);
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp);
    }

    @Test
    @DisplayName("unswept expired SEALED stock at destination does not block receiving a batch-managed transfer")
    void receiveDoesNotBlockOnUnsweptExpiredStockAtDestination() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        batches.addBatch(whSp, "LOT-DEST-EXP", today.plusDays(40), 4);

        long first = createApprovedTransfer(PRODUCT, 4);
        ship(first);
        receive(first);
        long destSp = storeProduct(STORE, PRODUCT);
        StoreProductBatch destExpired = batchRows
                .findByStoreProductIdAndLotNoAndCondition(destSp, "LOT-DEST-EXP", BatchCondition.SEALED).orElseThrow();
        destExpired.setExpiryDate(today.plusDays(5));
        batchRows.flush();
        assertThat(qty(destSp)).isEqualTo(4);
        assertThat(batches.sellableTotal(destSp)).isZero();

        batches.addBatch(whSp, "LOT-DEST-FRESH", today.plusDays(60), 5);
        long second = createApprovedTransfer(PRODUCT, 2);
        ship(second);
        long maxMoveBeforeReceive = maxMovement();
        receive(second);

        assertThat(qty(destSp)).isEqualTo(2);
        assertThat(batches.sellableTotal(destSp)).isEqualTo(2);
        assertThat(batchQty(destSp, "LOT-DEST-EXP")).isEqualTo(4);
        assertThat(batchQty(destSp, "LOT-DEST-FRESH")).isEqualTo(2);
        var inRows = jdbc.queryForList("""
                select b.lot_no, m.quantity_change, m.quantity_before, m.quantity_after
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_IN'
                order by m.movement_id""", maxMoveBeforeReceive, destSp);
        assertThat(inRows).hasSize(1);
        assertThat(inRows.get(0)).containsEntry("lot_no", "LOT-DEST-FRESH").containsEntry("quantity_change", 2)
                .containsEntry("quantity_before", 0).containsEntry("quantity_after", 2);
        assertThat(batches.findQuantityMismatches()).doesNotContain(destSp);
    }

    @Test
    @DisplayName("receiving a batch-managed lot into a legacy destination with stock is rejected cleanly")
    void receiveRejectsBatchManagedLotIntoLegacyDestinationWithQuantity() {
        long whSp = warehouseStoreProduct(LEGACY_PRODUCT);
        long destSp = storeProduct(STORE, LEGACY_PRODUCT);
        assertThat(batches.isBatchManaged(destSp)).isFalse();
        int destBefore = qty(destSp);
        assertThat(destBefore).isPositive();
        batches.addBatch(whSp, "LOT-INTO-LEGACY", LocalDate.now().plusDays(60), 10);

        long transferId = createApprovedTransfer(LEGACY_PRODUCT, 4);
        ship(transferId);
        long maxMove = maxMovement();

        assertThatThrownBy(() -> receive(transferId))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("không quản lý theo lô");

        assertThat(jdbc.queryForObject("select status from stock_transfers where transfer_id = ?",
                String.class, transferId)).isEqualTo(StockTransferStatus.IN_TRANSIT.name());
        assertThat(qty(destSp)).isEqualTo(destBefore);
        assertThat(batches.isBatchManaged(destSp)).isFalse();
        assertThat(scalar("select count(*) from store_product_batches where store_product_id = ?", destSp)).isZero();
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? and store_product_id = ?",
                maxMove, destSp)).isZero();
    }

    @Test
    @DisplayName("legacy transfer with zero batches keeps plain quantity and null batch_id ledger unchanged")
    void legacyTransferIsUnchanged() {
        long whSp = warehouseStoreProduct(LEGACY_PRODUCT);
        long destSp = storeProduct(STORE, LEGACY_PRODUCT);
        assertThat(batches.isBatchManaged(whSp)).isFalse();
        assertThat(batches.isBatchManaged(destSp)).isFalse();
        int whBefore = qty(whSp);
        int destBefore = qty(destSp);
        long maxMove = maxMovement();

        long transferId = createApprovedTransfer(LEGACY_PRODUCT, 10);
        ship(transferId);
        assertThat(qty(whSp)).isEqualTo(whBefore - 10);

        receive(transferId);
        assertThat(qty(destSp)).isEqualTo(destBefore + 10);

        var outRows = jdbc.queryForList("""
                select batch_id, quantity_change, quantity_before, quantity_after from inventory_movements
                where movement_id > ? and store_product_id = ? order by movement_id""", maxMove, whSp);
        assertThat(outRows).hasSize(1);
        assertThat(outRows.get(0).get("batch_id")).isNull();
        assertThat(outRows.get(0)).containsEntry("quantity_change", -10)
                .containsEntry("quantity_before", whBefore).containsEntry("quantity_after", whBefore - 10);

        var inRows = jdbc.queryForList("""
                select batch_id, quantity_change, quantity_before, quantity_after from inventory_movements
                where movement_id > ? and store_product_id = ? order by movement_id""", maxMove, destSp);
        assertThat(inRows).hasSize(1);
        assertThat(inRows.get(0).get("batch_id")).isNull();
        assertThat(inRows.get(0)).containsEntry("quantity_change", 10)
                .containsEntry("quantity_before", destBefore).containsEntry("quantity_after", destBefore + 10);

        assertThat(scalar("select count(*) from store_product_batches where store_product_id in (?, ?)",
                whSp, destSp)).isZero();
        assertThat(scalar("select count(*) from inventory_movements where movement_id > ? and batch_id is not null",
                maxMove)).isZero();
    }

    @Test
    @DisplayName("legacy source stock received into a batch-managed destination joins a sellable batch")
    void legacySourceIntoBatchManagedDestinationAddsToSellableBatch() {
        long whSp = warehouseStoreProduct(LEGACY_PRODUCT);
        long destSp = storeProduct(STORE, LEGACY_PRODUCT);
        assertThat(batches.isBatchManaged(whSp)).isFalse();
        int destBefore = qty(destSp);
        batches.addBatch(destSp, "LOT-DEST", LocalDate.now().plusDays(60), destBefore);
        assertThat(batches.isBatchManaged(destSp)).isTrue();
        long maxMove = maxMovement();

        long transferId = createApprovedTransfer(LEGACY_PRODUCT, 10);
        ship(transferId);
        receive(transferId);

        assertThat(qty(whSp)).isEqualTo(100 - 10);
        assertThat(qty(destSp)).isEqualTo(destBefore + 10);
        assertThat(batchQty(destSp, "LOT-DEST")).isEqualTo(destBefore + 10);
        assertThat(batches.sellableTotal(destSp)).isEqualTo(destBefore + 10);
        var inRows = jdbc.queryForList("""
                select b.lot_no, m.batch_id, m.quantity_change from inventory_movements m
                join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'TRANSFER_IN'""",
                maxMove, destSp);
        assertThat(inRows).hasSize(1);
        assertThat(inRows.get(0)).containsEntry("lot_no", "LOT-DEST").containsEntry("quantity_change", 10);
        assertThat(inRows.get(0).get("batch_id")).isNotNull();
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp, destSp);
    }

    @Test
    @DisplayName("WAREHOUSE order deduction records FEFO batch_id on each ORDER movement")
    void warehouseOrderDeductionRecordsFefoBatchOnMovements() {
        long whSp = warehouseStoreProduct(PRODUCT);
        LocalDate today = LocalDate.now();
        batches.addBatch(whSp, "LOT-WH-LATE", today.plusDays(120), 5);
        batches.addBatch(whSp, "LOT-WH-NEAR", today.plusDays(40), 4);
        StoreProduct stock = storeProducts.findByIdForUpdate(whSp).orElseThrow();
        Order order = orders.findById(1L).orElseThrow();
        long maxMove = maxMovement();

        inventory.deductForOrder(stock, 6, order);
        storeProducts.flush();

        assertThat(qty(whSp)).isEqualTo(3);
        assertThat(batches.sellableTotal(whSp)).isEqualTo(3);
        assertThat(batchQty(whSp, "LOT-WH-NEAR")).isZero();
        assertThat(batchQty(whSp, "LOT-WH-LATE")).isEqualTo(3);
        var rows = jdbc.queryForList("""
                select b.lot_no, m.type, m.quantity_change, m.quantity_before, m.quantity_after,
                       m.reference_order_id
                from inventory_movements m join store_product_batches b on b.batch_id = m.batch_id
                where m.movement_id > ? and m.store_product_id = ? and m.type = 'ORDER'
                order by m.movement_id""", maxMove, whSp);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("lot_no", "LOT-WH-NEAR").containsEntry("quantity_change", -4)
                .containsEntry("quantity_before", 9).containsEntry("quantity_after", 5)
                .containsEntry("reference_order_id", 1L);
        assertThat(rows.get(1)).containsEntry("lot_no", "LOT-WH-LATE").containsEntry("quantity_change", -2)
                .containsEntry("quantity_before", 5).containsEntry("quantity_after", 3)
                .containsEntry("reference_order_id", 1L);
        assertThat(batches.findQuantityMismatches()).doesNotContain(whSp);
    }
}
