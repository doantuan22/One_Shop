package com.oneshop;

import com.oneshop.entity.Order;
import com.oneshop.entity.OrderStatus;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import com.oneshop.service.notification.NotificationMailSender;
import com.oneshop.service.notification.OrderNotificationEvent;
import com.oneshop.service.payment.OrderStatusWriter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static com.oneshop.FulfillmentFixtures.ALICE;
import static com.oneshop.FulfillmentFixtures.SERUM;
import static com.oneshop.FulfillmentFixtures.SHAMPOO;
import static com.oneshop.FulfillmentFixtures.STAFF_GOVAP;
import static com.oneshop.FulfillmentFixtures.STAFF_THUDUC;
import static com.oneshop.FulfillmentFixtures.STAFF_WH;
import static com.oneshop.FulfillmentFixtures.WH_HCM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

/**
 * Notification core against the real MySQL: status and fulfillment transitions publish their after-commit event
 * snapshots once. No SMTP is used (the mail settings are blanked for tests); {@link SeedGuardV3} restores the test
 * database. Only against a {@code *_test} database.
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
class OrderNotificationDatabaseIntegrationTest {

    @Autowired StaffFulfillmentService staff;
    @Autowired CartService cartService;
    @Autowired CheckoutService checkoutService;
    @Autowired CartRepository cartRepository;
    @Autowired CartItemRepository cartItemRepository;
    @Autowired ProductRepository productRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired StoreProductRepository storeProductRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEvents events;
    @Autowired OrderStatusWriter statusWriter;
    @Autowired OrderRepository orderRepository;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean NotificationMailSender mailSender;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private boolean remembered;

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=oneshop_*_test");
        guard.remember();
        remembered = true;
        data = new FulfillmentFixtures(jdbc, cartService, checkoutService, cartRepository, cartItemRepository,
                productRepository, storeRepository, storeProductRepository);
    }

    @AfterEach
    void restore() {
        reset(mailSender);
        if (remembered) {
            guard.restore();
        }
    }

    private void act(String staffEmail, long fulfillmentId, FulfillmentAction action) {
        act(staffEmail, fulfillmentId, action, null);
    }

    private void act(String staffEmail, long fulfillmentId, FulfillmentAction action, String input) {
        data.asStaff(staffEmail, () -> staff.perform(fulfillmentId, action, input));
    }

    private List<OrderNotificationEvent> published() {
        return events.stream(OrderNotificationEvent.class).toList();
    }

    private List<OrderNotificationEvent> publishedSince(int before) {
        List<OrderNotificationEvent> all = published();
        return all.subList(before, all.size());
    }

    private List<OrderNotificationEvent> delivered() {
        ArgumentCaptor<OrderNotificationEvent> captor = ArgumentCaptor.forClass(OrderNotificationEvent.class);
        verify(mailSender, atLeast(0)).send(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("an Order status change publishes exactly one event with the recipient snapshot")
    void statusChangePublishesOneEvent() {
        long order = data.codDelivery(WH_HCM, SERUM, 1);
        long fulfillment = data.onlyFulfillment(order);
        int before = published().size();

        act(STAFF_WH, fulfillment, FulfillmentAction.PREPARE);

        List<OrderNotificationEvent> added = published().subList(before, published().size());
        assertThat(added).hasSize(1);
        OrderNotificationEvent event = added.getFirst();
        assertThat(event.orderId()).isEqualTo(order);
        assertThat(event.newStatus()).isEqualTo("PROCESSING");
        assertThat(event.kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(event.recipientEmail()).isEqualTo(ALICE);
        assertThat(event.customerName()).isNotBlank();
        assertThat(event.text()).contains("#" + order);
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
    }

    @Test
    @DisplayName("shipping publishes one SHIPPING event even though both the aggregator and the fulfillment step run")
    void shippingPublishesOneEvent() {
        long order = data.codDelivery(WH_HCM, SERUM, 1);
        long fulfillment = data.onlyFulfillment(order);
        act(STAFF_WH, fulfillment, FulfillmentAction.PREPARE);
        act(STAFF_WH, fulfillment, FulfillmentAction.PACK);
        int before = published().size();

        act(STAFF_WH, fulfillment, FulfillmentAction.SHIP, "TRK-" + fulfillment);

        List<OrderNotificationEvent> added = published().subList(before, published().size());
        assertThat(added).hasSize(1);
        assertThat(added.getFirst().newStatus()).isEqualTo("SHIPPING");
        assertThat(added.getFirst().orderId()).isEqualTo(order);
        assertThat(data.orderStatus(order)).isEqualTo("SHIPPING");
    }

    @Test
    @DisplayName("READY_FOR_PICKUP publishes a fulfillment milestone even though the Order stays PROCESSING")
    void readyForPickupPublishesFulfillmentEvent() {
        long order = data.payAtStorePickup("OS-THUDUC", SERUM, 1);
        long fulfillment = data.onlyFulfillment(order);
        act(STAFF_THUDUC, fulfillment, FulfillmentAction.PREPARE);
        int before = published().size();

        act(STAFF_THUDUC, fulfillment, FulfillmentAction.MARK_READY);

        List<OrderNotificationEvent> added = published().subList(before, published().size());
        assertThat(added).hasSize(1);
        OrderNotificationEvent event = added.getFirst();
        assertThat(event.orderId()).isEqualTo(order);
        assertThat(event.newStatus()).isEqualTo("READY_FOR_PICKUP");
        assertThat(event.kind()).isEqualTo(OrderNotificationEvent.Kind.FULFILLMENT);
        assertThat(event.recipientEmail()).isEqualTo(ALICE);
        assertThat(data.orderStatus(order)).isEqualTo("PROCESSING");
    }

    @Test
    @DisplayName("delivery completion publishes one COMPLETED event")
    void completionPublishesOneEvent() {
        long order = data.codDelivery(WH_HCM, SERUM, 1);
        long fulfillment = data.onlyFulfillment(order);
        act(STAFF_WH, fulfillment, FulfillmentAction.PREPARE);
        act(STAFF_WH, fulfillment, FulfillmentAction.PACK);
        act(STAFF_WH, fulfillment, FulfillmentAction.SHIP, "TRK-" + fulfillment);
        int before = published().size();

        act(STAFF_WH, fulfillment, FulfillmentAction.COMPLETE_DELIVERY);

        List<OrderNotificationEvent> added = published().subList(before, published().size());
        assertThat(added).hasSize(1);
        assertThat(added.getFirst().newStatus()).isEqualTo("COMPLETED");
        assertThat(added.getFirst().kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(added.getFirst().text()).isEqualTo("Đơn hàng #" + order + " đã hoàn thành.");
        assertThat(added.getFirst().orderId()).isEqualTo(order);
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("split order: 1 of 2 parts completed sends one PARTIALLY_COMPLETED mail, never a false COMPLETED")
    void splitOrderFirstCompletionPublishesOnlyPartial() {
        long order = data.onlineTwoStores("OS-THUDUC", SERUM, "OS-GOVAP", SHAMPOO);
        data.markPaid(order);
        long thuDuc = data.fulfillmentOf(order, "OS-THUDUC");
        long goVap = data.fulfillmentOf(order, "OS-GOVAP");
        act(STAFF_THUDUC, thuDuc, FulfillmentAction.PREPARE);
        act(STAFF_THUDUC, thuDuc, FulfillmentAction.PACK);
        clearInvocations(mailSender);
        int beforeShip = published().size();

        act(STAFF_THUDUC, thuDuc, FulfillmentAction.SHIP, "TRK-" + thuDuc);

        List<OrderNotificationEvent> shipped = publishedSince(beforeShip);
        assertThat(shipped).hasSize(1);
        assertThat(shipped.getFirst().kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(shipped.getFirst().newStatus()).isEqualTo("SHIPPING");
        assertThat(shipped.getFirst().text())
                .isEqualTo("Đơn hàng #" + order + " đang được giao đến quý khách.");
        assertThat(delivered()).containsExactly(shipped.getFirst());
        assertThat(data.orderStatus(order)).isEqualTo("SHIPPING");

        clearInvocations(mailSender);
        int beforeComplete = published().size();

        act(STAFF_THUDUC, thuDuc, FulfillmentAction.COMPLETE_DELIVERY);

        List<OrderNotificationEvent> completedOne = publishedSince(beforeComplete);
        assertThat(completedOne).hasSize(1);
        OrderNotificationEvent partial = completedOne.getFirst();
        assertThat(partial.kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(partial.newStatus()).isEqualTo("PARTIALLY_COMPLETED");
        assertThat(partial.text()).isEqualTo("Đơn hàng #" + order + " đã hoàn thành một phần.");
        assertThat(completedOne).noneMatch(e -> e.newStatus().equals("COMPLETED"));
        assertThat(delivered()).containsExactly(partial);
        assertThat(data.orderStatus(order)).isEqualTo("PARTIALLY_COMPLETED");

        act(STAFF_GOVAP, goVap, FulfillmentAction.PREPARE);
        act(STAFF_GOVAP, goVap, FulfillmentAction.PACK);
        clearInvocations(mailSender);
        int beforeSecondShip = published().size();

        act(STAFF_GOVAP, goVap, FulfillmentAction.SHIP, "TRK-" + goVap);

        List<OrderNotificationEvent> secondShip = publishedSince(beforeSecondShip);
        assertThat(secondShip).hasSize(1);
        assertThat(secondShip.getFirst().kind()).isEqualTo(OrderNotificationEvent.Kind.FULFILLMENT);
        assertThat(secondShip.getFirst().newStatus()).isEqualTo("SHIPPING");
        assertThat(secondShip.getFirst().text())
                .isEqualTo("Một phần đơn hàng #" + order + " đang được giao đến quý khách.");
        assertThat(delivered()).containsExactly(secondShip.getFirst());

        clearInvocations(mailSender);
        int beforeSecondComplete = published().size();

        act(STAFF_GOVAP, goVap, FulfillmentAction.COMPLETE_DELIVERY);

        List<OrderNotificationEvent> allDone = publishedSince(beforeSecondComplete);
        assertThat(allDone).hasSize(1);
        assertThat(allDone.getFirst().kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(allDone.getFirst().newStatus()).isEqualTo("COMPLETED");
        assertThat(allDone.getFirst().text()).isEqualTo("Đơn hàng #" + order + " đã hoàn thành.");
        assertThat(delivered()).containsExactly(allDone.getFirst());
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("OrderStatusWriter.persist and writeResolved each publish one ORDER_STATUS event")
    void statusWriterPersistAndWriteResolvedPublishEvents() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        long confirmOrder = data.onlinePickup("OS-THUDUC", SERUM, 1);
        clearInvocations(mailSender);
        int beforeConfirm = published().size();

        tx.executeWithoutResult(status -> {
            Order order = orderRepository.findByIdForUpdate(confirmOrder).orElseThrow();
            statusWriter.write(order, OrderStatus.CONFIRMED, null, "Thanh toán ONLINE thành công");
        });

        List<OrderNotificationEvent> confirmed = publishedSince(beforeConfirm);
        assertThat(confirmed).hasSize(1);
        OrderNotificationEvent confirmEvent = confirmed.getFirst();
        assertThat(confirmEvent.kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(confirmEvent.newStatus()).isEqualTo("CONFIRMED");
        assertThat(confirmEvent.orderId()).isEqualTo(confirmOrder);
        assertThat(confirmEvent.recipientEmail()).isEqualTo(ALICE);
        assertThat(confirmEvent.text()).isEqualTo("Đơn hàng #" + confirmOrder + " đã được xác nhận.");
        assertThat(delivered()).containsExactly(confirmEvent);
        assertThat(data.orderStatus(confirmOrder)).isEqualTo("CONFIRMED");

        long resolvedOrder = data.onlinePickup("OS-THUDUC", SERUM, 1);
        data.setOrderStatus(resolvedOrder, "NEEDS_ATTENTION");
        clearInvocations(mailSender);
        int beforeResolved = published().size();

        tx.executeWithoutResult(status -> {
            Order order = orderRepository.findByIdForUpdate(resolvedOrder).orElseThrow();
            statusWriter.writeResolved(order, OrderStatus.CONFIRMED, null, "Quản trị viên đã xử lý");
        });

        List<OrderNotificationEvent> resolved = publishedSince(beforeResolved);
        assertThat(resolved).hasSize(1);
        OrderNotificationEvent resolvedEvent = resolved.getFirst();
        assertThat(resolvedEvent.kind()).isEqualTo(OrderNotificationEvent.Kind.ORDER_STATUS);
        assertThat(resolvedEvent.newStatus()).isEqualTo("CONFIRMED");
        assertThat(resolvedEvent.text()).isEqualTo("Đơn hàng #" + resolvedOrder + " đã được xác nhận.");
        assertThat(delivered()).containsExactly(resolvedEvent);
        assertThat(data.orderStatus(resolvedOrder)).isEqualTo("CONFIRMED");
    }
}
