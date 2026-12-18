# OneShop — MySQL 8

MySQL 8+ (`InnoDB`, charset `utf8mb4`, collation `utf8mb4_0900_ai_ci`). Hibernate only **validates** (`ddl-auto=validate` in every profile): the schema is owned by the SQL in this folder, never by the application.

```text
database/
├── schema/01_schema.sql             Canonical schema: all 44 tables, constraints, virtual columns, and indexes (runs against an already-selected DB)
├── seed/
│   ├── 01_reference_data.sql        EVERY environment: the 7 roles CUSTOMER, ADMIN, WAREHOUSE_MANAGER, WAREHOUSE_STAFF, STORE_MANAGER, STORE_STAFF, CS_AGENT (idempotent)
│   ├── 02_bootstrap_admin.sql       PRODUCTION: the first administrator, from a BCrypt hash (idempotent)
│   ├── 20_demo_data.sql             DEMO ONLY: catalog, branches, demo accounts, stock, one promotion
│   └── 99_validate_demo_data.sql    Read-only invariant checks of the demo data
└── test/test_fixture_seed.sql       Automated tests only: scenario fixture (6 branches, 8 sample orders)
```

> Legacy SQL Server incremental upgrade scripts (`migrations/` and `migrations/rollback/`) were removed when porting to MySQL 8; `database/schema/01_schema.sql` is the single canonical schema source for fresh MySQL databases.

## New database initialization

`scripts/db/Initialize-OneShopDatabase.ps1` (Windows) or `scripts/db/initialize-database.sh` (Linux/macOS/Git Bash) create the target database (`utf8mb4` / `utf8mb4_0900_ai_ci`) if it does not yet exist, refuse any database that already contains tables, and run the SQL files in order, stopping at the first error.

The initializers read the MySQL password from `MYSQL_PWD` or `DB_PASSWORD` (never from command-line arguments). They use the `mysql` CLI if installed (on `PATH` or under `C:\Program Files\MySQL\MySQL Server *\bin\mysql.exe`), and automatically fall back to `scripts/db/MySqlScriptRunner.java` (Java 21 + `mysql-connector-j` from `~/.m2`) when `mysql` is not present.

| Mode | Runs | Use for |
|---|---|---|
| `Production` | schema → reference data → first administrator | production: no demo accounts, no demo orders |
| `Demo` | schema → reference data → demo data → validation | development, demos, UAT |
| `Test` | schema → test fixture | databases named `oneshop*_test` for `./mvnw test` |
| `Empty` | schema → reference data | when you create users yourself |

### Examples (PowerShell)

```powershell
$env:DB_PASSWORD = '...'   # or load from your secret store / .env

# Empty (schema + 7 roles)
.\scripts\db\Initialize-OneShopDatabase.ps1 -Server localhost -Port 3306 -User root -Database oneshop -Mode Empty

# Test fixture (for ./mvnw test)
.\scripts\db\Initialize-OneShopDatabase.ps1 -Server localhost -Port 3306 -User root -Database oneshop_test -Mode Test

# Production (with first admin BCrypt hash)
.\scripts\db\Initialize-OneShopDatabase.ps1 -Server localhost -Port 3306 -User root -Database oneshop -Mode Production `
    -AdminEmail owner@example.com -AdminUserName admin -AdminFullName "Owner" -AdminPasswordHash '<bcrypt>'
```

### Examples (Bash)

```bash
export DB_PASSWORD='...'
scripts/db/initialize-database.sh localhost root oneshop empty
scripts/db/initialize-database.sh localhost root oneshop_test test
scripts/db/initialize-database.sh localhost root oneshop production owner@example.com admin "Owner" '<bcrypt-hash>'
scripts/db/initialize-database.sh localhost root oneshop demo '<bcrypt-hash>'
```

A password is never written into SQL. Produce the BCrypt hash with the application's own encoder: `scripts/db/New-PasswordHash.ps1` / `scripts/db/new-password-hash.sh` (needs `target/oneshop.jar`).

Demo accounts (`seed/20_demo_data.sql`) share the password whose hash you pass in (`@SeedPasswordHash`); log in with the e-mail or user name: `admin@example.com` (ADMIN), `manager.whhcm@` / `staff.whhcm@example.com` (WAREHOUSE_MANAGER / WAREHOUSE_STAFF, kho tổng `WH-HCM`), `manager.thuduc@example.com` (STORE_MANAGER, Thủ Đức), `staff.thuduc|govap|quan7|quan10|binhthanh@example.com` (STORE_STAFF, one Store each; Bình Thạnh is suspended), `cs.agent@example.com` (CS_AGENT, no store), `khachhang1…6@example.com`. Home delivery ships only from the warehouse (retail `delivery_enabled = 0`); the warehouse holds two SEALED FEFO lots per SKU. The demo data refuses any database that already holds other users/stores, and loading it twice changes nothing. Orders, payments and reviews for the demo are created by the application services with the opt-in profile `demo-seed`.

## MySQL 8 schema notes

- Types ported from SQL Server: `NVARCHAR(n)` → `VARCHAR(n)` (`utf8mb4` / `utf8mb4_0900_ai_ci`), `NVARCHAR(MAX)` → `LONGTEXT`, `DATETIME2` → `DATETIME(6)`, `SYSDATETIME()` → `CURRENT_TIMESTAMP(6)`, `IDENTITY(1,1)` → `AUTO_INCREMENT`, `UNIQUEIDENTIFIER` → `CHAR(36)`, `BIT` → `TINYINT(1)`.
- `CHECK` constraints are enforced natively by MySQL 8.0.16+.
- Filtered unique indexes from SQL Server:
  - Single-column `WHERE col IS NOT NULL` indexes (`UX_users_user_name`, `UX_payments_provider_order_code`, `UX_payments_provider_link`, `UX_payment_refunds_evidence`, `UX_reviews_order_item`) use standard MySQL `UNIQUE INDEX`, which permits multiple `NULL` values while enforcing uniqueness for non-`NULL` values.
  - Conditional filtered unique indexes (`UX_ssa_one_active_store_per_user`, `UX_product_images_one_primary`, `UX_payments_one_pending_payos`, `UX_payment_refunds_goods`, `UX_payment_refunds_shipping`, `UX_payment_refunds_whole`, `UX_payment_refunds_return`, `UX_reviews_legacy_user_product`) use `VIRTUAL` generated columns (evaluating to `NULL` when the predicate is false) paired with a `UNIQUE INDEX`.

## Re-running initialization

`Initialize-OneShopDatabase.ps1` / `initialize-database.sh` refuse non-empty databases to protect existing data. To re-initialize a local/test database cleanly from scratch:

```sql
DROP DATABASE IF EXISTS oneshop_test;
```

Then re-run the initializer (`-Mode Test`, `-Mode Empty`, etc.). Individually, `01_schema.sql` (`CREATE TABLE IF NOT EXISTS`) and `01_reference_data.sql` (`ON DUPLICATE KEY UPDATE`) are idempotent-safe.
