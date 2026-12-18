package com.oneshop;

import com.oneshop.dto.request.AddCartItemRequest;
import com.oneshop.dto.request.PlaceOrderRequest;
import com.oneshop.dto.response.CheckoutResultResponse;
import com.oneshop.entity.FulfillmentType;
import com.oneshop.entity.PaymentMethod;
import com.oneshop.repository.CartItemRepository;
import com.oneshop.repository.CartRepository;
import com.oneshop.repository.ProductRepository;
import com.oneshop.repository.StoreProductRepository;
import com.oneshop.repository.StoreRepository;
import com.oneshop.service.CartService;
import com.oneshop.service.CheckoutService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Data builders for the V3-BE-04 database tests. Everything is created through the real checkout (never by inserting
 * rows), then only the facts a later phase would produce (an ONLINE payment result) are written with SQL. Callers use
 * {@link SeedGuardV3} to put the test database back.
 */
final class FulfillmentFixtures {

    static final String ALICE = "khachhang1@example.com";
    static final String BOB = "khachhang2@example.com";
    static final String WH_HCM = "WH-HCM";
    static final String STAFF_WH = "staff.whhcm@example.com";
    static final String STAFF_THUDUC = "staff.thuduc@example.com";
    static final String STAFF_GOVAP = "staff.govap@example.com";
    static final String STAFF_QUAN7 = "staff.quan7@example.com";
    static final String STAFF_QUAN10 = "staff.quan10@example.com";
    static final String ADDRESS = "12 Đường Thử Nghiệm, Phường 1, Quận 1";

    static final String SERUM = "SIMPLE-PURIFY-150";
    static final String SHAMPOO = "VASELINE-LIP-ORIG-48";
    static final String CHEEK = "MAYB-LIFTER-003";

    final JdbcTemplate jdbc;
    private final CartService cartService;
    private final CheckoutService checkoutService;
    private final CartRepository carts;
    private final CartItemRepository cartItems;
    private final ProductRepository products;
    private final StoreRepository stores;
    private final StoreProductRepository storeProducts;

    FulfillmentFixtures(JdbcTemplate jdbc, CartService cartService, CheckoutService checkoutService,
                        CartRepository carts, CartItemRepository cartItems, ProductRepository products,
                        StoreRepository stores, StoreProductRepository storeProducts) {
        this.jdbc = jdbc;
        this.cartService = cartService;
        this.checkoutService = checkoutService;
        this.carts = carts;
        this.cartItems = cartItems;
        this.products = products;
        this.stores = stores;
        this.storeProducts = storeProducts;
        CodTestFixtures.ensurePriorCod(jdbc, ALICE);
        CodTestFixtures.ensurePriorCod(jdbc, BOB);
    }

    record Fulfillment(long id, long storeId, String status) {
    }

    // ---------------------------------------------------------------- identity

    /** The real role of the account, so store_type compatibility (WAREHOUSE_* vs STORE_*) is exercised like in production. */
    private String roleOf(String email) {
        java.util.List<String> roles = jdbc.queryForList(
                "select r.name from users u join roles r on r.role_id = u.role_id where u.email = ?", String.class, email);
        return roles.isEmpty() || !roles.getFirst().matches("(WAREHOUSE|STORE)_(STAFF|MANAGER)") ? "STORE_STAFF" : roles.getFirst();
    }

    <T> T asStaff(String email, Supplier<T> action) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(email, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + roleOf(email)))));
        SecurityContextHolder.setContext(context);
        try {
            return action.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    void asStaff(String email, Runnable action) {
        asStaff(email, () -> {
            action.run();
            return null;
        });
    }

    <T> T asRole(String email, String role, Supplier<T> action) {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(email, null,
                List.of(new SimpleGrantedAuthority(role))));
        SecurityContextHolder.setContext(context);
        try {
            return action.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    // ---------------------------------------------------------------- catalog

    long productId(String sku) {
        return products.findBySku(sku).orElseThrow().getId();
    }

    long storeId(String code) {
        return stores.findByCode(code).orElseThrow().getId();
    }

    long storeProduct(String sku, String storeCode) {
        return storeProducts.findByStoreIdAndProductId(storeId(storeCode), productId(sku)).orElseThrow().getId();
    }

    /** Makes sure the StoreProduct exists (the seed does not stock every SKU everywhere; the guard removes it later). */
    private void ensureStoreProduct(String sku, String storeCode) {
        long store = storeId(storeCode);
        long product = productId(sku);
        if (storeProducts.findByStoreIdAndProductId(store, product).isEmpty()) {
            jdbc.update("insert into store_products (store_id, product_id, price, quantity, reserved_quantity, "
                    + "status) select ?, product_id, price, 0, 0, 'ACTIVE' from products where product_id = ?",
                    store, product);
        }
    }

    /** Sets the quantity of {@code sku} at one Store, leaving every other Store untouched. */
    void stockAt(String sku, String storeCode, int quantity) {
        ensureStoreProduct(sku, storeCode);
        jdbc.update("update store_products set quantity = ?, reserved_quantity = 0, status = 'ACTIVE' "
                + "where store_product_id = ?", quantity, storeProduct(sku, storeCode));
    }

    int quantityAt(String sku, String storeCode) {
        return jdbc.queryForObject("select quantity from store_products where store_product_id = ?",
                Integer.class, storeProduct(sku, storeCode));
    }

    /** Only {@code storeCode} sells {@code sku} (quantity {@code quantity}); every other Store has none of it. */
    void isolate(String sku, String storeCode, int quantity) {
        ensureStoreProduct(sku, storeCode);
        long only = storeProduct(sku, storeCode);
        jdbc.update("update store_products set quantity = reserved_quantity "
                + "where product_id = ? and store_product_id <> ?", productId(sku), only);
        jdbc.update("update store_products set quantity = ? + reserved_quantity, status = 'ACTIVE' "
                + "where store_product_id = ?", quantity, only);
    }

    // ---------------------------------------------------------------- orders

    long addToCart(String email, String sku, int quantity) {
        carts.findByUserEmail(email).ifPresent(c -> cartItems.deleteAll(cartItems.findByCartId(c.getId())));
        cartService.addItem(email, AddCartItemRequest.forProduct(productId(sku), quantity));
        return cartId(email, sku);
    }

    private long cartId(String email, String sku) {
        return carts.findByUserEmail(email).map(c -> cartItems.findByCartIdOrderByIdAsc(c.getId())).orElseThrow()
                .stream().filter(line -> line.getProduct().getSku().equals(sku)).findFirst().orElseThrow().getId();
    }

    private long addMore(String email, String sku, int quantity) {
        cartService.addItem(email, AddCartItemRequest.forProduct(productId(sku), quantity));
        return cartId(email, sku);
    }

    /** One COD DELIVERY Order from {@code storeCode} (must be an ACTIVE WAREHOUSE). */
    long codDelivery(String storeCode, String sku, int quantity) {
        isolate(sku, storeCode, quantity + 20);
        long line = addToCart(ALICE, sku, quantity);
        return place(ALICE, new PlaceOrderRequest(List.of(line), FulfillmentType.DELIVERY, PaymentMethod.COD,
                "Người Nhận", "0912345678", ADDRESS, null, null, null));
    }

    /** One STORE_PICKUP Order paid at the Store. */
    long payAtStorePickup(String storeCode, String sku, int quantity) {
        isolate(sku, storeCode, quantity + 20);
        long line = addToCart(ALICE, sku, quantity);
        return place(ALICE, new PlaceOrderRequest(List.of(line), FulfillmentType.STORE_PICKUP,
                PaymentMethod.PAY_AT_STORE, "Người Nhận", "0912345678", null, storeId(storeCode), null, null));
    }

    /** One ONLINE STORE_PICKUP Order (PENDING_PAYMENT until {@link #markPaid}). */
    long onlinePickup(String storeCode, String sku, int quantity) {
        isolate(sku, storeCode, quantity + 20);
        long line = addToCart(ALICE, sku, quantity);
        return place(ALICE, new PlaceOrderRequest(List.of(line), FulfillmentType.STORE_PICKUP, PaymentMethod.ONLINE,
                "Người Nhận", "0912345678", null, storeId(storeCode), null, null));
    }

    /**
     * Historical V3-shape fixture: one ONLINE DELIVERY Order with TWO Store Fulfillments (used by downstream
     * return/refund/review/exception tests on legacy multi-fulfillment data; new checkouts are single-source).
     */
    long onlineTwoStores(String storeA, String skuA, String storeB, String skuB) {
        return createLegacySplitOrder(storeA, skuA, 1, 20, storeB, skuB, 1, 20);
    }

    private long createLegacySplitOrder(String storeA, String skuA, int qA, int initQtyA,
                                        String storeB, String skuB, int qB, int initQtyB) {
        long spA = spIdEnsured(skuA, storeA);
        long spB = spIdEnsured(skuB, storeB);
        jdbc.update("update store_products set quantity = ?, status = 'ACTIVE' where store_product_id = ?",
                initQtyA, spA);
        jdbc.update("update store_products set quantity = ?, status = 'ACTIVE' where store_product_id = ?",
                initQtyB, spB);

        long spWhA = spIdEnsured(skuA, WH_HCM);
        int whQtyBefore = quantityAt(skuA, WH_HCM);
        if (whQtyBefore < qA) {
            jdbc.update("update store_products set quantity = ?, reserved_quantity = 0, status = 'ACTIVE' where store_product_id = ?",
                    qA + 20, spWhA);
        }
        long orderId = codDelivery(WH_HCM, skuA, qA);
        long f1 = onlyFulfillment(orderId);
        // Restore WH_HCM stock and remove temporary warehouse ORDER movement
        jdbc.update("delete from inventory_movements where reference_order_id = ?", orderId);
        jdbc.update("update store_products set quantity = quantity + ? where store_product_id = ?", qA, spWhA);

        jdbc.update("update orders set store_id = null, payment_method = 'ONLINE', order_status = 'PENDING_PAYMENT' where order_id = ?", orderId);
        jdbc.update("update order_status_history set new_status = 'PENDING_PAYMENT', note = 'Tạo đơn ONLINE legacy fixture' where order_id = ?", orderId);
        jdbc.update("update order_fulfillments set store_id = ? where fulfillment_id = ?", storeId(storeA), f1);
        jdbc.update("update order_items set store_product_id = ? where fulfillment_id = ?", spA, f1);
        jdbc.update("insert into inventory_movements (store_product_id, type, quantity_change, quantity_before, quantity_after, reference_order_id, note) "
                + "values (?, 'ORDER', ?, ?, ?, ?, 'Legacy fixture part 1')", spA, -qA, initQtyA, initQtyA - qA, orderId);
        jdbc.update("update store_products set quantity = ? where store_product_id = ?", initQtyA - qA, spA);

        java.math.BigDecimal priceB = jdbc.queryForObject("select price from products where sku = ?", java.math.BigDecimal.class, skuB);
        String nameB = jdbc.queryForObject("select name from products where sku = ?", String.class, skuB);
        java.math.BigDecimal subB = priceB.multiply(java.math.BigDecimal.valueOf(qB));
        jdbc.update("insert into order_fulfillments (order_id, store_id, fulfillment_type, status) values (?, ?, 'DELIVERY', 'CONFIRMED')",
                orderId, storeId(storeB));
        long f2 = jdbc.queryForObject("select max(fulfillment_id) from order_fulfillments where order_id = ?", Long.class, orderId);
        jdbc.update("insert into order_fulfillment_status_history (fulfillment_id, old_status, new_status, changed_by_user_id, note) values (?, null, 'CONFIRMED', null, 'Fixture part 2')",
                f2);
        jdbc.update("insert into order_items (order_id, fulfillment_id, store_product_id, product_name, unit_price, quantity, subtotal, discount_amount) values (?, ?, ?, ?, ?, ?, ?, 0)",
                orderId, f2, spB, nameB, priceB, qB, subB);
        jdbc.update("insert into inventory_movements (store_product_id, type, quantity_change, quantity_before, quantity_after, reference_order_id, note) "
                + "values (?, 'ORDER', ?, ?, ?, ?, 'Legacy fixture part 2')", spB, -qB, initQtyB, initQtyB - qB, orderId);
        jdbc.update("update store_products set quantity = ? where store_product_id = ?", initQtyB - qB, spB);

        jdbc.update("update orders set total_amount = total_amount + ?, goods_subtotal = goods_subtotal + ? where order_id = ?", subB, subB, orderId);
        jdbc.update("insert into payments (order_id, method, provider, provider_order_code, amount, status, refund_status, transaction_code) "
                + "select order_id, 'ONLINE', 'MOCK', order_id, total_amount, 'PENDING', 'NONE', concat('MOCK-FIX-', order_id) from orders where order_id = ?", orderId);
        return orderId;
    }

    private long spIdEnsured(String sku, String storeCode) {
        ensureStoreProduct(sku, storeCode);
        return storeProduct(sku, storeCode);
    }

    private long place(String email, PlaceOrderRequest request) {
        CheckoutResultResponse result = checkoutService.placeOrder(email, request);
        if (result.orders().size() != 1) {
            throw new IllegalStateException("expected one Order, got " + result.orders().size());
        }
        return result.orders().get(0).orderId();
    }

    /**
     * Historical V3-shape fixture: one ONLINE DELIVERY Order whose single SKU spans two Fulfillments.
     */
    long onlineSplitSameSku(String sku, String storeA, int qtyA, String storeB, int qtyB, int requested) {
        int qA = Math.min(qtyA, requested);
        int qB = requested - qA;
        return createLegacySplitOrder(storeA, sku, qA, qtyA, storeB, sku, qB, qtyB);
    }

    /** Moves the creation time of an Order back, which is how a payment deadline is brought closer in tests. */
    void ageOrder(long orderId, long minutes) {
        jdbc.update("update orders set created_at = ? where order_id = ?",
                java.time.LocalDateTime.now().minusMinutes(minutes).withNano(0), orderId);
        jdbc.update("update stock_reservations r join orders o using(order_id) set r.created_at=o.created_at,"
                + " r.expires_at=o.created_at + interval 15 minute where r.order_id=?", orderId);
    }

    /** Id of the (single) payment attempt of an Order. */
    long attemptId(long orderId) {
        return jdbc.queryForObject("select min(payment_id) from payments where order_id = ?", Long.class, orderId);
    }

    java.util.Map<String, Object> payment(long paymentId) {
        return jdbc.queryForMap("select * from payments where payment_id = ?", paymentId);
    }

    List<java.util.Map<String, Object>> payments(long orderId) {
        return jdbc.queryForList("select * from payments where order_id = ? order by payment_id", orderId);
    }

    int cancelRestores(long orderId) {
        return jdbc.queryForObject("select count(*) from inventory_movements where reference_order_id = ? "
                + "and type = 'CANCEL_ORDER'", Integer.class, orderId);
    }

    /** Writes what a verified ONLINE payment result (BE-05) would write: Payment SUCCESS, Order PAID + CONFIRMED. */
    void markPaid(long orderId) {
        jdbc.update("update payments set status = 'SUCCESS', paid_at = CURRENT_TIMESTAMP(6) where order_id = ?", orderId);
        jdbc.update("update orders set payment_status = 'PAID', order_status = 'CONFIRMED' where order_id = ?",
                orderId);
    }

    void setOrderStatus(long orderId, String status) {
        jdbc.update("update orders set order_status = ? where order_id = ?", status, orderId);
    }

    // ---------------------------------------------------------------- reads

    List<Fulfillment> fulfillments(long orderId) {
        return jdbc.query("select fulfillment_id, store_id, status from order_fulfillments where order_id = ? "
                        + "order by fulfillment_id", (rs, i) -> new Fulfillment(rs.getLong(1), rs.getLong(2),
                rs.getString(3)), orderId);
    }

    long fulfillmentOf(long orderId, String storeCode) {
        long store = storeId(storeCode);
        return fulfillments(orderId).stream().filter(f -> f.storeId() == store).findFirst().orElseThrow().id();
    }

    long onlyFulfillment(long orderId) {
        List<Fulfillment> all = fulfillments(orderId);
        if (all.size() != 1) {
            throw new IllegalStateException("expected one Fulfillment, got " + all.size());
        }
        return all.get(0).id();
    }

    String fulfillmentStatus(long fulfillmentId) {
        return jdbc.queryForObject("select status from order_fulfillments where fulfillment_id = ?",
                String.class, fulfillmentId);
    }

    String orderStatus(long orderId) {
        return jdbc.queryForObject("select order_status from orders where order_id = ?", String.class, orderId);
    }

    String paymentStatus(long orderId) {
        return jdbc.queryForObject("select payment_status from orders where order_id = ?", String.class, orderId);
    }

    String pickupCode(long fulfillmentId) {
        return jdbc.queryForObject("select pickup_code from order_fulfillments where fulfillment_id = ?",
                String.class, fulfillmentId);
    }

    int successfulPayments(long orderId) {
        return jdbc.queryForObject("select count(*) from payments where order_id = ? and status = 'SUCCESS'",
                Integer.class, orderId);
    }

    int fulfillmentHistory(long fulfillmentId) {
        return jdbc.queryForObject("select count(*) from order_fulfillment_status_history "
                + "where fulfillment_id = ?", Integer.class, fulfillmentId);
    }

    int orderHistory(long orderId) {
        return jdbc.queryForObject("select count(*) from order_status_history where order_id = ?",
                Integer.class, orderId);
    }

    /** quantity, reserved_quantity of every StoreProduct, and the number of inventory movements. */
    Map<Long, List<Integer>> stockSnapshot() {
        Map<Long, List<Integer>> snapshot = new java.util.LinkedHashMap<>();
        jdbc.query("select store_product_id, quantity, reserved_quantity from store_products "
                + "order by store_product_id", rs -> {
            snapshot.put(rs.getLong(1), new ArrayList<>(List.of(rs.getInt(2), rs.getInt(3))));
        });
        return snapshot;
    }

    long movements() {
        return jdbc.queryForObject("select count(*) from inventory_movements", Long.class);
    }
}
