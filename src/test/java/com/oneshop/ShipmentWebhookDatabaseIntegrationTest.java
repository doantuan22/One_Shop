package com.oneshop;

import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.service.fulfillment.FulfillmentAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.test.context.TestPropertySource;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Callable;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.reset;

@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@TestPropertySource(properties = {"oneshop.shipping.mock-gateway-enabled=true",
        "oneshop.shipping.mock-webhook-secret=shipment-registration-test"})
class ShipmentWebhookDatabaseIntegrationTest extends V3RegressionTestSupport {
    private static final String PATH = "/api/shipping/mock/webhook";
    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void badSignatureTamperingAndMalformedPayloadNeverWrite() throws Exception {
        long id = shipped();
        String body = event(id, "untrusted", "DELIVERED");
        var before = state(id);
        assertThat(post(PATH, body, "bad")).isEqualTo(401);
        assertThat(post(PATH, body + " ", sign(body))).isEqualTo(401);
        assertThat(send("{")).isEqualTo(400);
        assertThat(post(PATH + "/other", body, sign(body))).isEqualTo(403);
        assertThat(state(id)).isEqualTo(before);
        assertThat(journal(id)).isZero();
        assertThat(shipment(id)).isEqualTo("IN_TRANSIT");
    }

    @Test
    void unknownTrackingCanRetryAfterRegistration() throws Exception {
        long id = cod();
        String body = event(id, "early", "DELIVERED");
        assertThat(send(body)).isEqualTo(404);
        assertThat(journal(id)).isZero();
        toStage(id, OrderFulfillmentStatus.SHIPPING);
        assertThat(send(body)).isEqualTo(200);
        assertThat(data.successfulPayments(id)).isOne();
    }

    @Test
    void concurrentDuplicatesAndRepeatedDeliveryCollectCodOnce() throws Exception {
        long id = shipped();
        String body = event(id, "delivery", "DELIVERED");
        long history = data.fulfillmentHistory(part(id));
        Callable<Void> deliver = () -> {
            assertThat(send(body)).isEqualTo(200);
            return null;
        };
        assertThat(race(deliver, deliver)).containsExactly("ok", "ok");
        assertThat(data.successfulPayments(id)).isOne();
        assertThat(send(body)).isEqualTo(200);
        assertThat(journal(id)).isOne();
        assertThat(send(event(id, "second", "DELIVERED"))).isEqualTo(200);
        assertThat(send(event(id, "late", "FAILED"))).isEqualTo(200);
        assertThat(data.fulfillmentHistory(part(id))).isEqualTo(history + 1);
        assertThat(shipment(id)).isEqualTo("DELIVERED");
        assertThat(data.orderStatus(id)).isEqualTo("COMPLETED");
        assertThat(data.successfulPayments(id)).isOne();
    }

    @Test
    void failedAttemptCannotCompleteRedeliveryOrRegressTracking() throws Exception {
        long id = shipped();
        assertThat(send(event(id, "out", "OUT_FOR_DELIVERY"))).isEqualTo(200);
        assertThat(send(event(id, "older", "IN_TRANSIT"))).isEqualTo(200);
        assertThat(shipment(id)).isEqualTo("OUT_FOR_DELIVERY");
        assertThat(send(event(id, "failed", "FAILED"))).isEqualTo(200);
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo("FAILED");
        act(id, FulfillmentAction.REDELIVER);
        act(id, FulfillmentAction.SHIP, "NEW-" + id);
        assertThat(send(event(id, "stale", "DELIVERED"))).isEqualTo(200);
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo("SHIPPING");
        assertThat(shipment(id)).isEqualTo("FAILED");
        assertThat(data.successfulPayments(id)).isZero();
    }

    @Test
    void staleActiveWaybillAfterManualFailureIsJournalOnly() throws Exception {
        long id = shipped();
        act(id, FulfillmentAction.FAIL_DELIVERY, "No answer");
        act(id, FulfillmentAction.REDELIVER);
        act(id, FulfillmentAction.SHIP, "NEW-" + id);
        assertThat(send(event(id, "old", "DELIVERED"))).isEqualTo(200);
        assertThat(journal(id)).isOne();
        assertThat(shipment(id)).isEqualTo("IN_TRANSIT");
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo("SHIPPING");
        assertThat(data.successfulPayments(id)).isZero();
    }

    @Test
    void carrierReturnDoesNotInspectOrRestock() throws Exception {
        long id = shipped();
        jdbc.update("update order_fulfillments set max_delivery_attempts=1 where fulfillment_id=?", part(id));
        assertThat(send(event(id, "failure", "FAILED"))).isEqualTo(200);
        assertThat(data.fulfillmentStatus(part(id))).isEqualTo("RETURNING");
        var before = state(id);
        assertThat(send(event(id, "back", "RETURNED"))).isEqualTo(200);
        assertThat(shipment(id)).isEqualTo("RETURNED");
        assertThat(state(id)).isEqualTo(before);
    }

    @Test
    void paymentFailureRollsBackJournalAndAllowsRetry() throws Exception {
        long id = shipped();
        String body = event(id, "retry", "DELIVERED");
        inject("PAYMENT_SAVE");
        try {
            assertThat(send(body)).isGreaterThanOrEqualTo(400);
        } finally {
            reset(paymentRows);
        }
        assertThat(journal(id)).isZero();
        assertThat(data.successfulPayments(id)).isZero();
        assertThat(shipment(id)).isEqualTo("IN_TRANSIT");
        assertThat(send(body)).isEqualTo(200);
        assertThat(data.successfulPayments(id)).isOne();
    }

    private long shipped() {
        long id = cod();
        toStage(id, OrderFulfillmentStatus.SHIPPING);
        return id;
    }

    private long journal(long id) {
        return count("select count(*) from shipment_events where tracking_code=?", "TRK-" + id);
    }

    private String shipment(long id) {
        return jdbc.queryForObject("select status from shipments where tracking_code=?", String.class, "TRK-" + id);
    }

    private String event(long id, String key, String status) {
        return """
                {"externalEventId":"%s-%d", "trackingCode":"TRK-%d", "status":"%s"}
                """.formatted(key, id, id, status);
    }

    private String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("shipment-registration-test".getBytes(UTF_8), mac.getAlgorithm()));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(UTF_8)));
    }

    private int send(String body) throws Exception {
        return post(PATH, body, sign(body));
    }

    private int post(String path, String body, String signature) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                .header("X-Mock-Signature", signature).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
