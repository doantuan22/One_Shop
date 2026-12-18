package com.oneshop;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test-side helper for the first-time COD rule: most legacy fixtures expect the customer account to behave as a
 * repeat COD customer (under the threshold), so they get one prior non-cancelled COD Order during setup. Tests that
 * exercise the first-time OTP flow must not use this helper.
 */
final class CodTestFixtures {

    private CodTestFixtures() {
    }

    static void ensurePriorCod(JdbcTemplate jdbc, String email) {
        Long existing = jdbc.queryForObject(
                "select count(*) from orders o join users u on u.user_id = o.user_id "
                        + "where u.email = ? and o.payment_method = 'COD' and o.order_status <> 'CANCELLED'",
                Long.class, email);
        if (existing != null && existing > 0) {
            return;
        }
        jdbc.update("insert into checkout_sessions (user_id, total_amount, status) "
                + "select user_id, 0, 'CREATED' from users where email = ? limit 1", email);
        Long checkoutId = jdbc.queryForObject(
                "select max(cs.checkout_id) from checkout_sessions cs join users u on u.user_id = cs.user_id "
                        + "where u.email = ?", Long.class, email);
        jdbc.update("insert into orders (checkout_id, user_id, store_id, fulfillment_type, payment_method, "
                        + "payment_status, order_status, receiver_name, receiver_phone, shipping_address, "
                        + "total_amount, goods_subtotal, shipping_fee, discount_amount) "
                        + "select ?, u.user_id, null, 'DELIVERY', 'COD', 'UNPAID', 'CONFIRMED', "
                        + "'Test COD customer', '0911111111', '12 Test COD street', 0, 0, 0, 0 "
                        + "from users u where u.email = ?",
                checkoutId, email);
        Long orderId = jdbc.queryForObject(
                "select max(o.order_id) from orders o join users u on u.user_id = o.user_id where u.email = ?",
                Long.class, email);
        jdbc.update("insert into order_status_history (order_id, old_status, new_status, changed_by_user_id, note, "
                + "changed_at) values (?, null, 'CONFIRMED', null, 'Test prior COD order', current_timestamp(6))",
                orderId);
    }
}
