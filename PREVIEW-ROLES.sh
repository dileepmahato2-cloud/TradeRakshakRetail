#!/usr/bin/env bash
# =============================================================================
#  PREVIEW-ROLES.sh  -  run ON THE SERVER, from the application folder, BEFORE
#  the deploy that adds roles and permissions (migration V82).
# =============================================================================
#  Lists every login with the role it will get, so it can be checked first.
#  It only READS the database. To change a role afterwards, change the login's
#  user type or institute on the Users screen; the role follows by itself.
#
#  Credentials: the same .env start-server.sh uses (DATABASE_URL, POSTGRES_USER,
#  POSTGRES_PASSWORD). Without POSTGRES_USER it falls back to `sudo -u postgres`.
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")"
if [ -f .env ]; then set -a; . ./.env; set +a; fi
URL="${DATABASE_URL:-jdbc:postgresql://127.0.0.1:5432/traderakshak}"
REST="$(printf '%s' "$URL" | sed -e 's#^jdbc:postgresql://##' -e 's#?.*$##')"
DB_NAME="${REST##*/}"; HOSTPORT="${REST%%/*}"; DB_HOST="${HOSTPORT%%:*}"
DB_PORT="5432"; [[ "$HOSTPORT" == *:* ]] && DB_PORT="${HOSTPORT##*:}"
if [ -n "${POSTGRES_USER:-}" ]; then
  export PGPASSWORD="${POSTGRES_PASSWORD:-}"
  RUN=(psql -h "$DB_HOST" -p "$DB_PORT" -U "$POSTGRES_USER")
else
  RUN=(sudo -u postgres psql -p "$DB_PORT")
fi

# The same expression as V82__roles_and_permissions.sql; a test keeps the two equal.
"${RUN[@]}" -d "$DB_NAME" -v ON_ERROR_STOP=1 -P pager=off <<'SQL'
SET default_transaction_read_only = on;
SELECT u.id, u.name, u.email, u.status, COALESCE(i.name, '(none)') AS institute, u.user_type AS current_type,
    CASE regexp_replace(lower(trim(COALESCE(NULLIF(trim(user_type), ''), role, ''))), '[^a-z0-9]+', '_', 'g')
        WHEN 'super_admin'       THEN 'SUPER_ADMIN'
        WHEN 'platform_admin'    THEN 'ADMIN'
        WHEN 'admin'             THEN 'ADMIN'
        WHEN 'institution_admin' THEN 'INSTITUTE'
        WHEN 'trainer'           THEN 'FACILITATOR'
        WHEN 'distributor'       THEN 'DISTRIBUTOR'
        WHEN 'paid_subscriber'   THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'free_trial'        THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'user'              THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'level_1'           THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'level_2'           THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'level_3'           THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'agent_l1'          THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'agent_l2'          THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        WHEN 'agent_l3'          THEN CASE WHEN COALESCE(institution_id, 1) = 1 THEN 'RETAIL' ELSE 'STUDENT' END
        ELSE 'STAFF'
    END AS new_role
FROM users u LEFT JOIN institutions i ON i.id = u.institution_id
ORDER BY new_role, u.id;
SQL
