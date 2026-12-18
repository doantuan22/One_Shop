package com.oneshop.service.cod;

import com.oneshop.config.CodProperties;
import com.oneshop.entity.OrderStatus;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CodPolicyServiceTest {

    @Mock
    private CodBlacklistRepository blacklistRepository;
    @Mock
    private OrderRepository orderRepository;

    private CodProperties properties;
    private CodPolicyService service;

    @BeforeEach
    void setUp() {
        properties = new CodProperties();
        service = new CodPolicyService(properties, blacklistRepository, orderRepository);
    }

    @Test
    void canonicalizePhoneNormalizesPlus84AndStripsSpaces() {
        assertThat(service.canonicalizePhone("0912345678")).isEqualTo("0912345678");
        assertThat(service.canonicalizePhone(" 091 234 5678 ")).isEqualTo("0912345678");
        assertThat(service.canonicalizePhone("+84912345678")).isEqualTo("0912345678");
        assertThat(service.canonicalizePhone("+84 912 345 678")).isEqualTo("0912345678");
        assertThat(service.canonicalizePhone("+84 0912 345 678")).isEqualTo("0912345678");
        assertThat(service.canonicalizePhone("   ")).isNull();
        assertThat(service.canonicalizePhone(null)).isNull();
    }

    @Test
    void addressHashIs64HexAndInvariantAcrossWhitespaceCaseCommaAndAccents() {
        String h1 = service.addressHash("12 Đường Thử Nghiệm, Phường Bến Nghé, Quận 1, TP. Hồ Chí Minh");
        String h2 = service.addressHash("  12  duong   thu nghiem ,Phuong Ben Nghe,  QUẬN 1 , tp. ho chi minh ");

        assertThat(h1).matches("^[0-9a-f]{64}$");
        assertThat(h1).isEqualTo(h2);
        assertThat(service.addressHash("   ")).isNull();
        assertThat(service.addressHash(null)).isNull();
    }

    @Test
    void thresholdAllowsEqualAndRequiresOtpAboveMaxAmountForCodOnly() {
        BigDecimal max = properties.getMaxAmount();
        assertThat(max).isEqualByComparingTo("5000000");
        when(blacklistRepository.isBlacklisted("0912345678", service.addressHash("12 Võ Văn Ngân"))).thenReturn(false);
        when(orderRepository.existsByUserIdAndPaymentMethodAndOrderStatusNot(7L, PaymentMethod.COD,
                OrderStatus.CANCELLED)).thenReturn(true);

        assertThat(service.decide(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", max, 7L))
                .isEqualTo(CodPolicyService.Decision.ALLOWED);
        service.requireCodAllowed(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", max);
        assertThat(service.blockReason(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", max)).isNull();

        BigDecimal over = max.add(BigDecimal.ONE);
        assertThat(service.decide(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", over, 7L))
                .isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);
        assertThat(service.blockReason(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", over)).isNull();
        service.requireCodAllowed(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", over);

        assertThat(service.decide(PaymentMethod.ONLINE, "0912345678", "12 Võ Văn Ngân", over, 7L))
                .isEqualTo(CodPolicyService.Decision.ALLOWED);
        assertThat(service.decide(PaymentMethod.PAY_AT_STORE, "0912345678", "12 Võ Văn Ngân", over, 7L))
                .isEqualTo(CodPolicyService.Decision.ALLOWED);
        verify(blacklistRepository, org.mockito.Mockito.times(6))
                .isBlacklisted("0912345678", service.addressHash("12 Võ Văn Ngân"));
    }

    @Test
    void firstTimeCodRequiresOtpAndBlacklistRemainsAHardBlock() {
        when(orderRepository.existsByUserIdAndPaymentMethodAndOrderStatusNot(7L, PaymentMethod.COD,
                OrderStatus.CANCELLED)).thenReturn(false);
        when(blacklistRepository.isBlacklisted("0912345678", service.addressHash("12 Võ Văn Ngân"))).thenReturn(false);

        assertThat(service.decide(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", new BigDecimal("100000"), 7L))
                .isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);

        when(blacklistRepository.isBlacklisted("0912345678", service.addressHash("12 Võ Văn Ngân"))).thenReturn(true);
        assertThat(service.decide(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân", new BigDecimal("100000"), 7L))
                .isEqualTo(CodPolicyService.Decision.BLOCKED);
        assertThatThrownBy(() -> service.requireCodAllowed(PaymentMethod.COD, "0912345678", "12 Võ Văn Ngân",
                new BigDecimal("100000")))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("paymentMethod");
                    assertThat(ex.getMessage()).contains("COD");
                });
    }

    @Test
    void onlineAndPayAtStoreSkipBlacklistLookup() {
        assertThat(service.decide(PaymentMethod.ONLINE, "+84 912 345 678", "12 Võ Văn Ngân",
                new BigDecimal("99000000"), 7L)).isEqualTo(CodPolicyService.Decision.ALLOWED);
        assertThat(service.decide(PaymentMethod.PAY_AT_STORE, "+84 912 345 678", null,
                new BigDecimal("99000000"), 7L)).isEqualTo(CodPolicyService.Decision.ALLOWED);
        assertThat(service.blockReason(PaymentMethod.ONLINE, "+84 912 345 678", "12 Võ Văn Ngân",
                new BigDecimal("99000000"))).isNull();
        assertThat(service.blockReason(PaymentMethod.PAY_AT_STORE, "+84 912 345 678", null,
                new BigDecimal("99000000"))).isNull();
        verifyNoInteractions(blacklistRepository, orderRepository);
    }
}
