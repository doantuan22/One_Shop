/* =============================================================================
   OneShop - groups the DEMO catalog into product lines with variants (MySQL 8).

   Products are found by SKU. Each line is created only if all its SKUs exist and none is grouped yet, so the file can
   run on a fresh demo database or on an already used one (after database/migrations/20261221_product_groups.sql), and
   again without effect. Prices, stock, orders and reviews are not touched.
   ============================================================================= */
SET NAMES utf8mb4;

DROP TEMPORARY TABLE IF EXISTS tmp_variant_plan;
CREATE TEMPORARY TABLE tmp_variant_plan (
    group_name  VARCHAR(255) NOT NULL,
    sku         VARCHAR(50)  NOT NULL,
    option_name VARCHAR(50)  COLLATE utf8mb4_0900_as_ci NOT NULL,
    display     VARCHAR(20)  NOT NULL,
    option_sort INT          NOT NULL,
    label       VARCHAR(80)  COLLATE utf8mb4_0900_as_ci NOT NULL,
    color_hex   CHAR(7)      NULL,
    value_sort  INT          NOT NULL,
    PRIMARY KEY (sku, option_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO tmp_variant_plan VALUES
 ('Kem dưỡng ẩm CeraVe Moisturising Cream', 'CERAVE-CREAM-177', 'Dung tích', 'TEXT', 0, '177ml', NULL, 0),
 ('Kem dưỡng ẩm CeraVe Moisturising Cream', 'CERAVE-CREAM-340', 'Dung tích', 'TEXT', 0, '340g', NULL, 1),
 ('Son kem lì Maybelline SuperStay Matte Ink 5ml', 'MAYB-MATTEINK-15', 'Màu sắc', 'COLOR', 0, '15 Lover', '#B5545C', 0),
 ('Son kem lì Maybelline SuperStay Matte Ink 5ml', 'MAYB-MATTEINK-20', 'Màu sắc', 'COLOR', 0, '20 Pioneer', '#A3142B', 1),
 ('Son kem lì Maybelline SuperStay Matte Ink 5ml', 'MAYB-MATTEINK-65', 'Màu sắc', 'COLOR', 0, '65 Seductress', '#B98377', 2),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ORIG-48', 'Loại', 'TEXT', 0, 'Original', NULL, 0),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ORIG-48', 'Dung tích', 'TEXT', 1, '4.8g', NULL, 0),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ALOE-48', 'Loại', 'TEXT', 0, 'Aloe Vera', NULL, 1),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ALOE-48', 'Dung tích', 'TEXT', 1, '4.8g', NULL, 0),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-COCOA-48', 'Loại', 'TEXT', 0, 'Cocoa Butter', NULL, 2),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-COCOA-48', 'Dung tích', 'TEXT', 1, '4.8g', NULL, 0),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ROSY-48', 'Loại', 'TEXT', 0, 'Rosy Lips', NULL, 3),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ROSY-48', 'Dung tích', 'TEXT', 1, '4.8g', NULL, 0),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ROSY-7', 'Loại', 'TEXT', 0, 'Rosy Lips', NULL, 3),
 ('Son dưỡng môi Vaseline Lip Therapy', 'VASELINE-LIP-ROSY-7', 'Dung tích', 'TEXT', 1, '7g', NULL, 1),
 ('Sáp dưỡng ẩm Vaseline Jelly 100ml', 'VASELINE-JELLY-ORIG-100', 'Loại', 'TEXT', 0, 'Original', NULL, 0),
 ('Sáp dưỡng ẩm Vaseline Jelly 100ml', 'VASELINE-JELLY-COCOA-100', 'Loại', 'TEXT', 0, 'Cocoa Butter', NULL, 1),
 ('Gel rửa mặt Vichy Normaderm Phytosolution Intensive Purifying Gel', 'OS-VICHY-NORMADERM-200', 'Dung tích', 'TEXT', 0, '200ml', NULL, 0),
 ('Gel rửa mặt Vichy Normaderm Phytosolution Intensive Purifying Gel', 'OS-VICHY-NORMADERM-400', 'Dung tích', 'TEXT', 0, '400ml', NULL, 1);

/* keep only the lines that can be created completely */
DROP TEMPORARY TABLE IF EXISTS tmp_blocked_groups;
CREATE TEMPORARY TABLE tmp_blocked_groups AS
SELECT DISTINCT v.group_name
FROM tmp_variant_plan v
LEFT JOIN products p ON p.sku = v.sku
WHERE p.product_id IS NULL OR p.group_id IS NOT NULL;
INSERT INTO tmp_blocked_groups
SELECT g.name FROM product_groups g WHERE g.name IN (SELECT group_name FROM tmp_variant_plan);
DELETE FROM tmp_variant_plan WHERE group_name IN (SELECT group_name FROM tmp_blocked_groups);

START TRANSACTION;

INSERT INTO product_groups (category_id, brand_id, name)
SELECT MIN(p.category_id), MIN(p.brand_id), v.group_name
FROM tmp_variant_plan v JOIN products p ON p.sku = v.sku
GROUP BY v.group_name
HAVING COUNT(DISTINCT p.category_id) = 1 AND COUNT(DISTINCT p.brand_id) = 1
ORDER BY MIN(p.product_id);

INSERT INTO product_options (group_id, name, display_type, sort_order)
SELECT DISTINCT g.group_id, v.option_name, v.display, v.option_sort
FROM tmp_variant_plan v JOIN product_groups g ON g.name = v.group_name
ORDER BY g.group_id, v.option_sort;

INSERT INTO product_option_values (option_id, label, color_hex, sort_order)
SELECT DISTINCT o.option_id, v.label, v.color_hex, v.value_sort
FROM tmp_variant_plan v
JOIN product_groups g ON g.name = v.group_name
JOIN product_options o ON o.group_id = g.group_id AND o.name = v.option_name
ORDER BY o.option_id, v.value_sort;

INSERT INTO product_variant_values (product_id, option_id, value_id)
SELECT p.product_id, o.option_id, x.value_id
FROM tmp_variant_plan v
JOIN products p ON p.sku = v.sku
JOIN product_groups g ON g.name = v.group_name
JOIN product_options o ON o.group_id = g.group_id AND o.name = v.option_name
JOIN product_option_values x ON x.option_id = o.option_id AND x.label = v.label;

UPDATE products p
JOIN (
    SELECT pv.product_id, MIN(o.group_id) AS group_id,
           GROUP_CONCAT(pv.value_id ORDER BY pv.option_id SEPARATOR '-') AS variant_key,
           GROUP_CONCAT(x.label ORDER BY o.sort_order, o.option_id SEPARATOR ' / ') AS variant_label
    FROM product_variant_values pv
    JOIN product_options o ON o.option_id = pv.option_id
    JOIN product_option_values x ON x.value_id = pv.value_id
    GROUP BY pv.product_id
) src ON src.product_id = p.product_id
SET p.group_id = src.group_id, p.variant_key = src.variant_key, p.variant_label = src.variant_label
WHERE p.group_id IS NULL;

COMMIT;

DROP TEMPORARY TABLE IF EXISTS tmp_blocked_groups;
DROP TEMPORARY TABLE IF EXISTS tmp_variant_plan;

SELECT CASE
    WHEN NOT EXISTS (
        SELECT 1 FROM products p
        WHERE p.group_id IS NOT NULL
          AND (SELECT COUNT(*) FROM product_options o WHERE o.group_id = p.group_id)
              <> (SELECT COUNT(*) FROM product_variant_values pv JOIN product_options o ON o.option_id = pv.option_id
                  WHERE pv.product_id = p.product_id AND o.group_id = p.group_id))
    THEN 'PASS'
    ELSE (SELECT 'A variant does not have exactly one value per option of its line.' UNION ALL SELECT 'abort')
END AS check_product_groups;
