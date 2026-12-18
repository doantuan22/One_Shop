package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.OtpMailSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/**
 * First-time COD checkout through HTTP on the real MySQL: GET /checkout shows the OTP box, POST /checkout is refused
 * until the code sent through POST /checkout/cod-otp is verified via POST /checkout/cod-otp/verify, and the verified
 * key/phone then places the COD Order. Mail is mocked so the issued code is captured without SMTP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class CheckoutCodOtpFlowHttpDatabaseIntegrationTest {

    private static final String SEED_PASSWORD = "OneShop@123";
    private static final String ALICE = "khachhang1@example.com";
    private static final String PHONE = "0911111111";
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
    private JdbcTemplate jdbc;
    @MockitoBean
    private OtpMailSender mailer;

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, String> tokens = new HashMap<>();
    private SeedGuardV3 guard;
    private boolean remembered;

    @BeforeEach
    void setup() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with DB_NAME=*_test");
        guard.remember();
        remembered = true;
        long priorCod = jdbc.queryForObject(
                "select count(*) from orders o join users u on u.user_id = o.user_id "
                        + "where u.email = ? and o.payment_method = 'COD' and o.order_status <> 'CANCELLED'",
                Long.class, ALICE);
        assertThat(priorCod).as("this test exercises the first-time COD account").isZero();
    }

    @AfterEach
    void restore() {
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

    private HttpResponse<String> postJson(String path, String json) throws IOException, InterruptedException {
        String jwt = login(ALICE);
        HttpResponse<String> page = get("/", "Cookie", jwt);
        Matcher field = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(field.find()).isTrue();
        String csrfCookie = page.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("XSRF-TOKEN=")).map(c -> c.split(";")[0]).findFirst().orElseThrow();
        String url = path + "?_csrf=" + URLEncoder.encode(field.group(1), StandardCharsets.UTF_8);
        return post(url, "application/json", json, "Cookie", jwt + "; " + csrfCookie);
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

    @Test
    @DisplayName("First-time COD: GET /checkout requires OTP, issue+verify over HTTP, then POST /checkout places the order")
    void firstTimeCodRequiresVerifiedOtpThroughHttp() throws Exception {
        List<Long> ids = cart(ALICE, "SIMPLE-PURIFY-150", 1);
        String query = idsQuery(ids) + "&fulfillmentType=DELIVERY&paymentMethod=COD"
                + "&provinceCode=79&districtCode=769&wardCode=26815&shippingAddress=" + enc("12 Võ Văn Ngân");

        HttpResponse<String> page = getAs(ALICE, "/checkout?" + query);
        assertThat(page.statusCode()).isEqualTo(200);
        String html = page.body();
        assertThat(html).contains("id=\"cod-otp-box\"", "id=\"cod-otp-idempotency-key\"", "id=\"cod-otp-send\"",
                "id=\"cod-otp-verify\"", "Xác minh OTP cho đơn COD");
        Matcher key = Pattern.compile("id=\"cod-otp-idempotency-key\" value=\"([^\"]+)\"").matcher(html);
        assertThat(key.find()).as("OTP box carries the page idempotency key").isTrue();
        Matcher formKey = Pattern.compile("name=\"idempotencyKey\" value=\"([^\"]+)\"").matcher(html);
        assertThat(formKey.find()).isTrue();
        assertThat(key.group(1)).isEqualTo(formKey.group(1));
        Matcher signature = Pattern.compile("name=\"planSignature\" value=\"([^\"]+)\"").matcher(html);
        Matcher total = Pattern.compile("name=\"expectedTotal\" value=\"([^\"]+)\"").matcher(html);
        assertThat(signature.find()).isTrue();
        assertThat(total.find()).isTrue();

        String idempotencyKey = key.group(1);
        String formBody = query + "&receiverName=" + enc("Phạm Thu Hà") + "&receiverPhone=" + PHONE
                + "&planSignature=" + enc(signature.group(1)) + "&expectedTotal=" + enc(total.group(1))
                + "&idempotencyKey=" + enc(idempotencyKey);

        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);
        HttpResponse<String> refused = postAs(ALICE, "/checkout", formBody);
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("id=\"cod-otp-box\"", "chưa được xác minh mã OTP");
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        HttpResponse<String> issued = postJson("/checkout/cod-otp",
                "{\"idempotencyKey\":\"" + idempotencyKey + "\",\"receiverPhone\":\"" + PHONE + "\"}");
        assertThat(issued.statusCode()).isEqualTo(200);
        assertThat(issued.body()).contains("email", "\"validMinutes\":10");
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendCodOtp(eq(ALICE), anyString(), code.capture(), eq(10));
        String otp = code.getValue();
        assertThat(otp).matches("\\d{6}");

        HttpResponse<String> verified = postJson("/checkout/cod-otp/verify",
                "{\"idempotencyKey\":\"" + idempotencyKey + "\",\"otp\":\"" + otp + "\"}");
        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(verified.body()).contains("thành công");

        HttpResponse<String> placed = postAs(ALICE, "/checkout", formBody);
        assertThat(placed.statusCode()).isEqualTo(302);
        Matcher location = Pattern.compile("/checkout/(\\d+)")
                .matcher(placed.headers().firstValue("Location").orElse(""));
        assertThat(location.find()).isTrue();
        Long checkoutId = Long.valueOf(location.group(1));
        Long orderId = jdbc.queryForObject("select order_id from orders where checkout_id = ?", Long.class, checkoutId);
        assertThat(jdbc.queryForObject("select payment_method from orders where order_id = ?", String.class, orderId))
                .isEqualTo("COD");
        assertThat(jdbc.queryForObject(
                "select order_id from order_otp_verifications where checkout_ref = ? and verified_at is not null",
                Long.class, idempotencyKey)).isEqualTo(orderId);
    }
}
