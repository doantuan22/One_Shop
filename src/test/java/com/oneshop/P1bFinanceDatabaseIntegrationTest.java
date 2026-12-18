package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.StoreReconciliationResponse;
import com.oneshop.dto.response.StoreReconciliationStaffRow;
import com.oneshop.entity.CartItem;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.PaymentRefundStatus;
import com.oneshop.entity.PaymentStatus;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.StoreReconciliationService;
import com.oneshop.service.fulfillment.AdminFulfillmentExceptionService;
import com.oneshop.service.fulfillment.AdminFulfillmentExceptionService.GoodsStatus;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import com.oneshop.service.payment.AdminPaymentService;
import com.oneshop.service.payment.PaymentReconciliationService;
import com.oneshop.service.payment.PaymentReconciliationService.SimulatedResult;
import com.oneshop.service.payment.RefundSimulator;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.oneshop.FulfillmentFixtures.ADDRESS;
import static com.oneshop.FulfillmentFixtures.ALICE;
import static com.oneshop.FulfillmentFixtures.SERUM;
import static com.oneshop.FulfillmentFixtures.SHAMPOO;
import static com.oneshop.FulfillmentFixtures.STAFF_THUDUC;
import static com.oneshop.FulfillmentFixtures.STAFF_WH;
import static com.oneshop.FulfillmentFixtures.WH_HCM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * P1b finance items on the real MySQL: orders.goods_subtotal + total math CHECK, the order_items discount-sum
 * invariant, payments.committed_refund_total maintained by PartialRefundService, collected_by_user_id on offline
 * collections and the branch end-of-day reconciliation per staff.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payment.timeout-worker-enabled=false"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class P1bFinanceDatabaseIntegrationTest {

    static final String ADMIN = "admin@example.com";
    static final String MANAGER_EMAIL = "p1b.store.manager@example.com";
    static final String SECOND_STAFF_EMAIL = "p1b.store.staff@example.com";

    @Autowired CheckoutService checkout;
    @Autowired CartService cartService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired ProductRepository productRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired StaffFulfillmentService staff;
    @Autowired AdminFulfillmentExceptionService exceptions;
    @Autowired AdminPaymentService adminPayments;
    @Autowired PaymentReconciliationService reconciliation;
    @Autowired StoreReconciliationService reconciliationView;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    @Autowired CustomUserDetailsService userDetails;
    @LocalServerPort int port;
    @MockitoSpyBean RefundSimulator refundSimulator;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private final List<Long> temporaryUsers = new ArrayList<>();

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
        reset(refundSimulator);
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

    private <T> T asAdmin(java.util.function.Supplier<T> action) {
        return data.asRole(ADMIN, "ROLE_ADMIN", action);
    }

    private long userId(String email) {
        return jdbc.queryForObject("select user_id from users where email = ?", Long.class, email);
    }

    private String openFixedPromotion(int value, int minOrder) {
        String code = "P1B" + (System.nanoTime() % 1_000_000_000L);
        jdbc.update("insert into promotions(code, name, discount_type, discount_value, max_discount_amount, "
                        + "min_order_amount, usage_limit, used_count, per_user_limit, status) "
                        + "values (?, ?, 'FIXED', ?, NULL, ?, 50, 0, 5, 'ACTIVE')",
                code, "P1b " + code, value, minOrder);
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

    private long line(String sku, int quantity, boolean clear) {
        if (clear) {
            cartRepository.findByUserEmail(ALICE).ifPresent(c ->
                    cartItemRepository.deleteAll(cartItemRepository.findByCartId(c.getId())));
        }
        cartService.addItem(ALICE, AddCartItemRequest.forProduct(data.productId(sku), quantity));
        return cartItemRepository.findByCartIdOrderByIdAsc(
                        cartRepository.findByUserEmail(ALICE).orElseThrow().getId()).stream()
                .filter(i -> i.getProduct().getSku().equals(sku)).findFirst().orElseThrow().getId();
    }

    private void act(String staffEmail, long fulfillment, FulfillmentAction action, String input) {
        data.asStaff(staffEmail, () -> staff.perform(fulfillment, action, input));
    }

    private void toShipping(String staffEmail, long part) {
        act(staffEmail, part, FulfillmentAction.PREPARE, null);
        act(staffEmail, part, FulfillmentAction.PACK, null);
        act(staffEmail, part, FulfillmentAction.SHIP, "TRK-" + part);
    }

    private void completeDelivery(String staffEmail, long part) {
        toShipping(staffEmail, part);
        act(staffEmail, part, FulfillmentAction.COMPLETE_DELIVERY, null);
    }

    private long paidTwoStoreOrder() {
        long order = data.onlineTwoStores("OS-THUDUC", SERUM, "OS-GOVAP", SHAMPOO);
        data.markPaid(order);
        jdbc.update("update payments set refund_status = 'NONE' where order_id = ?", order);
        return order;
    }

    // ------------------------------------------------------------------ orders.goods_subtotal

    @Test
    @DisplayName("P1B-FIN-01 orders.goods_subtotal, total math CHECK and SUM(order_items.discount_amount) == orders.discount_amount")
    void goodsSubtotalAndDiscountAllocationInvariant() {
        data.isolate(SERUM, WH_HCM, 20);
        data.isolate(SHAMPOO, WH_HCM, 20);
        long first = line(SERUM, 2, true);
        long second = line(SHAMPOO, 1, false);
        String promotion = openFixedPromotion(30000, 300000);

        long order = checkout.placeOrder(ALICE, new PlaceOrderRequest(List.of(first, second),
                FulfillmentType.DELIVERY, PaymentMethod.COD, "Người Nhận", "0912345678", ADDRESS, null, null,
                null, promotion)).orders().getFirst().orderId();

        Map<String, Object> orderRow = jdbc.queryForMap("select * from orders where order_id = ?", order);
        assertThat((BigDecimal) orderRow.get("goods_subtotal")).isEqualByComparingTo("347000");
        assertThat((BigDecimal) orderRow.get("discount_amount")).isEqualByComparingTo("30000");
        assertThat((BigDecimal) orderRow.get("shipping_fee")).isEqualByComparingTo("30000");
        assertThat((BigDecimal) orderRow.get("total_amount")).isEqualByComparingTo("347000");
        BigDecimal lineDiscounts = jdbc.queryForObject(
                "select coalesce(sum(discount_amount), 0) from order_items where order_id = ?", BigDecimal.class, order);
        assertThat(lineDiscounts).isEqualByComparingTo("30000");
        BigDecimal lineSubtotals = jdbc.queryForObject(
                "select coalesce(sum(subtotal), 0) from order_items where order_id = ?", BigDecimal.class, order);
        assertThat(lineSubtotals).isEqualByComparingTo("347000");

        // The whole fixture/schema snapshot obeys all three consistency rules.
        assertThat(jdbc.queryForObject("select count(*) from orders o where"
                + " o.goods_subtotal <> (select coalesce(sum(i.subtotal), 0) from order_items i where i.order_id = o.order_id)"
                + " or o.discount_amount <> (select coalesce(sum(i.discount_amount), 0) from order_items i where i.order_id = o.order_id)"
                + " or o.total_amount <> o.goods_subtotal - o.discount_amount + o.shipping_fee", Long.class)).isZero();

        assertThatThrownBy(() -> jdbc.update(
                "update orders set total_amount = total_amount + 1 where order_id = ?", order))
                .as("total_amount = goods_subtotal - discount_amount + shipping_fee").matches(MySqlFixtures::isCheckViolation);
        assertThatThrownBy(() -> jdbc.update(
                "update orders set discount_amount = goods_subtotal + 1 where order_id = ?", order))
                .as("discount cannot exceed goods_subtotal").matches(MySqlFixtures::isCheckViolation);
        assertThatThrownBy(() -> jdbc.update(
                "update orders set goods_subtotal = -1 where order_id = ?", order))
                .as("goods_subtotal cannot be negative").matches(MySqlFixtures::isCheckViolation);
    }

    // ------------------------------------------------------------------ payments.committed_refund_total

    @Test
    @DisplayName("P1B-FIN-02 PartialRefundService maintains payments.committed_refund_total and the DB CHECK caps it at amount")
    void partialRefundMaintainsCommittedRefundTotal() {
        long order = paidTwoStoreOrder();
        long thuDuc = data.fulfillmentOf(order, "OS-THUDUC");
        long goVap = data.fulfillmentOf(order, "OS-GOVAP");
        completeDelivery("staff.govap@example.com", goVap);
        toShipping(STAFF_THUDUC, thuDuc);
        act(STAFF_THUDUC, thuDuc, FulfillmentAction.FAIL_DELIVERY, "Khách không nhận");

        asAdmin(() -> exceptions.markUndeliverable(order, thuDuc, GoodsStatus.RETURNED, "Khách không còn nhu cầu"));

        BigDecimal goodsRefund = jdbc.queryForObject(
                "select coalesce(sum(subtotal - discount_amount), 0) from order_items where fulfillment_id = ?",
                BigDecimal.class, thuDuc);
        Map<String, Object> payment = jdbc.queryForMap(
                "select * from payments where order_id = ? and status = 'SUCCESS'", order);
        assertThat((BigDecimal) payment.get("committed_refund_total")).isEqualByComparingTo(goodsRefund);
        assertThat(jdbc.queryForObject("select coalesce(sum(amount), 0) from payment_refunds where payment_id = ?"
                + " and status <> 'SIMULATION_FAILED'", BigDecimal.class, payment.get("payment_id")))
                .isEqualByComparingTo((BigDecimal) payment.get("committed_refund_total"));

        assertThatThrownBy(() -> jdbc.update(
                "update payments set committed_refund_total = amount + 1 where payment_id = ?", payment.get("payment_id")))
                .matches(MySqlFixtures::isCheckViolation);
        assertThatThrownBy(() -> jdbc.update(
                "update payments set committed_refund_total = -1 where payment_id = ?", payment.get("payment_id")))
                .matches(MySqlFixtures::isCheckViolation);
    }

    @Test
    @DisplayName("P1B-FIN-03 a failed refund simulation leaves committed_refund_total unchanged; retry commits it once")
    void failedRefundSimulationLeavesCommittedTotalAndRetryCommitsIt() {
        long order = paidTwoStoreOrder();
        long thuDuc = data.fulfillmentOf(order, "OS-THUDUC");
        long goVap = data.fulfillmentOf(order, "OS-GOVAP");
        completeDelivery("staff.govap@example.com", goVap);
        toShipping(STAFF_THUDUC, thuDuc);
        act(STAFF_THUDUC, thuDuc, FulfillmentAction.FAIL_DELIVERY, "Xe hỏng");
        doThrow(new IllegalStateException("bank down")).when(refundSimulator).simulate(any());

        var outcome = asAdmin(() -> exceptions.markUndeliverable(order, thuDuc, GoodsStatus.RETURNED, "Không giao được"));

        assertThat(outcome.refund().status()).isEqualTo(com.oneshop.service.payment.PartialRefundService.Status.SIMULATION_FAILED);
        assertThat(jdbc.queryForObject("select committed_refund_total from payments where order_id = ? and status = 'SUCCESS'",
                BigDecimal.class, order)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select status from payment_refunds where order_id = ?", String.class, order))
                .isEqualTo("SIMULATION_FAILED");

        reset(refundSimulator);
        asAdmin(() -> adminPayments.retryRefund(order));

        BigDecimal goodsRefund = jdbc.queryForObject(
                "select coalesce(sum(subtotal - discount_amount), 0) from order_items where fulfillment_id = ?",
                BigDecimal.class, thuDuc);
        assertThat(jdbc.queryForObject("select committed_refund_total from payments where order_id = ? and status = 'SUCCESS'",
                BigDecimal.class, order)).isEqualByComparingTo(goodsRefund);
        assertThat(jdbc.queryForObject("select status from payment_refunds where order_id = ?", String.class, order))
                .isEqualTo("SIMULATED_REFUNDED");
    }

    // ------------------------------------------------------------------ collected_by + reconciliation

    @Test
    @DisplayName("P1B-FIN-04 collected_by_user_id is set for PAY_AT_STORE/COD; /store reconciliation groups per staff at the branch")
    void collectedByAndReconciliationPerStaff() {
        long firstOrder = data.payAtStorePickup("OS-THUDUC", SERUM, 1);
        long firstPart = data.onlyFulfillment(firstOrder);
        act(STAFF_THUDUC, firstPart, FulfillmentAction.PREPARE, null);
        act(STAFF_THUDUC, firstPart, FulfillmentAction.MARK_READY, null);
        act(STAFF_THUDUC, firstPart, FulfillmentAction.COMPLETE_PICKUP, data.pickupCode(firstPart));

        createTemporaryStaff(SECOND_STAFF_EMAIL, "STORE_STAFF", "OS-THUDUC", "Nhân viên đối soát thử");
        long secondOrder = data.payAtStorePickup("OS-THUDUC", SHAMPOO, 2);
        long secondPart = data.onlyFulfillment(secondOrder);
        act(SECOND_STAFF_EMAIL, secondPart, FulfillmentAction.PREPARE, null);
        act(SECOND_STAFF_EMAIL, secondPart, FulfillmentAction.MARK_READY, null);
        act(SECOND_STAFF_EMAIL, secondPart, FulfillmentAction.COMPLETE_PICKUP, data.pickupCode(secondPart));

        long codOrder = data.codDelivery(WH_HCM, SERUM, 1);
        long codPart = data.onlyFulfillment(codOrder);
        act(STAFF_WH, codPart, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, codPart, FulfillmentAction.PACK, null);
        act(STAFF_WH, codPart, FulfillmentAction.SHIP, "TRK-" + codPart);
        act(STAFF_WH, codPart, FulfillmentAction.COMPLETE_DELIVERY, null);

        assertThat(jdbc.queryForObject("select collected_by_user_id from payments where order_id = ? and status = 'SUCCESS'",
                Long.class, firstOrder)).isEqualTo(userId(STAFF_THUDUC));
        assertThat(jdbc.queryForObject("select collected_by_user_id from payments where order_id = ? and status = 'SUCCESS'",
                Long.class, codOrder)).isEqualTo(userId(STAFF_WH));

        createTemporaryStaff(MANAGER_EMAIL, "STORE_MANAGER", "OS-THUDUC", "Quản lý chi nhánh đối soát");
        StoreReconciliationResponse view = reconciliationView.forManager(MANAGER_EMAIL, LocalDate.now(), null);

        assertThat(view.storeNames()).containsExactly("OneShop Thủ Đức");
        assertThat(view.paymentCount()).isEqualTo(2);
        assertThat(view.staff()).hasSize(2);
        assertThat(view.totalAmount()).isEqualByComparingTo(
                BigDecimal.valueOf(138000).add(BigDecimal.valueOf(142000)));
        StoreReconciliationStaffRow branchStaff = view.staff().stream()
                .filter(row -> STAFF_THUDUC.equals(row.email())).findFirst().orElseThrow();
        assertThat(branchStaff.paymentCount()).isEqualTo(1);
        assertThat(branchStaff.totalAmount()).isEqualByComparingTo("138000");
        assertThat(branchStaff.payments()).singleElement().satisfies(line -> {
            assertThat(line.orderId()).isEqualTo(firstOrder);
            assertThat(line.method()).isEqualTo(PaymentMethod.PAY_AT_STORE);
            assertThat(line.paidAt()).isNotNull();
        });
        StoreReconciliationStaffRow secondStaff = view.staff().stream()
                .filter(row -> SECOND_STAFF_EMAIL.equals(row.email())).findFirst().orElseThrow();
        assertThat(secondStaff.paymentCount()).isEqualTo(1);
        assertThat(secondStaff.totalAmount()).isEqualByComparingTo("142000");
        // WH_HCM COD belongs to the warehouse, never to the retail branch view.
        assertThat(view.staff()).noneMatch(row -> STAFF_WH.equals(row.email()));

        assertThat(reconciliationView.forManager(MANAGER_EMAIL, LocalDate.now().minusDays(1), null).paymentCount()).isZero();
        assertThatThrownBy(() -> reconciliationView.forManager(STAFF_THUDUC, LocalDate.now(), null))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("P1B-FIN-05 /store/reconciliation renders per staff for STORE_MANAGER only")
    void reconciliationHttpView() throws Exception {
        long order = data.payAtStorePickup("OS-GOVAP", SERUM, 1);
        long part = data.onlyFulfillment(order);
        act("staff.govap@example.com", part, FulfillmentAction.PREPARE, null);
        act("staff.govap@example.com", part, FulfillmentAction.MARK_READY, null);
        act("staff.govap@example.com", part, FulfillmentAction.COMPLETE_PICKUP, data.pickupCode(part));
        createTemporaryStaff(MANAGER_EMAIL, "STORE_MANAGER", "OS-GOVAP", "Quản lý chi nhánh HTTP");

        HttpResponse<String> page = getAs(MANAGER_EMAIL, "/store/reconciliation");
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("Đối soát thu ngân cuối ngày", "data-reconciliation-staff-id",
                "staff.govap@example.com", "138.000", "#" + order, "OneShop Gò Vấp");

        HttpResponse<String> emptyDay = getAs(MANAGER_EMAIL, "/store/reconciliation?date=2020-01-01");
        assertThat(emptyDay.statusCode()).isEqualTo(200);
        assertThat(emptyDay.body()).contains("Chưa có khoản thu COD / PAY_AT_STORE nào");

        assertThat(getAs(STAFF_THUDUC, "/store/reconciliation").statusCode()).isEqualTo(403);
        assertThat(getAs(STAFF_WH, "/store/reconciliation").statusCode()).isEqualTo(403);
    }

    private HttpResponse<String> getAs(String email, String path) throws Exception {
        String cookie = "ONESHOP_TOKEN=" + jwt.generateToken(userDetails.loadUserByUsername(email));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "text/html").header("Cookie", cookie).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
