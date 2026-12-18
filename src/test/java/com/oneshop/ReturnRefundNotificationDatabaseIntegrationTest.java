package com.oneshop;

import com.oneshop.dto.response.ImageUploadResult;
import com.oneshop.dto.response.OrderCancelRequestResponse;
import com.oneshop.dto.response.OrderReturnResponse;
import com.oneshop.entity.OrderReturnCondition;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.entity.OrderReturnStatus;
import com.oneshop.exception.FulfillmentConflictException;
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
import com.oneshop.service.notification.NotificationMailSender;
import com.oneshop.service.notification.OrderNotificationEvent;
import com.oneshop.service.notification.OrderNotificationEvent.Kind;
import com.oneshop.service.payment.ManualRefundService;
import com.oneshop.service.payment.OrderCancelRequestService;
import com.oneshop.service.payment.OrderCancelRequestService.Decision;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.function.Supplier;

import static com.oneshop.FulfillmentFixtures.ALICE;
import static com.oneshop.FulfillmentFixtures.BOB;
import static com.oneshop.FulfillmentFixtures.SERUM;
import static com.oneshop.FulfillmentFixtures.SHAMPOO;
import static com.oneshop.FulfillmentFixtures.STAFF_WH;
import static com.oneshop.FulfillmentFixtures.WH_HCM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T3b: return, refund and cancel-request decisions publish an immutable notification once per decision, only after
 * the transaction commits, addressed to the Order's customer, and without the bank account number or an internal
 * note in the mail text. Real MySQL; {@link SeedGuardV3} restores the test database.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payment.timeout-worker-enabled=false",
        "spring.mail.host=",
        "oneshop.mail.from="})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@RecordApplicationEvents
class ReturnRefundNotificationDatabaseIntegrationTest {

    static final String ADMIN = "admin@example.com";
    static final String STAFF_THUDUC = "staff.thuduc@example.com";
    static final String STAFF_GOVAP = "staff.govap@example.com";
    static final String ACCOUNT_NUMBER = "9876543210";

    @Autowired CustomerOrderReturnService customer;
    @Autowired AdminOrderReturnService admin;
    @Autowired StaffOrderReturnService staffReturns;
    @Autowired ManualRefundService manual;
    @Autowired OrderCancelRequestService cancelRequests;
    @Autowired StaffFulfillmentService staff;
    @MockitoBean CloudinaryService cloudinary;
    @MockitoSpyBean RefundSimulator refundSimulator;
    @MockitoSpyBean NotificationMailSender mailSender;
    @Autowired CartService cartService;
    @Autowired CheckoutService checkoutService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired ProductRepository productRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents events;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private boolean remembered;

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run against an isolated oneshop*_test database");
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

    /** An ONLINE MOCK paid Order of two Stores, both parts delivered: COMPLETED. */
    private long deliveredTwoStores() {
        long order = data.onlineTwoStores("OS-THUDUC", SERUM, "OS-GOVAP", SHAMPOO);
        data.markPaid(order);
        jdbc.update("update payments set refund_status = 'NONE' where order_id = ?", order);
        completeDelivery(STAFF_THUDUC, data.fulfillmentOf(order, "OS-THUDUC"));
        completeDelivery(STAFF_GOVAP, data.fulfillmentOf(order, "OS-GOVAP"));
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        return order;
    }

    /** A STORE_PICKUP Order paid at the Store, picked up and COMPLETED (manual refund). */
    private long pickupDelivered() {
        long order = data.payAtStorePickup("OS-THUDUC", SERUM, 1);
        long part = data.onlyFulfillment(order);
        act(STAFF_THUDUC, part, FulfillmentAction.PREPARE, null);
        act(STAFF_THUDUC, part, FulfillmentAction.MARK_READY, null);
        act(STAFF_THUDUC, part, FulfillmentAction.COMPLETE_PICKUP, data.pickupCode(part));
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        return order;
    }

    private long codPreparingOrder() {
        long order = data.codDelivery(WH_HCM, SERUM, 2);
        long part = data.onlyFulfillment(order);
        act(STAFF_WH, part, FulfillmentAction.PREPARE, null);
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
        return order;
    }

    private static MultipartFile photo() {
        return new MockMultipartFile("images", "proof.jpg", "image/jpeg", new byte[]{1, 2, 3});
    }

    private OrderReturnResponse request(String email, long order, String reason, OrderReturnReason reasonCode) {
        return asCustomer(email, () -> customer.request(email, order, reason, List.of(photo()), reasonCode, null,
                "Vietcombank", ACCOUNT_NUMBER, "Phạm Thu Hà"));
    }

    private OrderReturnResponse requestWithBank(long order) {
        return request(ALICE, order, "Sản phẩm bị lỗi khi mở hộp", OrderReturnReason.CHANGED_MIND);
    }

    private long itemOfStore(long returnId, String storeCode) {
        return jdbc.queryForObject("select i.return_item_id from order_return_items i join stores s on "
                + "s.store_id = i.store_id where i.return_id = ? and s.code = ?", Long.class, returnId, storeCode);
    }

    private void receive(String email, long item) {
        data.asStaff(email, () -> staffReturns.receive(item, email));
    }

    private void inspect(String email, long item, OrderReturnCondition condition, boolean reject, String note) {
        data.asStaff(email, () -> staffReturns.inspect(item, condition, reject, note, email));
    }

    private List<OrderNotificationEvent> published() {
        return events.stream(OrderNotificationEvent.class).toList();
    }

    private List<OrderNotificationEvent> publishedSince(int before) {
        List<OrderNotificationEvent> all = published();
        return all.subList(before, all.size());
    }

    private List<OrderNotificationEvent> publishedSince(int before, Kind kind) {
        return publishedSince(before).stream().filter(e -> e.kind() == kind).toList();
    }

    /** The notifications handed to the after-commit listener (mail is unconfigured but the listener still calls send). */
    private List<OrderNotificationEvent> delivered() {
        org.mockito.ArgumentCaptor<OrderNotificationEvent> captor =
                org.mockito.ArgumentCaptor.forClass(OrderNotificationEvent.class);
        verify(mailSender, atLeast(0)).send(captor.capture());
        return captor.getAllValues();
    }

    // ------------------------------------------------------------------ return request & admin decisions

    @Test
    @DisplayName("T3B-RET-01 customer request publishes RETURN/REQUESTED once, the recipient is the customer and the text hides the bank account")
    void customerRequestPublishesOnceWithoutBankAccount() {
        long order = deliveredTwoStores();
        clearInvocations(mailSender);
        int before = published().size();

        OrderReturnResponse made = requestWithBank(order);

        List<OrderNotificationEvent> added = publishedSince(before);
        assertThat(added).hasSize(1);
        OrderNotificationEvent event = added.getFirst();
        assertThat(event.kind()).isEqualTo(Kind.RETURN);
        assertThat(event.newStatus()).isEqualTo("REQUESTED");
        assertThat(event.orderId()).isEqualTo(order);
        assertThat(event.recipientEmail()).isEqualTo(ALICE);
        assertThat(event.customerName()).isNotBlank();
        assertThat(event.text()).contains("#" + order, "#" + made.returnId());
        assertThat(event.text()).doesNotContain(ACCOUNT_NUMBER, "Phạm Thu Hà", "Vietcombank");
        assertThat(delivered()).containsExactly(event);
    }

    @Test
    @DisplayName("T3B-RET-02 admin approve publishes RETURN/APPROVED once; a repeated approval is refused and publishes nothing")
    void adminApprovePublishesOnce() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = requestWithBank(order);
        clearInvocations(mailSender);
        int before = published().size();

        asAdmin(() -> admin.approve(made.returnId(), ADMIN));

        List<OrderNotificationEvent> added = publishedSince(before, Kind.RETURN);
        assertThat(added).hasSize(1);
        assertThat(added.getFirst().newStatus()).isEqualTo("APPROVED");
        assertThat(added.getFirst().recipientEmail()).isEqualTo(ALICE);
        assertThat(delivered()).containsExactly(added.getFirst());

        clearInvocations(mailSender);
        int beforeRepeat = published().size();
        assertThatThrownBy(() -> asAdmin(() -> admin.approve(made.returnId(), ADMIN)))
                .isInstanceOf(FulfillmentConflictException.class);
        assertThat(publishedSince(beforeRepeat)).isEmpty();
        assertThat(delivered()).isEmpty();
    }

    @Test
    @DisplayName("T3B-RET-03 admin reject publishes RETURN/REJECTED once and the internal review note stays out of the mail text")
    void adminRejectPublishesOnceWithoutInternalNote() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = requestWithBank(order);
        String internalNote = "Ảnh không thể hiện lỗi của sản phẩm";
        clearInvocations(mailSender);
        int before = published().size();

        asAdmin(() -> admin.reject(made.returnId(), internalNote, ADMIN));

        List<OrderNotificationEvent> added = publishedSince(before, Kind.RETURN);
        assertThat(added).hasSize(1);
        OrderNotificationEvent event = added.getFirst();
        assertThat(event.newStatus()).isEqualTo("REJECTED");
        assertThat(event.recipientEmail()).isEqualTo(ALICE);
        assertThat(event.text()).contains("#" + order).doesNotContain(internalNote, ACCOUNT_NUMBER);
        assertThat(delivered()).containsExactly(event);
    }

    // ------------------------------------------------------------------ staff receive & inspect

    @Test
    @DisplayName("T3B-RET-04 receive publishes RECEIVED once when the last line arrives; the last inspection publishes RETURN/REFUNDED once")
    void staffReceiveAndInspectPublishOnce() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = requestWithBank(order);
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long thuDuc = itemOfStore(made.returnId(), "OS-THUDUC");
        long goVap = itemOfStore(made.returnId(), "OS-GOVAP");

        clearInvocations(mailSender);
        int beforeFirstReceive = published().size();
        receive(STAFF_THUDUC, thuDuc);
        assertThat(publishedSince(beforeFirstReceive)).as("not all lines received yet").isEmpty();
        assertThat(delivered()).isEmpty();

        clearInvocations(mailSender);
        int beforeLastReceive = published().size();
        receive(STAFF_GOVAP, goVap);
        List<OrderNotificationEvent> received = publishedSince(beforeLastReceive, Kind.RETURN);
        assertThat(received).hasSize(1);
        assertThat(received.getFirst().newStatus()).isEqualTo("RECEIVED");
        assertThat(received.getFirst().recipientEmail()).isEqualTo(ALICE);
        assertThat(delivered()).containsExactly(received.getFirst());

        clearInvocations(mailSender);
        int beforeFirstInspect = published().size();
        inspect(STAFF_THUDUC, thuDuc, OrderReturnCondition.OPENED, false, null);
        assertThat(publishedSince(beforeFirstInspect)).as("one line still pending").isEmpty();
        assertThat(delivered()).isEmpty();

        clearInvocations(mailSender);
        int beforeLastInspect = published().size();
        inspect(STAFF_GOVAP, goVap, OrderReturnCondition.SEALED, false, null);
        List<OrderNotificationEvent> refunded = publishedSince(beforeLastInspect);
        assertThat(refunded).hasSize(1);
        OrderNotificationEvent event = refunded.getFirst();
        assertThat(event.kind()).isEqualTo(Kind.RETURN);
        assertThat(event.newStatus()).isEqualTo("REFUNDED");
        assertThat(event.recipientEmail()).isEqualTo(ALICE);
        assertThat(event.text()).contains("#" + order).doesNotContain(ACCOUNT_NUMBER);
        assertThat(delivered()).containsExactly(event);
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.REFUNDED);
    }

    @Test
    @DisplayName("T3B-RET-05 rejected inspection publishes RETURN/REJECTED once and hides the staff note")
    void rejectedInspectionPublishesOnceWithoutNote() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = requestWithBank(order);
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long thuDuc = itemOfStore(made.returnId(), "OS-THUDUC");
        long goVap = itemOfStore(made.returnId(), "OS-GOVAP");
        receive(STAFF_THUDUC, thuDuc);
        receive(STAFF_GOVAP, goVap);
        inspect(STAFF_THUDUC, thuDuc, OrderReturnCondition.OPENED, false, null);
        String staffNote = "Different product received at the counter";
        clearInvocations(mailSender);
        int before = published().size();

        inspect(STAFF_GOVAP, goVap, OrderReturnCondition.DAMAGED, true, staffNote);

        List<OrderNotificationEvent> added = publishedSince(before, Kind.RETURN);
        assertThat(added).hasSize(1);
        assertThat(added.getFirst().newStatus()).isEqualTo("REJECTED");
        assertThat(added.getFirst().text()).doesNotContain(staffNote, ACCOUNT_NUMBER);
        assertThat(delivered()).containsExactly(added.getFirst());
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order)).isZero();
    }

    @Test
    @DisplayName("T3B-RET-06 a failed refund simulation rolls the inspection back and delivers no notification")
    void failedSimulationDeliversNothing() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = requestWithBank(order);
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long thuDuc = itemOfStore(made.returnId(), "OS-THUDUC");
        long goVap = itemOfStore(made.returnId(), "OS-GOVAP");
        receive(STAFF_THUDUC, thuDuc);
        receive(STAFF_GOVAP, goVap);
        inspect(STAFF_THUDUC, thuDuc, OrderReturnCondition.OPENED, false, null);
        doThrow(new IllegalStateException("bank down")).when(refundSimulator).simulate(any());
        clearInvocations(mailSender);
        int before = published().size();

        assertThatThrownBy(() -> inspect(STAFF_GOVAP, goVap, OrderReturnCondition.SEALED, false, null))
                .isInstanceOf(FulfillmentConflictException.class);

        assertThat(publishedSince(before)).isEmpty();
        assertThat(delivered()).isEmpty();
        assertThat(asAdmin(() -> admin.get(made.returnId())).status()).isEqualTo(OrderReturnStatus.RECEIVED);
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order)).isZero();
    }

    // ------------------------------------------------------------------ manual & partial refunds

    @Test
    @DisplayName("T3B-REF-01 manual refund: inspection publishes INSPECTED, confirmation publishes REFUND/CONFIRMED once with no account number, evidence or note")
    void manualRefundPublishesOnceWithoutAccount() {
        long order = pickupDelivered();
        OrderReturnResponse made = requestWithBank(order);
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long line = made.items().getFirst().returnItemId();
        receive(STAFF_THUDUC, line);
        clearInvocations(mailSender);
        int beforeInspect = published().size();

        inspect(STAFF_THUDUC, line, OrderReturnCondition.OPENED, false, null);

        List<OrderNotificationEvent> inspected = publishedSince(beforeInspect);
        assertThat(inspected).hasSize(1);
        assertThat(inspected.getFirst().kind()).isEqualTo(Kind.RETURN);
        assertThat(inspected.getFirst().newStatus()).isEqualTo("INSPECTED");
        assertThat(delivered()).containsExactly(inspected.getFirst());

        var pending = asAdmin(() -> manual.pending(order)).getFirst();
        String evidence = "BANKREF" + order;
        String internalNote = "đã chuyển khoản thủ công cho khách";
        clearInvocations(mailSender);
        int beforeConfirm = published().size();
        try (var secondAdmin = new ReturnTestRole(jdbc, BOB, "ADMIN")) {
            data.asRole(BOB, "ROLE_ADMIN", () -> manual.confirm(order, pending.refundId(), evidence, internalNote));

            List<OrderNotificationEvent> confirmed = publishedSince(beforeConfirm, Kind.REFUND);
            assertThat(confirmed).hasSize(1);
            OrderNotificationEvent event = confirmed.getFirst();
            assertThat(event.newStatus()).isEqualTo("CONFIRMED");
            assertThat(event.orderId()).isEqualTo(order);
            assertThat(event.recipientEmail()).isEqualTo(ALICE);
            assertThat(event.text()).contains("#" + order).doesNotContain(ACCOUNT_NUMBER, evidence, internalNote);
            assertThat(delivered()).containsExactly(event);

            clearInvocations(mailSender);
            int beforeRepeat = published().size();
            assertThat(data.asRole(BOB, "ROLE_ADMIN", () -> manual.confirm(order, pending.refundId(), evidence, internalNote)))
                    .isEqualTo(ManualRefundService.Result.ALREADY_CONFIRMED);
            assertThat(publishedSince(beforeRepeat)).isEmpty();
            assertThat(delivered()).isEmpty();
        }
    }

    @Test
    @DisplayName("T3B-REF-02 a full simulated return publishes RETURN/REFUNDED and REFUND/REFUNDED once each when the Order becomes fully refunded")
    void fullSimulatedReturnPublishesFullyRefundedOnce() {
        long order = deliveredTwoStores();
        OrderReturnResponse made = request(ALICE, order, "Hộp bị hỏng khi giao hàng", OrderReturnReason.SHOP_FAULT);
        asAdmin(() -> admin.approve(made.returnId(), ADMIN));
        long thuDuc = itemOfStore(made.returnId(), "OS-THUDUC");
        long goVap = itemOfStore(made.returnId(), "OS-GOVAP");
        receive(STAFF_THUDUC, thuDuc);
        receive(STAFF_GOVAP, goVap);
        inspect(STAFF_THUDUC, thuDuc, OrderReturnCondition.OPENED, false, null);
        clearInvocations(mailSender);
        int before = published().size();

        inspect(STAFF_GOVAP, goVap, OrderReturnCondition.DAMAGED, false, null);

        List<OrderNotificationEvent> added = publishedSince(before);
        List<OrderNotificationEvent> returns = added.stream().filter(e -> e.kind() == Kind.RETURN).toList();
        List<OrderNotificationEvent> refunds = added.stream().filter(e -> e.kind() == Kind.REFUND).toList();
        assertThat(returns).hasSize(1);
        assertThat(returns.getFirst().newStatus()).isEqualTo("REFUNDED");
        assertThat(refunds).hasSize(1);
        assertThat(refunds.getFirst().newStatus()).isEqualTo("REFUNDED");
        assertThat(refunds.getFirst().recipientEmail()).isEqualTo(ALICE);
        assertThat(refunds.getFirst().text()).contains("#" + order);
        assertThat(delivered()).hasSize(2).containsExactlyInAnyOrderElementsOf(added);
        assertThat(data.paymentStatus(order)).isEqualTo("REFUNDED");
    }

    // ------------------------------------------------------------------ cancel request decisions

    @Test
    @DisplayName("T3B-CAN-01 cancel request reject/approve each publish once for the customer and hide the internal decision note")
    void cancelRequestDecisionsPublishOnceWithoutNote() {
        long rejectOrder = codPreparingOrder();
        OrderCancelRequestResponse toReject = cancelRequests.request(ALICE, rejectOrder, "Gửi nhầm đơn");
        String rejectNote = "Cửa hàng đã đóng gói hàng, không hủy được";
        clearInvocations(mailSender);
        int beforeReject = published().size();

        assertThat(asAdmin(() -> cancelRequests.reject(toReject.id(), ADMIN, rejectNote))).isEqualTo(Decision.REJECTED);

        List<OrderNotificationEvent> rejected = publishedSince(beforeReject, Kind.CANCEL_REQUEST);
        assertThat(rejected).hasSize(1);
        OrderNotificationEvent rejectEvent = rejected.getFirst();
        assertThat(rejectEvent.newStatus()).isEqualTo("REJECTED");
        assertThat(rejectEvent.orderId()).isEqualTo(rejectOrder);
        assertThat(rejectEvent.recipientEmail()).isEqualTo(ALICE);
        assertThat(rejectEvent.text()).contains("#" + rejectOrder).doesNotContain(rejectNote);
        assertThat(delivered()).containsExactly(rejectEvent);

        clearInvocations(mailSender);
        int beforeRepeatReject = published().size();
        assertThat(asAdmin(() -> cancelRequests.reject(toReject.id(), ADMIN, rejectNote))).isEqualTo(Decision.ALREADY_REJECTED);
        assertThat(publishedSince(beforeRepeatReject)).isEmpty();
        assertThat(delivered()).isEmpty();

        long approveOrder = codPreparingOrder();
        OrderCancelRequestResponse toApprove = cancelRequests.request(ALICE, approveOrder, "Không cần nữa");
        String approveNote = "Duyệt hủy nội bộ";
        clearInvocations(mailSender);
        int beforeApprove = published().size();

        assertThat(asAdmin(() -> cancelRequests.approve(toApprove.id(), ADMIN, approveNote))).isEqualTo(Decision.APPROVED);

        List<OrderNotificationEvent> approved = publishedSince(beforeApprove, Kind.CANCEL_REQUEST);
        assertThat(approved).hasSize(1);
        assertThat(approved.getFirst().newStatus()).isEqualTo("APPROVED");
        assertThat(approved.getFirst().text()).contains("#" + approveOrder).doesNotContain(approveNote);
        assertThat(delivered()).contains(approved.getFirst());

        clearInvocations(mailSender);
        int beforeRepeatApprove = published().size();
        assertThat(asAdmin(() -> cancelRequests.approve(toApprove.id(), ADMIN, approveNote))).isEqualTo(Decision.ALREADY_APPROVED);
        assertThat(publishedSince(beforeRepeatApprove)).isEmpty();
        assertThat(delivered()).isEmpty();
    }
}
