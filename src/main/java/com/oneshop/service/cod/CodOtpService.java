package com.oneshop.service.cod;

import com.oneshop.config.CodProperties;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.entity.OrderOtpVerification;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.OrderOtpVerificationRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.OtpMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * One-time verification code for COD orders that the policy flags (over the COD threshold or a first-time COD
 * customer, P2 / D8). The code is sent by e-mail to the account's own address, so it proves the account (the
 * signed-in customer), not that the receiver phone belongs to that account holder. The row records the receiver
 * phone named by the form, but a real SMS provider / phone-ownership check is future work.
 *
 * <p>Rows live in {@code order_otp_verifications} bound to the checkout form's idempotency key as {@code checkout_ref}
 * (the order is linked later by {@code placeOrder}); the code is stored only as a bcrypt hash and is never logged.
 * Older codes for the same account and checkout form become unreachable as soon as a new one is issued, and a code
 * dies when it expires or after too many wrong tries. Rate limits (resend cool-down and hourly cap) are per account
 * because the message goes to the account's e-mail and rotating the per-page idempotency key must not bypass them.
 */
@Service
public class CodOtpService {

    private static final String KEY_PATTERN = "[!-~]{1,128}";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final OrderOtpVerificationRepository otps;
    private final PasswordEncoder encoder;
    private final OtpMailSender mailer;
    private final CodProperties properties;
    private final CodPolicyService codPolicy;
    private final Clock clock;

    public CodOtpService(UserRepository users, OrderOtpVerificationRepository otps, PasswordEncoder encoder,
                         OtpMailSender mailer, CodProperties properties, CodPolicyService codPolicy, Clock clock) {
        this.users = users;
        this.otps = otps;
        this.encoder = encoder;
        this.mailer = mailer;
        this.properties = properties;
        this.codPolicy = codPolicy;
        this.clock = clock;
    }

    /**
     * Sends a fresh 6-digit code to the active account's e-mail, bound to that account, the checkout form's
     * idempotency key and the canonical receiver phone. Refused while the resend cool-down or the hourly issue cap
     * applies. If the mail cannot be sent nothing is kept (the transaction rolls back).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void issue(String customerEmail, String checkoutRef, String receiverPhone) {
        User user = requireActiveAccount(customerEmail);
        // Serialize issue attempts per account so cooldown and hourly quota cannot race under concurrency.
        user = users.findByIdForUpdate(user.getId()).orElse(user);
        if (!user.isActive()) {
            throw new BadRequestException("email", "Tài khoản này đã bị vô hiệu hóa. Vui lòng liên hệ OneShop.");
        }
        String key = requireCheckoutRef(checkoutRef);
        String phone = canonicalPhone(receiverPhone);
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);

        otps.findFirstByUserIdOrderByIdDesc(user.getId()).ifPresent(last -> {
            long wait = properties.getOtpResendCooldownSeconds()
                    - Duration.between(last.getCreatedAt(), now).getSeconds();
            if (wait > 0) {
                throw new BadRequestException("otp", "Vui lòng đợi " + wait + " giây trước khi gửi lại mã.");
            }
        });
        if (otps.countByUserIdAndCreatedAtAfter(user.getId(), now.minusHours(1))
                >= properties.getOtpMaxIssuesPerHour()) {
            throw new BadRequestException("otp", "Bạn đã yêu cầu mã quá nhiều lần. Vui lòng thử lại sau 1 giờ.");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        OrderOtpVerification row = new OrderOtpVerification();
        row.setUser(user);
        row.setCheckoutRef(key);
        row.setPhone(phone);
        row.setCodeHash(encoder.encode(code));
        row.setExpiresAt(now.plusMinutes(properties.getOtpValidMinutes()));
        row.setAttempts(0);
        otps.save(row);
        try {
            mailer.sendCodOtp(user.getEmail(), user.getFullName(), code, properties.getOtpValidMinutes());
        } catch (OtpMailSender.MailUnavailableException ex) {
            throw new BadRequestException("otp", ex.getMessage());
        }
    }

    /**
     * Checks the code the customer typed for this checkout form. A right code marks the newest code row verified
     * (it stays usable by {@link #requireVerified} until it expires); a wrong code only counts a try, hence
     * {@code noRollbackFor}. The lookup is scoped to the signed-in account, so another customer can never verify or
     * burn this account's code.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = BadRequestException.class)
    public void verify(String customerEmail, String checkoutRef, String rawOtp) {
        User user = requireActiveAccount(customerEmail);
        String key = requireCheckoutRef(checkoutRef);
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);

        OrderOtpVerification row = otps.findTopByUserIdAndCheckoutRefOrderByIdDesc(user.getId(), key)
                .orElseThrow(() -> new BadRequestException("otp",
                        "Chưa có mã OTP hợp lệ cho phiên đặt hàng này. Vui lòng gửi mã mới."));
        if (!row.getExpiresAt().isAfter(now)) {
            throw new BadRequestException("otp", "Mã OTP đã hết hạn. Vui lòng gửi mã mới.");
        }
        if (row.getVerifiedAt() != null) {
            return;
        }
        int maxAttempts = properties.getOtpMaxAttempts();
        if (row.getAttempts() >= maxAttempts) {
            throw new BadRequestException("otp", "Bạn đã nhập sai quá nhiều lần. Vui lòng gửi mã mới.");
        }
        String otp = rawOtp == null ? "" : rawOtp.trim();
        if (!encoder.matches(otp, row.getCodeHash())) {
            otps.addAttempt(row.getId());
            int left = maxAttempts - (row.getAttempts() + 1);
            if (left <= 0) {
                throw new BadRequestException("otp", "Bạn đã nhập sai quá nhiều lần. Vui lòng gửi mã mới.");
            }
            throw new BadRequestException("otp", "Mã OTP không đúng. Bạn còn " + left + " lần thử.");
        }
        otps.markVerified(row.getId(), now);
    }

    /**
     * What order placement calls for a COD order that needs OTP: returns the verified code row only when this
     * account has a verified, unexpired code for this checkout form and the same canonical receiver phone (the
     * caller links {@code order_id} on the returned row after creating the Order).
     *
     * @throws BadRequestException when the form was not verified, the code expired, or the receiver phone changed
     *                             since it was verified
     */
    @Transactional(readOnly = true)
    public OrderOtpVerification requireVerified(String customerEmail, String checkoutRef, String receiverPhone) {
        User user = requireActiveAccount(customerEmail);
        String key = requireCheckoutRef(checkoutRef);
        String phone = canonicalPhone(receiverPhone);
        LocalDateTime now = LocalDateTime.now(clock).withNano(0);

        OrderOtpVerification row = otps.findFirstByUserIdAndCheckoutRefOrderByIdDesc(user.getId(), key)
                .orElseThrow(CodOtpService::notVerified);
        if (row.getVerifiedAt() == null) {
            throw notVerified();
        }
        if (!row.getExpiresAt().isAfter(now)) {
            throw new BadRequestException("otp", "Mã OTP xác minh đã hết hạn. Vui lòng gửi mã mới.");
        }
        if (!row.getPhone().equals(phone)) {
            throw new BadRequestException("otp",
                    "Số điện thoại nhận hàng đã thay đổi so với lúc xác minh OTP. Vui lòng gửi mã mới.");
        }
        return row;
    }

    private static BadRequestException notVerified() {
        return new BadRequestException("otp",
                "Phiên đặt hàng này chưa được xác minh mã OTP cho thanh toán khi nhận hàng (COD). "
                        + "Vui lòng gửi và nhập mã OTP.");
    }

    private static String requireCheckoutRef(String raw) {
        String key = raw == null ? "" : raw;
        if (!key.matches(KEY_PATTERN)) {
            throw new BadRequestException("idempotencyKey", "Khóa đặt hàng không hợp lệ.");
        }
        return key;
    }

    private String canonicalPhone(String rawPhone) {
        String raw = rawPhone == null ? "" : rawPhone.trim();
        if (!raw.matches(PlaceOrderRequest.RECEIVER_PHONE_REGEX)) {
            throw new BadRequestException("receiverPhone", "Số điện thoại không hợp lệ");
        }
        String canonical = codPolicy.canonicalizePhone(raw);
        if (canonical == null || canonical.length() > 20) {
            throw new BadRequestException("receiverPhone", "Số điện thoại không hợp lệ");
        }
        return canonical;
    }

    private User requireActiveAccount(String email) {
        String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new BadRequestException("email", "Vui lòng nhập email");
        }
        User user = users.findByEmail(normalized)
                .orElseThrow(() -> new BadRequestException("email", "Email này chưa được đăng ký trong hệ thống."));
        if (!user.isActive()) {
            throw new BadRequestException("email", "Tài khoản này đã bị vô hiệu hóa. Vui lòng liên hệ OneShop.");
        }
        return user;
    }
}
