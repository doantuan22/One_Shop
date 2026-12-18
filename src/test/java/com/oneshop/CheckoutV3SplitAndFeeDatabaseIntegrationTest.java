package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.CheckoutPreviewResponse;
import com.oneshop.dto.response.CheckoutResultResponse;
import com.oneshop.dto.response.OrderSummaryResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.AddressCodes;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.exception.BadRequestException;
import com.oneshop.exception.CheckoutConflictException;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Single-source allocation, warehouse-only DELIVERY vs retail-only PICKUP policy, clear shortage reporting,
 * and fixed 30.000 VND single shipping fee on MySQL 8 (GĐ 2).
 */
@SpringBootTest(properties = {
        "app.jwt.secret=test-only-secret-test-only-secret-1234567890",
        "oneshop.checkout.online-enabled=true"})
@ActiveProfiles("dev")
@EnabledIf("com.oneshop.DatabaseFoundationIntegrationTest#databaseConfigured")
@Transactional
class CheckoutV3SplitAndFeeDatabaseIntegrationTest {

    private static final String ALICE = "khachhang1@example.com";
    private static final String BOB = "khachhang2@example.com";
    private static final String HCM_ADDRESS = "12 Lê Lợi, Phường Bến Nghé, Quận 1, TP. Hồ Chí Minh";

    private static final String WHIP = "SIMPLE-REFRESH-150";
    private static final String SERUM = "SIMPLE-PURIFY-150";
    private static final String SHAMPOO = "VASELINE-LIP-ORIG-48";
    private static final String SUN_MILK = "LRP-EFFACLAR-MP-200";
    private static final String NIVEA = "NIVEA-CREME-150";

    private static final String WH_HCM = "WH-HCM";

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
    StoreRepository storeRepository;
    @Autowired
    StoreProductRepository storeProductRepository;

    @BeforeEach
    void onlyOnTheTestDatabase() {
        assumeTrue(new SeedGuardV3(jdbc).isTestDatabase(), "run with DB_NAME=oneshop_test");
        CodTestFixtures.ensurePriorCod(jdbc, ALICE);
        CodTestFixtures.ensurePriorCod(jdbc, BOB);
    }

    // ------------------------------------------------------------------ helpers

    void sync() {
        entityManager.flush();
        entityManager.clear();
    }

    long productId(String sku) {
        return productRepository.findBySku(sku).orElseThrow().getId();
    }

    long storeId(String code) {
        return storeRepository.findByCode(code).orElseThrow().getId();
    }

    long sp(String sku, String storeCode) {
        return storeProductRepository.findByStoreIdAndProductId(storeId(storeCode), productId(sku)).orElseThrow().getId();
    }

    int stock(long storeProductId) {
        return jdbc.queryForObject("select quantity from store_products where store_product_id = ?",
                Integer.class, storeProductId);
    }

    int reserved(long storeProductId) {
        return jdbc.queryForObject("select reserved_quantity from store_products where store_product_id = ?",
                Integer.class, storeProductId);
    }

    BigDecimal price(String sku) {
        return productRepository.findBySku(sku).orElseThrow().getPrice();
    }

    void setWarehouseStock(String sku, int quantity) {
        jdbc.update("update store_products set quantity = ?, reserved_quantity = 0 where store_product_id = ?",
                quantity, sp(sku, WH_HCM));
        sync();
    }

    long addTempWarehouse(String code, String region, String sku, int quantity) {
        jdbc.update("""
                INSERT INTO stores (code, name, address, province_city, area, store_type, shipping_region, delivery_enabled, pickup_enabled, status)
                VALUES (?, ?, 'KCN Test', 'Hà Nội', 'Đông Anh', 'WAREHOUSE', ?, 1, 0, 'ACTIVE')
                """, code, "Kho " + code, region);
        long id = storeId(code);
        jdbc.update("INSERT INTO store_products (store_id, product_id, price, quantity, reserved_quantity, status) "
                + "SELECT ?, product_id, price, ?, 0, 'ACTIVE' FROM products WHERE sku = ?", id, quantity, sku);
        sync();
        return id;
    }

    long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    Map<String, Long> tableCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : List.of("checkout_sessions", "orders", "order_fulfillments", "order_items",
                "inventory_movements", "order_status_history", "payments", "cart_items")) {
            counts.put(table, count(table));
        }
        return counts;
    }

    Map<String, Long> cart(String email, Object... skuAndQuantity) {
        cartRepository.findByUserEmail(email).ifPresent(c -> cartItemRepository.deleteAll(cartItemRepository.findByCartId(c.getId())));
        sync();
        for (int i = 0; i < skuAndQuantity.length; i += 2) {
            cartService.addItem(email, AddCartItemRequest.forProduct(productId((String) skuAndQuantity[i]),
                    (Integer) skuAndQuantity[i + 1]));
        }
        sync();
        Map<String, Long> ids = new LinkedHashMap<>();
        cartRepository.findByUserEmail(email).ifPresent(c -> cartItemRepository.findByCartIdOrderByIdAsc(c.getId())
                .forEach(line -> ids.put(line.getProduct().getSku(), line.getId())));
        return ids;
    }

    static PlaceOrderRequest request(Collection<Long> ids, FulfillmentType type, PaymentMethod method, Long pickupStoreId,
                                     String address, String signature, BigDecimal expectedTotal) {
        return new PlaceOrderRequest(List.copyOf(ids), type, method, "Người Nhận", "0912345678",
                type == FulfillmentType.DELIVERY ? address : null, pickupStoreId, signature, expectedTotal);
    }

    CheckoutPreviewResponse preview(String email, Collection<Long> ids, FulfillmentType type, PaymentMethod method,
                                    Long pickupStoreId) {
        return checkoutService.preview(email, ids, type, method, pickupStoreId,
                type == FulfillmentType.DELIVERY ? HCM_ADDRESS : null);
    }

    CheckoutResultResponse confirm(String email, Collection<Long> ids, FulfillmentType type, PaymentMethod method,
                                   Long pickupStoreId) {
        CheckoutPreviewResponse preview = preview(email, ids, type, method, pickupStoreId);
        assertThat(preview.plan()).as(preview.planProblem()).isNotNull();
        assertThat(preview.orderCount()).isEqualTo(1);
        assertThat(preview.plan().fulfillmentCount()).isEqualTo(1);
        CheckoutResultResponse result = checkoutService.placeOrder(email, request(ids, type, method, pickupStoreId,
                HCM_ADDRESS, preview.plan().signature(), preview.grandTotal()));
        sync();
        return result;
    }

    BigDecimal shippingFee(long orderId) {
        return jdbc.queryForObject("select shipping_fee from orders where order_id = ?", BigDecimal.class, orderId);
    }

    BigDecimal total(long orderId) {
        return jdbc.queryForObject("select total_amount from orders where order_id = ?", BigDecimal.class, orderId);
    }

    // ================================================================= single-source allocation & shortages

    @Test
    @DisplayName("WH-HCM supplies 5 units as 1 Order, 1 Fulfillment, free above the threshold (ONLINE)")
    void f02_warehouseSingleSourceOnlineOrder() {
        setWarehouseStock(WHIP, 5);
        long wh = sp(WHIP, WH_HCM);
        Map<String, Long> lines = cart(ALICE, WHIP, 5);
        long ordersBefore = count("orders");

        CheckoutResultResponse result = confirm(ALICE, lines.values(), FulfillmentType.DELIVERY, PaymentMethod.ONLINE, null);

        assertThat(count("orders") - ordersBefore).isEqualTo(1);
        OrderSummaryResponse order = result.orders().get(0);
        assertThat(order.fulfillments()).hasSize(1);
        assertThat(order.storeId()).isEqualTo(storeId(WH_HCM));
        assertThat(stock(wh)).isEqualTo(5);
        assertThat(reserved(wh)).isEqualTo(5);
        assertThat(shippingFee(order.orderId())).isZero();
        assertThat(total(order.orderId())).isEqualByComparingTo(price(WHIP).multiply(BigDecimal.valueOf(5)));
    }

    @Test
    @DisplayName("Multiple warehouses with partial stock each do NOT split: order fails with shortage details")
    void f03_multipleWarehousesNeverSplitSameSku() {
        setWarehouseStock(WHIP, 3);
        addTempWarehouse("WH-NORTH", "NORTH", WHIP, 2);
        Map<String, Long> lines = cart(ALICE, WHIP, 5);
        Map<String, Long> before = tableCounts();

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, null, HCM_ADDRESS, null, null)))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(CheckoutConflictException.CODE_NOT_ALLOCATABLE);
                    assertThat(ex.getMessage()).contains(WHIP).contains("cần 5, còn 3");
                });
        assertThat(tableCounts()).isEqualTo(before);
    }

    @Test
    @DisplayName("Mixed multi-SKU cart is fulfilled cleanly from WH-HCM in 1 Order, 1 Fulfillment")
    void f04_mixedCartSingleFulfillment() {
        Map<String, Long> lines = cart(ALICE, SERUM, 1, SHAMPOO, 1, SUN_MILK, 1);

        CheckoutResultResponse result = confirm(ALICE, lines.values(), FulfillmentType.DELIVERY, PaymentMethod.COD, null);

        assertThat(result.orders()).hasSize(1);
        OrderSummaryResponse order = result.orders().get(0);
        assertThat(order.fulfillments()).hasSize(1);
        assertThat(order.storeId()).isEqualTo(storeId(WH_HCM));
        assertThat(order.items()).hasSize(3);
        assertThat(shippingFee(order.orderId())).isZero();
    }

    @Test
    @DisplayName("Warehouse shortage refuses DELIVERY even when retail stores have stock; STORE_PICKUP at retail still works")
    void f05_totalShortageCreatesNothing() {
        setWarehouseStock(WHIP, 2);
        Map<String, Long> lines = cart(ALICE, WHIP, 5);
        var shortage = preview(ALICE, lines.values(), FulfillmentType.DELIVERY, PaymentMethod.COD, null);
        assertThat(shortage.suggestedPickup()).isNotNull();
        assertThat(shortage.pickupStores()).contains(shortage.suggestedPickup());
        var availability = shortage.stock().values().iterator().next();
        assertThat(availability.delivery()).isEqualTo(2);
        assertThat(availability.pickup()).isGreaterThanOrEqualTo(5);
        var elsewhere = checkoutService.preview(ALICE, lines.values(), FulfillmentType.DELIVERY, PaymentMethod.COD,
                null, HCM_ADDRESS, null, new com.oneshop.entity.AddressCodes("01", "002", "00079"));
        assertThat(elsewhere.suggestedPickup()).isNull();
        Map<String, Long> before = tableCounts();

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, null, null)))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex ->
                        assertThat(ex.getMessage()).contains(WHIP).contains("cần 5, còn 2"));

        assertThat(tableCounts()).isEqualTo(before);
        assertThat(stock(sp(WHIP, WH_HCM))).isEqualTo(2);

        CheckoutResultResponse pickup = confirm(ALICE, lines.values(), FulfillmentType.STORE_PICKUP,
                PaymentMethod.PAY_AT_STORE, storeId("OS-QUAN10"));
        assertThat(pickup.orders().get(0).fulfillments()).hasSize(1);
        assertThat(pickup.orders().get(0).storeId()).isEqualTo(storeId("OS-QUAN10"));
    }

    @Test
    @DisplayName("INACTIVE warehouse or INACTIVE warehouse StoreProduct never supplies DELIVERY")
    void f06_f07_inactiveWarehouseSourcesAreNotUsed() {
        Map<String, Long> lines = cart(ALICE, WHIP, 5);
        long whWhip = sp(WHIP, WH_HCM);

        jdbc.update("update stores set status = 'INACTIVE' where code = 'WH-HCM'");
        sync();
        Map<String, Long> before = tableCounts();
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, null, null))).isInstanceOf(CheckoutConflictException.class);
        assertThat(tableCounts()).isEqualTo(before);
        assertThat(stock(whWhip)).isEqualTo(100);

        jdbc.update("update stores set status = 'ACTIVE' where code = 'WH-HCM'");
        jdbc.update("update store_products set status = 'INACTIVE' where store_product_id = ?", whWhip);
        sync();
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, null, null))).isInstanceOf(CheckoutConflictException.class);
        assertThat(stock(whWhip)).isEqualTo(100);
    }

    @Test
    @DisplayName("Reserved quantity at WH-HCM limits available stock cleanly")
    void f08_reservedQuantityLimitsWhatIsAllocated() {
        long whWhip = sp(WHIP, WH_HCM);
        jdbc.update("update store_products set quantity = 5, reserved_quantity = 3 where store_product_id = ?", whWhip);
        sync();
        Map<String, Long> lines = cart(ALICE, WHIP, 5);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, null, HCM_ADDRESS, null, null)))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex ->
                        assertThat(ex.getMessage()).contains(WHIP).contains("cần 5, còn 2"));
    }

    @Test
    @DisplayName("Region-matched warehouse wins deterministically; still 1 Order, 1 Fulfillment")
    void f09_planIsDeterministic() {
        setWarehouseStock(WHIP, 20);
        long whNorthId = addTempWarehouse("WH-NORTH", "NORTH", WHIP, 5);
        Map<String, Long> lines = cart(ALICE, WHIP, 3);
        String haNoiAddress = "12 Tràng Tiền";
        var codes = new AddressCodes("01", "002", "00079");

        CheckoutPreviewResponse first = checkoutService.preview(ALICE, lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, null, haNoiAddress, null, codes);
        CheckoutPreviewResponse second = checkoutService.preview(ALICE, lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.ONLINE, null, haNoiAddress, null, codes);

        assertThat(second.plan().signature()).isEqualTo(first.plan().signature());
        assertThat(first.plan().parts()).hasSize(1);
        assertThat(first.plan().parts().get(0).storeId()).isEqualTo(whNorthId);
        assertThat(first.orderCount()).isEqualTo(1);
        assertThat(first.grandTotal()).isEqualByComparingTo(price(WHIP).multiply(BigDecimal.valueOf(3)).add(new BigDecimal("40000")));
        var order = checkoutService.placeOrder(ALICE, new PlaceOrderRequest(List.copyOf(lines.values()),
                FulfillmentType.DELIVERY, PaymentMethod.ONLINE, "Người Nhận", "0912345678", haNoiAddress, null,
                first.plan().signature(), first.grandTotal(), null, codes.provinceCode(), codes.districtCode(),
                codes.wardCode(), null, false)).orders().getFirst();
        assertThat(jdbc.queryForList("select store_id from order_fulfillments where order_id=?",
                Long.class, order.orderId())).containsExactly(whNorthId);
    }

    @Test
    @DisplayName("Retail stores (even delivery_enabled=1) are excluded from DELIVERY when WH-HCM lacks SKU")
    void f13_retailStoreIsNeverSelectedForDelivery() {
        Map<String, Long> lines = cart(ALICE, NIVEA, 1);

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, null, null)))
                .isInstanceOf(CheckoutConflictException.class);
    }

    @Test
    @DisplayName("Invalid delivery address is refused before creating anything")
    void f17_invalidAddressIsRefused() {
        Map<String, Long> lines = cart(ALICE, SERUM, 1);
        Map<String, Long> before = tableCounts();

        for (String address : new String[]{null, "", "   ", "abc", "1234567890", "x y z", "<script>alert(1)</script> abc def",
                "a".repeat(501)}) {
            assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                    PaymentMethod.COD, null, address, null, null)))
                    .as("address: " + address).isInstanceOf(BadRequestException.class);
        }
        assertThat(tableCounts()).isEqualTo(before);
    }

    @Test
    @DisplayName("Pickup store missing a SKU or warehouse chosen for pickup is refused")
    void f19_f20_pickupDoesNotBorrowOrAcceptWarehouse() {
        Map<String, Long> lines = cart(ALICE, SERUM, 1, SHAMPOO, 1);
        Map<String, Long> before = tableCounts();

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.STORE_PICKUP,
                PaymentMethod.PAY_AT_STORE, storeId("OS-THUDUC"), null, null, null)))
                .isInstanceOf(CheckoutConflictException.class);
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.STORE_PICKUP,
                PaymentMethod.PAY_AT_STORE, storeId(WH_HCM), null, null, null)))
                .isInstanceOf(CheckoutConflictException.class);
        assertThat(tableCounts()).isEqualTo(before);
    }

    // ================================================================= single order + fee

    @Test
    @DisplayName("ONLINE & COD delivery both create 1 Order, 1 Fulfillment, and apply one regional rate")
    void f21_to_f25_singleOrderSingleFulfillmentSingleFeeForOnlineAndCod() {
        CheckoutResultResponse online = confirm(ALICE, cart(ALICE, SERUM, 1, WHIP, 1).values(),
                FulfillmentType.DELIVERY, PaymentMethod.ONLINE, null);
        CheckoutResultResponse cod = confirm(ALICE, cart(ALICE, SERUM, 1, SHAMPOO, 1, SUN_MILK, 1).values(),
                FulfillmentType.DELIVERY, PaymentMethod.COD, null);

        for (CheckoutResultResponse r : List.of(online, cod)) {
            assertThat(r.orders()).hasSize(1);
            OrderSummaryResponse order = r.orders().get(0);
            assertThat(order.fulfillments()).hasSize(1);
            assertThat(order.storeId()).isEqualTo(storeId(WH_HCM));
            BigDecimal itemsTotal = jdbc.queryForObject("select sum(subtotal) from order_items where order_id = ?",
                    BigDecimal.class, order.orderId());
            BigDecimal expectedFee = r == online ? new BigDecimal("30000") : BigDecimal.ZERO;
            assertThat(shippingFee(order.orderId())).isEqualByComparingTo(expectedFee);
            assertThat(total(order.orderId())).isEqualByComparingTo(itemsTotal.add(expectedFee));
            assertThat(r.totalAmount()).isEqualByComparingTo(total(order.orderId()));
        }
    }

    @Test
    @DisplayName("STORE_PICKUP is free for ONLINE and PAY_AT_STORE")
    void f27_f28_pickupIsFree() {
        CheckoutResultResponse online = confirm(ALICE, cart(ALICE, SERUM, 1).values(),
                FulfillmentType.STORE_PICKUP, PaymentMethod.ONLINE, storeId("OS-THUDUC"));
        CheckoutResultResponse atStore = confirm(ALICE, cart(ALICE, SERUM, 1).values(),
                FulfillmentType.STORE_PICKUP, PaymentMethod.PAY_AT_STORE, storeId("OS-THUDUC"));

        for (CheckoutResultResponse r : List.of(online, atStore)) {
            long orderId = r.orders().get(0).orderId();
            assertThat(shippingFee(orderId)).isEqualByComparingTo("0");
            assertThat(total(orderId)).isEqualByComparingTo(price(SERUM));
        }
    }

    @Test
    void savedDestinationDrivesNextCartAndKeyIsScopedToCustomer() {
        var ids = List.copyOf(cart(ALICE, SERUM, 1).values());
        var destination = new com.oneshop.entity.AddressCodes("01", "002", "00079");
        var preview = checkoutService.preview(ALICE, ids, FulfillmentType.DELIVERY, PaymentMethod.COD,
                null, "15 Hàng Khay", null, destination);
        var alice = checkoutService.placeOrder(ALICE, new PlaceOrderRequest(ids, FulfillmentType.DELIVERY,
                PaymentMethod.COD, "Alice", "0911111111", "15 Hàng Khay", null, preview.plan().signature(),
                preview.grandTotal(), null, "01", "002", "00079", "shared-key", true));
        sync();
        assertThat(alice.orders().getFirst().shippingAddress()).contains("Tràng Tiền", "Hoàn Kiếm", "Hà Nội");
        assertThat(checkoutService.cartShipping(ALICE, BigDecimal.ZERO).threshold()).isEqualByComparingTo("800000");
        var bob = checkoutService.placeOrder(BOB, request(cart(BOB, SERUM, 1).values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, null, null).withKey("shared-key"));
        assertThat(bob.checkoutId()).isNotEqualTo(alice.checkoutId());
        assertThat(bob.orders().getFirst().shippingFee()).isEqualByComparingTo("30000");
    }

    @Test
    @DisplayName("Shipping fee changed after preview: refused and must reconfirm")
    void f30_feeChangedAfterPreview() {
        Map<String, Long> lines = cart(ALICE, SERUM, 1);
        CheckoutPreviewResponse preview = preview(ALICE, lines.values(), FulfillmentType.DELIVERY, PaymentMethod.COD, null);
        long ordersBefore = count("orders");
        jdbc.update("update shipping_regions set fee=45000 where region_code='SOUTH'");
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, preview.plan().signature(), preview.grandTotal())))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(CheckoutConflictException.CODE_TOTAL_CHANGED));
        assertThat(count("orders")).isEqualTo(ordersBefore);
        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(lines.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, preview.plan().signature(), null)))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(CheckoutConflictException.CODE_PLAN_CHANGED));
    }

    @Test
    @DisplayName("Plan signature is bound to the customer and normalized delivery address")
    void fingerprintIsBoundToCustomerAndAddress() {
        Map<String, Long> alices = cart(ALICE, SERUM, 1);
        CheckoutPreviewResponse preview = preview(ALICE, alices.values(), FulfillmentType.DELIVERY, PaymentMethod.COD, null);
        String signature = preview.plan().signature();
        long ordersBefore = count("orders");

        assertThatThrownBy(() -> checkoutService.placeOrder(ALICE, request(alices.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, "99 Trần Hưng Đạo, Quận 5, TP. Hồ Chí Minh", signature, null)))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(CheckoutConflictException.CODE_PLAN_CHANGED));
        Map<String, Long> bobs = cart(BOB, SERUM, 1);
        assertThatThrownBy(() -> checkoutService.placeOrder(BOB, request(bobs.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, HCM_ADDRESS, signature, null)))
                .isInstanceOfSatisfying(CheckoutConflictException.class, ex ->
                        assertThat(ex.getCode()).isEqualTo(CheckoutConflictException.CODE_PLAN_CHANGED));
        assertThat(count("orders")).isEqualTo(ordersBefore);

        CheckoutResultResponse ok = checkoutService.placeOrder(ALICE, request(alices.values(), FulfillmentType.DELIVERY,
                PaymentMethod.COD, null, "  " + HCM_ADDRESS.replace(", ", ",  ") + " ", signature, preview.grandTotal()));
        assertThat(ok.orders()).hasSize(1);
    }
}
