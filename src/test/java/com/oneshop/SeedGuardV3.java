package com.oneshop;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * V3 fixture guard for tests that must really commit (concurrent transactions, fault injection): it
 * remembers the tables a V3 checkout touches and puts them back afterwards, so the test database is left as found.
 *
 * <p>It removes every checkout session, Order, OrderFulfillment (and its history), OrderItem, Payment, status
 * history entry and InventoryMovement created after {@link #remember()}, restores quantity / reserved quantity /
 * price / status of all StoreProducts, restores Product prices, and restores the cart lines (same ids, Product,
 * nullable StoreProduct, quantity).
 *
 * <p>Never runs against a database whose name does not end with {@code _test}: see {@link #isTestDatabase()}.
 */
final class SeedGuardV3 {

    private record StoreProductState(long id, int quantity, int reserved, BigDecimal price, String status,
                                     LocalDateTime updatedAt) {
    }

    private record ProductState(long id, BigDecimal price, String status) {
    }

    private record StoreState(long id, String status, boolean delivery, boolean pickup) {
    }

    private record CartLine(long id, long cartId, long productId, Long storeProductId, int quantity,
                            LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    private record CartState(long id, LocalDateTime createdAt, LocalDateTime updatedAt) {
    }

    /** A seeded ONLINE Order that the payment timeout scan would otherwise cancel (its payment window is long over). */
    private record ShieldedOrder(long id, LocalDateTime createdAt) {
    }

    private final JdbcTemplate jdbc;
    private long maxOrder;
    private long maxCheckout;
    private long maxMovement;
    private long maxHistory;
    private long maxFulfillment;
    private long maxStoreProduct;
    private long maxPromotion;
    private long maxBatch;
    private long maxBlacklist;
    private long maxOtp;
    private long maxShipment;
    private long maxShipmentEvent;
    private long maxNote;
    private long maxFraudFlag;
    private List<StoreProductState> storeProducts;
    private List<ProductState> products;
    private List<StoreState> stores;
    private List<CartLine> cartLines;
    private List<CartState> carts;
    private List<ShieldedOrder> shielded = List.of();

    SeedGuardV3(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The only databases these tests may write to. */
    boolean isTestDatabase() {
        String name = jdbc.queryForObject("select database()", String.class);
        return name != null && name.toLowerCase(java.util.Locale.ROOT).matches("oneshop[a-z0-9_]*_test");
    }

    void remember() {
        requireTestDatabase();
        maxOrder = max("orders", "order_id");
        maxCheckout = max("checkout_sessions", "checkout_id");
        maxMovement = max("inventory_movements", "movement_id");
        maxHistory = max("order_status_history", "history_id");
        maxFulfillment = max("order_fulfillments", "fulfillment_id");
        maxStoreProduct = max("store_products", "store_product_id");
        maxPromotion = max("promotions", "promotion_id");
        maxBatch = max("store_product_batches", "batch_id");
        maxBlacklist = max("cod_blacklist", "blacklist_id");
        maxOtp = max("order_otp_verifications", "otp_id");
        maxShipment = max("shipments", "shipment_id");
        maxShipmentEvent = max("shipment_events", "event_id");
        maxNote = max("order_internal_notes", "note_id");
        maxFraudFlag = max("customer_fraud_flags", "flag_id");
        storeProducts = jdbc.query("select store_product_id, quantity, reserved_quantity, price, status, updated_at "
                        + "from store_products",
                (rs, i) -> new StoreProductState(rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getBigDecimal(4),
                        rs.getString(5), rs.getTimestamp(6).toLocalDateTime()));
        products = jdbc.query("select product_id, price, status from products",
                (rs, i) -> new ProductState(rs.getLong(1), rs.getBigDecimal(2), rs.getString(3)));
        stores = jdbc.query("select store_id, status, delivery_enabled, pickup_enabled from stores",
                (rs, i) -> new StoreState(rs.getLong(1), rs.getString(2), rs.getBoolean(3), rs.getBoolean(4)));
        cartLines = jdbc.query("select cart_item_id, cart_id, product_id, store_product_id, quantity, created_at, "
                        + "updated_at from cart_items",
                (rs, i) -> new CartLine(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        rs.getObject(4) == null ? null : rs.getLong(4), rs.getInt(5),
                        rs.getTimestamp(6).toLocalDateTime(), rs.getTimestamp(7).toLocalDateTime()));
        carts = jdbc.query("select cart_id, created_at, updated_at from carts",
                (rs, i) -> new CartState(rs.getLong(1), rs.getTimestamp(2).toLocalDateTime(),
                        rs.getTimestamp(3).toLocalDateTime()));
        // V3-BE-05: the timeout scan is global. Seeded ONLINE Orders still waiting for payment look expired, so they
        // are given a fresh created_at for the duration of a test and put back by restore().
        shielded = jdbc.query("select order_id, created_at from orders where payment_method = 'ONLINE' "
                        + "and order_status in ('PENDING_PAYMENT', 'NEEDS_ATTENTION') and order_id <= ?",
                (rs, i) -> new ShieldedOrder(rs.getLong(1), rs.getTimestamp(2).toLocalDateTime()), maxOrder);
        for (ShieldedOrder order : shielded) {
            jdbc.update("update orders set created_at = ? where order_id = ?", LocalDateTime.now().withNano(0),
                    order.id());
        }
    }

    void restore() {
        requireTestDatabase();
        for (ShieldedOrder order : shielded) {
            jdbc.update("update orders set created_at = ? where order_id = ?", order.createdAt(), order.id());
        }
        jdbc.update("delete from inventory_movements where movement_id > ? or batch_id > ?", maxMovement, maxBatch);
        jdbc.update("delete from store_product_batches where batch_id > ?", maxBatch);
        jdbc.update("delete from order_status_history where history_id > ?", maxHistory);
        jdbc.update("delete from order_fulfillment_status_history where fulfillment_id > ?", maxFulfillment);
        jdbc.update("delete from shipment_events where event_id > ?", maxShipmentEvent);
        jdbc.update("delete from shipment_events where shipment_id in "
                + "(select shipment_id from shipments where shipment_id > ? or order_id > ?)", maxShipment, maxOrder);
        jdbc.update("delete from shipments where shipment_id > ? or order_id > ?", maxShipment, maxOrder);
        jdbc.update("delete from order_internal_notes where note_id > ?", maxNote);
        jdbc.update("delete from order_otp_verifications where otp_id > ?", maxOtp);
        jdbc.update("delete from customer_fraud_flags where flag_id > ?", maxFraudFlag);
        jdbc.update("delete from cod_blacklist where blacklist_id > ?", maxBlacklist);
        jdbc.update("delete from payment_refunds where order_id > ?", maxOrder);
        jdbc.update("delete from order_cancel_requests where order_id > ?", maxOrder);
        // post-delivery returns of the Orders above: ledger rows first (they point at the return), then its children
        jdbc.update("delete from order_return_images where return_id in "
                + "(select return_id from order_returns where order_id > ?)", maxOrder);
        jdbc.update("delete from order_return_items where return_id in "
                + "(select return_id from order_returns where order_id > ?)", maxOrder);
        jdbc.update("delete from order_returns where order_id > ?", maxOrder);
        // payOS webhook journal of those payments (it points at the payment)
        jdbc.update("delete from payment_provider_events where payment_id in "
                + "(select payment_id from payments where order_id > ?)", maxOrder);
        jdbc.update("delete from payments where order_id > ?", maxOrder);
        // promotion uses of the checkouts above, and the uses they spent (usage rows are put back to the remembered count)
        jdbc.update("delete from promotion_usages where checkout_id > ?", maxCheckout);
        jdbc.update("delete from promotions where promotion_id > ?", maxPromotion);
        jdbc.update("update promotions set used_count = (select count(*) from promotion_usages u where "
                + "u.promotion_id = promotions.promotion_id and u.status = 'USED')");
        jdbc.update("delete from order_items where order_id > ?", maxOrder);
        jdbc.update("delete from order_fulfillments where fulfillment_id > ?", maxFulfillment);
        jdbc.update("delete from stock_reservations where order_id > ?", maxOrder);
        jdbc.update("delete from orders where order_id > ?", maxOrder);
        jdbc.update("delete from checkout_sessions where checkout_id > ?", maxCheckout);
        // StoreProducts a test had to create (BE-04); nothing references them once Orders and movements are gone
        jdbc.update("delete from cart_items where store_product_id > ?", maxStoreProduct);
        jdbc.update("delete from store_products where store_product_id > ?", maxStoreProduct);

        for (StoreProductState state : storeProducts) {
            jdbc.update("update store_products set quantity = ?, reserved_quantity = ?, status = ?, "
                            + "price = ?, updated_at = ? where store_product_id = ?",
                    state.quantity(), state.reserved(), state.status(), state.price(), state.updatedAt(), state.id());
        }
        for (ProductState state : products) {
            jdbc.update("update products set price = ?, status = ? where product_id = ? "
                    + "and (price <> ? or status <> ?)", state.price(), state.status(), state.id(), state.price(),
                    state.status());
        }

        for (StoreState state : stores) {
            jdbc.update("update stores set status = ?, delivery_enabled = ?, pickup_enabled = ? "
                            + "where store_id = ? and (status <> ? or delivery_enabled <> ? or pickup_enabled <> ?)",
                    state.status(), state.delivery(), state.pickup(), state.id(), state.status(), state.delivery(),
                    state.pickup());
        }

        Set<Long> remembered = cartLines.stream().map(CartLine::id).collect(Collectors.toSet());
        List<Long> present = jdbc.queryForList("select cart_item_id from cart_items", Long.class);
        present.stream().filter(id -> !remembered.contains(id))
                .forEach(id -> jdbc.update("delete from cart_items where cart_item_id = ?", id));
        for (CartLine line : cartLines) {
            if (present.contains(line.id())) {
                jdbc.update("update cart_items set quantity = ?, created_at = ?, updated_at = ? "
                                + "where cart_item_id = ? and (quantity <> ?)",
                        line.quantity(), line.createdAt(), line.updatedAt(), line.id(), line.quantity());
            } else {
                jdbc.update("insert into cart_items (cart_item_id, cart_id, product_id, store_product_id, quantity, "
                                + "created_at, updated_at) values (?,?,?,?,?,?,?)",
                        line.id(), line.cartId(), line.productId(), line.storeProductId(), line.quantity(),
                        line.createdAt(), line.updatedAt());
            }
        }
        Set<Long> rememberedCarts = carts.stream().map(CartState::id).collect(Collectors.toSet());
        jdbc.queryForList("select cart_id from carts", Long.class).stream()
                .filter(id -> !rememberedCarts.contains(id))
                .forEach(id -> jdbc.update("delete from carts where cart_id = ?", id));
        for (CartState state : carts) {
            jdbc.update("update carts set created_at = ?, updated_at = ? where cart_id = ?",
                    state.createdAt(), state.updatedAt(), state.id());
        }
    }

    private void requireTestDatabase() {
        if (!isTestDatabase()) {
            throw new IllegalStateException("Fixture writes require an isolated oneshop*_test database.");
        }
    }

    /** Counts of the tables a checkout writes to, for "nothing was created" assertions. */
    Map<String, Long> counts() {
        return Map.of(
                "checkout_sessions", count("checkout_sessions"),
                "orders", count("orders"),
                "order_fulfillments", count("order_fulfillments"),
                "order_fulfillment_status_history", count("order_fulfillment_status_history"),
                "order_items", count("order_items"),
                "inventory_movements", count("inventory_movements"),
                "order_status_history", count("order_status_history"),
                "payments", count("payments"),
                "cart_items", count("cart_items"));
    }

    private long count(String table) {
        Long value = jdbc.queryForObject("select count(*) from " + table, Long.class);
        return value == null ? 0 : value;
    }

    private long max(String table, String column) {
        Long value = jdbc.queryForObject("select coalesce(max(" + column + "), 0) from " + table, Long.class);
        return value == null ? 0 : value;
    }
}
