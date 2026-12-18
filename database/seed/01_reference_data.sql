/* =============================================================================
   OneShop - REFERENCE data required in EVERY environment (development, test, production).

   The seven application roles. The application and the CHECK constraint on roles know exactly these names.
   CS_AGENT works chain-wide without a store assignment. The historical
   STAFF role has been migrated to STORE_STAFF (role_id 2 keeps its id so existing staff accounts follow).
   Idempotent: safe to run again; refresh only the obsolete role descriptions below.

   Usage: mysql -h <host> -P <port> -u <user> <db> < database/seed/01_reference_data.sql
   ============================================================================= */
SET NAMES utf8mb4;

INSERT IGNORE INTO shipping_regions (region_code, fee, free_shipping_threshold) VALUES
    ('SOUTH', 30000, 500000), ('CENTRAL', 35000, 700000), ('NORTH', 40000, 800000);

-- Migrate an existing historical STAFF row (role_id 2) to STORE_STAFF before inserting the reference list.
UPDATE roles SET name = 'STORE_STAFF', description = 'Nhân viên chi nhánh cửa hàng (tiếp nhận đơn nhận tại cửa hàng)'
WHERE role_id = 2 AND name = 'STAFF';

UPDATE roles SET description = 'Chăm sóc khách hàng'
WHERE name = 'CS_AGENT' AND description = 'Chăm sóc khách hàng (dự kiến P2, chưa kích hoạt)';

INSERT INTO roles (role_id, name, description)
VALUES
    (1, 'CUSTOMER',          'Khách hàng mua sắm'),
    (2, 'STORE_STAFF',       'Nhân viên chi nhánh cửa hàng (tiếp nhận đơn nhận tại cửa hàng)'),
    (3, 'ADMIN',             'Quản trị viên toàn chuỗi'),
    (4, 'WAREHOUSE_MANAGER', 'Quản lý kho tổng'),
    (5, 'WAREHOUSE_STAFF',   'Nhân viên kho tổng'),
    (6, 'STORE_MANAGER',     'Quản lý chi nhánh cửa hàng'),
    (7, 'CS_AGENT',          'Chăm sóc khách hàng')
ON DUPLICATE KEY UPDATE
    description = roles.description;

SELECT CASE
    WHEN (SELECT COUNT(*) FROM roles WHERE name IN (
            'CUSTOMER', 'ADMIN', 'WAREHOUSE_MANAGER', 'WAREHOUSE_STAFF',
            'STORE_MANAGER', 'STORE_STAFF', 'CS_AGENT')) = 7
     AND (SELECT COUNT(*) FROM roles) = 7
    THEN 'Reference data ready: roles CUSTOMER, ADMIN, WAREHOUSE_MANAGER, WAREHOUSE_STAFF, STORE_MANAGER, STORE_STAFF, CS_AGENT.'
    ELSE (SELECT 'roles must hold exactly the 7 reference roles.' UNION ALL SELECT 'abort')
END AS reference_data_status;
