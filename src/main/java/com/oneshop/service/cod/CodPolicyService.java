package com.oneshop.service.cod;

import com.oneshop.config.CodProperties;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.service.search.TextSearch;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.HexFormat;
import java.util.Locale;

/**
 * COD anti-fraud policy core (D8): phone/address canonicalization, SHA-256 address hashing shared with admin UI,
 * blacklist matching (phone-only, address-only, or composite), and order total threshold enforcement.
 */
@Service
@Transactional(readOnly = true)
public class CodPolicyService {

    private final CodProperties codProperties;
    private final CodBlacklistRepository blacklistRepository;

    public CodPolicyService(CodProperties codProperties, CodBlacklistRepository blacklistRepository) {
        this.codProperties = codProperties;
        this.blacklistRepository = blacklistRepository;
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
     * Returns the Vietnamese reason COD is blocked for these checkout inputs, or {@code null} when allowed or when
     * {@code method} is not {@link PaymentMethod#COD}.
     */
    public String blockReason(PaymentMethod method, String phone, String address, BigDecimal total) {
        if (method != PaymentMethod.COD) {
            return null;
        }
        if (isBlacklisted(phone, address)) {
            return "Số điện thoại hoặc địa chỉ nhận hàng hiện không hỗ trợ thanh toán khi nhận hàng (COD). "
                    + "Vui lòng chọn thanh toán trực tuyến.";
        }
        if (exceedsThreshold(total)) {
            return "Đơn hàng vượt hạn mức thanh toán khi nhận hàng (COD) tối đa "
                    + formatVnd(codProperties.getMaxAmount()) + ". Vui lòng chọn thanh toán trực tuyến.";
        }
        return null;
    }

    /**
     * Enforces COD eligibility at order placement; throws {@link BadRequestException} on {@code paymentMethod} if
     * blocked.
     */
    public void requireCodAllowed(PaymentMethod method, String phone, String address, BigDecimal total) {
        String reason = blockReason(method, phone, address, total);
        if (reason != null) {
            throw new BadRequestException("paymentMethod", reason);
        }
    }

    private static String formatVnd(BigDecimal amount) {
        DecimalFormat format = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.GERMANY));
        return format.format(amount) + " ₫";
    }
}
