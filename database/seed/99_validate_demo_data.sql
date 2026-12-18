/* Read-only validation for the V3 demo/test seed (MySQL 8).
   This file never modifies data or schema. Any failed invariant fails the query. */
SET NAMES utf8mb4;

SELECT table_name, table_rows AS approx_rows
FROM information_schema.tables
WHERE table_schema = DATABASE()
ORDER BY table_name;

SELECT CASE
    WHEN (SELECT COUNT(*) FROM products WHERE status = 'ACTIVE') >= 20
    THEN 'PASS'
    ELSE (SELECT 'Expected at least 20 active catalog products.' UNION ALL SELECT 'abort')
END AS chk_active_products;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM products p
        WHERE p.status = 'ACTIVE'
          AND (p.price <= 0
               OR NOT EXISTS (SELECT 1 FROM brands b WHERE b.brand_id = p.brand_id)
               OR NOT EXISTS (SELECT 1 FROM categories c WHERE c.category_id = p.category_id))
    )
    THEN 'PASS'
    ELSE (SELECT 'An active product has an invalid price, Brand or Category.' UNION ALL SELECT 'abort')
END AS chk_product_refs;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM products p
        WHERE p.status = 'ACTIVE'
          AND (SELECT COUNT(*) FROM product_images i
               WHERE i.product_id = p.product_id AND i.is_primary = 1) <> 1
    )
    THEN 'PASS'
    ELSE (SELECT 'Every active Product must have exactly one primary image.' UNION ALL SELECT 'abort')
END AS chk_primary_image;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM product_images
        WHERE image_url NOT LIKE 'https://res.cloudinary.com/%'
           OR public_id NOT LIKE 'oneshop/seed/products/%'
           OR image_url NOT LIKE CONCAT('%', public_id, '%')
    )
    THEN 'PASS'
    ELSE (SELECT 'A product image is outside the expected Cloudinary namespace.' UNION ALL SELECT 'abort')
END AS chk_image_namespace;

SELECT CASE
    WHEN EXISTS (
        SELECT 1 FROM products p
        WHERE p.status = 'ACTIVE'
          AND EXISTS (SELECT 1 FROM store_products sp WHERE sp.product_id = p.product_id)
    )
    THEN 'PASS'
    ELSE (SELECT 'No active product is offered by any StoreProduct.' UNION ALL SELECT 'abort')
END AS chk_store_products_exist;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM store_products
        WHERE quantity < 0 OR reserved_quantity < 0 OR reserved_quantity > quantity
    )
    THEN 'PASS'
    ELSE (SELECT 'StoreProduct quantity/reserved quantity is inconsistent.' UNION ALL SELECT 'abort')
END AS chk_store_product_qty;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM staff_store_assignments
        WHERE status = 'ACTIVE'
        GROUP BY user_id HAVING COUNT(*) > 1
    )
    THEN 'PASS'
    ELSE (SELECT 'A Staff user has multiple ACTIVE Store assignments.' UNION ALL SELECT 'abort')
END AS chk_staff_one_active_store;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM order_items oi
        JOIN order_fulfillments f ON f.fulfillment_id = oi.fulfillment_id
        JOIN store_products sp ON sp.store_product_id = oi.store_product_id
        WHERE f.order_id <> oi.order_id OR f.store_id <> sp.store_id
    )
    THEN 'PASS'
    ELSE (SELECT 'OrderItem Order/Fulfillment/StoreProduct references disagree.' UNION ALL SELECT 'abort')
END AS chk_order_item_refs;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM order_items
        WHERE subtotal <> unit_price * quantity
           OR discount_amount < 0 OR discount_amount > subtotal
    )
    THEN 'PASS'
    ELSE (SELECT 'OrderItem subtotal or discount is inconsistent.' UNION ALL SELECT 'abort')
END AS chk_order_item_math;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM orders o
        WHERE o.total_amount <> (SELECT COALESCE(SUM(oi.subtotal), 0) FROM order_items oi WHERE oi.order_id = o.order_id)
                                  - o.discount_amount + o.shipping_fee
           OR o.goods_subtotal <> (SELECT COALESCE(SUM(oi.subtotal), 0) FROM order_items oi WHERE oi.order_id = o.order_id)
           OR o.total_amount <> o.goods_subtotal - o.discount_amount + o.shipping_fee
    )
    THEN 'PASS'
    ELSE (SELECT 'Order total does not match its items, discount and shipping fee.' UNION ALL SELECT 'abort')
END AS chk_order_total;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM orders
        WHERE (fulfillment_type = 'DELIVERY' AND shipping_fee <> 30000)
           OR (fulfillment_type = 'STORE_PICKUP' AND shipping_fee <> 0)
    )
    THEN 'PASS'
    ELSE (SELECT 'Order shipping fee does not match the active checkout policy.' UNION ALL SELECT 'abort')
END AS chk_order_shipping_fee;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM payments p
        JOIN orders o ON o.order_id = p.order_id
        WHERE p.amount <> o.total_amount
    )
    THEN 'PASS'
    ELSE (SELECT 'Payment amount does not match its Order total.' UNION ALL SELECT 'abort')
END AS chk_payment_amount;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM payment_refunds r
        JOIN payments p ON p.payment_id = r.payment_id
        WHERE r.status <> 'SIMULATION_FAILED' AND r.amount > p.amount
    )
     AND NOT EXISTS (SELECT 1 FROM payments WHERE committed_refund_total < 0 OR committed_refund_total > amount)
    THEN 'PASS'
    ELSE (SELECT 'A simulated refund exceeds the associated Payment amount.' UNION ALL SELECT 'abort')
END AS chk_refund_amount;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM inventory_movements
        WHERE quantity_before < 0 OR quantity_after < 0
           OR quantity_after <> quantity_before + quantity_change
    )
    THEN 'PASS'
    ELSE (SELECT 'An InventoryMovement has invalid quantities or arithmetic.' UNION ALL SELECT 'abort')
END AS chk_inventory_math;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM store_products sp
        WHERE EXISTS (SELECT 1 FROM inventory_movements m WHERE m.store_product_id = sp.store_product_id)
          AND sp.quantity <> (
              SELECT m.quantity_after FROM inventory_movements m
              WHERE m.store_product_id = sp.store_product_id ORDER BY m.movement_id DESC LIMIT 1
          )
    )
    THEN 'PASS'
    ELSE (SELECT 'StoreProduct quantity differs from its latest InventoryMovement.' UNION ALL SELECT 'abort')
END AS chk_inventory_latest;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM reviews r
        JOIN order_items oi ON oi.order_item_id = r.order_item_id
        WHERE r.product_id <> (SELECT sp.product_id FROM store_products sp WHERE sp.store_product_id = oi.store_product_id)
           OR r.order_id <> oi.order_id
    )
    THEN 'PASS'
    ELSE (SELECT 'Review OrderItem/Product references disagree.' UNION ALL SELECT 'abort')
END AS chk_review_refs;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM payments
        WHERE transaction_code IS NOT NULL AND
          ((method = 'ONLINE' AND transaction_code NOT LIKE 'MOCK-%') OR
           (method IN ('COD', 'PAY_AT_STORE') AND transaction_code NOT LIKE 'PAY-%'))
    )
    THEN 'PASS'
    ELSE (SELECT 'A seeded Payment contains a non-mock transaction reference.' UNION ALL SELECT 'abort')
END AS chk_mock_payments;

SELECT CASE
    WHEN NOT EXISTS (SELECT sku FROM products GROUP BY sku HAVING COUNT(*) > 1)
     AND NOT EXISTS (SELECT store_id, product_id FROM store_products GROUP BY store_id, product_id HAVING COUNT(*) > 1)
     AND NOT EXISTS (SELECT cart_id, product_id FROM cart_items GROUP BY cart_id, product_id HAVING COUNT(*) > 1)
    THEN 'PASS'
    ELSE (SELECT 'Duplicate SKU, StoreProduct or CartItem found.' UNION ALL SELECT 'abort')
END AS chk_uniqueness;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM staff_store_assignments a JOIN users u ON u.user_id = a.user_id
                     JOIN roles r ON r.role_id = u.role_id WHERE r.name NOT IN ('WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF', 'STORE_MANAGER', 'STORE_STAFF'))
     AND NOT EXISTS (SELECT 1 FROM staff_store_assignments a JOIN users u ON u.user_id = a.user_id
                     JOIN stores s ON s.store_id = a.store_id WHERE a.status = 'ACTIVE' AND (s.status <> 'ACTIVE' OR u.status <> 'ACTIVE'))
     AND NOT EXISTS (SELECT 1 FROM users WHERE email NOT LIKE '%@example.com' OR password_hash NOT LIKE '$2%$%')
    THEN 'PASS'
    ELSE (SELECT 'Demo account email, PasswordEncoder hash or Staff role is invalid.' UNION ALL SELECT 'abort')
END AS chk_demo_accounts;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM reviews r JOIN order_items i ON i.order_item_id = r.order_item_id
                     JOIN orders o ON o.order_id = i.order_id JOIN order_fulfillments f ON f.fulfillment_id = i.fulfillment_id
                     WHERE r.user_id <> o.user_id OR o.payment_status <> 'PAID' OR f.status <> 'COMPLETED' OR r.rating NOT BETWEEN 1 AND 5)
    THEN 'PASS'
    ELSE (SELECT 'Review lacks a received and paid purchase by its owner.' UNION ALL SELECT 'abort')
END AS chk_review_purchase;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM review_replies reply JOIN reviews r ON r.review_id = reply.review_id
                     JOIN order_items i ON i.order_item_id = r.order_item_id JOIN store_products sp ON sp.store_product_id = i.store_product_id
                     WHERE NOT EXISTS (SELECT 1 FROM users u JOIN roles ro ON ro.role_id = u.role_id
                                       WHERE u.user_id = reply.staff_user_id AND ro.name = 'ADMIN')
                       AND NOT EXISTS (SELECT 1 FROM staff_store_assignments a
                                       WHERE a.user_id = reply.staff_user_id AND a.store_id = sp.store_id AND a.status = 'ACTIVE'))
    THEN 'PASS'
    ELSE (SELECT 'Review reply is outside the Staff source Store.' UNION ALL SELECT 'abort')
END AS chk_review_reply_store;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM orders o WHERE o.discount_amount <> (SELECT COALESCE(SUM(discount_amount), 0) FROM order_items i WHERE i.order_id = o.order_id))
     AND NOT EXISTS (SELECT 1 FROM checkout_sessions c WHERE c.total_amount <> (SELECT COALESCE(SUM(total_amount), 0) FROM orders o WHERE o.checkout_id = c.checkout_id))
    THEN 'PASS'
    ELSE (SELECT 'Discount or checkout totals do not match their children.' UNION ALL SELECT 'abort')
END AS chk_discount_checkout_totals;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM (
            SELECT quantity_before, quantity_after,
                   LAG(quantity_after, 1, 0) OVER (PARTITION BY store_product_id ORDER BY movement_id) AS previous_after
            FROM inventory_movements
        ) ledger WHERE quantity_before <> previous_after
    )
    THEN 'PASS'
    ELSE (SELECT 'Inventory ledger has a gap or an inconsistent opening balance.' UNION ALL SELECT 'abort')
END AS chk_inventory_ledger_continuity;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM order_items i WHERE
            -(SELECT COALESCE(SUM(m.quantity_change), 0) FROM inventory_movements m
              WHERE m.reference_order_id = i.order_id AND m.store_product_id = i.store_product_id AND m.type = 'ORDER') <> i.quantity
    )
    THEN 'PASS'
    ELSE (SELECT 'Purchased quantity differs from ORDER inventory deductions.' UNION ALL SELECT 'abort')
END AS chk_inventory_order_deductions;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM order_items i JOIN orders o ON o.order_id = i.order_id WHERE o.order_status = 'CANCELLED' AND
            (SELECT COALESCE(SUM(m.quantity_change), 0) FROM inventory_movements m
             WHERE m.reference_order_id = i.order_id AND m.store_product_id = i.store_product_id AND m.type = 'CANCEL_ORDER') <> i.quantity
    )
    THEN 'PASS'
    ELSE (SELECT 'Cancelled order stock was not restored exactly once.' UNION ALL SELECT 'abort')
END AS chk_inventory_cancel_restore;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM (
            SELECT fulfillment_id, old_status, new_status, changed_at,
                   LAG(new_status) OVER (PARTITION BY fulfillment_id ORDER BY history_id) AS previous_status,
                   LAG(changed_at) OVER (PARTITION BY fulfillment_id ORDER BY history_id) AS previous_time,
                   ROW_NUMBER() OVER (PARTITION BY fulfillment_id ORDER BY history_id) AS rn
            FROM order_fulfillment_status_history
        ) h
        WHERE (rn = 1 AND old_status IS NOT NULL)
           OR (rn > 1 AND (old_status IS NULL OR old_status <> previous_status OR changed_at < previous_time))
    )
    THEN 'PASS'
    ELSE (SELECT 'Fulfillment history is discontinuous or out of time order.' UNION ALL SELECT 'abort')
END AS chk_fulfillment_history_continuity;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM order_fulfillment_status_history h
        JOIN order_fulfillments f ON f.fulfillment_id = h.fulfillment_id
        WHERE h.old_status IS NOT NULL AND NOT (
            (h.old_status = 'PENDING_PAYMENT' AND h.new_status IN ('CONFIRMED', 'CANCELLED')) OR
            (h.old_status = 'CONFIRMED' AND h.new_status IN ('PREPARING', 'CANCELLED')) OR
            (h.old_status = 'PREPARING' AND ((f.fulfillment_type = 'DELIVERY' AND h.new_status = 'PACKED') OR (f.fulfillment_type = 'STORE_PICKUP' AND h.new_status = 'READY_FOR_PICKUP'))) OR
            (h.old_status = 'PACKED' AND h.new_status = 'SHIPPING') OR
            (h.old_status = 'SHIPPING' AND h.new_status IN ('COMPLETED', 'FAILED', 'RETURNING')) OR
            (h.old_status = 'READY_FOR_PICKUP' AND h.new_status IN ('COMPLETED', 'FAILED')) OR
            (h.old_status = 'FAILED' AND h.new_status IN ('PACKED', 'READY_FOR_PICKUP', 'CANCELLED', 'RETURNING', 'FAILED')) OR
            (h.old_status = 'RETURNING' AND h.new_status = 'CANCELLED')
        )
    )
    THEN 'PASS'
    ELSE (SELECT 'Fulfillment history contains an illegal transition.' UNION ALL SELECT 'abort')
END AS chk_fulfillment_transitions;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM order_fulfillments f
        WHERE NOT EXISTS (SELECT 1 FROM order_fulfillment_status_history h WHERE h.fulfillment_id = f.fulfillment_id)
           OR f.status <> (SELECT new_status FROM order_fulfillment_status_history h WHERE h.fulfillment_id = f.fulfillment_id ORDER BY history_id DESC LIMIT 1)
    )
     AND NOT EXISTS (
        SELECT 1 FROM orders o
        WHERE NOT EXISTS (SELECT 1 FROM order_status_history h WHERE h.order_id = o.order_id)
           OR o.order_status <> (SELECT new_status FROM order_status_history h WHERE h.order_id = o.order_id ORDER BY history_id DESC LIMIT 1)
    )
    THEN 'PASS'
    ELSE (SELECT 'Current order/fulfillment status differs from its latest history.' UNION ALL SELECT 'abort')
END AS chk_current_status_matches_history;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM (
            SELECT old_status, new_status, changed_at,
                   LAG(new_status) OVER (PARTITION BY order_id ORDER BY history_id) AS previous_status,
                   LAG(changed_at) OVER (PARTITION BY order_id ORDER BY history_id) AS previous_time,
                   ROW_NUMBER() OVER (PARTITION BY order_id ORDER BY history_id) AS rn
            FROM order_status_history
        ) h
        WHERE (rn = 1 AND old_status IS NOT NULL)
           OR (rn > 1 AND (old_status IS NULL OR old_status <> previous_status OR changed_at < previous_time))
    )
    THEN 'PASS'
    ELSE (SELECT 'Order history is discontinuous or out of time order.' UNION ALL SELECT 'abort')
END AS chk_order_history_continuity;

SELECT CASE
    WHEN EXISTS (SELECT 1 FROM stores WHERE store_type = 'WAREHOUSE' AND status = 'ACTIVE')
     AND NOT EXISTS (SELECT 1 FROM stores WHERE store_type = 'WAREHOUSE' AND (pickup_enabled <> 0 OR delivery_enabled <> 1))
    THEN 'PASS'
    ELSE (SELECT 'Active central warehouse missing or warehouse pickup/delivery flags violate constraints.' UNION ALL SELECT 'abort')
END AS chk_warehouse_exists_and_flags;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM staff_store_assignments a JOIN users u ON u.user_id = a.user_id JOIN roles r ON r.role_id = u.role_id
                     JOIN stores s ON s.store_id = a.store_id
                     WHERE (r.name LIKE 'WAREHOUSE\_%' AND s.store_type <> 'WAREHOUSE') OR (r.name LIKE 'STORE\_%' AND s.store_type <> 'RETAIL_STORE'))
     AND NOT EXISTS (SELECT 1 FROM users u JOIN roles r ON r.role_id = u.role_id JOIN staff_store_assignments a ON a.user_id = u.user_id
                     WHERE r.name IN ('CS_AGENT', 'ADMIN', 'CUSTOMER'))
     AND NOT EXISTS (SELECT 1 FROM stores WHERE store_type = 'RETAIL_STORE' AND delivery_enabled <> 0)
    THEN 'PASS'
    ELSE (SELECT 'Role/store_type mismatch, a chain-wide role has a store, or a retail store offers home delivery.' UNION ALL SELECT 'abort')
END AS chk_role_store_type;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM store_products sp
                     WHERE EXISTS (SELECT 1 FROM store_product_batches b WHERE b.store_product_id = sp.store_product_id)
                       AND sp.quantity <> (SELECT COALESCE(SUM(b.qty), 0) FROM store_product_batches b
                                           WHERE b.store_product_id = sp.store_product_id AND b.batch_condition = 'SEALED'))
    THEN 'PASS'
    ELSE (SELECT 'store_products.quantity differs from the SUM of SEALED lots.' UNION ALL SELECT 'abort')
END AS chk_fefo_lots_match_quantity;

SELECT 'PASS' AS validation_status,
       'Constraints, ownership, stock ledgers and legal state histories checked' AS message;
