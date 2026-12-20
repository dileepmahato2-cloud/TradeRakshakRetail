#!/bin/bash
# =============================================================================
#  TradeRakshak - Linux start (the counterpart of START.bat)
#
#  1. Refuses to start a second copy.
#  2. Rebuilds first when any source is newer than the jar, so a `git pull`
#     followed by ./start.sh runs the code that was pulled - not the previous
#     build under the new code's name:
#        no jar, or frontend changed  -> full build (Angular + backend)
#        only backend changed         -> backend build, reusing the Angular build
#  3. Hands over to start-server.sh, which owns the heap budget, the OOM guard
#     and the production-credential check.
#
#  Run it as `bash start.sh` if the file is not executable after a checkout.
#  Stop with ./stop.sh (saves the open candle) or Ctrl+C.
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")"
APP_DIR="$(pwd)"

if [ -x "$APP_DIR/jdk21/bin/java" ]; then
    export JAVA_HOME="$APP_DIR/jdk21"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

set -a; source "$APP_DIR/.env" 2>/dev/null || true; set +a
APP_PORT="${PORT:-8080}"

# The running app, whatever the jar is called: backend/target/traderakshak-backend-*.jar from a
# build, or a traderakshak.jar copied in by hand (start-server.sh's default). Matching only
# "traderakshak-backend" missed the second, so stop.sh said "Not running" while it ran.
APP_PAT='traderakshak[^/ ]*\.jar'
if pgrep -f "$APP_PAT" >/dev/null 2>&1; then
    echo ""
    echo "  TradeRakshak is ALREADY RUNNING - open http://localhost:${APP_PORT}"
    echo "  To restart: ./stop.sh, then ./start.sh"
    echo ""
    exit 0
fi

newest_jar() {
    ls -t "$APP_DIR"/backend/target/traderakshak-backend-*.jar 2>/dev/null | grep -v '\.original$' | head -1 || true
}

# Everything that ends up in the jar. Kept in step with START.bat and install.sh.
FRONTEND_SOURCES=(frontend/src frontend/package.json frontend/package-lock.json frontend/angular.json
                  frontend/tailwind.config.js frontend/tsconfig.json frontend/tsconfig.app.json)
BACKEND_SOURCES=(backend/src/main/java backend/pom.xml backend/src/main/resources/application.yml
                 backend/src/main/resources/db backend/src/main/resources/logback-spring.xml
                 backend/src/main/resources/access backend/src/main/resources/strategy-builder
                 backend/src/main/resources/support-templates)

newer_than() {   # first file under the given paths that is newer than $1, or nothing
    local ref="$1"; shift
    local existing=()
    for p in "$@"; do [ -e "$APP_DIR/$p" ] && existing+=("$APP_DIR/$p"); done
    [ ${#existing[@]} -eq 0 ] && return 0
    find "${existing[@]}" -type f -newer "$ref" -print -quit 2>/dev/null || true
}

# The rule engine is one TypeScript source built into THREE artefacts, and no Maven step
# rebuilds any of them. A change to the engine that is not rebuilt is the quiet kind of wrong:
# the browser gets the new catalogue while the server keeps the old evaluator, so a filter the
# screen offers silently scores zero. On 2026-12-21 the server bundle was two indicator outputs
# behind for exactly this reason. Skipped without comment on a server that has no tools/ copy,
# which is the normal case when only a jar was deployed.
ENGINE_SRC="$APP_DIR/tools/strategy-builder/src"
if [ -d "$ENGINE_SRC" ]; then
    ENGINE_OUT=("$APP_DIR/backend/src/main/resources/strategy-builder/engine.mjs"
                "$APP_DIR/frontend/src/assets/strategy-builder/strategy-builder.js"
                "$APP_DIR/frontend/src/assets/strategy-builder/rule-worker.js")
    ENGINE_STALE=""
    for out in "${ENGINE_OUT[@]}"; do
        if [ ! -f "$out" ] || [ -n "$(find "$ENGINE_SRC" -type f -newer "$out" -print -quit 2>/dev/null)" ]; then
            ENGINE_STALE="yes"
        fi
    done
    if [ -n "$ENGINE_STALE" ]; then
        echo ""
        echo "  [!] The rule engine bundles are older than their source."
        if command -v npm >/dev/null 2>&1; then
            echo "  [..] Rebuilding the rule engine (browser and server)..."
            ( cd "$APP_DIR/tools/strategy-builder" \
              && npm run build:embed --silent \
              && npm run build:server --silent \
              && cp dist-embed/script/*.js dist-embed/worker/*.js \
                   "$APP_DIR/frontend/src/assets/strategy-builder/" ) \
              && echo "  [OK] Rule engine rebuilt." \
              || echo "  [!] The rebuild failed. Fix it before trusting a scan result."
        else
            echo "      npm is needed to rebuild them. The app will start, but the Scanner and the"
            echo "      server may not agree on what a filter means."
        fi
    fi
fi
JAR="$(newest_jar)"
BUILD=""
if [ -z "$JAR" ] || [ ! -d "$APP_DIR/frontend/dist/traderakshak-frontend/browser" ]; then
    BUILD="full"
elif [ -n "$(newer_than "$JAR" "${FRONTEND_SOURCES[@]}")" ]; then
    BUILD="full"
elif [ -n "$(newer_than "$JAR" "${BACKEND_SOURCES[@]}")" ]; then
    BUILD="backend"
fi

if [ -n "$BUILD" ]; then
    echo ""
    if [ "$BUILD" = "full" ]; then
        echo "  [..] Code changed - rebuilding application (Angular + backend, a few minutes)..."
        MVN_ARGS=(clean package -Dmaven.test.skip=true --no-transfer-progress)
    else
        echo "  [..] Backend code changed - rebuilding (reusing the Angular build)..."
        MVN_ARGS=(clean package -Dmaven.test.skip=true -Dfrontend.skip=true --no-transfer-progress)
    fi
    BUILD_OK=1
    ( cd "$APP_DIR/backend" && bash ./mvnw "${MVN_ARGS[@]}" ) || BUILD_OK=0
    JAR="$(newest_jar)"
    if [ "$BUILD_OK" = "0" ]; then
        if [ -z "$JAR" ]; then
            echo "  [!!] BUILD FAILED and there is no previous build to run. See the messages above." >&2
            exit 1
        fi
        echo ""
        echo "  [!!] BUILD FAILED. Starting the PREVIOUS build instead - your latest code"
        echo "       changes are NOT running until the build succeeds. Ctrl+C to cancel."
        echo ""
        sleep 10
    fi
fi

# Back up before Flyway can change the schema - and ONLY then. PREDEPLOY-BACKUP.sh --if-pending
# compares the migration files with flyway_schema_history: no pending migration, no backup, so
# an ordinary restart is not slowed by a dump. When it does back up and the backup fails, the
# app does not start: applying a schema change with no backup is how data gets lost.
if [ -f "$APP_DIR/PREDEPLOY-BACKUP.sh" ] && [ "${SKIP_MIGRATION_BACKUP:-0}" != "1" ]; then
    echo ""
    echo "  [..] Checking for database migrations in this build..."
    if ! bash "$APP_DIR/PREDEPLOY-BACKUP.sh" --if-pending < /dev/null; then
        echo "" >&2
        echo "  [!!] Not starting: this build changes the database and the backup before it failed." >&2
        echo "       Fix the problem shown above and run ./start.sh again." >&2
        echo "       To start WITHOUT a backup (not recommended):  SKIP_MIGRATION_BACKUP=1 ./start.sh" >&2
        exit 1
    fi
fi

echo ""
echo "  TradeRakshak starting..."
echo "  Open: http://localhost:${APP_PORT}"
echo "  Press Ctrl+C or run ./stop.sh to stop"
echo ""
JAR="$JAR" exec bash "$APP_DIR/start-server.sh"
