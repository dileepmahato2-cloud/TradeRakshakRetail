#!/bin/bash
# =============================================================================
#  TradeRakshak - restart the right way, in one step:   bash restart-server.sh
#
#  For a server where the app was started by hand (`java -jar traderakshak.jar`, often
#  with nohup). That gets ~512 MB on a 2 GB box and none of start-server.sh's sizing.
#
#  What it does:
#   1. Reads how the app runs NOW: its folder, its settings (environment) and its jar.
#      The same folder matters: the encryption keys and data live under ./data there, so a
#      start from another folder would sign everyone out and make saved broker secrets
#      unreadable. The same settings keep the same profile, database and secrets.
#   2. Checks the settings the start needs are there BEFORE stopping anything.
#   3. Stops the app gracefully (stop.sh saves the open candle).
#   4. Backs the database up if the jar brings migrations (PREDEPLOY-BACKUP.sh, when present).
#   5. Starts it through start-server.sh (memory and user limits sized for this server),
#      detached, so it keeps running after this terminal or the browser window is closed.
#   6. Waits until it answers and checks the memory setting took.
#
#  To deploy a new build: copy the new traderakshak.jar over the old one (keep the old as a
#  spare), then run this. Outside market hours: the app is down for about a minute.
#  If the traderakshak systemd service runs the app, use `sudo systemctl restart traderakshak`.
# =============================================================================
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
APP_PAT='traderakshak[^/ ]*\.jar'

if systemctl is-active --quiet traderakshak 2>/dev/null; then
    echo "The traderakshak service runs this app. Use:  sudo systemctl restart traderakshak"
    exit 1
fi

PID="$(pgrep -f "java.*$APP_PAT" | head -1)"
if [ -n "$PID" ]; then
    APP_DIR="$(readlink "/proc/$PID/cwd")"
    echo "Running now: process $PID in $APP_DIR"
    echo "  $(tr '\0' ' ' < "/proc/$PID/cmdline")"
    # Its settings, in this shell only (nothing is written to disk). Shell bookkeeping is left out.
    while IFS= read -r -d '' kv; do
        k="${kv%%=*}"
        case "$k" in ''|PWD|OLDPWD|SHLVL|_|*[!A-Za-z0-9_]*) continue ;; esac
        export "$kv"
    done < "/proc/$PID/environ"
    # Its command line: the jar, and any options it was given, which must carry over.
    JARARG=""; ODD=""
    while IFS= read -r -d '' a; do
        case "$a" in
            */java|java|-jar|-Xm*|-Xss*|-XX:*|-server) ;;
            *.jar) [ -z "$JARARG" ] && JARARG="$a" ;;
            -Dspring.profiles.active=*|--spring.profiles.active=*) export SPRING_PROFILE="${a#*=}" ;;
            -Dserver.port=*|--server.port=*) export PORT="${a#*=}" ;;
            *) ODD="$ODD $a" ;;
        esac
    done < "/proc/$PID/cmdline"
    if [ -n "$ODD" ]; then
        echo "  [!!] The app was started with options this script cannot carry over:$ODD"
        echo "       Nothing was stopped. Put them in $APP_DIR/.env as settings, or send them to support."
        exit 1
    fi
    case "$JARARG" in /*) export JAR="$JARARG" ;; *) export JAR="$APP_DIR/$JARARG" ;; esac
else
    APP_DIR="$HERE"
    echo "The app is not running. Starting it from $APP_DIR"
fi
# Settings files fill only what the running app did not have.
for f in /etc/traderakshak.env "$APP_DIR/.env"; do
    [ -r "$f" ] || continue
    while IFS= read -r line; do
        case "$line" in ''|\#*) continue ;; esac
        k="${line%%=*}"; k="${k#export }"
        case "$k" in *[!A-Za-z0-9_]*|'') continue ;; esac
        [ -n "${!k:-}" ] || { set -a; eval "$line"; set +a; }
    done < "$f"
done

cd "$APP_DIR" || exit 1
# start-server.sh runs from its own folder, so it and stop.sh must sit beside the app.
for s in start-server.sh stop.sh PREDEPLOY-BACKUP.sh; do
    if [ ! -f "$APP_DIR/$s" ] && [ -f "$HERE/$s" ] && [ "$HERE" != "$APP_DIR" ]; then
        cp "$HERE/$s" "$APP_DIR/$s" && echo "  Copied $s into $APP_DIR"
    fi
done
[ -f start-server.sh ] || { echo "  [!!] start-server.sh is missing in $APP_DIR. Copy it there from the release folder."; exit 1; }
[ -f stop.sh ] || { echo "  [!!] stop.sh is missing in $APP_DIR. Copy it there from the release folder."; exit 1; }
sed -i 's/\r$//' start-server.sh stop.sh 2>/dev/null
[ -n "${JAR:-}" ] && [ ! -f "$JAR" ] && { echo "  [!!] The jar $JAR is not there."; exit 1; }

# Spring also reads SPRING_PROFILES_ACTIVE; start-server.sh passes SPRING_PROFILE, which would win.
[ -z "${SPRING_PROFILE:-}" ] && [ -n "${SPRING_PROFILES_ACTIVE:-}" ] && export SPRING_PROFILE="$SPRING_PROFILES_ACTIVE"
# Before stopping anything: would start-server.sh accept these settings?
PROFILE="${SPRING_PROFILE:-dev}"
if [ "$PROFILE" = "prod" ]; then
    for V in DATABASE_URL POSTGRES_USER POSTGRES_PASSWORD; do
        if [ -z "${!V:-}" ]; then
            echo "  [!!] $V is not set, so a new start would fail. Nothing was stopped."
            echo "       Put it in $APP_DIR/.env (chmod 600) and run this again."
            exit 1
        fi
    done
fi
echo "  Profile: $PROFILE    Folder: $APP_DIR    Jar: ${JAR:-traderakshak.jar}"

bash ./stop.sh || exit 1

if [ -f PREDEPLOY-BACKUP.sh ]; then
    echo "Checking for database migrations in this jar (backup first if there are any)..."
    if ! bash ./PREDEPLOY-BACKUP.sh --if-pending < /dev/null; then
        echo "  [!!] The backup before migrations failed, so the new jar was NOT started."
        echo "       Fix the problem above, or put the old jar back and run this again."
        exit 1
    fi
fi

mkdir -p logs
echo "Starting TradeRakshak (start-up messages: $APP_DIR/logs/start.out)..."
# setsid + nohup: its own session, so closing this terminal does not stop it.
setsid nohup bash ./start-server.sh > logs/start.out 2>&1 < /dev/null &

PORT="${PORT:-8080}"
for i in $(seq 1 100); do
    sleep 3
    if curl -fsk -m 3 "http://127.0.0.1:$PORT/api/actuator/health" > /dev/null 2>&1 \
       || curl -fsk -m 3 "https://127.0.0.1:$PORT/api/actuator/health" > /dev/null 2>&1; then
        echo "  [OK] Answering on port $PORT."
        break
    fi
    if [ "$i" -gt 5 ] && ! pgrep -f "java.*$APP_PAT" > /dev/null 2>&1; then
        echo "  [!!] The app stopped while starting. Last lines of logs/start.out:"
        tail -n 30 logs/start.out
        exit 1
    fi
    [ "$i" -eq 100 ] && { echo "  [!!] Not answering after 5 minutes. Last lines of logs/start.out:"; tail -n 30 logs/start.out; exit 1; }
done

LINE="$(pgrep -af "java.*$APP_PAT" | head -1)"
if echo "$LINE" | grep -q -- "-Xmx"; then
    echo "  [OK] Memory setting in place: $(echo "$LINE" | grep -o -- '-Xmx[0-9]*[mMgG]')"
    echo "Done. It keeps running after you close this window. Stop it with: bash stop.sh"
else
    echo "  [!!] The app runs, but without a memory setting:"
    echo "       $LINE"
    exit 1
fi
