package com.oneshop.config;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static com.oneshop.config.V3SchemaCompatibilityVerifier.*;

class V3SchemaCompatibilityVerifierTest {
    private List<KeyColumn> valid() {
        return List.of(new KeyColumn("UX_reviews_legacy_user_product","legacy_user_id","(case when (`order_item_id` is null) then `user_id` else NULL end)"),
                new KeyColumn("UX_reviews_legacy_user_product","legacy_product_id","(case when (`order_item_id` is null) then `product_id` else NULL end)"),
                new KeyColumn("UX_reviews_order_item","order_item_id",""));
    }
    @Test void acceptsCanonicalReviewKeys(){assertThatCode(()->requireCompatible(valid())).doesNotThrowAnyException();}
    @Test void refusesMissingMigration(){assertThatThrownBy(()->requireCompatible(List.of())).isInstanceOf(IllegalStateException.class);}
    @Test void refusesRetainedObsoleteGlobalKey(){
        var keys=new ArrayList<>(valid());
        keys.add(new KeyColumn("UQ_reviews_user_product","user_id",""));
        assertThatThrownBy(()->requireCompatible(keys)).isInstanceOf(IllegalStateException.class);
    }
    @Test void refusesWrongGeneratedPredicateOrUnconditionalGlobalKey(){
        for (var key : List.of(new KeyColumn("UX_reviews_legacy_user_product","legacy_user_id",
                "(case when (`order_item_id` is not null) then `user_id` else NULL end)"),
                new KeyColumn("UX_reviews_legacy_user_product","user_id",""))) {
            var keys=new ArrayList<>(valid());
            keys.set(0,key);
            assertThatThrownBy(()->requireCompatible(keys)).isInstanceOf(IllegalStateException.class);
        }
    }
    @Test void refusesWrongOrderItemColumn(){
        var keys=new ArrayList<>(valid());
        keys.set(2,new KeyColumn("UX_reviews_order_item","user_id",""));
        assertThatThrownBy(()->requireCompatible(keys)).isInstanceOf(IllegalStateException.class);
    }

    @Test void acceptsAndValidatesP2BatchKeys() {
        var validBatch = List.of(
                new KeyColumn("UQ_spb_sp_lot_condition", "store_product_id", ""),
                new KeyColumn("UQ_spb_sp_lot_condition", "lot_no", ""),
                new KeyColumn("UQ_spb_sp_lot_condition", "batch_condition", ""));
        assertThatCode(() -> requireBatchCompatible(validBatch)).doesNotThrowAnyException();
        assertThatThrownBy(() -> requireBatchCompatible(List.of())).isInstanceOf(IllegalStateException.class);
    }

    @Test void acceptsAndValidatesP2CodBlacklistKeys() {
        var validCod = List.of(
                new KeyColumn("UX_cod_blacklist_phone_only", "phone_only",
                        "(case when (`address_hash` is null) then `phone` else NULL end)"),
                new KeyColumn("UX_cod_blacklist_address_only", "address_only",
                        "(case when (`phone` is null) then `address_hash` else NULL end)"),
                new KeyColumn("UX_cod_blacklist_phone_address", "phone", ""),
                new KeyColumn("UX_cod_blacklist_phone_address", "address_hash", ""));
        assertThatCode(() -> requireCodBlacklistCompatible(validCod)).doesNotThrowAnyException();

        var wrongPredicate = new ArrayList<>(validCod);
        wrongPredicate.set(0, new KeyColumn("UX_cod_blacklist_phone_only", "phone_only",
                "(case when (`address_hash` is not null) then `phone` else NULL end)"));
        assertThatThrownBy(() -> requireCodBlacklistCompatible(wrongPredicate)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requireCodBlacklistCompatible(List.of())).isInstanceOf(IllegalStateException.class);
    }

    @Test void acceptsAndValidatesP2ShipmentAndWebhookIdempotencyKeys() {
        var validShipments = List.of(
                new KeyColumn("UX_shipments_carrier_tracking", "carrier", ""),
                new KeyColumn("UX_shipments_carrier_tracking", "tracking_code", ""));
        var validEvents = List.of(
                new KeyColumn("UQ_shipment_events_carrier_ext_id", "carrier", ""),
                new KeyColumn("UQ_shipment_events_carrier_ext_id", "external_event_id", ""));
        assertThatCode(() -> requireShipmentCompatible(validShipments, validEvents)).doesNotThrowAnyException();
        assertThatThrownBy(() -> requireShipmentCompatible(List.of(), validEvents))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> requireShipmentCompatible(validShipments, List.of()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void requiresDeliveryModeColumnOnOrdersAndFulfillments() {
        assertThatCode(() -> requireColumnsPresent("orders",
                List.of("discount_amount", "promotion_code", "goods_subtotal", "delivery_mode"),
                "discount_amount", "promotion_code", "goods_subtotal", "delivery_mode"))
                .doesNotThrowAnyException();
        assertThatCode(() -> requireColumnsPresent("order_fulfillments",
                List.of("delivery_mode"), "delivery_mode"))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> requireColumnsPresent("orders",
                List.of("discount_amount", "promotion_code", "goods_subtotal"),
                "discount_amount", "promotion_code", "goods_subtotal", "delivery_mode"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("orders.delivery_mode");
        assertThatThrownBy(() -> requireColumnsPresent("order_fulfillments",
                List.of("fulfillment_type"), "delivery_mode"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("order_fulfillments.delivery_mode");
    }
}
