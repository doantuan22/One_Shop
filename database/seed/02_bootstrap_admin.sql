/* =============================================================================
   OneShop - FIRST ADMINISTRATOR for a production database (no demo accounts, no demo data).

   The administrator then creates Stores, Staff and the catalog from the /admin screens.
   The password is NEVER passed in clear text: supply the BCrypt hash produced by the application's own encoder
   (scripts/db/New-PasswordHash.ps1 or scripts/db/new-password-hash.sh).

   Expected MySQL session variables (supplied by Initialize-OneShopDatabase.ps1 / initialize-database.sh):
     SET @AdminEmail        = 'owner@example.com';
     SET @AdminUserName     = 'admin';
     SET @AdminFullName     = 'Owner';
     SET @AdminPasswordHash = '<60-char BCrypt hash>';

   Idempotent: does nothing if an ADMIN account already exists. Run database/seed/01_reference_data.sql first.
   ============================================================================= */
SET NAMES utf8mb4;

SELECT CASE
    WHEN @AdminPasswordHash IS NOT NULL AND @AdminPasswordHash LIKE '$2%$%' AND CHAR_LENGTH(@AdminPasswordHash) = 60
    THEN 'OK'
    ELSE (SELECT 'AdminPasswordHash must be a 60 character BCrypt hash.' UNION ALL SELECT 'abort')
END AS check_admin_password_hash;

SELECT CASE
    WHEN @AdminEmail IS NOT NULL AND @AdminEmail LIKE '_%@_%._%'
    THEN 'OK'
    ELSE (SELECT 'AdminEmail is not an e-mail address.' UNION ALL SELECT 'abort')
END AS check_admin_email;

SELECT CASE
    WHEN EXISTS (SELECT 1 FROM roles WHERE name = 'ADMIN')
    THEN 'OK'
    ELSE (SELECT 'Run database/seed/01_reference_data.sql first (ADMIN role is missing).' UNION ALL SELECT 'abort')
END AS check_admin_role;

SELECT CASE
    WHEN EXISTS (
        SELECT 1 FROM users u
        JOIN roles r ON r.role_id = u.role_id
        WHERE r.name = 'ADMIN'
    )
    OR NOT EXISTS (
        SELECT 1 FROM users
        WHERE email = @AdminEmail OR (@AdminUserName IS NOT NULL AND user_name = @AdminUserName)
    )
    THEN 'OK'
    ELSE (SELECT 'That e-mail or user name is already used by another account.' UNION ALL SELECT 'abort')
END AS check_admin_uniqueness;

INSERT INTO users (role_id, email, user_name, password_hash, full_name, status)
SELECT r.role_id, @AdminEmail, @AdminUserName, @AdminPasswordHash, @AdminFullName, 'ACTIVE'
FROM roles r
WHERE r.name = 'ADMIN'
  AND NOT EXISTS (
      SELECT 1 FROM users u WHERE u.role_id = r.role_id
  );

SELECT CASE
    WHEN EXISTS (
        SELECT 1 FROM users u
        JOIN roles r ON r.role_id = u.role_id
        WHERE r.name = 'ADMIN'
    )
    THEN 'Administrator account ready.'
    ELSE (SELECT 'Administrator account was not created.' UNION ALL SELECT 'abort')
END AS bootstrap_admin_status;
