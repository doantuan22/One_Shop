package com.oneshop;

import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import com.oneshop.service.cod.CodOtpService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.http.HttpResponse;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The two COD OTP endpoints on the real security chain: CUSTOMER only, CSRF required, JSON validation/errors. The
 * service behind them is mocked; its rules are covered by {@link CodOtpDatabaseIntegrationTest}.
 */
class CheckoutCodOtpHttpIntegrationTest extends AbstractIntegrationTest {

    private static final String CUSTOMER = "customer@oneshop.test";
    private static final String ADMIN = "admin@oneshop.test";
    private static final String STAFF = "staff@oneshop.test";
    private static final String PASSWORD = "Password123";
    private static final String COOKIE = "ONESHOP_TOKEN";

    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private CustomUserDetailsService userDetailsService;

    @MockitoBean
    private CodOtpService codOtps;

    @BeforeEach
    void accounts() {
        account(CUSTOMER, RoleName.CUSTOMER);
        account(ADMIN, RoleName.ADMIN);
        account(STAFF, RoleName.WAREHOUSE_STAFF);
    }

    private void account(String email, RoleName role) {
        User user = new User();
        user.setEmail(email);
        user.setFullName(email);
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        user.setRole(new Role(role));
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        withId(user);
    }

    private String jwt(String email) {
        return COOKIE + "=" + jwtService.generateToken(userDetailsService.loadUserByUsername(email));
    }

    private record Csrf(String token, String cookie) {}

    private Csrf csrf() throws Exception {
        HttpResponse<String> page = get("/login");
        Matcher field = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(field.find()).as("login page has a CSRF form field").isTrue();
        String cookie = page.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("XSRF-TOKEN=")).map(c -> c.split(";")[0]).findFirst().orElseThrow();
        return new Csrf(field.group(1), cookie);
    }

    private HttpResponse<String> postJson(String path, String json, String cookie, Csrf csrf) throws Exception {
        if (csrf == null) {
            return post(path, "application/json", json, "Cookie", cookie);
        }
        String url = path + (path.contains("?") ? "&" : "?") + "_csrf="
                + java.net.URLEncoder.encode(csrf.token(), java.nio.charset.StandardCharsets.UTF_8);
        return post(url, "application/json", json, "Cookie", cookie + "; " + csrf.cookie());
    }

    @Test
    @DisplayName("Guest is sent to login, non-customers are refused 403, and CSRF is required for customers")
    void onlyCustomersWithCsrfReachTheEndpoints() throws Exception {
        Csrf csrf = csrf();
        String issueJson = "{\"idempotencyKey\":\"key-1\",\"receiverPhone\":\"0912345678\"}";

        HttpResponse<String> guest = postJson("/checkout/cod-otp", issueJson, "", csrf);
        assertThat(guest.statusCode()).isEqualTo(302);
        assertThat(guest.headers().firstValue("Location").orElseThrow()).endsWith("/login");

        for (String notCustomer : new String[]{ADMIN, STAFF}) {
            HttpResponse<String> refused = postJson("/checkout/cod-otp", issueJson, jwt(notCustomer), csrf);
            assertThat(refused.statusCode()).as(notCustomer).isEqualTo(403);
            HttpResponse<String> refusedVerify = postJson("/checkout/cod-otp/verify",
                    "{\"idempotencyKey\":\"key-1\",\"otp\":\"123456\"}", jwt(notCustomer), csrf);
            assertThat(refusedVerify.statusCode()).as(notCustomer).isEqualTo(403);
        }

        HttpResponse<String> noCsrf = postJson("/checkout/cod-otp", issueJson, jwt(CUSTOMER), null);
        assertThat(noCsrf.statusCode()).isEqualTo(403);
        verifyNoInteractions(codOtps);
    }

    @Test
    @DisplayName("A customer with CSRF can issue and verify; the code is never in the response")
    void customerWithCsrfIssuesAndVerifies() throws Exception {
        Csrf csrf = csrf();
        String cookie = jwt(CUSTOMER);

        HttpResponse<String> issued = postJson("/checkout/cod-otp",
                "{\"idempotencyKey\":\"key-1\",\"receiverPhone\":\"0912345678\"}", cookie, csrf);
        assertThat(issued.statusCode()).isEqualTo(200);
        assertThat(issued.body()).contains("\"validMinutes\":10", "\"resendCooldownSeconds\":60", "email");
        verify(codOtps).issue(CUSTOMER, "key-1", "0912345678");

        HttpResponse<String> verified = postJson("/checkout/cod-otp/verify",
                "{\"idempotencyKey\":\"key-1\",\"otp\":\"123456\"}", cookie, csrf);
        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(verified.body()).contains("thành công");
        verify(codOtps).verify(CUSTOMER, "key-1", "123456");
    }

    @Test
    @DisplayName("Invalid JSON fields are 400 with field errors and never reach the service")
    void invalidFieldsAreRejectedAsJsonErrors() throws Exception {
        Csrf csrf = csrf();
        String cookie = jwt(CUSTOMER);

        HttpResponse<String> badPhone = postJson("/checkout/cod-otp",
                "{\"idempotencyKey\":\"key-1\",\"receiverPhone\":\"abc\"}", cookie, csrf);
        assertThat(badPhone.statusCode()).isEqualTo(400);
        assertThat(badPhone.body()).contains("receiverPhone", "Số điện thoại không hợp lệ");

        HttpResponse<String> badOtp = postJson("/checkout/cod-otp/verify",
                "{\"idempotencyKey\":\"key-1\",\"otp\":\"12\"}", cookie, csrf);
        assertThat(badOtp.statusCode()).isEqualTo(400);
        assertThat(badOtp.body()).contains("otp", "6 chữ số");

        HttpResponse<String> notJson = postJson("/checkout/cod-otp", "{not-json", cookie, csrf);
        assertThat(notJson.statusCode()).isEqualTo(400);
        assertThat(notJson.body()).contains("JSON");

        verifyNoInteractions(codOtps);
    }

    @Test
    @DisplayName("A service refusal comes back as 400 JSON with its message and field, not an HTML error page")
    void serviceRefusalIsJsonBadRequest() throws Exception {
        Csrf csrf = csrf();
        doThrow(new BadRequestException("otp", "Mã OTP không đúng. Bạn còn 4 lần thử."))
                .when(codOtps).verify(CUSTOMER, "key-1", "000000");

        HttpResponse<String> refused = postJson("/checkout/cod-otp/verify",
                "{\"idempotencyKey\":\"key-1\",\"otp\":\"000000\"}", jwt(CUSTOMER), csrf);

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.headers().firstValue("Content-Type").orElseThrow()).contains("application/json");
        assertThat(refused.body()).contains("Mã OTP không đúng. Bạn còn 4 lần thử.", "\"otp\"");
    }
}
