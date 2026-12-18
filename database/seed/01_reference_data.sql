/* =============================================================================
   OneShop - REFERENCE data required in EVERY environment (development, test, production).

   The three application roles. The application and the CHECK constraint on roles know exactly these names.
   Idempotent: safe to run again; it never changes an existing role row.

   Usage: mysql -h <host> -P <port> -u <user> <db> < database/seed/01_reference_data.sql
   ============================================================================= */
SET NAMES utf8mb4;

INSERT INTO roles (role_id, name, description)
VALUES
    (1, 'CUSTOMER', 'Khách hàng mua sắm'),
    (2, 'STAFF',    'Nhân viên chi nhánh cửa hàng'),
    (3, 'ADMIN',    'Quản trị viên toàn chuỗi')
ON DUPLICATE KEY UPDATE
    description = roles.description;

SELECT CASE
    WHEN (SELECT COUNT(*) FROM roles WHERE name IN ('CUSTOMER', 'STAFF', 'ADMIN')) = 3
     AND (SELECT COUNT(*) FROM roles) = 3
    THEN 'Reference data ready: roles CUSTOMER, STAFF, ADMIN.'
    ELSE (SELECT 'roles must hold exactly CUSTOMER, STAFF and ADMIN.' UNION ALL SELECT 'abort')
END AS reference_data_status;
