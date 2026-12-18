package com.oneshop;

import com.oneshop.dto.response.SlaDashboardResponse;
import com.oneshop.dto.response.SlaDashboardResponse.BreachItem;
import com.oneshop.dto.response.SlaDashboardResponse.StageMetric;
import com.oneshop.dto.response.SlaDashboardResponse.Thresholds;
import com.oneshop.dto.response.StoreResponse;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import com.oneshop.service.sla.SlaDashboardService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SlaWebIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Password123";
    private static final String COOKIE = "ONESHOP_TOKEN";
    private static final String ADMIN = "admin.sla@oneshop.test";
    private static final String WAREHOUSE_MANAGER = "wh.mgr.sla@oneshop.test";
    private static final String WAREHOUSE_STAFF = "wh.staff.sla@oneshop.test";
    private static final String UNASSIGNED_WAREHOUSE_MANAGER = "wh.unassigned.sla@oneshop.test";
    private static final String STORE_MANAGER = "store.mgr.sla@oneshop.test";
    private static final String STORE_STAFF = "store.staff.sla@oneshop.test";
    private static final String CUSTOMER = "customer.sla@oneshop.test";
    private static final String CS_AGENT = "cs.sla@oneshop.test";

    private static final StoreResponse WAREHOUSE_STORE = new StoreResponse(
            10L, "WH-HCM", "Kho tổng TP.HCM", "100 Khu Công Nghệ Cao",
            "TP.HCM", "Thủ Đức", null, null, true, false, ActiveStatus.ACTIVE);

    private static final StoreResponse RETAIL_STORE = new StoreResponse(
            20L, "TD", "OneShop Thủ Đức", "1 Võ Văn Ngân",
            "TP.HCM", "Thủ Đức", null, null, true, true, ActiveStatus.ACTIVE);

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private CustomUserDetailsService userDetailsService;

    @MockitoBean
    private SlaDashboardService slaDashboardService;

    @BeforeEach
    void setupAccounts() {
        user(ADMIN, RoleName.ADMIN);
        user(WAREHOUSE_MANAGER, RoleName.WAREHOUSE_MANAGER);
        user(WAREHOUSE_STAFF, RoleName.WAREHOUSE_STAFF);
        user(UNASSIGNED_WAREHOUSE_MANAGER, RoleName.WAREHOUSE_MANAGER);
        user(STORE_MANAGER, RoleName.STORE_MANAGER);
        user(STORE_STAFF, RoleName.STORE_STAFF);
        user(CUSTOMER, RoleName.CUSTOMER);
        user(CS_AGENT, RoleName.CS_AGENT);

        when(storeService.getAssignedStores(WAREHOUSE_MANAGER)).thenReturn(List.of(WAREHOUSE_STORE));
        when(storeService.getAssignedStores(WAREHOUSE_STAFF)).thenReturn(List.of(WAREHOUSE_STORE));
        when(storeService.getAssignedStores(STORE_MANAGER)).thenReturn(List.of(RETAIL_STORE));
        when(storeService.getAssignedStores(STORE_STAFF)).thenReturn(List.of(RETAIL_STORE));
        when(storeService.getAllStores()).thenReturn(List.of(WAREHOUSE_STORE, RETAIL_STORE));
    }

    private User user(String email, RoleName role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPasswordHash(passwordEncoder.encode(PASSWORD));
        u.setRole(new Role(role));
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(u));
        withId(u);
        return u;
    }

    private String[] as(String email) {
        return new String[]{"Cookie", COOKIE + "=" + jwtService.generateToken(userDetailsService.loadUserByUsername(email))};
    }

    private SlaDashboardResponse sampleDashboard(boolean storeScoped) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 18, 22, 30);
        Thresholds thresholds = new Thresholds(4, 4, 12, 48);
        List<StageMetric> stages = List.of(
                new StageMetric(OrderFulfillmentStatus.CONFIRMED, "PREPARE", 4, 3L, 1L, 310L, 45.5, 12L),
                new StageMetric(OrderFulfillmentStatus.PREPARING, "PACK", 4, 2L, 0L, 90L, 30.0, 10L),
                new StageMetric(OrderFulfillmentStatus.PACKED, "SHIP", 12, 1L, 1L, 900L, 120.0, 8L),
                new StageMetric(OrderFulfillmentStatus.SHIPPING, "DELIVER", 48, 0L, 0L, null, null, 0L),
                new StageMetric(OrderFulfillmentStatus.READY_FOR_PICKUP, "READY_FOR_PICKUP", null, 1L, 0L, 40L, null, 0L),
                new StageMetric(OrderFulfillmentStatus.FAILED, "FAILED", null, 0L, 0L, null, null, 0L),
                new StageMetric(OrderFulfillmentStatus.RETURNING, "RETURNING", null, 0L, 0L, null, null, 0L)
        );
        List<BreachItem> breaches = List.of(
                new BreachItem(501L, 8801L, 10L, "WH-HCM", "Kho tổng TP.HCM",
                        FulfillmentType.DELIVERY, PaymentMethod.COD,
                        OrderFulfillmentStatus.PACKED, "SHIP",
                        now.minusHours(15), 900L, 12, 180L, 1, "TRK-SLA-501"),
                new BreachItem(502L, 8802L, 10L, "WH-HCM", "Kho tổng TP.HCM",
                        FulfillmentType.DELIVERY, PaymentMethod.ONLINE,
                        OrderFulfillmentStatus.CONFIRMED, "PREPARE",
                        now.minusHours(5).minusMinutes(10), 310L, 4, 70L, 0, null)
        );
        return new SlaDashboardResponse(
                now,
                storeScoped,
                storeScoped ? List.of(10L) : List.of(),
                thresholds,
                7L,
                2L,
                stages,
                breaches
        );
    }

    @Test
    void guestsAreRedirectedToLogin() throws Exception {
        for (String path : List.of("/admin/sla", "/warehouse/sla")) {
            HttpResponse<String> response = get(path);
            assertThat(response.statusCode()).as(path).isEqualTo(302);
            assertThat(response.headers().firstValue("Location").orElseThrow()).as(path).endsWith("/login");
        }
    }

    @Test
    void adminRendersChainSlaDashboardWithStageCardsAndOrderBreachLinks() throws Exception {
        when(slaDashboardService.getChainDashboard(null)).thenReturn(sampleDashboard(false));

        HttpResponse<String> response = get("/admin/sla", as(ADMIN));
        assertThat(response.statusCode()).isEqualTo(200);
        verify(slaDashboardService).getChainDashboard(null);

        String body = response.body();
        assertThat(body).contains("data-layout=\"admin\"");
        assertThat(body).contains("Giám sát SLA toàn chuỗi");
        assertThat(body).contains("data-stage-key=\"PREPARE\"", "data-stage-key=\"PACK\"",
                "data-stage-key=\"SHIP\"", "data-stage-key=\"DELIVER\"");
        assertThat(body).contains("Kho tổng TP.HCM", "TRK-SLA-501");
        assertThat(body).contains("href=\"/admin/orders/8801\"", "href=\"/admin/orders/8802\"");
        assertThat(body).contains("href=\"/admin/sla\"");
    }

    @Test
    void adminCanFilterSlaDashboardByStoreId() throws Exception {
        SlaDashboardResponse emptyFiltered = new SlaDashboardResponse(
                LocalDateTime.of(2026, 12, 18, 22, 30), true, List.of(20L),
                new Thresholds(4, 4, 12, 48), 0L, 0L, List.of(), List.of());
        when(slaDashboardService.getChainDashboard(20L)).thenReturn(emptyFiltered);

        HttpResponse<String> response = get("/admin/sla?storeId=20", as(ADMIN));
        assertThat(response.statusCode()).isEqualTo(200);
        verify(slaDashboardService).getChainDashboard(20L);
        assertThat(response.body()).contains("Không có phần giao nào vượt ngưỡng SLA.");
    }

    @Test
    void warehouseManagerAndStaffRenderWarehouseSlaDashboardWithFulfillmentAndOrderLinks() throws Exception {
        when(slaDashboardService.getWarehouseDashboard()).thenReturn(sampleDashboard(true));

        for (String account : List.of(WAREHOUSE_MANAGER, WAREHOUSE_STAFF)) {
            HttpResponse<String> response = get("/warehouse/sla", as(account));
            assertThat(response.statusCode()).as(account).isEqualTo(200);

            String body = response.body();
            assertThat(body).contains("data-layout=\"warehouse\"");
            assertThat(body).contains("Giám sát SLA kho tổng");
            assertThat(body).contains("data-stage-key=\"PREPARE\"", "data-stage-key=\"SHIP\"");
            assertThat(body).contains("href=\"/warehouse/fulfillments/501\"",
                    "href=\"/warehouse/fulfillments/502\"",
                    "href=\"/warehouse/fulfillments?orderId=8801&amp;open=false\"",
                    "href=\"/warehouse/sla\"");
        }
    }

    @Test
    void forbiddenRolesReceive403OnAdminAndWarehouseSla() throws Exception {
        for (String role : List.of(CUSTOMER, CS_AGENT, STORE_MANAGER, STORE_STAFF)) {
            assertThat(get("/admin/sla", as(role)).statusCode()).as("%s -> /admin/sla", role).isEqualTo(403);
            assertThat(get("/warehouse/sla", as(role)).statusCode()).as("%s -> /warehouse/sla", role).isEqualTo(403);
        }

        // Cross-area isolation: warehouse roles cannot reach /admin/sla; admin cannot reach /warehouse/sla
        assertThat(get("/admin/sla", as(WAREHOUSE_MANAGER)).statusCode()).isEqualTo(403);
        assertThat(get("/admin/sla", as(WAREHOUSE_STAFF)).statusCode()).isEqualTo(403);
        assertThat(get("/warehouse/sla", as(ADMIN)).statusCode()).isEqualTo(403);

        // Unassigned warehouse account is refused by StaffStoreScopeInterceptor
        assertThat(get("/warehouse/sla", as(UNASSIGNED_WAREHOUSE_MANAGER)).statusCode()).isEqualTo(403);
    }

    @Test
    void warehouseServiceAccessDeniedReturns403() throws Exception {
        when(slaDashboardService.getWarehouseDashboard())
                .thenThrow(new AccessDeniedException("Chỉ nhân sự kho tổng được xem SLA kho."));

        HttpResponse<String> response = get("/warehouse/sla", as(WAREHOUSE_MANAGER));
        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    void navbarShowsSlaLinksOnlyToAdminAndWarehouseRoles() throws Exception {
        HttpResponse<String> adminHome = get("/", as(ADMIN));
        assertThat(adminHome.statusCode()).isEqualTo(200);
        assertThat(adminHome.body()).contains("href=\"/admin/sla\"").doesNotContain("href=\"/warehouse/sla\"");

        for (String wh : List.of(WAREHOUSE_MANAGER, WAREHOUSE_STAFF)) {
            HttpResponse<String> whHome = get("/", as(wh));
            assertThat(whHome.statusCode()).isEqualTo(200);
            assertThat(whHome.body()).contains("href=\"/warehouse/sla\"").doesNotContain("href=\"/admin/sla\"");
        }

        for (String other : List.of(CUSTOMER, CS_AGENT, STORE_MANAGER, STORE_STAFF)) {
            HttpResponse<String> otherHome = get("/", as(other));
            assertThat(otherHome.statusCode()).isEqualTo(200);
            assertThat(otherHome.body()).doesNotContain("href=\"/admin/sla\"", "href=\"/warehouse/sla\"");
        }
    }
}
