#!/bin/bash
# =============================================================================
# TradeRakshak(tm) v11.5 — No-Docker Installer for Linux/Mac
# Runs entirely without Docker or system-wide installs
# Downloads portable JDK 21 into the app folder only
# =============================================================================

set -e
APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOG_FILE="$APP_DIR/install_log.txt"
JAVA_PORTABLE="$APP_DIR/jdk21"

RED='\033[0;31m'; GREEN='\033[0;32m'; YELLOW='\033[1;33m'
BLUE='\033[0;34m'; CYAN='\033[0;36m'; BOLD='\033[1m'; RESET='\033[0m'

log()  { echo -e "${GREEN}[OK]${RESET} $*" | tee -a "$LOG_FILE"; }
warn() { echo -e "${YELLOW}[!!]${RESET} $*" | tee -a "$LOG_FILE"; }
err()  { echo -e "${RED}[ERROR]${RESET} $*" | tee -a "$LOG_FILE"; }
info() { echo -e "${CYAN}[..]${RESET} $*" | tee -a "$LOG_FILE"; }

clear
echo -e "${BOLD}"
echo "  ╔══════════════════════════════════════════════════════════╗"
echo "  ║   TradeRakshak™ v11.5 — No-Docker Installer            ║"
echo "  ║   No Docker required. No system Java needed.            ║"
echo "  ╚══════════════════════════════════════════════════════════╝"
echo -e "${RESET}"
echo ""
echo "  !! NOT a SEBI-registered Investment Advisor !!"
echo "  !! For educational purposes only             !!"
echo ""

echo "Install started: $(date)" > "$LOG_FILE"

# ── Create required folders ──────────────────────────────────────────────────
mkdir -p "$APP_DIR"/{data,uploads,exports,backups,logs}

# ── Create .env if missing ───────────────────────────────────────────────────
if [ ! -f "$APP_DIR/.env" ]; then
    RAND=$(cat /dev/urandom | tr -dc 'a-zA-Z0-9' | head -c 24 2>/dev/null || date +%s%N | md5sum | head -c 24)
    cat > "$APP_DIR/.env" << ENVEOF
SPRING_PROFILE=dev
# PostgreSQL - the only driver the jar ships. This used to default to SQLite, which the jar
# cannot load, so a fresh install stopped at "Cannot load driver class: org.sqlite.JDBC".
# Set the login for this server (and SPRING_PROFILE=prod for a real deployment):
DATABASE_URL=jdbc:postgresql://localhost:5432/traderakshak
DB_DRIVER=org.postgresql.Driver
# POSTGRES_USER=
# POSTGRES_PASSWORD=
JWT_SECRET=TR2026-${RAND}-SecureKey
FERNET_KEY=
SMTP_HOST=smtp.gmail.com
SMTP_PORT=587
SMTP_USER=
SMTP_PASSWORD=
TELEGRAM_BOT_TOKEN=
UPLOAD_DIR=./uploads
EXPORT_DIR=./exports
BACKUP_DIR=./backups
DATA_DIR=./data
LOG_LEVEL=INFO
PORT=8080
CORS_ORIGINS=http://localhost:8080
ENVEOF
    log ".env created with secure auto-generated key"
fi

# ── Check internet ─────────────────────────────────────────────────────────────
info "Checking internet connection..."
if ! ping -c1 -W3 8.8.8.8 >/dev/null 2>&1 && ! ping -c1 -W3 1.1.1.1 >/dev/null 2>&1; then
    err "No internet connection."
    echo "  Internet is needed for first-time download of Java and libraries."
    echo "  After first build, app runs OFFLINE forever."
    exit 1
fi
log "Internet connection OK"

# ── Check / install portable Java 21 ─────────────────────────────────────────
JAVA_EXE="java"
if [ -x "$JAVA_PORTABLE/bin/java" ]; then
    JAVA_EXE="$JAVA_PORTABLE/bin/java"
    export JAVA_HOME="$JAVA_PORTABLE"
    log "Portable Java 21 already installed"
elif java -version 2>&1 | grep -q '"21'; then
    log "System Java 21 found"
else
    info "Java 21 not found. Downloading portable JDK 21 (~180 MB, one-time only)..."
    OS=$(uname -s | tr '[:upper:]' '[:lower:]')
    ARCH=$(uname -m)
    
    if [ "$OS" = "darwin" ]; then
        [ "$ARCH" = "arm64" ] && JDK_URL="https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.4+7/OpenJDK21U-jdk_aarch64_mac_hotspot_21.0.4_7.tar.gz" \
                               || JDK_URL="https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.4+7/OpenJDK21U-jdk_x64_mac_hotspot_21.0.4_7.tar.gz"
    else
        JDK_URL="https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.4+7/OpenJDK21U-jdk_x64_linux_hotspot_21.0.4_7.tar.gz"
    fi
    
    JDK_TGZ="$APP_DIR/jdk21.tar.gz"
    curl -L -o "$JDK_TGZ" "$JDK_URL" --progress-bar 2>&1 || wget -O "$JDK_TGZ" "$JDK_URL" --show-progress 2>&1
    
    mkdir -p "$JAVA_PORTABLE"
    tar -xzf "$JDK_TGZ" -C "$JAVA_PORTABLE" --strip-components=1
    rm -f "$JDK_TGZ"
    
    JAVA_EXE="$JAVA_PORTABLE/bin/java"
    export JAVA_HOME="$JAVA_PORTABLE"
    log "Java 21 installed to $JAVA_PORTABLE"
fi

# ── Check if JAR already built, and still current ────────────────────────────
# The glob must be OUTSIDE the quotes. It was "…/traderakshak-backend-*.jar", which the shell
# never expands, so this found nothing, the build below always ran, and the check after it
# then reported "Build failed" on a build that had succeeded.
newest_jar() {
    ls -t "$APP_DIR"/backend/target/traderakshak-backend-*.jar 2>/dev/null | grep -v '\.original$' | head -1
}
JAR_FILE=$(newest_jar)

# Rebuild when any source is newer than the jar - otherwise a pulled update is never compiled
# and the server keeps running the previous version under the new code's name.
STALE=""
# Node runs the rule engine on the server: every Scanner alert, every scheduled scan and every
# Strategy Builder backtest starts a short-lived Node process over
# backend/src/main/resources/strategy-builder/engine.mjs. Without it the app starts and every
# screen opens, but those three go quiet, which is hard to tell apart from "no stocks matched".
# Warned about rather than refused: an install that only serves pages is still a useful install.
echo "  [..] Checking Node.js..."
if command -v node >/dev/null 2>&1; then
    echo "  [OK] Node.js $(node -v) found"
else
    echo "  [!] Node.js was NOT found."
    echo "      The app will start and every screen will open, but these will not run:"
    echo "        - Scanner alerts and scheduled scans"
    echo "        - Strategy Builder backtests"
    echo "      Install Node.js 20 or newer, then run install.sh again."
fi
echo ""
if [ -n "$JAR_FILE" ]; then
    # Same list as start.sh and START.bat; static/ is build output, not source.
    STALE=$(find "$APP_DIR/backend/src/main/java" "$APP_DIR/backend/src/main/resources/application.yml"                  "$APP_DIR/backend/src/main/resources/db" "$APP_DIR/backend/src/main/resources/logback-spring.xml" "$APP_DIR/backend/src/main/resources/access" "$APP_DIR/backend/src/main/resources/strategy-builder" "$APP_DIR/backend/src/main/resources/support-templates"                  "$APP_DIR/backend/pom.xml" "$APP_DIR/frontend/src" "$APP_DIR/frontend/package.json"                  "$APP_DIR/frontend/package-lock.json" "$APP_DIR/frontend/angular.json"                  "$APP_DIR/frontend/tailwind.config.js" "$APP_DIR/frontend/tsconfig.json"                  "$APP_DIR/frontend/tsconfig.app.json"                  -newer "$JAR_FILE" -type f -print -quit 2>/dev/null || true)
fi

if [ -n "$JAR_FILE" ] && [ -z "$STALE" ]; then
    log "Application already built and current: $JAR_FILE"
else
    [ -n "$STALE" ] && info "Source changed since the last build ($STALE) - rebuilding."
    info "Building application (first time: 10-30 min depending on internet speed)..."
    echo ""
    echo "  You will see many 'Downloading...' messages. This is normal."
    echo "  Do NOT close this window."
    echo ""

    cd "$APP_DIR/backend"
    export PATH="$JAVA_HOME/bin:$PATH"
    
    if [ -f "./mvnw" ]; then
        # bash, not ./mvnw: git stores it without the executable bit.
        bash ./mvnw clean package -DskipTests --no-transfer-progress
    else
        mvn clean package -DskipTests --no-transfer-progress
    fi
    cd "$APP_DIR"
    
    JAR_FILE=$(newest_jar)
    if [ -z "$JAR_FILE" ]; then
        err "Build failed. Check install_log.txt for details."
        exit 1
    fi
    log "Build successful: $JAR_FILE"
fi

# ── Read PORT from .env ───────────────────────────────────────────────────────
APP_PORT=$(grep "^PORT=" "$APP_DIR/.env" 2>/dev/null | cut -d'=' -f2 || echo "8080")
APP_PORT=${APP_PORT:-8080}

# ── Start/stop scripts ───────────────────────────────────────────────────────
# start.sh and stop.sh are committed files, not generated here any more. Generating them
# meant the copy in the repository (a Docker-era leftover) and the copy on a server drifted
# apart, and a server that had never re-run this installer kept starting the old way.
# start.sh also rebuilds when the code changed, which the generated one never did.
chmod +x "$APP_DIR/start.sh" "$APP_DIR/stop.sh" "$APP_DIR/start-server.sh" "$APP_DIR/backend/mvnw" 2>/dev/null || true

# ── Launch ───────────────────────────────────────────────────────────────────
echo ""
echo -e "${GREEN}${BOLD}"
echo "  ╔══════════════════════════════════════════════════════════╗"
echo "  ║   BUILD COMPLETE! TradeRakshak is starting...           ║"
echo "  ║                                                          ║"
echo "  ║   Open browser at:  http://localhost:${APP_PORT}               ║"
echo "  ║                                                          ║"
echo "  ║   Login credentials:                                     ║"
echo "  ║   Email    : superadmin@traderakshak.local              ║"
echo "  ║   Password : your own. On a new database it is in        ║"
echo "  ║              data/FIRST-LOGIN.txt (change it there)     ║"
echo "  ║                                                          ║"
echo "  ║   DO NOT close this terminal while app is running.      ║"
echo "  ║   To stop: press Ctrl+C or run ./stop.sh                ║"
echo "  ╚══════════════════════════════════════════════════════════╝"
echo -e "${RESET}"

# Auto-open browser after 20 seconds
(sleep 20 && command -v xdg-open >/dev/null && xdg-open "http://localhost:$APP_PORT" 2>/dev/null \
          || open "http://localhost:$APP_PORT" 2>/dev/null || true) &

# Start through start.sh, not start-server.sh directly: start.sh is where the pre-migration
# backup lives (taken only when this build carries a migration the database lacks), and
# install.sh used to bypass it. The build above is current, so start.sh will not rebuild.
[ "$JAVA_EXE" != "java" ] && export PATH="$(dirname "$JAVA_EXE"):$PATH"
exec bash "$APP_DIR/start.sh"
