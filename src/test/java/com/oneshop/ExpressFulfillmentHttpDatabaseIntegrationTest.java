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
 * End-to-end P3-4 HTTP + MySQL test: checkout express option -> local retail store allocation ->
 * store staff/manager fulfillment processing in /store -> warehouse and cross-store isolation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.express.cutoff-hour=24",
        "oneshop.express.fee=45000"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class ExpressFulfillmentHttpDatabaseIntegrationTest {

    private static final String SEED_PASSWORD = "OneShop@123";
    private static final String ALICE = "khachhang1@example.com";
    private static final String STAFF_THUDUC = "staff.thuduc@example.com";
    private static final String STAFF_GOVAP = "staff.govap@example.com";
    private static final String STAFF_WH = "staff.whhcm@example.com";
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
    private List<Map<String, Object>> originalExpressFlags;
    private Long thuducUserId;
    private Long thuducOriginalRoleId;

    @BeforeEach
    void setup() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=*_test");
        guard.remember();
        remembered = true;
        CodTestFixtures.ensurePriorCod(jdbc, ALICE);
        originalExpressFlags = jdbc.queryForList("select store_id, express_delivery_enabled from stores");
        thuducUserId = jdbc.queryForObject("select user_id from users where email = ?", Long.class, STAFF_THUDUC);
        thuducOriginalRoleId = jdbc.queryForObject("select role_id from users where user_id = ?", Long.class, thuducUserId);
    }

    @AfterEach
    void restore() {
        if (thuducUserId != null && thuducOriginalRoleId != null) {
            jdbc.update("update users set role_id = ? where user_id = ?", thuducOriginalRoleId, thuducUserId);
        }
        if (originalExpressFlags != null) {
            for (Map<String, Object> row : originalExpressFlags) {
                jdbc.update("update stores set express_delivery_enabled = ? where store_id = ?",
                        row.get("express_delivery_enabled"), row.get("store_id"));
            }
        }
        if (remembered) {
            guard.restore();
        }
    }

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

    private HttpResponse<String> postAs(String email, String path, String body) throws IOException, InterruptedException {
        String jwt = login(email);
        HttpResponse<String> page = get("/", "Cookie", jwt);
        Matcher field = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(field.find()).isTrue();
        String csrfCookie = page.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("XSRF-TOKEN=")).map(c -> c.split(";")[0]).findFirst().orElseThrow();
        return post(path, FORM, body + (body.isEmpty() ? "" : "&") + "_csrf=" + field.group(1),
                "Cookie", jwt + "; " + csrfCookie);
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private List<Long> cart(String email, String sku, int qty) {
        cartRepository.findByUserEmail(email).ifPresent(
                c -> cartItemRepository.deleteAll(cartItemRepository.findByCartId(c.getId())));
        cartService.addItem(email, AddCartItemRequest.forProduct(
                productRepository.findBySku(sku).orElseThrow().getId(), qty));
        return cartRepository.findByUserEmail(email)
                .map(c -> cartItemRepository.findByCartIdOrderByIdAsc(c.getId()))
                .orElseThrow().stream().map(line -> line.getId()).toList();
    }

    private static String idsQuery(List<Long> ids) {
        StringBuilder out = new StringBuilder();
        ids.forEach(id -> out.append(out.length() == 0 ? "" : "&").append("cartItemIds=").append(id));
        return out.toString();
    }

    private static Long locationId(HttpResponse<String> response, String prefix) {
        Matcher matcher = Pattern.compile(prefix + "/(\\d+)").matcher(response.headers().firstValue("Location").orElse(""));
        assertThat(matcher.find()).as("redirect to " + prefix + ": " + response.headers().firstValue("Location")).isTrue();
        return Long.valueOf(matcher.group(1));
    }

    @Test
    @DisplayName("Express checkout allocates retail store; /store processes full delivery & redelivery while /warehouse is blocked")
    void expressCheckoutAndStoreFulfillmentLifecycle() throws Exception {
        long thuducId = storeRepository.findByCode("OS-THUDUC").orElseThrow().getId();
        jdbc.update("update stores set delivery_enabled = 1, express_delivery_enabled = 1 where store_id = ?", thuducId);

        List<Long> ids = cart(ALICE, "SIMPLE-PURIFY-150", 1);
        String baseQuery = idsQuery(ids) + "&fulfillmentType=DELIVERY&paymentMethod=COD"
                + "&provinceCode=79&districtCode=769&wardCode=26815&shippingAddress=" + enc("12 Võ Văn Ngân");

        // 1. Standard checkout page exposes express radio with fee & ETA and hidden deliveryMode=STANDARD
        String standardPage = getAs(ALICE, "/checkout?" + baseQuery).body();
        assertThat(standardPage).contains("id=\"express-delivery-options\"", "value=\"EXPRESS_2H\"",
                "45.000", "Giao trong vòng 2 giờ", "name=\"deliveryMode\" value=\"STANDARD\"");

        // 2. Re-preview with deliveryMode=EXPRESS_2H yields signed express plan + 45000 shipping
        String expressPage = getAs(ALICE, "/checkout?" + baseQuery + "&deliveryMode=EXPRESS_2H").body();
        assertThat(expressPage).contains("name=\"deliveryMode\" value=\"EXPRESS_2H\"", "OneShop Thủ Đức",
                "id=\"summary-delivery-mode\"", "Giao nhanh 2H", "45.000");
        Matcher sig = Pattern.compile("name=\"planSignature\" value=\"([^\"]+)\"").matcher(expressPage);
        Matcher total = Pattern.compile("name=\"expectedTotal\" value=\"([^\"]+)\"").matcher(expressPage);
        assertThat(sig.find()).isTrue();
        assertThat(total.find()).isTrue();

        // 3. Place express order
        HttpResponse<String> placed = postAs(ALICE, "/checkout", baseQuery + "&deliveryMode=EXPRESS_2H"
                + "&receiverName=" + enc("Phạm Thu Hà") + "&receiverPhone=0911111111"
                + "&planSignature=" + enc(sig.group(1)) + "&expectedTotal=" + enc(total.group(1)));
        assertThat(placed.statusCode()).isEqualTo(302);
        Long checkoutId = locationId(placed, "/checkout");
        Long orderId = jdbc.queryForObject("select order_id from orders where checkout_id = ?", Long.class, checkoutId);
        Long fulfillmentId = jdbc.queryForObject(
                "select fulfillment_id from order_fulfillments where order_id = ?", Long.class, orderId);
        assertThat(jdbc.queryForObject("select delivery_mode from order_fulfillments where fulfillment_id = ?",
                String.class, fulfillmentId)).isEqualTo("EXPRESS_2H");
        assertThat(jdbc.queryForObject("select store_id from order_fulfillments where fulfillment_id = ?",
                Long.class, fulfillmentId)).isEqualTo(thuducId);

        // 4. Warehouse staff cannot see express in queues, nor view/mutate the express fulfillment
        assertThat(getAs(STAFF_WH, "/warehouse/fulfillments?open=false&orderId=" + orderId).body())
                .doesNotContain("data-fulfillment-id=\"" + fulfillmentId + "\"");
        assertThat(getAs(STAFF_WH, "/warehouse/fulfillments/delivery?open=false&orderId=" + orderId).body())
                .doesNotContain("data-fulfillment-id=\"" + fulfillmentId + "\"");
        assertThat(getAs(STAFF_WH, "/warehouse/fulfillments/" + fulfillmentId).statusCode()).isEqualTo(403);
        assertThat(postAs(STAFF_WH, "/warehouse/fulfillments/" + fulfillmentId + "/prepare", "").statusCode())
                .isEqualTo(403);

        // 5. Other retail store staff cannot view/mutate
        assertThat(getAs(STAFF_GOVAP, "/store/fulfillments/" + fulfillmentId).statusCode()).isEqualTo(403);
        assertThat(postAs(STAFF_GOVAP, "/store/fulfillments/" + fulfillmentId + "/prepare", "").statusCode())
                .isEqualTo(403);

        // 6. Assigned store staff sees express in /store/fulfillments and /store/fulfillments/express (not pickup)
        assertThat(getAs(STAFF_THUDUC, "/store/fulfillments?orderId=" + orderId).body())
                .contains("data-fulfillment-id=\"" + fulfillmentId + "\"", "Giao nhanh 2H");
        assertThat(getAs(STAFF_THUDUC, "/store/fulfillments/express?orderId=" + orderId).body())
                .contains("data-fulfillment-id=\"" + fulfillmentId + "\"", "Giao nhanh 2H");
        assertThat(getAs(STAFF_THUDUC, "/store/fulfillments/pickup?orderId=" + orderId).body())
                .doesNotContain("data-fulfillment-id=\"" + fulfillmentId + "\"");

        // 7. Store staff executes full transition + redelivery + COD collection via /store/fulfillments/{id}/*
        assertThat(getAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId).statusCode()).isEqualTo(200);
        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/prepare", "").statusCode())
                .isEqualTo(302);
        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/pack", "").statusCode())
                .isEqualTo(302);
        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/ship",
                "trackingCode=EXP2H-001").statusCode()).isEqualTo(302);
        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/fail-delivery",
                "reason=" + enc("Khách hẹn giao lại sau 15 phút")).statusCode()).isEqualTo(302);

        // Store manager can also process the express fulfillment in /store
        jdbc.update("update users set role_id = (select role_id from roles where name = 'STORE_MANAGER') where user_id = ?",
                thuducUserId);
        tokens.remove(STAFF_THUDUC);

        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/redeliver",
                "reason=" + enc("Giao lại lần 2")).statusCode()).isEqualTo(302);
        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/ship",
                "trackingCode=EXP2H-002").statusCode()).isEqualTo(302);
        assertThat(postAs(STAFF_THUDUC, "/store/fulfillments/" + fulfillmentId + "/complete-delivery", "")
                .statusCode()).isEqualTo(302);

        assertThat(jdbc.queryForObject("select status from order_fulfillments where fulfillment_id = ?",
                String.class, fulfillmentId)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select delivery_attempts from order_fulfillments where fulfillment_id = ?",
                Integer.class, fulfillmentId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select tracking_code from order_fulfillments where fulfillment_id = ?",
                String.class, fulfillmentId)).isEqualTo("EXP2H-002");
        assertThat(jdbc.queryForObject("select order_status from orders where order_id = ?",
                String.class, orderId)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("select payment_status from orders where order_id = ?",
                String.class, orderId)).isEqualTo("PAID");
    }
}
