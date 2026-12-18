/* =============================================================================
   OneShop V3 - test_fixture_seed.sql (MySQL 8 test fixture)

   Du lieu THAT: ten san pham, thuong hieu, dung tich, mau/shade, gia tham khao (kem URL nguon va ngay xac minh 20/10/2026)
   va anh bao bi (anh CC BY-SA 3.0 cua Open Beauty Facts, da tai len Cloudinary). Nguon va ghi cong: docs/seed/.
   Du lieu MO PHONG (khong phai so lieu cua nha ban le that): ton kho tung chi nhanh (store_products), 6 chi nhanh,
   tai khoan, don hang, thanh toan (cong Mock), hoan tien mo phong, bien dong kho, review va phan hoi.
   Review/phan hoi mau duoc danh dau "[Du lieu mo phong]"; khong phai danh gia cua khach hang that.

   Bao gom: 8 Brands, 4 Categories, 27 SKU (products.price la gia online thong nhat), 6 Stores,
   ton kho da chi nhanh phu 8 kich ban (A -> H), 8 Don hang mau (Online 1/2/3 Store, Store Pickup, COD, Cancelled + Simulated
   Refund, Pending Payment) voi Fulfillment, lich su, InventoryMovement va Payment nhat quan.
   Chi chay tren database trong moi tao bang 01_schema.sql. Script khong DROP/CREATE/USE database.
   ========================================================================== */
SET NAMES utf8mb4;

SELECT CASE
    WHEN NOT EXISTS (SELECT 1 FROM roles)
     AND NOT EXISTS (SELECT 1 FROM users)
     AND NOT EXISTS (SELECT 1 FROM stores)
     AND NOT EXISTS (SELECT 1 FROM products)
     AND NOT EXISTS (SELECT 1 FROM orders)
     AND NOT EXISTS (SELECT 1 FROM promotions)
    THEN 'OK'
    ELSE (SELECT 'Seed refuses a non-empty database. Create a new database for a fresh install.' UNION ALL SELECT 'abort')
END AS check_empty_database;

START TRANSACTION;

/* ============================================================================
   1. roles
   ========================================================================== */
INSERT INTO roles (role_id, name, description) VALUES
 (1, 'CUSTOMER',          'Khách hàng mua sắm'),
 (2, 'STORE_STAFF',       'Nhân viên chi nhánh cửa hàng (tiếp nhận đơn nhận tại cửa hàng)'),
 (3, 'ADMIN',             'Quản trị viên hệ thống toàn chuỗi'),
 (4, 'WAREHOUSE_MANAGER', 'Quản lý kho tổng'),
 (5, 'WAREHOUSE_STAFF',   'Nhân viên kho tổng'),
 (6, 'STORE_MANAGER',     'Quản lý chi nhánh cửa hàng'),
 (7, 'CS_AGENT',          'Chăm sóc khách hàng (dự kiến P2, chưa kích hoạt)');

/* ============================================================================
   2. users (Mat khau mac dinh cho tat ca tai khoan: OneShop@123)
   ========================================================================== */
INSERT INTO users (user_id, role_id, email, user_name, password_hash, full_name, phone, status) VALUES
 (1,  3, 'admin@example.com',          'admin',          '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Quản Trị Viên OneShop',        '0900000001', 'ACTIVE'),
 (2,  2, 'staff.thuduc@example.com',   'staff_thuduc',   '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Nguyễn Văn An (Thủ Đức)',     '0900000002', 'ACTIVE'),
 (3,  2, 'staff.govap@example.com',    'staff_govap',    '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Trần Thị Bình (Gò Vấp)',      '0900000003', 'ACTIVE'),
 (4,  2, 'staff.quan7@example.com',    'staff_quan7',    '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Lê Minh Châu (Quận 7)',       '0900000004', 'ACTIVE'),
 (5,  2, 'staff.quan10@example.com',   'staff_quan10',   '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Võ Hoài Dung (Quận 10)',      '0900000005', 'ACTIVE'),
 (6,  2, 'staff.hoankiem@example.com', 'staff_hoankiem', '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Hoàng Tuấn Kiệt (Hoàn Kiếm)', '0900000006', 'ACTIVE'),
 (7,  1, 'khachhang1@example.com',     'khachhang1',     '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Phạm Thu Hà',                 '0911111111', 'ACTIVE'),
 (8,  1, 'khachhang2@example.com',     'khachhang2',     '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Đặng Quốc Khánh',             '0922222222', 'ACTIVE'),
 (9,  1, 'khachhang3@example.com',     'khachhang3',     '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Lê Hoàng Nam',                '0933333333', 'ACTIVE'),
 (10, 1, 'khachhang4@example.com',     'khachhang4',     '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Trần Thị Mai',                '0944444444', 'ACTIVE'),
 (11, 5, 'staff.whhcm@example.com',    'staff_whhcm',    '$2a$10$xEjHDcYoM7aBZJf/2Hm.ZO3NPCKEr93cG2fro4NH5CrMY2NP6ScvW', 'Nguyễn Minh Kho (Kho Tổng HCM)', '0900000007', 'ACTIVE');

/* ============================================================================
   3. customer_addresses
   ========================================================================== */
INSERT INTO shipping_regions (region_code, fee, free_shipping_threshold) VALUES
    ('SOUTH', 30000, 500000), ('CENTRAL', 35000, 700000), ('NORTH', 40000, 800000);
INSERT INTO customer_addresses (address_id, user_id, receiver_name, receiver_phone, address_line, is_default, province_code, district_code, ward_code) VALUES
 (1, 7,  'Phạm Thu Hà',     '0911111111', '12 Võ Văn Ngân', 1, '79', '769', '26815'),
 (2, 7,  'Phạm Thu Hà',     '0911111111', '88 Nguyễn Đình Chiểu', 0, '79', '760', '26737'),
 (3, 8,  'Đặng Quốc Khánh', '0922222222', '45 Quang Trung', 1, '79', '764', '26884'),
 (4, 9,  'Lê Hoàng Nam',    '0933333333', '303 Nguyễn Thị Thập', 1, '79', '778', '27490'),
 (5, 10, 'Trần Thị Mai',    '0944444444', '15 Hàng Khay', 1, '01', '002', '00079');

/* ============================================================================
   4. stores
   ========================================================================== */
INSERT INTO stores (store_id, code, name, address, province_city, area, phone, opening_hours, store_type, shipping_region, delivery_enabled, pickup_enabled, status) VALUES
 (1, 'OS-THUDUC',   'OneShop Thủ Đức',   '101 Võ Văn Ngân, P. Linh Chiểu, TP. Thủ Đức', 'TP. Hồ Chí Minh', 'Thủ Đức',   '02811110001', '08:00 - 22:00 hằng ngày', 'RETAIL_STORE', 'SOUTH',   1, 1, 'ACTIVE'),
 (2, 'OS-GOVAP',    'OneShop Gò Vấp',    '202 Quang Trung, P.10, Q. Gò Vấp',             'TP. Hồ Chí Minh', 'Gò Vấp',    '02811110002', '08:00 - 22:00 hằng ngày', 'RETAIL_STORE', 'SOUTH',   1, 1, 'ACTIVE'),
 (3, 'OS-QUAN7',    'OneShop Quận 7',    '303 Nguyễn Thị Thập, P. Tân Phong, Q.7',       'TP. Hồ Chí Minh', 'Quận 7',    '02811110003', '09:00 - 22:00 hằng ngày', 'RETAIL_STORE', 'SOUTH',   1, 1, 'ACTIVE'),
 (4, 'OS-QUAN10',   'OneShop Quận 10',   '404 Ba Tháng Hai, P.12, Q.10',                 'TP. Hồ Chí Minh', 'Quận 10',   '02811110004', '09:00 - 21:30 hằng ngày', 'RETAIL_STORE', 'SOUTH',   0, 1, 'ACTIVE'),  -- Pickup only (Kich ban H)
 (5, 'OS-HAICHAU',  'OneShop Hải Châu',  '505 Nguyễn Văn Linh, Q. Hải Châu',             'Đà Nẵng',         'Hải Châu',  '02361110005', '08:30 - 21:30 hằng ngày', 'RETAIL_STORE', 'CENTRAL', 1, 1, 'INACTIVE'),-- Tam ngung (Kich ban G)
 (6, 'OS-HOANKIEM', 'OneShop Hoàn Kiếm', '606 Tràng Tiền, Q. Hoàn Kiếm',                 'Hà Nội',          'Hoàn Kiếm', '02411110006', '08:30 - 22:00 hằng ngày', 'RETAIL_STORE', 'NORTH',   1, 0, 'ACTIVE'),  -- Delivery only (Kich ban H)
 (7, 'WH-HCM',      'Kho Tổng TP.HCM',   'Lô E2, Khu Công Nghệ Cao, TP. Thủ Đức',        'TP. Hồ Chí Minh', 'Thủ Đức',   '02811110099', '00:00 - 24:00 (Kho tổng)','WAREHOUSE',    'SOUTH',   1, 0, 'ACTIVE');  -- Central warehouse

/* ============================================================================
   5. staff_store_assignments
   ========================================================================== */
INSERT INTO staff_store_assignments (assignment_id, user_id, store_id, status) VALUES
 (1, 2, 1, 'ACTIVE'),
 (2, 3, 2, 'ACTIVE'),
 (3, 4, 3, 'ACTIVE'),
 (4, 5, 4, 'ACTIVE'),
 (5, 6, 6, 'ACTIVE'),
 (6, 11, 7, 'ACTIVE');

/* ============================================================================
   6. categories
   ========================================================================== */
INSERT INTO categories (category_id, name, description, image_url, image_public_id, status) VALUES
 (1, 'Chăm sóc da',          'Kem dưỡng, tinh chất và chăm sóc da mặt',      '/images/site/categories/category-skincare.webp', NULL, 'ACTIVE'),
 (2, 'Trang điểm',           'Son, kem nền, kem che khuyết điểm',            '/images/site/categories/category-placeholder.svg', NULL, 'ACTIVE'), -- original local placeholder; no live Cloudinary ownership/reference implied
 (3, 'Chăm sóc cơ thể',      'Kem dưỡng thể, sáp dưỡng ẩm',                  'https://res.cloudinary.com/dfyfpuguj/image/upload/v1791803739/oneshop/seed/categories/cham-soc-co-the.jpg',       'oneshop/seed/categories/cham-soc-co-the',       'ACTIVE'),
 (4, 'Tẩy trang & làm sạch', 'Sữa rửa mặt, gel rửa mặt, nước tẩy trang',     'https://res.cloudinary.com/dfyfpuguj/image/upload/v1791803745/oneshop/seed/categories/tay-trang-va-lam-sach.jpg', 'oneshop/seed/categories/tay-trang-va-lam-sach', 'ACTIVE');

/* ============================================================================
   7. brands
   ========================================================================== */
INSERT INTO brands (brand_id, name, description, logo_url, logo_public_id, status) VALUES
 (1, 'CeraVe',              'Thương hiệu chăm sóc da',           NULL, NULL, 'ACTIVE'),
 (2, 'Cetaphil',            'Thương hiệu chăm sóc da',           NULL, NULL, 'ACTIVE'),
 (3, 'Bioderma',            'Thương hiệu dược mỹ phẩm',          NULL, NULL, 'ACTIVE'),
 (4, 'La Roche-Posay',      'Thương hiệu dược mỹ phẩm',          NULL, NULL, 'ACTIVE'),
 (5, 'Simple',              'Thương hiệu chăm sóc da',           NULL, NULL, 'ACTIVE'),
 (6, 'Maybelline New York', 'Thương hiệu trang điểm',            NULL, NULL, 'ACTIVE'),
 (7, 'Vaseline',            'Thương hiệu sáp dưỡng ẩm và dưỡng môi', NULL, NULL, 'ACTIVE'),
 (8, 'Nivea',               'Thương hiệu chăm sóc da và cơ thể', NULL, NULL, 'ACTIVE');

/* ============================================================================
   8. products
   ========================================================================== */
INSERT INTO products (product_id, category_id, brand_id, sku, name, description, price, original_price, status) VALUES
 (1,  1, 1, 'CERAVE-CREAM-340',       'Kem dưỡng ẩm CeraVe Moisturising Cream 340g',                    'Kem dưỡng ẩm CeraVe Moisturising Cream dung tích 340g. Theo nhãn bao bì: dành cho da thường đến da khô, chứa 3 ceramide thiết yếu.',                                            450000, NULL, 'ACTIVE'),
 (2,  1, 1, 'CERAVE-CREAM-177',       'Kem dưỡng ẩm CeraVe Moisturising Cream 177ml',                   'Kem dưỡng ẩm CeraVe Moisturising Cream dạng tuýp 177ml. Theo nhãn bao bì: dành cho da khô đến rất khô, chứa 3 ceramide thiết yếu và hyaluronic acid, không mùi.',            370000, NULL, 'ACTIVE'),
 (3,  4, 1, 'CERAVE-FOAM-88',         'Sữa rửa mặt CeraVe Foaming Cleanser 88ml',                       'Sữa rửa mặt tạo bọt CeraVe Foaming Cleanser 88ml (3 FL OZ). Theo nhãn bao bì: dành cho da thường đến da dầu, kiểm soát dầu.',                                                180000, NULL, 'ACTIVE'),
 (4,  4, 1, 'CERAVE-HYDRA-236',       'Sữa rửa mặt CeraVe Hydrating Cleanser 236ml',                    'Sữa rửa mặt CeraVe Hydrating Cleanser 236ml. Theo nhãn bao bì: dành cho da thường đến da khô, làm sạch và giúp phục hồi hàng rào bảo vệ da, chứa 3 ceramide thiết yếu và hyaluronic acid.', 340000, NULL, 'ACTIVE'),
 (5,  1, 2, 'CETAPHIL-CREAM-453',     'Kem dưỡng ẩm Cetaphil Moisturising Cream 453g',                  'Kem dưỡng ẩm Cetaphil Moisturising Cream 453g. Theo nhãn bao bì: dành cho da khô đến rất khô, da nhạy cảm; dưỡng ẩm 48 giờ và giúp phục hồi hàng rào da.',                  510000, NULL, 'ACTIVE'),
 (6,  4, 2, 'CETAPHIL-GENTLE-473',    'Sữa rửa mặt Cetaphil Gentle Skin Cleanser 473ml',                 'Sữa rửa mặt Cetaphil Gentle Skin Cleanser 473ml (16 FL OZ). Theo nhãn bao bì: dành cho da khô đến thường, da nhạy cảm; chứa glycerin và vitamin B5, B3.',                    433000, NULL, 'ACTIVE'),
 (7,  3, 3, 'BIODERMA-ATODERM-500',   'Kem dưỡng ẩm Bioderma Atoderm Intensive Baume 500ml',             'Kem dưỡng Bioderma Atoderm Intensive Baume 500ml. Theo nhãn bao bì: dưỡng làm dịu, phục hồi lipid, dành cho da rất khô, dễ kích ứng đến da cơ địa.',                          765000, NULL, 'ACTIVE'),
 (8,  1, 3, 'BIODERMA-SEBIUM-PR-30',  'Kem dưỡng Bioderma Sébium Pore Refiner 30ml',                    'Kem dưỡng Bioderma Sébium Pore Refiner 30ml. Theo nhãn bao bì: chăm sóc lỗ chân lông to, dành cho da hỗn hợp đến da dầu.',                                                   435000, NULL, 'ACTIVE'),
 (9,  4, 3, 'BIODERMA-SENSIBIO-250',  'Nước tẩy trang Bioderma Sensibio H2O 250ml',                     'Nước tẩy trang Bioderma Sensibio H2O 250ml. Theo nhãn bao bì: dung dịch micellar làm sạch và làm dịu da nhạy cảm, dùng cho mặt và mắt, không cần rửa lại.',                   445000, NULL, 'ACTIVE'),
 (10, 4, 4, 'LRP-EFFACLAR-MP-200',    'Gel rửa mặt La Roche-Posay Effaclar Micro-Peeling Purifying Gel 200ml', 'Gel rửa mặt La Roche-Posay Effaclar Micro-Peeling Purifying Gel 200ml. Theo nhãn bao bì: gel làm sạch micro-peeling cho mặt và cơ thể, dành cho da có khuyết điểm dai dẳng.', 515000, NULL, 'ACTIVE'),
 (11, 4, 5, 'SIMPLE-PURIFY-150',      'Sữa rửa mặt Simple Purifying Gel Wash 150ml',                    'Gel rửa mặt Simple Purifying Gel Wash 150ml. Theo nhãn bao bì: dành cho da dầu, da dễ nổi mụn; chứa chiết xuất thyme, kẽm và witch hazel; không chứa xà phòng.',               138000, NULL, 'ACTIVE'),
 (12, 4, 5, 'SIMPLE-REFRESH-150',     'Sữa rửa mặt Simple Kind To Skin Refreshing Facial Wash Gel 150ml', 'Gel rửa mặt Simple Kind To Skin Refreshing Facial Wash 150ml. Theo nhãn bao bì: dành cho mọi loại da, 100% không chứa xà phòng, không hương liệu và màu nhân tạo.',             138000, NULL, 'ACTIVE'),
 (13, 4, 5, 'SIMPLE-MICELLAR-150',    'Gel rửa mặt Simple Micellar Gel Wash Water Boost 150ml',         'Gel rửa mặt Simple Micellar Gel Wash Water Boost 150ml. Theo nhãn bao bì: dành cho da khô, cấp ẩm (Pentavitin), 100% không chứa xà phòng.',                                     138000, NULL, 'ACTIVE'),
 (14, 2, 6, 'MAYB-CONCEALER-15',      'Kem che khuyết điểm Maybelline Fit Me Concealer 15 Fair 6.8ml',     'Kem che khuyết điểm Maybelline Fit Me Concealer, màu 15 Fair, dung tích 6.8ml.',                                                                                            178000, NULL, 'ACTIVE'),
 (15, 2, 6, 'MAYB-LIFTER-003',        'Son bóng Maybelline Lifter Gloss 003 Moon 5.4ml',                'Son bóng Maybelline Lifter Gloss màu 003 Moon, dung tích 5.4ml. Theo nhãn bao bì: chứa hyaluronic acid.',                                                                     218000, NULL, 'ACTIVE'),
 (16, 2, 6, 'MAYB-MATTEINK-15',       'Son kem lì Maybelline SuperStay Matte Ink 15 Lover 5ml',         'Son kem lì Maybelline SuperStay Matte Ink màu 15 Lover, dung tích 5ml.',                                                                                                    268000, NULL, 'ACTIVE'),
 (17, 2, 6, 'MAYB-MATTEINK-20',       'Son kem lì Maybelline SuperStay Matte Ink 20 Pioneer 5ml',       'Son kem lì Maybelline SuperStay Matte Ink màu 20 Pioneer, dung tích 5ml.',                                                                                                  268000, NULL, 'ACTIVE'),
 (18, 2, 6, 'MAYB-MATTEINK-65',       'Son kem lì Maybelline SuperStay Matte Ink 65 Seductress 5ml',    'Son kem lì Maybelline SuperStay Matte Ink màu 65 Seductress, dung tích 5ml.',                                                                                               268000, NULL, 'ACTIVE'),
 (19, 2, 6, 'MAYB-SS30H-110',         'Kem nền Maybelline SuperStay Active Wear 30H 110 Porcelain 30ml', 'Kem nền Maybelline SuperStay Active Wear lên đến 30 giờ, màu 110 Porcelain, dung tích 30ml.',                                                                              298000, NULL, 'ACTIVE'),
 (20, 2, 7, 'VASELINE-LIP-ROSY-7',    'Son dưỡng môi Vaseline Lip Therapy Rosy Lips 7g',                'Sáp dưỡng môi Vaseline Lip Therapy Rosy Lips (môi hồng) dạng hũ nhỏ 7g. (Trạng thái ngừng bán tại OneShop là dữ liệu mô phỏng để kiểm thử.)',                                 90000,  NULL, 'INACTIVE'),
 (21, 2, 7, 'VASELINE-LIP-ORIG-48',   'Son dưỡng môi Vaseline Lip Therapy Original 4.8g',               'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Original (không màu) 4.8g.',                                                                                                    71000,  NULL, 'ACTIVE'),
 (22, 2, 7, 'VASELINE-LIP-ALOE-48',   'Son dưỡng môi Vaseline Lip Therapy Aloe Vera 4.8g',              'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Aloe Vera (lô hội) 4.8g.',                                                                                                      71000,  NULL, 'ACTIVE'),
 (23, 2, 7, 'VASELINE-LIP-COCOA-48',  'Son dưỡng môi Vaseline Lip Therapy Cocoa Butter 4.8g',           'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Cocoa Butter (bơ cacao) 4.8g.',                                                                                                 71000,  NULL, 'ACTIVE'),
 (24, 2, 7, 'VASELINE-LIP-ROSY-48',   'Son dưỡng môi Vaseline Lip Therapy Rosy Lips 4.8g',              'Son dưỡng môi dạng thỏi Vaseline Lip Therapy Rosy Lips (môi hồng) 4.8g.',                                                                                                   71000,  NULL, 'ACTIVE'),
 (25, 3, 7, 'VASELINE-JELLY-COCOA-100','Sáp dưỡng ẩm Vaseline Cocoa Butter Moisturising Jelly 100ml',    'Sáp dưỡng ẩm Vaseline Cocoa Butter Moisturising Jelly (Rich Conditioning) dung tích 100ml.',                                                                                 129000, NULL, 'ACTIVE'),
 (26, 3, 7, 'VASELINE-JELLY-ORIG-100','Sáp dưỡng ẩm Vaseline Pure Petroleum Jelly Original 100ml',       'Sáp dưỡng ẩm Vaseline Pure Petroleum Jelly Original dung tích 100ml.',                                                                                                       115000, NULL, 'ACTIVE'),
 (27, 3, 8, 'NIVEA-CREME-150',        'Kem dưỡng ẩm Nivea Creme 150ml',                                 'Kem dưỡng ẩm Nivea Creme hộp thiếc xanh, dung tích 150ml.',                                                                                                                  172000, NULL, 'ACTIVE');

/* ============================================================================
   9. product_images
   ========================================================================== */
INSERT INTO product_images (image_id, product_id, image_url, public_id, is_primary, sort_order) VALUES
 (1,  1,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488079/oneshop/v3/products/cerave-cream-340.jpg',          'oneshop/v3/products/cerave-cream-340',          1, 0),
 (2,  2,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488082/oneshop/v3/products/cerave-cream-177.jpg',          'oneshop/v3/products/cerave-cream-177',          1, 0),
 (3,  3,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488083/oneshop/v3/products/cerave-foam-88.jpg',            'oneshop/v3/products/cerave-foam-88',            1, 0),
 (4,  4,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488085/oneshop/v3/products/cerave-hydra-236.jpg',          'oneshop/v3/products/cerave-hydra-236',          1, 0),
 (5,  5,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488087/oneshop/v3/products/cetaphil-cream-453.jpg',        'oneshop/v3/products/cetaphil-cream-453',        1, 0),
 (6,  6,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488089/oneshop/v3/products/cetaphil-gentle-473.jpg',       'oneshop/v3/products/cetaphil-gentle-473',       1, 0),
 (7,  7,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488091/oneshop/v3/products/bioderma-atoderm-500.jpg',      'oneshop/v3/products/bioderma-atoderm-500',      1, 0),
 (8,  8,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488093/oneshop/v3/products/bioderma-sebium-pr-30.jpg',     'oneshop/v3/products/bioderma-sebium-pr-30',     1, 0),
 (9,  9,  'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488096/oneshop/v3/products/bioderma-sensibio-250.jpg',     'oneshop/v3/products/bioderma-sensibio-250',     1, 0),
 (10, 10, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488099/oneshop/v3/products/lrp-effaclar-mp-200.jpg',       'oneshop/v3/products/lrp-effaclar-mp-200',       1, 0),
 (11, 11, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488101/oneshop/v3/products/simple-purify-150.jpg',         'oneshop/v3/products/simple-purify-150',         1, 0),
 (12, 12, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488103/oneshop/v3/products/simple-refresh-150.jpg',        'oneshop/v3/products/simple-refresh-150',        1, 0),
 (13, 13, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488105/oneshop/v3/products/simple-micellar-150.jpg',       'oneshop/v3/products/simple-micellar-150',       1, 0),
 (14, 14, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488107/oneshop/v3/products/mayb-concealer-15.jpg',         'oneshop/v3/products/mayb-concealer-15',         1, 0),
 (15, 15, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488108/oneshop/v3/products/mayb-lifter-003.jpg',          'oneshop/v3/products/mayb-lifter-003',          1, 0),
 (16, 16, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488111/oneshop/v3/products/mayb-matteink-15.jpg',         'oneshop/v3/products/mayb-matteink-15',         1, 0),
 (17, 17, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488113/oneshop/v3/products/mayb-matteink-20.jpg',         'oneshop/v3/products/mayb-matteink-20',         1, 0),
 (18, 18, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488115/oneshop/v3/products/mayb-matteink-65.jpg',         'oneshop/v3/products/mayb-matteink-65',         1, 0),
 (19, 19, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488117/oneshop/v3/products/mayb-ss30h-110.jpg',           'oneshop/v3/products/mayb-ss30h-110',           1, 0),
 (20, 20, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488119/oneshop/v3/products/vaseline-lip-rosy-7.jpg',      'oneshop/v3/products/vaseline-lip-rosy-7',      1, 0),
 (21, 21, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488121/oneshop/v3/products/vaseline-lip-orig-48.jpg',     'oneshop/v3/products/vaseline-lip-orig-48',     1, 0),
 (22, 22, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488123/oneshop/v3/products/vaseline-lip-aloe-48.jpg',     'oneshop/v3/products/vaseline-lip-aloe-48',     1, 0),
 (23, 23, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488125/oneshop/v3/products/vaseline-lip-cocoa-48.jpg',    'oneshop/v3/products/vaseline-lip-cocoa-48',    1, 0),
 (24, 24, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488128/oneshop/v3/products/vaseline-lip-rosy-48.jpg',     'oneshop/v3/products/vaseline-lip-rosy-48',     1, 0),
 (25, 25, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488130/oneshop/v3/products/vaseline-jelly-cocoa-100.jpg', 'oneshop/v3/products/vaseline-jelly-cocoa-100', 1, 0),
 (26, 26, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488131/oneshop/v3/products/vaseline-jelly-orig-100.jpg',  'oneshop/v3/products/vaseline-jelly-orig-100',  1, 0),
 (27, 27, 'https://res.cloudinary.com/dfyfpuguj/image/upload/c_pad,w_800,h_800,b_white,f_auto,q_auto/v1792488134/oneshop/v3/products/nivea-creme-150.jpg',          'oneshop/v3/products/nivea-creme-150',          1, 0);

/* ============================================================================
   10. store_products
   ========================================================================== */
INSERT INTO store_products (store_product_id, store_id, product_id, price, quantity, reserved_quantity, status) VALUES
 (1,  1, 11, 138000, 40, 0, 'ACTIVE'),
 (2,  1, 15, 218000, 12, 0, 'ACTIVE'),
 (3,  1, 5,  510000, 20, 0, 'ACTIVE'),
 (4,  2, 17, 268000, 30, 0, 'ACTIVE'),
 (5,  1, 8,  435000, 15, 0, 'ACTIVE'),
 (6,  2, 7,  765000, 18, 0, 'ACTIVE'),
 (7,  3, 10, 515000, 25, 0, 'ACTIVE'),
 (8,  1, 4,  340000, 22, 0, 'ACTIVE'),
 (9,  2, 21, 71000,  35, 0, 'ACTIVE'),
 (10, 1, 12, 138000, 53, 0, 'ACTIVE'),
 (11, 1, 3,  180000, 25, 0, 'ACTIVE'),
 (12, 2, 14, 178000, 18, 0, 'ACTIVE'),
 (13, 1, 2,  370000, 14, 0, 'ACTIVE'),
 (14, 1, 9,  445000, 0,  0, 'ACTIVE'),
 (15, 2, 9,  445000, 25, 0, 'ACTIVE'),
 (16, 1, 6,  433000, 30, 0, 'ACTIVE'),
 (17, 2, 6,  433000, 0,  0, 'ACTIVE'),
 (18, 2, 12, 138000, 48, 0, 'ACTIVE'),
 (19, 3, 12, 138000, 50, 0, 'ACTIVE'),
 (20, 4, 12, 138000, 40, 0, 'ACTIVE'),
 (21, 6, 12, 138000, 60, 0, 'ACTIVE'),
 (22, 3, 27, 172000, 15, 0, 'ACTIVE'),
 (23, 5, 11, 138000, 20, 0, 'INACTIVE'),
 (24, 5, 12, 138000, 15, 0, 'INACTIVE'),
 (25, 1, 1,  450000, 18, 0, 'ACTIVE'),
 (26, 3, 1,  450000, 12, 0, 'ACTIVE'),
 (27, 6, 1,  450000, 4,  0, 'ACTIVE'),
 (28, 2, 3,  180000, 30, 0, 'ACTIVE'),
 (29, 1, 16, 268000, 25, 0, 'ACTIVE'),
 (30, 3, 16, 268000, 3,  0, 'ACTIVE'),
 (31, 1, 19, 298000, 0,  0, 'ACTIVE'),
 (32, 2, 19, 298000, 0,  0, 'ACTIVE'),
 (33, 2, 8,  435000, 9,  0, 'ACTIVE'),
 (34, 3, 7,  765000, 11, 0, 'ACTIVE'),
 (35, 1, 24, 71000,  80, 0, 'ACTIVE'),
 (36, 3, 24, 71000,  70, 0, 'ACTIVE'),
 (37, 4, 24, 71000,  45, 0, 'ACTIVE'),
 (38, 2, 22, 71000,  60, 0, 'ACTIVE'),
 (39, 3, 22, 71000,  55, 0, 'ACTIVE'),
 (40, 1, 23, 71000,  40, 0, 'ACTIVE'),
 (41, 4, 23, 71000,  30, 0, 'ACTIVE'),
 (42, 1, 25, 129000, 24, 0, 'ACTIVE'),
 (43, 2, 25, 129000, 12, 0, 'ACTIVE'),
 (44, 1, 26, 115000, 30, 0, 'ACTIVE'),
 (45, 3, 26, 115000, 28, 0, 'ACTIVE'),
 (46, 6, 26, 115000, 20, 0, 'ACTIVE'),
 (47, 1, 20, 90000,  0,  0, 'INACTIVE'),
 -- WH-HCM (store_id = 7) central warehouse stock for DELIVERY allocation
 (48, 7, 1,  450000, 100, 0, 'ACTIVE'),
 (49, 7, 2,  370000, 100, 0, 'ACTIVE'),
 (50, 7, 3,  180000, 100, 0, 'ACTIVE'),
 (51, 7, 4,  340000, 100, 0, 'ACTIVE'),
 (52, 7, 5,  510000, 100, 0, 'ACTIVE'),
 (53, 7, 6,  433000, 100, 0, 'ACTIVE'),
 (54, 7, 7,  765000, 100, 0, 'ACTIVE'),
 (55, 7, 8,  435000, 100, 0, 'ACTIVE'),
 (56, 7, 9,  445000, 100, 0, 'ACTIVE'),
 (57, 7, 10, 515000, 100, 0, 'ACTIVE'),
 (58, 7, 11, 138000, 100, 0, 'ACTIVE'),
 (59, 7, 12, 138000, 100, 0, 'ACTIVE'),
 (60, 7, 14, 178000, 100, 0, 'ACTIVE'),
 (61, 7, 15, 218000, 100, 0, 'ACTIVE'),
 (62, 7, 16, 268000, 100, 0, 'ACTIVE'),
 (63, 7, 17, 268000, 100, 0, 'ACTIVE'),
 (64, 7, 18, 268000, 100, 0, 'ACTIVE'),
 (65, 7, 21, 71000,  100, 0, 'ACTIVE'),
 (66, 7, 22, 71000,  100, 0, 'ACTIVE'),
 (67, 7, 23, 71000,  100, 0, 'ACTIVE'),
 (68, 7, 24, 71000,  100, 0, 'ACTIVE'),
 (69, 7, 25, 129000, 100, 0, 'ACTIVE'),
 (70, 7, 26, 115000, 100, 0, 'ACTIVE');

/* ============================================================================
   11. carts & 12. cart_items
   ========================================================================== */
INSERT INTO carts (cart_id, user_id) VALUES
 (1, 7),
 (2, 8);

INSERT INTO cart_items (cart_item_id, cart_id, product_id, store_product_id, quantity) VALUES
 (1, 1, 9,  NULL, 1),
 (2, 1, 1,  NULL, 2),
 (3, 2, 16, NULL, 1),
 (4, 2, 27, NULL, 1);

/* ============================================================================
   13. checkout_sessions
   ========================================================================== */
INSERT INTO checkout_sessions (checkout_id, user_id, total_amount, status, created_at) VALUES
 (1, 7,  524000,  'COMPLETED', CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (2, 7,  1076000, 'COMPLETED', CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (3, 8,  1745000, 'COMPLETED', CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (4, 8,  340000,  'COMPLETED', CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY),
 (5, 9,  142000,  'COMPLETED', CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (6, 9,  306000,  'COMPLETED', CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (7, 10, 388000,  'CANCELLED', CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (8, 10, 400000,  'CREATED',   CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR);

/* ============================================================================
   14. orders
   ========================================================================== */
INSERT INTO orders (order_id, checkout_id, user_id, store_id, fulfillment_type, payment_method, payment_status, order_status, receiver_name, receiver_phone, shipping_address, pickup_code, ready_at, picked_up_at, total_amount, goods_subtotal, shipping_fee, created_at, updated_at) VALUES
 (1, 1, 7,  1,    'DELIVERY',     'ONLINE',       'PAID',     'COMPLETED',
    'Phạm Thu Hà',     '0911111111', '12 Võ Văn Ngân, P. Linh Chiểu, TP. Thủ Đức, TP.HCM', NULL, NULL, NULL,
    524000,  494000,  30000, CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY),
 (2, 2, 7,  NULL, 'DELIVERY',     'ONLINE',       'PAID',     'PARTIALLY_COMPLETED',
    'Phạm Thu Hà',     '0911111111', '88 Nguyễn Đình Chiểu, P. Đa Kao, Quận 1, TP.HCM',     NULL, NULL, NULL,
    1076000, 1046000, 30000, CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY),
 (3, 3, 8,  NULL, 'DELIVERY',     'ONLINE',       'PAID',     'PROCESSING',
    'Đặng Quốc Khánh', '0922222222', '45 Quang Trung, P.10, Q. Gò Vấp, TP.HCM',            NULL, NULL, NULL,
    1745000, 1715000, 30000, CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (4, 4, 8,  1,    'STORE_PICKUP', 'ONLINE',       'PAID',     'PROCESSING',
    'Đặng Quốc Khánh', '0922222222', NULL, 'PK8391', CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY, NULL,
    340000,  340000,  0,     CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (5, 5, 9,  2,    'STORE_PICKUP', 'PAY_AT_STORE', 'PAID',     'COMPLETED',
    'Lê Hoàng Nam',    '0933333333', NULL, 'PK2746', CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY,
    142000,  142000,  0,     CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY),
 (6, 6, 9,  1,    'DELIVERY',     'COD',          'UNPAID',   'CONFIRMED',
    'Lê Hoàng Nam',    '0933333333', '303 Nguyễn Thị Thập, P. Tân Phong, Quận 7, TP.HCM',   NULL, NULL, NULL,
    306000,  276000,  30000, CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (7, 7, 10, NULL, 'DELIVERY',     'ONLINE',       'REFUNDED', 'CANCELLED',
    'Trần Thị Mai',    '0944444444', '15 Hàng Khay, P. Tràng Tiền, Q. Hoàn Kiếm, Hà Nội',  NULL, NULL, NULL,
    388000,  358000,  30000, CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (8, 8, 10, 1,    'DELIVERY',     'ONLINE',       'UNPAID',   'PENDING_PAYMENT',
    'Trần Thị Mai',    '0944444444', '15 Hàng Khay, P. Tràng Tiền, Q. Hoàn Kiếm, Hà Nội',  NULL, NULL, NULL,
    400000,  370000,  30000, CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR);

/* ============================================================================
   15. order_fulfillments
   ========================================================================== */
INSERT INTO order_fulfillments (fulfillment_id, order_id, store_id, fulfillment_type, status, tracking_code, pickup_code, assigned_at, prepared_at, packed_at, ready_at, picked_up_at, shipped_at, completed_at, cancelled_at, cancel_reason, note, created_at, updated_at) VALUES
 (1,  1, 1, 'DELIVERY',     'COMPLETED',        'VNPOST-TD-001', NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY + INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY + INTERVAL 4 HOUR,
    NULL, NULL, CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY + INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY, NULL, NULL, 'Giao hàng thành công',
    CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY),
 (2,  2, 1, 'DELIVERY',     'COMPLETED',        'VNPOST-TD-002', NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 4 HOUR,
    NULL, NULL, CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY + INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY, NULL, NULL, 'Kiện hàng 1 giao thành công',
    CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY),
 (3,  2, 2, 'DELIVERY',     'SHIPPING',         'VNPOST-GV-002', NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 3 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 5 HOUR,
    NULL, NULL, CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY + INTERVAL 1 HOUR, NULL, NULL, NULL, 'Kiện hàng 2 đang trên đường giao',
    CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY),
 (4,  3, 1, 'DELIVERY',     'PACKED',           NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 4 HOUR,
    NULL, NULL, NULL, NULL, NULL, NULL, 'Đã đóng gói chờ bàn giao vận chuyển',
    CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (5,  3, 2, 'DELIVERY',     'PREPARING',        NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 1 HOUR, NULL,
    NULL, NULL, NULL, NULL, NULL, NULL, 'Nhân viên đang chuẩn bị hàng',
    CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (6,  3, 3, 'DELIVERY',     'CONFIRMED',        NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  NULL, NULL,
    NULL, NULL, NULL, NULL, NULL, NULL, 'Đã tiếp nhận phân công xử lý',
    CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (7,  4, 1, 'STORE_PICKUP', 'READY_FOR_PICKUP', NULL, 'PK8391',
    CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY + INTERVAL 2 HOUR, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY,  NULL, NULL, NULL, NULL, NULL, 'Hàng sẵn sàng, mã nhận PK8391',
    CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (8,  5, 2, 'STORE_PICKUP', 'COMPLETED',        NULL, 'PK2746',
    CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY + INTERVAL 1 HOUR, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY + INTERVAL 3 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY, NULL, CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY, NULL, NULL, 'Khách đã nhận hàng tại quầy',
    CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY),
 (9,  6, 1, 'DELIVERY',     'CONFIRMED',        NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY,  NULL, NULL,
    NULL, NULL, NULL, NULL, NULL, NULL, 'Đơn COD mới tạo hợp lệ',
    CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (10, 7, 1, 'DELIVERY',     'CANCELLED',        NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  NULL, NULL,
    NULL, NULL, NULL, NULL, CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR, 'Khách hàng hủy đơn trước khi chuẩn bị', 'Đã hoàn tồn kho',
    CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (11, 7, 2, 'DELIVERY',     'CANCELLED',        NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  NULL, NULL,
    NULL, NULL, NULL, NULL, CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR, 'Khách hàng hủy đơn trước khi chuẩn bị', 'Đã hoàn tồn kho',
    CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (12, 8, 1, 'DELIVERY',     'CONFIRMED',        NULL, NULL,
    CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR, NULL, NULL,
    NULL, NULL, NULL, NULL, NULL, NULL, 'Chờ xác nhận thanh toán',
    CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR);

/* ============================================================================
   16. order_fulfillment_status_history
   ========================================================================== */
INSERT INTO order_fulfillment_status_history (history_id, fulfillment_id, old_status, new_status, changed_by_user_id, note, changed_at) VALUES
 (1,  1,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (2,  1,  'CONFIRMED',        'PREPARING',        2,    'Bắt đầu chuẩn bị hàng',            CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY + INTERVAL 2 HOUR),
 (3,  1,  'PREPARING',        'PACKED',           2,    'Đã đóng gói kiện hàng',            CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY + INTERVAL 4 HOUR),
 (4,  1,  'PACKED',           'SHIPPING',         2,    'Bàn giao đơn vị vận chuyển',       CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY + INTERVAL 2 HOUR),
 (5,  1,  'SHIPPING',         'COMPLETED',        2,    'Giao hàng thành công',             CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY),
 (6,  2,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (7,  2,  'CONFIRMED',        'PREPARING',        2,    'Bắt đầu chuẩn bị hàng',            CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 2 HOUR),
 (8,  2,  'PREPARING',        'PACKED',           2,    'Đã đóng gói kiện hàng',            CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 4 HOUR),
 (9,  2,  'PACKED',           'SHIPPING',         2,    'Bàn giao đơn vị vận chuyển',       CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY + INTERVAL 2 HOUR),
 (10, 2,  'SHIPPING',         'COMPLETED',        2,    'Giao hàng thành công',             CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY),
 (11, 3,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (12, 3,  'CONFIRMED',        'PREPARING',        3,    'Bắt đầu chuẩn bị hàng',            CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 3 HOUR),
 (13, 3,  'PREPARING',        'PACKED',           3,    'Đã đóng gói kiện hàng',            CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 5 HOUR),
 (14, 3,  'PACKED',           'SHIPPING',         3,    'Đang giao hàng',                   CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY + INTERVAL 1 HOUR),
 (15, 4,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (16, 4,  'CONFIRMED',        'PREPARING',        2,    'Bắt đầu chuẩn bị',                 CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 2 HOUR),
 (17, 4,  'PREPARING',        'PACKED',           2,    'Đóng gói hoàn tất',                CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 4 HOUR),
 (18, 5,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (19, 5,  'CONFIRMED',        'PREPARING',        3,    'Bắt đầu chuẩn bị',                 CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 1 HOUR),
 (20, 6,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (21, 7,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận đơn pickup',             CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY),
 (22, 7,  'CONFIRMED',        'PREPARING',        2,    'Chuẩn bị hàng tại cửa hàng',       CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY + INTERVAL 2 HOUR),
 (23, 7,  'PREPARING',        'READY_FOR_PICKUP', 2,    'Cấp mã nhận PK8391',               CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (24, 8,  NULL,               'CONFIRMED',        NULL, 'Tiếp nhận đơn pickup',             CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (25, 8,  'CONFIRMED',        'PREPARING',        3,    'Chuẩn bị hàng tại cửa hàng',       CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY + INTERVAL 1 HOUR),
 (26, 8,  'PREPARING',        'READY_FOR_PICKUP', 3,    'Cấp mã nhận PK2746',               CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY + INTERVAL 3 HOUR),
 (27, 8,  'READY_FOR_PICKUP', 'COMPLETED',        3,    'Xác thực mã và thu tiền tại quầy', CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY),
 (28, 9,  NULL,               'CONFIRMED',        NULL, 'Tạo đơn COD tự động',              CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (29, 10, NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (30, 10, 'CONFIRMED',        'CANCELLED',        NULL, 'Khách hủy trước khi chuẩn bị',     CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (31, 11, NULL,               'CONFIRMED',        NULL, 'Tiếp nhận điều phối tự động',      CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (32, 11, 'CONFIRMED',        'CANCELLED',        NULL, 'Khách hủy trước khi chuẩn bị',     CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (33, 12, NULL,               'CONFIRMED',        NULL, 'Tạo đơn chờ thanh toán',           CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR);

/* ============================================================================
   17. order_items
   ========================================================================== */
INSERT INTO order_items (order_item_id, order_id, fulfillment_id, store_product_id, product_name, unit_price, quantity, subtotal) VALUES
 (1,  1, 1,  1,  'Sữa rửa mặt Simple Purifying Gel Wash 150ml',                          138000, 2, 276000),
 (2,  1, 1,  2,  'Son bóng Maybelline Lifter Gloss 003 Moon 5.4ml',                      218000, 1, 218000),
 (3,  2, 2,  3,  'Kem dưỡng ẩm Cetaphil Moisturising Cream 453g',                        510000, 1, 510000),
 (4,  2, 3,  4,  'Son kem lì Maybelline SuperStay Matte Ink 20 Pioneer 5ml',             268000, 2, 536000),
 (5,  3, 4,  5,  'Kem dưỡng Bioderma Sébium Pore Refiner 30ml',                          435000, 1, 435000),
 (6,  3, 5,  6,  'Kem dưỡng ẩm Bioderma Atoderm Intensive Baume 500ml',                   765000, 1, 765000),
 (7,  3, 6,  7,  'Gel rửa mặt La Roche-Posay Effaclar Micro-Peeling Purifying Gel 200ml',515000, 1, 515000),
 (8,  4, 7,  8,  'Sữa rửa mặt CeraVe Hydrating Cleanser 236ml',                          340000, 1, 340000),
 (9,  5, 8,  9,  'Son dưỡng môi Vaseline Lip Therapy Original 4.8g',                     71000,  2, 142000),
 (10, 6, 9,  10, 'Sữa rửa mặt Simple Kind To Skin Refreshing Facial Wash Gel 150ml',     138000, 2, 276000),
 (11, 7, 10, 11, 'Sữa rửa mặt CeraVe Foaming Cleanser 88ml',                             180000, 1, 180000),
 (12, 7, 11, 12, 'Kem che khuyết điểm Maybelline Fit Me Concealer 15 Fair 6.8ml',         178000, 1, 178000),
 (13, 8, 12, 13, 'Kem dưỡng ẩm CeraVe Moisturising Cream 177ml',                         370000, 1, 370000);

/* ============================================================================
   18. payments
   ========================================================================== */
INSERT INTO payments (payment_id, order_id, method, amount, status, transaction_code, paid_at, refund_status, refund_amount, refund_requested_at, refunded_at, refund_reason, collected_by_user_id, committed_refund_total, created_at) VALUES
 (1, 1, 'ONLINE',       524000,  'SUCCESS', 'MOCK-SEED-0001', CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY, 'NONE', NULL, NULL, NULL, NULL, NULL, 0, CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (2, 2, 'ONLINE',       1076000, 'SUCCESS', 'MOCK-SEED-0002', CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY, 'NONE', NULL, NULL, NULL, NULL, NULL, 0, CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (3, 3, 'ONLINE',       1745000, 'SUCCESS', 'MOCK-SEED-0003', CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  'NONE', NULL, NULL, NULL, NULL, NULL, 0, CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (4, 4, 'ONLINE',       340000,  'SUCCESS', 'MOCK-SEED-0004', CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY,  'NONE', NULL, NULL, NULL, NULL, NULL, 0, CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY),
 (5, 5, 'PAY_AT_STORE', 142000,  'SUCCESS', NULL,             CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY,  'NONE', NULL, NULL, NULL, NULL, 3,    0, CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (6, 6, 'COD',          306000,  'PENDING', NULL,             NULL,                                   'NONE', NULL, NULL, NULL, NULL, NULL, 0, CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (7, 7, 'ONLINE',       388000,  'SUCCESS', 'MOCK-SEED-0007', CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  'SIMULATED_REFUNDED', 388000, CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR, CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR, 'Khách hàng hủy đơn hợp lệ trước chuẩn bị (hoàn tiền mô phỏng)', NULL, 388000, CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (8, 8, 'ONLINE',       400000,  'PENDING', NULL,             NULL,                                   'NONE', NULL, NULL, NULL, NULL, NULL, 0, CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR);

UPDATE payments SET provider = 'MOCK', provider_order_code = payment_id
WHERE payment_id BETWEEN 1 AND 8 AND method = 'ONLINE';

/* ============================================================================
   19. inventory_movements
   ========================================================================== */
INSERT INTO inventory_movements (movement_id, store_product_id, type, quantity_change, quantity_before, quantity_after, reference_order_id, staff_id, note, created_at) VALUES
 (1,  1,  'STOCK_ADJUST', +7, 35, 42, NULL, 2, 'Kiểm kê định kỳ tháng 10 - nhập bù (số liệu mô phỏng)',                              CURRENT_TIMESTAMP(6) - INTERVAL 15 DAY),
 (2,  1,  'ORDER',        -2, 42, 40, 1, NULL, 'Đơn hàng #1 - Trừ tồn Sữa rửa mặt Simple Purifying Gel Wash 150ml',                  CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (3,  2,  'ORDER',        -1, 13, 12, 1, NULL, 'Đơn hàng #1 - Trừ tồn Son bóng Maybelline Lifter Gloss 003 Moon 5.4ml',              CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (4,  3,  'ORDER',        -1, 21, 20, 2, NULL, 'Đơn hàng #2 - Trừ tồn Kem dưỡng ẩm Cetaphil Moisturising Cream 453g',                CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (5,  4,  'ORDER',        -2, 32, 30, 2, NULL, 'Đơn hàng #2 - Trừ tồn Son kem lì Maybelline SuperStay Matte Ink 20 Pioneer 5ml',     CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (6,  5,  'ORDER',        -1, 16, 15, 3, NULL, 'Đơn hàng #3 - Trừ tồn Kem dưỡng Bioderma Sébium Pore Refiner 30ml',                  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (7,  6,  'ORDER',        -1, 19, 18, 3, NULL, 'Đơn hàng #3 - Trừ tồn Kem dưỡng ẩm Bioderma Atoderm Intensive Baume 500ml',           CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (8,  7,  'ORDER',        -1, 26, 25, 3, NULL, 'Đơn hàng #3 - Trừ tồn Gel rửa mặt La Roche-Posay Effaclar Micro-Peeling Purifying Gel 200ml', CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (9,  8,  'ORDER',        -1, 23, 22, 4, NULL, 'Đơn hàng #4 - Trừ tồn Sữa rửa mặt CeraVe Hydrating Cleanser 236ml',                  CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY),
 (10, 9,  'ORDER',        -2, 37, 35, 5, NULL, 'Đơn hàng #5 - Trừ tồn Son dưỡng môi Vaseline Lip Therapy Original 4.8g',             CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (11, 10, 'ORDER',        -2, 55, 53, 6, NULL, 'Đơn hàng #6 - Trừ tồn Sữa rửa mặt Simple Kind To Skin Refreshing Facial Wash Gel 150ml', CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (12, 11, 'ORDER',        -1, 25, 24, 7, NULL, 'Đơn hàng #7 - Trừ tồn Sữa rửa mặt CeraVe Foaming Cleanser 88ml',                     CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (13, 12, 'ORDER',        -1, 18, 17, 7, NULL, 'Đơn hàng #7 - Trừ tồn Kem che khuyết điểm Maybelline Fit Me Concealer 15 Fair 6.8ml', CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (14, 13, 'ORDER',        -1, 15, 14, 8, NULL, 'Đơn hàng #8 - Trừ tồn Kem dưỡng ẩm CeraVe Moisturising Cream 177ml',                 CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR),
 (15, 11, 'CANCEL_ORDER', +1, 24, 25, 7, NULL, 'Hủy đơn #7 - Hoàn tồn kho Sữa rửa mặt CeraVe Foaming Cleanser 88ml',                 CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (16, 12, 'CANCEL_ORDER', +1, 17, 18, 7, NULL, 'Hủy đơn #7 - Hoàn tồn kho Kem che khuyết điểm Maybelline Fit Me Concealer 15 Fair 6.8ml', CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR);

/* ============================================================================
   20. order_status_history
   ========================================================================== */
INSERT INTO order_status_history (history_id, order_id, old_status, new_status, changed_by_user_id, note, changed_at) VALUES
 (1,  1, NULL,              'PENDING_PAYMENT',     NULL, 'Tạo đơn hàng online',                         CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (2,  1, 'PENDING_PAYMENT', 'CONFIRMED',           NULL, 'Xác nhận thanh toán online thành công',       CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY),
 (3,  1, 'CONFIRMED',       'PROCESSING',          2,    'Bắt đầu chuẩn bị hàng',                       CURRENT_TIMESTAMP(6) - INTERVAL 14 DAY + INTERVAL 2 HOUR),
 (4,  1, 'PROCESSING',      'SHIPPING',            2,    'Bàn giao đơn vị vận chuyển',                  CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY + INTERVAL 2 HOUR),
 (5,  1, 'SHIPPING',        'COMPLETED',           2,    'Đơn hàng hoàn tất',                          CURRENT_TIMESTAMP(6) - INTERVAL 13 DAY),
 (6,  2, NULL,              'PENDING_PAYMENT',     NULL, 'Tạo đơn hàng online',                         CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (7,  2, 'PENDING_PAYMENT', 'CONFIRMED',           NULL, 'Xác nhận thanh toán online thành công',       CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY),
 (8,  2, 'CONFIRMED',       'PROCESSING',          2,    'Các chi nhánh bắt đầu chuẩn bị',              CURRENT_TIMESTAMP(6) - INTERVAL 10 DAY + INTERVAL 2 HOUR),
 (9,  2, 'PROCESSING',      'PARTIALLY_COMPLETED', NULL, 'Kiện 1 hoàn tất, kiện 2 đang giao',          CURRENT_TIMESTAMP(6) - INTERVAL 9 DAY),
 (10, 3, NULL,              'PENDING_PAYMENT',     NULL, 'Tạo đơn hàng online',                         CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (11, 3, 'PENDING_PAYMENT', 'CONFIRMED',           NULL, 'Xác nhận thanh toán online thành công',       CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (12, 3, 'CONFIRMED',       'PROCESSING',          2,    'Chi nhánh đang xử lý đóng gói hàng',          CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY + INTERVAL 1 HOUR),
 (13, 4, NULL,              'PENDING_PAYMENT',     NULL, 'Tạo đơn nhận tại cửa hàng',                  CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY),
 (14, 4, 'PENDING_PAYMENT', 'CONFIRMED',           NULL, 'Thanh toán online thành công',                CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY),
 (15, 4, 'CONFIRMED',       'PROCESSING',          2,    'Cửa hàng chuẩn bị hàng',                     CURRENT_TIMESTAMP(6) - INTERVAL 5 DAY + INTERVAL 2 HOUR),
 (16, 5, NULL,              'CONFIRMED',           NULL, 'Đặt nhận tại cửa hàng - trả tại quầy',       CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY),
 (17, 5, 'CONFIRMED',       'PROCESSING',          3,    'Cửa hàng chuẩn bị hàng sẵn sàng',            CURRENT_TIMESTAMP(6) - INTERVAL 4 DAY + INTERVAL 1 HOUR),
 (18, 5, 'PROCESSING',      'COMPLETED',           3,    'Khách nhận và thanh toán xong',              CURRENT_TIMESTAMP(6) - INTERVAL 3 DAY),
 (19, 6, NULL,              'CONFIRMED',           NULL, 'Đơn COD được duyệt tự động',                  CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY),
 (20, 7, NULL,              'PENDING_PAYMENT',     NULL, 'Tạo đơn hàng online',                         CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (21, 7, 'PENDING_PAYMENT', 'CONFIRMED',           NULL, 'Thanh toán online thành công',                CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY),
 (22, 7, 'CONFIRMED',       'CANCELLED',           NULL, 'Khách hủy đơn - kích hoạt hoàn tiền mô phỏng', CURRENT_TIMESTAMP(6) - INTERVAL 20 HOUR),
 (23, 8, NULL,              'PENDING_PAYMENT',     NULL, 'Tạo đơn hàng chờ thanh toán',                 CURRENT_TIMESTAMP(6) - INTERVAL 2 HOUR);

/* ============================================================================
   21. reviews
   ========================================================================== */
INSERT INTO reviews (review_id, user_id, product_id, order_item_id, rating, comment, status, created_at, order_id, reply, replied_by, replied_at) VALUES
 (1, 7, 11, 1, 5, '[Dữ liệu mô phỏng] Đóng gói cẩn thận, giao hàng nhanh.',                    'ACTIVE', CURRENT_TIMESTAMP(6) - INTERVAL 12 DAY, 1,
    '[Dữ liệu mô phỏng] OneShop Thủ Đức cảm ơn bạn đã đánh giá.', 2, CURRENT_TIMESTAMP(6) - INTERVAL 11 DAY),
 (2, 7, 5,  3, 4, '[Dữ liệu mô phỏng] Sản phẩm đúng mô tả, hộp nguyên vẹn.',                   'ACTIVE', CURRENT_TIMESTAMP(6) - INTERVAL 8 DAY,  2,
    '[Dữ liệu mô phỏng] Cảm ơn bạn đã phản hồi.',                 2, CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (3, 9, 21, 9, 5, '[Dữ liệu mô phỏng] Nhận hàng tại cửa hàng Gò Vấp nhanh, nhân viên hỗ trợ tốt.', 'ACTIVE', CURRENT_TIMESTAMP(6) - INTERVAL 2 DAY,  5,
    '[Dữ liệu mô phỏng] OneShop Gò Vấp xin cảm ơn bạn.',          3, CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY);

/* ============================================================================
   22. review_replies
   ========================================================================== */
INSERT INTO review_replies (reply_id, review_id, staff_user_id, content, created_at, updated_at) VALUES
 (1, 1, 2, '[Dữ liệu mô phỏng] OneShop Thủ Đức cảm ơn bạn đã đánh giá.', CURRENT_TIMESTAMP(6) - INTERVAL 11 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 11 DAY),
 (2, 2, 2, '[Dữ liệu mô phỏng] Cảm ơn bạn đã phản hồi.',                 CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY),
 (3, 3, 3, '[Dữ liệu mô phỏng] OneShop Gò Vấp xin cảm ơn bạn.',          CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY,  CURRENT_TIMESTAMP(6) - INTERVAL 1 DAY);

/* ============================================================================
   18c. promotions
   ========================================================================== */
INSERT INTO promotions (code, name, description, discount_type, discount_value, max_discount_amount, min_order_amount,
                        usage_limit, used_count, per_user_limit, start_at, end_at, status) VALUES
 ('WELCOME10', 'Giảm 10% đơn đầu tiên', '[Dữ liệu mô phỏng] Giảm 10% tiền hàng, tối đa 50.000 ₫, cho đơn từ 200.000 ₫.',
  'PERCENT', 10, 50000, 200000, 100, 0, 1, CURRENT_TIMESTAMP(6) - INTERVAL 7 DAY, CURRENT_TIMESTAMP(6) + INTERVAL 60 DAY, 'ACTIVE'),
 ('GIAM30K',   'Giảm 30.000 ₫',         '[Dữ liệu mô phỏng] Giảm 30.000 ₫ tiền hàng cho đơn từ 300.000 ₫.',
  'FIXED', 30000, NULL, 300000, 50, 0, 2, NULL, NULL, 'ACTIVE'),
 ('HETHAN20',  'Giảm 20% (đã hết hạn)', '[Dữ liệu mô phỏng] Mã đã hết hạn, dùng để minh họa trạng thái trên trang quản trị.',
  'PERCENT', 20, 100000, 500000, 20, 0, 1, CURRENT_TIMESTAMP(6) - INTERVAL 60 DAY, CURRENT_TIMESTAMP(6) - INTERVAL 30 DAY, 'ACTIVE');

/* ============================================================================
   18b. payment_refunds
   ========================================================================== */
INSERT INTO payment_refunds (payment_id, order_id, fulfillment_id, component, amount, status, reason,
                             requested_by_user_id, requested_at, refunded_at)
SELECT p.payment_id, p.order_id, NULL, 'WHOLE_ORDER', COALESCE(p.refund_amount, p.amount), p.refund_status,
       COALESCE(p.refund_reason, 'Hoàn tiền mô phỏng (dữ liệu có sẵn)'), NULL,
       COALESCE(p.refund_requested_at, p.created_at),
       CASE WHEN p.refund_status = 'SIMULATED_REFUNDED'
            THEN COALESCE(p.refunded_at, p.refund_requested_at, p.created_at)
            ELSE NULL END
FROM payments p
WHERE p.refund_status <> 'NONE' AND COALESCE(p.refund_amount, p.amount) > 0;

/* ============================================================================
   Inline fixture integrity verification before COMMIT
   ========================================================================== */
SELECT CASE
    WHEN (SELECT COUNT(*) FROM products WHERE status = 'ACTIVE') >= 20
     AND NOT EXISTS (SELECT 1 FROM products WHERE price <= 0 AND status = 'ACTIVE')
     AND NOT EXISTS (SELECT 1 FROM products p WHERE (SELECT COUNT(*) FROM product_images i WHERE i.product_id = p.product_id AND i.is_primary = 1) <> 1)
     AND NOT EXISTS (SELECT 1 FROM product_images WHERE image_url NOT LIKE 'https://res.cloudinary.com/%' OR public_id NOT LIKE 'oneshop/v3/products/%')
     AND (SELECT COUNT(*) FROM products p WHERE p.status = 'ACTIVE' AND NOT EXISTS (SELECT 1 FROM store_products sp WHERE sp.product_id = p.product_id)) >= 1
     AND EXISTS (SELECT 1 FROM store_products WHERE quantity = 0 AND status = 'ACTIVE')
     AND EXISTS (SELECT product_id FROM store_products WHERE quantity >= 30 GROUP BY product_id HAVING COUNT(*) >= 3)
     AND EXISTS (SELECT product_id FROM store_products WHERE quantity > 0 GROUP BY product_id HAVING COUNT(*) = 1)
     AND EXISTS (SELECT 1 FROM stores WHERE status = 'INACTIVE')
     AND EXISTS (SELECT 1 FROM stores WHERE delivery_enabled = 0 AND pickup_enabled = 1)
     AND EXISTS (SELECT 1 FROM stores WHERE delivery_enabled = 1 AND pickup_enabled = 0)
     AND EXISTS (SELECT 1 FROM stores WHERE store_type = 'WAREHOUSE' AND status = 'ACTIVE')
     AND NOT EXISTS (SELECT 1 FROM stores WHERE store_type = 'WAREHOUSE' AND (pickup_enabled <> 0 OR delivery_enabled <> 1))
     AND EXISTS (SELECT order_id FROM order_fulfillments GROUP BY order_id HAVING COUNT(DISTINCT store_id) >= 3)
     AND NOT EXISTS (SELECT 1 FROM order_items oi JOIN order_fulfillments f ON f.fulfillment_id = oi.fulfillment_id JOIN store_products sp ON sp.store_product_id = oi.store_product_id WHERE f.store_id <> sp.store_id)
     AND NOT EXISTS (SELECT 1 FROM order_items oi JOIN order_fulfillments f ON f.fulfillment_id = oi.fulfillment_id WHERE f.order_id <> oi.order_id)
     AND NOT EXISTS (SELECT 1 FROM order_items oi JOIN store_products sp ON sp.store_product_id = oi.store_product_id JOIN products p ON p.product_id = sp.product_id WHERE oi.unit_price <> p.price)
     AND NOT EXISTS (SELECT 1 FROM order_items WHERE subtotal <> unit_price * quantity)
     AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.total_amount <> (SELECT SUM(subtotal) FROM order_items WHERE order_id = o.order_id) - o.discount_amount + o.shipping_fee)
     AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.discount_amount <> (SELECT SUM(discount_amount) FROM order_items WHERE order_id = o.order_id))
     AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.goods_subtotal <> (SELECT SUM(subtotal) FROM order_items WHERE order_id = o.order_id))
     AND NOT EXISTS (SELECT 1 FROM orders o WHERE o.total_amount <> o.goods_subtotal - o.discount_amount + o.shipping_fee)
     AND NOT EXISTS (SELECT 1 FROM payments p WHERE p.committed_refund_total <> (SELECT COALESCE(SUM(r.amount), 0) FROM payment_refunds r WHERE r.payment_id = p.payment_id AND r.status <> 'SIMULATION_FAILED'))
     AND NOT EXISTS (SELECT 1 FROM payments p WHERE p.committed_refund_total > p.amount)
     AND NOT EXISTS (SELECT 1 FROM payments p WHERE p.method = 'PAY_AT_STORE' AND p.status = 'SUCCESS' AND p.collected_by_user_id IS NULL)
     AND NOT EXISTS (SELECT 1 FROM orders WHERE fulfillment_type = 'DELIVERY' AND shipping_fee <> 30000)
     AND NOT EXISTS (SELECT 1 FROM orders WHERE fulfillment_type = 'STORE_PICKUP' AND shipping_fee <> 0)
     AND NOT EXISTS (SELECT 1 FROM payments p JOIN orders o ON o.order_id = p.order_id WHERE p.amount <> o.total_amount)
     AND NOT EXISTS (SELECT 1 FROM payment_refunds r JOIN payments p ON p.payment_id = r.payment_id WHERE r.status <> 'SIMULATION_FAILED' AND r.amount > p.amount)
     AND NOT EXISTS (SELECT 1 FROM inventory_movements WHERE quantity_after <> quantity_before + quantity_change)
     AND NOT EXISTS (SELECT 1 FROM store_products sp WHERE sp.quantity <> (SELECT quantity_after FROM inventory_movements m WHERE m.store_product_id = sp.store_product_id ORDER BY m.movement_id DESC LIMIT 1)
                     AND EXISTS (SELECT 1 FROM inventory_movements m WHERE m.store_product_id = sp.store_product_id))
     AND NOT EXISTS (SELECT 1 FROM order_fulfillments WHERE fulfillment_type = 'STORE_PICKUP' AND status IN ('READY_FOR_PICKUP', 'COMPLETED') AND (pickup_code IS NULL OR CHAR_LENGTH(pickup_code) < 6))
     AND EXISTS (SELECT 1 FROM orders o JOIN payments p ON p.order_id = o.order_id WHERE o.order_status = 'CANCELLED' AND p.refund_status = 'SIMULATED_REFUNDED' AND p.refund_amount > 0)
     AND EXISTS (SELECT 1 FROM reviews WHERE order_item_id IS NOT NULL)
     AND EXISTS (SELECT 1 FROM review_replies)
     AND NOT EXISTS (SELECT 1 FROM reviews WHERE comment NOT LIKE '[Dữ liệu mô phỏng]%')
    THEN 'PASS'
    ELSE (SELECT 'Test fixture seed invariant verification failed.' UNION ALL SELECT 'abort')
END AS test_fixture_validation;

COMMIT;

SELECT 'OneShop V3 test fixture seed loaded and verified successfully.' AS status;
