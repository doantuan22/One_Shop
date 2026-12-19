package com.oneshop.service.cod;

import com.oneshop.config.CodProperties;
import com.oneshop.entity.OrderOtpVerification;
import com.oneshop.entity.Role;
import com.oneshop.entity.RoleName;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.repository.OrderOtpVerificationRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.OtpMailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** COD OTP rules, with the repositories and the mail sender replaced by mocks. */
class CodOtpServiceTest {

    private static final String EMAIL = "khach@example.com";
    private static final String KEY = "checkout-key-0001";
    private static final String PHONE = "0912345678";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 18, 10, 0, 0);

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private UserRepository users;
    private OrderOtpVerificationRepository otps;
    private OtpMailSender mailer;
    private CodProperties properties;
    private CodOtpService service;
    private User user;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        otps = mock(OrderOtpVerificationRepository.class);
        mailer = mock(OtpMailSender.class);
        properties = new CodProperties();
        CodPolicyService codPolicy = new CodPolicyService(properties, mock(CodBlacklistRepository.class),
                mock(OrderRepository.class));
        Clock clock = Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        service = new CodOtpService(users, otps, encoder, mailer, properties, codPolicy, clock);

        user = account(7L, EMAIL, "Khách Hàng");
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(otps.findFirstByUserIdOrderByIdDesc(7L)).thenReturn(Optional.empty());
        when(otps.countByUserIdAndCreatedAtAfter(eq(7L), any())).thenReturn(0L);
    }

    private static User account(Long id, String email, String fullName) {
        User account = new User();
        account.setEmail(email);
        account.setFullName(fullName);
        account.setRole(new Role(RoleName.CUSTOMER));
        ReflectionTestUtils.setField(account, "id", id);
        return account;
    }

    private OrderOtpVerification row(User owner, String key, String phone, String code,
                                     LocalDateTime expires, int attempts) {
        OrderOtpVerification row = new OrderOtpVerification();
        ReflectionTestUtils.setField(row, "id", 99L);
        row.setUser(owner);
        row.setCheckoutRef(key);
        row.setPhone(phone);
        row.setCodeHash(encoder.encode(code));
        row.setExpiresAt(expires);
        row.setAttempts(attempts);
        ReflectionTestUtils.setField(row, "createdAt", NOW.minusMinutes(2));
        return row;
    }

    private void open(OrderOtpVerification row) {
        when(otps.findFirstByUserIdAndCheckoutRefOrderByIdDesc(7L, KEY)).thenReturn(Optional.of(row));
        when(otps.findTopByUserIdAndCheckoutRefOrderByIdDesc(7L, KEY)).thenReturn(Optional.of(row));
    }

    // ------------------------------------------------------------------ issuing a code

    @Test
    void anUnknownEmailIsRefusedAndNothingIsSent() {
        assertThatThrownBy(() -> service.issue("nobody@example.com", KEY, PHONE))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("email");
                    assertThat(ex.getMessage()).contains("chưa được đăng ký");
                });
        verify(mailer, never()).sendCodOtp(anyString(), anyString(), anyString(), anyInt());
        verify(otps, never()).save(any());
    }

    @Test
    void aDisabledAccountGetsNoCode() {
        ReflectionTestUtils.setField(user, "status", com.oneshop.entity.ActiveStatus.INACTIVE);
        assertThatThrownBy(() -> service.issue(EMAIL, KEY, PHONE)).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("vô hiệu hóa");
        verify(mailer, never()).sendCodOtp(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void issuingStoresABcryptHashBoundToAccountFormAndCanonicalPhoneAndMailsTheAccount() {
        service.issue(EMAIL, KEY, "+84 912 345 678");

        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendCodOtp(eq(EMAIL), eq("Khách Hàng"), sent.capture(), eq(10));
        verify(mailer, never()).sendOtp(anyString(), anyString(), anyString(), anyInt());
        assertThat(sent.getValue()).matches(Pattern.compile("\\d{6}"));

        ArgumentCaptor<OrderOtpVerification> saved = ArgumentCaptor.forClass(OrderOtpVerification.class);
        verify(users).findByIdForUpdate(7L);
        verify(otps).save(saved.capture());
        OrderOtpVerification row = saved.getValue();
        assertThat(row.getUser().getId()).isEqualTo(7L);
        assertThat(row.getCheckoutRef()).isEqualTo(KEY);
        assertThat(row.getPhone()).isEqualTo(PHONE);
        assertThat(row.getCodeHash()).isNotEqualTo(sent.getValue());
        assertThat(encoder.matches(sent.getValue(), row.getCodeHash())).isTrue();
        assertThat(row.getExpiresAt()).isEqualTo(NOW.plusMinutes(10));
        assertThat(row.getAttempts()).isZero();
        assertThat(row.getVerifiedAt()).isNull();
    }

    @Test
    void anInvalidCheckoutKeyOrPhoneIsRefused() {
        assertThatThrownBy(() -> service.issue(EMAIL, "bad key", PHONE))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("idempotencyKey");
                });
        assertThatThrownBy(() -> service.issue(EMAIL, KEY, "123"))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("receiverPhone");
                });
        verify(mailer, never()).sendCodOtp(anyString(), anyString(), anyString(), anyInt());
        verify(otps, never()).save(any());
    }

    @Test
    void aSecondRequestWithinAMinuteIsRefused() {
        OrderOtpVerification last = row(user, KEY, PHONE, "111111", NOW.plusMinutes(8), 0);
        ReflectionTestUtils.setField(last, "createdAt", NOW.minusSeconds(20));
        when(otps.findFirstByUserIdOrderByIdDesc(7L)).thenReturn(Optional.of(last));

        assertThatThrownBy(() -> service.issue(EMAIL, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("đợi 40 giây");
        verify(mailer, never()).sendCodOtp(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void tooManyIssuesInAnHourAreRefused() {
        when(otps.countByUserIdAndCreatedAtAfter(eq(7L), any())).thenReturn(5L);

        assertThatThrownBy(() -> service.issue(EMAIL, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        verify(mailer, never()).sendCodOtp(anyString(), anyString(), anyString(), anyInt());
        verify(otps, never()).save(any());
    }

    @Test
    void whenTheMailCannotBeSentTheFailureIsReported() {
        doThrow(new OtpMailSender.MailUnavailableException("Không gửi được email lúc này.", null))
                .when(mailer).sendCodOtp(anyString(), anyString(), anyString(), anyInt());

        assertThatThrownBy(() -> service.issue(EMAIL, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Không gửi được email");
    }

    // ------------------------------------------------------------------ verifying a code

    @Test
    void theRightCodeMarksTheRowVerified() {
        open(row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 0));

        service.verify(EMAIL, KEY, " 123456 ");

        verify(otps).markVerified(99L, NOW);
        verify(otps, never()).addAttempt(any());
    }

    @Test
    void anAlreadyVerifiedUnexpiredCodeIsAcceptedAgainWithoutRechecking() {
        OrderOtpVerification verified = row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 0);
        verified.setVerifiedAt(NOW.minusSeconds(5));
        open(verified);

        service.verify(EMAIL, KEY, "000000");

        verify(otps, never()).addAttempt(any());
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void aWrongCodeCountsATryAndShowsWhatIsLeft() {
        open(row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 1));

        assertThatThrownBy(() -> service.verify(EMAIL, KEY, "000000"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("còn 3 lần");
        verify(otps).addAttempt(99L);
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void theFifthWrongCodeKillsTheCode() {
        open(row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 4));

        assertThatThrownBy(() -> service.verify(EMAIL, KEY, "000000"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        verify(otps).addAttempt(99L);
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void aCodeAtTheAttemptLimitIsRefusedEvenWhenTheTypedCodeIsRight() {
        open(row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 5));

        assertThatThrownBy(() -> service.verify(EMAIL, KEY, "123456"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        verify(otps, never()).addAttempt(any());
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void anExpiredCodeIsRefusedEvenWhenTheTypedCodeIsRight() {
        open(row(user, KEY, PHONE, "123456", NOW.minusSeconds(1), 0));

        assertThatThrownBy(() -> service.verify(EMAIL, KEY, "123456"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("hết hạn");
        verify(otps, never()).addAttempt(any());
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void withoutAnOpenCodeForThisFormVerificationIsRefused() {
        when(otps.findTopByUserIdAndCheckoutRefOrderByIdDesc(7L, KEY)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verify(EMAIL, KEY, "123456"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Chưa có mã OTP");
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void anotherAccountCanNeitherVerifyNorSpendTheCode() {
        User other = account(8L, "other@example.com", "Người Khác");
        when(users.findByEmail("other@example.com")).thenReturn(Optional.of(other));
        when(otps.findTopByUserIdAndCheckoutRefOrderByIdDesc(8L, KEY)).thenReturn(Optional.empty());
        when(otps.findFirstByUserIdAndCheckoutRefOrderByIdDesc(8L, KEY)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verify("other@example.com", KEY, "123456"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Chưa có mã OTP");
        assertThatThrownBy(() -> service.requireVerified("other@example.com", KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("chưa được xác minh");
        verify(otps, never()).addAttempt(any());
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void verifyingForAnUnknownEmailIsRefused() {
        assertThatThrownBy(() -> service.verify("nobody@example.com", KEY, "123456"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("chưa được đăng ký");
    }

    // ------------------------------------------------------------------ requireVerified

    @Test
    void requireVerifiedReturnsTheVerifiedRowForTheSameAccountFormAndPhone() {
        OrderOtpVerification verified = row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 0);
        verified.setVerifiedAt(NOW.minusSeconds(5));
        open(verified);

        OrderOtpVerification result = service.requireVerified(EMAIL, KEY, "+84 912 345 678");

        assertThat(result).isSameAs(verified);
    }

    @Test
    void requireVerifiedRefusesAnUnverifiedExpiredOrChangedPhoneCode() {
        OrderOtpVerification unverified = row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 0);
        open(unverified);
        assertThatThrownBy(() -> service.requireVerified(EMAIL, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("chưa được xác minh");

        OrderOtpVerification expired = row(user, KEY, PHONE, "123456", NOW.minusSeconds(1), 0);
        expired.setVerifiedAt(NOW.minusMinutes(2));
        open(expired);
        assertThatThrownBy(() -> service.requireVerified(EMAIL, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("hết hạn");

        OrderOtpVerification verified = row(user, KEY, PHONE, "123456", NOW.plusMinutes(5), 0);
        verified.setVerifiedAt(NOW.minusSeconds(5));
        open(verified);
        assertThatThrownBy(() -> service.requireVerified(EMAIL, KEY, "0987654321"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("đã thay đổi");
        assertThatThrownBy(() -> service.requireVerified(EMAIL, KEY, "abc"))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("receiverPhone"));
        verify(otps, never()).markVerified(any(), any());
    }

    @Test
    void configuredLimitsDriveTheService() {
        properties.setOtpValidMinutes(3);
        properties.setOtpResendCooldownSeconds(10);
        properties.setOtpMaxAttempts(2);

        service.issue(EMAIL, KEY, PHONE);

        ArgumentCaptor<OrderOtpVerification> saved = ArgumentCaptor.forClass(OrderOtpVerification.class);
        verify(users).findByIdForUpdate(7L);
        verify(otps).save(saved.capture());
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(NOW.plusMinutes(3));
        verify(mailer).sendCodOtp(eq(EMAIL), eq("Khách Hàng"), anyString(), eq(3));

        OrderOtpVerification last = row(user, KEY, PHONE, "111111", NOW.plusMinutes(2), 0);
        ReflectionTestUtils.setField(last, "createdAt", NOW.minusSeconds(5));
        when(otps.findFirstByUserIdOrderByIdDesc(7L)).thenReturn(Optional.of(last));
        assertThatThrownBy(() -> service.issue(EMAIL, KEY, PHONE))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("đợi 5 giây");

        open(row(user, KEY, PHONE, "123456", NOW.plusMinutes(2), 1));
        assertThatThrownBy(() -> service.verify(EMAIL, KEY, "000000"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("quá nhiều lần");
        verify(otps, times(1)).addAttempt(99L);
    }
}
