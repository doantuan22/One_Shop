package com.oneshop;

import com.oneshop.dto.response.ImageUploadResult;
import com.oneshop.dto.response.OrderReturnResponse;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.exception.BadRequestException;
import com.oneshop.service.CloudinaryService;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import com.oneshop.service.fulfillment.FulfillmentAction;
import com.oneshop.service.fulfillment.StaffFulfillmentService;
import com.oneshop.service.returns.CustomerOrderReturnService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * D8 part: a customer may request at most the configured number of returns per calendar month.
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true",
        "oneshop.payment.timeout-worker-enabled=false",
        "oneshop.returns.max-per-customer-per-month=1"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
class OrderReturnLimitDatabaseIntegrationTest {

    static final String ALICE = "khachhang1@example.com";
    static final String STAFF_THUDUC = "staff.thuduc@example.com";
    static final String STAFF_GOVAP = "staff.govap@example.com";
    static final String SERUM = "SIMPLE-PURIFY-150";
    static final String SHAMPOO = "VASELINE-LIP-ORIG-48";

    @Autowired CustomerOrderReturnService customer;
    @Autowired StaffFulfillmentService staff;
    @MockitoBean CloudinaryService cloudinary;
    @Autowired CartService cartService;
    @Autowired CheckoutService checkoutService;
    @Autowired com.oneshop.repository.CartRepository cartRepository;
    @Autowired com.oneshop.repository.CartItemRepository cartItemRepository;
    @Autowired com.oneshop.repository.ProductRepository productRepository;
    @Autowired com.oneshop.repository.StoreRepository storeRepository;
    @Autowired com.oneshop.repository.StoreProductRepository storeProductRepository;
    @Autowired JdbcTemplate jdbc;

    private SeedGuardV3 guard;
    private FulfillmentFixtures data;
    private boolean remembered;

    @BeforeEach
    void remember() {
        guard = new SeedGuardV3(jdbc);
        assumeTrue(guard.isTestDatabase(), "these tests commit: run with an isolated oneshop*_test database");
        guard.remember();
        remembered = true;
        data = new FulfillmentFixtures(jdbc, cartService, checkoutService, cartRepository, cartItemRepository,
                productRepository, storeRepository, storeProductRepository);
        when(cloudinary.uploadImage(any(), anyString())).thenReturn(
                new ImageUploadResult("https://res.cloudinary.com/demo/image/upload/v1/returns/proof.jpg", "returns/proof"));
    }

    @AfterEach
    void restore() {
        if (remembered) {
            guard.restore();
        }
    }

    private <T> T asCustomer(String email, Supplier<T> action) {
        return data.asRole(email, "ROLE_CUSTOMER", action);
    }

    private void act(String staffEmail, long fulfillment, FulfillmentAction action, String input) {
        data.asStaff(staffEmail, () -> staff.perform(fulfillment, action, input));
    }

    private long deliveredTwoStores() {
        long order = data.onlineTwoStores("OS-THUDUC", SERUM, "OS-GOVAP", SHAMPOO);
        data.markPaid(order);
        jdbc.update("update payments set refund_status = 'NONE' where order_id = ?", order);
        for (String[] pair : new String[][]{{STAFF_THUDUC, "OS-THUDUC"}, {STAFF_GOVAP, "OS-GOVAP"}}) {
            long part = data.fulfillmentOf(order, pair[1]);
            act(pair[0], part, FulfillmentAction.PREPARE, null);
            act(pair[0], part, FulfillmentAction.PACK, null);
            act(pair[0], part, FulfillmentAction.SHIP, "TRK-" + part);
            act(pair[0], part, FulfillmentAction.COMPLETE_DELIVERY, null);
        }
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");
        return order;
    }

    private static MultipartFile photo() {
        return new MockMultipartFile("images", "proof.jpg", "image/jpeg", new byte[]{1, 2, 3});
    }

    private OrderReturnResponse request(long order) {
        return asCustomer(ALICE, () -> customer.request(ALICE, order, "Sản phẩm không phù hợp",
                List.of(photo()), OrderReturnReason.CHANGED_MIND, null));
    }

    @Test
    @DisplayName("RET-LIMIT-1 the configured monthly cap blocks the next request until the earlier request is in a past month")
    void monthlyLimitIsConfigurableAndCountsTheCalendarMonth() {
        long first = deliveredTwoStores();
        long second = deliveredTwoStores();

        OrderReturnResponse made = request(first);
        assertThat(made.status()).isEqualTo(com.oneshop.entity.OrderReturnStatus.REQUESTED);

        var blocked = asCustomer(ALICE, () -> customer.eligibility(ALICE, second));
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.message()).contains("giới hạn").contains("1");
        assertThatThrownBy(() -> request(second)).isInstanceOf(BadRequestException.class);
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, second)).isZero();

        jdbc.update("update order_returns set requested_at = date_sub(requested_at, interval 35 day) where return_id = ?",
                made.returnId());
        assertThat(asCustomer(ALICE, () -> customer.eligibility(ALICE, second)).allowed()).isTrue();
        assertThat(request(second).status()).isEqualTo(com.oneshop.entity.OrderReturnStatus.REQUESTED);
    }
}
