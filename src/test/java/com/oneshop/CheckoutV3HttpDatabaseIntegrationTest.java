package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * V3 checkout end to end through HTTP on the real MySQL: real Tomcat (security filters, CSRF, form binding,
 * SiteMesh, Thymeleaf with real data), requests made the way a browser makes them.
 *
 * <p>These tests commit; {@link SeedGuardV3} puts the test database back. Only against a {@code *_test} database.
 * The {@code oneshop.checkout.*} properties are TEST-ONLY switches (see {@link CheckoutV3DatabaseIntegrationTest}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class CheckoutV3HttpDatabaseIntegrationTest {

    private static final String SEED_PASSWORD = "OneShop@123";
    private static final String ALICE = "khachhang1@example.com";
    private static final String FORM = "application/x-www-form-urlencoded";

    @LocalServerPort
    private int port;

    @Autowired
    private CartService cartService;
    @Autowired
    private CartRepository cartRepository;
    @Autowired
    private CartItemRepository cartItemRepository;
    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private StoreRepository storeRepository;
    @Autowired
    private JdbcTemplate jdbc;

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, String> tokens = new HashMap<>();
    private SeedGuardV3 guard;
    private boolean remembered;

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=oneshop_test");
        guard.remember();
        remembered = true;
        CodTestFixtures.ensurePriorCod(jdbc, ALICE);
        CodTestFixtures.ensurePriorCod(jdbc, "khachhang2@example.com");
    }

    @AfterEach
    void restore() {
        if (remembered) {
            guard.restore();
        }
    }

    // ------------------------------------------------------------------ helpers

    private HttpResponse<String> get(String path, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", "text/html").GET();
        if (headers.length > 0) {
            request.headers(headers);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> post(String path, String contentType, String body, String... headers)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Accept", contentType.startsWith("application/json") ? "application/json" : "text/html")
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private String login(String email) throws IOException, InterruptedException {
        if (!tokens.containsKey(email)) {
            HttpResponse<String> login = post("/api/auth/login", "application/json",
                    "{\"email\":\"" + email + "\",\"password\":\"" + SEED_PASSWORD + "\"}");
            Matcher token = Pattern.compile("\"accessToken\":\"([^\"]+)\"").matcher(login.body());
            assertThat(token.find()).as("login of " + email).isTrue();
            tokens.put(email, token.group(1));
        }
        return "ONESHOP_TOKEN=" + tokens.get(email);
    }

    private HttpResponse<String> getAs(String email, String path) throws IOException, InterruptedException {
        return get(path, "Cookie", login(email));
    }

    /** POST of a form as the logged-in browser sends it: JWT cookie + CSRF field and cookie. */
    private HttpResponse<String> postAs(String email, String path, String body) throws IOException, InterruptedException {
        return postAs(email, path, body, null);
    }

    private HttpResponse<String> postAs(String email, String path, String body, String key) throws IOException, InterruptedException {
        String jwt = login(email);
        HttpResponse<String> page = get("/", "Cookie", jwt);
        Matcher field = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(field.find()).isTrue();
        String csrfCookie = page.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("XSRF-TOKEN=")).map(c -> c.split(";")[0]).findFirst().orElseThrow();
        String cookie = jwt + "; " + csrfCookie;
        String form = body + "&_csrf=" + field.group(1);
        return key == null ? post(path, FORM, form, "Cookie", cookie)
                : post(path, FORM, form, "Cookie", cookie, "Idempotency-Key", key);
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private List<Long> cart(String email, Object... skuAndQuantity) {
        cartRepository.findByUserEmail(email).ifPresent(c -> cartItemRepository.deleteAll(cartItemRepository.findByCartId(c.getId())));
        for (int i = 0; i < skuAndQuantity.length; i += 2) {
            cartService.addItem(email, AddCartItemRequest.forProduct(
                    productRepository.findBySku((String) skuAndQuantity[i]).orElseThrow().getId(), (Integer) skuAndQuantity[i + 1]));
        }
        return cartRepository.findByUserEmail(email).map(c -> cartItemRepository.findByCartIdOrderByIdAsc(c.getId()))
                .orElseThrow().stream().map(line -> line.getId()).toList();
    }

    private static String ids(List<Long> ids) {
        StringBuilder out = new StringBuilder();
        ids.forEach(id -> out.append(out.length() == 0 ? "" : "&").append("cartItemIds=").append(id));
        return out.toString();
    }

    private static Long locationId(HttpResponse<String> response, String prefix) {
        Matcher matcher = Pattern.compile(prefix + "/(\\d+)").matcher(response.headers().firstValue("Location").orElse(""));
        assertThat(matcher.find()).as("redirect to " + prefix + ": " + response.headers().firstValue("Location")).isTrue();
        return Long.valueOf(matcher.group(1));
    }

    // ------------------------------------------------------------------ the flows

    @Test
    void structuredAddressPreviewAcceptsShortStreetAndKeepsSavedReceiver() throws Exception {
        String query = ids(cart(ALICE, "SIMPLE-PURIFY-150", 1))
                + "&provinceCode=79&districtCode=769&wardCode=26815&shippingAddress=" + enc("1 Lê Lợi");
        String page = getAs(ALICE, "/checkout?" + query).body();
        assertThat(page.contains("name=\"planSignature\" value=\"")).as("valid street with separate address codes").isTrue();
        assertThat(page.contains("value=\"0911111111\"")).as("saved receiver phone").isTrue();
        assertThat(page.contains("value=\"Phạm Thu Hà\"")).as("saved receiver name").isTrue();
    }

    @Test
    void onlyAdminCanChangeShippingThreshold() throws Exception {
        String path = "/admin/shipping-regions";
        String admin = "admin@example.com";
        assertThat(getAs(admin, path).body()).contains("freeShippingThreshold");
        String body = "fee=35000&freeShippingThreshold=138000";
        try {
            postAs(ALICE, path + "/CENTRAL", body);
            assertThat(jdbc.queryForObject("select free_shipping_threshold from shipping_regions where region_code='CENTRAL'",
                    Integer.class)).isEqualTo(700000);
            assertThat(postAs(admin, path + "/CENTRAL", body).statusCode()).isEqualTo(302);
            String query = ids(cart(ALICE, "SIMPLE-PURIFY-150", 1)) + "&provinceCode=48";
            assertThat(getAs(ALICE, "/checkout?" + query).body())
                    .contains("id=\"freeship-progress\"", "value=\"138000.00\"", "Đã đủ điều kiện");
        } finally {
            jdbc.update("update shipping_regions set free_shipping_threshold=700000 where region_code='CENTRAL'");
        }
    }

    @Test
    void deliveryValidatesHierarchyAndSnapshotsDestinationRate() throws Exception {
        String body = ids(cart(ALICE, "SIMPLE-PURIFY-150", 1))
                + "&fulfillmentType=DELIVERY&paymentMethod=COD&receiverName=Alice&receiverPhone=0911111111"
                + "&shippingAddress=15+Hang+Khay&provinceCode=01&districtCode=002&wardCode=";
        assertThat(postAs(ALICE, "/checkout", body + "26815").statusCode()).isEqualTo(400);
        Long checkout = locationId(postAs(ALICE, "/checkout", body + "00079"), "/checkout");
        assertThat(jdbc.queryForObject("""
                select count(*) from orders where checkout_id=? and province_code='01' and district_code='002'
                and ward_code='00079' and shipping_fee=40000 and free_shipping_threshold=800000
                """, Integer.class, checkout)).isOne();
    }

    @Test
    void retriesReturnOriginalCheckoutAfterCartIsCleared() throws Exception {
        String body = ids(cart(ALICE, "SIMPLE-PURIFY-150", 1))
                + "&fulfillmentType=DELIVERY&paymentMethod=COD&receiverName=Alice&receiverPhone=0911111111"
                + "&shippingAddress=12+Vo+Van+Ngan&provinceCode=79&districtCode=769&wardCode=26815"
                + "&idempotencyKey=checkout-retry";
        Long checkout = locationId(postAs(ALICE, "/checkout", body), "/checkout");
        assertThat(locationId(postAs(ALICE, "/checkout", body.replace("checkout-retry", "different"),
                "checkout-retry"), "/checkout")).isEqualTo(checkout);
    }

    @Test
    @DisplayName("ONLINE delivery allocates from WH-HCM as 1 Order, 1 Fulfillment, 1 fee through the browser")
    void onlineWarehouseDeliveryThroughTheBrowser() throws Exception {
        List<Long> lines = cart(ALICE, "SIMPLE-PURIFY-150", 1, "VASELINE-LIP-ORIG-48", 1);

        String page = getAs(ALICE, "/checkout?" + ids(lines) + "&fulfillmentType=DELIVERY&paymentMethod=ONLINE"
                + "&shippingAddress=" + enc("12 Đường Thử Nghiệm")).body();
        assertThat(page).contains("Kho Tổng TP.HCM",
                "name=\"planSignature\"", "name=\"expectedTotal\"", "id=\"online-deadline\"");
        assertThat(page).containsPattern("id=\"order-count\"[^>]*>1<");
        assertThat(page).containsPattern("id=\"fulfillment-count\"[^>]*>1<");
        assertThat(page).contains("id=\"shipping-fee\"", "30.000");
        assertThat(page).contains("name=\"provinceCode\"", "name=\"districtCode\"", "name=\"wardCode\"",
                "name=\"idempotencyKey\"", "id=\"freeship-progress\"", "Tồn kho giao tận nơi:");
        assertThat(getAs(ALICE, "/cart").body()).contains("id=\"freeship-progress\"");
        assertThat(page).doesNotContain("os-checkout-group", "groups[0]", "id=\"split-note\"", "id=\"cod-split\"");
        Matcher signature = Pattern.compile("name=\"planSignature\" value=\"([^\"]+)\"").matcher(page);
        Matcher total = Pattern.compile("name=\"expectedTotal\" value=\"([^\"]+)\"").matcher(page);
        assertThat(signature.find()).isTrue();
        assertThat(total.find()).isTrue();

        HttpResponse<String> placed = postAs(ALICE, "/checkout", ids(lines) + "&fulfillmentType=DELIVERY&paymentMethod=ONLINE"
                + "&receiverName=" + enc("Phạm Thu Hà") + "&receiverPhone=0911111111&shippingAddress=" + enc("12 Đường Thử Nghiệm")
                + "&planSignature=" + signature.group(1) + "&expectedTotal=" + total.group(1)
                + "&userId=99&totalAmount=1&unitPrice=1&storeId=4&paymentStatus=PAID&orderStatus=CONFIRMED"
                + "&shippingFee=1&shipping_fee=1&shippingFeePerOrder=1");
        assertThat(placed.statusCode()).isEqualTo(302);
        Long checkoutId = locationId(placed, "/checkout");

        assertThat(jdbc.queryForObject("select count(*) from orders where checkout_id = ?", Long.class, checkoutId)).isEqualTo(1);
        Long orderId = jdbc.queryForObject("select order_id from orders where checkout_id = ?", Long.class, checkoutId);
        Long whId = storeRepository.findByCode("WH-HCM").orElseThrow().getId();
        assertThat(jdbc.queryForObject("select count(*) from order_fulfillments where order_id = ?", Long.class, orderId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select store_id from orders where order_id = ?", Long.class, orderId)).isEqualTo(whId);
        assertThat(jdbc.queryForObject("select order_status from orders where order_id = ?", String.class, orderId))
                .isEqualTo("PENDING_PAYMENT");
        assertThat(jdbc.queryForObject("select payment_status from orders where order_id = ?", String.class, orderId))
                .isEqualTo("UNPAID");
        assertThat(jdbc.queryForObject("select shipping_fee from orders where order_id = ?", java.math.BigDecimal.class,
                orderId)).isEqualByComparingTo("30000");

        String result = getAs(ALICE, "/checkout/" + checkoutId + "?success=placed").body();
        assertThat(result).contains("một đơn hàng", "os-fulfillments", "Kho Tổng TP.HCM", "os-payment-deadline")
                .doesNotContain("id=\"checkout-note-split\"");

        HttpResponse<String> detail = getAs(ALICE, "/orders/" + orderId);
        assertThat(detail.statusCode()).isEqualTo(200);
        HttpResponse<String> payments = getAs(ALICE, "/orders/" + orderId + "/payments");
        assertThat(payments.statusCode()).isEqualTo(200);
        assertThat(payments.body()).contains("payment-deadline", "Kho Tổng TP.HCM")
                .doesNotContain("Mô phỏng thành công", "Mô phỏng thất bại", "Nhiều chi nhánh");

        Long paymentId = jdbc.queryForObject("select payment_id from payments where order_id = ?", Long.class, orderId);
        HttpResponse<String> success = postAs(ALICE, "/orders/" + paymentId + "/payments/" + paymentId + "/success", "x=1");
        assertThat(success.statusCode()).isGreaterThanOrEqualTo(400);
    }

    @Test
    @DisplayName("COD delivery places a single Order from WH-HCM with no split consent; warehouse shortage is refused")
    void codSingleSourceAndWarehouseShortageRefusalThroughTheBrowser() throws Exception {
        List<Long> lines = cart(ALICE, "SIMPLE-PURIFY-150", 1, "VASELINE-LIP-ORIG-48", 1);
        String page = getAs(ALICE, "/checkout?" + ids(lines) + "&fulfillmentType=DELIVERY&paymentMethod=COD"
                + "&shippingAddress=" + enc("12 Đường Thử Nghiệm")).body();
        assertThat(page).doesNotContain("id=\"cod-split\"", "splitCodConsent", "os-order-split-amounts");

        Matcher signature = Pattern.compile("name=\"planSignature\" value=\"([^\"]+)\"").matcher(page);
        assertThat(signature.find()).isTrue();
        HttpResponse<String> placed = postAs(ALICE, "/checkout", ids(lines) + "&fulfillmentType=DELIVERY&paymentMethod=COD"
                + "&receiverName=" + enc("Phạm Thu Hà") + "&receiverPhone=0911111111&shippingAddress=" + enc("12 Đường Thử Nghiệm")
                + "&planSignature=" + signature.group(1));
        assertThat(placed.statusCode()).isEqualTo(302);
        Long checkoutId = locationId(placed, "/checkout");

        assertThat(jdbc.queryForObject("select count(*) from orders where checkout_id = ?", Long.class, checkoutId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from order_fulfillments f join orders o "
                + "on o.order_id = f.order_id where o.checkout_id = ?", Long.class, checkoutId)).isEqualTo(1);
        String result = getAs(ALICE, "/checkout/" + checkoutId + "?success=placed").body();
        assertThat(result).contains("id=\"checkout-note\"").doesNotContain("id=\"checkout-note-split\"");

        // Retail-only SKU (not in WH-HCM) cannot be checked out via DELIVERY
        List<Long> retailOnly = cart(ALICE, "NIVEA-CREME-150", 1);
        HttpResponse<String> refused = postAs(ALICE, "/checkout", ids(retailOnly) + "&fulfillmentType=DELIVERY&paymentMethod=COD"
                + "&receiverName=" + enc("Phạm Thu Hà") + "&receiverPhone=0911111111&shippingAddress=" + enc("12 Đường Thử Nghiệm"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("id=\"checkout-error\"");
    }

    @Test
    @DisplayName("Pickup through the browser: only Stores holding the whole cart are offered")
    void pickupThroughTheBrowser() throws Exception {
        List<Long> lines = cart(ALICE, "SIMPLE-PURIFY-150", 1, "VASELINE-LIP-ORIG-48", 1);
        // no single Store holds both SKUs
        String none = getAs(ALICE, "/checkout?" + ids(lines) + "&fulfillmentType=STORE_PICKUP").body();
        assertThat(none).contains("Chưa có chi nhánh nào đủ toàn bộ sản phẩm");

        List<Long> single = cart(ALICE, "SIMPLE-PURIFY-150", 1, "CERAVE-HYDRA-236", 1);
        Long thuDuc = storeRepository.findByCode("OS-THUDUC").orElseThrow().getId();
        String page = getAs(ALICE, "/checkout?" + ids(single) + "&fulfillmentType=STORE_PICKUP&pickupStoreId=" + thuDuc).body();
        assertThat(page).contains("id=\"pickup-stores\"", "OneShop Thủ Đức");

        HttpResponse<String> placed = postAs(ALICE, "/checkout", ids(single) + "&fulfillmentType=STORE_PICKUP"
                + "&paymentMethod=PAY_AT_STORE&pickupStoreId=" + thuDuc + "&receiverName=" + enc("Phạm Thu Hà")
                + "&receiverPhone=0911111111");
        assertThat(placed.statusCode()).isEqualTo(302);
        Long checkoutId = locationId(placed, "/checkout");
        assertThat(jdbc.queryForObject("select count(*) from orders where checkout_id = ? and fulfillment_type = "
                + "'STORE_PICKUP' and store_id = ?", Long.class, checkoutId, thuDuc)).isEqualTo(1);
    }
}
