package com.oneshop.service.cod;

import com.oneshop.config.CodProperties;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.repository.OrderRepository;
import com.oneshop.service.search.TextSearch;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * COD anti-fraud policy core (D8): phone/address canonicalization, SHA-256 address hashing shared with admin UI,
 * blacklist matching (phone-only, address-only, or composite), and the COD checkout decision.
 */
@Service
@Transactional(readOnly = true)
public class CodPolicyService {

    private static final String BLACKLIST_REASON =
            "Số điện thoại hoặc địa chỉ nhận hàng hiện không hỗ trợ thanh toán khi nhận hàng (COD). "
                    + "Vui lòng chọn thanh toán trực tuyến.";

    /** What checkout does for a COD order. */
    public enum Decision {
        /** COD may be placed without extra verification. */
        ALLOWED,
        /** COD is over the threshold or the account's first COD: a verified e-mail OTP is required. */
        OTP_REQUIRED,
        /** COD is refused outright (blacklisted phone/address). */
        BLOCKED
    }

    private final CodProperties codProperties;
    private final CodBlacklistRepository blacklistRepository;
    private final OrderRepository orderRepository;

    public CodPolicyService(CodProperties codProperties, CodBlacklistRepository blacklistRepository,
                            OrderRepository orderRepository) {
        this.codProperties = codProperties;
        this.blacklistRepository = blacklistRepository;
        this.orderRepository = orderRepository;
    }

    /**
     * Strips all whitespace and normalizes leading {@code +84} to {@code 0}; returns {@code null} when blank.
     */
    public String canonicalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String stripped = phone.replaceAll("\\s+", "");
        if (stripped.isEmpty()) {
            return null;
        }
        if (stripped.startsWith("+84")) {
            String rest = stripped.substring(3);
            if (rest.isEmpty()) {
                return null;
            }
            return rest.startsWith("0") ? rest : "0" + rest;
        }
        return stripped;
    }

    /**
     * Normalizes an address for deterministic hashing: folds Vietnamese accents, lowercases, normalizes comma spacing,
     * and collapses whitespace; returns {@code null} when blank.
     */
    public String canonicalizeAddress(String address) {
        if (address == null) {
            return null;
        }
        String normalized = TextSearch.normalize(address)
                .replaceAll("\\s*,\\s*", ", ")
                .replaceAll("\\s+", " ")
                .trim();
        return normalized.isEmpty() ? null : normalized;
    }

    /**
     * Lowercase 64-character SHA-256 hex digest of {@link #canonicalizeAddress(String)}, or {@code null} when blank.
     */
    public String addressHash(String address) {
        String canonical = canonicalizeAddress(address);
        if (canonical == null) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    /**
     * Checks whether the canonical phone and/or hashed address matches any phone-only, address-only, or composite
     * blacklist entry.
     */
    public boolean isBlacklisted(String phone, String address) {
        String canonicalPhone = canonicalizePhone(phone);
        String hash = addressHash(address);
        if (canonicalPhone == null && hash == null) {
            return false;
        }
        return blacklistRepository.isBlacklisted(canonicalPhone, hash);
    }

    public boolean exceedsThreshold(BigDecimal total) {
        BigDecimal maxAmount = codProperties.getMaxAmount();
        return total != null && maxAmount != null && total.compareTo(maxAmount) > 0;
    }

    /**
     * True when the account has no prior non-cancelled COD Order; such first-time COD orders need OTP verification.
     */
    public boolean isFirstTimeCod(Long userId) {
        if (userId == null) {
            return true;
        }
        return !orderRepository.existsByUserIdAndPaymentMethodAndOrderStatusNot(userId, PaymentMethod.COD,
                OrderStatus.CANCELLED);
    }

    /**
     * The COD checkout decision: blacklist is always a hard block; a total over the COD threshold or a first-time COD
     * account requires OTP verification; everything else is allowed. Non-COD methods are always ALLOWED.
     */
    public Decision decide(PaymentMethod method, String phone, String address, BigDecimal total, Long userId) {
        if (method != PaymentMethod.COD) {
            return Decision.ALLOWED;
        }
        if (isBlacklisted(phone, address)) {
            return Decision.BLOCKED;
        }
        if (exceedsThreshold(total) || isFirstTimeCod(userId)) {
            return Decision.OTP_REQUIRED;
        }
        return Decision.ALLOWED;
    }

    /**
     * Returns the Vietnamese reason COD is hard-blocked for these checkout inputs, or {@code null} when not blocked or
     * when {@code method} is not {@link PaymentMethod#COD}. Threshold is no longer a hard block: it needs OTP.
     */
    public String blockReason(PaymentMethod method, String phone, String address, BigDecimal total) {
        if (method != PaymentMethod.COD) {
            return null;
        }
        if (isBlacklisted(phone, address)) {
            return BLACKLIST_REASON;
        }
        return null;
    }

    /**
     * Enforces the hard COD block (blacklist) for {@code paymentMethod}; throws {@link BadRequestException} when
     * blacklisted. Over-threshold COD is not refused here: {@link #decide} marks it OTP_REQUIRED.
     */
    public void requireCodAllowed(PaymentMethod method, String phone, String address, BigDecimal total) {
        String reason = blockReason(method, phone, address, total);
        if (reason != null) {
            throw new BadRequestException("paymentMethod", reason);
        }
    }
}
