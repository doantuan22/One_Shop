package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.ImageUploadResult;
import com.oneshop.dto.response.OrderReturnResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.OrderReturnReason;
import com.oneshop.entity.PaymentMethod;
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
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
    @Autowired SpringTemplateEngine templateEngine;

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
        assertThat(blocked.receivedAt()).isNotNull();
        assertThat(blocked.deadline()).isNotNull();

        Context ctx = new Context();
        ctx.setVariable("orderId", second);
        ctx.setVariable("orderReturn", null);
        ctx.setVariable("eligibility", blocked);
        String rendered = templateEngine.process("fragments/returns", Set.of("customerPanel"), ctx);
        assertThat(rendered).contains("id=\"order-return\"", "id=\"return-blocked\"", blocked.message())
                .doesNotContain("id=\"return-start\"");

        assertThatThrownBy(() -> request(second)).isInstanceOf(BadRequestException.class);
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, second)).isZero();

        jdbc.update("update order_returns set requested_at = date_sub(requested_at, interval 35 day) where return_id = ?",
                made.returnId());
        assertThat(asCustomer(ALICE, () -> customer.eligibility(ALICE, second)).allowed()).isTrue();
        assertThat(request(second).status()).isEqualTo(com.oneshop.entity.OrderReturnStatus.REQUESTED);
    }

    @Test
    @DisplayName("RET-LIMIT-2 two concurrent return requests on different orders of the same customer respect limit=1")
    void concurrentRequestsOnDifferentOrdersRespectMonthlyLimit() throws Exception {
        long first = deliveredTwoStores();
        long second = deliveredTwoStores();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (long orderId : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        return request(orderId);
                    } catch (Exception ex) {
                        return ex;
                    }
                }));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(45, TimeUnit.SECONDS));
            }

            assertThat(outcomes.stream().filter(OrderReturnResponse.class::isInstance).count()).isEqualTo(1);
            assertThat(outcomes.stream().filter(BadRequestException.class::isInstance))
                    .singleElement()
                    .satisfies(ex -> assertThat(((BadRequestException) ex).getMessage())
                            .contains("giới hạn")
                            .contains("1"));
            assertThat(jdbc.queryForObject(
                    "select count(*) from order_returns where order_id in (?, ?)",
                    Integer.class, first, second)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("RET-CLAWBACK-1 changed-mind partial return clawed back to zero mentions the voucher")
    void changedMindClawbackToZeroMentionsVoucher() {
        String largeSku = "CERAVE-HYDRA-236";
        data.isolate(SHAMPOO, FulfillmentFixtures.WH_HCM, 20);
        data.isolate(largeSku, FulfillmentFixtures.WH_HCM, 20);
        jdbc.update("insert into promotions (code, name, discount_type, discount_value, max_discount_amount, "
                        + "min_order_amount, usage_limit, used_count, per_user_limit, status) "
                        + "values ('CLAW80K', 'Test clawback to zero', 'FIXED', 80000, NULL, 400000, 10, 0, 5, 'ACTIVE')");

        long vaselineLine = data.addToCart(ALICE, SHAMPOO, 1);
        cartService.addItem(ALICE, AddCartItemRequest.forProduct(data.productId(largeSku), 1));
        long largeLine = cartItemRepository.findByCartIdOrderByIdAsc(
                cartRepository.findByUserEmail(ALICE).orElseThrow().getId()).stream()
                .filter(i -> i.getProduct().getSku().equals(largeSku))
                .findFirst().orElseThrow().getId();

        long order = checkoutService.placeOrder(ALICE, new PlaceOrderRequest(
                List.of(vaselineLine, largeLine), FulfillmentType.DELIVERY, PaymentMethod.COD,
                "Người Nhận", "0912345678", FulfillmentFixtures.ADDRESS, null, null, null, "CLAW80K"))
                .orders().getFirst().orderId();
        long part = data.onlyFulfillment(order);
        act(FulfillmentFixtures.STAFF_WH, part, FulfillmentAction.PREPARE, null);
        act(FulfillmentFixtures.STAFF_WH, part, FulfillmentAction.PACK, null);
        act(FulfillmentFixtures.STAFF_WH, part, FulfillmentAction.SHIP, "TRK-" + part);
        act(FulfillmentFixtures.STAFF_WH, part, FulfillmentAction.COMPLETE_DELIVERY, null);
        assertThat(data.orderStatus(order)).isEqualTo("COMPLETED");

        long vaselineOrderItemId = jdbc.queryForObject(
                "select oi.order_item_id from order_items oi "
                        + "join store_products sp on sp.store_product_id = oi.store_product_id "
                        + "join products p on p.product_id = sp.product_id "
                        + "where oi.order_id = ? and p.sku = ?",
                Long.class, order, SHAMPOO);

        assertThatThrownBy(() -> asCustomer(ALICE, () -> customer.request(
                ALICE, order, "Đổi ý không muốn dùng son dưỡng nữa", List.of(photo()),
                OrderReturnReason.CHANGED_MIND, Map.of(vaselineOrderItemId, 1),
                "Vietcombank", "0123456789", "Phạm Thu Hà")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("voucher");
        assertThat(jdbc.queryForObject("select count(*) from order_returns where order_id = ?", Integer.class, order))
                .isZero();
    }
}
