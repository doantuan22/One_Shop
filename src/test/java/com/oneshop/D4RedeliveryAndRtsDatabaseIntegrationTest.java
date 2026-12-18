package com.oneshop;

import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.FulfillmentDetailResponse;
import com.oneshop.dto.response.FulfillmentQueueItemResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.AdminOperationsService;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.fulfillment.AdminFulfillmentExceptionService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.FulfillmentQueueFilter;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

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
 * D4 redelivery (up to max_delivery_attempts = 3) and RTS (Return To Sender) integration tests on real MySQL.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payment.timeout-worker-enabled=false"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class D4RedeliveryAndRtsDatabaseIntegrationTest {

    @Autowired
    StaffFulfillmentService staff;
    @Autowired
    AdminFulfillmentExceptionService exceptions;
    @Autowired
    AdminOperationsService adminOperations;
    @Autowired
    CartService cartService;
    @Autowired
    CheckoutService checkoutService;
    @Autowired
    CartRepository cartRepository;
    @Autowired
    CartItemRepository cartItemRepository;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    StoreRepository storeRepository;
    @Autowired
    StoreProductRepository storeProductRepository;
    @Autowired
    JdbcTemplate jdbc;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private boolean remembered;

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=oneshop*_test");
        guard.remember();
        remembered = true;
        data = new FulfillmentFixtures(jdbc, cartService, checkoutService, cartRepository, cartItemRepository,
                productRepository, storeRepository, storeProductRepository);
    }

    @AfterEach
    void restore() {
        if (remembered) {
            guard.restore();
        }
    }

    private void act(String staffEmail, long fulfillmentId, FulfillmentAction action, String input) {
        data.asStaff(staffEmail, () -> staff.perform(fulfillmentId, action, input));
    }

    private long onlineDelivery(String storeCode, String sku, int qty) {
        data.isolate(sku, storeCode, qty + 20);
        long line = data.addToCart(ALICE, sku, qty);
        long orderId = checkoutService.placeOrder(ALICE, new PlaceOrderRequest(
                List.of(line), FulfillmentType.DELIVERY, PaymentMethod.ONLINE,
                "Người Nhận", "0912345678", ADDRESS, null, null, null)).orders().get(0).orderId();
        data.markPaid(orderId);
        return orderId;
    }

    private int attempts(long fulfillmentId) {
        return jdbc.queryForObject("select delivery_attempts from order_fulfillments where fulfillment_id = ?",
                Integer.class, fulfillmentId);
    }

    @Test
    @DisplayName("D4-01 SHIP requires non-blank tracking code")
    void shipRequiresTrackingCode() {
        long order = data.codDelivery(WH_HCM, SERUM, 1);
        long part = data.onlyFulfillment(order);
        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, part, FulfillmentAction.PACK, null);

        for (String blank : new String[] {null, "", "   "}) {
            assertThatThrownBy(() -> act(STAFF_WH, part, FulfillmentAction.SHIP, blank))
                    .isInstanceOf(BadRequestException.class);
        }
        assertThat(data.fulfillmentStatus(part)).isEqualTo("PACKED");
        assertThat(attempts(part)).isZero();

        act(STAFF_WH, part, FulfillmentAction.SHIP, "GHN-D4-001");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("SHIPPING");
        assertThat(attempts(part)).isEqualTo(1);
    }

    @Test
    @DisplayName("D4-02 failed delivery retries up to 3 attempts, then moves to RETURNING (RTS)")
    void retryUpToThreeThenReturning() {
        long order = data.codDelivery(WH_HCM, SERUM, 1);
        long part = data.onlyFulfillment(order);
        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, part, FulfillmentAction.PACK, null);

        // Attempt 1 -> fail -> FAILED -> redeliver -> PACKED
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-ATTEMPT-1");
        assertThat(attempts(part)).isEqualTo(1);
        act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Khách vắng nhà lần 1");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("FAILED");
        assertThat(data.orderStatus(order)).isEqualTo("NEEDS_ATTENTION");

        act(STAFF_WH, part, FulfillmentAction.REDELIVER, "Hẹn khách giao lại lần 2");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("PACKED");
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
        assertThat(attempts(part)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select tracking_code from order_fulfillments where fulfillment_id = ?",
                String.class, part)).isNull();

        // Attempt 2 -> fail -> FAILED -> redeliver -> PACKED
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-ATTEMPT-2");
        assertThat(attempts(part)).isEqualTo(2);
        act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Khách không nghe máy lần 2");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("FAILED");
        assertThat(data.orderStatus(order)).isEqualTo("NEEDS_ATTENTION");

        act(STAFF_WH, part, FulfillmentAction.REDELIVER, "Hẹn khách giao lại lần 3");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("PACKED");
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
        assertThat(attempts(part)).isEqualTo(2);

        // Attempt 3 -> fail -> exceeds max retries -> RETURNING
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-ATTEMPT-3");
        assertThat(attempts(part)).isEqualTo(3);
        act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Khách từ chối nhận lần 3");

        assertThat(data.fulfillmentStatus(part)).isEqualTo("RETURNING");
        assertThat(data.orderStatus(order)).isEqualTo("NEEDS_ATTENTION");
        assertThat(attempts(part)).isEqualTo(3);

        // Cannot redeliver or ship after reaching max attempts
        assertThatThrownBy(() -> act(STAFF_WH, part, FulfillmentAction.REDELIVER, "Thử giao lần 4"))
                .isInstanceOf(FulfillmentConflictException.class);
        assertThatThrownBy(() -> data.asRole("admin@example.com", "ROLE_ADMIN",
                () -> exceptions.redeliver(order, part, true, "Admin thử giao lần 4")))
                .isInstanceOf(FulfillmentConflictException.class);

        FulfillmentDetailResponse detail = data.asStaff(STAFF_WH, () -> staff.getFulfillment(part));
        assertThat(detail.summary().deliveryAttempts()).isEqualTo(3);
        assertThat(detail.summary().maxDeliveryAttempts()).isEqualTo(3);
        assertThat(detail.summary().actions()).containsExactly(FulfillmentAction.COMPLETE_RTS);

        List<FulfillmentQueueItemResponse> queue = data.asStaff(STAFF_WH,
                () -> staff.getQueue(FulfillmentQueueFilter.openWork(), 0)).getContent();
        assertThat(queue).extracting(FulfillmentQueueItemResponse::fulfillmentId).contains(part);
    }

    @Test
    @DisplayName("D4-03 RTS inspection COD SEALED restores sellable stock, cancels order, creates no refund and no RMA")
    void rtsInspectionCodSealed() {
        long order = data.codDelivery(WH_HCM, SERUM, 2);
        long part = data.onlyFulfillment(order);
        int stockAfterOrder = data.quantityAt(SERUM, WH_HCM);

        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, part, FulfillmentAction.PACK, null);
        for (int i = 1; i <= 3; i++) {
            act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-" + i);
            act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Giao thất bại lần " + i);
            if (i < 3) {
                act(STAFF_WH, part, FulfillmentAction.REDELIVER, "Giao lại sau lần " + i);
            }
        }
        assertThat(data.fulfillmentStatus(part)).isEqualTo("RETURNING");
        long rmaBefore = jdbc.queryForObject("select count(*) from order_returns", Long.class);

        data.asStaff(STAFF_WH, () -> staff.confirmRtsReturn(part, OrderReturnCondition.SEALED, "Hàng còn nguyên seal"));

        assertThat(data.fulfillmentStatus(part)).isEqualTo("CANCELLED");
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.paymentStatus(order)).isEqualTo("UNPAID");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockAfterOrder + 2);
        assertThat(data.cancelRestores(order)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_returns", Long.class)).isEqualTo(rmaBefore);

        // Idempotency & wrong-store guard
        assertThatThrownBy(() -> data.asStaff(STAFF_WH,
                () -> staff.confirmRtsReturn(part, OrderReturnCondition.SEALED, "Gửi lại lần 2")))
                .isInstanceOf(FulfillmentConflictException.class);
        assertThatThrownBy(() -> data.asStaff(STAFF_THUDUC,
                () -> staff.confirmRtsReturn(part, OrderReturnCondition.SEALED, "Chi nhánh khác")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("D4-04 RTS inspection DAMAGED/OPENED does not restore sellable stock and cancels order")
    void rtsInspectionDamagedDoesNotRestock() {
        long order = data.codDelivery(WH_HCM, SERUM, 2);
        long part = data.onlyFulfillment(order);
        int stockAfterOrder = data.quantityAt(SERUM, WH_HCM);

        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, part, FulfillmentAction.PACK, null);
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-1");
        act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Khách từ chối");
        act(STAFF_WH, part, FulfillmentAction.START_RTS, "Khách báo hủy hẳn không nhận nữa");
        assertThat(data.fulfillmentStatus(part)).isEqualTo("RETURNING");

        data.asStaff(STAFF_WH, () -> staff.confirmRtsReturn(part, OrderReturnCondition.DAMAGED, "Hộp bị móp vỡ khi hoàn"));

        assertThat(data.fulfillmentStatus(part)).isEqualTo("CANCELLED");
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockAfterOrder);
        assertThat(data.cancelRestores(order)).isZero();
    }

    @Test
    @DisplayName("D4-05 RTS inspection ONLINE paid (PAYOS real gateway) creates MANUAL_REQUESTED refund request")
    void rtsInspectionOnlinePaidPayosRequestsRefund() {
        long order = onlineDelivery(WH_HCM, SERUM, 1);
        long part = data.onlyFulfillment(order);
        // Simulate real PayOS payment so requiresManualRefund() == true
        jdbc.update("update payments set provider = 'PAYOS', provider_order_code = 9000012345 where order_id = ?", order);
        int stockAfterOrder = data.quantityAt(SERUM, WH_HCM);

        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, part, FulfillmentAction.PACK, null);
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-PAYOS-1");
        act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Không liên hệ được khách");
        act(STAFF_WH, part, FulfillmentAction.START_RTS, "Hoàn kho theo yêu cầu");

        data.asStaff(STAFF_WH, () -> staff.confirmRtsReturn(part, OrderReturnCondition.SEALED, "Hàng nguyên seal về kho"));

        assertThat(data.fulfillmentStatus(part)).isEqualTo("CANCELLED");
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockAfterOrder + 1);
        assertThat(jdbc.queryForObject(
                "select count(*) from payment_refunds where order_id = ? and status = 'MANUAL_REQUESTED'",
                Integer.class, order)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("select refund_status from payments where order_id = ?",
                String.class, order)).isEqualTo("MANUAL_REQUESTED");
    }

    @Test
    @DisplayName("D4-06 RTS inspection ONLINE paid (MOCK) records simulated refund and marks order REFUNDED")
    void rtsInspectionOnlinePaidMockRefunds() {
        long order = onlineDelivery(WH_HCM, SERUM, 1);
        long part = data.onlyFulfillment(order);
        int stockAfterOrder = data.quantityAt(SERUM, WH_HCM);

        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(STAFF_WH, part, FulfillmentAction.PACK, null);
        act(STAFF_WH, part, FulfillmentAction.SHIP, "TRK-MOCK-1");
        act(STAFF_WH, part, FulfillmentAction.FAIL_DELIVERY, "Sai địa chỉ");
        act(STAFF_WH, part, FulfillmentAction.START_RTS, "Chuyển hoàn về kho");

        data.asStaff(STAFF_WH, () -> staff.confirmRtsReturn(part, OrderReturnCondition.SEALED, "Nguyên seal"));

        assertThat(data.fulfillmentStatus(part)).isEqualTo("CANCELLED");
        assertThat(data.orderStatus(order)).isEqualTo("CANCELLED");
        assertThat(data.paymentStatus(order)).isEqualTo("REFUNDED");
        assertThat(data.quantityAt(SERUM, WH_HCM)).isEqualTo(stockAfterOrder + 1);
        assertThat(jdbc.queryForObject(
                "select count(*) from payment_refunds where order_id = ? and status = 'SIMULATED_REFUNDED'",
                Integer.class, order)).isGreaterThanOrEqualTo(1);
    }
}
