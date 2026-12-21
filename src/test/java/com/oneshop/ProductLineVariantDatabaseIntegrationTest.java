package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.dto.response.CartItemResponse;
import com.oneshop.dto.response.CartResponse;
import com.oneshop.dto.response.ProductReviewsResponse;
import com.oneshop.dto.response.ReviewResponse;
import com.oneshop.dto.response.ReviewableItemResponse;
import com.oneshop.service.CartService;
import com.oneshop.service.ReviewService;
import com.oneshop.service.StoreProductService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reviews shared by a whole Product line, reviewable sibling lines and variant labels in the cart, against MySQL.
 */
@SpringBootTest(properties = "app.jwt.secret=test-only-secret-test-only-secret-1234567890")
@ActiveProfiles("test")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class ProductLineVariantDatabaseIntegrationTest {

    private static final long ORIGINAL = 21, ALOE = 22, ROSY = 24;
    private static final String ALICE = "khachhang1@example.com";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ReviewService reviews;
    @Autowired
    private CartService carts;
    @Autowired
    private StoreProductService storeProducts;

    private long groupId;

    @BeforeEach
    void lipTherapyLine() {
        jdbc.update("update products set status = 'ACTIVE' where product_id in (?, ?, ?)", ORIGINAL, ALOE, ROSY);
        // the demo fixture already has a review on a lip SKU: start the line from a clean slate
        jdbc.update("delete from review_replies where review_id in "
                + "(select review_id from reviews where product_id in (?, ?, ?))", ORIGINAL, ALOE, ROSY);
        jdbc.update("delete from reviews where product_id in (?, ?, ?)", ORIGINAL, ALOE, ROSY);
        Map<Long, List<String>> variants = new LinkedHashMap<>();
        variants.put(ORIGINAL, List.of("Original"));
        variants.put(ALOE, List.of("Aloe Vera"));
        variants.put(ROSY, List.of("Rosy Lips"));
        groupId = ProductGroupFixtures.group(jdbc, "Lip Therapy (p4 line test)", List.of("Loại"), variants);
    }

    private long userId(String email) {
        return jdbc.queryForObject("select user_id from users where email = ?", Long.class, email);
    }

    private long review(long userId, long productId, int rating, String comment, String status) {
        jdbc.update("insert into reviews (user_id, product_id, rating, comment, status) values (?, ?, ?, ?, ?)",
                userId, productId, rating, comment, status);
        return jdbc.queryForObject("select last_insert_id()", Long.class);
    }

    @Test
    @DisplayName("a SKU of a line shows the count, average and latest reviews of every sibling, hidden ones excluded")
    void sharedReviewsAcrossTheLine() {
        long alice = userId(ALICE), bob = userId("khachhang2@example.com");
        review(alice, ALOE, 5, "Aloe rất thích", "ACTIVE");
        review(bob, ORIGINAL, 3, "Original tạm được", "ACTIVE");
        review(alice, ROSY, 4, "Rosy đang ẩn", "HIDDEN");

        // another line keeps its own reviews
        Map<Long, List<String>> other = new LinkedHashMap<>();
        other.put(11L, List.of("Serum"));
        ProductGroupFixtures.group(jdbc, "Simple cleanse (p4 line test)", List.of("Loại"), other);
        review(bob, 11L, 1, "Dòng khác không được trộn", "ACTIVE");

        ProductReviewsResponse page = reviews.getProductReviews(ALOE);

        assertThat(page.count()).isEqualTo(2);
        assertThat(page.averageRating()).isEqualTo(4.0);
        assertThat(page.latest()).extracting(ReviewResponse::comment)
                .containsExactlyInAnyOrder("Aloe rất thích", "Original tạm được")
                .doesNotContain("Rosy đang ẩn", "Dòng khác không được trộn");
        assertThat(page.latest()).filteredOn(r -> r.comment().equals("Original tạm được"))
                .singleElement().satisfies(r -> assertThat(r.variantLabel()).isEqualTo("Original"));
        assertThat(page.latest()).filteredOn(r -> r.comment().equals("Aloe rất thích"))
                .singleElement().satisfies(r -> assertThat(r.variantLabel()).isEqualTo("Aloe Vera"));
    }

    @Test
    @DisplayName("the write-a-review list covers a received line of a sibling SKU of the line")
    void reviewableItemsCoverSiblings() {
        long alice = userId(ALICE);
        long line = receivedSiblingLine(alice, ROSY);

        List<ReviewableItemResponse> items = asCustomer(ALICE,
                () -> reviews.getProductReviewItems(ALICE, ALOE));

        assertThat(items).singleElement().satisfies(item -> {
            assertThat(item.productId()).isEqualTo(ROSY);
            assertThat(item.productName()).isEqualTo("Son dưỡng môi Vaseline Lip Therapy Rosy Lips 4.8g");
            assertThat(item.orderItemId()).isEqualTo(line);
            assertThat(item.reviewable()).isTrue();
        });
    }

    @Test
    @DisplayName("two variants of a line stay two separate cart lines, each with its own label")
    void twoVariantsStayTwoCartLines() {
        long alice = userId(ALICE);
        jdbc.update("delete from cart_items where cart_id in (select cart_id from carts where user_id = ?)", alice);
        jdbc.update("update store_products set status = 'ACTIVE', quantity = 10, reserved_quantity = 0 "
                + "where product_id in (?, ?)", ORIGINAL, ALOE);

        carts.addItem(ALICE, AddCartItemRequest.forProduct(ORIGINAL, 1));
        carts.addItem(ALICE, AddCartItemRequest.forProduct(ALOE, 1));

        CartResponse cart = carts.getCart(ALICE);
        assertThat(cart.items()).hasSize(2);
        assertThat(cart.items()).extracting(CartItemResponse::productId)
                .containsExactlyInAnyOrder(ORIGINAL, ALOE);
        assertThat(cart.items()).extracting(CartItemResponse::variantLabel)
                .containsExactlyInAnyOrder("Original", "Aloe Vera");
    }

    @Test
    @DisplayName("a variant without a description of its own shows the description of its line")
    void detailFallsBackToTheLineDescription() {
        jdbc.update("update product_groups set description = ? where group_id = ?", "Mô tả của dòng son", groupId);
        jdbc.update("update products set description = null where product_id = ?", ALOE);

        var detail = storeProducts.getProductDetail(ALOE, null);

        assertThat(detail.product().description()).isEqualTo("Mô tả của dòng son");
    }

    /** A received (COMPLETED, PAID) order line of one SKU, written directly so no checkout is needed. */
    private long receivedSiblingLine(long userId, long productId) {
        String name = jdbc.queryForObject("select name from products where product_id = ?", String.class, productId);
        BigDecimal price = jdbc.queryForObject("select price from products where product_id = ?", BigDecimal.class, productId);
        Long storeProduct = jdbc.queryForObject("select min(store_product_id) from store_products where product_id = ?",
                Long.class, productId);
        long store = jdbc.queryForObject("select store_id from store_products where store_product_id = ?",
                Long.class, storeProduct);

        jdbc.update("insert into checkout_sessions (user_id, total_amount, status) values (?, ?, 'COMPLETED')",
                userId, price);
        long checkout = jdbc.queryForObject("select last_insert_id()", Long.class);
        jdbc.update("insert into orders (checkout_id, user_id, fulfillment_type, payment_method, payment_status, "
                        + "order_status, receiver_name, receiver_phone, total_amount, goods_subtotal, shipping_fee, "
                        + "discount_amount) values (?, ?, 'STORE_PICKUP', 'PAY_AT_STORE', 'PAID', 'COMPLETED', "
                        + "'Người Nhận', '0912345678', ?, ?, 0, 0)",
                checkout, userId, price, price);
        long order = jdbc.queryForObject("select last_insert_id()", Long.class);
        jdbc.update("insert into order_fulfillments (order_id, store_id, fulfillment_type, status) "
                + "values (?, ?, 'STORE_PICKUP', 'COMPLETED')", order, store);
        long fulfillment = jdbc.queryForObject("select last_insert_id()", Long.class);
        jdbc.update("insert into order_items (order_id, fulfillment_id, store_product_id, product_name, unit_price, "
                        + "quantity, subtotal, discount_amount) values (?, ?, ?, ?, ?, 1, ?, 0)",
                order, fulfillment, storeProduct, name, price, price);
        return jdbc.queryForObject("select last_insert_id()", Long.class);
    }

    private static <T> T asCustomer(String email, Supplier<T> action) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(email, null,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))));
        SecurityContextHolder.setContext(context);
        try {
            return action.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }
}
