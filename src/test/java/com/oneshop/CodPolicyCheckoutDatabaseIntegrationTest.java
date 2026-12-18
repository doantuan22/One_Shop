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
import com.oneshop.service.allocation.AddressCatalogue;
import com.oneshop.service.cod.CodPolicyService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * COD anti-fraud policy core + checkout enforcement (D1a): threshold boundary, phone-only / address-only /
 * composite blacklist matching, and ONLINE immunity.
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
    CodProperties codProperties;
    @Autowired
    AddressCatalogue addressCatalogue;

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
    @DisplayName("Threshold boundary: sessionTotal == maxAmount allows COD, > maxAmount rejects COD; ONLINE unaffected")
    void thresholdBoundaryEnforcedForCodOnly() {
        assertThat(codProperties.getMaxAmount()).isEqualByComparingTo("5000000");

        List<Long> ids = cart("SIMPLE-PURIFY-150", 1);
        CheckoutPreviewResponse allowedPreview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, STREET);
        BigDecimal total = allowedPreview.grandTotal();
        assertThat(total).isNotNull();

        BigDecimal originalMax = codProperties.getMaxAmount();
        try {
            codProperties.setMaxAmount(total.subtract(BigDecimal.ONE));
            long sessionsBefore = jdbc.queryForObject("select count(*) from checkout_sessions", Long.class);
            long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

            CheckoutPreviewResponse blockedPreview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY,
                    PaymentMethod.COD, null, STREET);
            assertThat(blockedPreview.codBlockedReason()).contains("hạn mức");

            assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                    delivery(ids, PaymentMethod.COD, "0911111111", STREET)))
                    .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                        assertThat(ex.getField()).isEqualTo("paymentMethod");
                        assertThat(ex.getMessage()).contains("hạn mức");
                    });
            assertThat(jdbc.queryForObject("select count(*) from checkout_sessions", Long.class)).isEqualTo(sessionsBefore);
            assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

            // ONLINE is unaffected even when total exceeds COD maxAmount
            CheckoutResultResponse onlineResult = checkoutService.placeOrder(ALICE,
                    delivery(ids, PaymentMethod.ONLINE, "0911111111", STREET));
            assertThat(onlineResult.orders()).hasSize(1);

            // Exactly at threshold: COD succeeds
            List<Long> idsAtBoundary = cart("SIMPLE-PURIFY-150", 1);
            codProperties.setMaxAmount(total);
            CheckoutPreviewResponse exactPreview = checkoutService.preview(ALICE, idsAtBoundary, FulfillmentType.DELIVERY,
                    PaymentMethod.COD, null, STREET);
            assertThat(exactPreview.codBlockedReason()).isNull();

            CheckoutResultResponse codResult = checkoutService.placeOrder(ALICE,
                    delivery(idsAtBoundary, PaymentMethod.COD, "0911111111", STREET));
            assertThat(codResult.orders()).hasSize(1);
            assertThat(codResult.orders().getFirst().paymentMethod()).isEqualTo(PaymentMethod.COD);
        } finally {
            codProperties.setMaxAmount(originalMax);
        }
    }

    @Test
    @DisplayName("Default 5M threshold blocks > 5,000,000 VND COD order without altering config")
    void defaultFiveMillionThresholdBlocksHighValueCod() {
        List<Long> ids = cart("CERAVE-CREAM-340", 12); // 12 * 450,000 = 5,400,000 > 5,000,000
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.COD, "0911111111", STREET)))
                .isInstanceOfSatisfying(BadRequestException.class, ex -> {
                    assertThat(ex.getField()).isEqualTo("paymentMethod");
                    assertThat(ex.getMessage()).contains("5.000.000");
                });
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        CheckoutResultResponse onlineResult = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, "0911111111", STREET));
        assertThat(onlineResult.orders()).hasSize(1);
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

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.COD, "0911111111", "  12  VO  VAN NGAN ")))
                .isInstanceOfSatisfying(BadRequestException.class, ex ->
                        assertThat(ex.getField()).isEqualTo("paymentMethod"));
        assertThat(jdbc.queryForObject("select count(*) from orders", Long.class)).isEqualTo(ordersBefore);

        CheckoutResultResponse online = checkoutService.placeOrder(ALICE,
                delivery(ids, PaymentMethod.ONLINE, "0911111111", "  12  VO  VAN NGAN "));
        assertThat(online.orders()).hasSize(1);
    }

    @Test
    @DisplayName("Composite blacklist blocks exact phone+address pair, but allows same phone at different address")
    void compositeBlacklistRequiresBothPhoneAndAddress() {
        addBlacklist("0911111111", formatted(STREET), "Bom hàng tại địa chỉ cũ");

        // Same phone + DIFFERENT address -> allowed
        List<Long> ids1 = cart("SIMPLE-PURIFY-150", 1);
        CheckoutResultResponse differentAddress = checkoutService.placeOrder(ALICE,
                delivery(ids1, PaymentMethod.COD, "+84 911 111 111", OTHER_STREET));
        assertThat(differentAddress.orders()).hasSize(1);

        // DIFFERENT phone + same address -> allowed
        List<Long> ids2 = cart("SIMPLE-PURIFY-150", 1);
        CheckoutResultResponse differentPhone = checkoutService.placeOrder(ALICE,
                delivery(ids2, PaymentMethod.COD, "0977666555", STREET));
        assertThat(differentPhone.orders()).hasSize(1);

        // Exact phone + address match -> rejected
        List<Long> ids3 = cart("SIMPLE-PURIFY-150", 1);
        long ordersBefore = jdbc.queryForObject("select count(*) from orders", Long.class);
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE,
                delivery(ids3, PaymentMethod.COD, "+84 911 111 111", "12 vo van ngan")))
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
