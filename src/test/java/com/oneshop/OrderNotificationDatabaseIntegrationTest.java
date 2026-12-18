package com.oneshop;

import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import com.oneshop.service.notification.OrderNotificationEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import java.util.List;

import static com.oneshop.FulfillmentFixtures.ALICE;
import static com.oneshop.FulfillmentFixtures.SERUM;
import static com.oneshop.FulfillmentFixtures.STAFF_THUDUC;
import static com.oneshop.FulfillmentFixtures.STAFF_WH;
import static com.oneshop.FulfillmentFixtures.WH_HCM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
        assertThat(added.getFirst().orderId()).isEqualTo(order);
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
    }
}
