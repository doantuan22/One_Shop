package com.oneshop;

import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.ImageUploadResult;
import com.oneshop.dto.response.OrderReturnResponse;
import com.oneshop.dto.response.StaffReturnItemResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.service.payment.ManualRefundService;
import com.oneshop.entity.ReturnDisposition;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.FulfillmentConflictException;
import com.oneshop.exception.ResourceNotFoundException;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.CloudinaryService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import com.oneshop.service.payment.OrderRefundViewService;
import com.oneshop.service.payment.RefundSimulator;
import com.oneshop.service.returns.AdminOrderReturnService;
import com.oneshop.service.returns.CustomerOrderReturnService;
import com.oneshop.service.returns.StaffOrderReturnService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * Post-delivery returns on real MySQL. These tests
 * commit; {@link SeedGuardV3} puts the test database back, so they only run on a {@code *_test} database.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payment.timeout-worker-enabled=false"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class OrderReturnDatabaseIntegrationTest {

    static final String ADMIN = "admin@example.com";
    static final String ALICE = "khachhang1@example.com";
    static final String BOB = "khachhang2@example.com";
    static final String STAFF_THUDUC = "staff.thuduc@example.com";
    static final String STAFF_GOVAP = "staff.govap@example.com";
    static final String SERUM = "SIMPLE-PURIFY-150";
    static final String SHAMPOO = "VASELINE-LIP-ORIG-48";

    @Autowired CustomerOrderReturnService customer;
    @Autowired AdminOrderReturnService admin;
    @Autowired StaffOrderReturnService staffReturns;
    @Autowired ManualRefundService manual;
    @Autowired StaffFulfillmentService staff;
    @Autowired OrderRefundViewService refundView;
    @MockitoBean CloudinaryService cloudinary;
    @MockitoSpyBean RefundSimulator refundSimulator;
    @Autowired CartService cartService;
    @Autowired CheckoutService checkoutService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired ProductRepository productRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.oneshop.service.inventory.batch.BatchInventoryService batches;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private boolean remembered;

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=oneshop_test");
        guard.remember();
        remembered = true;
        data = new FulfillmentFixtures(jdbc, cartService, checkoutService, cartRepository, cartItemRepository,
                productRepository, storeRepository, storeProductRepository);
        when(cloudinary.uploadImage(any(), anyString())).thenReturn(
                new ImageUploadResult("https://res.cloudinary.com/demo/image/upload/v1/returns/proof.jpg", "returns/proof"));
    }

    @AfterEach
    void restore() {
        reset(refundSimulator);
        if (remembered) {
            guard.restore();
        }
    }

    // ------------------------------------------------------------------ helpers

    private <T> T asCustomer(String email, Supplier<T> action) {
        return data.asRole(email, "ROLE_CUSTOMER", action);
    }

    private <T> T asAdmin(Supplier<T> action) {
        return data.asRole(ADMIN, "ROLE_ADMIN", action);
    }

    private void act(String staffEmail, long fulfillment, FulfillmentAction action, String input) {
        data.asStaff(staffEmail, () -> staff.perform(fulfillment, action, input));
    }

    private void completeDelivery(String staffEmail, long part) {
        act(staffEmail, part, FulfillmentAction.PREPARE, null);
        act(staffEmail, part, FulfillmentAction.PACK, null);
        act(staffEmail, part, FulfillmentAction.SHIP, "TRK-" + part);
        act(staffEmail, part, FulfillmentAction.COMPLETE_DELIVERY, null);
    }

    /** An ONLINE paid Order of two Stores, both parts delivered: COMPLETED, completed just now. */
    private long deliveredTwoStores() {
        long order = data.onlineTwoStores("OS-THUDUC", SERUM, "OS-GOVAP", SHAMPOO);
        data.markPaid(order);
        jdbc.update("update payments set refund_status = 'NONE' where order_id = ?", order);
        completeDelivery(STAFF_THUDUC, data.fulfillmentOf(order, "OS-THUDUC"));
        completeDelivery(STAFF_GOVAP, data.fulfillmentOf(order, "OS-GOVAP"));
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        return order;
    }

    private void completedAgo(long fulfillment, String unit, int amount) {
        jdbc.update("update order_fulfillments set completed_at = date_sub(current_timestamp(6), interval ? " + unit + ") "
                + "where fulfillment_id = ?", amount, fulfillment);
    }

    private static MultipartFile photo() {
        return new MockMultipartFile("images", "proof.jpg", "image/jpeg", new byte[]{1, 2, 3});
    }

    private OrderReturnResponse request(String email, long order, String reason) {
        return asCustomer(email, () -> customer.request(email, order, reason, List.of(photo()),
                OrderReturnReason.CHANGED_MIND, null, "Vietcombank", "0123456789", "Phạm Thu Hà"));
    }

    private BigDecimal money(String sql, Object... args) {
        BigDecimal value = jdbc.queryForObject(sql, BigDecimal.class, args);
        return value == null ? BigDecimal.ZERO : value;
    }

    private BigDecimal goods(long order) {
        return money("select coalesce(sum(subtotal), 0) from order_items where order_id = ?", order);
    }

    private BigDecimal fee(long order) {
        return money("select shipping_fee from orders where order_id = ?", order);
    }

    private int ledger(long order, String component) {
        return jdbc.queryForObject("select count(*) from payment_refunds where order_id = ? and component = ?",
                Integer.class, order, component);
    }

    private int quantityOf(long returnItem) {
        return jdbc.queryForObject("select sp.quantity from order_return_items i join store_products sp on "
                + "sp.store_product_id = i.store_product_id where i.return_item_id = ?", Integer.class, returnItem);
    }

    private long itemOfStore(long returnId, String storeCode) {
        return jdbc.queryForObject("select i.return_item_id from order_return_items i join stores s on "
                + "s.store_id = i.store_id where i.return_id = ? and s.code = ?", Long.class, returnId, storeCode);
    }

    // ================================================================== request

    @Test
    @DisplayName("RET-01 the customer asks to return the whole Order: all delivered lines are copied, the refund is the goods only, nothing else moves")
    void requestCopiesTheWholeOrder() {
        long order = deliveredTwoStores();
        var eligibility = asCustomer(ALICE, () -> customer.eligibility(ALICE, order));
        assertThat(eligibility.allowed()).isTrue();
        assertThat(eligibility.refundAmount()).isEqualByComparingTo(goods(order));

        OrderReturnResponse made = request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp");

        assertThat(made.status()).isEqualTo(OrderReturnStatus.REQUESTED);
        assertThat(made.items()).hasSize(2);
        assertThat(made.imageUrls()).hasSize(1);
        assertThat(made.refundAmount()).isEqualByComparingTo(goods(order)).isLessThan(goods(order).add(fee(order)));
        assertThat(made.reviewerName()).as("the customer never sees staff names").isNull();
        assertThat(data.orderStatus(order)).as("a return is a layer above the Order").isEqualTo("COMPLETED");
        assertThat(data.fulfillments(order)).allMatch(f -> f.status().equals("COMPLETED"));
        assertThat(ledger(order, "RETURN")).as("nothing is refunded before an Administrator approves").isZero();
        assertThat(jdbc.queryForObject("select count(*) from order_return_items where return_id = ? "
                + "and disposition = 'PENDING'", Integer.class, made.returnId())).isEqualTo(2);
        // Staff see nothing until the Administrator approves
        assertThat(data.asStaff(STAFF_THUDUC, () -> staffReturns.list(ReturnDisposition.PENDING, 0)).getContent()
                .stream().filter(l -> l.orderId().equals(order))).isEmpty();
    }

    @Test
    @DisplayName("RET-02 one request per Order; another customer cannot see or return it")
    void oneRequestPerOrderAndOwnerOnly() {
        long order = deliveredTwoStores();
        request(ALICE, order, "Giao sai sản phẩm");

        assertThatThrownBy(() -> request(ALICE, order, "Gửi lại lần hai"))
                .isInstanceOf(BadRequestException.class);
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isEqualTo(1);
        assertThatThrownBy(() -> request(BOB, order, "Đơn của người khác")).isInstanceOf(ResourceNotFoundException.class);
        assertThat(asCustomer(BOB, () -> customer.find(BOB, order))).isEmpty();
    }

    @Test
    @DisplayName("RET-03 reason and photos are required; a bad request stores nothing")
    void reasonAndPhotosRequired() {
        long order = deliveredTwoStores();

        assertThatThrownBy(() -> asCustomer(ALICE, () -> customer.request(ALICE, order, "  ", List.of(photo()))))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> asCustomer(ALICE, () -> customer.request(ALICE, order, "Sản phẩm bị lỗi", List.of())))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> asCustomer(ALICE, () -> customer.request(ALICE, order, "Sản phẩm bị lỗi",
                List.of(photo(), photo(), photo(), photo())))).isInstanceOf(BadRequestException.class);
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isZero();
    }

    @Test
    @DisplayName("RET-04 the 7 days start at the latest delivery")
    void sevenDayWindowFromTheLatestCompletion() {
        long order = deliveredTwoStores();
        long thuDuc = data.fulfillmentOf(order, "OS-THUDUC");
        long goVap = data.fulfillmentOf(order, "OS-GOVAP");
        completedAgo(thuDuc, "day", 10);
        completedAgo(goVap, "day", 6);
        assertThat(asCustomer(ALICE, () -> customer.eligibility(ALICE, order)).allowed())
                .as("the later part decides").isTrue();

        completedAgo(goVap, "day", 8);
        var blocked = asCustomer(ALICE, () -> customer.eligibility(ALICE, order));
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.message()).contains("7 ngày");
        assertThatThrownBy(() -> request(ALICE, order, "Quá hạn rồi nhưng vẫn gửi"))
                .isInstanceOf(BadRequestException.class);
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isZero();
    }

    @Test
    @DisplayName("RET-05 an Order that is not COMPLETED cannot be returned")
    void notCompletedOrderIsRefused() {
        long order = data.onlineTwoStores("OS-THUDUC", SERUM, "OS-GOVAP", SHAMPOO);
        data.markPaid(order);
        var eligibility = asCustomer(ALICE, () -> customer.eligibility(ALICE, order));
        assertThat(eligibility.allowed()).isFalse();
        assertThatThrownBy(() -> request(ALICE, order, "Chưa nhận hàng mà đã trả")).isInstanceOf(BadRequestException.class);
    }

    // ================================================================== admin

    @Test
    @DisplayName("RET-06 only the last inspection triggers one refund")
    void inspectionRefundsTheGoodsOnce() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp");
        BigDecimal collected = money("select amount from payments where order_id = ? and status = 'SUCCESS'", order);

        OrderReturnResponse approved = asAdmin(() -> admin.approve(made.returnId(), ADMIN));

        assertThat(approved.status()).isEqualTo(OrderReturnStatus.APPROVED);
        assertThat(approved.reviewerName()).isNotNull();
        assertThat(ledger(order, "RETURN")).isZero();
        receiveBoth(made);
        inspect(STAFF_THUDUC, itemOfStore(made.returnId(), "OS-THUDUC"), OrderReturnCondition.OPENED);
        assertThat(ledger(order, "RETURN")).isZero();
        inspect(STAFF_GOVAP, itemOfStore(made.returnId(), "OS-GOVAP"), OrderReturnCondition.SEALED);
        var row = jdbc.queryForMap("select * from payment_refunds where order_id = ? and component = 'RETURN'", order);
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo(goods(order));
        assertThat(row.get("status")).isEqualTo("SIMULATED_REFUNDED");
        assertThat(((Number) row.get("return_id")).longValue()).isEqualTo(made.returnId());
        assertThat(((Number) row.get("requested_by_user_id")).longValue()).isEqualTo(
                jdbc.queryForObject("select user_id from users where email = ?", Long.class, ADMIN));
        assertThat(collected.subtract(goods(order))).as("the shipping fee stays with the shop").isEqualByComparingTo(fee(order));
        assertThat(data.paymentStatus(order)).as("only part of the money went back").isEqualTo("PAID");
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        var summary = refundView.forCustomer(ALICE, order);
        assertThat(summary.refunded()).isEqualByComparingTo(goods(order));
        assertThat(summary.lines().get(0).label()).contains("trả lại");

        assertThatThrownBy(() -> asAdmin(() -> admin.approve(made.returnId(), ADMIN)))
                .isInstanceOfSatisfying(FulfillmentConflictException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(FulfillmentConflictException.RETURN_ALREADY_DECIDED));
        assertThat(ledger(order, "RETURN")).as("a repeated approval refunds nothing more").isEqualTo(1);
    }

    private void receiveBoth(OrderReturnResponse made) {
        data.asStaff(STAFF_THUDUC, () -> staffReturns.receive(itemOfStore(made.returnId(), "OS-THUDUC"), STAFF_THUDUC));
        data.asStaff(STAFF_GOVAP, () -> staffReturns.receive(itemOfStore(made.returnId(), "OS-GOVAP"), STAFF_GOVAP));
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.RECEIVED);
    }

    private void inspect(String email, long item, OrderReturnCondition condition) {
        data.asStaff(email, () -> staffReturns.inspect(item, condition, false, null, email));
    }

    @Test
    void inspectionQuarantinesOpenedAndDamagedLotsWithoutChangingSellableStock() {
        var made = request(ALICE, deliveredTwoStores(), "Hộp bị hỏng khi giao hàng");
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        receiveBoth(made);
        for (var condition : java.util.List.of(OrderReturnCondition.OPENED, OrderReturnCondition.DAMAGED)) {
            boolean opened = condition == OrderReturnCondition.OPENED;
            long item = itemOfStore(made.returnId(), opened ? "OS-THUDUC" : "OS-GOVAP");
            long id = jdbc.queryForObject("select store_product_id from order_return_items where return_item_id = ?",
                    Long.class, item);
            batches.addBatch(id, "RMA", batches.minimumSellableExpiryDate().plusDays(10), 5);
            inspect(opened ? STAFF_THUDUC : STAFF_GOVAP, item, condition);
            assertThat(quantityOf(item)).isEqualTo(5);
            assertThat(jdbc.queryForObject("""
                    select b.qty - i.quantity from store_product_batches b
                    join order_return_items i on i.store_product_id = b.store_product_id
                    where i.return_item_id = ? and b.lot_no = 'RMA' and b.batch_condition = ?
                    """, Integer.class, item, condition.name())).isZero();
        }
    }

    @Test
    @DisplayName("RET-07 a failed refund simulation rolls back the last inspection and restock; repeating it works")
    void failedSimulationRollsBack() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp");
        doThrow(new IllegalStateException("bank down")).when(refundSimulator).simulate(any());
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        receiveBoth(made);
        inspect(STAFF_THUDUC, itemOfStore(made.returnId(), "OS-THUDUC"), OrderReturnCondition.OPENED);
        long last = itemOfStore(made.returnId(), "OS-GOVAP");
        int before = quantityOf(last);
        assertThatThrownBy(() -> inspect(STAFF_GOVAP, last, OrderReturnCondition.SEALED))
                .isInstanceOf(FulfillmentConflictException.class);
        assertThat(quantityOf(last)).isEqualTo(before);
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.RECEIVED);
        assertThat(ledger(order, "RETURN")).isZero();
        reset(refundSimulator);
        inspect(STAFF_GOVAP, last, OrderReturnCondition.SEALED);
        assertThat(quantityOf(last)).isEqualTo(before + 1);
        assertThat(ledger(order, "RETURN")).isEqualTo(1);
    }

    @Test
    @DisplayName("RET-08 rejection needs a reason, is final, moves no money and shows nothing to Staff")
    void rejectionIsFinal() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp");

        assertThatThrownBy(() -> asAdmin(() -> admin.reject(made.returnId(), " ", ADMIN)))
                .isInstanceOf(BadRequestException.class);
        OrderReturnResponse rejected = asAdmin(() -> admin.reject(made.returnId(), "Ảnh không thể hiện lỗi của sản phẩm", ADMIN));

        assertThat(rejected.status()).isEqualTo(OrderReturnStatus.REJECTED);
        assertThat(rejected.reviewNote()).contains("Ảnh không thể hiện");
        assertThat(ledger(order, "RETURN")).isZero();
        assertThatThrownBy(() -> asAdmin(() -> admin.approve(made.returnId(), ADMIN))).isInstanceOf(FulfillmentConflictException.class);
        assertThatThrownBy(() -> request(ALICE, order, "Gửi lại sau khi bị từ chối")).isInstanceOf(BadRequestException.class);
        assertThat(data.asStaff(STAFF_THUDUC, () -> staffReturns.list(null, 0)).getContent().stream()
                .filter(l -> l.orderId().equals(order))).isEmpty();
        assertThat(asCustomer(ALICE, () -> customer.find(ALICE, order)).orElseThrow().status()).isEqualTo(OrderReturnStatus.REJECTED);
    }

    @Test
    @DisplayName("RET-09 only an Administrator decides: Staff and customers are refused")
    void staffAndCustomersCannotDecide() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp");

        assertThatThrownBy(() -> data.asStaff(STAFF_THUDUC, () -> admin.approve(made.returnId(), STAFF_THUDUC)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> asCustomer(ALICE, () -> admin.approve(made.returnId(), ALICE)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(ledger(order, "RETURN")).isZero();
    }

    // ================================================================== staff

    @Test
    @DisplayName("RET-10 after approval each Store's Staff see only their own lines; restock adds the exact quantity, dispose changes nothing, each once")
    void staffRestockOrDisposeOwnLinesOnce() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp");
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long thuDucLine = itemOfStore(made.returnId(), "OS-THUDUC");
        long goVapLine = itemOfStore(made.returnId(), "OS-GOVAP");

        List<StaffReturnItemResponse> thuDuc = data.asStaff(STAFF_THUDUC, () -> staffReturns.list(ReturnDisposition.PENDING, 0)).getContent()
                .stream().filter(l -> l.orderId().equals(order)).toList();
        assertThat(thuDuc).extracting(StaffReturnItemResponse::returnItemId).containsExactly(thuDucLine);

        int before = quantityOf(thuDucLine);
        long movements = data.movements();
        assertThatThrownBy(() -> inspect(STAFF_THUDUC, thuDucLine, OrderReturnCondition.SEALED))
                .isInstanceOf(BadRequestException.class);
        receiveBoth(made);
        inspect(STAFF_THUDUC, thuDucLine, OrderReturnCondition.SEALED);
        assertThat(quantityOf(thuDucLine)).isEqualTo(before + 1);
        var movement = jdbc.queryForMap("select * from inventory_movements where type = 'RETURN_ORDER' "
                + "and reference_order_id = ? order by movement_id desc limit 1", order);
        assertThat(((Number) movement.get("quantity_change")).intValue()).isEqualTo(1);
        assertThat(((Number) movement.get("quantity_after")).intValue()).isEqualTo(before + 1);
        assertThat(movement.get("staff_id")).isNotNull();
        assertThat(data.movements()).isEqualTo(movements + 1);

        assertThatThrownBy(() -> inspect(STAFF_THUDUC, thuDucLine, OrderReturnCondition.SEALED))
                .isInstanceOfSatisfying(FulfillmentConflictException.class,
                        ex -> assertThat(ex.getCode()).isEqualTo(FulfillmentConflictException.RETURN_ALREADY_HANDLED));
        assertThat(quantityOf(thuDucLine)).as("a repeated restock adds nothing").isEqualTo(before + 1);
        assertThatThrownBy(() -> inspect(STAFF_THUDUC, goVapLine, OrderReturnCondition.DAMAGED))
                .as("a Store's Staff cannot touch another Store's line").isInstanceOf(AccessDeniedException.class);
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.RECEIVED);

        int goVapBefore = quantityOf(goVapLine);
        long movementsBefore = data.movements();
        inspect(STAFF_GOVAP, goVapLine, OrderReturnCondition.DAMAGED);
        assertThat(quantityOf(goVapLine)).as("disposal never touches stock").isEqualTo(goVapBefore);
        assertThat(data.movements()).isEqualTo(movementsBefore);

        OrderReturnResponse done = asAdmin(() -> admin.get(made.returnId()));
        assertThat(done.status()).isEqualTo(OrderReturnStatus.REFUNDED);
        assertThat(done.completedAt()).isNotNull();
        assertThat(done.items()).extracting(OrderReturnResponse.Item::disposition)
                .containsExactlyInAnyOrder(ReturnDisposition.RESTOCKED, ReturnDisposition.DISPOSED);
        assertThat(ledger(order, "RETURN")).isEqualTo(1);
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("RET-11 a pickup Order paid at the Store (no shipping fee) is refunded in full and the Payment becomes REFUNDED")
    void payAtStorePickupIsRefundedInFull() {
        long order = data.payAtStorePickup("OS-THUDUC", SERUM, 1);
        long part = data.onlyFulfillment(order);
        act(STAFF_THUDUC, part, FulfillmentAction.PREPARE, null);
        act(STAFF_THUDUC, part, FulfillmentAction.MARK_READY, null);
        String code = data.pickupCode(part);
        act(STAFF_THUDUC, part, FulfillmentAction.COMPLETE_PICKUP, code);
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");

        OrderReturnResponse made = request(ALICE, order, "Không đúng loại da của tôi");
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long line = made.items().getFirst().returnItemId();
        data.asStaff(STAFF_THUDUC, () -> staffReturns.receive(line, STAFF_THUDUC));
        inspect(STAFF_THUDUC, line, OrderReturnCondition.OPENED);
        org.mockito.Mockito.verifyNoInteractions(refundSimulator);
        assertThat(data.paymentStatus(order)).isEqualTo("PAID");
        var pending = asAdmin(() -> manual.pending(order)).getFirst();
        assertThatThrownBy(() -> asAdmin(() -> manual.confirm(order, pending.refundId(), "BANK-" + order, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.INSPECTED);
        try (var secondAdmin = new ReturnTestRole(jdbc, BOB, "ADMIN")) {
            data.asRole(BOB, "ROLE_ADMIN", () -> manual.confirm(order, pending.refundId(), "BANK-" + order, null));
        }
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.REFUNDED);

        assertThat(ledger(order, "RETURN")).isEqualTo(1);
        assertThat(money("select amount from payment_refunds where order_id = ?", order)).isEqualByComparingTo(goods(order));
        assertThat(fee(order)).isEqualByComparingTo("0");
        assertThat(data.paymentStatus(order)).as("everything collected went back").isEqualTo("REFUNDED");
    }

    @Test
    void partialCodProratesDiscountAndExcludesShipping() {
        long order = data.codDelivery(FulfillmentFixtures.WH_HCM, SERUM, 3);
        completeDelivery(FulfillmentFixtures.STAFF_WH, data.onlyFulfillment(order));
        long id = jdbc.queryForObject("select order_item_id from order_items where order_id=?", Long.class, order);
        jdbc.update("update order_items set discount_amount=3000 where order_item_id=?", id);
        assertThatThrownBy(() -> asCustomer(ALICE, () -> customer.request(ALICE, order, "Wrong size", List.of(photo()),
                OrderReturnReason.WRONG_ITEM, Map.of(id, 4), "Vietcombank", "0123456789", "Phạm Thu Hà")))
                .isInstanceOf(BadRequestException.class);
        var made = asCustomer(ALICE, () -> customer.request(ALICE, order, "Wrong size", List.of(photo()),
                OrderReturnReason.WRONG_ITEM, Map.of(id, 1), "Vietcombank", "0123456789", "Phạm Thu Hà"));
        assertThat(made.refundAmount()).isEqualByComparingTo(goods(order).divide(BigDecimal.valueOf(3)).subtract(BigDecimal.valueOf(1000)));
        assertThat(made.items().getFirst().discountAmount()).isEqualByComparingTo("1000");
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long item = made.items().getFirst().returnItemId();
        data.asStaff(FulfillmentFixtures.STAFF_WH, () -> staffReturns.receive(item, FulfillmentFixtures.STAFF_WH));
        inspect(FulfillmentFixtures.STAFF_WH, item, OrderReturnCondition.OPENED);
        org.mockito.Mockito.verifyNoInteractions(refundSimulator);
        assertThat(asAdmin(() -> manual.pending(order)).getFirst().amount()).isEqualByComparingTo(made.refundAmount());
    }

    @Test
    void rejectedInspectionNeverPaysOrRestocksDamagedItem() {
        long order = data.codDelivery(FulfillmentFixtures.WH_HCM, SERUM, 1);
        completeDelivery(FulfillmentFixtures.STAFF_WH, data.onlyFulfillment(order));
        var made = request(ALICE, order, "Wrong product");
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long item = made.items().getFirst().returnItemId();
        int stock = quantityOf(item);
        data.asStaff(FulfillmentFixtures.STAFF_WH, () -> staffReturns.receive(item, FulfillmentFixtures.STAFF_WH));
        data.asStaff(FulfillmentFixtures.STAFF_WH, () -> staffReturns.inspect(item, OrderReturnCondition.DAMAGED, true,
                "Different product received", FulfillmentFixtures.STAFF_WH));
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.REJECTED);
        assertThat(ledger(order, "RETURN")).isZero();
        assertThat(quantityOf(item)).isEqualTo(stock);
    }

    @Test
    void rejectedInspectionNeverPaysOrRestocksASealedItem() {
        long order = data.codDelivery(FulfillmentFixtures.WH_HCM, SERUM, 1);
        completeDelivery(FulfillmentFixtures.STAFF_WH, data.onlyFulfillment(order));
        var made = request(ALICE, order, "Wrong product");
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long item = made.items().getFirst().returnItemId();
        int stock = quantityOf(item);
        long movements = data.movements();
        data.asStaff(FulfillmentFixtures.STAFF_WH, () -> staffReturns.receive(item, FulfillmentFixtures.STAFF_WH));
        data.asStaff(FulfillmentFixtures.STAFF_WH, () -> staffReturns.inspect(item, OrderReturnCondition.SEALED, true,
                "Different product received", FulfillmentFixtures.STAFF_WH));

        var done = asAdmin(() -> admin.get(made.returnId()));
        assertThat(done.status()).isEqualTo(OrderReturnStatus.REJECTED);
        assertThat(done.items().getFirst().disposition()).isEqualTo(ReturnDisposition.DISPOSED);
        assertThat(ledger(order, "RETURN")).isZero();
        assertThat(quantityOf(item)).as("rejected sealed goods are not put back into sellable stock").isEqualTo(stock);
        assertThat(data.movements()).isEqualTo(movements);
    }

    @Test
    void providerAmountCannotBeNegative() {
        long order = deliveredTwoStores();
        assertThatThrownBy(() -> jdbc.update("update payments set provider_amount_paid=-1 where order_id=?", order))
                .hasStackTraceContaining("CK_payments_provider_amount");
        assertThat(jdbc.update("update payments set provider_amount_paid=0 where order_id=?", order)).isEqualTo(1);
    }

    @Test
    void fullShopFaultIncludesShippingAndReconciles() {
        long order = deliveredTwoStores();
        var made = asCustomer(ALICE, () -> customer.request(ALICE, order, "Broken goods", List.of(photo()),
                OrderReturnReason.SHOP_FAULT, null));
        assertThat(made.refundAmount()).isEqualByComparingTo(goods(order).add(fee(order)));
        assertThat(money("select sum(net_refund_amount) from order_return_items where return_id=?", made.returnId()))
                .isEqualByComparingTo(made.refundAmount());
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        receiveBoth(made);
        inspect(STAFF_THUDUC, itemOfStore(made.returnId(), "OS-THUDUC"), OrderReturnCondition.OPENED);
        inspect(STAFF_GOVAP, itemOfStore(made.returnId(), "OS-GOVAP"), OrderReturnCondition.DAMAGED);
        assertThat(data.paymentStatus(order)).isEqualTo("REFUNDED");
    }

    /** A COD delivery created through real checkout with a promotion code, delivered just now. */
    private long promotedCodDelivery(String sku, int quantity, String promotionCode) {
        data.isolate(sku, FulfillmentFixtures.WH_HCM, quantity + 20);
        long line = data.addToCart(ALICE, sku, quantity);
        long order = checkoutService.placeOrder(ALICE, new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY,
                PaymentMethod.COD, "Người Nhận", "0912345678", FulfillmentFixtures.ADDRESS, null, null, null,
                promotionCode)).orders().getFirst().orderId();
        completeDelivery(FulfillmentFixtures.STAFF_WH, data.onlyFulfillment(order));
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        return order;
    }

    private OrderReturnResponse requestReason(String email, long order, OrderReturnReason reason, Map<Long, Integer> quantities) {
        return asCustomer(email, () -> customer.request(email, order, "Nội dung trả hàng đủ dài", List.of(photo()),
                reason, quantities, "Vietcombank", "0123456789", "Phạm Thu Hà"));
    }

    @Test
    @DisplayName("RET-12 changed-mind partial return below the voucher minimum claws the kept discount back from the refund")
    void changedMindPartialReturnBelowVoucherMinimumClawsBackDiscount() {
        long order = promotedCodDelivery(SERUM, 3, "GIAM30K");
        long line = jdbc.queryForObject("select order_item_id from order_items where order_id=?", Long.class, order);
        assertThat(money("select discount_amount from orders where order_id=?", order)).isEqualByComparingTo("30000");

        OrderReturnResponse made = requestReason(ALICE, order, OrderReturnReason.CHANGED_MIND, Map.of(line, 1));

        BigDecimal returnedGross = new BigDecimal("138000");
        BigDecimal voucher = new BigDecimal("30000");
        assertThat(made.refundAmount()).as("returned gross minus the whole voucher: kept goods fell below 300.000")
                .isEqualByComparingTo(returnedGross.subtract(voucher));
        assertThat(made.refundAmount()).isEqualByComparingTo("108000");
        assertThat(made.items().getFirst().discountAmount()).isEqualByComparingTo("30000");
        assertThat(made.items().getFirst().netRefundAmount()).isEqualByComparingTo("108000");
        assertThat(money("select sum(net_refund_amount) from order_return_items where return_id=?", made.returnId()))
                .isEqualByComparingTo(made.refundAmount());
        assertThat(money("select refund_amount from order_returns where return_id=?", made.returnId()))
                .isEqualByComparingTo(made.refundAmount());
    }

    @Test
    @DisplayName("RET-13 changed-mind partial return that still reaches the voucher minimum keeps the normal prorated discount")
    void changedMindPartialReturnAtOrAboveVoucherMinimumHasNoClawback() {
        long order = promotedCodDelivery(SERUM, 3, "WELCOME10");
        long line = jdbc.queryForObject("select order_item_id from order_items where order_id=?", Long.class, order);
        assertThat(money("select discount_amount from orders where order_id=?", order)).isEqualByComparingTo("41400");

        OrderReturnResponse made = requestReason(ALICE, order, OrderReturnReason.CHANGED_MIND, Map.of(line, 1));

        assertThat(made.refundAmount()).as("kept gross 276.000 still reaches the 200.000 minimum")
                .isEqualByComparingTo("124200");
        assertThat(made.items().getFirst().discountAmount()).isEqualByComparingTo("13800");
        assertThat(made.items().getFirst().netRefundAmount()).isEqualByComparingTo("124200");
    }

    @Test
    @DisplayName("RET-15 Administrator approve and reject each write an audit row with the acting admin")
    void adminDecisionsAreAudited() {
        long adminId = jdbc.queryForObject("select user_id from users where email = ?", Long.class, ADMIN);
        long approveOrder = deliveredTwoStores();
        OrderReturnResponse approveMade = request(ALICE, approveOrder, "Sản phẩm bị lỗi khi mở hộp");
        int approveHistory = data.orderHistory(approveOrder);

        asAdmin(() -> admin.approve(approveMade.returnId(), ADMIN));

        assertThat(data.orderHistory(approveOrder)).isEqualTo(approveHistory + 1);
        var approved = jdbc.queryForMap("select * from order_status_history where order_id = ? "
                + "order by history_id desc limit 1", approveOrder);
        assertThat((String) approved.get("note")).contains("[RETURN_APPROVED]")
                .contains("#" + approveMade.returnId());
        assertThat(approved.get("old_status")).isEqualTo("COMPLETED");
        assertThat(approved.get("new_status")).isEqualTo("COMPLETED");
        assertThat(((Number) approved.get("changed_by_user_id")).longValue()).isEqualTo(adminId);

        long rejectOrder = deliveredTwoStores();
        OrderReturnResponse rejectMade = request(ALICE, rejectOrder, "Sản phẩm bị lỗi khi mở hộp");
        int rejectHistory = data.orderHistory(rejectOrder);

        asAdmin(() -> admin.reject(rejectMade.returnId(), "Ảnh không thể hiện lỗi của sản phẩm", ADMIN));

        assertThat(data.orderHistory(rejectOrder)).isEqualTo(rejectHistory + 1);
        var rejected = jdbc.queryForMap("select * from order_status_history where order_id = ? "
                + "order by history_id desc limit 1", rejectOrder);
        assertThat((String) rejected.get("note")).contains("[RETURN_REJECTED]")
                .contains("Ảnh không thể hiện lỗi");
        assertThat(rejected.get("old_status")).isEqualTo("COMPLETED");
        assertThat(rejected.get("new_status")).isEqualTo("COMPLETED");
        assertThat(((Number) rejected.get("changed_by_user_id")).longValue()).isEqualTo(adminId);
    }

    @Test
    @DisplayName("RET-14 changed-mind keeps the shipping fee, shop-fault refunds it on a full return, partial returns never refund shipping")
    void shippingPolicyByReasonAndCompleteness() {
        long changed = promotedCodDelivery(SERUM, 2, null);
        var changedFull = requestReason(ALICE, changed, OrderReturnReason.CHANGED_MIND, null);
        assertThat(changedFull.refundAmount()).isEqualByComparingTo(goods(changed));
        assertThat(fee(changed)).isEqualByComparingTo("30000");
        assertThat(money("select sum(shipping_refund) from order_return_items where return_id=?", changedFull.returnId()))
                .isZero();

        long shopFault = promotedCodDelivery(SERUM, 2, null);
        var shopFaultFull = requestReason(ALICE, shopFault, OrderReturnReason.SHOP_FAULT, null);
        assertThat(shopFaultFull.refundAmount()).isEqualByComparingTo(goods(shopFault).add(fee(shopFault)));
        assertThat(money("select sum(shipping_refund) from order_return_items where return_id=?", shopFaultFull.returnId()))
                .isEqualByComparingTo("30000");

        long wrongPartial = promotedCodDelivery(SERUM, 3, null);
        long partialLine = jdbc.queryForObject("select order_item_id from order_items where order_id=?", Long.class, wrongPartial);
        var wrong = requestReason(ALICE, wrongPartial, OrderReturnReason.WRONG_ITEM, Map.of(partialLine, 1));
        assertThat(wrong.refundAmount()).as("kept part means the one shipping fee is not refunded").isEqualByComparingTo("138000");
        assertThat(money("select sum(shipping_refund) from order_return_items where return_id=?", wrong.returnId())).isZero();
    }
}
