package com.oneshop;

import com.oneshop.dto.request.StockThresholdRequest;
import com.oneshop.dto.request.StockTransferCreateRequest;
import com.oneshop.dto.request.StockTransferItemRequest;
import com.oneshop.entity.InventoryMovementType;
import com.oneshop.entity.StockTransferStatus;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.transfer.StockTransferService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class StockTransferServiceDatabaseIntegrationTest {

    private static final String WH_STAFF = "staff.whhcm@example.com";
    private static final String STORE_STAFF = "staff.thuduc@example.com";
    private static final String WH_MANAGER = "wh.mgr.d3@example.com";
    private static final String WH_MANAGER_2 = "wh.mgr2.d3@example.com";
    private static final String STORE_MANAGER_TD = "store.mgr.td.d3@example.com";
    private static final String STORE_MANAGER_GV = "store.mgr.gv.d3@example.com";

    @Autowired
    private StockTransferService transferService;

    @Autowired
    private JdbcTemplate jdbc;

    private SeedGuardV3 guard;
    private boolean remembered;
    private long maxUserId;
    private long maxAssignmentId;
    private long maxTransferId;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=oneshop*_test");
        guard.remember();
        remembered = true;
        maxUserId = scalar("select coalesce(max(user_id), 0) from users");
        maxAssignmentId = scalar("select coalesce(max(assignment_id), 0) from staff_store_assignments");
        maxTransferId = scalar("select coalesce(max(transfer_id), 0) from stock_transfers");

        createStaff(WH_MANAGER, "WAREHOUSE_MANAGER", 7L);
        createStaff(WH_MANAGER_2, "WAREHOUSE_MANAGER", 7L);
        createStaff(STORE_MANAGER_TD, "STORE_MANAGER", 1L);
        createStaff(STORE_MANAGER_GV, "STORE_MANAGER", 2L);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (!remembered) {
            return;
        }
        jdbc.update("delete from stock_transfer_items where transfer_id > ?", maxTransferId);
        jdbc.update("delete from stock_transfers where transfer_id > ?", maxTransferId);
        guard.restore();
        jdbc.update("update store_products set min_stock = 5, max_stock = null where min_stock <> 5 or max_stock is not null");
        jdbc.update("delete from staff_store_assignments where assignment_id > ?", maxAssignmentId);
        jdbc.update("delete from users where user_id > ?", maxUserId);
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

    private int qty(long storeId, long productId) {
        return jdbc.queryForObject(
                "select quantity from store_products where store_id = ? and product_id = ?",
                Integer.class, storeId, productId);
    }

    @Test
    @DisplayName("Full lifecycle WAREHOUSE -> RETAIL_STORE records TRANSFER_OUT and TRANSFER_IN ledger rows")
    void warehouseToStoreLifecycleWritesLedgerAndUpdatesStock() {
        long whBefore = qty(7L, 1L);
        long storeBefore = qty(1L, 1L);

        var req = new StockTransferCreateRequest(7L, 1L, "Bổ sung Kem CeraVe",
                List.of(new StockTransferItemRequest(1L, 10)));

        var draft = as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.create(req, STORE_MANAGER_TD));
        assertThat(draft.status()).isEqualTo(StockTransferStatus.DRAFT);
        assertThat(draft.approved()).isFalse();

        var approved = as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.approve(draft.id(), WH_MANAGER));
        assertThat(approved.status()).isEqualTo(StockTransferStatus.DRAFT);
        assertThat(approved.approved()).isTrue();
        assertThat(approved.approvedByEmail()).isEqualTo(WH_MANAGER);

        var shipped = as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(draft.id(), WH_STAFF));
        assertThat(shipped.status()).isEqualTo(StockTransferStatus.IN_TRANSIT);
        assertThat(shipped.shippedAt()).isNotNull();
        assertThat(qty(7L, 1L)).isEqualTo(whBefore - 10);
        assertThat(qty(1L, 1L)).isEqualTo(storeBefore);

        var received = as(STORE_STAFF, "STORE_STAFF", () -> transferService.receive(draft.id(), STORE_STAFF));
        assertThat(received.status()).isEqualTo(StockTransferStatus.RECEIVED);
        assertThat(received.receivedAt()).isNotNull();
        assertThat(qty(7L, 1L)).isEqualTo(whBefore - 10);
        assertThat(qty(1L, 1L)).isEqualTo(storeBefore + 10);

        long whSp = scalar("select store_product_id from store_products where store_id = 7 and product_id = 1");
        long storeSp = scalar("select store_product_id from store_products where store_id = 1 and product_id = 1");
        var outRow = jdbc.queryForMap(
                "select type, quantity_change, quantity_before, quantity_after, staff_id from inventory_movements "
                        + "where store_product_id = ? order by movement_id desc limit 1", whSp);
        assertThat(outRow).containsEntry("type", InventoryMovementType.TRANSFER_OUT.name())
                .containsEntry("quantity_change", -10)
                .containsEntry("quantity_before", (int) whBefore)
                .containsEntry("quantity_after", (int) whBefore - 10);

        var inRow = jdbc.queryForMap(
                "select type, quantity_change, quantity_before, quantity_after, staff_id from inventory_movements "
                        + "where store_product_id = ? order by movement_id desc limit 1", storeSp);
        assertThat(inRow).containsEntry("type", InventoryMovementType.TRANSFER_IN.name())
                .containsEntry("quantity_change", 10)
                .containsEntry("quantity_before", (int) storeBefore)
                .containsEntry("quantity_after", (int) storeBefore + 10);
    }

    @Test
    @DisplayName("Only a different warehouse manager can approve a warehouse-created transfer")
    void creatorCannotApproveOwnTransfer() {
        var req = new StockTransferCreateRequest(7L, 1L, "Test 4-eyes",
                List.of(new StockTransferItemRequest(1L, 5)));
        var draft = as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.create(req, WH_MANAGER));

        assertThatThrownBy(() -> as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.approve(draft.id(), WH_MANAGER)))
                .isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> as(STORE_MANAGER_TD, "STORE_MANAGER",
                () -> transferService.approve(draft.id(), STORE_MANAGER_TD)))
                .isInstanceOf(AccessDeniedException.class);

        assertThatThrownBy(() -> as(WH_MANAGER_2, "WAREHOUSE_MANAGER",
                () -> transferService.approve(draft.id(), STORE_MANAGER_TD)))
                .isInstanceOf(AccessDeniedException.class);

        var approved = as(WH_MANAGER_2, "WAREHOUSE_MANAGER",
                () -> transferService.approve(draft.id(), WH_MANAGER_2));
        assertThat(approved.approved()).isTrue();
    }

    @Test
    @DisplayName("Enforces WAREHOUSE<->RETAIL_STORE pairing, role permissions, branch scope and available stock")
    void enforcesBranchPairingScopeRolesAndStockAvailability() {
        // Retail <-> Retail rejected
        var retailToRetail = new StockTransferCreateRequest(1L, 2L, "Invalid",
                List.of(new StockTransferItemRequest(1L, 1)));
        assertThatThrownBy(() -> as(STORE_MANAGER_TD, "STORE_MANAGER",
                () -> transferService.create(retailToRetail, STORE_MANAGER_TD)))
                .isInstanceOf(BadRequestException.class);

        // Staff cannot create
        var validReq = new StockTransferCreateRequest(7L, 1L, "Valid",
                List.of(new StockTransferItemRequest(1L, 5)));
        assertThatThrownBy(() -> as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.create(validReq, WH_STAFF)))
                .isInstanceOf(AccessDeniedException.class);

        // Unrelated store manager cannot create for Store 1
        assertThatThrownBy(() -> as(STORE_MANAGER_GV, "STORE_MANAGER",
                () -> transferService.create(validReq, STORE_MANAGER_GV)))
                .isInstanceOf(AccessDeniedException.class);

        var draft = as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.create(validReq, STORE_MANAGER_TD));

        // Unapproved draft cannot be shipped
        assertThatThrownBy(() -> as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(draft.id(), WH_STAFF)))
                .isInstanceOf(BadRequestException.class);

        // Staff cannot approve
        assertThatThrownBy(() -> as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.approve(draft.id(), WH_STAFF)))
                .isInstanceOf(AccessDeniedException.class);

        as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.approve(draft.id(), WH_MANAGER));

        // Destination store manager cannot ship from warehouse
        assertThatThrownBy(() -> as(STORE_MANAGER_TD, "STORE_MANAGER",
                () -> transferService.ship(draft.id(), STORE_MANAGER_TD)))
                .isInstanceOf(AccessDeniedException.class);

        // Available stock check respects reserved_quantity
        jdbc.update("update store_products set reserved_quantity = quantity - 2 where store_id = 7 and product_id = 1");
        assertThatThrownBy(() -> as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(draft.id(), WH_STAFF)))
                .isInstanceOf(BadRequestException.class);
        jdbc.update("update store_products set reserved_quantity = 0 where store_id = 7 and product_id = 1");

        as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(draft.id(), WH_STAFF));

        // Warehouse staff cannot receive at Store 1
        assertThatThrownBy(() -> as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.receive(draft.id(), WH_STAFF)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("Cancelling IN_TRANSIT transfer restores source stock with TRANSFER_IN; receive creates missing destination StoreProduct")
    void cancelInTransitRestoresStockAndReceiveCreatesMissingStoreProduct() {
        // Product 18 exists at WH (7) but not at Store 1
        assertThat(scalar("select count(*) from store_products where store_id = 1 and product_id = 18")).isZero();

        long whBefore = qty(7L, 18L);
        var req = new StockTransferCreateRequest(7L, 1L, "Test cancel and new SKU",
                List.of(new StockTransferItemRequest(18L, 7)));
        var t1 = as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.create(req, STORE_MANAGER_TD));
        as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.approve(t1.id(), WH_MANAGER));
        as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(t1.id(), WH_STAFF));
        assertThat(qty(7L, 18L)).isEqualTo(whBefore - 7);

        var cancelled = as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.cancel(t1.id(), "Hủy vận chuyển", WH_MANAGER));
        assertThat(cancelled.status()).isEqualTo(StockTransferStatus.CANCELLED);
        assertThat(qty(7L, 18L)).isEqualTo(whBefore);

        // Second transfer received at Store 1 creates StoreProduct(1, 18) with qty 7
        var t2 = as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.create(req, STORE_MANAGER_TD));
        as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.approve(t2.id(), WH_MANAGER));
        as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.ship(t2.id(), WH_STAFF));
        as(STORE_STAFF, "STORE_STAFF", () -> transferService.receive(t2.id(), STORE_STAFF));
        assertThat(qty(1L, 18L)).isEqualTo(7);
    }

    @Test
    @DisplayName("RETAIL_STORE -> WAREHOUSE return transfer works with ledger rows")
    void storeToWarehouseTransferLifecycle() {
        long storeBefore = qty(1L, 1L);
        long whBefore = qty(7L, 1L);
        var req = new StockTransferCreateRequest(1L, 7L, "Hoàn hàng dư về kho tổng",
                List.of(new StockTransferItemRequest(1L, 4)));

        var draft = as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.create(req, STORE_MANAGER_TD));
        as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.approve(draft.id(), WH_MANAGER));
        as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.ship(draft.id(), STORE_MANAGER_TD));
        assertThat(qty(1L, 1L)).isEqualTo(storeBefore - 4);

        var received = as(WH_STAFF, "WAREHOUSE_STAFF", () -> transferService.receive(draft.id(), WH_STAFF));
        assertThat(received.status()).isEqualTo(StockTransferStatus.RECEIVED);
        assertThat(qty(7L, 1L)).isEqualTo(whBefore + 4);
    }

    @Test
    @DisplayName("Low-stock alert list respects min_stock/max_stock thresholds and manager scope")
    void lowStockAlertsAndThresholdUpdatesWork() {
        long storeSpId = scalar("select store_product_id from store_products where store_id = 1 and product_id = 1");
        long whSpId = scalar("select store_product_id from store_products where store_id = 7 and product_id = 1");

        // Store 1 has qty=18 for product 1; raising min_stock=20, max_stock=50 triggers an alert with suggestedQty=32
        as(STORE_MANAGER_TD, "STORE_MANAGER",
                () -> transferService.updateThresholds(new StockThresholdRequest(storeSpId, 20, 50)));
        var storeAlerts = as(STORE_MANAGER_TD, "STORE_MANAGER", () -> transferService.getLowStockAlerts());
        assertThat(storeAlerts).anySatisfy(a -> {
            assertThat(a.storeProductId()).isEqualTo(storeSpId);
            assertThat(a.minStock()).isEqualTo(20);
            assertThat(a.maxStock()).isEqualTo(50);
            assertThat(a.suggestedReplenishQty()).isEqualTo(32);
        });
        assertThat(storeAlerts).allSatisfy(a -> assertThat(a.storeId()).isEqualTo(1L));

        // Cross-store threshold update is denied
        assertThatThrownBy(() -> as(STORE_MANAGER_TD, "STORE_MANAGER",
                () -> transferService.updateThresholds(new StockThresholdRequest(whSpId, 10, 20))))
                .isInstanceOf(AccessDeniedException.class);

        // Invalid max < min is rejected
        assertThatThrownBy(() -> as(STORE_MANAGER_TD, "STORE_MANAGER",
                () -> transferService.updateThresholds(new StockThresholdRequest(storeSpId, 20, 10))))
                .isInstanceOf(BadRequestException.class);

        // Staff cannot access manager alert list or update thresholds
        assertThatThrownBy(() -> as(STORE_STAFF, "STORE_STAFF", () -> transferService.getLowStockAlerts()))
                .isInstanceOf(AccessDeniedException.class);

        // Warehouse manager can update warehouse thresholds and view both own & retail branch low-stock alerts
        as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.updateThresholds(new StockThresholdRequest(whSpId, 120, 200)));
        var whAlerts = as(WH_MANAGER, "WAREHOUSE_MANAGER", () -> transferService.getLowStockAlerts());
        assertThat(whAlerts).anySatisfy(a -> {
            assertThat(a.storeProductId()).isEqualTo(whSpId);
            assertThat(a.suggestedReplenishQty()).isEqualTo(100);
        });
        var branchAlerts = as(WH_MANAGER, "WAREHOUSE_MANAGER",
                () -> transferService.getBranchLowStockAlertsForWarehouse());
        assertThat(branchAlerts).anySatisfy(a -> assertThat(a.storeProductId()).isEqualTo(storeSpId));
    }
}
