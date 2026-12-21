#!/usr/bin/env bash
# Initializes a NEW OneShop MySQL 8 database: schema + reference data + (optional) first admin / demo data / test fixture.
# Linux/macOS/Git-Bash counterpart of Initialize-OneShopDatabase.ps1.
# Uses `mysql` CLI if installed; otherwise falls back to Java 21 + scripts/db/MySqlScriptRunner.java + mysql-connector-j in ~/.m2.
#
#   export DB_PASSWORD='...'   # or MYSQL_PWD (never on the command line)
#   scripts/db/initialize-database.sh <host> <user> <database> empty
#   scripts/db/initialize-database.sh <host> <user> <database> production <admin-email> <admin-username> "<full name>" '<bcrypt-hash>'
#   scripts/db/initialize-database.sh <host> <user> <database> demo '<bcrypt-hash>'
#   scripts/db/initialize-database.sh <host> <user> <database> test     # automated-test fixture; database name must be oneshop*_test
# DB_PORT overrides 3306. DB_USE_SSL=true enables TLS.
set -euo pipefail
[ $# -ge 4 ] || { sed -n '2,12p' "$0"; exit 2; }
HOST=$1; USER_=$2; DB=$3; MODE=$4; shift 4
PORT=${DB_PORT:-3306}

PASS=${MYSQL_PWD:-${DB_PASSWORD:-}}
[ -n "$PASS" ] || { echo "Set MYSQL_PWD or DB_PASSWORD first" >&2; exit 2; }
export MYSQL_PWD="$PASS"

[[ "$DB" =~ ^[A-Za-z0-9_]+$ ]] || { echo "Database name: letters, digits, underscore only" >&2; exit 2; }

case "$MODE" in
  production) [ $# -eq 4 ] || { echo "production needs: <admin-email> <admin-username> <full name> <bcrypt-hash>" >&2; exit 2; } ;;
  demo)       [ $# -eq 1 ] || { echo "demo needs: <bcrypt-hash>" >&2; exit 2; } ;;
  test)       [[ "$DB" =~ ^oneshop[A-Za-z0-9_]*_test$ ]] || { echo "test mode needs a database named oneshop*_test" >&2; exit 2; } ;;
  empty)      ;;
  *)          echo "mode must be empty|production|demo|test" >&2; exit 2 ;;
esac

cd "$(dirname "$0")/../.."

MYSQL_BIN=""
if command -v mysql >/dev/null 2>&1; then
  MYSQL_BIN="$(command -v mysql)"
fi

JAR_PATH=""
if [ -z "$MYSQL_BIN" ]; then
  JAR_PATH=$(find "${HOME}/.m2/repository/com/mysql/mysql-connector-j" -name "mysql-connector-j-*.jar" ! -name "*-sources.jar" ! -name "*-javadoc.jar" 2>/dev/null | sort -V | tail -n 1 || true)
  [ -n "$JAR_PATH" ] || { echo "Neither mysql CLI nor ~/.m2 mysql-connector-j jar was found." >&2; exit 1; }
fi

sql_escape() {
  local s="$1"
  s="${s//\\/\\\\}"
  s="${s//\'/\'\'}"
  printf "'%s'" "$s"
}

run_query() {
  local target_db=$1; local sql=$2
  if [ -n "$MYSQL_BIN" ]; then
    local args=(-h "$HOST" -P "$PORT" -u "$USER_" --default-character-set=utf8mb4 -N -B)
    [ "${DB_USE_SSL:-false}" = "true" ] && args+=(--ssl-mode=REQUIRED)
    [ -n "$target_db" ] && args+=("$target_db")
    "$MYSQL_BIN" "${args[@]}" -e "$sql"
  else
    local args=(--host "$HOST" --port "$PORT" --user "$USER_" --db "${target_db:--}" --query "$sql")
    [ "${DB_USE_SSL:-false}" = "true" ] && args+=(--ssl)
    java -cp "$JAR_PATH" scripts/db/MySqlScriptRunner.java "${args[@]}" | tail -n +2
  fi
}

run_file() {
  local target_db=$1; local file=$2; shift 2
  if [ -n "$MYSQL_BIN" ]; then
    local args=(-h "$HOST" -P "$PORT" -u "$USER_" --default-character-set=utf8mb4)
    [ "${DB_USE_SSL:-false}" = "true" ] && args+=(--ssl-mode=REQUIRED)
    args+=("$target_db")
    {
      echo "SET NAMES utf8mb4;"
      for kv in "$@"; do
        local k="${kv%%=*}"
        local v="${kv#*=}"
        echo "SET @${k} = $(sql_escape "$v");"
      done
      cat "$file"
    } | "$MYSQL_BIN" "${args[@]}"
  else
    local args=(--host "$HOST" --port "$PORT" --user "$USER_" --db "$target_db" --file "$file")
    [ "${DB_USE_SSL:-false}" = "true" ] && args+=(--ssl)
    for kv in "$@"; do
      args+=(--var "$kv")
    done
    java -cp "$JAR_PATH" scripts/db/MySqlScriptRunner.java "${args[@]}"
  fi
}

SCHEMA_EXISTS=$(run_query "" "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = '$DB';" | tr -d '[:space:]')
if [ "$SCHEMA_EXISTS" = "0" ]; then
  echo "0/3 creating database $DB (utf8mb4 / utf8mb4_0900_ai_ci)"
  run_query "" "CREATE DATABASE \`$DB\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;" >/dev/null
else
  TABLE_COUNT=$(run_query "" "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '$DB';" | tr -d '[:space:]')
  if [ "$TABLE_COUNT" != "0" ]; then
    echo "Database '$DB' already contains $TABLE_COUNT table(s). Refusing to overwrite a non-empty database." >&2
    exit 1
  fi
fi

echo "1/3 schema -> $DB"
run_file "$DB" "database/schema/01_schema.sql"

if [ "$MODE" = "test" ]; then
  echo "2/2 test fixture (6 branches, 8 sample orders, roles, accounts)"
  run_file "$DB" "database/test/test_fixture_seed.sql"
  echo Done.
  exit 0
fi

echo "2/3 reference data"
run_file "$DB" "database/seed/01_reference_data.sql"

case "$MODE" in
  production)
    echo "3/3 first administrator"
    run_file "$DB" "database/seed/02_bootstrap_admin.sql" \
      "AdminEmail=$1" "AdminUserName=$2" "AdminFullName=$3" "AdminPasswordHash=$4"
    ;;
  demo)
    echo "3/3 demo data"
    run_file "$DB" "database/seed/20_demo_data.sql" "SeedPasswordHash=$1"
    run_file "$DB" "database/seed/30_demo_product_groups.sql"
    run_file "$DB" "database/seed/99_validate_demo_data.sql"
    ;;
  empty)
    echo "3/3 nothing more (Empty mode)"
    ;;
esac
echo Done.
