package com.oneshop;

import com.oneshop.dto.response.ImageUploadResult;
import com.oneshop.entity.OrderFulfillmentStatus;
import com.oneshop.service.CloudinaryService;
import com.oneshop.service.payment.OrderCancelRequestService;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static com.oneshop.FulfillmentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The return flow through the real HTTP stack: the Customer order page, the multipart request, the Administrator queue
 * and decisions, the Staff work list, and the guarantees that no other role, forged field or missing CSRF token can
 * request, decide or handle a return.
 */
class OrderReturnHttpDatabaseIntegrationTest extends V3RegressionTestSupport {

    @Autowired OrderCancelRequestService cancellations;

    @MockitoBean
    CloudinaryService cloudinary;

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void fakeUploads() {
        when(cloudinary.uploadImage(any(), anyString())).thenReturn(
                new ImageUploadResult("https://res.cloudinary.com/demo/image/upload/v1/returns/proof.jpg", "returns/proof"));
    }

    /** A COD delivery Order of one Store, delivered just now: COMPLETED. */
    private long delivered() {
        long order = cod();
        toStage(order, OrderFulfillmentStatus.COMPLETED);
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        return order;
    }

    private static String location(HttpResponse<String> response) {
        return response.headers().firstValue("Location").orElse("");
    }

    /** multipart/form-data POST with a CSRF token; {@code photos} files named {@code images}. */
    private HttpResponse<String> multipart(String email, String path, String reason, int photos, boolean csrf, String extraField)
            throws Exception {
        return multipart(email, path, reason, photos, csrf, extraField, true);
    }

    /** multipart/form-data POST with a CSRF token; {@code photos} files named {@code images}. */
    private HttpResponse<String> multipart(String email, String path, String reason, int photos, boolean csrf, String extraField,
                                            boolean withBank) throws Exception {
        String boundary = "----oneshop" + System.nanoTime();
        String cookie = cookie(email);
        String token = "";
        if (csrf) {
            var page = send("GET", "/", "", "Cookie", cookie);
            var matcher = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
            assertThat(matcher.find()).isTrue();
            token = matcher.group(1);
            String xsrf = page.headers().allValues("Set-Cookie").stream().filter(x -> x.startsWith("XSRF-TOKEN="))
                    .map(x -> x.split(";")[0]).findFirst().orElseThrow();
            cookie = cookie + "; " + xsrf;
        }
        StringBuilder body = new StringBuilder();
        body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"reasonCode\"\r\n\r\nCHANGED_MIND\r\n");
        long order = Long.parseLong(path.split("/")[2]);
        var line = jdbc.queryForMap("select order_item_id, quantity from order_items where order_id = ?", order);
        body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"quantity_")
                .append(line.get("order_item_id")).append("\"\r\n\r\n").append(line.get("quantity")).append("\r\n");
        if (reason != null) {
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"reason\"\r\n\r\n")
                    .append(reason).append("\r\n");
        }
        if (extraField != null) {
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"").append(extraField)
                    .append("\"\r\n\r\n999999\r\n");
        }
        if (withBank) {
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"refundBankName\"\r\n\r\nVietcombank\r\n");
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"refundAccountNumber\"\r\n\r\n0123456789\r\n");
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"refundAccountHolder\"\r\n\r\nPhạm Thu Hà\r\n");
        }
        if (csrf) {
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"_csrf\"\r\n\r\n")
                    .append(token).append("\r\n");
        }
        for (int i = 0; i < photos; i++) {
            body.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"images\"; filename=\"p")
                    .append(i).append(".jpg\"\r\nContent-Type: image/jpeg\r\n\r\nfakeimage\r\n");
        }
        body.append("--").append(boundary).append("--\r\n");
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Accept", "text/html")
                .header("Cookie", cookie).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private long returnOf(long order) {
        return jdbc.queryForObject("select return_id from order_returns where order_id = ?", Long.class, order);
    }

    @Test
    @DisplayName("RETH-1 COD: receipt and inspection precede manual refund")
    void fullFlow() throws Exception {
        long order = delivered();
        long storeProduct = jdbc.queryForObject("select store_product_id from order_items where order_id = ?", Long.class, order);
        int stock = jdbc.queryForObject("select quantity from store_products where store_product_id = ?", Integer.class, storeProduct);

        var page = getAs(ALICE, "/orders/" + order);
        assertThat(page.statusCode()).isEqualTo(200);
        assertThat(page.body()).contains("id=\"order-return\"", "id=\"return-start\"", "id=\"return-deadline\"", "7 ngày");
        var form = getAs(ALICE, "/orders/" + order + "/return");
        assertThat(form.statusCode()).isEqualTo(200);
        assertThat(form.body()).contains("id=\"return-form\"", "enctype=\"multipart/form-data\"", "name=\"images\"", "name=\"reason\"");

        var made = multipart(ALICE, "/orders/" + order + "/return", "Sản phẩm bị lỗi khi mở hộp", 2, true, null);
        assertThat(location(made)).endsWith("/orders/" + order + "?returned");
        long id = returnOf(order);
        assertThat(jdbc.queryForObject("select count(*) from order_return_images where return_id = ?", Integer.class, id)).isEqualTo(2);
        var waiting = getAs(ALICE, "/orders/" + order + "?returned");
        assertThat(waiting.body()).contains("data-return-status=\"REQUESTED\"", "Chờ quản trị viên duyệt", "Đã gửi yêu cầu trả hàng")
                .doesNotContain("id=\"return-start\"");
        assertThat(getAs(ALICE, "/orders/" + order + "/return").statusCode()).as("already asked: back to the order").isEqualTo(302);

        var queue = getAs(ADMIN, "/admin/returns");
        assertThat(queue.statusCode()).isEqualTo(200);
        assertThat(queue.body()).contains("data-return-id=\"" + id + "\"");
        var detail = getAs(ADMIN, "/admin/returns/" + id);
        assertThat(detail.body()).contains("id=\"return-approve\"", "id=\"return-reject\"", "Sản phẩm bị lỗi khi mở hộp");
        assertThat(getAs(ADMIN, "/admin/orders/" + order).body()).contains("id=\"order-return-link\"");
        assertThat(getAs(STAFF_WH, "/staff/returns").body()).doesNotContain("data-return-item=");

        try (var cs = new ReturnTestRole(jdbc, BOB, "CS_AGENT")) {
            String url = "/cs/returns/" + id;
            assertThat(getAs(BOB, "/cs/returns?status=REQUESTED").body())
                    .contains(url, "****6789").doesNotContain("0123456789");
            assertThat(getAs(BOB, url).body()).contains("****6789", url + "/approve", url + "/reject", "proof.jpg")
                    .doesNotContain("0123456789", "refundAmount", "netRefundAmount", "evidenceReference");
            assertThat(location(postAs(BOB, url + "/approve", "", true))).endsWith(url);
            assertThat(getAs(BOB, url).body()).doesNotContain(url + "/approve");
            assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order)).isZero();
        }
        var paid = getAs(ALICE, "/orders/" + order);
        assertThat(paid.body()).contains("data-return-status=\"APPROVED\"", "gửi hàng").doesNotContain("Hoàn tiền hàng trả lại");

        var work = getAs(STAFF_WH, "/staff/returns");
        assertThat(work.statusCode()).isEqualTo(200);
        assertThat(work.body()).contains("/receive", "Sản phẩm bị lỗi khi mở hộp");
        long item = jdbc.queryForObject("select return_item_id from order_return_items where return_id = ?", Long.class, id);
        String base = "/staff/returns/items/" + item;
        assertThat(location(postAs(STAFF_WH, base + "/receive", "", true))).endsWith("result=received");
        assertThat(getAs(STAFF_WH, "/staff/returns").body()).contains("SEALED", "OPENED", "DAMAGED");
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ?", Integer.class, order)).isZero();
        var restocked = postAs(STAFF_WH, base + "/inspect", "condition=SEALED&note=" + enc("Còn nguyên seal"), true);
        assertThat(location(restocked)).endsWith("/staff/returns?result=restocked");
        assertThat(jdbc.queryForObject("select quantity from store_products where store_product_id = ?", Integer.class, storeProduct))
                .isEqualTo(stock + jdbc.queryForObject("select quantity from order_items where order_id = ?", Integer.class, order));
        assertThat(jdbc.queryForObject("select status from order_returns where return_id = ?", String.class, id)).isEqualTo("INSPECTED");
        assertThat(jdbc.queryForObject("select status from payment_refunds where order_id = ?", String.class, order)).isEqualTo("MANUAL_REQUESTED");
        assertThat(getAs(ADMIN, "/admin/returns/" + id).body()).contains("name=\"evidenceReference\"");
        try (var promotedReviewer = new ReturnTestRole(jdbc, BOB, "ADMIN")) {
            assertThat(postAs(BOB, "/admin/returns/" + id + "/confirm", "evidenceReference=BANK-" + id, true)
                    .statusCode()).isEqualTo(403);
            assertThat(jdbc.queryForObject("select status from payment_refunds where order_id = ?", String.class, order))
                    .isEqualTo("MANUAL_REQUESTED");
        }
        assertThat(location(postAs(ADMIN, "/admin/returns/" + id + "/confirm", "evidenceReference=BANK-" + id, true)))
                .endsWith("?result=confirmed");
        assertThat(getAs(ALICE, "/orders/" + order).body()).contains("data-return-status=\"REFUNDED\"");
        assertThat(getAs(STAFF_WH, "/staff/returns?result=restocked").body()).contains("Đã nhập lại kho");
        assertThat(location(postAs(STAFF_WH, base + "/inspect", "condition=SEALED", true)))
                .endsWith("refused:RETURN_ALREADY_HANDLED");
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
    }

    @Test
    void csCanRejectReturnsButCannotHandleGoodsOrMoney() throws Exception {
        long order = delivered();
        multipart(ALICE, "/orders/" + order + "/return", "Sản phẩm không phù hợp", 1, true, null);
        long id = returnOf(order);
        String url = "/cs/returns/" + id;
        for (String actor : new String[]{ALICE, ADMIN, STAFF_WH, STAFF_THUDUC}) {
            for (String path : new String[]{"/cs/returns", url, "/cs/cancel-requests"}) {
                assertThat(getAs(actor, path).statusCode()).as(actor + path).isEqualTo(403);
            }
            assertThat(postAs(actor, url + "/approve", "", true).statusCode()).isEqualTo(403);
        }
        try (var cs = new ReturnTestRole(jdbc, BOB, "CS_AGENT")) {
            for (String path : new String[]{"/staff/returns/items/1/receive", "/staff/returns/items/1/inspect",
                    "/warehouse/returns/items/1/receive", "/warehouse/returns/items/1/inspect",
                    "/admin/orders/1/fulfillments/1/undeliverable", "/admin/payments/1/real-refunds/1/confirm",
                    "/admin/returns/" + id + "/confirm"}) {
                assertThat(postAs(BOB, path, "condition=SEALED&evidenceReference=BANK", true).statusCode())
                        .as(path).isEqualTo(403);
            }
            assertThat(postAs(BOB, url + "/reject", "note=Missing+proof", false).statusCode()).isEqualTo(403);
            assertThat(location(postAs(BOB, url + "/reject", "note=Missing+proof", true))).endsWith(url);
            assertThat(jdbc.queryForObject("select status from order_returns where return_id = ?", String.class, id))
                    .isEqualTo("REJECTED");
        }
    }

    @Test
    void csApprovesOnlyOfflineUnpaidAndCanRejectPaidOnline() throws Exception {
        long paid = online();
        settle(paid, true);
        toStage(paid, OrderFulfillmentStatus.PREPARING);
        long offline = cod();
        toStage(offline, OrderFulfillmentStatus.PREPARING);
        String queue = "/cs/cancel-requests";
        String onlinePath = queue + "/" + cancellations.request(ALICE, paid, null).id();
        String codPath = queue + "/" + cancellations.request(ALICE, offline, null).id();
        try (var cs = new ReturnTestRole(jdbc, BOB, "CS_AGENT")) {
            assertThat(getAs(BOB, queue).body()).contains(onlinePath + "/reject", codPath + "/approve")
                    .doesNotContain(onlinePath + "/approve");
            assertThat(postAs(BOB, onlinePath + "/approve", "paymentMethod=COD&paymentStatus=UNPAID", true)
                    .statusCode()).isEqualTo(403);
            assertThat(location(postAs(BOB, onlinePath + "/reject", "", true))).endsWith(queue);
            assertThat(location(postAs(BOB, codPath + "/approve", "", true))).endsWith(queue);
            assertThat(data.orderStatus(offline)).isEqualTo("CANCELLED");
            assertThat(data.orderStatus(paid)).isEqualTo("PROCESSING");
            assertThat(jdbc.queryForObject("select status from order_cancel_requests where order_id = ?", String.class, paid))
                    .isEqualTo("REJECTED");
            assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id in (?, ?)",
                    Integer.class, paid, offline)).isZero();
        }
    }

    @Test
    @DisplayName("RETH-2 access control: only the owner asks, only an Admin decides, only assigned Staff handle; forged fields and a missing CSRF token change nothing")
    void accessControl() throws Exception {
        long order = delivered();
        String url = "/orders/" + order + "/return";

        assertThat(getAs(BOB, url).statusCode()).as("somebody else's Order").isEqualTo(404);
        assertThat(multipart(BOB, url, "Đơn của người khác", 1, true, null).statusCode()).isIn(302, 404);
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isZero();
        assertThat(getAs(STAFF_THUDUC, url).statusCode()).isEqualTo(403);
        assertThat(getAs(ADMIN, url).statusCode()).isEqualTo(403);
        assertThat(getAs(null, url).statusCode()).isIn(302, 401, 403);
        assertThat(multipart(ALICE, url, "Thiếu CSRF", 1, false, null).statusCode()).as("no CSRF").isEqualTo(403);
        assertThat(location(multipart(ALICE, url, "Thiếu ảnh minh chứng", 0, true, null))).endsWith(url + "?error=images");
        assertThat(location(multipart(ALICE, url, "ok", 1, true, null))).endsWith(url + "?error=reason");
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isZero();

        // forged amount / status in the form are ignored: the amount is the goods value, the status starts REQUESTED
        assertThat(location(multipart(ALICE, url, "Sản phẩm bị lỗi khi mở hộp", 1, true, "refundAmount"))).endsWith("?returned");
        long id = returnOf(order);
        assertThat(jdbc.queryForObject("select status from order_returns where return_id = ?", String.class, id)).isEqualTo("REQUESTED");
        assertThat(jdbc.queryForObject("select refund_amount from order_returns where return_id = ?", java.math.BigDecimal.class, id))
                .isEqualByComparingTo(jdbc.queryForObject("select sum(subtotal) from order_items where order_id = ?", java.math.BigDecimal.class, order));

        for (String who : new String[] {STAFF_THUDUC, ALICE, BOB}) {
            assertThat(postAs(who, "/admin/returns/" + id + "/approve", "", true).statusCode()).as(who).isEqualTo(403);
            assertThat(getAs(who, "/admin/returns").statusCode()).as(who + " queue").isEqualTo(403);
        }
        assertThat(postAs(ADMIN, "/admin/returns/" + id + "/approve", "", false).statusCode()).as("no CSRF").isEqualTo(403);
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ? and component = 'RETURN'",
                Integer.class, order)).isZero();

        assertThat(location(postAs(ADMIN, "/admin/returns/" + id + "/approve", "amount=1&status=REJECTED&orderStatus=CANCELLED", true)))
                .endsWith("?result=approved");
        long item = jdbc.queryForObject("select return_item_id from order_return_items where return_id = ?", Long.class, id);
        for (String who : new String[] {ALICE, ADMIN}) {
            assertThat(postAs(who, "/staff/returns/items/" + item + "/receive", "", true).statusCode()).as(who).isEqualTo(403);
        }
        assertThat(getAs(ALICE, "/staff/returns").statusCode()).isEqualTo(403);
        // Store roles no longer handle returns through the /staff alias: refused without touching anything
        assertThat(postAs(STAFF_GOVAP, "/staff/returns/items/" + item + "/receive", "", true).statusCode()).isEqualTo(403);
        assertThat(postAs(STAFF_GOVAP, "/warehouse/returns/items/" + item + "/receive", "", true).statusCode()).isEqualTo(403);
        assertThat(getAs(STAFF_GOVAP, "/staff/returns").statusCode()).isEqualTo(403);
        assertThat(jdbc.queryForObject("select disposition from order_return_items where return_item_id = ?", String.class, item))
                .isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select count(*) from payment_refunds where order_id = ? and component = 'RETURN'",
                Integer.class, order)).isZero();
    }

    @Test
    @DisplayName("RETH-4 COD/PayOS manual return: the form collects bank details, stores them on return and refund, and admin lists show the account masked")
    void manualReturnCapturesAndMasksBankAccount() throws Exception {
        long order = delivered();
        var form = getAs(ALICE, "/orders/" + order + "/return");
        assertThat(form.statusCode()).isEqualTo(200);
        assertThat(form.body()).contains("name=\"refundBankName\"", "name=\"refundAccountNumber\"",
                "name=\"refundAccountHolder\"");

        var missing = multipart(ALICE, "/orders/" + order + "/return", "Sản phẩm bị lỗi khi mở hộp", 1, true, null, false);
        assertThat(location(missing)).endsWith("/return?error=bank");
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isZero();

        var made = multipart(ALICE, "/orders/" + order + "/return", "Sản phẩm bị lỗi khi mở hộp", 1, true, null, true);
        assertThat(location(made)).endsWith("/orders/" + order + "?returned");
        long id = returnOf(order);
        var stored = jdbc.queryForMap("select refund_bank_name, refund_account_number, refund_account_holder "
                + "from order_returns where return_id = ?", id);
        assertThat(stored.get("refund_bank_name")).isEqualTo("Vietcombank");
        assertThat(stored.get("refund_account_number")).isEqualTo("0123456789");
        assertThat(stored.get("refund_account_holder")).isEqualTo("Phạm Thu Hà");

        var queue = getAs(ADMIN, "/admin/returns");
        assertThat(queue.statusCode()).isEqualTo(200);
        assertThat(queue.body()).contains("data-return-id=\"" + id + "\"", "****6789", "Vietcombank")
                .doesNotContain("0123456789");
        var detail = getAs(ADMIN, "/admin/returns/" + id);
        assertThat(detail.body()).contains("0123456789", "Vietcombank", "Phạm Thu Hà");

        assertThat(location(postAs(ADMIN, "/admin/returns/" + id + "/approve", "", true))).endsWith("?result=approved");
        long item = jdbc.queryForObject("select return_item_id from order_return_items where return_id = ?", Long.class, id);
        assertThat(location(postAs(STAFF_WH, "/staff/returns/items/" + item + "/receive", "", true))).endsWith("result=received");
        assertThat(location(postAs(STAFF_WH, "/staff/returns/items/" + item + "/inspect", "condition=SEALED", true)))
                .endsWith("/staff/returns?result=restocked");
        var refund = jdbc.queryForMap("select refund_bank_name, refund_account_number, refund_account_holder, status "
                + "from payment_refunds where order_id = ?", order);
        assertThat(refund.get("status")).isEqualTo("MANUAL_REQUESTED");
        assertThat(refund.get("refund_bank_name")).isEqualTo("Vietcombank");
        assertThat(refund.get("refund_account_number")).isEqualTo("0123456789");
        assertThat(refund.get("refund_account_holder")).isEqualTo("Phạm Thu Hà");
    }

    @Test
    @DisplayName("RETH-3 after 7 days the order page says so, offers no way to start, and a forced POST is refused")
    void windowOverHttp() throws Exception {
        long order = delivered();
        jdbc.update("update order_fulfillments set completed_at = date_sub(current_timestamp(6), interval 8 day) where order_id = ?", order);

        var page = getAs(ALICE, "/orders/" + order);
        assertThat(page.body()).contains("id=\"return-blocked\"", "Đã quá 7 ngày").doesNotContain("id=\"return-start\"");
        assertThat(getAs(ALICE, "/orders/" + order + "/return").body()).contains("id=\"return-blocked\"").doesNotContain("id=\"return-form\"");
        assertThat(location(multipart(ALICE, "/orders/" + order + "/return", "Quá hạn nhưng vẫn gửi", 1, true, null)))
                .endsWith("/return?error=refused");
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order)).isZero();
    }
}
