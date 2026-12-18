package com.oneshop;

import com.oneshop.config.CodProperties;
import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.CheckoutPreviewResponse;
import com.oneshop.dto.response.CheckoutResultResponse;
import com.oneshop.entity.AddressCodes;
import com.oneshop.entity.CodBlacklist;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.entity.User;
import com.oneshop.exception.BadRequestException;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.CodBlacklistRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.UserRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.OtpMailSender;
import com.oneshop.service.allocation.AddressCatalogue;
import com.oneshop.service.cod.CodOtpService;
import com.oneshop.service.cod.CodPolicyService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/**
 * COD anti-fraud policy core + checkout enforcement (D8): blacklist stays a hard block, while over-threshold or
 * first-time COD requires a verified e-mail OTP. Also covers ONLINE immunity, wrong-phone refusal, the linked OTP row
 * and repeat COD customers under the threshold.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class CodPolicyCheckoutDatabaseIntegrationTest {

    private static final String ALICE = "khachhang1@example.com";
    private static final String ADMIN = "admin@example.com";
    private static final String PHONE = "0911111111";
    private static final String STREET = "12 Võ Văn Ngân";
    private static final String OTHER_STREET = "88 Nguyễn Đình Chiểu";
    private static final AddressCodes ALICE_CODES = new AddressCodes("79", "769", "26815");

    @PersistenceContext
    EntityManager entityManager;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    CheckoutService checkoutService;
    @Autowired
    CartService cartService;
    @Autowired
    CartRepository cartRepository;
    @Autowired
    CartItemRepository cartItemRepository;
    @Autowired
    ProductRepository productRepository;
    @Autowired
    UserRepository userRepository;
    @Autowired
    CodBlacklistRepository blacklistRepository;
    @Autowired
    CodPolicyService codPolicyService;
    @Autowired
    CodOtpService codOtps;
    @Autowired
    CodProperties codProperties;
    @Autowired
    AddressCatalogue addressCatalogue;
    @MockitoBean
    OtpMailSender mailer;

    @BeforeEach
    void onlyOnTheTestDatabase() {
        assumeTrue(new SeedGuardV3(jdbc).isTestDatabase(), "run with DB_NAME=oneshop*_test");
    }

    private List<Long> cart(String sku, int quantity) {
        cartRepository.findByUserEmail(ALICE).ifPresent(c -> cartItemRepository.deleteAll(cartItemRepository.findByCartId(c.getId())));
        entityManager.flush();
        entityManager.clear();
        cartService.addItem(ALICE, AddCartItemRequest.forProduct(productRepository.findBySku(sku).orElseThrow().getId(), quantity));
        entityManager.flush();
        entityManager.clear();
        return cartRepository.findByUserEmail(ALICE).map(c -> cartItemRepository.findByCartIdOrderByIdAsc(c.getId()))
                .orElseThrow().stream().map(line -> line.getId()).toList();
    }

    private PlaceOrderRequest delivery(List<Long> ids, PaymentMethod method, String phone, String street) {
        return new PlaceOrderRequest(ids, FulfillmentType.DELIVERY, method, "Phạm Thu Hà", phone,
                street, null, null, null);
    }

    private PlaceOrderRequest deliveryKeyed(List<Long> ids, PaymentMethod method, String phone, String street,
                                            String key) {
        return delivery(ids, method, phone, street).withKey(key);
    }

    private String issueAndVerify(String key, String phone) {
        codOtps.issue(ALICE, key, phone);
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendCodOtp(eq(ALICE), anyString(), code.capture(), anyInt());
        codOtps.verify(ALICE, key, code.getValue());
        return code.getValue();
    }

    private void addBlacklist(String phone, String formattedAddress, String reason) {
        User admin = userRepository.findByEmail(ADMIN).orElseThrow();
        CodBlacklist entry = new CodBlacklist();
        entry.setPhone(phone == null ? null : codPolicyService.canonicalizePhone(phone));
        entry.setAddressHash(formattedAddress == null ? null : codPolicyService.addressHash(formattedAddress));
        entry.setReason(reason);
        entry.setCreatedBy(admin);
        blacklistRepository.saveAndFlush(entry);
    }

    private String formatted(String street) {
        return addressCatalogue.format(street, ALICE_CODES);
    }

    @Test
    @DisplayName("First-time and over-threshold COD require OTP instead of hard refusal; ONLINE stays unaffected")
    void thresholdAndFirstTimeCodRequireOtpInsteadOfRefusal() {
        assertThat(codProperties.getMaxAmount()).isEqualByComparingTo("5000000");

        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        CheckoutPreviewResponse allowedPreview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, STREET);
        BigDecimal total = allowedPreview.grandTotal();
        assertThat(total).isNotNull();
        assertThat(allowedPreview.codBlockedReason()).isNull();
        assertThat(allowedPreview.codDecision()).isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);

        BigDecimal originalMax = codProperties.getMaxAmount();
        try {
            codProperties.setMaxAmount(total.subtract(BigDecimal.ONE));
            long sessionsBefore = jdbc.queryForObject("select count(*) from checkout_sessions", Long.class);
            long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

            CheckoutPreviewResponse overPreview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                    PaymentMethod.COD, null, STREET);
            assertThat(overPreview.codDecision()).isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);
            assertThat(overPreview.codBlockedReason()).isNull();

            assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                    deliveryKeyed(ids, PaymentMethod.COD, PHONE, STREET, "over-key-1")))
                    .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                        assertThat(ex.getField()).isEqualTo("otp");
                        assertThat(ex.getMessage()).contains("chưa được xác minh");
                    });
            assertThat(jdbc.queryForObject("select count(*) from checkout_sessions", Long.class)).isEqualTo(sessionsBefore);
            assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

            // ONLINE is unaffected even when total exceeds COD maxAmount
            CheckoutResultResponse onlineResult = checkoutService.placeOrder(ALICE,
                    delivery(ids, PaymentMethod.ONLINE, PHONE, STREET));
            assertThat(onlineResult.orders()).hasSize(1);

            // Exactly at threshold: still first-time COD, so a verified OTP lets COD through
            List<Long> idsAtBoundary = cart("SIMPLE-PURIFY-150", 1);
            codProperties.setMaxAmount(total);
            CheckoutPreviewResponse exactPreview = checkoutService.preview(ALICE, idsAtBoundary, FulfillmentType.DELIVERY,
                    PaymentMethod.COD, null, STREET);
            assertThat(exactPreview.codBlockedReason()).isNull();
            assertThat(exactPreview.codDecision()).isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);

            issueAndVerify("boundary-key-2", PHONE);
            CheckoutResultResponse codResult = checkoutService.placeOrder(ALICE,
                    deliveryKeyed(idsAtBoundary, PaymentMethod.COD, PHONE, STREET, "boundary-key-2"));
            assertThat(codResult.orders()).hasSize(1);
            assertThat(codResult.orders().getFirst().paymentMethod()).isEqualTo(PaymentMethod.COD);
        } finally {
            codProperties.setMaxAmount(originalMax);
        }
    }

    @Test
    @DisplayName("Default 5M threshold requires OTP for high-value COD; verified OTP places it and ONLINE needs none")
    void defaultFiveMillionThresholdRequiresOtpForHighValueCod() {
        List<Long> ids = cart("CERAVE-CREAM-340", 12); // 12 * 450,000 = 5,400,000 > 5,000,000
        CheckoutPreviewResponse preview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, STREET);
        assertThat(preview.codDecision()).isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);
        assertThat(preview.codBlockedReason()).isNull();
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids, PaymentMethod.COD, PHONE, STREET, "high-value-key-1")))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("otp");
                    assertThat(ex.getMessage()).contains("chưa được xác minh");
                });
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        CheckoutResultResponse onlineResult = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, PHONE, STREET));
        assertThat(onlineResult.orders()).hasSize(1);

        List<Long> again = cart("CERAVE-CREAM-340", 12);
        issueAndVerify("high-value-key-2", PHONE);
        CheckoutResultResponse codResult = checkoutService.placeOrder(ALICE,
                deliveryKeyed(again, PaymentMethod.COD, PHONE, STREET, "high-value-key-2"));
        assertThat(codResult.orders()).hasSize(1);
        assertThat(codResult.orders().getFirst().paymentMethod()).isEqualTo(PaymentMethod.COD);
    }

    @Test
    @DisplayName("First-time COD requires OTP; a verified OTP places the Order and links the OTP row's order_id")
    void firstTimeCodRequiresOtpAndVerifiedOtpPlacesOrderAndLinksRow() {
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        CheckoutPreviewResponse preview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, STREET);
        assertThat(preview.codDecision()).isEqualTo(CodPolicyService.Decision.OTP_REQUIRED);
        assertThat(preview.codBlockedReason()).isNull();

        String key = "first-cod-key";
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids, PaymentMethod.COD, PHONE, STREET, key)))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("otp");
                    assertThat(ex.getMessage()).contains("chưa được xác minh");
                });
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        issueAndVerify(key, PHONE);
        CheckoutResultResponse result = checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids, PaymentMethod.COD, PHONE, STREET, key));
        assertThat(result.orders()).hasSize(1);
        long orderId = result.orders().getFirst().orderId();
        assertThat(result.orders().getFirst().paymentMethod()).isEqualTo(PaymentMethod.COD);

        Long linkedOrderId = jdbc.queryForObject(
                "select order_id from order_otp_verifications where user_id = "
                        + "(select user_id from users where email = ?) and checkout_ref = ? and verified_at is not null",
                Long.class, ALICE, key);
        assertThat(linkedOrderId).isEqualTo(orderId);
        Long linkedCheckoutId = jdbc.queryForObject(
                "select checkout_id from order_otp_verifications where order_id = ?", Long.class, orderId);
        assertThat(linkedCheckoutId).isEqualTo(result.checkoutId());
    }

    @Test
    @DisplayName("A verified OTP for one phone is rejected when the placement uses a different receiver phone")
    void verifiedOtpWithWrongPhoneIsRejected() {
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        String key = "wrong-phone-key";
        issueAndVerify(key, PHONE);
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids, PaymentMethod.COD, "0987654321", STREET, key)))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("otp");
                    assertThat(ex.getMessage()).contains("đã thay đổi");
                });
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);
    }

    @Test
    @DisplayName("A repeat COD customer under the threshold needs no OTP for the next COD order")
    void repeatCodCustomerUnderThresholdNeedsNoOtp() {
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        String firstKey = "repeat-key-1";
        issueAndVerify(firstKey, PHONE);
        CheckoutResultResponse first = checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids, PaymentMethod.COD, PHONE, STREET, firstKey));
        assertThat(first.orders()).hasSize(1);

        List<Long> next = cart("SIMPLE-PURIFY-150", 1);
        CheckoutPreviewResponse preview = checkoutService.preview(ALICE, next, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, STREET);
        assertThat(preview.codDecision()).isEqualTo(CodPolicyService.Decision.ALLOWED);
        assertThat(preview.codBlockedReason()).isNull();

        CheckoutResultResponse second = checkoutService.placeOrder(ALICE,
                deliveryKeyed(next, PaymentMethod.COD, PHONE, STREET, "repeat-key-2"));
        assertThat(second.orders()).hasSize(1);
        assertThat(second.orders().getFirst().paymentMethod()).isEqualTo(PaymentMethod.COD);
    }

    @Test
    @DisplayName("ONLINE checkout never requires OTP, even for a first-time COD account")
    void onlineCheckoutNeverRequiresOtp() {
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        long otpBefore = jdbc.queryForObject("select count(*) from order_otp_verifications", Long.class);

        CheckoutResultResponse online = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, PHONE, STREET));

        assertThat(online.orders()).hasSize(1);
        assertThat(online.orders().getFirst().paymentMethod()).isEqualTo(PaymentMethod.ONLINE);
        assertThat(jdbc.queryForObject("select count(*) from order_otp_verifications", Long.class))
                .isEqualTo(otpBefore);
    }

    @Test
    @DisplayName("Blacklist hard-blocks COD even when an OTP was verified; ONLINE stays allowed")
    void blacklistRemainsHardBlockEvenWithVerifiedOtp() {
        addBlacklist(PHONE, null, "Bom hàng nhiều lần");
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        CheckoutPreviewResponse preview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, STREET);
        assertThat(preview.codDecision()).isEqualTo(CodPolicyService.Decision.BLOCKED);
        assertThat(preview.codBlockedReason()).contains("không hỗ trợ");

        String key = "blacklisted-key";
        issueAndVerify(key, PHONE);
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids, PaymentMethod.COD, PHONE, STREET, key)))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("paymentMethod");
                    assertThat(ex.getMessage()).contains("COD");
                });
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        CheckoutResultResponse online = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, PHONE, STREET));
        assertThat(online.orders()).hasSize(1);
    }

    @Test
    @DisplayName("Phone-only blacklist matches across +84/0/spaces and leaves ONLINE unaffected")
    void phoneOnlyBlacklistBlocksCodCanonicalizedAndAllowsOnline() {
        addBlacklist("0988777666", null, "Bom hàng nhiều lần");
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.COD, "+84 988 777 666", STREET)))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("paymentMethod"));
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        CheckoutResultResponse online = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, "+84 988 777 666", STREET));
        assertThat(online.orders()).hasSize(1);
    }

    @Test
    @DisplayName("Address-only blacklist matches canonicalized SHA-256 regardless of spacing/case/accents")
    void addressOnlyBlacklistBlocksCodAndAllowsOnline() {
        addBlacklist(null, formatted(STREET), "Địa chỉ hoàn hàng");
        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

        CheckoutPreviewResponse preview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, "  12  vo  van ngan ");
        assertThat(preview.codBlockedReason()).isNotNull();
        assertThat(preview.codDecision()).isEqualTo(CodPolicyService.Decision.BLOCKED);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.COD, PHONE, "  12  VO  VAN NGAN ")))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("paymentMethod"));
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        CheckoutResultResponse online = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, PHONE, "  12  VO  VAN NGAN "));
        assertThat(online.orders()).hasSize(1);
    }

    @Test
    @DisplayName("Composite blacklist blocks exact phone+address pair, but allows same phone at different address")
    void compositeBlacklistRequiresBothPhoneAndAddress() {
        addBlacklist(PHONE, formatted(STREET), "Bom hàng tại địa chỉ cũ");

        // Same phone + DIFFERENT address -> allowed after the first-time COD OTP
        List<Long> ids1 = cart("SIMPLE-PURIFY-150", 1);
        String firstKey = "composite-key-1";
        issueAndVerify(firstKey, "+84 911 111 111");
        CheckoutResultResponse differentAddress = checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids1, PaymentMethod.COD, "+84 911 111 111", OTHER_STREET, firstKey));
        assertThat(differentAddress.orders()).hasSize(1);

        // DIFFERENT phone + same address -> allowed (now a repeat COD customer under the threshold)
        List<Long> ids2 = cart("SIMPLE-PURIFY-150", 1);
        CheckoutResultResponse differentPhone = checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids2, PaymentMethod.COD, "0977666555", STREET, "composite-key-2"));
        assertThat(differentPhone.orders()).hasSize(1);

        // Exact phone + address match -> rejected (hard block)
        List<Long> ids3 = cart("SIMPLE-PURIFY-150", 1);
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                deliveryKeyed(ids3, PaymentMethod.COD, "+84 911 111 111", "12 vo van ngan", "composite-key-3")))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("paymentMethod"));
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);
    }

    @Test
    @DisplayName("Admin paged search filters cod_blacklist by phone, addressHash, or reason")
    void adminPagedSearchFiltersEntries() {
        addBlacklist("0981234567", null, "Khách bom hàng lần 2");
        addBlacklist(null, formatted(OTHER_STREET), "Địa chỉ ảo");

        Page<CodBlacklist> all = blacklistRepository.searchAdmin("", PageRequest.of(0, 10));
        assertThat(all.getTotalElements()).isGreaterThanOrEqualTo(2);

        Page<CodBlacklist> byPhone = blacklistRepository.searchAdmin("%0981234567%", PageRequest.of(0, 10));
        assertThat(byPhone.getContent()).extracting(CodBlacklist::getPhone).containsExactly("0981234567");

        Page<CodBlacklist> byReason = blacklistRepository.searchAdmin("%địa chỉ ảo%", PageRequest.of(0, 10));
        assertThat(byReason.getContent()).hasSize(1);
        assertThat(byReason.getContent().getFirst().getAddressHash()).isEqualTo(codPolicyService.addressHash(formatted(OTHER_STREET)));
    }
}
