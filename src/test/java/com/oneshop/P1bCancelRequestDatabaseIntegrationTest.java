package com.oneshop;

import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.OrderCancelRequestResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderCancelRequestStatus;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import com.oneshop.service.payment.OrderCancelRequestService;
import com.oneshop.service.payment.OrderCancelRequestService.Decision;
import com.oneshop.service.payment.PaymentReconciliationService;
import com.oneshop.service.payment.PaymentReconciliationService.SimulatedResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.oneshop.FulfillmentFixtures.ADDRESS;
import static com.oneshop.FulfillmentFixtures.ALICE;
import static com.oneshop.FulfillmentFixtures.SERUM;
import static com.oneshop.FulfillmentFixtures.STAFF_THUDUC;
import static com.oneshop.FulfillmentFixtures.STAFF_WH;
import static com.oneshop.FulfillmentFixtures.WH_HCM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * D5 on the real MySQL: customer cancel request from PREPARING/PACKED, four-eyes manager/admin approval or rejection,
 * stock restoration, full refund request for a paid ONLINE Order and promotion-use release; the customer/manager HTTP
 * flow is exercised too.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payment.timeout-worker-enabled=false"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class P1bCancelRequestDatabaseIntegrationTest {

    static final String ADMIN = "admin@example.com";
    static final String MANAGER_EMAIL = "p1b.warehouse.manager@example.com";

    @LocalServerPort int port;
    @Autowired CheckoutService checkout;
    @Autowired CartService cartService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired ProductRepository productRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired StaffFulfillmentService staff;
    @Autowired PaymentReconciliationService reconciliation;
    @Autowired com.oneshop.service.inventory.batch.BatchInventoryService batches;
    @Autowired OrderCancelRequestService cancelRequests;
    @Autowired JwtService jwt;
    @Autowired CustomUserDetailsService userDetails;
    @Autowired JdbcTemplate jdbc;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private final List<Long> temporaryUsers = new ArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run against an isolated oneshop*_test database");
        guard.remember();
        data = new FulfillmentFixtures(jdbc, cartService, checkout, cartRepository, cartItemRepository,
                productRepository, storeRepository, storeProductRepository);
    }

    @AfterEach
    void restore() {
        if (guard != null) {
            guard.restore();
        }
        for (long user : temporaryUsers) {
            jdbc.update("delete from staff_store_assignments where user_id = ?", user);
            jdbc.update("delete from users where user_id = ?", user);
        }
        temporaryUsers.clear();
    }

    // ------------------------------------------------------------------ helpers

    private long userId(String email) {
        return jdbc.queryForObject("select user_id from users where email = ?", Long.class, email);
    }

    private String openFixedPromotion(int value, int minOrder) {
        String code = "P1BC" + (System.nanoTime() % 1_000_000_000L);
        jdbc.update("insert into promotions(code, name, discount_type, discount_value, max_discount_amount, "
                        + "min_order_amount, usage_limit, used_count, per_user_limit, status) "
                        + "values (?, ?, 'FIXED', ?, NULL, ?, 50, 0, 5, 'ACTIVE')",
                code, "P1b cancel " + code, value, minOrder);
        return code;
    }

    private long createTemporaryStaff(String email, String roleName, String storeCode, String fullName) {
        long roleId = jdbc.queryForObject("select role_id from roles where name = ?", Long.class, roleName);
        long storeId = data.storeId(storeCode);
        long id = MySqlFixtures.insert(jdbc, "insert into users(role_id, email, password_hash, full_name, status) "
                        + "values (?, ?, ?, ?, 'ACTIVE')",
                roleId, email, "$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW", fullName);
        jdbc.update("insert into staff_store_assignments(user_id, store_id, status) values (?, ?, 'ACTIVE')", id, storeId);
        temporaryUsers.add(id);
        return id;
    }

    private void act(String staffEmail, long fulfillment, FulfillmentAction action, String input) {
        data.asStaff(staffEmail, () -> staff.perform(fulfillment, action, input));
    }

    /** Real checkout ONLINE Order at the warehouse with a promotion, paid, then PREPARING. */
    private long onlinePreparingOrderWithPromotion(String promotion) {
        data.isolate(SERUM, WH_HCM, 12);
        long line = data.addToCart(ALICE, SERUM, 3);
        long order = checkout.placeOrder(ALICE, new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, "Người Nhận", "0912345678", ADDRESS, null, null, null, promotion))
                .orders().getFirst().orderId();
        data.asRole(ALICE, "ROLE_CUSTOMER", () -> reconciliation.simulate(ALICE, order, data.attemptId(order),
                SimulatedResult.SUCCESS));
        long part = data.onlyFulfillment(order);
        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("PREPARING");
        return order;
    }

    private long codOrderAt(OrderFulfillmentStatus stage) {
        long order = data.codDelivery(WH_HCM, SERUM, 2);
        long part = data.onlyFulfillment(order);
        if (stage == OrderFulfillmentStatus.CONFIRMED) {
            return order;
        }
        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        if (stage == OrderFulfillmentStatus.PREPARING) {
            return order;
        }
        act(STAFF_WH, part, FulfillmentAction.PACK, null);
        if (stage == OrderFulfillmentStatus.PACKED) {
            return order;
        }
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-" + part);
        return order;
    }

    private Map<String, Object> requestRow(long requestId) {
        return jdbc.queryForMap("select * from order_cancel_requests where request_id = ?", requestId);
    }

    // ------------------------------------------------------------------ service flow

    @Test
    @DisplayName("P1B-CANCEL-01 customer request from PREPARING; manager approval cancels, restores stock, releases voucher, requests full refund; four-eyes enforced")
    void approvedPaidOnlineCancellation() {
        String promotion = openFixedPromotion(30000, 300000);
        long order = onlinePreparingOrderWithPromotion(promotion);
        long part = data.onlyFulfillment(order);
        long paymentId = jdbc.queryForObject(
                "select payment_id from payments where order_id = ? and status = 'SUCCESS'", Long.class, order);
        jdbc.update("update payments set provider = 'PAYOS', provider_order_code = ? where payment_id = ?",
                java.util.concurrent.ThreadLocalRandom.current().nextLong(1, 1L << 53), paymentId);
        long managerId = createTemporaryStaff(MANAGER_EMAIL, "WAREHOUSE_MANAGER", WH_HCM, "Quản lý kho hủy đơn");
        int stockBefore = data.quantityAt(SERUM, WH_HCM);
        assertThat(cancelRequests.canRequest(ALICE, order)).isTrue();
        assertThat(jdbc.queryForObject("select status from promotion_usages where checkout_id = "
                + "(select checkout_id from orders where order_id = ?)", String.class, order)).isEqualTo("USED");
        assertThat(jdbc.queryForObject("select used_count from promotions where code = ?", Integer.class, promotion))
                .isEqualTo(1);

        OrderCancelRequestResponse created = cancelRequests.request(ALICE, order, "Không cần nữa");

        assertThat(created.status()).isEqualTo(OrderCancelRequestStatus.CANCEL_REQUESTED);
        assertThat(created.orderId()).isEqualTo(order);
        assertThat(created.reason()).isEqualTo("Không cần nữa");
        assertThat(created.requestedBy()).isNotBlank();
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockBefore);
        assertThat(jdbc.queryForObject("select refund_status from payments where payment_id = ?", String.class, paymentId))
                .isEqualTo("NONE");
        assertThat(cancelRequests.request(ALICE, order, "Lần hai")).as("one pending request per Order").isEqualTo(created);
        assertThat(cancelRequests.canRequest(ALICE, order)).isFalse();
        assertThat(cancelRequests.pendingCount()).isEqualTo(1);

        // Four-eyes roles and self-decision are refused.
        assertThatThrownBy(() -> cancelRequests.approve(created.id(), ALICE, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> cancelRequests.approve(created.id(), STAFF_WH, null))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> jdbc.update(
                "update order_cancel_requests set decided_by_user_id = requested_by_user_id where request_id = ?",
                created.id())).matches(MySqlFixtures::isCheckViolation);

        Decision decision = data.asStaff(MANAGER_EMAIL,
                () -> cancelRequests.approve(created.id(), MANAGER_EMAIL, "Đã xác minh với khách"));
        assertThat(decision).isEqualTo(Decision.APPROVED);

        Map<String, Object> request = requestRow(created.id());
        assertThat(request.get("status")).isEqualTo("APPROVED");
        assertThat(((Number) request.get("decided_by_user_id")).longValue()).isEqualTo(managerId);
        assertThat(request.get("decided_at")).isNotNull();
        assertThat(request.get("decision_note")).isEqualTo("Đã xác minh với khách");

        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("CANCELLED");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockBefore + 3);
        assertThat(jdbc.queryForObject("select staff_id from inventory_movements where reference_order_id = ? "
                + "and type = 'CANCEL_ORDER'", Long.class, order)).isEqualTo(managerId);
        assertThat(jdbc.queryForObject("select coalesce(sum(quantity_change), 0) from inventory_movements "
                + "where reference_order_id = ? and type = 'CANCEL_ORDER'", Integer.class, order)).isEqualTo(3);

        Map<String, Object> payment = jdbc.queryForMap("select * from payments where payment_id = ?", paymentId);
        assertThat(payment.get("refund_status")).isEqualTo("MANUAL_REQUESTED");
        assertThat((BigDecimal) payment.get("refund_amount")).isEqualByComparingTo("414000");
        assertThat(payment.get("refund_requested_at")).isNotNull();
        assertThat((BigDecimal) payment.get("committed_refund_total")).isEqualByComparingTo("414000");
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ? and component = 'WHOLE_ORDER' "
                + "and status = 'MANUAL_REQUESTED'", Integer.class, order)).isEqualTo(1);
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");

        assertThat(jdbc.queryForObject("select status from promotion_usages where checkout_id = "
                + "(select checkout_id from orders where order_id = ?)", String.class, order)).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("select released_at from promotion_usages where checkout_id = "
                + "(select checkout_id from orders where order_id = ?)", Object.class, order)).isNotNull();
        assertThat(jdbc.queryForObject("select used_count from promotions where code = ?", Integer.class, promotion))
                .isZero();
        assertThat(data.asStaff(MANAGER_EMAIL, () -> cancelRequests.approve(created.id(), MANAGER_EMAIL, "again")))
                .isEqualTo(Decision.ALREADY_APPROVED);
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order))
                .isEqualTo(1);
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockBefore + 3);
    }

    @Test
    @DisplayName("P1B-CANCEL-02 rejected request leaves the Order, stock and payment untouched")
    void rejectedRequestChangesNothing() {
        long order = codOrderAt(OrderFulfillmentStatus.PREPARING);
        long part = data.onlyFulfillment(order);
        int stock = data.quantityAt(SERUM, WH_HCM);
        long movements = jdbc.queryForObject("select count(*) from inventory_movements", Long.class);
        long paymentCount = jdbc.queryForObject("select count(*) from payments", Long.class);
        OrderCancelRequestResponse created = cancelRequests.request(ALICE, order, "Gửi nhầm đơn");

        Decision decision = cancelRequests.reject(created.id(), ADMIN, "Cửa hàng đã đóng gói hàng");

        assertThat(decision).isEqualTo(Decision.REJECTED);
        Map<String, Object> request = requestRow(created.id());
        assertThat(request.get("status")).isEqualTo("REJECTED");
        assertThat(((Number) request.get("decided_by_user_id")).longValue()).isEqualTo(userId(ADMIN));
        assertThat(request.get("decided_at")).isNotNull();
        assertThat(request.get("decision_note")).isEqualTo("Cửa hàng đã đóng gói hàng");
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("PREPARING");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stock);
        assertThat(jdbc.queryForObject("select count(*) from inventory_movements", Long.class)).isEqualTo(movements);
        assertThat(jdbc.queryForObject("select count(*) from payments", Long.class)).isEqualTo(paymentCount);
        assertThat(cancelRequests.reject(created.id(), ADMIN, null)).isEqualTo(Decision.ALREADY_REJECTED);
        assertThatThrownBy(() -> cancelRequests.approve(created.id(), ADMIN, null))
                .isInstanceOf(com.oneshop.exception.FulfillmentConflictException.class)
                .hasMessageContaining("bị từ chối");
    }

    @Test
    @DisplayName("P1B-CANCEL-03 PACKED offline Order approved by admin: CANCELLED, stock restored, UNPAID, no refund row")
    void approvedOfflinePackedCancellation() {
        long order = codOrderAt(OrderFulfillmentStatus.PACKED);
        long part = data.onlyFulfillment(order);
        int stock = data.quantityAt(SERUM, WH_HCM);
        OrderCancelRequestResponse created = cancelRequests.request(ALICE, order, null);
        assertThat(created.reason()).isEqualTo("Khách yêu cầu hủy đơn hàng");

        Decision decision = cancelRequests.approve(created.id(), ADMIN, null);

        assertThat(decision).isEqualTo(Decision.APPROVED);
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.paymentStatus(order)).isEqualTo("UNPAID");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("CANCELLED");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stock + 2);
        assertThat(jdbc.queryForObject("select count(*) from payments where order_id = ?", Integer.class, order)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order)).isZero();
    }

    @Test
    @DisplayName("P1B-CANCEL-04 request only after preparation started; a stale request for a shipped Order is refused")
    void requestBoundariesAndStaleApproval() {
        long fresh = codOrderAt(OrderFulfillmentStatus.CONFIRMED);
        assertThatThrownBy(() -> cancelRequests.request(ALICE, fresh, "Hủy"))
                .isInstanceOfSatisfying(com.oneshop.exception.FulfillmentConflictException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(
                                com.oneshop.exception.FulfillmentConflictException.CANCEL_REQUEST_NOT_ALLOWED));
        assertThat(cancelRequests.canRequest(ALICE, fresh)).isFalse();

        long shipping = codOrderAt(OrderFulfillmentStatus.CONFIRMED);
        long part = data.onlyFulfillment(shipping);
        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        assertThat(cancelRequests.canRequest(ALICE, shipping)).isTrue();
        OrderCancelRequestResponse created = cancelRequests.request(ALICE, shipping, "Đổi ý");
        act(STAFF_WH, part, FulfillmentAction.PACK, null);
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-" + part);
        int stock = data.quantityAt(SERUM, WH_HCM);
        long movements = jdbc.queryForObject("select count(*) from inventory_movements", Long.class);

        assertThatThrownBy(() -> cancelRequests.approve(created.id(), ADMIN, null))
                .isInstanceOfSatisfying(com.oneshop.exception.FulfillmentConflictException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(
                                com.oneshop.exception.FulfillmentConflictException.CANCEL_REQUEST_NOT_ALLOWED));

        assertThat(data.orderStatus(shipping)).isEqualTo("SHIPPING");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("SHIPPING");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stock);
        assertThat(jdbc.queryForObject("select count(*) from inventory_movements", Long.class)).isEqualTo(movements);
        assertThat(requestRow(created.id()).get("status")).isEqualTo("CANCEL_REQUESTED");
    }

    @Test
    void collectedPaymentAfterLastLotExpiresIsRefundedWithoutStockMovement() {
        data.isolate(SERUM, WH_HCM, 1);
        long stock = data.storeProduct(SERUM, WH_HCM);
        var cutoff = batches.minimumSellableExpiryDate();
        batches.addBatch(stock, "LAST", cutoff, 1);
        long line = data.addToCart(ALICE, SERUM, 1);
        long order = checkout.placeOrder(ALICE, new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, "Người Nhận", "0912345678", ADDRESS, null, null, null))
                .orders().getFirst().orderId();
        jdbc.update("update store_product_batches set expiry_date=? where store_product_id=?",
                cutoff.minusDays(1), stock);
        data.asRole(ALICE, "ROLE_CUSTOMER", () -> reconciliation.simulate(ALICE, order, data.attemptId(order),
                SimulatedResult.SUCCESS));
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.paymentStatus(order)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("select reserved_quantity from store_products where store_product_id=?",
                Integer.class, stock)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from inventory_movements where reference_order_id=?",
                Integer.class, order)).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void splitCancellationOnlyCreditsLivePart(boolean alreadyRestocked) {
        long order = data.onlineTwoStores(WH_HCM, SERUM, "OS-GOVAP", FulfillmentFixtures.SHAMPOO);
        data.asRole(ALICE, "ROLE_CUSTOMER", () -> reconciliation.simulate(ALICE, order, data.attemptId(order),
                SimulatedResult.SUCCESS));
        var parts = data.fulfillments(order);
        var live = parts.stream().filter(p -> p.storeId() == data.storeId(WH_HCM)).findFirst().orElseThrow();
        var closed = parts.stream().filter(p -> p.id() != live.id()).findFirst().orElseThrow();
        act(STAFF_WH, live.id(), FulfillmentAction.PREPARE, null);
        var request = cancelRequests.request(ALICE, order, null);
        createTemporaryStaff(MANAGER_EMAIL, "WAREHOUSE_MANAGER", WH_HCM, "Manager");
        data.asStaff(MANAGER_EMAIL, () -> {
            assertThat(cancelRequests.pendingCount()).isZero();
            assertThat(cancelRequests.list(null, 0).getTotalElements()).isZero();
            assertThatThrownBy(() -> cancelRequests.get(request.id())).isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> cancelRequests.reject(request.id(), MANAGER_EMAIL, null))
                    .isInstanceOf(AccessDeniedException.class);
            assertThatThrownBy(() -> cancelRequests.approve(request.id(), MANAGER_EMAIL, null))
                    .isInstanceOf(AccessDeniedException.class);
        });
        jdbc.update("update order_fulfillments set status='CANCELLED', cancelled_at=now() where fulfillment_id=?",
                closed.id());
        long stock = data.storeProduct(FulfillmentFixtures.SHAMPOO, "OS-GOVAP");
        if (alreadyRestocked) {
            jdbc.update("""
                    insert into inventory_movements(store_product_id,type,quantity_before,quantity_change,
                        quantity_after,reference_order_id,note)
                    select store_product_id,'CANCEL_ORDER',quantity,1,quantity+1,?,'Prior RTS'
                    from store_products where store_product_id=?""", order, stock);
            jdbc.update("update store_products set quantity=quantity+1 where store_product_id=?", stock);
        }
        int before = data.quantityAt(FulfillmentFixtures.SHAMPOO, "OS-GOVAP");
        int warehouse = data.quantityAt(SERUM, WH_HCM);
        assertThat(data.asStaff(MANAGER_EMAIL, () -> cancelRequests.approve(request.id(), MANAGER_EMAIL, null)))
                .isEqualTo(Decision.APPROVED);
        assertThat(data.quantityAt(FulfillmentFixtures.SHAMPOO, "OS-GOVAP")).isEqualTo(before);
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(warehouse + 1);
    }

    // ------------------------------------------------------------------ HTTP flow

    @Test
    @DisplayName("P1B-CANCEL-05 HTTP: customer files request; warehouse manager lists/approves; staff refused; admin list works")
    void customerAndManagerHttpFlow() throws Exception {
        long order = codOrderAt(OrderFulfillmentStatus.PREPARING);
        createTemporaryStaff(MANAGER_EMAIL, "WAREHOUSE_MANAGER", WH_HCM, "Quản lý kho HTTP");
        HttpResponse<String> before = getAs(ALICE, "/orders/" + order);
        assertThat(before.statusCode()).isEqualTo(200);
        assertThat(before.body()).contains("cancel-request-form", "/orders/" + order + "/cancel-request");

        HttpResponse<String> requestResponse = postAs(ALICE, "/orders/" + order + "/cancel-request",
                "reason=" + URLEncoder.encode("Không cần nữa", StandardCharsets.UTF_8));
        assertThat(requestResponse.statusCode()).isEqualTo(302);
        assertThat(requestResponse.headers().firstValue("Location").orElseThrow())
                .endsWith("/orders/" + order + "?cancelRequested");
        long requestId = jdbc.queryForObject("select request_id from order_cancel_requests where order_id = ?", Long.class, order);
        assertThat(jdbc.queryForObject("select status from order_cancel_requests where request_id = ?", String.class, requestId))
                .isEqualTo("CANCEL_REQUESTED");

        HttpResponse<String> managerList = getAs(MANAGER_EMAIL, "/warehouse/cancel-requests");
        assertThat(managerList.statusCode()).isEqualTo(200);
        assertThat(managerList.body()).contains("data-cancel-request-id=\"" + requestId + "\"", "Không cần nữa", "Chờ duyệt");

        assertThat(getAs(STAFF_WH, "/warehouse/cancel-requests").statusCode()).isEqualTo(403);
        assertThat(getAs(STAFF_THUDUC, "/warehouse/cancel-requests").statusCode()).isEqualTo(403);
        HttpResponse<String> adminList = getAs(ADMIN, "/admin/cancel-requests");
        assertThat(adminList.statusCode()).isEqualTo(200);
        assertThat(adminList.body()).contains("data-cancel-request-id=\"" + requestId + "\"");

        HttpResponse<String> approveResponse = postAs(MANAGER_EMAIL,
                "/warehouse/cancel-requests/" + requestId + "/approve",
                "note=" + URLEncoder.encode("Duyệt hủy", StandardCharsets.UTF_8));
        assertThat(approveResponse.statusCode()).isEqualTo(302);
        assertThat(approveResponse.headers().firstValue("Location").orElseThrow()).endsWith("?result=approved");
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");

        HttpResponse<String> customerDetail = getAs(ALICE, "/orders/" + order);
        assertThat(customerDetail.statusCode()).isEqualTo(200);
        assertThat(customerDetail.body()).contains("cancel-request-status", "Đã được duyệt", "Duyệt hủy");
    }

    // ------------------------------------------------------------------ HTTP helpers

    private HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Accept", "text/html");
        if (headers.length > 0) builder.headers(headers);
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private String cookie(String email) {
        return "ONESHOP_TOKEN=" + jwt.generateToken(userDetails.loadUserByUsername(email));
    }

    private HttpResponse<String> getAs(String email, String path) throws Exception {
        return send("GET", path, "", "Cookie", cookie(email));
    }

    private HttpResponse<String> postAs(String email, String path, String body) throws Exception {
        String c = cookie(email);
        HttpResponse<String> page = send("GET", "/", "", "Cookie", c);
        Matcher token = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(token.find()).as("csrf token on the authenticated page").isTrue();
        String xsrf = page.headers().allValues("Set-Cookie").stream()
                .filter(h -> h.startsWith("XSRF-TOKEN=")).map(h -> h.split(";")[0]).findFirst().orElseThrow();
        String payload = (body == null || body.isEmpty() ? "" : body + "&")
                + "_csrf=" + URLEncoder.encode(token.group(1), StandardCharsets.UTF_8);
        return send("POST", path, payload, "Cookie", c + "; " + xsrf);
    }
}
