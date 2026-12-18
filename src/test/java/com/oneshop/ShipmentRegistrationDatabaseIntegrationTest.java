package com.oneshop;

import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.fulfillment.FulfillmentAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@TestPropertySource(properties = {"oneshop.shipping.mock-gateway-enabled=true",
        "oneshop.shipping.mock-webhook-secret=shipment-registration-test"})
class ShipmentRegistrationDatabaseIntegrationTest extends V3RegressionTestSupport {
    @Test
    void defaultMockRegistersCodAndRedeliveryRequiresFreshWaybill() {
        long id = cod();
        toStage(id, OrderFulfillmentStatus.SHIPPING);
        assertThat(count("""
                select count(*) from shipments s join orders o on s.order_id=o.order_id
                join order_fulfillments f on s.fulfillment_id=f.fulfillment_id
                where s.order_id=? and s.fulfillment_id=? and s.carrier='MOCK' and s.status='IN_TRANSIT'
                and s.tracking_code=f.tracking_code and s.cod_amount=o.total_amount and s.shipped_at=f.shipped_at
                """, id, part(id))).isOne();
        act(id, FulfillmentAction.FAIL_DELIVERY, "No answer");
        act(id, FulfillmentAction.REDELIVER);
        assertThatThrownBy(() -> act(id, FulfillmentAction.SHIP, "TRK-" + id))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> data.asStaff(staffForOrder(id),
                () -> staff.perform(part(id), FulfillmentAction.SHIP, "TRK-" + id, null)))
                .isInstanceOf(BadRequestException.class);
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo("PACKED");
        act(id, FulfillmentAction.SHIP, "RETRY-" + id);
        assertThat(count("select count(*) from shipments where fulfillment_id=?", part(id))).isEqualTo(2);
    }

    @Test
    void staffCanSelectEnabledCarrierForPaidOrderOrChooseManualTracking() throws Exception {
        long id = single(FulfillmentType.DELIVERY, PaymentMethod.ONLINE, true);
        toStage(id, OrderFulfillmentStatus.PACKED);
        String path = "/warehouse/fulfillments/" + part(id);
        String actor = staffForOrder(id);
        assertThat(getAs(actor, path).body()).contains("name=\"carrier\"", "value=\"MOCK\"")
                .doesNotContain("value=\"GHN\"");
        assertThat(postAs(actor, path + "/ship", "trackingCode=ABC&carrier=MOCK", true).statusCode()).isEqualTo(302);
        assertThat(count("select count(*) from shipments where order_id=? and tracking_code='ABC' and cod_amount=0",
                id)).isOne();
        act(id, FulfillmentAction.FAIL_DELIVERY, "No answer");
        act(id, FulfillmentAction.REDELIVER);
        assertThat(postAs(actor, path + "/ship", "trackingCode=XYZ&carrier=", true).statusCode()).isEqualTo(302);
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo("SHIPPING");
        assertThat(count("select count(*) from shipments where order_id=?", id)).isOne();
    }
}
