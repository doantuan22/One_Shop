package com.oneshop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.payment.timeout-worker-enabled=false"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class SeedGuardV3CleanupDatabaseIntegrationTest {

    private static final String[] P2_TABLES = {
            "store_product_batches",
            "inventory_movements",
            "cod_blacklist",
            "order_otp_verifications",
            "shipments",
            "shipment_events",
            "order_internal_notes",
            "customer_fraud_flags"
    };

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void restoreRemovesSeededNullableParentAndMismatchedRowsFromP2Tables() {
        SeedGuardV3 guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run against an isolated oneshop*_test database");
        guard.remember();
        try {
            Map<String, Long> before = p2Counts();
            long storeProductId = jdbc.queryForObject("select min(store_product_id) from store_products", Long.class);
            long userId = jdbc.queryForObject("select min(user_id) from users", Long.class);
            long orderId = jdbc.queryForObject("select min(order_id) from orders", Long.class);
            long fulfillmentId = jdbc.queryForObject(
                    "select min(fulfillment_id) from order_fulfillments where order_id = ?", Long.class, orderId);
            long otherFulfillmentId = jdbc.queryForObject(
                    "select min(fulfillment_id) from order_fulfillments where order_id <> ?", Long.class, orderId);

            jdbc.update("insert into store_product_batches (store_product_id, lot_no, expiry_date, qty) "
                    + "values (?, 'S1B-LOT', date_add(curdate(), interval 1 year), 5)", storeProductId);
            long batchId = jdbc.queryForObject("select max(batch_id) from store_product_batches", Long.class);
            jdbc.update("insert into inventory_movements (store_product_id, batch_id, type, quantity_change, "
                            + "quantity_before, quantity_after, staff_id) values (?, ?, 'STOCK_ADJUST', 1, 0, 1, ?)",
                    storeProductId, batchId, userId);

            jdbc.update("insert into cod_blacklist (phone, reason, created_by) values ('0999999999', 's1b', ?)",
                    userId);
            jdbc.update("insert into order_otp_verifications (checkout_ref, phone, code_hash, expires_at) "
                    + "values ('s1b-checkout-ref', '0911111111', 's1b-hash', now() + interval 10 minute)");
            jdbc.update("insert into shipments (order_id, fulfillment_id, carrier, tracking_code) "
                    + "values (?, ?, 'MOCK', 'S1B-TRACK-1')", orderId, fulfillmentId);
            long shipmentId = jdbc.queryForObject("select max(shipment_id) from shipments", Long.class);
            jdbc.update("insert into shipment_events (shipment_id, carrier, external_event_id, carrier_status) "
                    + "values (?, 'MOCK', 's1b-evt-1', 'CREATED')", shipmentId);
            jdbc.update("insert into shipment_events (shipment_id, carrier, external_event_id, carrier_status) "
                    + "values (null, 'MOCK', 's1b-evt-null', 'CREATED')");
            jdbc.update("insert into order_internal_notes (order_id, author_user_id, note) "
                    + "values (?, ?, 's1b note')", orderId, userId);
            jdbc.update("insert into customer_fraud_flags (user_id, order_id, flag_type, note, flagged_by_user_id) "
                    + "values (?, null, 'OTHER', 's1b flag', ?)", userId, userId);
            // The schema has separate FKs to orders and order_fulfillments, not a composite pair check.
            jdbc.update("insert into shipments (order_id, fulfillment_id, carrier, tracking_code) "
                    + "values (?, ?, 'MOCK', 'S1B-TRACK-MISMATCH')", orderId, otherFulfillmentId);

            Map<String, Long> inserted = p2Counts();
            assertThat(inserted.get("store_product_batches")).isEqualTo(before.get("store_product_batches") + 1);
            assertThat(inserted.get("inventory_movements")).isEqualTo(before.get("inventory_movements") + 1);
            assertThat(inserted.get("cod_blacklist")).isEqualTo(before.get("cod_blacklist") + 1);
            assertThat(inserted.get("order_otp_verifications"))
                    .isEqualTo(before.get("order_otp_verifications") + 1);
            assertThat(inserted.get("shipments")).isEqualTo(before.get("shipments") + 2);
            assertThat(inserted.get("shipment_events")).isEqualTo(before.get("shipment_events") + 2);
            assertThat(inserted.get("order_internal_notes")).isEqualTo(before.get("order_internal_notes") + 1);
            assertThat(inserted.get("customer_fraud_flags")).isEqualTo(before.get("customer_fraud_flags") + 1);

            guard.restore();
            assertThat(p2Counts()).isEqualTo(before);
        } finally {
            guard.restore();
        }
    }

    private Map<String, Long> p2Counts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : P2_TABLES) {
            counts.put(table, jdbc.queryForObject("select count(*) from " + table, Long.class));
        }
        return counts;
    }
}
