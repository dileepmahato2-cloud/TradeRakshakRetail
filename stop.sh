#!/bin/bash
# =============================================================================
#  TradeRakshak - Linux stop (the counterpart of STOP.bat)
#
#  Graceful first: the app watches runtime-tmp/.shutdown and saves the open
#  candle before exiting. SIGTERM next, SIGKILL only if it is still there after
#  that. Run it as `bash stop.sh` if the file is not executable after a checkout.
# =============================================================================
cd "$(dirname "$0")"
# The running app, whatever the jar is called: backend/target/traderakshak-backend-*.jar from a
# build, or a traderakshak.jar copied in by hand (start-server.sh's default). Matching only
# "traderakshak-backend" missed the second, so stop.sh said "Not running" while it ran.
APP_PAT='traderakshak[^/ ]*\.jar'
if ! pgrep -f "$APP_PAT" >/dev/null 2>&1; then echo "Not running."; exit 0; fi
echo "Stopping TradeRakshak (saving open candles)..."
mkdir -p runtime-tmp && echo stop-requested > runtime-tmp/.shutdown
for i in $(seq 1 40); do pgrep -f "$APP_PAT" >/dev/null 2>&1 || break; sleep 1; done
if pgrep -f "$APP_PAT" >/dev/null 2>&1; then
    pkill -TERM -f "$APP_PAT" 2>/dev/null
    for i in $(seq 1 20); do pgrep -f "$APP_PAT" >/dev/null 2>&1 || break; sleep 1; done
fi
if pgrep -f "$APP_PAT" >/dev/null 2>&1; then
    echo "Still running - forcing it. An in-progress candle may be lost."
    pkill -KILL -f "$APP_PAT" 2>/dev/null
fi
rm -f runtime-tmp/.shutdown
echo "Stopped."
