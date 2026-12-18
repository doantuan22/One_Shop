package com.oneshop;

import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.security.jwt.JwtService;
import com.oneshop.security.service.CustomUserDetailsService;
import com.oneshop.service.cod.AdminCodBlacklistService;
import com.oneshop.service.cod.AdminCodBlacklistService.Entry;
import com.oneshop.service.cod.AdminCodBlacklistService.TargetScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminCodBlacklistWebIntegrationTest extends AbstractIntegrationTest {

    private static final String COOKIE = "ONESHOP_TOKEN";
    private static final String CUSTOMER = "customer@oneshop.test";
    private static final String STAFF = "staff@oneshop.test";
    private static final String WAREHOUSE = "warehouse@oneshop.test";
    private static final String CS = "cs@oneshop.test";
    private static final String ADMIN = "admin@oneshop.test";

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private CustomUserDetailsService userDetailsService;

    @MockitoBean
    private AdminCodBlacklistService adminCodBlacklistService;

    @BeforeEach
    void setupAccounts() {
        user(CUSTOMER, RoleName.CUSTOMER);
        user(STAFF, RoleName.STORE_STAFF);
        user(WAREHOUSE, RoleName.WAREHOUSE_STAFF);
        user(CS, RoleName.CS_AGENT);
        user(ADMIN, RoleName.ADMIN);
        when(adminCodBlacklistService.list(any(), eq(0))).thenReturn(new PageImpl<>(List.of()));
    }

    private User user(String email, RoleName role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(email);
        u.setPasswordHash(passwordEncoder.encode("Password123"));
        u.setRole(new Role(role));
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(u));
        withId(u);
        return u;
    }

    private String cookie(String email) {
        return COOKIE + "=" + jwtService.generateToken(userDetailsService.loadUserByUsername(email));
    }

    private HttpResponse<String> postWithCsrf(String email, String path, String body) throws Exception {
        String authCookie = cookie(email);
        HttpResponse<String> page = get("/", "Cookie", authCookie);
        Matcher m = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(page.body());
        assertThat(m.find()).isTrue();
        String xsrf = page.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("XSRF-TOKEN="))
                .map(c -> c.split(";")[0])
                .findFirst()
                .orElseThrow();
        return post(path, "application/x-www-form-urlencoded", body + "&_csrf=" + m.group(1),
                "Cookie", authCookie + "; " + xsrf);
    }

    @Test
    void guestIsRedirectedToLogin() throws Exception {
        HttpResponse<String> getResp = get("/admin/cod-blacklist");
        assertThat(getResp.statusCode()).isEqualTo(302);
        assertThat(getResp.headers().firstValue("Location").orElseThrow()).endsWith("/login");
    }

    @Test
    void nonAdminUsersReceive403AcrossAllBlacklistEndpoints() throws Exception {
        for (String nonAdmin : List.of(CUSTOMER, STAFF, WAREHOUSE, CS)) {
            assertThat(get("/admin/cod-blacklist", "Cookie", cookie(nonAdmin)).statusCode()).isEqualTo(403);
            assertThat(postWithCsrf(nonAdmin, "/admin/cod-blacklist", "phone=0912345678&reason=Test").statusCode())
                    .isEqualTo(403);
            assertThat(postWithCsrf(nonAdmin, "/admin/cod-blacklist/from-order", "orderId=1&reason=Test").statusCode())
                    .isEqualTo(403);
            assertThat(postWithCsrf(nonAdmin, "/admin/cod-blacklist/1/delete", "").statusCode())
                    .isEqualTo(403);
        }
    }

    @Test
    void adminPostWithoutCsrfIsRejectedWith403() throws Exception {
        HttpResponse<String> response = post("/admin/cod-blacklist", "application/x-www-form-urlencoded",
                "phone=0912345678&reason=NoCsrf", "Cookie", cookie(ADMIN));
        assertThat(response.statusCode()).isEqualTo(403);
    }

    @Test
    void adminCanViewBlacklistPageAndNavbarLinkIsPresent() throws Exception {
        Entry row = new Entry(10L, "0988777666", null, "Bom hàng", "admin@oneshop.test", "Admin",
                LocalDateTime.of(2026, 12, 18, 10, 30));
        when(adminCodBlacklistService.list("", 0))
                .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 20), 1));

        HttpResponse<String> response = get("/admin/cod-blacklist", "Cookie", cookie(ADMIN));
        assertThat(response.statusCode()).isEqualTo(200);

        String html = response.body();
        assertThat(html).contains("href=\"/admin/cod-blacklist\"", "Chặn COD");
        assertThat(html).contains("Danh sách chặn COD", "0988777666", "Bom hàng", "admin@oneshop.test");
        assertThat(html).contains("id=\"cod-blacklist-manual-form\"", "id=\"cod-blacklist-order-form\"");
    }

    @Test
    void deletingOnlyRowOnSecondPageRedirectsToFirstPageWithFilter() throws Exception {
        Entry row = new Entry(21L, "0912345678", null, "COD+test", ADMIN, "Admin", LocalDateTime.now());
        when(adminCodBlacklistService.list("COD+test", 1))
                .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(1, 20), 21));
        Entry remaining = new Entry(1L, "0988777666", null, "COD+test", ADMIN, "Admin", LocalDateTime.now());
        when(adminCodBlacklistService.list("COD+test", 0))
                .thenReturn(new PageImpl<>(Collections.nCopies(20, remaining), PageRequest.of(0, 20), 20));

        HttpResponse<String> before = get("/admin/cod-blacklist?q=COD%2Btest&page=1", "Cookie", cookie(ADMIN));
        assertThat(before.body()).contains("/admin/cod-blacklist/21/delete", "name=\"page\" value=\"1\"");
        HttpResponse<String> deleted = postWithCsrf(ADMIN, "/admin/cod-blacklist/21/delete", "q=COD%2Btest&page=1");
        assertThat(deleted.statusCode()).isEqualTo(302);
        assertThat(deleted.headers().firstValue("Location").orElseThrow())
                .endsWith("/admin/cod-blacklist?success=deleted&q=COD%2Btest");
        var calls = inOrder(adminCodBlacklistService);
        calls.verify(adminCodBlacklistService).remove(21L);
        calls.verify(adminCodBlacklistService).list("COD+test", 0);
    }

    @Test
    void adminCreateDuplicateOrderCreateAndDeleteFlow() throws Exception {
        when(adminCodBlacklistService.create("0912345678", "", "Bom hàng"))
                .thenReturn(new Entry(1L, "0912345678", null, "Bom hàng", ADMIN, "Admin", LocalDateTime.now()));

        HttpResponse<String> created = postWithCsrf(ADMIN, "/admin/cod-blacklist",
                "phone=0912345678&address=&reason=Bom+h%C3%A0ng");
        assertThat(created.statusCode()).isEqualTo(302);
        assertThat(created.headers().firstValue("Location").orElseThrow())
                .endsWith("/admin/cod-blacklist?success=created");

        // Duplicate shows inline error on form
        when(adminCodBlacklistService.create("0912345678", "", "Trùng"))
                .thenThrow(new BadRequestException("Mục chặn COD này đã tồn tại trong danh sách đen."));
        HttpResponse<String> dup = postWithCsrf(ADMIN, "/admin/cod-blacklist",
                "phone=0912345678&address=&reason=Tr%C3%B9ng");
        assertThat(dup.statusCode()).isEqualTo(200);
        assertThat(dup.body()).contains("đã tồn tại trong danh sách đen");

        // From order
        when(adminCodBlacklistService.createFromOrder(55L, TargetScope.BOTH, "Boom"))
                .thenReturn(new Entry(2L, "0988777666", "abc", "Boom", ADMIN, "Admin", LocalDateTime.now()));
        HttpResponse<String> fromOrder = postWithCsrf(ADMIN, "/admin/cod-blacklist/from-order",
                "orderId=55&scope=BOTH&reason=Boom");
        assertThat(fromOrder.statusCode()).isEqualTo(302);
        assertThat(fromOrder.headers().firstValue("Location").orElseThrow())
                .endsWith("/admin/cod-blacklist?success=created");

        // Delete
        HttpResponse<String> deleted = postWithCsrf(ADMIN, "/admin/cod-blacklist/2/delete", "");
        assertThat(deleted.statusCode()).isEqualTo(302);
        assertThat(deleted.headers().firstValue("Location").orElseThrow())
                .endsWith("/admin/cod-blacklist?success=deleted");
        verify(adminCodBlacklistService).remove(2L);
    }
}
