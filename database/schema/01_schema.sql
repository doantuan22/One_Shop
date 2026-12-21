/* =============================================================================
   OneShop V3 - canonical fresh-install schema (MySQL 8)

   Usage:
     mysql -h <host> -P <port> -u <user> <database> < database/schema/01_schema.sql
     (or run via scripts/db/Initialize-OneShopDatabase.ps1 / initialize-database.sh)

   This script runs against an already-selected empty database; it does NOT
   create or drop the database itself. All tables use InnoDB, utf8mb4, and
   utf8mb4_0900_ai_ci.
   ========================================================================== */
SET NAMES utf8mb4;

/* Operational retry journal; no image bytes and no automatic external cleanup worker. */
CREATE TABLE IF NOT EXISTS image_cleanup_tasks (
    task_id    CHAR(36)     NOT NULL,
    public_id  VARCHAR(255) NOT NULL,
    attempts   INT          NOT NULL DEFAULT 0,
    last_error VARCHAR(500) NULL,
    created_at DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_image_cleanup_tasks PRIMARY KEY (task_id),
    CONSTRAINT CK_image_cleanup_attempts CHECK (attempts >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   1. roles  - CUSTOMER / ADMIN / WAREHOUSE_MANAGER / WAREHOUSE_STAFF / STORE_MANAGER / STORE_STAFF / CS_AGENT
   (CS_AGENT works chain-wide; the old STAFF role migrated to STORE_STAFF.)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS roles (
    role_id     BIGINT       NOT NULL AUTO_INCREMENT,
    name        VARCHAR(30)  NOT NULL,
    description VARCHAR(200) NULL,
    CONSTRAINT PK_roles PRIMARY KEY (role_id),
    CONSTRAINT UQ_roles_name UNIQUE (name),
    CONSTRAINT CK_roles_name CHECK (name IN (
        'CUSTOMER', 'ADMIN', 'WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF',
        'STORE_MANAGER', 'STORE_STAFF', 'CS_AGENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   2. users
   ========================================================================== */
CREATE TABLE IF NOT EXISTS users (
    user_id       BIGINT       NOT NULL AUTO_INCREMENT,
    role_id       BIGINT       NOT NULL,
    email         VARCHAR(255) NOT NULL,
    user_name     VARCHAR(50)  NULL,
    password_hash VARCHAR(255) NOT NULL,
    full_name     VARCHAR(150) NOT NULL,
    phone         VARCHAR(20)  NULL,
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    token_version INT          NOT NULL DEFAULT 0,
    created_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_users PRIMARY KEY (user_id),
    CONSTRAINT UQ_users_email UNIQUE (email),
    UNIQUE INDEX UX_users_user_name (user_name),
    CONSTRAINT FK_users_role FOREIGN KEY (role_id) REFERENCES roles (role_id),
    CONSTRAINT CK_users_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   3. customer_addresses
   ========================================================================== */
CREATE TABLE IF NOT EXISTS customer_addresses (
    address_id     BIGINT       NOT NULL AUTO_INCREMENT,
    user_id        BIGINT       NOT NULL,
    receiver_name  VARCHAR(150) NOT NULL,
    receiver_phone VARCHAR(20)  NOT NULL,
    address_line   VARCHAR(500) NOT NULL,
    province_code VARCHAR(2),
    district_code VARCHAR(3),
    ward_code VARCHAR(5),
    is_default     TINYINT(1)   NOT NULL DEFAULT 0,
    created_at     DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_customer_addresses PRIMARY KEY (address_id),
    CONSTRAINT FK_customer_addresses_user FOREIGN KEY (user_id) REFERENCES users (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   4. stores  - Chi nhanh phan phoi & Fulfillment
   ========================================================================== */
CREATE TABLE IF NOT EXISTS stores (
    store_id         BIGINT       NOT NULL AUTO_INCREMENT,
    code             VARCHAR(30)  NOT NULL,
    name             VARCHAR(150) NOT NULL,
    address          VARCHAR(500) NOT NULL,
    province_city    VARCHAR(100) NOT NULL,
    area             VARCHAR(100) NOT NULL,
    phone            VARCHAR(20)  NULL,
    opening_hours    VARCHAR(200) NULL,
    store_type       VARCHAR(20)  NOT NULL DEFAULT 'RETAIL_STORE',
    shipping_region  VARCHAR(30)  NULL,
    delivery_enabled TINYINT(1)   NOT NULL DEFAULT 1,
    express_delivery_enabled BOOLEAN NOT NULL DEFAULT 0,
    pickup_enabled   TINYINT(1)   NOT NULL DEFAULT 1,
    status           VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_stores PRIMARY KEY (store_id),
    CONSTRAINT UQ_stores_code UNIQUE (code),
    CONSTRAINT CK_stores_store_type CHECK (store_type IN ('WAREHOUSE', 'RETAIL_STORE')),
    CONSTRAINT CK_stores_warehouse_flags CHECK (store_type <> 'WAREHOUSE' OR (pickup_enabled = 0 AND delivery_enabled = 1)),
    CONSTRAINT CK_stores_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   5. staff_store_assignments  - Phan cong nhan vien -> chi nhanh
   ========================================================================== */
/* A Staff works at exactly one Store: at most one ACTIVE assignment per user (INACTIVE = suspended, any number). */
CREATE TABLE IF NOT EXISTS staff_store_assignments (
    assignment_id  BIGINT      NOT NULL AUTO_INCREMENT,
    user_id        BIGINT      NOT NULL,
    store_id       BIGINT      NOT NULL,
    status         VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    assigned_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    active_user_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'ACTIVE' THEN user_id ELSE NULL END) VIRTUAL,
    CONSTRAINT PK_staff_store_assignments PRIMARY KEY (assignment_id),
    CONSTRAINT UQ_ssa_user_store UNIQUE (user_id, store_id),
    UNIQUE INDEX UX_ssa_one_active_store_per_user (active_user_id),
    CONSTRAINT FK_ssa_user  FOREIGN KEY (user_id)  REFERENCES users (user_id),
    CONSTRAINT FK_ssa_store FOREIGN KEY (store_id) REFERENCES stores (store_id),
    CONSTRAINT CK_ssa_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   6. categories
   ========================================================================== */
CREATE TABLE IF NOT EXISTS categories (
    category_id     BIGINT       NOT NULL AUTO_INCREMENT,
    name            VARCHAR(150) NOT NULL,
    description     VARCHAR(500) NULL,
    image_url       VARCHAR(500) NULL,
    image_public_id VARCHAR(255) NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    CONSTRAINT PK_categories PRIMARY KEY (category_id),
    CONSTRAINT UQ_categories_name UNIQUE (name),
    CONSTRAINT CK_categories_status CHECK (status IN ('ACTIVE', 'HIDDEN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   7. brands
   ========================================================================== */
CREATE TABLE IF NOT EXISTS brands (
    brand_id       BIGINT       NOT NULL AUTO_INCREMENT,
    name           VARCHAR(150) NOT NULL,
    description    VARCHAR(500) NULL,
    logo_url       VARCHAR(500) NULL,
    logo_public_id VARCHAR(255) NULL,
    status         VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    CONSTRAINT PK_brands PRIMARY KEY (brand_id),
    CONSTRAINT UQ_brands_name UNIQUE (name),
    CONSTRAINT CK_brands_status CHECK (status IN ('ACTIVE', 'HIDDEN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ----------------------------------------------------------------------------
   Product lines. products = one sellable SKU (stock, cart, orders and reviews all
   reference it). A product line groups the SKUs that differ only by options such
   as volume, colour or type; a product without a line is sold on its own.
   -------------------------------------------------------------------------- */
CREATE TABLE IF NOT EXISTS product_groups (
    group_id    BIGINT       NOT NULL AUTO_INCREMENT,
    category_id BIGINT       NOT NULL,
    brand_id    BIGINT       NOT NULL,
    name        VARCHAR(255) NOT NULL,
    description LONGTEXT     NULL,
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_product_groups PRIMARY KEY (group_id),
    CONSTRAINT UQ_product_groups_name UNIQUE (name),
    CONSTRAINT FK_product_groups_category FOREIGN KEY (category_id) REFERENCES categories (category_id),
    CONSTRAINT FK_product_groups_brand    FOREIGN KEY (brand_id)    REFERENCES brands (brand_id),
    CONSTRAINT CK_product_groups_name CHECK (CHAR_LENGTH(TRIM(name)) > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS product_options (
    option_id    BIGINT      NOT NULL AUTO_INCREMENT,
    group_id     BIGINT      NOT NULL,
    name         VARCHAR(50) COLLATE utf8mb4_0900_as_ci NOT NULL,
    display_type VARCHAR(20) NOT NULL DEFAULT 'TEXT',
    sort_order   INT         NOT NULL DEFAULT 0,
    CONSTRAINT PK_product_options PRIMARY KEY (option_id),
    CONSTRAINT UQ_product_options_group_name UNIQUE (group_id, name),
    CONSTRAINT FK_product_options_group FOREIGN KEY (group_id) REFERENCES product_groups (group_id),
    CONSTRAINT CK_product_options_name CHECK (CHAR_LENGTH(TRIM(name)) > 0),
    CONSTRAINT CK_product_options_display CHECK (display_type IN ('TEXT', 'COLOR', 'IMAGE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS product_option_values (
    value_id   BIGINT      NOT NULL AUTO_INCREMENT,
    option_id  BIGINT      NOT NULL,
    label      VARCHAR(80) COLLATE utf8mb4_0900_as_ci NOT NULL,
    color_hex  CHAR(7)     NULL,
    sort_order INT         NOT NULL DEFAULT 0,
    CONSTRAINT PK_product_option_values PRIMARY KEY (value_id),
    CONSTRAINT UQ_product_option_values_label UNIQUE (option_id, label),
    CONSTRAINT UQ_product_option_values_pair UNIQUE (option_id, value_id),
    CONSTRAINT FK_product_option_values_option FOREIGN KEY (option_id) REFERENCES product_options (option_id),
    CONSTRAINT CK_product_option_values_label CHECK (CHAR_LENGTH(TRIM(label)) > 0),
    CONSTRAINT CK_product_option_values_color CHECK (color_hex IS NULL OR REGEXP_LIKE(color_hex, '^#[0-9A-Fa-f]{6}$'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   8. products  - SKU ban duoc, gia ban online thong nhat toan chuoi (V3-DEC-02)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS products (
    product_id     BIGINT        NOT NULL AUTO_INCREMENT,
    category_id    BIGINT        NOT NULL,
    brand_id       BIGINT        NOT NULL,
    sku            VARCHAR(50)   NOT NULL,
    name           VARCHAR(255)  NOT NULL,
    description    LONGTEXT      NULL,
    price          DECIMAL(18,2) NOT NULL DEFAULT 0,
    original_price DECIMAL(18,2) NULL,
    status         VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    group_id       BIGINT        NULL,      -- product line, NULL = standalone product
    variant_key    VARCHAR(100)  NULL,      -- value ids ordered by option id, joined with '-'
    variant_label  VARCHAR(255)  NULL,      -- option values in display order, e.g. "Rosy Lips / 4.8g"
    created_at     DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at     DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_products PRIMARY KEY (product_id),
    CONSTRAINT UQ_products_sku UNIQUE (sku),
    CONSTRAINT FK_products_category FOREIGN KEY (category_id) REFERENCES categories (category_id),
    CONSTRAINT FK_products_brand    FOREIGN KEY (brand_id)    REFERENCES brands (brand_id),
    CONSTRAINT CK_products_status CHECK (status IN ('ACTIVE', 'INACTIVE', 'HIDDEN')),
    CONSTRAINT CK_products_price CHECK (price >= 0),
    CONSTRAINT CK_products_original_price CHECK (original_price IS NULL OR original_price >= price),
    CONSTRAINT UQ_products_group_variant UNIQUE (group_id, variant_key),
    CONSTRAINT FK_products_group FOREIGN KEY (group_id) REFERENCES product_groups (group_id),
    CONSTRAINT CK_products_variant CHECK ((group_id IS NULL AND variant_key IS NULL AND variant_label IS NULL)
        OR (group_id IS NOT NULL AND variant_key IS NOT NULL AND variant_label IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS product_variant_values (
    variant_value_id BIGINT NOT NULL AUTO_INCREMENT,
    product_id       BIGINT NOT NULL,
    option_id        BIGINT NOT NULL,
    value_id         BIGINT NOT NULL,
    CONSTRAINT PK_product_variant_values PRIMARY KEY (variant_value_id),
    CONSTRAINT UQ_product_variant_values_option UNIQUE (product_id, option_id),
    CONSTRAINT FK_product_variant_values_product FOREIGN KEY (product_id) REFERENCES products (product_id),
    CONSTRAINT FK_product_variant_values_value FOREIGN KEY (option_id, value_id)
        REFERENCES product_option_values (option_id, value_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   9. product_images
   ========================================================================== */
CREATE TABLE IF NOT EXISTS product_images (
    image_id           BIGINT       NOT NULL AUTO_INCREMENT,
    product_id         BIGINT       NOT NULL,
    image_url          VARCHAR(500) NOT NULL,
    public_id          VARCHAR(255) NOT NULL,
    is_primary         TINYINT(1)   NOT NULL DEFAULT 0,
    sort_order         INT          NOT NULL DEFAULT 0,
    created_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    primary_product_id BIGINT GENERATED ALWAYS AS (CASE WHEN is_primary = 1 THEN product_id ELSE NULL END) VIRTUAL,
    CONSTRAINT PK_product_images PRIMARY KEY (image_id),
    UNIQUE INDEX UX_product_images_one_primary (primary_product_id),
    CONSTRAINT FK_product_images_product FOREIGN KEY (product_id) REFERENCES products (product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   10. store_products  - Ton kho vat ly tai tung chi nhanh (V3-DEC-03)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS store_products (
    store_product_id  BIGINT        NOT NULL AUTO_INCREMENT,
    store_id          BIGINT        NOT NULL,
    product_id        BIGINT        NOT NULL,
    price             DECIMAL(18,2) NULL     DEFAULT 0, -- V2 legacy compatibility
    quantity          INT           NOT NULL DEFAULT 0,
    reserved_quantity INT           NOT NULL DEFAULT 0,
    min_stock         INT           NOT NULL DEFAULT 5,
    max_stock         INT           NULL,
    status            VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    updated_at        DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_store_products PRIMARY KEY (store_product_id),
    CONSTRAINT UQ_store_products_store_product UNIQUE (store_id, product_id),
    CONSTRAINT FK_store_products_store   FOREIGN KEY (store_id)   REFERENCES stores (store_id),
    CONSTRAINT FK_store_products_product FOREIGN KEY (product_id) REFERENCES products (product_id),
    CONSTRAINT CK_store_products_quantity CHECK (quantity >= 0),
    CONSTRAINT CK_store_products_reserved CHECK (reserved_quantity >= 0 AND reserved_quantity <= quantity),
    CONSTRAINT CK_store_products_min_stock CHECK (min_stock >= 0),
    CONSTRAINT CK_store_products_max_stock CHECK (max_stock IS NULL OR max_stock >= min_stock),
    CONSTRAINT CK_store_products_status   CHECK (status IN ('ACTIVE', 'INACTIVE')),
    INDEX IX_store_products_store_status_qty (store_id, status, quantity),
    INDEX IX_store_products_product_status (product_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   11. carts  - Gio hang moi User (1 User -- 1 Cart)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS carts (
    cart_id    BIGINT      NOT NULL AUTO_INCREMENT,
    user_id    BIGINT      NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_carts PRIMARY KEY (cart_id),
    CONSTRAINT UQ_carts_user UNIQUE (user_id),
    CONSTRAINT FK_carts_user FOREIGN KEY (user_id) REFERENCES users (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   12. cart_items  - Gio hang thong nhat tham chieu product_id (V3-DEC-04)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS cart_items (
    cart_item_id     BIGINT      NOT NULL AUTO_INCREMENT,
    cart_id          BIGINT      NOT NULL,
    product_id       BIGINT      NOT NULL,
    store_product_id BIGINT      NULL,      -- V2 legacy compatibility
    quantity         INT         NOT NULL,
    created_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_cart_items PRIMARY KEY (cart_item_id),
    CONSTRAINT UQ_cart_items_cart_product UNIQUE (cart_id, product_id),
    CONSTRAINT FK_cart_items_cart          FOREIGN KEY (cart_id)          REFERENCES carts (cart_id),
    CONSTRAINT FK_cart_items_product       FOREIGN KEY (product_id)       REFERENCES products (product_id),
    CONSTRAINT FK_cart_items_store_product FOREIGN KEY (store_product_id) REFERENCES store_products (store_product_id),
    CONSTRAINT CK_cart_items_quantity CHECK (quantity > 0),
    INDEX IX_cart_items_product (product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   13. checkout_sessions  - Phien checkout
   ========================================================================== */
CREATE TABLE IF NOT EXISTS checkout_sessions (
    checkout_id  BIGINT        NOT NULL AUTO_INCREMENT,
    user_id      BIGINT        NOT NULL,
    total_amount DECIMAL(18,2) NOT NULL,
    status       VARCHAR(20)   NOT NULL DEFAULT 'CREATED',
    created_at   DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_checkout_sessions PRIMARY KEY (checkout_id),
    CONSTRAINT FK_checkout_sessions_user FOREIGN KEY (user_id) REFERENCES users (user_id),
    CONSTRAINT CK_checkout_sessions_total  CHECK (total_amount >= 0),
    CONSTRAINT CK_checkout_sessions_status CHECK (status IN ('CREATED', 'PARTIAL', 'COMPLETED', 'CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS idempotency_keys (
    checkout_id BIGINT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE (user_id, request_key),
    FOREIGN KEY (user_id) REFERENCES users(user_id),
    FOREIGN KEY (checkout_id) REFERENCES checkout_sessions(checkout_id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS shipping_regions (
    region_code VARCHAR(20) PRIMARY KEY,
    fee DECIMAL(18,2) NOT NULL CHECK (fee >= 0),
    free_shipping_threshold DECIMAL(18,2) NOT NULL CHECK (free_shipping_threshold >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   14. orders  - Don hang trung tam OneShop (store_id nullable trong V3)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS orders (
    order_id         BIGINT        NOT NULL AUTO_INCREMENT,
    checkout_id      BIGINT        NOT NULL,
    user_id          BIGINT        NOT NULL,
    store_id         BIGINT        NULL,      -- V2 legacy / StorePickup store / null voi online multi-store
    fulfillment_type VARCHAR(20)   NOT NULL,
    delivery_mode    VARCHAR(20)   NOT NULL DEFAULT 'STANDARD',
    payment_method   VARCHAR(20)   NOT NULL,
    payment_status   VARCHAR(20)   NOT NULL DEFAULT 'UNPAID',
    order_status     VARCHAR(30)   NOT NULL,
    receiver_name    VARCHAR(150)  NOT NULL,
    receiver_phone   VARCHAR(20)   NOT NULL,
    shipping_address VARCHAR(500)  NULL,      -- DELIVERY
    province_code VARCHAR(2),
    district_code VARCHAR(3),
    ward_code VARCHAR(5),
    free_shipping_threshold DECIMAL(18,2),
    pickup_code      VARCHAR(20)   NULL,      -- STORE_PICKUP
    ready_at         DATETIME(6)   NULL,      -- STORE_PICKUP
    picked_up_at     DATETIME(6)   NULL,      -- STORE_PICKUP
    total_amount     DECIMAL(18,2) NOT NULL,
    goods_subtotal   DECIMAL(18,2) NOT NULL,                   -- SUM(order_items.subtotal); total_amount = goods_subtotal - discount_amount + shipping_fee
    shipping_fee     DECIMAL(18,2) NOT NULL DEFAULT 0,
    discount_amount  DECIMAL(18,2) NOT NULL DEFAULT 0,  -- promotion: taken off the goods, never the shipping fee
    promotion_code   VARCHAR(50)   NULL,      -- snapshot of the code used; total_amount = goods - discount_amount + shipping_fee
    created_at       DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_orders PRIMARY KEY (order_id),
    CONSTRAINT FK_orders_checkout FOREIGN KEY (checkout_id) REFERENCES checkout_sessions (checkout_id),
    CONSTRAINT FK_orders_user     FOREIGN KEY (user_id)     REFERENCES users (user_id),
    CONSTRAINT FK_orders_store    FOREIGN KEY (store_id)    REFERENCES stores (store_id),
    CONSTRAINT CK_orders_fulfillment_type CHECK (fulfillment_type IN ('DELIVERY', 'STORE_PICKUP')),
    CONSTRAINT CK_orders_delivery_mode    CHECK (delivery_mode IN ('STANDARD', 'EXPRESS_2H')),
    CONSTRAINT CK_orders_payment_method   CHECK (payment_method IN ('ONLINE', 'COD', 'PAY_AT_STORE')),
    CONSTRAINT CK_orders_payment_status   CHECK (payment_status IN ('UNPAID', 'PAID', 'FAILED', 'REFUNDED')),
    CONSTRAINT CK_orders_order_status CHECK (order_status IN (
        'PENDING_PAYMENT', 'CONFIRMED', 'PROCESSING', 'SHIPPING',
        'PARTIALLY_COMPLETED', 'COMPLETED', 'CANCELLED', 'NEEDS_ATTENTION')),
    CONSTRAINT CK_orders_total        CHECK (total_amount >= 0),
    CONSTRAINT CK_orders_goods_subtotal CHECK (goods_subtotal >= 0),
    CONSTRAINT CK_orders_shipping_fee CHECK (shipping_fee >= 0),
    CONSTRAINT CK_orders_discount CHECK (discount_amount >= 0 AND discount_amount <= goods_subtotal),
    CONSTRAINT CK_orders_total_math CHECK (total_amount = goods_subtotal - discount_amount + shipping_fee),
    CONSTRAINT CK_orders_delivery_address CHECK (fulfillment_type <> 'DELIVERY' OR shipping_address IS NOT NULL),
    INDEX IX_orders_user_created (user_id, created_at),
    INDEX IX_orders_store_status_created (store_id, order_status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS stock_reservations (
    reservation_id   BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id         BIGINT      NOT NULL,
    store_product_id BIGINT      NOT NULL,
    quantity         INT         NOT NULL,
    status           VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at       DATETIME(6) NOT NULL,
    created_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT UQ_reservation_line UNIQUE (order_id, store_product_id),
    CONSTRAINT FK_reservation_order FOREIGN KEY (order_id) REFERENCES orders (order_id),
    CONSTRAINT FK_reservation_stock FOREIGN KEY (store_product_id) REFERENCES store_products (store_product_id),
    CONSTRAINT CK_reservation_quantity CHECK (quantity > 0),
    CONSTRAINT CK_reservation_status CHECK (status IN ('ACTIVE','CONSUMED','RELEASED','EXPIRED')),
    CONSTRAINT CK_reservation_expiry CHECK (expires_at > created_at),
    INDEX IX_reservation_stock (store_product_id, status),
    INDEX IX_reservation_expiry (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   15. order_fulfillments  - Kien hang dieu phoi theo chi nhanh (V3 NEW / P0)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_fulfillments (
    fulfillment_id   BIGINT       NOT NULL AUTO_INCREMENT,
    order_id         BIGINT       NOT NULL,
    store_id         BIGINT       NOT NULL,
    fulfillment_type VARCHAR(20)  NOT NULL DEFAULT 'DELIVERY',
    delivery_mode    VARCHAR(20)  NOT NULL DEFAULT 'STANDARD',
    status           VARCHAR(30)  NOT NULL DEFAULT 'CONFIRMED',
    tracking_code    VARCHAR(50)  NULL,
    pickup_code      VARCHAR(20)  NULL,
    assigned_at      DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    prepared_at      DATETIME(6)  NULL,
    packed_at        DATETIME(6)  NULL,
    ready_at         DATETIME(6)  NULL,
    picked_up_at     DATETIME(6)  NULL,
    shipped_at       DATETIME(6)  NULL,
    completed_at     DATETIME(6)  NULL,
    cancelled_at     DATETIME(6)  NULL,
    cancel_reason    VARCHAR(500) NULL,
    note             VARCHAR(500) NULL,
    delivery_attempts     INT     NOT NULL DEFAULT 0,
    max_delivery_attempts INT     NOT NULL DEFAULT 3,
    created_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_order_fulfillments PRIMARY KEY (fulfillment_id),
    CONSTRAINT UQ_order_fulfillments_order_store UNIQUE (order_id, store_id),
    CONSTRAINT FK_order_fulfillments_order FOREIGN KEY (order_id) REFERENCES orders (order_id),
    CONSTRAINT FK_order_fulfillments_store FOREIGN KEY (store_id) REFERENCES stores (store_id),
    CONSTRAINT CK_order_fulfillments_type CHECK (fulfillment_type IN ('DELIVERY', 'STORE_PICKUP')),
    CONSTRAINT CK_order_fulfillments_delivery_mode CHECK (delivery_mode IN ('STANDARD', 'EXPRESS_2H')),
    CONSTRAINT CK_order_fulfillments_status CHECK (status IN (
        'CONFIRMED', 'PREPARING', 'PACKED', 'SHIPPING',
        'READY_FOR_PICKUP', 'COMPLETED', 'CANCELLED', 'FAILED', 'RETURNING')),
    CONSTRAINT CK_order_fulfillments_delivery_attempts CHECK (
        delivery_attempts >= 0 AND max_delivery_attempts >= 1 AND delivery_attempts <= max_delivery_attempts),
    INDEX IX_order_fulfillments_store_status (store_id, status, created_at),
    INDEX IX_order_fulfillments_order_status (order_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   16. order_fulfillment_status_history  - Audit transition cua tung kien hang (V3 NEW)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_fulfillment_status_history (
    history_id         BIGINT       NOT NULL AUTO_INCREMENT,
    fulfillment_id     BIGINT       NOT NULL,
    old_status         VARCHAR(30)  NULL,
    new_status         VARCHAR(30)  NOT NULL,
    changed_by_user_id BIGINT       NULL,
    note               VARCHAR(500) NULL,
    changed_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_order_fulfillment_status_history PRIMARY KEY (history_id),
    CONSTRAINT FK_ofsh_fulfillment FOREIGN KEY (fulfillment_id)     REFERENCES order_fulfillments (fulfillment_id),
    CONSTRAINT FK_ofsh_user        FOREIGN KEY (changed_by_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_ofsh_old CHECK (old_status IS NULL OR old_status IN (
        'CONFIRMED', 'PREPARING', 'PACKED', 'SHIPPING',
        'READY_FOR_PICKUP', 'COMPLETED', 'CANCELLED', 'FAILED', 'RETURNING')),
    CONSTRAINT CK_ofsh_new CHECK (new_status IN (
        'CONFIRMED', 'PREPARING', 'PACKED', 'SHIPPING',
        'READY_FOR_PICKUP', 'COMPLETED', 'CANCELLED', 'FAILED', 'RETURNING')),
    INDEX IX_ofsh_fulfillment_changed (fulfillment_id, changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   17. order_items  - Chi tiet dong hang gan fulfillment_id va store_product_id (V3)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_items (
    order_item_id    BIGINT        NOT NULL AUTO_INCREMENT,
    order_id         BIGINT        NOT NULL,
    fulfillment_id   BIGINT        NOT NULL,
    store_product_id BIGINT        NOT NULL,
    product_name     VARCHAR(255)  NOT NULL,
    unit_price       DECIMAL(18,2) NOT NULL,
    quantity         INT           NOT NULL,
    subtotal         DECIMAL(18,2) NOT NULL,
    discount_amount  DECIMAL(18,2) NOT NULL DEFAULT 0,  -- this line's share of the Order discount; what it is worth = subtotal - discount_amount
    CONSTRAINT PK_order_items PRIMARY KEY (order_item_id),
    CONSTRAINT FK_order_items_order         FOREIGN KEY (order_id)         REFERENCES orders (order_id),
    CONSTRAINT FK_order_items_fulfillment   FOREIGN KEY (fulfillment_id)   REFERENCES order_fulfillments (fulfillment_id),
    CONSTRAINT FK_order_items_store_product FOREIGN KEY (store_product_id) REFERENCES store_products (store_product_id),
    CONSTRAINT CK_order_items_quantity   CHECK (quantity > 0),
    CONSTRAINT CK_order_items_unit_price CHECK (unit_price >= 0),
    CONSTRAINT CK_order_items_subtotal   CHECK (subtotal = unit_price * quantity),
    CONSTRAINT CK_order_items_discount   CHECK (discount_amount >= 0 AND discount_amount <= subtotal),
    INDEX IX_order_items_fulfillment (fulfillment_id),
    INDEX IX_order_items_store_product (store_product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   18. payments  - Thanh toan gan Order + ho tro simulated refund (V3)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS payments (
    payment_id          BIGINT        NOT NULL AUTO_INCREMENT,
    order_id            BIGINT        NOT NULL,
    method              VARCHAR(20)   NOT NULL,
    amount              DECIMAL(18,2) NOT NULL,
    status              VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    transaction_code    VARCHAR(100)  NULL,
    paid_at             DATETIME(6)   NULL,
    refund_status       VARCHAR(30)   NOT NULL DEFAULT 'NONE',
    refund_amount       DECIMAL(18,2) NULL,
    refund_requested_at DATETIME(6)   NULL,
    refunded_at         DATETIME(6)   NULL,
    refund_reason       VARCHAR(500)  NULL,
    committed_refund_total DECIMAL(18,2) NOT NULL DEFAULT 0, -- committed payment_refunds total (excludes unmatched excess transfers)
    collected_by_user_id BIGINT       NULL,   -- staff who collected COD / PAY_AT_STORE
    created_at          DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    /* payment gateway (V009): NULL for COD / PAY_AT_STORE; MOCK = simulated; PAYOS = real payOS hosted checkout */
    provider             VARCHAR(20)  NULL,
    provider_order_code  BIGINT       NULL,   -- backend-generated, unique within each provider
    provider_link_id     VARCHAR(64)  NULL,   -- payOS paymentLinkId
    checkout_url         VARCHAR(500) NULL,
    provider_status      VARCHAR(20)  NULL,   -- last payOS evidence: PENDING/PROCESSING/PAID/UNDERPAID/CANCELLED/EXPIRED/FAILED
    provider_amount_paid BIGINT       NULL,   -- VND actually received per payOS
    provider_reference   VARCHAR(100) NULL,   -- bank transaction reference
    provider_paid_at     DATETIME(6)  NULL,   -- when the BANK recorded the payment (not when the webhook arrived)
    expires_at           DATETIME(6)  NULL,   -- payment link expiry (= the Order payment deadline)
    last_synced_at       DATETIME(6)  NULL,
    pending_order_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN status = 'PENDING' THEN order_id ELSE NULL END
    ) VIRTUAL,
    CONSTRAINT PK_payments PRIMARY KEY (payment_id),
    UNIQUE INDEX UX_payments_provider_order_code (provider, provider_order_code),
    UNIQUE INDEX UX_payments_provider_link (provider_link_id),
    UNIQUE INDEX UX_payments_one_pending (pending_order_id),
    CONSTRAINT FK_payments_order FOREIGN KEY (order_id) REFERENCES orders (order_id),
    CONSTRAINT FK_payments_collected_by FOREIGN KEY (collected_by_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_payments_method CHECK (method IN ('ONLINE', 'COD', 'PAY_AT_STORE')),
    CONSTRAINT CK_payments_status CHECK (status IN ('PENDING', 'SUCCESS', 'FAILED')),
    CONSTRAINT CK_payments_amount CHECK (amount >= 0),
    CONSTRAINT CK_payments_committed_refund_total CHECK (
        committed_refund_total >= 0 AND committed_refund_total <= amount),
    CONSTRAINT CK_payments_provider_amount CHECK (provider_amount_paid IS NULL OR provider_amount_paid >= 0),
    CONSTRAINT CK_payments_paid_at CHECK (status <> 'SUCCESS' OR paid_at IS NOT NULL),
    CONSTRAINT CK_payments_refund_status CHECK (refund_status IN (
        'NONE', 'PENDING_SIMULATION', 'SIMULATED_REFUNDED', 'SIMULATION_FAILED', 'MANUAL_REQUESTED', 'REFUNDED')),
    CONSTRAINT CK_payments_provider CHECK (provider IS NULL OR provider IN ('MOCK', 'PAYOS', 'MOMO_MOCK', 'VNPAY_MOCK')),
    CONSTRAINT CK_payments_provider_order_code CHECK (provider IS NULL
        OR (provider_order_code IS NOT NULL AND provider_order_code BETWEEN 1 AND 9007199254740991)),
    CONSTRAINT CK_payments_provider_status CHECK (provider_status IS NULL OR provider_status IN (
        'PENDING', 'PROCESSING', 'PAID', 'UNDERPAID', 'CANCELLED', 'EXPIRED', 'FAILED')),
    INDEX IX_payments_collected_by (collected_by_user_id, paid_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* payment_provider_events: durable de-duplication of payOS webhooks (unique provider + event_key) */
CREATE TABLE IF NOT EXISTS payment_provider_events (
    event_id        BIGINT       NOT NULL AUTO_INCREMENT,
    provider        VARCHAR(20)  NOT NULL,
    event_key       VARCHAR(128) NOT NULL,
    payment_id      BIGINT       NULL,
    order_code      BIGINT       NULL,
    payment_link_id VARCHAR(64)  NULL,
    reference       VARCHAR(100) NULL,
    amount          BIGINT       NULL,
    event_code      VARCHAR(10)  NULL,
    transaction_at  DATETIME(6)  NULL,
    outcome         VARCHAR(30)  NOT NULL,
    received_at     DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_payment_provider_events PRIMARY KEY (event_id),
    CONSTRAINT UQ_payment_provider_events_key UNIQUE (provider, event_key),
    CONSTRAINT FK_payment_provider_events_payment FOREIGN KEY (payment_id) REFERENCES payments (payment_id),
    CONSTRAINT CK_payment_provider_events_outcome CHECK (outcome IN (
        'APPLIED', 'TRIGGERED_SYNC', 'UNKNOWN_ORDER', 'REJECTED_MISMATCH')),
    INDEX IX_payment_provider_events_payment (payment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   18a. order_returns / order_return_images / order_return_items  - Tra hang sau khi da nhan hang
   One request per Order, for selected delivered quantities. Approval permits shipment back.
   Only SEALED items restock; refund follows inspection of every line.
   The Order and Fulfillment statuses stay COMPLETED: a return is a layer above them.
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_returns (
    return_id           BIGINT        NOT NULL AUTO_INCREMENT,
    order_id            BIGINT        NOT NULL,
    user_id             BIGINT        NOT NULL,
    reason              VARCHAR(500)  NOT NULL,
    status              VARCHAR(20)   NOT NULL DEFAULT 'REQUESTED',
    reason_code         VARCHAR(20)   NOT NULL,
    received_at         DATETIME(6)   NOT NULL,      -- latest delivery starts the 7-day window
    inspected_at        DATETIME(6)   NULL,
    refund_amount       DECIMAL(18,2) NOT NULL,      -- sum of line net refunds, including eligible shipping
    refund_bank_name    VARCHAR(100)  NULL,          -- bank account the customer asked the manual refund to be paid to
    refund_account_number VARCHAR(50) NULL,
    refund_account_holder VARCHAR(150) NULL,
    requested_at        DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_by_user_id BIGINT        NULL,
    reviewed_at         DATETIME(6)   NULL,
    review_note         VARCHAR(500)  NULL,
    completed_at        DATETIME(6)   NULL,
    CONSTRAINT PK_order_returns PRIMARY KEY (return_id),
    CONSTRAINT UQ_order_returns_order UNIQUE (order_id),
    CONSTRAINT FK_order_returns_order    FOREIGN KEY (order_id)            REFERENCES orders (order_id),
    CONSTRAINT FK_order_returns_user     FOREIGN KEY (user_id)             REFERENCES users (user_id),
    CONSTRAINT FK_order_returns_reviewer FOREIGN KEY (reviewed_by_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_order_returns_status CHECK (status IN ('REQUESTED', 'APPROVED', 'RECEIVED', 'INSPECTED', 'REFUNDED', 'REJECTED')),
    CONSTRAINT CK_order_returns_reason_code CHECK (reason_code IN ('SHOP_FAULT','WRONG_ITEM','CHANGED_MIND')),
    CONSTRAINT CK_order_returns_inspected CHECK (status NOT IN ('INSPECTED','REFUNDED') OR inspected_at IS NOT NULL),
    CONSTRAINT CK_order_returns_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    CONSTRAINT CK_order_returns_amount CHECK (refund_amount > 0),
    CONSTRAINT CK_order_returns_refund_bank CHECK (
        (refund_bank_name IS NULL AND refund_account_number IS NULL AND refund_account_holder IS NULL)
        OR (refund_bank_name IS NOT NULL AND refund_account_number IS NOT NULL AND refund_account_holder IS NOT NULL
            AND CHAR_LENGTH(TRIM(refund_bank_name)) > 0 AND CHAR_LENGTH(TRIM(refund_account_number)) > 0
            AND CHAR_LENGTH(TRIM(refund_account_holder)) > 0)),
    CONSTRAINT CK_order_returns_review CHECK (
        (status = 'REQUESTED' AND reviewed_by_user_id IS NULL AND reviewed_at IS NULL AND completed_at IS NULL)
        OR (status = 'REJECTED' AND reviewed_by_user_id IS NOT NULL AND reviewed_at IS NOT NULL
            AND review_note IS NOT NULL AND CHAR_LENGTH(TRIM(review_note)) > 0 AND completed_at IS NULL)
        OR (status IN ('APPROVED','RECEIVED','INSPECTED') AND reviewed_by_user_id IS NOT NULL AND reviewed_at IS NOT NULL AND completed_at IS NULL)
        OR (status = 'REFUNDED' AND reviewed_by_user_id IS NOT NULL AND reviewed_at IS NOT NULL AND completed_at IS NOT NULL)),
    INDEX IX_order_returns_status_requested (status, requested_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS order_return_images (
    image_id   BIGINT       NOT NULL AUTO_INCREMENT,
    return_id  BIGINT       NOT NULL,
    image_url  VARCHAR(500) NOT NULL,
    public_id  VARCHAR(255) NOT NULL,
    sort_order INT          NOT NULL DEFAULT 0,
    created_at DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_order_return_images PRIMARY KEY (image_id),
    CONSTRAINT FK_order_return_images_return FOREIGN KEY (return_id) REFERENCES order_returns (return_id),
    INDEX IX_order_return_images_return (return_id, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS order_return_items (
    return_item_id     BIGINT        NOT NULL AUTO_INCREMENT,
    return_id          BIGINT        NOT NULL,
    order_item_id      BIGINT        NOT NULL,
    fulfillment_id     BIGINT        NOT NULL,
    store_id           BIGINT        NOT NULL,      -- the Store that delivered the line: the only Staff scope that may handle it
    store_product_id   BIGINT        NOT NULL,
    product_name       VARCHAR(255)  NOT NULL,
    quantity           INT           NOT NULL,
    unit_price         DECIMAL(18,2) NOT NULL,
    subtotal           DECIMAL(18,2) NOT NULL,
    discount_amount    DECIMAL(18,2) NOT NULL,
    shipping_refund    DECIMAL(18,2) NOT NULL,
    net_refund_amount  DECIMAL(18,2) NOT NULL,
    received_at        DATETIME(6)   NULL,
    received_by_user_id BIGINT       NULL,
    item_condition     VARCHAR(20)   NULL,
    disposition        VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    handled_by_user_id BIGINT        NULL,
    handled_at         DATETIME(6)   NULL,
    handle_note        VARCHAR(500)  NULL,
    CONSTRAINT PK_order_return_items PRIMARY KEY (return_item_id),
    CONSTRAINT UQ_order_return_items_line UNIQUE (return_id, order_item_id),
    CONSTRAINT FK_order_return_items_return        FOREIGN KEY (return_id)          REFERENCES order_returns (return_id),
    CONSTRAINT FK_order_return_items_order_item    FOREIGN KEY (order_item_id)      REFERENCES order_items (order_item_id),
    CONSTRAINT FK_order_return_items_fulfillment   FOREIGN KEY (fulfillment_id)     REFERENCES order_fulfillments (fulfillment_id),
    CONSTRAINT FK_order_return_items_store         FOREIGN KEY (store_id)           REFERENCES stores (store_id),
    CONSTRAINT FK_order_return_items_store_product FOREIGN KEY (store_product_id)   REFERENCES store_products (store_product_id),
    CONSTRAINT FK_order_return_items_handler       FOREIGN KEY (handled_by_user_id) REFERENCES users (user_id),
    CONSTRAINT FK_order_return_items_receiver      FOREIGN KEY (received_by_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_order_return_items_receipt CHECK ((received_at IS NULL) = (received_by_user_id IS NULL)),
    CONSTRAINT CK_order_return_items_amount CHECK (discount_amount BETWEEN 0 AND subtotal AND shipping_refund >= 0
        AND net_refund_amount = subtotal - discount_amount + shipping_refund),
    CONSTRAINT CK_order_return_items_condition CHECK (
        (disposition = 'PENDING' AND item_condition IS NULL) OR
        (received_at IS NOT NULL AND item_condition IS NOT NULL AND
            ((disposition = 'RESTOCKED' AND item_condition = 'SEALED') OR
             (disposition = 'DISPOSED' AND item_condition IN ('SEALED','OPENED','DAMAGED'))))),
    CONSTRAINT CK_order_return_items_quantity CHECK (quantity > 0),
    CONSTRAINT CK_order_return_items_subtotal CHECK (subtotal = unit_price * quantity),
    CONSTRAINT CK_order_return_items_disposition CHECK (disposition IN ('PENDING', 'RESTOCKED', 'DISPOSED')),
    CONSTRAINT CK_order_return_items_handled CHECK (
        (disposition = 'PENDING' AND handled_by_user_id IS NULL AND handled_at IS NULL)
        OR (disposition <> 'PENDING' AND handled_by_user_id IS NOT NULL AND handled_at IS NOT NULL)),
    INDEX IX_order_return_items_store_disposition (store_id, disposition)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   18b. payment_refunds  - Lich su hoan tien MO PHONG theo Order / Fulfillment (OPEN-10.1)
   Ledger of simulated refunds. payments.refund_* keeps the whole-Order refund summary; this table is the history
   (goods of one Fulfillment, the shipping fee, a whole-Order refund, or the goods of a returned Order) with who, why, how much and when.
   ========================================================================== */
CREATE TABLE IF NOT EXISTS payment_refunds (
    refund_id              BIGINT        NOT NULL AUTO_INCREMENT,
    payment_id             BIGINT        NOT NULL,
    order_id               BIGINT        NOT NULL,
    fulfillment_id         BIGINT        NULL,
    return_id              BIGINT        NULL,      -- RETURN: the order_returns row this refund pays for
    component              VARCHAR(20)   NOT NULL,
    amount                 DECIMAL(18,2) NOT NULL,
    status                 VARCHAR(30)   NOT NULL,
    reason                 VARCHAR(500)  NOT NULL,
    requested_by_user_id   BIGINT        NULL,
    requested_at           DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    refunded_at            DATETIME(6)   NULL,
    evidence_reference     VARCHAR(100)  NULL,      -- REAL refund: the bank transaction code of the money given back
    processed_by_user_id   BIGINT        NULL,      -- REAL refund: who confirmed it
    processed_at           DATETIME(6)   NULL,
    processed_note         VARCHAR(500)  NULL,
    refund_bank_name       VARCHAR(100)  NULL,      -- snapshot of the refund account captured on the return form
    refund_account_number  VARCHAR(50)   NULL,
    refund_account_holder  VARCHAR(150)  NULL,
    goods_fulfillment_id   BIGINT GENERATED ALWAYS AS (CASE WHEN component = 'GOODS' THEN fulfillment_id ELSE NULL END) VIRTUAL,
    shipping_order_id      BIGINT GENERATED ALWAYS AS (CASE WHEN component = 'SHIPPING' THEN order_id ELSE NULL END) VIRTUAL,
    whole_order_payment_id BIGINT GENERATED ALWAYS AS (CASE WHEN component = 'WHOLE_ORDER' THEN payment_id ELSE NULL END) VIRTUAL,
    return_refund_id       BIGINT GENERATED ALWAYS AS (CASE WHEN component = 'RETURN' THEN return_id ELSE NULL END) VIRTUAL,
    CONSTRAINT PK_payment_refunds PRIMARY KEY (refund_id),
    /* One goods refund per Fulfillment, one shipping refund per Order, one whole-Order refund per Payment, one return refund per Return: a repeated or
       concurrent request can never refund the same thing twice, whatever the application does. */
    UNIQUE INDEX UX_payment_refunds_goods    (goods_fulfillment_id),
    UNIQUE INDEX UX_payment_refunds_shipping (shipping_order_id),
    UNIQUE INDEX UX_payment_refunds_whole    (whole_order_payment_id),
    UNIQUE INDEX UX_payment_refunds_return   (return_refund_id),
    UNIQUE INDEX UX_payment_refunds_evidence (evidence_reference),
    CONSTRAINT FK_payment_refunds_processed_by FOREIGN KEY (processed_by_user_id) REFERENCES users (user_id),
    CONSTRAINT FK_payment_refunds_payment      FOREIGN KEY (payment_id)           REFERENCES payments (payment_id),
    CONSTRAINT FK_payment_refunds_order        FOREIGN KEY (order_id)             REFERENCES orders (order_id),
    CONSTRAINT FK_payment_refunds_fulfillment  FOREIGN KEY (fulfillment_id)       REFERENCES order_fulfillments (fulfillment_id),
    CONSTRAINT FK_payment_refunds_user         FOREIGN KEY (requested_by_user_id) REFERENCES users (user_id),
    CONSTRAINT FK_payment_refunds_return       FOREIGN KEY (return_id)            REFERENCES order_returns (return_id),
    CONSTRAINT CK_payment_refunds_component CHECK (component IN ('GOODS', 'SHIPPING', 'WHOLE_ORDER', 'RETURN')),
    CONSTRAINT CK_payment_refunds_status CHECK (status IN ('PENDING_SIMULATION', 'SIMULATED_REFUNDED', 'SIMULATION_FAILED', 'MANUAL_REQUESTED', 'REFUNDED')),
    CONSTRAINT CK_payment_refunds_amount CHECK (amount > 0),
    CONSTRAINT CK_payment_refunds_refund_bank CHECK (
        (refund_bank_name IS NULL AND refund_account_number IS NULL AND refund_account_holder IS NULL)
        OR (refund_bank_name IS NOT NULL AND refund_account_number IS NOT NULL AND refund_account_holder IS NOT NULL
            AND CHAR_LENGTH(TRIM(refund_bank_name)) > 0 AND CHAR_LENGTH(TRIM(refund_account_number)) > 0
            AND CHAR_LENGTH(TRIM(refund_account_holder)) > 0)),
    CONSTRAINT CK_payment_refunds_target CHECK (
        (component = 'GOODS' AND fulfillment_id IS NOT NULL AND return_id IS NULL)
        OR (component = 'RETURN' AND fulfillment_id IS NULL AND return_id IS NOT NULL)
        OR (component IN ('SHIPPING', 'WHOLE_ORDER') AND fulfillment_id IS NULL AND return_id IS NULL)),
    CONSTRAINT CK_payment_refunds_refunded_at CHECK (status NOT IN ('SIMULATED_REFUNDED', 'REFUNDED') OR refunded_at IS NOT NULL),
    CONSTRAINT CK_payment_refunds_real_evidence CHECK (status <> 'REFUNDED'
        OR (evidence_reference IS NOT NULL AND processed_by_user_id IS NOT NULL AND processed_at IS NOT NULL)),
    INDEX IX_payment_refunds_order (order_id, requested_at),
    INDEX IX_payment_refunds_payment (payment_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   18c. promotions / promotion_usages  - Ma khuyen mai
   ========================================================================== */
CREATE TABLE IF NOT EXISTS promotions (
    promotion_id        BIGINT        NOT NULL AUTO_INCREMENT,
    code                VARCHAR(50)   NOT NULL,
    name                VARCHAR(150)  NOT NULL,
    description         VARCHAR(500)  NULL,
    discount_type       VARCHAR(20)   NOT NULL,
    discount_value      DECIMAL(18,2) NOT NULL,   -- PERCENT: 1..100; FIXED: VND
    max_discount_amount DECIMAL(18,2) NULL,       -- PERCENT only: cap of the discount
    min_order_amount    DECIMAL(18,2) NOT NULL DEFAULT 0,  -- goods value needed
    usage_limit         INT           NOT NULL,   -- total uses
    used_count          INT           NOT NULL DEFAULT 0,
    per_user_limit      INT           NOT NULL DEFAULT 1,
    start_at            DATETIME(6)   NULL,
    end_at              DATETIME(6)   NULL,
    status              VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    created_at          DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_promotions PRIMARY KEY (promotion_id),
    CONSTRAINT UQ_promotions_code UNIQUE (code),
    CONSTRAINT CK_promotions_type CHECK (discount_type IN ('PERCENT', 'FIXED')),
    CONSTRAINT CK_promotions_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    CONSTRAINT CK_promotions_value CHECK (discount_value > 0 AND (discount_type <> 'PERCENT' OR discount_value <= 100)),
    CONSTRAINT CK_promotions_cap CHECK (max_discount_amount IS NULL OR (discount_type = 'PERCENT' AND max_discount_amount > 0)),
    CONSTRAINT CK_promotions_min_order CHECK (min_order_amount >= 0),
    CONSTRAINT CK_promotions_limits CHECK (usage_limit >= 1 AND per_user_limit >= 1 AND used_count >= 0 AND used_count <= usage_limit),
    CONSTRAINT CK_promotions_dates CHECK (start_at IS NULL OR end_at IS NULL OR end_at > start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS promotion_usages (
    usage_id        BIGINT        NOT NULL AUTO_INCREMENT,
    promotion_id    BIGINT        NOT NULL,
    user_id         BIGINT        NOT NULL,
    checkout_id     BIGINT        NOT NULL,
    discount_amount DECIMAL(18,2) NOT NULL,
    status          VARCHAR(20)   NOT NULL DEFAULT 'USED',
    used_at         DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    released_at     DATETIME(6)   NULL,
    CONSTRAINT PK_promotion_usages PRIMARY KEY (usage_id),
    CONSTRAINT UQ_promotion_usages_checkout UNIQUE (checkout_id),
    CONSTRAINT FK_promotion_usages_promotion FOREIGN KEY (promotion_id) REFERENCES promotions (promotion_id),
    CONSTRAINT FK_promotion_usages_user      FOREIGN KEY (user_id)      REFERENCES users (user_id),
    CONSTRAINT FK_promotion_usages_checkout  FOREIGN KEY (checkout_id)  REFERENCES checkout_sessions (checkout_id),
    CONSTRAINT CK_promotion_usages_status CHECK (status IN ('USED', 'RELEASED')),
    CONSTRAINT CK_promotion_usages_amount CHECK (discount_amount >= 0),
    CONSTRAINT CK_promotion_usages_released CHECK ((status = 'USED' AND released_at IS NULL) OR (status = 'RELEASED' AND released_at IS NOT NULL)),
    INDEX IX_promotion_usages_user (promotion_id, user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   18d. P2 (D2): store_product_batches  - Lo hang & han su dung theo StoreProduct (FEFO)
   Placed before inventory_movements so inventory_movements.batch_id can reference it.
   ========================================================================== */
CREATE TABLE IF NOT EXISTS store_product_batches (
    batch_id         BIGINT      NOT NULL AUTO_INCREMENT,
    store_product_id BIGINT      NOT NULL,
    lot_no           VARCHAR(80) NOT NULL,
    expiry_date      DATE        NOT NULL,
    qty              INT         NOT NULL DEFAULT 0,
    batch_condition  VARCHAR(20) NOT NULL DEFAULT 'SEALED',
    created_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at       DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_store_product_batches PRIMARY KEY (batch_id),
    CONSTRAINT UQ_spb_sp_lot_condition UNIQUE (store_product_id, lot_no, batch_condition),
    CONSTRAINT FK_spb_store_product FOREIGN KEY (store_product_id) REFERENCES store_products (store_product_id),
    CONSTRAINT CK_spb_lot_no    CHECK (CHAR_LENGTH(TRIM(lot_no)) > 0),
    CONSTRAINT CK_spb_qty       CHECK (qty >= 0),
    CONSTRAINT CK_spb_condition CHECK (batch_condition IN ('SEALED', 'OPENED', 'DAMAGED')),
    INDEX IX_spb_fefo (store_product_id, batch_condition, expiry_date, qty)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   19. inventory_movements  - Audit bien dong ton kho theo StoreProduct
   ========================================================================== */
CREATE TABLE IF NOT EXISTS inventory_movements (
    movement_id        BIGINT       NOT NULL AUTO_INCREMENT,
    store_product_id   BIGINT       NOT NULL,
    batch_id           BIGINT       NULL,
    type               VARCHAR(20)  NOT NULL,
    quantity_change    INT          NOT NULL,
    quantity_before    INT          NOT NULL,
    quantity_after     INT          NOT NULL,
    reference_order_id BIGINT       NULL,
    staff_id           BIGINT       NULL,
    note               VARCHAR(500) NULL,
    created_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_inventory_movements PRIMARY KEY (movement_id),
    CONSTRAINT FK_inventory_movements_store_product FOREIGN KEY (store_product_id)   REFERENCES store_products (store_product_id),
    CONSTRAINT FK_inventory_movements_batch         FOREIGN KEY (batch_id)           REFERENCES store_product_batches (batch_id),
    CONSTRAINT FK_inventory_movements_order         FOREIGN KEY (reference_order_id) REFERENCES orders (order_id),
    CONSTRAINT FK_inventory_movements_staff         FOREIGN KEY (staff_id)           REFERENCES users (user_id),
    CONSTRAINT CK_inventory_movements_type   CHECK (type IN ('ORDER', 'CANCEL_ORDER', 'STOCK_ADJUST', 'RETURN_ORDER', 'TRANSFER_OUT', 'TRANSFER_IN')),
    CONSTRAINT CK_inventory_movements_before CHECK (quantity_before >= 0),
    CONSTRAINT CK_inventory_movements_after  CHECK (quantity_after >= 0),
    CONSTRAINT CK_inventory_movements_math   CHECK (quantity_after = quantity_before + quantity_change),
    CONSTRAINT CK_inventory_movements_by_type CHECK (
        (type = 'ORDER'        AND quantity_change < 0 AND reference_order_id IS NOT NULL) OR
        (type = 'CANCEL_ORDER' AND quantity_change > 0 AND reference_order_id IS NOT NULL) OR
        (type = 'STOCK_ADJUST' AND quantity_change <> 0 AND (staff_id IS NOT NULL OR
            (quantity_change < 0 AND reference_order_id IS NULL AND note IS NOT NULL AND note LIKE 'FEFO:%'))) OR
        (type = 'RETURN_ORDER' AND quantity_change > 0 AND reference_order_id IS NOT NULL AND staff_id IS NOT NULL) OR
        (type = 'TRANSFER_OUT' AND quantity_change < 0 AND reference_order_id IS NULL AND staff_id IS NOT NULL) OR
        (type = 'TRANSFER_IN'  AND quantity_change > 0 AND reference_order_id IS NULL AND staff_id IS NOT NULL)),
    INDEX IX_inventory_movements_sp_created (store_product_id, created_at),
    INDEX IX_inventory_movements_batch (batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   20. order_status_history  - Audit transition trang thai tong the cua Order
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_status_history (
    history_id         BIGINT       NOT NULL AUTO_INCREMENT,
    order_id           BIGINT       NOT NULL,
    old_status         VARCHAR(30)  NULL,
    new_status         VARCHAR(30)  NOT NULL,
    changed_by_user_id BIGINT       NULL,
    note               VARCHAR(500) NULL,
    changed_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_order_status_history PRIMARY KEY (history_id),
    CONSTRAINT FK_order_status_history_order FOREIGN KEY (order_id)           REFERENCES orders (order_id),
    CONSTRAINT FK_order_status_history_user  FOREIGN KEY (changed_by_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_order_status_history_old CHECK (old_status IS NULL OR old_status IN (
        'PENDING_PAYMENT', 'CONFIRMED', 'PROCESSING', 'SHIPPING',
        'PARTIALLY_COMPLETED', 'COMPLETED', 'CANCELLED', 'NEEDS_ATTENTION')),
    CONSTRAINT CK_order_status_history_new CHECK (new_status IN (
        'PENDING_PAYMENT', 'CONFIRMED', 'PROCESSING', 'SHIPPING',
        'PARTIALLY_COMPLETED', 'COMPLETED', 'CANCELLED', 'NEEDS_ATTENTION')),
    INDEX IX_order_status_history_order_changed (order_id, changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   20b. order_cancel_requests - Customer cancel request after PREPARING/PACKED (D5)
   A customer files one request per Order (only one pending at a time); a WAREHOUSE_MANAGER
   or ADMIN approves or rejects it, always a different user (four-eyes, also enforced by CHECK).
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_cancel_requests (
    request_id           BIGINT       NOT NULL AUTO_INCREMENT,
    order_id             BIGINT       NOT NULL,
    requested_by_user_id BIGINT       NOT NULL,
    reason               VARCHAR(500) NOT NULL,
    status               VARCHAR(20)  NOT NULL DEFAULT 'CANCEL_REQUESTED',
    requested_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    decided_by_user_id   BIGINT       NULL,
    decided_at           DATETIME(6)  NULL,
    decision_note        VARCHAR(500) NULL,
    pending_order_id BIGINT GENERATED ALWAYS AS (
        CASE WHEN status = 'CANCEL_REQUESTED' THEN order_id ELSE NULL END
    ) VIRTUAL,
    CONSTRAINT PK_order_cancel_requests PRIMARY KEY (request_id),
    UNIQUE INDEX UX_order_cancel_requests_pending (pending_order_id),
    CONSTRAINT FK_order_cancel_requests_order    FOREIGN KEY (order_id)             REFERENCES orders (order_id),
    CONSTRAINT FK_order_cancel_requests_requester FOREIGN KEY (requested_by_user_id) REFERENCES users (user_id),
    CONSTRAINT FK_order_cancel_requests_decider  FOREIGN KEY (decided_by_user_id)   REFERENCES users (user_id),
    CONSTRAINT CK_order_cancel_requests_status CHECK (status IN ('CANCEL_REQUESTED', 'APPROVED', 'REJECTED')),
    CONSTRAINT CK_order_cancel_requests_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    CONSTRAINT CK_order_cancel_requests_four_eyes CHECK (
        decided_by_user_id IS NULL OR decided_by_user_id <> requested_by_user_id),
    CONSTRAINT CK_order_cancel_requests_decision CHECK (
        (status = 'CANCEL_REQUESTED' AND decided_by_user_id IS NULL AND decided_at IS NULL)
        OR (status IN ('APPROVED', 'REJECTED') AND decided_by_user_id IS NOT NULL AND decided_at IS NOT NULL)),
    INDEX IX_order_cancel_requests_status_requested (status, requested_at),
    INDEX IX_order_cancel_requests_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   21. reviews  - Danh gia theo order_item_id da mua (V3)
   ========================================================================== */
/* DEC-26 / BE-06 is part of the fresh V3 schema: item reviews are unique per
   purchased OrderItem, while legacy reviews without an item retain user/SKU uniqueness. */
CREATE TABLE IF NOT EXISTS reviews (
    review_id         BIGINT        NOT NULL AUTO_INCREMENT,
    user_id           BIGINT        NOT NULL,
    product_id        BIGINT        NOT NULL,
    order_item_id     BIGINT        NULL,      -- V3: gan voi order_item_id da mua thuc te
    rating            INT           NOT NULL,
    comment           VARCHAR(1000) NULL,
    status            VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    created_at        DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    order_id          BIGINT        NULL,      -- legacy
    reply             VARCHAR(1000) NULL,      -- legacy
    replied_by        BIGINT        NULL,      -- legacy
    replied_at        DATETIME(6)   NULL,      -- legacy
    legacy_user_id    BIGINT GENERATED ALWAYS AS (CASE WHEN order_item_id IS NULL THEN user_id ELSE NULL END) VIRTUAL,
    legacy_product_id BIGINT GENERATED ALWAYS AS (CASE WHEN order_item_id IS NULL THEN product_id ELSE NULL END) VIRTUAL,
    CONSTRAINT PK_reviews PRIMARY KEY (review_id),
    UNIQUE INDEX UX_reviews_order_item (order_item_id),
    UNIQUE INDEX UX_reviews_legacy_user_product (legacy_user_id, legacy_product_id),
    CONSTRAINT FK_reviews_user       FOREIGN KEY (user_id)       REFERENCES users (user_id),
    CONSTRAINT FK_reviews_product    FOREIGN KEY (product_id)    REFERENCES products (product_id),
    CONSTRAINT FK_reviews_order_item FOREIGN KEY (order_item_id) REFERENCES order_items (order_item_id),
    CONSTRAINT FK_reviews_order      FOREIGN KEY (order_id)      REFERENCES orders (order_id),
    CONSTRAINT FK_reviews_replied_by FOREIGN KEY (replied_by)    REFERENCES users (user_id),
    CONSTRAINT CK_reviews_rating CHECK (rating BETWEEN 1 AND 5),
    CONSTRAINT CK_reviews_status CHECK (status IN ('ACTIVE', 'HIDDEN')),
    CONSTRAINT CK_reviews_reply CHECK (
        (reply IS NULL AND replied_by IS NULL AND replied_at IS NULL)
        OR
        (reply IS NOT NULL AND CHAR_LENGTH(TRIM(reply)) > 0
         AND replied_by IS NOT NULL AND replied_at IS NOT NULL)),
    INDEX IX_reviews_order (order_id),
    INDEX IX_reviews_order_item (order_item_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   22. review_replies  - Phan hoi danh gia tu nhan vien chi nhanh (V3 NEW)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS review_replies (
    reply_id      BIGINT        NOT NULL AUTO_INCREMENT,
    review_id     BIGINT        NOT NULL,
    staff_user_id BIGINT        NOT NULL,
    content       VARCHAR(1000) NOT NULL,
    created_at    DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at    DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_review_replies PRIMARY KEY (reply_id),
    CONSTRAINT UQ_review_replies_review UNIQUE (review_id),
    CONSTRAINT FK_review_replies_review FOREIGN KEY (review_id)     REFERENCES reviews (review_id),
    CONSTRAINT FK_review_replies_staff  FOREIGN KEY (staff_user_id) REFERENCES users (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   23. password_reset_otps
   Forgot-password one-time codes. A code is bound to ONE account (user_id + the e-mail it was sent to);
   only a hash of the code is stored.
   ========================================================================== */
CREATE TABLE IF NOT EXISTS password_reset_otps (
    otp_id      BIGINT       NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL,
    email       VARCHAR(255) NOT NULL,
    otp_hash    VARCHAR(100) NOT NULL,
    expires_at  DATETIME(6)  NOT NULL,
    attempts    INT          NOT NULL DEFAULT 0,
    consumed_at DATETIME(6)  NULL,
    created_at  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_password_reset_otps PRIMARY KEY (otp_id),
    CONSTRAINT FK_password_reset_otps_user FOREIGN KEY (user_id) REFERENCES users (user_id),
    CONSTRAINT CK_password_reset_otps_attempts CHECK (attempts >= 0),
    INDEX IX_password_reset_otps_email (email, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   24. stock_transfers & stock_transfer_items  - Dieu chuyen noi bo Kho tong <-> Chi nhanh (D3)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS stock_transfers (
    transfer_id   BIGINT       NOT NULL AUTO_INCREMENT,
    from_store_id BIGINT       NOT NULL,
    to_store_id   BIGINT       NOT NULL,
    status        VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    note          VARCHAR(500) NULL,
    created_by    BIGINT       NOT NULL,
    approved_by   BIGINT       NULL,
    received_by   BIGINT       NULL,
    cancelled_by  BIGINT       NULL,
    created_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    approved_at   DATETIME(6)  NULL,
    shipped_at    DATETIME(6)  NULL,
    received_at   DATETIME(6)  NULL,
    cancelled_at  DATETIME(6)  NULL,
    updated_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_stock_transfers PRIMARY KEY (transfer_id),
    CONSTRAINT FK_stock_transfers_from_store   FOREIGN KEY (from_store_id) REFERENCES stores (store_id),
    CONSTRAINT FK_stock_transfers_to_store     FOREIGN KEY (to_store_id)   REFERENCES stores (store_id),
    CONSTRAINT FK_stock_transfers_created_by   FOREIGN KEY (created_by)    REFERENCES users (user_id),
    CONSTRAINT FK_stock_transfers_approved_by  FOREIGN KEY (approved_by)   REFERENCES users (user_id),
    CONSTRAINT FK_stock_transfers_received_by  FOREIGN KEY (received_by)   REFERENCES users (user_id),
    CONSTRAINT FK_stock_transfers_cancelled_by FOREIGN KEY (cancelled_by)  REFERENCES users (user_id),
    CONSTRAINT CK_stock_transfers_stores       CHECK (from_store_id <> to_store_id),
    CONSTRAINT CK_stock_transfers_status       CHECK (status IN ('DRAFT', 'IN_TRANSIT', 'RECEIVED', 'CANCELLED')),
    CONSTRAINT CK_stock_transfers_four_eyes    CHECK (approved_by IS NULL OR approved_by <> created_by),
    CONSTRAINT CK_stock_transfers_approval_ts  CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
    CONSTRAINT CK_stock_transfers_receipt_ts   CHECK ((received_by IS NULL) = (received_at IS NULL)),
    CONSTRAINT CK_stock_transfers_lifecycle    CHECK (
        (status = 'DRAFT'      AND shipped_at IS NULL AND received_by IS NULL AND cancelled_at IS NULL) OR
        (status = 'IN_TRANSIT' AND approved_by IS NOT NULL AND shipped_at IS NOT NULL AND received_by IS NULL AND cancelled_at IS NULL) OR
        (status = 'RECEIVED'   AND approved_by IS NOT NULL AND shipped_at IS NOT NULL AND received_by IS NOT NULL) OR
        (status = 'CANCELLED'  AND cancelled_at IS NOT NULL AND received_by IS NULL)),
    INDEX IX_stock_transfers_from_status (from_store_id, status, created_at),
    INDEX IX_stock_transfers_to_status   (to_store_id, status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS stock_transfer_items (
    item_id          BIGINT NOT NULL AUTO_INCREMENT,
    transfer_id      BIGINT NOT NULL,
    product_id       BIGINT NOT NULL,
    store_product_id BIGINT NULL,
    quantity         INT    NOT NULL,
    CONSTRAINT PK_stock_transfer_items PRIMARY KEY (item_id),
    CONSTRAINT UQ_stock_transfer_items_line UNIQUE (transfer_id, product_id),
    CONSTRAINT FK_sti_transfer      FOREIGN KEY (transfer_id)      REFERENCES stock_transfers (transfer_id),
    CONSTRAINT FK_sti_product       FOREIGN KEY (product_id)       REFERENCES products (product_id),
    CONSTRAINT FK_sti_store_product FOREIGN KEY (store_product_id) REFERENCES store_products (store_product_id),
    CONSTRAINT CK_stock_transfer_items_quantity CHECK (quantity > 0),
    INDEX IX_stock_transfer_items_transfer (transfer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   P2 SCHEMA FOUNDATION (D2 FEFO batches above in 18d; D8 COD anti-fraud,
   3PL shipments & webhooks, CS internal notes & fraud flags below)
   ========================================================================== */

/* ============================================================================
   25. P2 (D8): cod_blacklist  - Chan COD theo SDT / hash dia chi
   ========================================================================== */
CREATE TABLE IF NOT EXISTS cod_blacklist (
    blacklist_id  BIGINT       NOT NULL AUTO_INCREMENT,
    phone         VARCHAR(20)  NULL,
    address_hash  VARCHAR(64)  NULL,
    reason        VARCHAR(500) NOT NULL,
    created_by    BIGINT       NOT NULL,
    created_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    phone_only    VARCHAR(20)  GENERATED ALWAYS AS (CASE WHEN address_hash IS NULL THEN phone ELSE NULL END) VIRTUAL,
    address_only  VARCHAR(64)  GENERATED ALWAYS AS (CASE WHEN phone IS NULL THEN address_hash ELSE NULL END) VIRTUAL,
    CONSTRAINT PK_cod_blacklist PRIMARY KEY (blacklist_id),
    UNIQUE INDEX UX_cod_blacklist_phone_only (phone_only),
    UNIQUE INDEX UX_cod_blacklist_address_only (address_only),
    UNIQUE INDEX UX_cod_blacklist_phone_address (phone, address_hash),
    CONSTRAINT FK_cod_blacklist_created_by FOREIGN KEY (created_by) REFERENCES users (user_id),
    CONSTRAINT CK_cod_blacklist_target CHECK (phone IS NOT NULL OR address_hash IS NOT NULL),
    CONSTRAINT CK_cod_blacklist_phone CHECK (phone IS NULL OR CHAR_LENGTH(TRIM(phone)) > 0),
    CONSTRAINT CK_cod_blacklist_address_hash CHECK (address_hash IS NULL OR CHAR_LENGTH(TRIM(address_hash)) > 0),
    CONSTRAINT CK_cod_blacklist_reason CHECK (CHAR_LENGTH(TRIM(reason)) > 0),
    INDEX IX_cod_blacklist_phone (phone),
    INDEX IX_cod_blacklist_address_hash (address_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   26. P2 (D8): order_otp_verifications  - Xac minh OTP cho don COD vuot nguong / lan dau
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_otp_verifications (
    otp_id       BIGINT       NOT NULL AUTO_INCREMENT,
    user_id      BIGINT       NULL,
    order_id     BIGINT       NULL,
    checkout_id  BIGINT       NULL,
    checkout_ref VARCHAR(128) NULL,
    phone        VARCHAR(20)  NOT NULL,
    code_hash    VARCHAR(100) NOT NULL,
    expires_at   DATETIME(6)  NOT NULL,
    attempts     INT          NOT NULL DEFAULT 0,
    verified_at  DATETIME(6)  NULL,
    created_at   DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_order_otp_verifications PRIMARY KEY (otp_id),
    CONSTRAINT FK_order_otp_user     FOREIGN KEY (user_id)     REFERENCES users (user_id),
    CONSTRAINT FK_order_otp_order    FOREIGN KEY (order_id)    REFERENCES orders (order_id),
    CONSTRAINT FK_order_otp_checkout FOREIGN KEY (checkout_id) REFERENCES checkout_sessions (checkout_id),
    CONSTRAINT CK_order_otp_ref CHECK (
        order_id IS NOT NULL OR checkout_id IS NOT NULL
        OR (checkout_ref IS NOT NULL AND CHAR_LENGTH(TRIM(checkout_ref)) > 0)),
    CONSTRAINT CK_order_otp_phone     CHECK (CHAR_LENGTH(TRIM(phone)) > 0),
    CONSTRAINT CK_order_otp_code_hash CHECK (CHAR_LENGTH(TRIM(code_hash)) > 0),
    CONSTRAINT CK_order_otp_attempts  CHECK (attempts >= 0),
    CONSTRAINT CK_order_otp_expiry    CHECK (expires_at > created_at),
    INDEX IX_order_otp_order (order_id, created_at),
    INDEX IX_order_otp_checkout (checkout_id, created_at),
    INDEX IX_order_otp_ref_phone (checkout_ref, phone, created_at),
    INDEX IX_order_otp_phone (phone, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   27. P2 (D4): shipments & shipment_events  - Van don 3PL (GHN/GHTK/MOCK) & webhook idempotency
   ========================================================================== */
CREATE TABLE IF NOT EXISTS shipments (
    shipment_id         BIGINT        NOT NULL AUTO_INCREMENT,
    order_id            BIGINT        NOT NULL,
    fulfillment_id      BIGINT        NOT NULL,
    carrier             VARCHAR(20)   NOT NULL,
    tracking_code       VARCHAR(80)   NOT NULL,
    external_order_code VARCHAR(80)   NULL,
    status              VARCHAR(30)   NOT NULL DEFAULT 'CREATED',
    shipping_fee        DECIMAL(18,2) NULL,
    cod_amount          DECIMAL(18,2) NOT NULL DEFAULT 0,
    label_url           VARCHAR(500)  NULL,
    last_synced_at      DATETIME(6)   NULL,
    shipped_at          DATETIME(6)   NULL,
    delivered_at        DATETIME(6)   NULL,
    cancelled_at        DATETIME(6)   NULL,
    created_at          DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_shipments PRIMARY KEY (shipment_id),
    UNIQUE INDEX UX_shipments_carrier_tracking (carrier, tracking_code),
    CONSTRAINT FK_shipments_order       FOREIGN KEY (order_id)       REFERENCES orders (order_id),
    CONSTRAINT FK_shipments_fulfillment FOREIGN KEY (fulfillment_id) REFERENCES order_fulfillments (fulfillment_id),
    CONSTRAINT CK_shipments_carrier       CHECK (carrier IN ('GHN', 'GHTK', 'MOCK')),
    CONSTRAINT CK_shipments_tracking_code CHECK (CHAR_LENGTH(TRIM(tracking_code)) > 0),
    CONSTRAINT CK_shipments_status        CHECK (status IN (
        'CREATED', 'PICKING', 'IN_TRANSIT', 'OUT_FOR_DELIVERY',
        'DELIVERED', 'FAILED', 'RETURNING', 'RETURNED', 'CANCELLED')),
    CONSTRAINT CK_shipments_shipping_fee  CHECK (shipping_fee IS NULL OR shipping_fee >= 0),
    CONSTRAINT CK_shipments_cod_amount    CHECK (cod_amount >= 0),
    INDEX IX_shipments_order (order_id),
    INDEX IX_shipments_fulfillment (fulfillment_id, created_at),
    INDEX IX_shipments_status (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS shipment_events (
    event_id          BIGINT       NOT NULL AUTO_INCREMENT,
    shipment_id       BIGINT       NULL,
    carrier           VARCHAR(20)  NOT NULL,
    external_event_id VARCHAR(128) NOT NULL,
    tracking_code     VARCHAR(80)  NULL,
    carrier_status    VARCHAR(50)  NOT NULL,
    mapped_status     VARCHAR(30)  NULL,
    payload           LONGTEXT     NULL,
    occurred_at       DATETIME(6)  NULL,
    received_at       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_shipment_events PRIMARY KEY (event_id),
    CONSTRAINT UQ_shipment_events_carrier_ext_id UNIQUE (carrier, external_event_id),
    CONSTRAINT FK_shipment_events_shipment FOREIGN KEY (shipment_id) REFERENCES shipments (shipment_id),
    CONSTRAINT CK_shipment_events_carrier CHECK (carrier IN ('GHN', 'GHTK', 'MOCK')),
    CONSTRAINT CK_shipment_events_ext_id CHECK (CHAR_LENGTH(TRIM(external_event_id)) > 0),
    CONSTRAINT CK_shipment_events_mapped_status CHECK (mapped_status IS NULL OR mapped_status IN (
        'CREATED', 'PICKING', 'IN_TRANSIT', 'OUT_FOR_DELIVERY',
        'DELIVERED', 'FAILED', 'RETURNING', 'RETURNED', 'CANCELLED')),
    INDEX IX_shipment_events_shipment (shipment_id, received_at),
    INDEX IX_shipment_events_tracking (carrier, tracking_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   28. P2 (CS): order_internal_notes  - Ghi chu noi bo don hang (CS_AGENT / STAFF / ADMIN)
   ========================================================================== */
CREATE TABLE IF NOT EXISTS order_internal_notes (
    note_id        BIGINT        NOT NULL AUTO_INCREMENT,
    order_id       BIGINT        NOT NULL,
    author_user_id BIGINT        NOT NULL,
    note           VARCHAR(1000) NOT NULL,
    created_at     DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_order_internal_notes PRIMARY KEY (note_id),
    CONSTRAINT FK_order_internal_notes_order  FOREIGN KEY (order_id)       REFERENCES orders (order_id),
    CONSTRAINT FK_order_internal_notes_author FOREIGN KEY (author_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_order_internal_notes_note CHECK (CHAR_LENGTH(TRIM(note)) > 0),
    INDEX IX_order_internal_notes_order_created (order_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

/* ============================================================================
   29. P2 (CS / D8): customer_fraud_flags  - Gan co khach hang co dau hieu gian lan
   ========================================================================== */
CREATE TABLE IF NOT EXISTS customer_fraud_flags (
    flag_id             BIGINT       NOT NULL AUTO_INCREMENT,
    user_id             BIGINT       NOT NULL,
    order_id            BIGINT       NULL,
    flag_type           VARCHAR(30)  NOT NULL,
    severity            VARCHAR(20)  NOT NULL DEFAULT 'MEDIUM',
    status              VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    note                VARCHAR(500) NOT NULL,
    flagged_by_user_id  BIGINT       NOT NULL,
    resolved_by_user_id BIGINT       NULL,
    resolved_at         DATETIME(6)  NULL,
    created_at          DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at          DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT PK_customer_fraud_flags PRIMARY KEY (flag_id),
    CONSTRAINT FK_cff_user        FOREIGN KEY (user_id)             REFERENCES users (user_id),
    CONSTRAINT FK_cff_order       FOREIGN KEY (order_id)            REFERENCES orders (order_id),
    CONSTRAINT FK_cff_flagged_by  FOREIGN KEY (flagged_by_user_id)  REFERENCES users (user_id),
    CONSTRAINT FK_cff_resolved_by FOREIGN KEY (resolved_by_user_id) REFERENCES users (user_id),
    CONSTRAINT CK_cff_type     CHECK (flag_type IN ('COD_ABUSE', 'RETURN_ABUSE', 'FAKE_ORDER', 'SUSPICIOUS_ACTIVITY', 'OTHER')),
    CONSTRAINT CK_cff_severity CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT CK_cff_status   CHECK (status IN ('OPEN', 'REVIEWED', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT CK_cff_note     CHECK (CHAR_LENGTH(TRIM(note)) > 0),
    CONSTRAINT CK_cff_resolution CHECK (
        (status IN ('OPEN', 'REVIEWED') AND resolved_by_user_id IS NULL AND resolved_at IS NULL)
        OR (status IN ('RESOLVED', 'DISMISSED') AND resolved_by_user_id IS NOT NULL AND resolved_at IS NOT NULL)),
    INDEX IX_cff_user_status (user_id, status, created_at),
    INDEX IX_cff_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
