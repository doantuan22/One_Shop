package com.oneshop.config;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/** Read-only checks for MySQL constraints and operational tables not validated by Hibernate. */
@Component
@Profile("!test")
public class V3SchemaCompatibilityVerifier implements SmartInitializingSingleton {
    record KeyColumn(String name, String column, String expression) { }
    private final JdbcTemplate jdbc;

    public V3SchemaCompatibilityVerifier(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void afterSingletonsInstantiated() {
        requireCompatible(uniqueKeys("reviews"));
        requireTables("order_returns", "order_return_images", "order_return_items",
                "promotions", "promotion_usages", "payment_provider_events", "order_cancel_requests",
                "store_product_batches", "cod_blacklist", "order_otp_verifications",
                "shipments", "shipment_events", "order_internal_notes", "customer_fraud_flags",
                "product_groups", "product_options", "product_option_values", "product_variant_values");
        requireColumns("products", "group_id", "variant_key", "variant_label");
        requireColumns("orders", "discount_amount", "promotion_code", "goods_subtotal", "delivery_mode");
        requireColumns("order_fulfillments", "delivery_mode");
        requireColumns("stores", "express_delivery_enabled");
        requireColumns("order_items", "discount_amount");
        requireColumns("inventory_movements", "batch_id");
        requireColumns("payments", "provider", "provider_order_code", "provider_link_id", "checkout_url",
                "provider_status", "provider_amount_paid", "provider_reference", "provider_paid_at",
                "expires_at", "last_synced_at", "collected_by_user_id", "committed_refund_total");
        requireColumns("payment_refunds", "evidence_reference", "processed_by_user_id", "processed_at", "processed_note");

        var payments = uniqueKeys("payments");
        requireCompositeKey(payments, "UX_payments_provider_order_code", "provider", "provider_order_code");
        requireSingleKey(payments, "UX_payments_provider_link", "provider_link_id");
        requireConditionalKey(payments, "UX_payments_one_pending", "order_id", "status='PENDING'");
        var refunds = uniqueKeys("payment_refunds");
        requireSingleKey(refunds, "UX_payment_refunds_evidence", "evidence_reference");
        requireConditionalKey(refunds, "UX_payment_refunds_goods", "fulfillment_id", "component='GOODS'");
        requireConditionalKey(refunds, "UX_payment_refunds_shipping", "order_id", "component='SHIPPING'");
        requireConditionalKey(refunds, "UX_payment_refunds_whole", "payment_id", "component='WHOLE_ORDER'");
        requireConditionalKey(refunds, "UX_payment_refunds_return", "return_id", "component='RETURN'");
        var cancelRequests = uniqueKeys("order_cancel_requests");
        requireConditionalKey(cancelRequests, "UX_order_cancel_requests_pending", "order_id",
                "status='CANCEL_REQUESTED'");
        requireBatchCompatible(uniqueKeys("store_product_batches"));
        requireCodBlacklistCompatible(uniqueKeys("cod_blacklist"));
        requireShipmentCompatible(uniqueKeys("shipments"), uniqueKeys("shipment_events"));
    }

    private void requireTables(String... names) {
        var tables = jdbc.queryForList("""
                select table_name from information_schema.tables
                where table_schema=database() and table_type='BASE TABLE'
                """, String.class);
        for (String name : names) if (!tables.contains(name)) throw missing(name);
    }

    private void requireColumns(String table, String... names) {
        var columns = jdbc.queryForList("""
                select column_name from information_schema.columns
                where table_schema=database() and table_name=?
                """, String.class, table);
        requireColumnsPresent(table, columns, names);
    }

    static void requireColumnsPresent(String table, List<String> columns, String... names) {
        for (String name : names) if (!columns.contains(name)) throw missing(table + "." + name);
    }

    private List<KeyColumn> uniqueKeys(String table) {
        return jdbc.query("""
                select s.index_name, s.column_name, c.generation_expression
                from information_schema.statistics s
                left join information_schema.columns c using (table_schema, table_name, column_name)
                where s.table_schema=database() and s.table_name=? and s.non_unique=0
                order by s.index_name, s.seq_in_index
                """, (rs, n) -> new KeyColumn(rs.getString(1), rs.getString(2), rs.getString(3)), table);
    }

    private static List<KeyColumn> named(List<KeyColumn> keys, String name) {
        return keys.stream().filter(k -> name.equalsIgnoreCase(k.name())).toList();
    }

    private static void requireSingleKey(List<KeyColumn> keys, String name, String column) {
        var parts = named(keys, name);
        if (parts.size() != 1 || !column.equals(parts.getFirst().column())) throw missing(name);
    }

    private static void requireCompositeKey(List<KeyColumn> keys, String name, String... columns) {
        var parts = named(keys, name);
        if (!parts.stream().map(KeyColumn::column).toList().equals(List.of(columns))) throw missing(name);
    }

    private static void requireConditionalKey(List<KeyColumn> keys, String name, String column, String condition) {
        var parts = named(keys, name);
        if (parts.size() != 1 || !generated(parts.getFirst(), column, condition)) throw missing(name);
    }

    static void requireBatchCompatible(List<KeyColumn> keys) {
        requireCompositeKey(keys, "UQ_spb_sp_lot_condition", "store_product_id", "lot_no", "batch_condition");
    }

    static void requireCodBlacklistCompatible(List<KeyColumn> keys) {
        requireConditionalKey(keys, "UX_cod_blacklist_phone_only", "phone", "address_hash is null");
        requireConditionalKey(keys, "UX_cod_blacklist_address_only", "address_hash", "phone is null");
        requireCompositeKey(keys, "UX_cod_blacklist_phone_address", "phone", "address_hash");
    }

    static void requireShipmentCompatible(List<KeyColumn> shipmentKeys, List<KeyColumn> eventKeys) {
        requireCompositeKey(shipmentKeys, "UX_shipments_carrier_tracking", "carrier", "tracking_code");
        requireCompositeKey(eventKeys, "UQ_shipment_events_carrier_ext_id", "carrier", "external_event_id");
    }

    static void requireCompatible(List<KeyColumn> keys) {
        requireSingleKey(keys, "UX_reviews_order_item", "order_item_id");
        var legacy = named(keys, "UX_reviews_legacy_user_product");
        if (!named(keys, "UQ_reviews_user_product").isEmpty() || legacy.size() != 2
                || !generated(legacy.get(0), "user_id", "order_item_id is null")
                || !generated(legacy.get(1), "product_id", "order_item_id is null")) {
            throw missing("review uniqueness for legacy purchases");
        }
    }

    private static boolean generated(KeyColumn key, String column, String condition) {
        if (key.expression() == null) return false;
        // MySQL adds identifier quotes, grouping parentheses and character-set introducers.
        String expression = key.expression().toLowerCase(Locale.ROOT).replace("\\'", "'").replace("_utf8mb4'", "'")
                .replaceAll("[`()\\s]", "");
        String predicate = condition.toLowerCase(Locale.ROOT).replace(" ", "");
        return expression.equals("casewhen" + predicate + "then" + column + "elsenullend");
    }

    private static IllegalStateException missing(String requirement) {
        return new IllegalStateException("V3 schema prerequisite missing: " + requirement
                + ". Check database/schema/01_schema.sql and database/migrations. No migration was executed automatically.");
    }
}
