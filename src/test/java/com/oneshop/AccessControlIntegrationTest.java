package com.oneshop;

import com.oneshop.dto.response.StoreResponse;
import com.oneshop.dto.response.OrderDetailResponse;
import com.oneshop.dto.response.FulfillmentSummaryResponse;
import com.oneshop.entity.OrderFulfillment;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.Store;
import com.oneshop.repository.OrderFulfillmentRepository;
import com.oneshop.repository.OrderFulfillmentStatusHistoryRepository;
import com.oneshop.repository.OrderStatusHistoryRepository;
import com.oneshop.service.InventoryService;
import com.oneshop.service.fulfillment.AdminFulfillmentExceptionService;
import com.oneshop.service.payment.PartialRefundService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.util.ReflectionTestUtils;
import com.oneshop.dto.response.OrderViewResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.Order;
import com.oneshop.entity.OrderPaymentStatus;
import com.oneshop.entity.OrderReturn;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.OrderReturnRepository;
import com.oneshop.service.OrderViewService;
import org.springframework.data.domain.PageImpl;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.oneshop.entity.ActiveStatus;
import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.net.http.HttpResponse;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Phase 5: role-based route protection, Staff Store scope, CSRF and logout, all decided by the backend. Every request
 * here goes straight to the URL, the way a user typing it would: no menu is involved.
 */
class AccessControlIntegrationTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "Password123";
    private static final String COOKIE = "ONESHOP_TOKEN";
    private static final String CUSTOMER = "customer@oneshop.test";
    private static final String STAFF = "staff@oneshop.test";
    private static final String UNASSIGNED_STAFF = "new.staff@oneshop.test";
    private static final String UNASSIGNED_WAREHOUSE = "new.warehouse@oneshop.test";
    private static final String WAREHOUSE_STAFF = "warehouse.staff@oneshop.test";
    private static final String STORE_MANAGER = "store.manager@oneshop.test";
    private static final String WAREHOUSE_MANAGER = "warehouse.manager@oneshop.test";
    private static final String ADMIN = "admin@oneshop.test";

    private static final StoreResponse STORE = new StoreResponse(1L, "TD", "OneShop Thủ Đức", "1 Võ Văn Ngân",
            "TP.HCM", "Thủ Đức", null, null, true, true, ActiveStatus.ACTIVE);

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private CustomUserDetailsService userDetailsService;

    @MockitoBean OrderRepository orders;
    @MockitoBean OrderReturnRepository returns;
    @MockitoBean OrderViewService views;
    @MockitoBean OrderFulfillmentRepository parts;
    @MockitoBean OrderFulfillmentStatusHistoryRepository partHistory;
    @MockitoBean OrderStatusHistoryRepository orderHistory;
    @MockitoBean InventoryService inventory;
    @MockitoBean PartialRefundService refunds;
    @Autowired AdminFulfillmentExceptionService exceptions;

    @BeforeEach
    void accounts() {
        user(CUSTOMER, RoleName.CUSTOMER);
        user(STAFF, RoleName.STORE_STAFF);
        user(UNASSIGNED_STAFF, RoleName.STORE_STAFF);
        user(UNASSIGNED_WAREHOUSE, RoleName.WAREHOUSE_STAFF);
        user(WAREHOUSE_STAFF, RoleName.WAREHOUSE_STAFF);
        user(STORE_MANAGER, RoleName.STORE_MANAGER);
        user(WAREHOUSE_MANAGER, RoleName.WAREHOUSE_MANAGER);
        user(ADMIN, RoleName.ADMIN);
        when(storeService.getAssignedStores(STAFF)).thenReturn(List.of(STORE));
        when(storeService.getAssignedStores(WAREHOUSE_STAFF)).thenReturn(List.of(STORE));
        when(storeService.getAssignedStores(STORE_MANAGER)).thenReturn(List.of(STORE));
        when(storeService.getAssignedStores(WAREHOUSE_MANAGER)).thenReturn(List.of(STORE));
    }

    private User user(String email, RoleName role) {
        User user = new User();
        user.setEmail(email);
        user.setFullName(email);
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        user.setRole(new Role(role));
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        withId(user);
        return user;
    }

    /** The JWT cookie a browser would send after logging in as this account. */
    private String[] as(String email) {
        return new String[]{"Cookie", COOKIE + "=" + jwtService.generateToken(userDetailsService.loadUserByUsername(email))};
    }

    private int status(String path, String... headers) throws Exception {
        return get(path, headers).statusCode();
    }

    // ---------------------------------------------------------------- route protection by role

    @Test
    void guestsAreSentToLoginForEveryProtectedArea() throws Exception {
        for (String path : List.of("/cart", "/staff", "/staff/orders", "/store", "/warehouse",
                "/admin", "/admin/stores", "/cs", "/cs/orders", "/cs/reviews", "/anything-else")) {
            HttpResponse<String> response = get(path);

            assertThat(response.statusCode()).as(path).isEqualTo(302);
            assertThat(response.headers().firstValue("Location").orElseThrow()).as(path).endsWith("/login");
        }
        assertThat(status("/api/staff/orders")).isEqualTo(401);
        assertThat(status("/api/admin/stores")).isEqualTo(401);
        assertThat(status("/api/cs/orders")).isEqualTo(401);
    }

    @Test
    void csLoginOpensReadOnlyOrdersWithMaskedReturnAccount() throws Exception {
        String cs = "cs@oneshop.test";
        user(cs, RoleName.CS_AGENT);
        var login = webLogin(cs);
        assertThat(login.headers().firstValue("Location").orElseThrow()).endsWith("/cs");
        String cookie = jwtCookie(login).split(";")[0];
        var dashboard = get("/cs", "Cookie", cookie);
        assertThat(dashboard.statusCode()).isEqualTo(200);
        assertThat(dashboard.body()).contains("href=\"/cs/orders\"", "href=\"/cs/reviews\"", "href=\"/cs\"");

        Order order = new Order();
        var view = new OrderViewResponse(42L, 1L, "Store", null, LocalDateTime.now(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, OrderPaymentStatus.PAID, OrderStatus.COMPLETED, "Test", "0912345678", "Street",
                BigDecimal.TEN, null, null, null, null);
        when(orders.searchAdmin(null, "42", "", null, null, null, null, null, com.oneshop.service.query.Paging.page(0, 20)))
                .thenReturn(new PageImpl<>(List.of(order)));
        when(views.summary(order, false, null)).thenReturn(view);
        when(orders.findById(42L)).thenReturn(Optional.of(order));
        when(views.detail(order, false, null)).thenReturn(new OrderDetailResponse(view, List.of(), List.of(), List.of()));
        OrderReturn request = new OrderReturn();
        request.setStatus(OrderReturnStatus.REQUESTED);
        request.setRefundAccountNumber("123456789012");
        when(returns.findByOrderId(42L)).thenReturn(Optional.of(request));
        var list = get("/cs/orders?orderId=42", "Cookie", cookie);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.body()).contains("href=\"/cs/orders/42\"").doesNotContain("123456789012");
        var detail = get("/cs/orders/42", "Cookie", cookie);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("****9012").doesNotContain("123456789012", "undeliverable", "real-refunds");
        assertThat(post("/cs/orders/42", "application/x-www-form-urlencoded", "",
                "Authorization", "Bearer " + cookie.split("=", 2)[1]).statusCode()).isEqualTo(403);
        for (String path : List.of("/admin/orders/42/fulfillments/1/undeliverable", "/admin/payments/42/real-refunds/1/confirm")) {
            assertThat(post(path, "application/x-www-form-urlencoded", "_csrf=" + csrfField(detail),
                    "Cookie", cookie + "; " + csrfCookie(detail)).statusCode()).as(path).isEqualTo(403);
        }
        assertThat(post("/cs/orders/42", "application/x-www-form-urlencoded", "_csrf=" + csrfField(detail),
                "Cookie", cookie + "; " + csrfCookie(detail)).statusCode()).isEqualTo(405);
    }

    @ParameterizedTest
    @EnumSource(FulfillmentType.class)
    void csReopensOnlyFailedPartsWithoutStockOrRefund(FulfillmentType type) throws Exception {
        String cs = "cs@oneshop.test";
        user(cs, RoleName.CS_AGENT);
        Order order = new Order();
        order.setOrderStatus(OrderStatus.NEEDS_ATTENTION);
        order.setPaymentMethod(PaymentMethod.ONLINE);
        order.setPaymentStatus(OrderPaymentStatus.PAID);
        Store store = new Store();
        store.setStatus(ActiveStatus.ACTIVE);
        store.setDeliveryEnabled(true);
        store.setPickupEnabled(true);
        OrderFulfillment part = new OrderFulfillment();
        ReflectionTestUtils.setField(part, "id", 7L);
        part.setStore(store);
        part.setFulfillmentType(type);
        part.setStatus(OrderFulfillmentStatus.FAILED);
        part.setReadyAt(LocalDateTime.now());
        part.setPickupCode("123456");
        when(orders.findById(42L)).thenReturn(Optional.of(order));
        when(orders.findByIdForUpdate(42L)).thenReturn(Optional.of(order));
        when(parts.findByOrderIdForUpdate(42L)).thenReturn(List.of(part));
        var view = new OrderViewResponse(42L, 1L, "Store", null, LocalDateTime.now(), type,
                PaymentMethod.ONLINE, OrderPaymentStatus.PAID, OrderStatus.NEEDS_ATTENTION, "Test", "0912345678",
                "Street", BigDecimal.TEN, null, null, null, null);
        when(views.detail(order, false, null)).thenReturn(new OrderDetailResponse(view, List.of(), List.of(), List.of(),
                List.of(new FulfillmentSummaryResponse(7L, 1L, "Store", "Street", type, part.getStatus(), List.of()),
                        new FulfillmentSummaryResponse(8L, 2L, "Other", "Street", type, OrderFulfillmentStatus.COMPLETED, List.of()))));
        var page = get("/cs/orders/42", as(cs));
        String path = "/cs/orders/42/fulfillments/7/redeliver";
        assertThat(page.body()).contains(path).doesNotContain("/8/redeliver", "undeliverable", "real-refunds");
        String cookie = as(cs)[1] + "; " + csrfCookie(page);
        String form = "_csrf=" + csrfField(page) + "&reason=Tomorrow&goodsAtStore=true&goods=RETURNED";
        var response = post(path, "application/x-www-form-urlencoded", form, "Cookie", cookie);
        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow()).endsWith("/cs/orders/42?redelivery=opened");
        assertThat(part.getStatus()).isEqualTo(type == FulfillmentType.DELIVERY
                ? OrderFulfillmentStatus.PACKED : OrderFulfillmentStatus.READY_FOR_PICKUP);
        assertThat(part.getNote()).contains("[CS_AGENT_REDELIVER]", cs, "Tomorrow");
        assertThat(post(path, "application/x-www-form-urlencoded", form, "Cookie", cookie)
                .headers().firstValue("Location").orElseThrow()).endsWith("?redelivery=blocked");
        verify(parts).saveAndFlush(part);
        verifyNoInteractions(inventory, refunds);
    }

    @Test
    @WithMockUser(roles = "CS_AGENT")
    void csCannotAccessAdminPreviewOrMarkUndeliverable() {
        assertThatThrownBy(() -> exceptions.getException(42L)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> exceptions.markUndeliverable(42L, 7L,
                AdminFulfillmentExceptionService.GoodsStatus.RETURNED, "Returned")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(orders, inventory, refunds);
    }

    @Test
    void customerSupportAndOtherWorkAreasAreIsolated() throws Exception {
        String cs = "cs@oneshop.test";
        user(cs, RoleName.CS_AGENT);
        for (String path : List.of("/admin", "/admin/reviews", "/warehouse", "/store", "/staff")) {
            assertThat(status(path, as(cs))).as(path).isEqualTo(403);
        }
        var form = get("/login");
        for (String email : List.of(ADMIN, CUSTOMER, STAFF, STORE_MANAGER, WAREHOUSE_STAFF, WAREHOUSE_MANAGER)) {
            assertThat(post("/cs/orders/42/fulfillments/7/redeliver", "application/x-www-form-urlencoded",
                    "_csrf=" + csrfField(form) + "&reason=Tomorrow&goodsAtStore=true",
                    "Cookie", as(email)[1] + "; " + csrfCookie(form)).statusCode()).as(email).isEqualTo(403);
            for (String path : List.of("/cs", "/cs/orders", "/cs/orders/1", "/cs/reviews", "/api/cs/orders")) {
                assertThat(status(path, as(email))).as("%s %s", email, path).isEqualTo(403);
            }
        }
    }

    @Test
    void publicPagesNeedNoLogin() throws Exception {
        for (String path : List.of("/", "/login", "/register", "/health")) {
            assertThat(status(path)).as(path).isEqualTo(200);
        }
    }

    @Test
    void customerReachesTheClientAreaOnly() throws Exception {
        assertThat(status("/cart", as(CUSTOMER))).isEqualTo(200);
        assertThat(status("/staff", as(CUSTOMER))).isEqualTo(403);
        assertThat(status("/staff/orders", as(CUSTOMER))).isEqualTo(403);
        assertThat(status("/store", as(CUSTOMER))).isEqualTo(403);
        assertThat(status("/warehouse", as(CUSTOMER))).isEqualTo(403);
        assertThat(status("/api/staff/orders", as(CUSTOMER))).isEqualTo(403);
        assertThat(status("/admin", as(CUSTOMER))).isEqualTo(403);
        assertThat(status("/api/admin/stores", as(CUSTOMER))).isEqualTo(403);
    }

    @Test
    void staffReachesTheStaffAreaOnly() throws Exception {
        assertThat(status("/staff", as(STAFF))).isEqualTo(200);
        assertThat(status("/store", as(STAFF))).isEqualTo(200);
        assertThat(status("/warehouse", as(STAFF))).isEqualTo(403);
        assertThat(status("/admin", as(STAFF))).isEqualTo(403);
        assertThat(status("/admin/stores", as(STAFF))).isEqualTo(403);
        assertThat(status("/api/admin/stores", as(STAFF))).isEqualTo(403);
        // a Staff account is not a shopper
        assertThat(status("/cart", as(STAFF))).isEqualTo(403);
    }

    @Test
    void warehouseAndStoreAreasEnforceRolePartition() throws Exception {
        assertThat(status("/warehouse", as(WAREHOUSE_STAFF))).isEqualTo(200);
        assertThat(status("/warehouse/fulfillments", as(WAREHOUSE_STAFF))).isEqualTo(200);
        assertThat(status("/warehouse/stock", as(WAREHOUSE_STAFF))).isEqualTo(200);
        assertThat(status("/warehouse/transfers", as(WAREHOUSE_STAFF))).isEqualTo(200);
        assertThat(status("/store", as(WAREHOUSE_STAFF))).isEqualTo(403);
        assertThat(status("/store/stock", as(WAREHOUSE_STAFF))).isEqualTo(403);
        assertThat(status("/store/transfers", as(WAREHOUSE_STAFF))).isEqualTo(403);
        assertThat(status("/store/fulfillments/pickup", as(WAREHOUSE_STAFF))).isEqualTo(403);
        assertThat(status("/store/fulfillments/express", as(WAREHOUSE_STAFF))).isEqualTo(403);

        assertThat(status("/store", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/fulfillments", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/fulfillments/pickup", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/fulfillments/express", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/stock", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/transfers", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/orders", as(STAFF))).isEqualTo(200);
        assertThat(status("/warehouse", as(STAFF))).isEqualTo(403);
        assertThat(status("/warehouse/fulfillments", as(STAFF))).isEqualTo(403);
        assertThat(status("/warehouse/stock", as(STAFF))).isEqualTo(403);
        assertThat(status("/warehouse/transfers", as(STAFF))).isEqualTo(403);

        assertThat(status("/store", as(STORE_MANAGER))).isEqualTo(200);
        assertThat(status("/store/fulfillments/express", as(STORE_MANAGER))).isEqualTo(200);
        assertThat(status("/store/transfers", as(STORE_MANAGER))).isEqualTo(200);
        assertThat(status("/warehouse", as(WAREHOUSE_MANAGER))).isEqualTo(200);
        assertThat(status("/warehouse/transfers", as(WAREHOUSE_MANAGER))).isEqualTo(200);
        assertThat(status("/warehouse", as(STORE_MANAGER))).isEqualTo(403);
        assertThat(status("/warehouse/transfers", as(STORE_MANAGER))).isEqualTo(403);
        assertThat(status("/store", as(WAREHOUSE_MANAGER))).isEqualTo(403);
        assertThat(status("/store/fulfillments/express", as(WAREHOUSE_MANAGER))).isEqualTo(403);
        assertThat(status("/store/transfers", as(WAREHOUSE_MANAGER))).isEqualTo(403);

        // legacy /staff alias remains available to the four staff roles
        assertThat(status("/staff", as(WAREHOUSE_STAFF))).isEqualTo(200);
        assertThat(status("/staff", as(STORE_MANAGER))).isEqualTo(200);
    }

    @Test
    void adminReachesTheAdminAreaOnly() throws Exception {
        assertThat(status("/admin", as(ADMIN))).isEqualTo(200);
        // the Staff/Store/Warehouse areas are scoped to assigned Stores; Admin manages the chain from /admin
        assertThat(status("/staff", as(ADMIN))).isEqualTo(403);
        assertThat(status("/store", as(ADMIN))).isEqualTo(403);
        assertThat(status("/warehouse", as(ADMIN))).isEqualTo(403);
        assertThat(status("/api/staff/orders", as(ADMIN))).isEqualTo(403);
        assertThat(status("/cart", as(ADMIN))).isEqualTo(403);
    }

    @Test
    void forbiddenPagesRenderTheErrorPageNotTheProtectedContent() throws Exception {
        // as a browser asks for it (without Accept: text/html the same 403 comes back as JSON)
        HttpResponse<String> response = get("/admin", "Accept", "text/html", as(CUSTOMER)[0], as(CUSTOMER)[1]);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("Bạn không có quyền truy cập");
        assertThat(response.body()).doesNotContain("data-layout=\"admin\"", "Tổng quan toàn chuỗi");
    }

    @Test
    void decoratorsCannotBeRequestedDirectlyEvenByAdmin() throws Exception {
        for (String path : List.of("/decorators/client", "/decorators/staff", "/decorators/warehouse",
                "/decorators/store", "/decorators/admin")) {
            assertThat(status(path, as(ADMIN))).as(path).isEqualTo(403);
        }
    }

    // ---------------------------------------------------------------- the role comes from the database, per request

    @Test
    void disabledAccountLosesAccessEvenWithAStillValidToken() throws Exception {
        String[] cookie = as(CUSTOMER);
        assertThat(status("/cart", cookie)).isEqualTo(200);

        user(CUSTOMER, RoleName.CUSTOMER).setStatus(ActiveStatus.INACTIVE);

        assertThat(status("/cart", cookie)).isEqualTo(302);
    }

    @Test
    void roleInsideTheTokenIsNotTrusted() throws Exception {
        // token issued while the account was ADMIN ...
        String[] cookie = as(ADMIN);
        assertThat(status("/admin", cookie)).isEqualTo(200);

        // ... the account is then demoted in the database
        user(ADMIN, RoleName.CUSTOMER);

        assertThat(status("/admin", cookie)).isEqualTo(403);
    }

    // ---------------------------------------------------------------- Staff Store scope (BR-14)

    @Test
    void assignedStaffSeesTheirStore() throws Exception {
        HttpResponse<String> response = get("/staff", as(STAFF));

        assertThat(response.body()).contains("OneShop Thủ Đức", "Phần giao cần xử lý");
        assertThat(response.body()).doesNotContain("id=\"no-store-scope\"", "Chưa được phân công");

        HttpResponse<String> store = get("/store", as(STAFF));
        assertThat(store.statusCode()).isEqualTo(200);
        assertThat(store.body()).contains("data-layout=\"store\"", "OneShop Thủ Đức", "Phần giao cần xử lý");
        assertThat(store.body()).doesNotContain("id=\"no-store-scope\"");

        HttpResponse<String> warehouse = get("/warehouse", as(WAREHOUSE_STAFF));
        assertThat(warehouse.statusCode()).isEqualTo(200);
        assertThat(warehouse.body()).contains("data-layout=\"warehouse\"", "OneShop Thủ Đức", "Phần giao cần xử lý");
    }

    @Test
    void staffWithoutActiveAssignmentGetsNoStoreData() throws Exception {
        HttpResponse<String> landing = get("/staff", as(UNASSIGNED_STAFF));

        // the landing page only explains the situation: no Store, no Store sections
        assertThat(landing.statusCode()).isEqualTo(200);
        assertThat(landing.body()).contains("id=\"no-store-scope\"", "Chưa được phân công");
        assertThat(landing.body()).doesNotContain("Phần giao cần xử lý", "<table", "OneShop Thủ Đức");

        // the canonical areas behave the same for their own roles
        HttpResponse<String> store = get("/store", as(UNASSIGNED_STAFF));
        assertThat(store.statusCode()).isEqualTo(200);
        assertThat(store.body()).contains("id=\"no-store-scope\"", "Chưa được phân công")
                .doesNotContain("Phần giao cần xử lý", "OneShop Thủ Đức");
        HttpResponse<String> warehouse = get("/warehouse", as(UNASSIGNED_WAREHOUSE));
        assertThat(warehouse.statusCode()).isEqualTo(200);
        assertThat(warehouse.body()).contains("id=\"no-store-scope\"", "Chưa được phân công")
                .doesNotContain("Phần giao cần xử lý", "OneShop Thủ Đức");

        // everything else in the staff areas is refused by the backend
        assertThat(status("/staff/orders", as(UNASSIGNED_STAFF))).isEqualTo(403);
        assertThat(status("/staff/stock", as(UNASSIGNED_STAFF))).isEqualTo(403);
        assertThat(status("/store/stock", as(UNASSIGNED_STAFF))).isEqualTo(403);
        assertThat(status("/store/orders", as(UNASSIGNED_STAFF))).isEqualTo(403);
        assertThat(status("/warehouse/stock", as(UNASSIGNED_WAREHOUSE))).isEqualTo(403);
        assertThat(status("/warehouse/fulfillments", as(UNASSIGNED_WAREHOUSE))).isEqualTo(403);
        assertThat(status("/api/staff/orders", as(UNASSIGNED_STAFF))).isEqualTo(403);
    }

    @Test
    void assignedStaffPassesTheScopeCheckOnInnerPages() throws Exception {
        // read-only queues and consoles pass the same assignment check
        assertThat(status("/staff/orders", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/fulfillments/pickup", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/stock", as(STAFF))).isEqualTo(200);
        assertThat(status("/store/orders", as(STAFF))).isEqualTo(200);
    }

    @Test
    void unassignedStaffIsDeniedExpressQueue() throws Exception {
        assertThat(status("/store/fulfillments/express", as(UNASSIGNED_STAFF))).isEqualTo(403);
    }

    @Test
    void stateChangingWarehouseAndStoreFormsRequireCsrf() throws Exception {
        String[] warehouse = as(WAREHOUSE_STAFF);
        String[] store = as(STAFF);
        String bearerWarehouse = "Bearer " + warehouse[1].substring((COOKIE + "=").length());
        String bearerStore = "Bearer " + store[1].substring((COOKIE + "=").length());

        assertThat(post("/warehouse/stock/1/adjust", "application/x-www-form-urlencoded", "newQuantity=1",
                warehouse).statusCode()).isEqualTo(403);
        assertThat(post("/warehouse/stock/1/adjust", "application/x-www-form-urlencoded", "newQuantity=1",
                "Authorization", bearerWarehouse).statusCode()).isEqualTo(403);
        assertThat(post("/warehouse/returns/items/1/restock", "application/x-www-form-urlencoded", "note=x",
                warehouse).statusCode()).isEqualTo(403);
        assertThat(post("/store/stock/1/adjust", "application/x-www-form-urlencoded", "newQuantity=1",
                store).statusCode()).isEqualTo(403);
        assertThat(post("/store/fulfillments/1/prepare", "application/x-www-form-urlencoded", "",
                "Authorization", bearerStore).statusCode()).isEqualTo(403);
        assertThat(post("/warehouse/transfers", "application/x-www-form-urlencoded", "fromStoreId=7&toStoreId=1",
                as(WAREHOUSE_MANAGER)).statusCode()).isEqualTo(403);
        assertThat(post("/store/transfers/1/receive", "application/x-www-form-urlencoded", "",
                store).statusCode()).isEqualTo(403);
    }

    @Test
    void staffCannotChooseTheirStoreThroughTheRequest() throws Exception {
        String wanted = "/staff?storeId=2&store_id=2&assignedStores=2";

        // unassigned Staff stays without a Store whatever the request says
        HttpResponse<String> unassigned = get(wanted, as(UNASSIGNED_STAFF));
        assertThat(unassigned.body()).contains("id=\"no-store-scope\"");
        assertThat(status("/staff/orders?storeId=1", as(UNASSIGNED_STAFF))).isEqualTo(403);
        assertThat(status("/staff/orders", "X-Store-Id", "1", as(UNASSIGNED_STAFF)[0], as(UNASSIGNED_STAFF)[1]))
                .isEqualTo(403);

        // assigned Staff keeps exactly the Store of the assignment
        HttpResponse<String> assigned = get(wanted, as(STAFF));
        assertThat(assigned.body()).contains("OneShop Thủ Đức", "TD · Thủ Đức");

        // the scope was looked up by the authenticated e-mail only
        verify(storeService, never()).getAssignedStores("2");
    }

    // ---------------------------------------------------------------- login, CSRF, logout

    @Test
    void webLoginSendsEachRoleToItsArea() throws Exception {
        assertThat(webLogin(CUSTOMER).headers().firstValue("Location").orElseThrow()).endsWith("/");
        assertThat(webLogin(STAFF).headers().firstValue("Location").orElseThrow()).endsWith("/store");
        assertThat(webLogin(STORE_MANAGER).headers().firstValue("Location").orElseThrow()).endsWith("/store");
        assertThat(webLogin(WAREHOUSE_STAFF).headers().firstValue("Location").orElseThrow()).endsWith("/warehouse");
        assertThat(webLogin(WAREHOUSE_MANAGER).headers().firstValue("Location").orElseThrow()).endsWith("/warehouse");
        assertThat(webLogin(ADMIN).headers().firstValue("Location").orElseThrow()).endsWith("/admin");
    }

    @Test
    void jwtCookieIsHttpOnlyAndNeverExposedInThePage() throws Exception {
        HttpResponse<String> login = webLogin(STAFF);
        String cookie = jwtCookie(login);

        assertThat(cookie).contains("HttpOnly", "SameSite=Lax", "Path=/");
        String token = cookie.split(";")[0].substring((COOKIE + "=").length());
        assertThat(login.body()).doesNotContain(token);
        assertThat(get("/staff", "Cookie", COOKIE + "=" + token).body()).doesNotContain(token);
    }

    @Test
    void stateChangingRequestWithTheJwtCookieButNoCsrfTokenIsRejected() throws Exception {
        // what a cross-site form post would look like: the browser attaches the cookie, the attacker has no CSRF token
        HttpResponse<String> logout = post("/logout", "application/x-www-form-urlencoded", "", as(CUSTOMER));

        assertThat(logout.statusCode()).isEqualTo(403);
        assertThat(logout.headers().allValues("Set-Cookie")).noneMatch(c -> c.startsWith(COOKIE + "="));
    }

    @Test
    void csrfTokenOfALoggedInUserStaysValidAcrossPagesAndSubmits() throws Exception {
        String jwt = as(CUSTOMER)[1];
        // a page opened earlier (first tab, or the page the Back button returns to)
        HttpResponse<String> earlierPage = get("/", "Cookie", jwt);
        String field = csrfField(earlierPage);
        String cookies = jwt + "; " + csrfCookie(earlierPage);

        // other pages are viewed in the meantime: the token cookie is not replaced
        for (String path : List.of("/", "/cart", "/login")) {
            assertThat(get(path, "Cookie", cookies).headers().allValues("Set-Cookie"))
                    .as(path).noneMatch(c -> c.startsWith("XSRF-TOKEN="));
        }

        // the form of the earlier page can still be submitted, more than once
        for (int i = 0; i < 2; i++) {
            HttpResponse<String> submit = post("/stores/clear", "application/x-www-form-urlencoded", "_csrf=" + field,
                    "Cookie", cookies);
            assertThat(submit.statusCode()).as("submit " + i).isEqualTo(302);
            assertThat(submit.headers().allValues("Set-Cookie")).noneMatch(c -> c.startsWith("XSRF-TOKEN="));
        }
        // and a write without the token is still refused
        assertThat(post("/stores/clear", "application/x-www-form-urlencoded", "", "Cookie", cookies).statusCode())
                .isEqualTo(403);
        assertThat(post("/stores/clear", "application/x-www-form-urlencoded", "_csrf=not-the-token", "Cookie", cookies)
                .statusCode()).isEqualTo(403);
    }

    @Test
    void logoutNeedsPostAndClearsTheJwtCookie() throws Exception {
        String jwt = as(CUSTOMER)[1];
        // GET /logout does not log out (and is not a public page)
        assertThat(get("/logout", "Cookie", jwt).headers().allValues("Set-Cookie"))
                .noneMatch(c -> c.startsWith(COOKIE + "="));

        // the logout form of the page carries the CSRF token
        HttpResponse<String> page = get("/", "Cookie", jwt);
        String csrfField = csrfField(page);
        String csrfCookie = csrfCookie(page);

        HttpResponse<String> logout = post("/logout", "application/x-www-form-urlencoded", "_csrf=" + csrfField,
                "Cookie", jwt + "; " + csrfCookie);

        assertThat(logout.statusCode()).isEqualTo(302);
        assertThat(logout.headers().firstValue("Location").orElseThrow()).endsWith("/login?logout");
        String cleared = logout.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith(COOKIE + "=")).findFirst().orElseThrow();
        assertThat(cleared).startsWith(COOKIE + "=;").contains("Max-Age=0");
    }

    // ---------------------------------------------------------------- registration

    @Test
    void registrationAlwaysCreatesACustomerWithAHashedPassword() throws Exception {
        when(roleRepository.findByName(RoleName.CUSTOMER)).thenReturn(Optional.of(new Role(RoleName.CUSTOMER)));
        when(roleRepository.findByName(RoleName.ADMIN)).thenReturn(Optional.of(new Role(RoleName.ADMIN)));
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        HttpResponse<String> form = get("/register");
        // a visitor trying to pick their own role
        String body = "fullName=New+User&userName=%20New.User_01%20&email=New.User%40oneshop.test&password=" + PASSWORD
                + "&role=ADMIN&role.name=ADMIN&roleId=3&_csrf=" + csrfField(form);
        HttpResponse<String> response = post("/register", "application/x-www-form-urlencoded", body,
                "Cookie", csrfCookie(form));

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location").orElseThrow()).endsWith("/login?registered");
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getRole().getName()).isEqualTo(RoleName.CUSTOMER);
        assertThat(saved.getValue().getEmail()).isEqualTo("new.user@oneshop.test");
        assertThat(saved.getValue().getUserName()).isEqualTo("New.User_01");
        assertThat(saved.getValue().getPasswordHash()).startsWith("$2").doesNotContain(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, saved.getValue().getPasswordHash())).isTrue();
    }

    @Test
    void registrationRejectsATakenEmailAndWeakInput() throws Exception {
        when(userRepository.existsByEmail(CUSTOMER)).thenReturn(true);

        HttpResponse<String> form = get("/register");
        HttpResponse<String> taken = post("/register", "application/x-www-form-urlencoded",
                "fullName=Someone&userName=someone01&email=" + CUSTOMER.replace("@", "%40") + "&password=" + PASSWORD
                        + "&_csrf=" + csrfField(form), "Cookie", csrfCookie(form));
        assertThat(taken.statusCode()).isEqualTo(200);
        assertThat(taken.body()).contains("Email đã được sử dụng");

        HttpResponse<String> weak = post("/register", "application/x-www-form-urlencoded",
                "fullName=Someone&userName=someone01&email=someone%40oneshop.test&password=short&_csrf=" + csrfField(form),
                "Cookie", csrfCookie(form));
        assertThat(weak.statusCode()).isEqualTo(200);
        assertThat(weak.body()).contains("Mật khẩu từ 8 đến 72 ký tự");

        verify(userRepository, never()).saveAndFlush(any(User.class));
    }

    @Test
    void registrationRejectsATakenOrMalformedUserName() throws Exception {
        when(userRepository.existsByUserNameIgnoreCase("Taken.Name")).thenReturn(true);
        HttpResponse<String> form = get("/register");

        HttpResponse<String> taken = post("/register", "application/x-www-form-urlencoded",
                "fullName=Someone&userName=Taken.Name&email=free%40oneshop.test&password=" + PASSWORD
                        + "&_csrf=" + csrfField(form), "Cookie", csrfCookie(form));
        assertThat(taken.statusCode()).isEqualTo(200);
        assertThat(taken.body()).contains("Tên đăng nhập đã được sử dụng");

        for (String bad : List.of("ab", "has%40at", "with+space", "x".repeat(31))) {
            HttpResponse<String> response = post("/register", "application/x-www-form-urlencoded",
                    "fullName=Someone&userName=" + bad + "&email=free%40oneshop.test&password=" + PASSWORD
                            + "&_csrf=" + csrfField(form), "Cookie", csrfCookie(form));
            assertThat(response.statusCode()).as(bad).isEqualTo(200);
            assertThat(response.body()).as(bad).contains("Tên đăng nhập");
        }
        verify(userRepository, never()).saveAndFlush(any(User.class));
    }

    @Test
    void passwordLongerThan72BytesIsAFieldErrorNotA500() throws Exception {
        HttpResponse<String> form = get("/register");
        String bytes72 = "%E1%BA%A5".repeat(24);   // 24 x "ấ" = 24 characters = 72 UTF-8 bytes
        String bytes90 = "%E1%BA%A5".repeat(30);   // 30 characters = 90 bytes: passes @Size, exceeds BCrypt
        String ascii73 = "a".repeat(73);

        for (String password : List.of(bytes90, "%E1%BA%A5".repeat(25), ascii73)) {
            HttpResponse<String> response = post("/register", "application/x-www-form-urlencoded",
                    "fullName=Someone&userName=someone01&email=someone%40oneshop.test&password=" + password
                            + "&_csrf=" + csrfField(form), "Cookie", csrfCookie(form));
            assertThat(response.statusCode()).as(password).isEqualTo(200);
            assertThat(response.body()).as(password).contains("Mật khẩu");
        }
        verify(userRepository, never()).saveAndFlush(any(User.class));

        // exactly 72 bytes is still accepted
        when(roleRepository.findByName(RoleName.CUSTOMER)).thenReturn(Optional.of(new Role(RoleName.CUSTOMER)));
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        HttpResponse<String> ok = post("/register", "application/x-www-form-urlencoded",
                "fullName=Someone&userName=someone01&email=someone%40oneshop.test&password=" + bytes72
                        + "&_csrf=" + csrfField(form), "Cookie", csrfCookie(form));
        assertThat(ok.statusCode()).isEqualTo(302);
        assertThat(ok.headers().firstValue("Location").orElseThrow()).endsWith("/login?registered");
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> webLogin(String email) throws Exception {
        HttpResponse<String> form = get("/login");
        HttpResponse<String> login = post("/login", "application/x-www-form-urlencoded",
                "email=" + email.replace("@", "%40") + "&password=" + PASSWORD + "&_csrf=" + csrfField(form),
                "Cookie", csrfCookie(form));
        assertThat(login.statusCode()).isEqualTo(302);
        return login;
    }

    private static String jwtCookie(HttpResponse<String> response) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith(COOKIE + "=")).findFirst().orElseThrow();
    }

    private static String csrfField(HttpResponse<String> page) {
        Matcher csrf = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(csrf.find()).as("page has a CSRF form field").isTrue();
        return csrf.group(1);
    }

    private static String csrfCookie(HttpResponse<String> page) {
        return page.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("XSRF-TOKEN=")).map(c -> c.split(";")[0]).findFirst().orElseThrow();
    }
}
