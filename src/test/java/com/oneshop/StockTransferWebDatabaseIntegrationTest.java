package com.oneshop;

import com.oneshop.entity.StockTransferStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.jwt.secret=test-only-secret-test-only-secret-1234567890",
                "oneshop.payment.timeout-worker-enabled=false"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class StockTransferWebDatabaseIntegrationTest {

    private static final String WH_STAFF = "staff.whhcm@example.com";
    private static final String STORE_STAFF = "staff.thuduc@example.com";
    private static final String WH_MANAGER = "wh.mgr.web.d3@example.com";
    private static final String STORE_MANAGER_TD = "store.mgr.web.d3@example.com";

    @Autowired
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private Phase9IntegrationScenario scenario;
    private SeedGuardV3 guard;
    private boolean remembered;
    private long maxUserId;
    private long maxAssignmentId;
    private long maxTransferId;

    @BeforeEach
    void setUp() {
        scenario = new Phase9IntegrationScenario(jdbc, "http://localhost:" + port);
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=oneshop*_test");
        guard.remember();
        remembered = true;
        maxUserId = scalar("select coalesce(max(user_id), 0) from users");
        maxAssignmentId = scalar("select coalesce(max(assignment_id), 0) from staff_store_assignments");
        maxTransferId = scalar("select coalesce(max(transfer_id), 0) from stock_transfers");

        createStaff(WH_MANAGER, "WAREHOUSE_MANAGER", 7L);
        createStaff(STORE_MANAGER_TD, "STORE_MANAGER", 1L);
    }

    @AfterEach
    void tearDown() {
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

    private int qty(long storeId, long productId) {
        return jdbc.queryForObject(
                "select quantity from store_products where store_id = ? and product_id = ?",
                Integer.class, storeId, productId);
    }

    @Test
    @DisplayName("Store/Warehouse transfer screens render replenishment alerts and run create->approve->ship->receive via HTTP")
    void endToEndHttpTransferAndAlertWorkflow() throws Exception {
        String storeMgrCookie = scenario.account(STORE_MANAGER_TD);
        String whMgrCookie = scenario.account(WH_MANAGER);
        String whStaffCookie = scenario.account(WH_STAFF);
        String storeStaffCookie = scenario.account(STORE_STAFF);

        long storeSpId = scalar("select store_product_id from store_products where store_id = 1 and product_id = 1");

        // 1. Store manager updates min_stock/max_stock threshold and sees replenishment alert panel
        var thresholdRes = scenario.post(storeMgrCookie, "/store/transfers/thresholds",
                "storeProductId=" + storeSpId + "&minStock=25&maxStock=60");
        assertThat(thresholdRes.statusCode()).isEqualTo(302);

        var storePage = scenario.get("/store/transfers", storeMgrCookie);
        assertThat(storePage.statusCode()).isEqualTo(200);
        assertThat(storePage.body()).contains("data-layout=\"store\"", "Cảnh báo bổ sung tồn kho", "CERAVE-CREAM-340");

        // 2. Store manager creates DRAFT replenishment transfer (7 -> 1, product 1 qty 8)
        int whBefore = qty(7L, 1L);
        int storeBefore = qty(1L, 1L);
        var createRes = scenario.post(storeMgrCookie, "/store/transfers",
                "fromStoreId=7&toStoreId=1&productId=1&quantity=8&note=HTTP+replenish");
        assertThat(createRes.statusCode()).isEqualTo(302);
        long transferId = scalar("select max(transfer_id) from stock_transfers");
        assertThat(transferId).isGreaterThan(maxTransferId);

        // 3. Store managers cannot approve through either area
        var selfApprove = scenario.post(storeMgrCookie, "/store/transfers/" + transferId + "/approve", "");
        assertThat(selfApprove.statusCode()).isEqualTo(403);
        assertThat(scenario.post(storeMgrCookie, "/warehouse/transfers/" + transferId + "/approve", "")
                .statusCode()).isEqualTo(403);

        // 4. Warehouse staff cannot create or approve (403)
        assertThat(scenario.post(whStaffCookie, "/warehouse/transfers",
                "fromStoreId=7&toStoreId=1&productId=1&quantity=1").statusCode()).isEqualTo(403);
        assertThat(scenario.post(whStaffCookie, "/warehouse/transfers/" + transferId + "/approve", "")
                .statusCode()).isEqualTo(403);

        // 5. Warehouse manager sees the draft and branch alert panel, and approves
        var whPage = scenario.get("/warehouse/transfers", whMgrCookie);
        assertThat(whPage.statusCode()).isEqualTo(200);
        assertThat(whPage.body()).contains("data-layout=\"warehouse\"", "Cảnh báo bổ sung tồn kho", "CERAVE-CREAM-340");

        assertThat(scenario.post(whMgrCookie, "/warehouse/transfers/" + transferId + "/approve", "")
                .statusCode()).isEqualTo(302);

        // 6. Warehouse staff ships -> IN_TRANSIT
        assertThat(scenario.post(whStaffCookie, "/warehouse/transfers/" + transferId + "/ship", "")
                .statusCode()).isEqualTo(302);
        assertThat(qty(7L, 1L)).isEqualTo(whBefore - 8);

        // 7. Store staff cannot create/approve, CAN view and receive -> RECEIVED
        assertThat(scenario.post(storeStaffCookie, "/store/transfers",
                "fromStoreId=7&toStoreId=1&productId=1&quantity=1").statusCode()).isEqualTo(403);
        assertThat(scenario.post(storeStaffCookie, "/store/transfers/" + transferId + "/receive", "")
                .statusCode()).isEqualTo(302);

        assertThat(qty(1L, 1L)).isEqualTo(storeBefore + 8);
        String finalStatus = jdbc.queryForObject("select status from stock_transfers where transfer_id = ?",
                String.class, transferId);
        assertThat(finalStatus).isEqualTo(StockTransferStatus.RECEIVED.name());

        var detailRes = scenario.get("/store/transfers/" + transferId, storeStaffCookie);
        assertThat(detailRes.statusCode()).isEqualTo(200);
        assertThat(detailRes.body()).contains("Đã nhận hàng", "CERAVE-CREAM-340");
    }

    @Test
    @DisplayName("Warehouse manager can cancel IN_TRANSIT transfer via HTTP and cross-area access is blocked")
    void cancelInTransitAndCrossAreaGuardsViaHttp() throws Exception {
        String storeMgrCookie = scenario.account(STORE_MANAGER_TD);
        String whMgrCookie = scenario.account(WH_MANAGER);
        String whStaffCookie = scenario.account(WH_STAFF);

        assertThat(scenario.get("/store/transfers", whMgrCookie).statusCode()).isEqualTo(403);
        assertThat(scenario.get("/warehouse/transfers", storeMgrCookie).statusCode()).isEqualTo(403);

        int whBefore = qty(7L, 1L);
        assertThat(scenario.post(whMgrCookie, "/warehouse/transfers",
                "fromStoreId=7&toStoreId=1&productId=1&quantity=5&note=Cancel+HTTP").statusCode()).isEqualTo(302);
        long transferId = scalar("select max(transfer_id) from stock_transfers");

        var storeDetail = scenario.get("/store/transfers/" + transferId, storeMgrCookie);
        assertThat(storeDetail.statusCode()).isEqualTo(200);
        assertThat(storeDetail.body()).doesNotContain("/approve", "bạn là người tạo phiếu");
        assertThat(scenario.post(storeMgrCookie, "/store/transfers/" + transferId + "/approve", "")
                .statusCode()).isEqualTo(403);

        String approvalPath = "/warehouse/transfers/" + transferId + "/approve";
        assertThat(scenario.post(whMgrCookie, approvalPath, "").statusCode()).isEqualTo(400);
        String secondManager = "wh.mgr2.web.d3@example.com";
        createStaff(secondManager, "WAREHOUSE_MANAGER", 7L);
        String approverCookie = scenario.account(secondManager);
        assertThat(scenario.get("/warehouse/transfers/" + transferId, approverCookie).body()).contains(approvalPath);
        assertThat(scenario.post(approverCookie, approvalPath, "")
                .statusCode()).isEqualTo(302);
        assertThat(scenario.post(whStaffCookie, "/warehouse/transfers/" + transferId + "/ship", "")
                .statusCode()).isEqualTo(302);
        assertThat(qty(7L, 1L)).isEqualTo(whBefore - 5);

        assertThat(scenario.post(whMgrCookie, "/warehouse/transfers/" + transferId + "/cancel",
                "reason=Short+truck").statusCode()).isEqualTo(302);
        assertThat(qty(7L, 1L)).isEqualTo(whBefore);

        var cancelledDetail = scenario.get("/warehouse/transfers/" + transferId, whMgrCookie);
        assertThat(cancelledDetail.statusCode()).isEqualTo(200);
        assertThat(cancelledDetail.body()).contains("Đã hủy", "Short truck");
    }
}
