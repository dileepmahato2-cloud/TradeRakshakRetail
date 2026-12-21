#!/usr/bin/env bash
# =============================================================================
#  PREDEPLOY-BACKUP.sh  -  run ON THE SERVER, from the application folder.
# =============================================================================
#  Before a deploy that carries database migrations:
#
#    ./PREDEPLOY-BACKUP.sh            backup + checks. Deploy only if it ends in
#                                      "SAFE TO DEPLOY" (exit code 0).
#    ./PREDEPLOY-BACKUP.sh --verify   after the deploy and restart: confirms every
#                                      migration applied (exit code 0) or not (1).
#    ./PREDEPLOY-BACKUP.sh --print-version
#                                   prints the applied Flyway version and exits. Read over ssh by
#                                   REHEARSE-MIGRATION.ps1 -Server, to prove a dump came from here.
#    ./PREDEPLOY-BACKUP.sh --if-pending
#                                      what start.sh runs before every start: backs up
#                                      ONLY when the build carries a migration the
#                                      database has not applied; otherwise does nothing.
#                                      An ordinary restart takes no backup.
#
#  What the backup run does, in order, stopping at the first problem:
#    1. pg_dump -Fc of the database into $PREDEPLOY_BACKUP_DIR (default ~/traderakshak-backups,
#       outside the application folder - a backup inside the thing it protects is
#       not a backup).
#    2. Proves the dump is usable: non-trivial size, pg_restore --list reads it, and
#       it holds the candle table and the migration history.
#    3. Lists which migrations the new build will apply.
#    4. Pre-checks V73: it creates a UNIQUE index, which fails on duplicate rows.
#    5. Keeps the newest $KEEP_COUNT predeploy dumps, deletes older ones.
#    6. Prints the command to copy the dump to your PC.
#
#  It only READS the database. Nothing is changed, dropped or migrated by it.
#
#  Credentials: the same .env start-server.sh uses (DATABASE_URL, POSTGRES_USER,
#  POSTGRES_PASSWORD). Without POSTGRES_USER it falls back to `sudo -u postgres`.
# =============================================================================

set -euo pipefail
cd "$(dirname "$0")"

MODE="${1:-backup}"
# Its own name: BACKUP_DIR belongs to the application (application.yml backup-dir) and
# .env sets it to ./backups - inside the folder this backup is meant to protect.
DUMP_DIR="${PREDEPLOY_BACKUP_DIR:-$HOME/traderakshak-backups}"
KEEP_COUNT="${KEEP_COUNT:-10}"
MIN_DUMP_BYTES=$((1024 * 1024))          # a real dump of this database is hundreds of MB
MIGRATION_DIR="backend/src/main/resources/db/migration/postgresql"

# Migration file names. From the source folder when there is one (a checkout that start.sh builds);
# otherwise from inside the jar that will start (a release folder that holds only the jar). Without
# the second, a jar-only server saw "no pending migrations" and started without the backup.
migration_names() {
  [ -d "$MIGRATION_DIR" ] && { ls "$MIGRATION_DIR"; return 0; }
  local j="${JAR:-}"
  [ -n "$j" ] && [ -f "$j" ] || j="traderakshak.jar"
  [ -f "$j" ] || j="$(ls -t backend/target/traderakshak-backend-*.jar 2>/dev/null | grep -v '\.original$' | head -1 || true)"
  [ -n "$j" ] && [ -f "$j" ] || return 0
  { if command -v unzip >/dev/null 2>&1; then unzip -Z1 "$j"; else jar tf "$j"; fi; } 2>/dev/null \
    | sed -n 's#^BOOT-INF/classes/db/migration/postgresql/##p' | grep '\.sql$' || true
}
have_migrations() { [ -n "$(migration_names | head -1)" ]; }

ok()   { echo "  [OK] $*"; }
info() { echo "  [..] $*"; }
fail() { echo "  [!]  $*" >&2; echo; echo "  NOT SAFE TO DEPLOY - fix the above first." >&2; exit 1; }

# ── Connection, from .env like start-server.sh ───────────────────────────────
if [ -f .env ]; then set -a; . ./.env; set +a; fi
URL="${DATABASE_URL:-jdbc:postgresql://127.0.0.1:5432/traderakshak}"
HOSTPORTDB="$(printf '%s' "$URL" | sed -e 's#^jdbc:postgresql://##' -e 's#?.*$##')"
DB_NAME="${HOSTPORTDB##*/}"
HOSTPORT="${HOSTPORTDB%%/*}"
DB_HOST="${HOSTPORT%%:*}"
DB_PORT="5432"; [[ "$HOSTPORT" == *:* ]] && DB_PORT="${HOSTPORT##*:}"

if [ -n "${POSTGRES_USER:-}" ]; then
  export PGPASSWORD="${POSTGRES_PASSWORD:-}"
  CONN=(-h "$DB_HOST" -p "$DB_PORT" -U "$POSTGRES_USER")
  AS=()
else
  CONN=(-p "$DB_PORT")
  # -n when unattended (start.sh, systemd): fail at once instead of waiting forever on a
  # password prompt nobody will see.
  if [ -t 0 ]; then AS=(sudo -u postgres); else AS=(sudo -n -u postgres); fi
fi
psql_q() { "${AS[@]}" psql "${CONN[@]}" -d "$DB_NAME" -At -v ON_ERROR_STOP=1 -c "$1"; }

for t in psql pg_dump pg_restore; do
  command -v "$t" >/dev/null 2>&1 || fail "$t not found. Install the PostgreSQL client tools."
done

echo
echo "  Database: $DB_NAME on $DB_HOST:$DB_PORT"
psql_q "SELECT 1" >/dev/null 2>&1 || fail "Cannot connect to $DB_NAME. Check .env (DATABASE_URL, POSTGRES_USER, POSTGRES_PASSWORD)."

applied_max() { psql_q "SELECT COALESCE(MAX(version::int),0) FROM flyway_schema_history WHERE success AND version ~ '^[0-9]+$'"; }

# Migration files the database has NOT applied, as "V<n>  <description>" lines. Version by
# version, not "newer than the highest": Flyway runs out-of-order here, so a V62 added after
# V70 is pending although 62 < 70.
pending_list() {
  have_migrations || return 0
  local applied
  # tr -d '\r': psql on Windows ends lines with CRLF, and "74\r" never matches "74".
  applied="$(psql_q "SELECT version FROM flyway_schema_history WHERE success AND version ~ '^[0-9.]+$'" | tr -d '\r' | tr '\n' ' ')"
  migration_names | sed -n 's/^V\([0-9.]*\)__\(.*\)\.sql$/\1 \2/p' | sort -n \
    | awk -v a=" $applied " 'index(a, " " $1 " ") == 0 {print "V"$1"  "$2}'
}
history_exists() { [ "$(psql_q "SELECT to_regclass('public.flyway_schema_history') IS NOT NULL" | tr -d '\r')" = "t" ]; }

# ── --print-version: just the applied version, for a caller over ssh ─────────
# REHEARSE-MIGRATION.ps1 on a workstation reads this to check that the dump it is about to
# rehearse really came from this server. One line, one number, nothing else - the parsing of
# DATABASE_URL lives here and nowhere else, so the two cannot drift.
if [ "$MODE" = "--print-version" ]; then
  if ! history_exists; then echo "0"; exit 0; fi
  applied_max | tr -d '\r'
  exit 0
fi

# ── --if-pending: start.sh, before every start ───────────────────────────────
if [ "$MODE" = "--if-pending" ]; then
  if ! history_exists; then
    ok "New database (no migration history yet) - nothing to back up."
    exit 0
  fi
  PENDING="$(pending_list)"
  if [ -z "$PENDING" ]; then
    ok "No pending database migrations - no backup needed."
    exit 0
  fi
  echo "  This build will change the database schema:"
  printf '%s\n' "$PENDING" | sed 's/^/         /'
  info "Taking a backup first (only because of the migrations above)."
  MODE="backup"
fi

# ── --verify: after the deploy ───────────────────────────────────────────────
if [ "$MODE" = "--verify" ]; then
  echo
  psql_q "SELECT rpad(version,6)||' '||rpad(CASE WHEN success THEN 'ok' ELSE 'FAILED' END,7)||' '||to_char(installed_on,'YYYY-MM-DD HH24:MI')||'  '||description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 6" | sed 's/^/     /'
  echo
  FAILED="$(psql_q "SELECT COUNT(*) FROM flyway_schema_history WHERE NOT success")"
  [ "$FAILED" = "0" ] || { echo "  [!]  $FAILED migration(s) recorded as FAILED. Put the previous build back and send this output." >&2; exit 1; }
  HAVE="$(applied_max)"
  if have_migrations; then
    LEFT="$(pending_list)"
    if [ -n "$LEFT" ]; then
      printf '%s\n' "$LEFT" | sed 's/^/         /' >&2
      echo "  [!]  The migrations above are not applied. Did the application start? Check logs/." >&2
      exit 1
    fi
    ok "All migrations applied: database at V$HAVE."
  else
    ok "Database at V$HAVE, no failed migrations."
  fi
  exit 0
fi

[ "$MODE" = "backup" ] || { echo "Usage: $0 [--verify | --if-pending | --print-version]" >&2; exit 2; }

# ── 1. Dump ──────────────────────────────────────────────────────────────────
mkdir -p "$DUMP_DIR"
DUMP_DIR="$(cd "$DUMP_DIR" && pwd)"
STAMP="$(date +%Y%m%d-%H%M%S)"
OUT="$DUMP_DIR/${DB_NAME}-predeploy-${STAMP}.dump"
info "Database size: $(psql_q "SELECT pg_size_pretty(pg_database_size(current_database()))")"
info "Backing up to $OUT (a few minutes; the application can stay running)"
if ! "${AS[@]}" pg_dump "${CONN[@]}" -Fc "$DB_NAME" > "$OUT" 2> "$DUMP_DIR/pg_dump-last-error.txt"; then
  cat "$DUMP_DIR/pg_dump-last-error.txt" >&2
  rm -f "$OUT"
  fail "pg_dump failed (its message is above). No backup was written."
fi
rm -f "$DUMP_DIR/pg_dump-last-error.txt"

# ── 2. Prove it is usable ────────────────────────────────────────────────────
SIZE="$(stat -c %s "$OUT" 2>/dev/null || wc -c < "$OUT")"
[ "$SIZE" -ge "$MIN_DUMP_BYTES" ] || fail "Dump is only $SIZE bytes - too small to be this database."
LIST="$("${AS[@]}" pg_restore --list < "$OUT" 2>&1)" || fail "pg_restore cannot read the dump: $LIST"
for t in broker_market_candles flyway_schema_history users; do
  grep -q "TABLE DATA public $t " <<< "$LIST" || fail "Dump has no data for table '$t'."
done
ok "Backup written and readable: $OUT ($(du -h "$OUT" | cut -f1))"

# ── 3. What the new build will apply ─────────────────────────────────────────
HAVE="$(applied_max)"
ok "Database is at migration V$HAVE."
PENDING="$(pending_list)"
if [ -n "$PENDING" ]; then echo "       Will apply on restart:"; printf '%s\n' "$PENDING" | sed 's/^/         /'; else ok "No pending migrations."; fi

# ── 4. V73 pre-check: its UNIQUE index fails on duplicate rows ───────────────
if printf '%s\n' "$PENDING" | grep -q '^V73 '; then
  DUPS="$(psql_q "SELECT COUNT(*) FROM (SELECT 1 FROM volbreakout_shortlist GROUP BY user_id, institution_id, strategy_key, trade_date, symbol HAVING COUNT(*) > 1) d")"
  if [ "$DUPS" != "0" ]; then
    psql_q "SELECT user_id||' | '||institution_id||' | '||strategy_key||' | '||trade_date||' | '||symbol||' | '||COUNT(*) FROM volbreakout_shortlist GROUP BY user_id, institution_id, strategy_key, trade_date, symbol HAVING COUNT(*) > 1 LIMIT 20" | sed 's/^/         /' >&2
    fail "V73 would fail: $DUPS duplicate group(s) in volbreakout_shortlist (listed above). Send this list before deploying."
  fi
  ok "V73 pre-check: no duplicate rows in volbreakout_shortlist."
fi

# ── 5. Retention ─────────────────────────────────────────────────────────────
ls -1t "$DUMP_DIR"/"${DB_NAME}"-predeploy-*.dump 2>/dev/null | tail -n +$((KEEP_COUNT + 1)) | while read -r old; do
  rm -f "$old" && info "Removed old backup $(basename "$old")"
done

# ── 6. Done ──────────────────────────────────────────────────────────────────
echo
echo "  SAFE TO DEPLOY."
echo
echo "  Now copy this backup to your PC (run on the PC; COPY-SERVER-BACKUP.bat does it for you):"
echo "    scp -i <key.pem> $(whoami)@<server>:$OUT E:\\TradeRakshak-Backups\\"
echo
echo "  Stored broker logins are encrypted with a key that is NOT in this backup. After the first"
echo "  start of this version, copy the data/keys folder once to a safe place as well."
echo
echo "  After deploying and restarting:  ./PREDEPLOY-BACKUP.sh --verify"
exit 0
