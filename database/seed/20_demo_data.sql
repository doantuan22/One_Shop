/* =============================================================================
   OneShop - DEMO data (catalog, branches, demo accounts, opening stock, one promotion) (MySQL 8).

   NOT for production. Real catalog facts (names, sizes, listing prices) and CC BY-SA licensed packaging photos on
   Cloudinary; branches, accounts and stock are synthetic and labelled as such. Orders, payments and reviews are NOT
   in this file: the opt-in profile `demo-seed` creates them through the application services.

   Prerequisites : database/schema/01_schema.sql, database/seed/01_reference_data.sql
   Expected MySQL session variable:
     SET @SeedPasswordHash = '<60-char BCrypt hash>';
     (generate the hash with scripts/db/New-PasswordHash.ps1; the plain password is never stored here)

   Safety : runs in one transaction; refuses a database that holds any other users/stores/products;
            re-running on a database that already holds exactly this catalog changes nothing.
   ============================================================================= */
SET NAMES utf8mb4;

SELECT CASE
    WHEN @SeedPasswordHash IS NOT NULL AND @SeedPasswordHash LIKE '$2%$%' AND CHAR_LENGTH(@SeedPasswordHash) = 60
    THEN 'OK'
    ELSE (SELECT 'Provide the application PasswordEncoder (BCrypt) hash via @SeedPasswordHash.' UNION ALL SELECT 'abort')
END AS check_seed_password_hash;

SELECT CASE
    WHEN (SELECT COUNT(*) FROM roles WHERE (role_id = 1 AND name = 'CUSTOMER') OR (role_id = 2 AND name = 'STORE_STAFF') OR (role_id = 3 AND name = 'ADMIN')) = 3
    THEN 'OK'
    ELSE (SELECT 'Run database/seed/01_reference_data.sql first (roles are missing).' UNION ALL SELECT 'abort')
END AS check_roles_ready;

DROP TEMPORARY TABLE IF EXISTS tmp_expected_products;
CREATE TEMPORARY TABLE tmp_expected_products (
    product_id     BIGINT        NOT NULL PRIMARY KEY,
    category_id    BIGINT        NOT NULL,
    brand_id       BIGINT        NOT NULL,
    sku            VARCHAR(100)  NOT NULL,
    name           VARCHAR(255)  NOT NULL,
    description    LONGTEXT      NULL,
    price          DECIMAL(18,2) NOT NULL,
    original_price DECIMAL(18,2) NULL,
    status         VARCHAR(20)   NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO tmp_expected_products (product_id, category_id, brand_id, sku, name, description, price, original_price, status) VALUES
 (1,  1, 1, 'CERAVE-CREAM-340', 'Kem dưỡng ẩm CeraVe Moisturising Cream 340g', 'Kem dưỡng ẩm CeraVe Moisturising Cream dung tích 340g. Theo nhãn bao bì: dành cho da thường đến da khô, chứa 3 ceramide thiết yếu.', 450000, NULL, 'ACTIVE'),
 (2,  1, 1, 'CERAVE-CREAM-177', 'Kem dưỡng ẩm CeraVe Moisturising Cream 177ml', 'Kem dưỡng ẩm CeraVe Moisturising Cream dạng tuýp 177ml. Theo nhãn bao bì: dành cho da khô đến rất khô, chứa 3 ceramide thiết yếu và hyaluronic acid, không mùi.', 370000, NULL, 'ACTIVE'),
 (3,  4, 1, 'CERAVE-FOAM-88', 'Sữa rửa mặt CeraVe Foaming Cleanser 88ml', 'Sữa rửa mặt tạo bọt CeraVe Foaming Cleanser 88ml (3 FL OZ). Theo nhãn bao bì: dành cho da thường đến da dầu, kiểm soát dầu.', 180000, NULL, 'ACTIVE'),
 (4,  4, 1, 'CERAVE-HYDRA-236', 'Sữa rửa mặt CeraVe Hydrating Cleanser 236ml', 'Sữa rửa mặt CeraVe Hydrating Cleanser 236ml. Theo nhãn bao bì: dành cho da thường đến da khô, làm sạch và giúp phục hồi hàng rào bảo vệ da, chứa 3 ceramide thiết yếu và hyaluronic acid.', 340000, NULL, 'ACTIVE'),
 (5,  1, 2, 'CETAPHIL-CREAM-453', 'Kem dưỡng ẩm Cetaphil Moisturising Cream 453g', 'Kem dưỡng ẩm Cetaphil Moisturising Cream 453g. Theo nhãn bao bì: dành cho da khô đến rất khô, da nhạy cảm; dưỡng ẩm 48 giờ và giúp phục hồi hàng rào da.', 510000, NULL, 'ACTIVE'),
 (6,  4, 2, 'CETAPHIL-GENTLE-473', 'Sữa rửa mặt Cetaphil Gentle Skin Cleanser 473ml', 'Sữa rửa mặt Cetaphil Gentle Skin Cleanser 473ml (16 FL OZ). Theo nhãn bao bì: dành cho da khô đến thường, da nhạy cảm; chứa glycerin và vitamin B5, B3.', 433000, NULL, 'ACTIVE'),
 (7,  3, 3, 'BIODERMA-ATODERM-500', 'Kem dưỡng ẩm Bioderma Atoderm Intensive Baume 500ml', 'Kem dưỡng Bioderma Atoderm Intensive Baume 500ml. Theo nhãn bao bì: dưỡng làm dịu, phục hồi lipid, dành cho da rất khô, dễ kích ứng đến da cơ địa.', 765000, NULL, 'ACTIVE'),
 (8,  1, 3, 'BIODERMA-SEBIUM-PR-30', 'Kem dưỡng Bioderma Sébium Pore Refiner 30ml', 'Kem dưỡng Bioderma Sébium Pore Refiner 30ml. Theo nhãn bao bì: chăm sóc lỗ chân lông to, dành cho da hỗn hợp đến da dầu.', 435000, NULL, 'ACTIVE'),
 (9,  5, 3, 'BIODERMA-SENSIBIO-250', 'Nước tẩy trang Bioderma Sensibio H2O 250ml', 'Nước tẩy trang Bioderma Sensibio H2O 250ml. Theo nhãn bao bì: dung dịch micellar làm sạch và làm dịu da nhạy cảm, dùng cho mặt và mắt, không cần rửa lại.', 445000, NULL, 'ACTIVE'),
 (10, 4, 4, 'LRP-EFFACLAR-MP-200', 'Gel rửa mặt La Roche-Posay Effaclar Micro-Peeling Purifying Gel 200ml', 'Gel rửa mặt La Roche-Posay Effaclar Micro-Peeling Purifying Gel 200ml. Theo nhãn bao bì: gel làm sạch micro-peeling cho mặt và cơ thể, dành cho da có khuyết điểm dai dẳng.', 515000, NULL, 'ACTIVE'),
 (11, 4, 5, 'SIMPLE-PURIFY-150', 'Sữa rửa mặt Simple Purifying Gel Wash 150ml', 'Gel rửa mặt Simple Purifying Gel Wash 150ml. Theo nhãn bao bì: dành cho da dầu, da dễ nổi mụn; chứa chiết xuất thyme, kẽm và witch hazel; không chứa xà phòng.', 138000, NULL, 'ACTIVE'),
 (12, 4, 5, 'SIMPLE-REFRESH-150', 'Sữa rửa mặt Simple Kind To Skin Refreshing Facial Wash Gel 150ml', 'Gel rửa mặt Simple Kind To Skin Refreshing Facial Wash 150ml. Theo nhãn bao bì: dành cho mọi loại da, 100% không chứa xà phòng, không hương liệu và màu nhân tạo.', 138000, NULL, 'ACTIVE'),
 (13, 4, 5, 'SIMPLE-MICELLAR-150', 'Gel rửa mặt Simple Micellar Gel Wash Water Boost 150ml', 'Gel rửa mặt Simple Micellar Gel Wash Water Boost 150ml. Theo nhãn bao bì: dành cho da khô, cấp ẩm (Pentavitin), 100% không chứa xà phòng.', 138000, NULL, 'ACTIVE'),
 (14, 9, 6, 'MAYB-CONCEALER-15', 'Kem che khuyết điểm Maybelline Fit Me Concealer 15 Fair 6.8ml', 'Kem che khuyết điểm Maybelline Fit Me Concealer, màu 15 Fair, dung tích 6.8ml.', 188000, NULL, 'ACTIVE'),
 (15, 2, 6, 'MAYB-LIFTER-003', 'Son bóng Maybelline Lifter Gloss 003 Moon 5.4ml', 'Son bóng Maybelline Lifter Gloss màu 003 Moon, dung tích 5.4ml. Theo nhãn bao bì: chứa hyaluronic acid.', 218000, NULL, 'ACTIVE'),
 (16, 2, 6, 'MAYB-MATTEINK-15', 'Son kem lì Maybelline SuperStay Matte Ink 15 Lover 5ml', 'Son kem lì Maybelline SuperStay Matte Ink màu 15 Lover, dung tích 5ml.', 205000, NULL, 'ACTIVE'),
 (17, 2, 6, 'MAYB-MATTEINK-20', 'Son kem lì Maybelline SuperStay Matte Ink 20 Pioneer 5ml', 'Son kem lì Maybelline SuperStay Matte Ink màu 20 Pioneer, dung tích 5ml.', 205000, NULL, 'ACTIVE'),
 (18, 2, 6, 'MAYB-MATTEINK-65', 'Son kem lì Maybelline SuperStay Matte Ink 65 Seductress 5ml', 'Son kem lì Maybelline SuperStay Matte Ink màu 65 Seductress, dung tích 5ml.', 268000, NULL, 'ACTIVE'),
 (19, 9, 6, 'MAYB-SS30H-110', 'Kem nền Maybelline SuperStay Active Wear 30H 110 Porcelain 30ml', 'Kem nền Maybelline SuperStay Active Wear lên đến 30 giờ, màu 110 Porcelain, dung tích 30ml.', 298000, NULL, 'ACTIVE'),
 (20, 10, 7, 'VASELINE-LIP-ROSY-7', 'Son dưỡng môi Vaseline Lip Therapy Rosy Lips 7g', 'Sáp dưỡng môi Vaseline Lip Therapy Rosy Lips (môi hồng) dạng hũ nhỏ 7g.', 90000, NULL, 'INACTIVE'),
 (21, 10, 7, 'VASELINE-LIP-ORIG-48', 'Son dưỡng môi Vaseline Lip Therapy Original 4.8g', 'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Original (không màu) 4.8g.', 71000, NULL, 'ACTIVE'),
 (22, 10, 7, 'VASELINE-LIP-ALOE-48', 'Son dưỡng môi Vaseline Lip Therapy Aloe Vera 4.8g', 'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Aloe Vera (lô hội) 4.8g.', 71000, NULL, 'ACTIVE'),
 (23, 10, 7, 'VASELINE-LIP-COCOA-48', 'Son dưỡng môi Vaseline Lip Therapy Cocoa Butter 4.8g', 'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Cocoa Butter (bơ cacao) 4.8g.', 71000, NULL, 'ACTIVE'),
 (24, 10, 7, 'VASELINE-LIP-ROSY-48', 'Son dưỡng môi Vaseline Lip Therapy Rosy Lips 4.8g', 'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Rosy Lips (môi hồng) 4.8g.', 71000, NULL, 'ACTIVE'),
 (25, 3, 7, 'VASELINE-JELLY-COCOA-100', 'Sáp dưỡng ẩm Vaseline Cocoa Butter Moisturising Jelly 100ml', 'Sáp dưỡng ẩm Vaseline Cocoa Butter Moisturising Jelly (Rich Conditioning) dung tích 100ml.', 129000, NULL, 'ACTIVE'),
 (26, 3, 7, 'VASELINE-JELLY-ORIG-100', 'Sáp dưỡng ẩm Vaseline Pure Petroleum Jelly Original 100ml', 'Sáp dưỡng ẩm Vaseline Pure Petroleum Jelly Original dung tích 100ml.', 115000, NULL, 'ACTIVE'),
 (27, 3, 8, 'NIVEA-CREME-150', 'Kem dưỡng ẩm Nivea Creme 150ml', 'Kem dưỡng ẩm Nivea Creme hộp thiếc xanh, dung tích 150ml.', 172000, NULL, 'ACTIVE'),
 (28, 4, 9, 'OS-COSRX-LOWPH-150', 'Gel rửa mặt COSRX Low pH Good Morning Gel Cleanser 150ml', 'Gel rửa mặt độ pH thấp, giúp làm sạch bụi bẩn và dầu thừa. Công thức có dầu tràm trà và betaine salicylate; tuýp 150ml.', 298000, NULL, 'ACTIVE'),
 (29, 8, 9, 'OS-COSRX-BHA-100', 'Dung dịch COSRX BHA Blackhead Power Liquid 100ml', 'Dung dịch chăm sóc da chứa betaine salicylate, hỗ trợ loại bỏ tế bào chết và làm sạch lỗ chân lông. Chai 100ml, dùng sau bước làm sạch.', 598000, NULL, 'ACTIVE'),
 (30, 8, 9, 'OS-COSRX-TONER-C-150', 'Toner COSRX Refresh AHA BHA Vitamin C Daily Toner 150ml', 'Nước cân bằng da COSRX Refresh với AHA, BHA và dẫn xuất vitamin C, hỗ trợ làm mịn bề mặt da. Dạng lỏng, chai 150ml.', 578000, NULL, 'ACTIVE'),
 (31, 6, 9, 'OS-COSRX-PEPTIDE-150', 'Tinh chất COSRX The 6 Peptide Skin Booster Serum 150ml', 'Tinh chất chứa phức hợp peptide, hỗ trợ dưỡng ẩm và làm mịn da. Kết cấu lỏng nhẹ, dùng trong chu trình dưỡng da hằng ngày; chai 150ml.', 690000, NULL, 'ACTIVE'),
 (32, 7, 9, 'OS-COSRX-ALOE-SPF50-50', 'Kem chống nắng COSRX Aloe Soothing Sun Cream SPF50+ PA+++ 50ml', 'Kem chống nắng với chiết xuất lô hội, bảo vệ da với SPF50+ PA+++ và bổ sung độ ẩm. Tuýp 50ml, thoa lại theo hướng dẫn trên bao bì.', 398000, NULL, 'ACTIVE'),
 (33, 7, 9, 'OS-COSRX-ULTRALIGHT-50', 'Kem chống nắng COSRX Ultra-Light Invisible Sunscreen SPF50+ PA++++ 50ml', 'Kem chống nắng COSRX Ultra-Light Invisible Sunscreen, kết cấu nhẹ, chỉ số SPF50+ PA++++. Tuýp 50ml dùng ở bước cuối của chu trình chăm sóc da ban ngày.', 498000, NULL, 'ACTIVE'),
 (34, 6, 10, 'OS-VICHY-M89-50', 'Dưỡng chất Vichy Minéral 89 Skin Fortifying 50ml', 'Dưỡng chất dạng gel chứa nước khoáng Vichy và hyaluronic acid, giúp bổ sung độ ẩm, chăm sóc hàng rào bảo vệ da. Chai 50ml.', 1250000, NULL, 'ACTIVE'),
 (35, 4, 10, 'OS-VICHY-NORMADERM-200', 'Gel rửa mặt Vichy Normaderm Phytosolution Intensive Purifying Gel 200ml', 'Gel rửa mặt Normaderm Phytosolution cho da dầu, giúp loại bỏ bụi bẩn và bã nhờn. Công thức chứa salicylic acid và zinc gluconate; chai 200ml.', 535000, NULL, 'ACTIVE'),
 (36, 4, 10, 'OS-VICHY-NORMADERM-400', 'Gel rửa mặt Vichy Normaderm Phytosolution Intensive Purifying Gel 400ml', 'Gel làm sạch cho da dầu với khoáng chất và salicylic acid, hỗ trợ loại bỏ bã nhờn và bụi bẩn. Chai vòi nhấn 400ml.', 785000, NULL, 'ACTIVE'),
 (37, 7, 11, 'OS-EUCERIN-OILCONTROL-50', 'Kem chống nắng Eucerin Sun Gel-Cream Oil Control Dry Touch SPF50+ 50ml', 'Kem chống nắng dạng gel-cream dành cho da dầu, hỗ trợ kiểm soát bóng nhờn và bảo vệ UVA/UVB với SPF50+. Chai 50ml, phiên bản không màu.', 539000, NULL, 'ACTIVE'),
 (38, 5, 12, 'OS-GARNIER-MICELLAR-PINK-400', 'Nước tẩy trang Garnier SkinActive Micellar Cleansing Water da nhạy cảm 400ml', 'Nước tẩy trang micellar Garnier nắp hồng dành cho da nhạy cảm, giúp làm sạch lớp trang điểm và bụi bẩn. Chai 400ml.', 209000, NULL, 'ACTIVE'),
 (39, 5, 12, 'OS-GARNIER-OILINFUSED-400', 'Nước tẩy trang Garnier SkinActive Micellar Oil-Infused Cleansing Water 400ml', 'Nước tẩy trang hai lớp Garnier Oil-Infused với dầu argan, hỗ trợ làm sạch lớp trang điểm lâu trôi. Chai 400ml; lắc đều trước khi dùng.', 239000, NULL, 'ACTIVE'),
 (40, 5, 3, 'OS-BIODERMA-SEBIUM-500', 'Nước tẩy trang Bioderma Sébium H2O 500ml', 'Nước tẩy trang micellar Bioderma Sébium H2O cho da hỗn hợp và da dầu, giúp làm sạch dầu thừa và lớp trang điểm. Chai 500ml.', 560000, NULL, 'ACTIVE');

SET @existing_products = (SELECT COUNT(*) FROM products);
SET @matched_products = (
    SELECT COUNT(*) FROM products p
    JOIN tmp_expected_products e
      ON e.sku = p.sku
     AND e.name = p.name
     AND e.price = p.price
     AND e.status = p.status
     AND e.category_id = p.category_id
     AND e.brand_id = p.brand_id
);
SET @already_loaded = IF(@existing_products = 40 AND @matched_products = 40, 1, 0);

SELECT CASE
    WHEN @existing_products = 0 OR @already_loaded = 1 THEN 'OK'
    ELSE (SELECT 'Existing catalog differs from the demo catalog; refusing to merge.' UNION ALL SELECT 'abort')
END AS check_existing_catalog;

SELECT CASE
    WHEN @already_loaded = 1 OR (NOT EXISTS (SELECT 1 FROM users) AND NOT EXISTS (SELECT 1 FROM stores)) THEN 'OK'
    ELSE (SELECT 'Users or stores already exist (for example the bootstrap administrator); the demo data only loads into an otherwise empty database.' UNION ALL SELECT 'abort')
END AS check_empty_users_stores;

START TRANSACTION;

/* Demo staff accounts cover all 7 roles of ECOMMERCE_OPERATIONS_OPTIMIZATION_DESIGN:
   role 2 = STORE_STAFF and 6 = STORE_MANAGER are bound to a RETAIL_STORE; 4 = WAREHOUSE_MANAGER and 5 = WAREHOUSE_STAFF
   only to the WAREHOUSE store (WH-HCM); 7 = CS_AGENT works chain-wide and has NO store assignment. */
INSERT INTO users (user_id, role_id, email, user_name, password_hash, full_name, phone, status)
SELECT * FROM (VALUES
    ROW(1,  3, 'admin@example.com',           'admin',           @SeedPasswordHash, 'Nguyễn Hoàng Minh', NULL, 'ACTIVE'),
    ROW(2,  2, 'staff.thuduc@example.com',    'staff_thuduc',    @SeedPasswordHash, 'Trần Quốc Bảo',     NULL, 'ACTIVE'),
    ROW(3,  2, 'staff.govap@example.com',     'staff_govap',     @SeedPasswordHash, 'Lê Thị Thu Hằng',   NULL, 'ACTIVE'),
    ROW(4,  2, 'staff.quan7@example.com',     'staff_quan7',     @SeedPasswordHash, 'Phạm Đức Khoa',     NULL, 'ACTIVE'),
    ROW(5,  2, 'staff.quan10@example.com',    'staff_quan10',    @SeedPasswordHash, 'Võ Ngọc Anh',       NULL, 'ACTIVE'),
    ROW(6,  2, 'staff.binhthanh@example.com', 'staff_binhthanh', @SeedPasswordHash, 'Đặng Văn Long',     NULL, 'ACTIVE'),
    ROW(7,  1, 'khachhang1@example.com',      'khachhang1',      @SeedPasswordHash, 'Nguyễn Thị Lan Anh',NULL, 'ACTIVE'),
    ROW(8,  1, 'khachhang2@example.com',      'khachhang2',      @SeedPasswordHash, 'Trần Minh Khôi',    NULL, 'ACTIVE'),
    ROW(9,  1, 'khachhang3@example.com',      'khachhang3',      @SeedPasswordHash, 'Lê Phương Thảo',    NULL, 'ACTIVE'),
    ROW(10, 1, 'khachhang4@example.com',      'khachhang4',      @SeedPasswordHash, 'Phạm Gia Huy',      NULL, 'ACTIVE'),
    ROW(11, 1, 'khachhang5@example.com',      'khachhang5',      @SeedPasswordHash, 'Hoàng Thu Trang',   NULL, 'ACTIVE'),
    ROW(12, 1, 'khachhang6@example.com',      'khachhang6',      @SeedPasswordHash, 'Vũ Quang Đạt',      NULL, 'ACTIVE'),
    ROW(13, 5, 'staff.whhcm@example.com',     'staff_whhcm',     @SeedPasswordHash, 'Nguyễn Minh Kho',   NULL, 'ACTIVE'),
    ROW(14, 4, 'manager.whhcm@example.com',   'manager_whhcm',   @SeedPasswordHash, 'Trương Quản Kho',   NULL, 'ACTIVE'),
    ROW(15, 6, 'manager.thuduc@example.com',  'manager_thuduc',  @SeedPasswordHash, 'Hồ Thanh Tùng',     NULL, 'ACTIVE'),
    ROW(16, 7, 'cs.agent@example.com',        'cs_agent',        @SeedPasswordHash, 'Bùi Hải Yến',       NULL, 'ACTIVE')
) AS src
WHERE @already_loaded = 0;

INSERT INTO stores (store_id, code, name, address, province_city, area, phone, opening_hours, store_type, shipping_region, delivery_enabled, pickup_enabled, status)
SELECT * FROM (VALUES
    ROW(1, 'OS-THUDUC',    'OneShop Thủ Đức',    'Điểm mô phỏng OneShop Thủ Đức — địa chỉ kiểm thử, không tiếp khách thực tế',    'TP. Hồ Chí Minh', 'Thủ Đức',    NULL, '08:00 - 22:00 (mô phỏng)', 'RETAIL_STORE', 'SOUTH', 0, 1, 'ACTIVE'),
    ROW(2, 'OS-GOVAP',     'OneShop Gò Vấp',     'Điểm mô phỏng OneShop Gò Vấp — địa chỉ kiểm thử, không tiếp khách thực tế',     'TP. Hồ Chí Minh', 'Gò Vấp',     NULL, '08:00 - 22:00 (mô phỏng)', 'RETAIL_STORE', 'SOUTH', 0, 1, 'ACTIVE'),
    ROW(3, 'OS-QUAN7',     'OneShop Quận 7',     'Điểm mô phỏng OneShop Quận 7 — địa chỉ kiểm thử, không tiếp khách thực tế',     'TP. Hồ Chí Minh', 'Quận 7',     NULL, '08:00 - 22:00 (mô phỏng)', 'RETAIL_STORE', 'SOUTH', 0, 1, 'ACTIVE'),
    ROW(4, 'OS-QUAN10',    'OneShop Quận 10',    'Điểm mô phỏng OneShop Quận 10 — địa chỉ kiểm thử, không tiếp khách thực tế',    'TP. Hồ Chí Minh', 'Quận 10',    NULL, '08:00 - 22:00 (mô phỏng)', 'RETAIL_STORE', 'SOUTH', 0, 1, 'ACTIVE'),
    ROW(5, 'OS-BINHTHANH', 'OneShop Bình Thạnh', 'Điểm mô phỏng OneShop Bình Thạnh — địa chỉ kiểm thử, không tiếp khách thực tế', 'TP. Hồ Chí Minh', 'Bình Thạnh', NULL, '08:00 - 22:00 (mô phỏng)', 'RETAIL_STORE', 'SOUTH', 0, 0, 'INACTIVE'),
    ROW(6, 'WH-HCM',       'Kho Tổng TP.HCM',    'Kho tổng mô phỏng OneShop TP.HCM — địa chỉ kiểm thử, không tiếp khách thực tế',  'TP. Hồ Chí Minh', 'Thủ Đức',    NULL, '00:00 - 24:00 (mô phỏng)', 'WAREHOUSE',    'SOUTH', 1, 0, 'ACTIVE')
) AS src
WHERE @already_loaded = 0;

INSERT INTO staff_store_assignments (assignment_id, user_id, store_id, status)
SELECT * FROM (VALUES
    ROW(1, 2, 1, 'ACTIVE'),
    ROW(2, 3, 2, 'ACTIVE'),
    ROW(3, 4, 3, 'ACTIVE'),
    ROW(4, 5, 4, 'ACTIVE'),
    ROW(5, 6, 5, 'INACTIVE'),
    ROW(6, 13, 6, 'ACTIVE'),
    ROW(7, 14, 6, 'ACTIVE'),
    ROW(8, 15, 1, 'ACTIVE')
) AS src
WHERE @already_loaded = 0;

INSERT INTO categories (category_id, name, description, image_url, image_public_id, status)
SELECT * FROM (VALUES
    ROW(1,  'Kem dưỡng da',               'Danh mục kem dưỡng da',               'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866338/oneshop/seed/products/cerave-cream-340-0f8c8feb0afa.jpg',        NULL, 'ACTIVE'),
    ROW(2,  'Son môi',                    'Danh mục son môi',                    'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866367/oneshop/seed/products/mayb-lifter-003-8bfb4c5d478f.jpg',         NULL, 'ACTIVE'),
    ROW(3,  'Chăm sóc cơ thể',            'Danh mục chăm sóc cơ thể',            'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866350/oneshop/seed/products/bioderma-atoderm-500-fa0eb2e00eaa.jpg',    NULL, 'ACTIVE'),
    ROW(4,  'Sữa rửa mặt',                'Danh mục sữa rửa mặt',                'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866341/oneshop/seed/products/cerave-foam-88-bbf62028b091.jpg',          NULL, 'ACTIVE'),
    ROW(5,  'Tẩy trang',                  'Danh mục tẩy trang',                  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866354/oneshop/seed/products/bioderma-sensibio-250-b2f51c4f12d9.jpg',   NULL, 'ACTIVE'),
    ROW(6,  'Serum & tinh chất',          'Danh mục serum & tinh chất',          'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866409/oneshop/seed/products/os-cosrx-peptide-150-338e3018d36b.jpg',    NULL, 'ACTIVE'),
    ROW(7,  'Kem chống nắng',             'Danh mục kem chống nắng',             'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866412/oneshop/seed/products/os-cosrx-aloe-spf50-50-c5261d821b0d.jpg',  NULL, 'ACTIVE'),
    ROW(8,  'Toner & tẩy tế bào chết',    'Danh mục toner & tẩy tế bào chết',    'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866404/oneshop/seed/products/os-cosrx-bha-100-42916f840f68.jpg',        NULL, 'ACTIVE'),
    ROW(9,  'Kem nền & che khuyết điểm',  'Danh mục kem nền & che khuyết điểm',  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866366/oneshop/seed/products/mayb-concealer-15-35c51e331498.jpg',       NULL, 'ACTIVE'),
    ROW(10, 'Dưỡng môi',                  'Danh mục dưỡng môi',                  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866382/oneshop/seed/products/vaseline-lip-orig-48-b7ba522fa74c.jpg',    NULL, 'ACTIVE')
) AS src
WHERE @already_loaded = 0;

INSERT INTO brands (brand_id, name, description, logo_url, logo_public_id, status)
SELECT * FROM (VALUES
    ROW(1,  'CeraVe',              'Thương hiệu mỹ phẩm CeraVe',              NULL, NULL, 'ACTIVE'),
    ROW(2,  'Cetaphil',            'Thương hiệu mỹ phẩm Cetaphil',            NULL, NULL, 'ACTIVE'),
    ROW(3,  'Bioderma',            'Thương hiệu mỹ phẩm Bioderma',            NULL, NULL, 'ACTIVE'),
    ROW(4,  'La Roche-Posay',      'Thương hiệu mỹ phẩm La Roche-Posay',      NULL, NULL, 'ACTIVE'),
    ROW(5,  'Simple',              'Thương hiệu mỹ phẩm Simple',              NULL, NULL, 'ACTIVE'),
    ROW(6,  'Maybelline New York', 'Thương hiệu mỹ phẩm Maybelline New York', NULL, NULL, 'ACTIVE'),
    ROW(7,  'Vaseline',            'Thương hiệu mỹ phẩm Vaseline',            NULL, NULL, 'ACTIVE'),
    ROW(8,  'Nivea',               'Thương hiệu mỹ phẩm Nivea',               NULL, NULL, 'ACTIVE'),
    ROW(9,  'COSRX',               'Thương hiệu mỹ phẩm COSRX',               NULL, NULL, 'ACTIVE'),
    ROW(10, 'Vichy',               'Thương hiệu mỹ phẩm Vichy',               NULL, NULL, 'ACTIVE'),
    ROW(11, 'Eucerin',             'Thương hiệu mỹ phẩm Eucerin',             NULL, NULL, 'ACTIVE'),
    ROW(12, 'Garnier',             'Thương hiệu mỹ phẩm Garnier',             NULL, NULL, 'ACTIVE')
) AS src
WHERE @already_loaded = 0;

INSERT INTO products (product_id, category_id, brand_id, sku, name, description, price, original_price, status)
SELECT product_id, category_id, brand_id, sku, name, description, price, original_price, status
FROM tmp_expected_products
WHERE @already_loaded = 0;

INSERT INTO product_images (image_id, product_id, image_url, public_id, is_primary, sort_order)
SELECT * FROM (VALUES
    ROW(1,  1,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866338/oneshop/seed/products/cerave-cream-340-0f8c8feb0afa.jpg',          'oneshop/seed/products/cerave-cream-340-0f8c8feb0afa',          1, 0),
    ROW(2,  2,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866339/oneshop/seed/products/cerave-cream-177-e6ccabcbbf90.jpg',          'oneshop/seed/products/cerave-cream-177-e6ccabcbbf90',          1, 0),
    ROW(3,  3,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866341/oneshop/seed/products/cerave-foam-88-bbf62028b091.jpg',            'oneshop/seed/products/cerave-foam-88-bbf62028b091',            1, 0),
    ROW(4,  4,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866343/oneshop/seed/products/cerave-hydra-236-d5ba76a797e3.jpg',          'oneshop/seed/products/cerave-hydra-236-d5ba76a797e3',          1, 0),
    ROW(5,  5,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866345/oneshop/seed/products/cetaphil-cream-453-c949a5dc3d11.jpg',        'oneshop/seed/products/cetaphil-cream-453-c949a5dc3d11',        1, 0),
    ROW(6,  6,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866348/oneshop/seed/products/cetaphil-gentle-473-32551d961195.jpg',       'oneshop/seed/products/cetaphil-gentle-473-32551d961195',       1, 0),
    ROW(7,  7,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866350/oneshop/seed/products/bioderma-atoderm-500-fa0eb2e00eaa.jpg',      'oneshop/seed/products/bioderma-atoderm-500-fa0eb2e00eaa',      1, 0),
    ROW(8,  8,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866352/oneshop/seed/products/bioderma-sebium-pr-30-92af0ed74243.jpg',     'oneshop/seed/products/bioderma-sebium-pr-30-92af0ed74243',     1, 0),
    ROW(9,  9,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866354/oneshop/seed/products/bioderma-sensibio-250-b2f51c4f12d9.jpg',     'oneshop/seed/products/bioderma-sensibio-250-b2f51c4f12d9',     1, 0),
    ROW(10, 10, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866357/oneshop/seed/products/lrp-effaclar-mp-200-9f7c099c91d1.jpg',       'oneshop/seed/products/lrp-effaclar-mp-200-9f7c099c91d1',       1, 0),
    ROW(11, 11, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866359/oneshop/seed/products/simple-purify-150-76a3ad27fd95.jpg',         'oneshop/seed/products/simple-purify-150-76a3ad27fd95',         1, 0),
    ROW(12, 12, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866362/oneshop/seed/products/simple-refresh-150-c17de535cd18.jpg',        'oneshop/seed/products/simple-refresh-150-c17de535cd18',        1, 0),
    ROW(13, 13, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866364/oneshop/seed/products/simple-micellar-150-8f202b5494ea.jpg',       'oneshop/seed/products/simple-micellar-150-8f202b5494ea',       1, 0),
    ROW(14, 14, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866366/oneshop/seed/products/mayb-concealer-15-35c51e331498.jpg',         'oneshop/seed/products/mayb-concealer-15-35c51e331498',         1, 0),
    ROW(15, 15, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866367/oneshop/seed/products/mayb-lifter-003-8bfb4c5d478f.jpg',          'oneshop/seed/products/mayb-lifter-003-8bfb4c5d478f',          1, 0),
    ROW(16, 16, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866371/oneshop/seed/products/mayb-matteink-15-52346ab0c43d.jpg',         'oneshop/seed/products/mayb-matteink-15-52346ab0c43d',         1, 0),
    ROW(17, 17, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866373/oneshop/seed/products/mayb-matteink-20-f2e139788b15.jpg',         'oneshop/seed/products/mayb-matteink-20-f2e139788b15',         1, 0),
    ROW(18, 18, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866375/oneshop/seed/products/mayb-matteink-65-d32fb3080da5.jpg',         'oneshop/seed/products/mayb-matteink-65-d32fb3080da5',         1, 0),
    ROW(19, 19, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866377/oneshop/seed/products/mayb-ss30h-110-44e562d1669b.jpg',           'oneshop/seed/products/mayb-ss30h-110-44e562d1669b',           1, 0),
    ROW(20, 20, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866379/oneshop/seed/products/vaseline-lip-rosy-7-c2d1fd82d038.jpg',      'oneshop/seed/products/vaseline-lip-rosy-7-c2d1fd82d038',      1, 0),
    ROW(21, 21, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866382/oneshop/seed/products/vaseline-lip-orig-48-b7ba522fa74c.jpg',     'oneshop/seed/products/vaseline-lip-orig-48-b7ba522fa74c',     1, 0),
    ROW(22, 22, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866384/oneshop/seed/products/vaseline-lip-aloe-48-af4281876379.jpg',     'oneshop/seed/products/vaseline-lip-aloe-48-af4281876379',     1, 0),
    ROW(23, 23, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866386/oneshop/seed/products/vaseline-lip-cocoa-48-610615414556.jpg',    'oneshop/seed/products/vaseline-lip-cocoa-48-610615414556',    1, 0),
    ROW(24, 24, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866389/oneshop/seed/products/vaseline-lip-rosy-48-da20a0f42eac.jpg',     'oneshop/seed/products/vaseline-lip-rosy-48-da20a0f42eac',     1, 0),
    ROW(25, 25, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866391/oneshop/seed/products/vaseline-jelly-cocoa-100-3b100652e812.jpg', 'oneshop/seed/products/vaseline-jelly-cocoa-100-3b100652e812', 1, 0),
    ROW(26, 26, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866393/oneshop/seed/products/vaseline-jelly-orig-100-df696bfe2ddc.jpg',  'oneshop/seed/products/vaseline-jelly-orig-100-df696bfe2ddc',  1, 0),
    ROW(27, 27, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866397/oneshop/seed/products/nivea-creme-150-18c9d8324ace.jpg',          'oneshop/seed/products/nivea-creme-150-18c9d8324ace',          1, 0),
    ROW(28, 28, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866401/oneshop/seed/products/os-cosrx-lowph-150-76371a76a822.jpg',       'oneshop/seed/products/os-cosrx-lowph-150-76371a76a822',       1, 0),
    ROW(29, 29, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866404/oneshop/seed/products/os-cosrx-bha-100-42916f840f68.jpg',         'oneshop/seed/products/os-cosrx-bha-100-42916f840f68',         1, 0),
    ROW(30, 30, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866407/oneshop/seed/products/os-cosrx-toner-c-150-c5c5e74e35b8.jpg',     'oneshop/seed/products/os-cosrx-toner-c-150-c5c5e74e35b8',     1, 0),
    ROW(31, 31, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866409/oneshop/seed/products/os-cosrx-peptide-150-338e3018d36b.jpg',     'oneshop/seed/products/os-cosrx-peptide-150-338e3018d36b',     1, 0),
    ROW(32, 32, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866412/oneshop/seed/products/os-cosrx-aloe-spf50-50-c5261d821b0d.jpg',  'oneshop/seed/products/os-cosrx-aloe-spf50-50-c5261d821b0d',  1, 0),
    ROW(33, 33, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866414/oneshop/seed/products/os-cosrx-ultralight-50-262b3aff6011.jpg',  'oneshop/seed/products/os-cosrx-ultralight-50-262b3aff6011',  1, 0),
    ROW(34, 34, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866416/oneshop/seed/products/os-vichy-m89-50-fcb3095cf4c8.jpg',         'oneshop/seed/products/os-vichy-m89-50-fcb3095cf4c8',         1, 0),
    ROW(35, 35, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866419/oneshop/seed/products/os-vichy-normaderm-200-03d83c996e83.jpg',  'oneshop/seed/products/os-vichy-normaderm-200-03d83c996e83',  1, 0),
    ROW(36, 36, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866423/oneshop/seed/products/os-vichy-normaderm-400-90ae81e3e2f1.jpg',  'oneshop/seed/products/os-vichy-normaderm-400-90ae81e3e2f1',  1, 0),
    ROW(37, 37, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866426/oneshop/seed/products/os-eucerin-oilcontrol-50-148a2ff7f7cb.jpg', 'oneshop/seed/products/os-eucerin-oilcontrol-50-148a2ff7f7cb', 1, 0),
    ROW(38, 38, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866428/oneshop/seed/products/os-garnier-micellar-pink-400-0f8e71320c3c.jpg', 'oneshop/seed/products/os-garnier-micellar-pink-400-0f8e71320c3c', 1, 0),
    ROW(39, 39, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866430/oneshop/seed/products/os-garnier-oilinfused-400-6ddf55775f22.jpg', 'oneshop/seed/products/os-garnier-oilinfused-400-6ddf55775f22', 1, 0),
    ROW(40, 40, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792866434/oneshop/seed/products/os-bioderma-sebium-500-ea96b99187ec.jpg', 'oneshop/seed/products/os-bioderma-sebium-500-ea96b99187ec', 1, 0)
) AS src
WHERE @already_loaded = 0;

INSERT INTO store_products (store_product_id, store_id, product_id, price, quantity, reserved_quantity, status)
SELECT * FROM (VALUES
    ROW(1, 1, 1, NULL, 26, 0, 'ACTIVE'),
    ROW(2,   2, 1,  NULL, 37, 0, 'ACTIVE'),
    ROW(3,   3, 1,  NULL, 48, 0, 'ACTIVE'),
    ROW(4,   1, 2,  NULL, 33, 0, 'ACTIVE'),
    ROW(5,   1, 3,  NULL, 40, 0, 'ACTIVE'),
    ROW(6,   2, 3,  NULL, 51, 0, 'ACTIVE'),
    ROW(7,   3, 3,  NULL, 9,  0, 'ACTIVE'),
    ROW(8,   4, 3,  NULL, 20, 0, 'ACTIVE'),
    ROW(9,   5, 3,  NULL, 31, 0, 'INACTIVE'),
    ROW(10,  1, 4,  NULL, 47, 0, 'ACTIVE'),
    ROW(11,  2, 4,  NULL, 58, 0, 'ACTIVE'),
    ROW(12,  3, 4,  NULL, 16, 0, 'ACTIVE'),
    ROW(13,  4, 4,  NULL, 27, 0, 'ACTIVE'),
    ROW(14,  5, 4,  NULL, 38, 0, 'INACTIVE'),
    ROW(15,  1, 5,  NULL, 54, 0, 'ACTIVE'),
    ROW(16,  2, 5,  NULL, 12, 0, 'ACTIVE'),
    ROW(17,  3, 5,  NULL, 23, 0, 'ACTIVE'),
    ROW(18,  1, 6,  NULL, 8,  0, 'ACTIVE'),
    ROW(19,  2, 6,  NULL, 19, 0, 'ACTIVE'),
    ROW(20,  3, 6,  NULL, 30, 0, 'ACTIVE'),
    ROW(21,  4, 6,  NULL, 41, 0, 'ACTIVE'),
    ROW(22,  5, 6,  NULL, 52, 0, 'INACTIVE'),
    ROW(23,  1, 7,  NULL, 15, 0, 'ACTIVE'),
    ROW(24,  2, 7,  NULL, 26, 0, 'ACTIVE'),
    ROW(25,  3, 7,  NULL, 2,  0, 'ACTIVE'),
    ROW(26,  1, 8,  NULL, 22, 0, 'ACTIVE'),
    ROW(27,  2, 8,  NULL, 33, 0, 'ACTIVE'),
    ROW(28,  3, 8,  NULL, 44, 0, 'ACTIVE'),
    ROW(29,  2, 9,  NULL, 40, 0, 'ACTIVE'),
    ROW(30,  1, 10, NULL, 36, 0, 'ACTIVE'),
    ROW(31,  2, 10, NULL, 47, 0, 'ACTIVE'),
    ROW(32,  3, 10, NULL, 58, 0, 'ACTIVE'),
    ROW(33,  4, 10, NULL, 16, 0, 'ACTIVE'),
    ROW(34,  5, 10, NULL, 27, 0, 'INACTIVE'),
    ROW(35,  1, 11, NULL, 43, 0, 'ACTIVE'),
    ROW(36,  2, 11, NULL, 54, 0, 'ACTIVE'),
    ROW(37,  3, 11, NULL, 12, 0, 'ACTIVE'),
    ROW(38,  4, 11, NULL, 23, 0, 'ACTIVE'),
    ROW(39,  5, 11, NULL, 34, 0, 'INACTIVE'),
    ROW(40,  1, 12, NULL, 50, 0, 'ACTIVE'),
    ROW(41,  2, 12, NULL, 8,  0, 'ACTIVE'),
    ROW(42,  3, 12, NULL, 19, 0, 'ACTIVE'),
    ROW(43,  4, 12, NULL, 30, 0, 'ACTIVE'),
    ROW(44,  5, 12, NULL, 41, 0, 'INACTIVE'),
    ROW(45,  1, 14, NULL, 11, 0, 'ACTIVE'),
    ROW(46,  2, 14, NULL, 22, 0, 'ACTIVE'),
    ROW(47,  3, 14, NULL, 2,  0, 'ACTIVE'),
    ROW(48,  1, 15, NULL, 18, 0, 'ACTIVE'),
    ROW(49,  2, 15, NULL, 29, 0, 'ACTIVE'),
    ROW(50,  3, 15, NULL, 40, 0, 'ACTIVE'),
    ROW(51,  4, 15, NULL, 51, 0, 'ACTIVE'),
    ROW(52,  5, 15, NULL, 9,  0, 'INACTIVE'),
    ROW(53,  1, 16, NULL, 25, 0, 'ACTIVE'),
    ROW(54,  2, 16, NULL, 36, 0, 'ACTIVE'),
    ROW(55,  3, 16, NULL, 47, 0, 'ACTIVE'),
    ROW(56,  1, 17, NULL, 32, 0, 'ACTIVE'),
    ROW(57,  2, 17, NULL, 43, 0, 'ACTIVE'),
    ROW(58,  3, 17, NULL, 54, 0, 'ACTIVE'),
    ROW(59,  1, 18, NULL, 39, 0, 'ACTIVE'),
    ROW(60,  2, 18, NULL, 50, 0, 'ACTIVE'),
    ROW(61,  3, 18, NULL, 8,  0, 'ACTIVE'),
    ROW(62,  4, 18, NULL, 19, 0, 'ACTIVE'),
    ROW(63,  5, 18, NULL, 30, 0, 'INACTIVE'),
    ROW(64,  1, 19, NULL, 0,  0, 'ACTIVE'),
    ROW(65,  2, 19, NULL, 0,  0, 'ACTIVE'),
    ROW(66,  3, 19, NULL, 0,  0, 'ACTIVE'),
    ROW(67,  1, 20, NULL, 0,  0, 'INACTIVE'),
    ROW(68,  2, 20, NULL, 0,  0, 'INACTIVE'),
    ROW(69,  3, 20, NULL, 0,  0, 'INACTIVE'),
    ROW(70,  4, 20, NULL, 0,  0, 'INACTIVE'),
    ROW(71,  5, 20, NULL, 0,  0, 'INACTIVE'),
    ROW(72,  1, 21, NULL, 60, 0, 'ACTIVE'),
    ROW(73,  2, 21, NULL, 18, 0, 'ACTIVE'),
    ROW(74,  3, 21, NULL, 2,  0, 'ACTIVE'),
    ROW(75,  4, 21, NULL, 40, 0, 'ACTIVE'),
    ROW(76,  5, 21, NULL, 51, 0, 'INACTIVE'),
    ROW(77,  1, 22, NULL, 14, 0, 'ACTIVE'),
    ROW(78,  2, 22, NULL, 25, 0, 'ACTIVE'),
    ROW(79,  3, 22, NULL, 36, 0, 'ACTIVE'),
    ROW(80,  4, 22, NULL, 47, 0, 'ACTIVE'),
    ROW(81,  5, 22, NULL, 58, 0, 'INACTIVE'),
    ROW(82,  1, 23, NULL, 21, 0, 'ACTIVE'),
    ROW(83,  2, 23, NULL, 32, 0, 'ACTIVE'),
    ROW(84,  3, 23, NULL, 43, 0, 'ACTIVE'),
    ROW(85,  4, 23, NULL, 54, 0, 'ACTIVE'),
    ROW(86,  5, 23, NULL, 12, 0, 'INACTIVE'),
    ROW(87,  1, 24, NULL, 28, 0, 'ACTIVE'),
    ROW(88,  2, 24, NULL, 39, 0, 'ACTIVE'),
    ROW(89,  3, 24, NULL, 50, 0, 'ACTIVE'),
    ROW(90,  4, 24, NULL, 8,  0, 'ACTIVE'),
    ROW(91,  5, 24, NULL, 19, 0, 'INACTIVE'),
    ROW(92,  1, 25, NULL, 35, 0, 'ACTIVE'),
    ROW(93,  2, 25, NULL, 46, 0, 'ACTIVE'),
    ROW(94,  3, 25, NULL, 57, 0, 'ACTIVE'),
    ROW(95,  1, 26, NULL, 42, 0, 'ACTIVE'),
    ROW(96,  2, 26, NULL, 53, 0, 'ACTIVE'),
    ROW(97,  3, 26, NULL, 11, 0, 'ACTIVE'),
    ROW(98,  3, 27, NULL, 18, 0, 'ACTIVE'),
    ROW(99,  1, 28, NULL, 56, 0, 'ACTIVE'),
    ROW(100, 2, 28, NULL, 14, 0, 'ACTIVE'),
    ROW(101, 3, 28, NULL, 2,  0, 'ACTIVE'),
    ROW(102, 4, 28, NULL, 36, 0, 'ACTIVE'),
    ROW(103, 5, 28, NULL, 47, 0, 'INACTIVE'),
    ROW(104, 2, 29, NULL, 1,  0, 'ACTIVE'),
    ROW(105, 1, 30, NULL, 17, 0, 'ACTIVE'),
    ROW(106, 2, 30, NULL, 28, 0, 'ACTIVE'),
    ROW(107, 3, 30, NULL, 39, 0, 'ACTIVE'),
    ROW(108, 4, 30, NULL, 50, 0, 'ACTIVE'),
    ROW(109, 5, 30, NULL, 8,  0, 'INACTIVE'),
    ROW(110, 1, 31, NULL, 24, 0, 'ACTIVE'),
    ROW(111, 2, 31, NULL, 35, 0, 'ACTIVE'),
    ROW(112, 3, 31, NULL, 46, 0, 'ACTIVE'),
    ROW(113, 1, 32, NULL, 31, 0, 'ACTIVE'),
    ROW(114, 2, 32, NULL, 42, 0, 'ACTIVE'),
    ROW(115, 3, 32, NULL, 53, 0, 'ACTIVE'),
    ROW(116, 1, 33, NULL, 38, 0, 'ACTIVE'),
    ROW(117, 2, 33, NULL, 49, 0, 'ACTIVE'),
    ROW(118, 3, 33, NULL, 60, 0, 'ACTIVE'),
    ROW(119, 4, 33, NULL, 18, 0, 'ACTIVE'),
    ROW(120, 5, 33, NULL, 29, 0, 'INACTIVE'),
    ROW(121, 1, 34, NULL, 45, 0, 'ACTIVE'),
    ROW(122, 2, 34, NULL, 56, 0, 'ACTIVE'),
    ROW(123, 3, 34, NULL, 14, 0, 'ACTIVE'),
    ROW(124, 1, 35, NULL, 52, 0, 'ACTIVE'),
    ROW(125, 2, 35, NULL, 10, 0, 'ACTIVE'),
    ROW(126, 3, 35, NULL, 2,  0, 'ACTIVE'),
    ROW(127, 4, 35, NULL, 32, 0, 'ACTIVE'),
    ROW(128, 5, 35, NULL, 43, 0, 'INACTIVE'),
    ROW(129, 1, 36, NULL, 59, 0, 'ACTIVE'),
    ROW(130, 2, 36, NULL, 17, 0, 'ACTIVE'),
    ROW(131, 3, 36, NULL, 28, 0, 'ACTIVE'),
    ROW(132, 4, 36, NULL, 39, 0, 'ACTIVE'),
    ROW(133, 5, 36, NULL, 50, 0, 'INACTIVE'),
    ROW(134, 1, 37, NULL, 13, 0, 'ACTIVE'),
    ROW(135, 2, 37, NULL, 24, 0, 'ACTIVE'),
    ROW(136, 3, 37, NULL, 35, 0, 'ACTIVE'),
    ROW(137, 1, 38, NULL, 20, 0, 'ACTIVE'),
    ROW(138, 2, 38, NULL, 31, 0, 'ACTIVE'),
    ROW(139, 3, 38, NULL, 42, 0, 'ACTIVE'),
    ROW(140, 4, 38, NULL, 53, 0, 'ACTIVE'),
    ROW(141, 5, 38, NULL, 11, 0, 'INACTIVE'),
    ROW(142, 1, 39, NULL, 27, 0, 'ACTIVE'),
    ROW(143, 2, 39, NULL, 38, 0, 'ACTIVE'),
    ROW(144, 3, 39, NULL, 49, 0, 'ACTIVE'),
    ROW(145, 4, 39, NULL, 60, 0, 'ACTIVE'),
    ROW(146, 5, 39, NULL, 18, 0, 'INACTIVE'),
    ROW(147, 1, 40, NULL, 34, 0, 'ACTIVE'),
    ROW(148, 2, 40, NULL, 45, 0, 'ACTIVE'),
    ROW(149, 3, 40, NULL, 56, 0, 'ACTIVE'),
    ROW(150, 4, 40, NULL, 14, 0, 'ACTIVE'),
    ROW(151, 5, 40, NULL, 25, 0, 'INACTIVE'),
    ROW(152, 6, 1,  NULL, 100, 0, 'ACTIVE'),
    ROW(153, 6, 2,  NULL, 100, 0, 'ACTIVE'),
    ROW(154, 6, 3,  NULL, 100, 0, 'ACTIVE'),
    ROW(155, 6, 4,  NULL, 100, 0, 'ACTIVE'),
    ROW(156, 6, 5,  NULL, 100, 0, 'ACTIVE'),
    ROW(157, 6, 6,  NULL, 100, 0, 'ACTIVE'),
    ROW(158, 6, 7,  NULL, 100, 0, 'ACTIVE'),
    ROW(159, 6, 8,  NULL, 100, 0, 'ACTIVE'),
    ROW(160, 6, 9,  NULL, 100, 0, 'ACTIVE'),
    ROW(161, 6, 10, NULL, 100, 0, 'ACTIVE'),
    ROW(162, 6, 11, NULL, 100, 0, 'ACTIVE'),
    ROW(163, 6, 12, NULL, 100, 0, 'ACTIVE'),
    ROW(164, 6, 14, NULL, 100, 0, 'ACTIVE'),
    ROW(165, 6, 15, NULL, 100, 0, 'ACTIVE'),
    ROW(166, 6, 16, NULL, 100, 0, 'ACTIVE'),
    ROW(167, 6, 17, NULL, 100, 0, 'ACTIVE'),
    ROW(168, 6, 18, NULL, 100, 0, 'ACTIVE'),
    ROW(169, 6, 21, NULL, 100, 0, 'ACTIVE'),
    ROW(170, 6, 22, NULL, 100, 0, 'ACTIVE'),
    ROW(171, 6, 23, NULL, 100, 0, 'ACTIVE'),
    ROW(172, 6, 24, NULL, 100, 0, 'ACTIVE'),
    ROW(173, 6, 25, NULL, 100, 0, 'ACTIVE'),
    ROW(174, 6, 26, NULL, 100, 0, 'ACTIVE'),
    ROW(175, 6, 27, NULL, 100, 0, 'ACTIVE'),
    ROW(176, 6, 28, NULL, 100, 0, 'ACTIVE'),
    ROW(177, 6, 29, NULL, 100, 0, 'ACTIVE'),
    ROW(178, 6, 30, NULL, 100, 0, 'ACTIVE'),
    ROW(179, 6, 31, NULL, 100, 0, 'ACTIVE'),
    ROW(180, 6, 32, NULL, 100, 0, 'ACTIVE'),
    ROW(181, 6, 33, NULL, 100, 0, 'ACTIVE'),
    ROW(182, 6, 34, NULL, 100, 0, 'ACTIVE'),
    ROW(183, 6, 35, NULL, 100, 0, 'ACTIVE'),
    ROW(184, 6, 36, NULL, 100, 0, 'ACTIVE'),
    ROW(185, 6, 37, NULL, 100, 0, 'ACTIVE'),
    ROW(186, 6, 38, NULL, 100, 0, 'ACTIVE'),
    ROW(187, 6, 39, NULL, 100, 0, 'ACTIVE'),
    ROW(188, 6, 40, NULL, 100, 0, 'ACTIVE')
) AS src
WHERE @already_loaded = 0;

/* D2 FEFO: the central warehouse holds two SEALED lots per SKU (60 + 40 = quantity); the nearer expiry ships first.
   Retail branches keep lot-less stock (legacy behaviour is retained for SKUs without lots). */
INSERT INTO store_product_batches (store_product_id, lot_no, expiry_date, qty, batch_condition)
SELECT sp.store_product_id, CONCAT('LOT-A-', LPAD(sp.product_id, 3, '0')), CURRENT_DATE + INTERVAL 14 MONTH, 60, 'SEALED'
FROM store_products sp WHERE sp.store_id = 6 AND sp.quantity = 100 AND @already_loaded = 0;
INSERT INTO store_product_batches (store_product_id, lot_no, expiry_date, qty, batch_condition)
SELECT sp.store_product_id, CONCAT('LOT-B-', LPAD(sp.product_id, 3, '0')), CURRENT_DATE + INTERVAL 24 MONTH, 40, 'SEALED'
FROM store_products sp WHERE sp.store_id = 6 AND sp.quantity = 100 AND @already_loaded = 0;

INSERT INTO inventory_movements (store_product_id, type, quantity_change, quantity_before, quantity_after, staff_id, note)
SELECT store_product_id, 'STOCK_ADJUST', quantity, 0, quantity, 1, '[Dữ liệu mô phỏng] Nhập tồn đầu kỳ seed đã kiểm tra.'
FROM store_products
WHERE quantity > 0 AND @already_loaded = 0;

INSERT INTO customer_addresses (address_id, user_id, receiver_name, receiver_phone, address_line, is_default, province_code, district_code, ward_code)
SELECT src.*, '79', '769', '26815' FROM (VALUES
    ROW(1,  7,  'Nguyễn Thị Lan Anh', '0900000001', 'Khu giao nhận mô phỏng OneShop, Phường Thủ Đức, TP. Hồ Chí Minh, Việt Nam', 1),
    ROW(2,  8,  'Trần Minh Khôi',     '0900000002', 'Khu giao nhận mô phỏng OneShop, Phường Thủ Đức, TP. Hồ Chí Minh, Việt Nam', 1),
    ROW(3,  9,  'Lê Phương Thảo',     '0900000003', 'Khu giao nhận mô phỏng OneShop, Phường Thủ Đức, TP. Hồ Chí Minh, Việt Nam', 1),
    ROW(4,  10, 'Phạm Gia Huy',       '0900000004', 'Khu giao nhận mô phỏng OneShop, Phường Thủ Đức, TP. Hồ Chí Minh, Việt Nam', 1),
    ROW(5,  11, 'Hoàng Thu Trang',    '0900000005', 'Khu giao nhận mô phỏng OneShop, Phường Thủ Đức, TP. Hồ Chí Minh, Việt Nam', 1),
    ROW(6,  12, 'Vũ Quang Đạt',       '0900000006', 'Khu giao nhận mô phỏng OneShop, Phường Thủ Đức, TP. Hồ Chí Minh, Việt Nam', 1)
) AS src
WHERE @already_loaded = 0;

INSERT INTO promotions (code, name, description, discount_type, discount_value, max_discount_amount, min_order_amount, usage_limit, used_count, per_user_limit, start_at, end_at, status)
SELECT 'DEMO10', 'Ưu đãi demo 10%', '[Dữ liệu mô phỏng] Kiểm thử mã ưu đãi.', 'PERCENT', 10, 50000, 200000, 100, 0, 2,
       CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY, CURRENT_TIMESTAMP(6) + INTERVAL 60 DAY, 'ACTIVE'
WHERE @already_loaded = 0;

COMMIT;

DROP TEMPORARY TABLE IF EXISTS tmp_expected_products;

SELECT IF(@already_loaded = 1,
          'Demo catalog already loaded; no duplicate records created.',
          'Demo catalog, licensed images, demo accounts and opening inventory loaded. Orders are created separately through the application services (profile demo-seed).') AS demo_seed_status;
