/* =============================================================================
   OneShop - product lines and variants (volume / colour / type) for an EXISTING database (MySQL 8).

   Additive only: 4 new tables, 3 nullable columns on products and their constraints. No existing row changes; every
   product stays a standalone product until an Admin (or database/seed/30_demo_product_groups.sql) groups it.
   Safe to run again. MySQL commits DDL statement by statement: after an interruption simply run the file again.
   A new database does not need this file, 01_schema.sql already contains everything.

   Usage: mysql -h <host> -P <port> -u <user> -p <database> < database/migrations/20261221_product_groups.sql
   ============================================================================= */
SET NAMES utf8mb4;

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

SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'products' AND column_name = 'group_id') = 0,
    'ALTER TABLE products ADD COLUMN group_id BIGINT NULL AFTER status',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'products' AND column_name = 'variant_key') = 0,
    'ALTER TABLE products ADD COLUMN variant_key VARCHAR(100) NULL AFTER group_id',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'products' AND column_name = 'variant_label') = 0,
    'ALTER TABLE products ADD COLUMN variant_label VARCHAR(255) NULL AFTER variant_key',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = DATABASE() AND table_name = 'products' AND constraint_name = 'UQ_products_group_variant') = 0,
    'ALTER TABLE products ADD CONSTRAINT UQ_products_group_variant UNIQUE (group_id, variant_key)',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = DATABASE() AND table_name = 'products' AND constraint_name = 'FK_products_group') = 0,
    'ALTER TABLE products ADD CONSTRAINT FK_products_group FOREIGN KEY (group_id) REFERENCES product_groups (group_id)',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @ddl = IF((SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = DATABASE() AND table_name = 'products' AND constraint_name = 'CK_products_variant') = 0,
    'ALTER TABLE products ADD CONSTRAINT CK_products_variant CHECK ((group_id IS NULL AND variant_key IS NULL AND variant_label IS NULL) OR (group_id IS NOT NULL AND variant_key IS NOT NULL AND variant_label IS NOT NULL))',
    'DO 0');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SELECT CASE
    WHEN (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()
           AND table_name IN ('product_groups', 'product_options', 'product_option_values', 'product_variant_values')) = 4
     AND (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'products'
           AND column_name IN ('group_id', 'variant_key', 'variant_label')) = 3
    THEN 'PASS'
    ELSE (SELECT 'Product group migration is incomplete.' UNION ALL SELECT 'abort')
END AS product_groups_migration;
