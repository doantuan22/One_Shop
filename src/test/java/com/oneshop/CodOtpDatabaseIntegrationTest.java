package com.oneshop;

import com.oneshop.config.CodProperties;
import com.oneshop.entity.OrderOtpVerification;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderOtpVerificationRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.OtpMailSender;
import com.oneshop.service.cod.CodOtpService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * COD OTP core against the real {@code order_otp_verifications} table: issue, verify, expiry, attempts, cool-down,
 * hourly cap and account isolation. Mail is mocked so no SMTP is used.
 */
@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class CodOtpDatabaseIntegrationTest {

    private static final String ALICE = "khachhang1@example.com";
    private static final String BOB = "khachhang2@example.com";
    private static final String KEY = "cod-otp-key-1";
    private static final String PHONE = "+84 911 111 111";
    private static final String CANONICAL_PHONE = "0911111111";

    @Autowired
    CodOtpService codOtps;
    @Autowired
    UserRepository users;
    @Autowired
    OrderOtpVerificationRepository rows;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PasswordEncoder encoder;
    @Autowired
    CodProperties properties;
    @PersistenceContext
    EntityManager entityManager;
    @MockitoBean
    OtpMailSender mailer;

    @BeforeEach
    void onlyOnTheTestDatabase() {
        assertThat(jdbc.queryForObject("select database()", String.class)).endsWithIgnoringCase("_test");
    }

    private String issue(String email, String key) {
        codOtps.issue(email, key, PHONE);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendCodOtp(eq(email), anyString(), code.capture(), eq(properties.getOtpValidMinutes()));
        return code.getValue();
    }

    private long userId(String email) {
        return users.findByEmail(email).orElseThrow().getId();
    }

    private OrderOtpVerification latest(String email, String key) {
        return rows.findFirstByUserIdAndCheckoutRefOrderByIdDesc(userId(email), key).orElseThrow();
    }

    @Test
    @DisplayName("Issuing stores a bcrypt hash bound to account, checkout_ref and canonical phone; mails the account")
    void issuingStoresHashedCodeBoundToAccountAndForm() {
        codOtps.issue(ALICE, KEY, PHONE);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendCodOtp(eq(ALICE), eq("Phạm Thu Hà"), code.capture(), eq(10));
        verify(mailer, never()).sendOtp(anyString(), anyString(), anyString(), anyInt());
        assertThat(code.getValue()).matches("\\d{6}");

        OrderOtpVerification row = latest(ALICE, KEY);
        assertThat(row.getUser().getId()).isEqualTo(userId(ALICE));
        assertThat(row.getCheckoutRef()).isEqualTo(KEY);
        assertThat(row.getPhone()).isEqualTo(CANONICAL_PHONE);
        assertThat(row.getCodeHash()).isNotEqualTo(code.getValue());
        assertThat(encoder.matches(code.getValue(), row.getCodeHash())).isTrue();
        assertThat(row.getAttempts()).isZero();
        assertThat(row.getVerifiedAt()).isNull();
        assertThat(row.getCreatedAt()).isNotNull();
        assertThat(row.getExpiresAt()).isAfter(LocalDateTime.now().plusMinutes(9));
        assertThat(row.getExpiresAt()).isBefore(LocalDateTime.now().plusMinutes(11));
    }

    @Test
    @DisplayName("A right code marks the row verified; requireVerified matches account, form and canonical phone")
    void rightCodeMarksVerifiedAndRequireVerifiedAcceptsSamePhone() {
        String code = issue(ALICE, KEY);

        codOtps.verify(ALICE, KEY, code);

        OrderOtpVerification row = latest(ALICE, KEY);
        assertThat(row.getVerifiedAt()).isNotNull();
        Long id = jdbc.queryForObject(
                "select otp_id from order_otp_verifications where checkout_ref=? and verified_at is not null",
                Long.class, KEY);
        assertThat(id).isEqualTo(row.getId());

        OrderOtpVerification verified = codOtps.requireVerified(ALICE, KEY, " 0911111111 ");
        assertThat(verified.getId()).isEqualTo(row.getId());
        assertThatThrownBy(() -> codOtps.requireVerified(ALICE, KEY, "0987654321"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("đã thay đổi");
    }

    @Test
    @DisplayName("Five wrong attempts are counted; the fifth kills the code and even the right code is then refused")
    void wrongAttemptsAreCountedUntilTheCodeDies() {
        String code = issue(ALICE, KEY);

        for (int wrong = 1; wrong <= 4; wrong++) {
            int remaining = 5 - wrong;
            assertThatThrownBy(() -> codOtps.verify(ALICE, KEY, "000000"))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("còn " + remaining + " lần");
            assertThat(latest(ALICE, KEY).getAttempts()).isEqualTo(wrong);
        }
        assertThatThrownBy(() -> codOtps.verify(ALICE, KEY, "000000"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        assertThat(jdbc.queryForObject("select attempts from order_otp_verifications where checkout_ref=?",
                Integer.class, KEY)).isEqualTo(5);

        assertThatThrownBy(() -> codOtps.verify(ALICE, KEY, code))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        assertThat(jdbc.queryForObject("select verified_at from order_otp_verifications where checkout_ref=?",
                LocalDateTime.class, KEY)).isNull();
        assertThatThrownBy(() -> codOtps.requireVerified(ALICE, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("chưa được xác minh");
    }

    @Test
    @DisplayName("An expired code is refused even when the typed code is right, and cannot be used at placement")
    void expiredCodeIsRefusedEvenIfRight() {
        String code = issue(ALICE, KEY);
        jdbc.update("update order_otp_verifications set created_at=?, expires_at=? where checkout_ref=?",
                LocalDateTime.now().minusMinutes(30), LocalDateTime.now().minusMinutes(20), KEY);
        entityManager.clear();

        assertThatThrownBy(() -> codOtps.verify(ALICE, KEY, code))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("hết hạn");
        assertThat(latest(ALICE, KEY).getVerifiedAt()).isNull();
    }

    @Test
    @DisplayName("A verified code expires too and cannot be used to place a COD order afterwards")
    void verifiedCodeStillExpiresForPlacement() {
        String code = issue(ALICE, KEY);
        codOtps.verify(ALICE, KEY, code);
        jdbc.update("update order_otp_verifications set created_at=?, expires_at=? where checkout_ref=?",
                LocalDateTime.now().minusMinutes(30), LocalDateTime.now().minusMinutes(20), KEY);
        entityManager.clear();

        assertThatThrownBy(() -> codOtps.requireVerified(ALICE, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("hết hạn");
    }

    @Test
    @DisplayName("A resend within 60 seconds is refused; after the cool-down a new code is issued")
    void resendCooldownBlocksAndThenAllowsANewCode() {
        issue(ALICE, KEY);

        assertThatThrownBy(() -> codOtps.issue(ALICE, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("giây trước khi gửi lại mã");
        verify(mailer, times(1)).sendCodOtp(eq(ALICE), anyString(), anyString(), anyInt());

        jdbc.update("update order_otp_verifications set created_at=? where checkout_ref=?",
                LocalDateTime.now().minusMinutes(2), KEY);
        entityManager.clear();
        codOtps.issue(ALICE, KEY, PHONE);

        verify(mailer, times(2)).sendCodOtp(eq(ALICE), anyString(), anyString(), anyInt());
        assertThat(jdbc.queryForObject("select count(*) from order_otp_verifications where checkout_ref=?",
                Long.class, KEY)).isEqualTo(2L);
    }

    @Test
    @DisplayName("A new code supersedes the previous verification of the same checkout form")
    void reissuedCodeSupersedesPreviousVerification() {
        String first = issue(ALICE, KEY);
        codOtps.verify(ALICE, KEY, first);
        assertThat(codOtps.requireVerified(ALICE, KEY, PHONE).getVerifiedAt()).isNotNull();

        jdbc.update("update order_otp_verifications set created_at=? where checkout_ref=?",
                LocalDateTime.now().minusMinutes(2), KEY);
        entityManager.clear();
        codOtps.issue(ALICE, KEY, PHONE);
        ArgumentCaptor<String> codes = ArgumentCaptor.forClass(String.class);
        verify(mailer, times(2)).sendCodOtp(eq(ALICE), anyString(), codes.capture(), anyInt());
        String second = codes.getAllValues().get(1);

        assertThatThrownBy(() -> codOtps.requireVerified(ALICE, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("chưa được xác minh");
        codOtps.verify(ALICE, KEY, second);
        assertThat(codOtps.requireVerified(ALICE, KEY, PHONE).getId())
                .isEqualTo(latest(ALICE, KEY).getId());
    }

    @Test
    @DisplayName("Five issues in one hour are allowed; the sixth is refused even after the cool-down")
    void hourlyIssueCapBlocksTheSixthCode() {
        LocalDateTime base = LocalDateTime.now().minusMinutes(5);
        for (int i = 1; i <= 5; i++) {
            jdbc.update("insert into order_otp_verifications(user_id, checkout_ref, phone, code_hash, expires_at, "
                            + "attempts, created_at) values (?, ?, ?, ?, ?, 0, ?)",
                    userId(ALICE), "seed-key-" + i, CANONICAL_PHONE, "hash", base.plusMinutes(10), base);
        }
        entityManager.clear();

        assertThatThrownBy(() -> codOtps.issue(ALICE, "new-key", PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        verify(mailer, never()).sendCodOtp(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("Another account can neither verify, spend nor use Alice's code for the same checkout key")
    void anotherAccountCannotTouchAliceCode() {
        String code = issue(ALICE, KEY);

        assertThatThrownBy(() -> codOtps.verify(BOB, KEY, code))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Chưa có mã OTP");
        assertThatThrownBy(() -> codOtps.requireVerified(BOB, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("chưa được xác minh");
        assertThat(latest(ALICE, KEY).getAttempts()).isZero();
        assertThat(latest(ALICE, KEY).getVerifiedAt()).isNull();

        codOtps.verify(ALICE, KEY, code);
        assertThat(codOtps.requireVerified(ALICE, KEY, PHONE).getId()).isEqualTo(latest(ALICE, KEY).getId());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Concurrent issue at 4/5 hourly cap allows only one more code; concurrent verify serializes attempts at 5")
    void concurrentIssueAndVerifyEnforceLimitsStrictly() throws Exception {
        SeedGuardV3 guard = new SeedGuardV3(jdbc);
        guard.remember();
        try {
            long aliceId = userId(ALICE);
            LocalDateTime base = LocalDateTime.now().minusMinutes(5);
            for (int i = 1; i <= 4; i++) {
                jdbc.update("insert into order_otp_verifications(user_id, checkout_ref, phone, code_hash, expires_at, "
                                + "attempts, created_at) values (?, ?, ?, ?, ?, 0, ?)",
                        aliceId, "race-seed-" + i, CANONICAL_PHONE, "hash", base.plusMinutes(10), base);
            }

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                CountDownLatch issueReady = new CountDownLatch(2);
                CountDownLatch issueGo = new CountDownLatch(1);
                AtomicInteger issuedOk = new AtomicInteger();
                List<Future<?>> issueFutures = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    String raceKey = "race-issue-" + i;
                    issueFutures.add(pool.submit(() -> {
                        issueReady.countDown();
                        issueGo.await(5, TimeUnit.SECONDS);
                        try {
                            codOtps.issue(ALICE, raceKey, PHONE);
                            issuedOk.incrementAndGet();
                        } catch (BadRequestException ignored) {
                        }
                        return null;
                    }));
                }
                assertThat(issueReady.await(5, TimeUnit.SECONDS)).isTrue();
                issueGo.countDown();
                for (Future<?> f : issueFutures) {
                    f.get(10, TimeUnit.SECONDS);
                }
                assertThat(issuedOk.get()).isEqualTo(1);
                assertThat(jdbc.queryForObject("select count(*) from order_otp_verifications where user_id = ?",
                        Integer.class, aliceId)).isEqualTo(5);

                // Seed a fresh OTP row at 4/5 failed attempts and race two wrong verifies.
                String verifyKey = "race-verify-key";
                jdbc.update("insert into order_otp_verifications(user_id, checkout_ref, phone, code_hash, expires_at, "
                                + "attempts, created_at) values (?, ?, ?, ?, ?, 4, ?)",
                        aliceId, verifyKey, CANONICAL_PHONE, encoder.encode("654321"),
                        LocalDateTime.now().plusMinutes(10), LocalDateTime.now().minusMinutes(1));

                CountDownLatch verifyReady = new CountDownLatch(2);
                CountDownLatch verifyGo = new CountDownLatch(1);
                AtomicInteger verifyOk = new AtomicInteger();
                List<Future<?>> verifyFutures = new ArrayList<>();
                for (String guess : List.of("000000", "111111")) {
                    verifyFutures.add(pool.submit(() -> {
                        verifyReady.countDown();
                        verifyGo.await(5, TimeUnit.SECONDS);
                        try {
                            codOtps.verify(ALICE, verifyKey, guess);
                            verifyOk.incrementAndGet();
                        } catch (BadRequestException ignored) {
                        }
                        return null;
                    }));
                }
                assertThat(verifyReady.await(5, TimeUnit.SECONDS)).isTrue();
                verifyGo.countDown();
                for (Future<?> f : verifyFutures) {
                    f.get(10, TimeUnit.SECONDS);
                }

                var finalRow = jdbc.queryForMap(
                        "select attempts, verified_at from order_otp_verifications where checkout_ref = ?", verifyKey);
                assertThat(verifyOk.get()).isZero();
                assertThat(((Number) finalRow.get("attempts")).intValue()).isEqualTo(5);
                assertThat(finalRow.get("verified_at")).isNull();
                assertThatThrownBy(() -> codOtps.verify(ALICE, verifyKey, "654321"))
                        .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
            } finally {
                pool.shutdownNow();
            }
        } finally {
            guard.restore();
        }
    }
}
