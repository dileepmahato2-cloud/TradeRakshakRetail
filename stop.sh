#!/bin/bash
# =============================================================================
#  TradeRakshak - Linux stop (the counterpart of STOP.bat)
#
#  Graceful first: the app watches runtime-tmp/.shutdown and saves the open
#  candle before exiting. SIGTERM next, SIGKILL only if it is still there after
#  that. Run it as `bash stop.sh` if the file is not executable after a checkout.
# =============================================================================
cd "$(dirname "$0")"
if ! pgrep -f "traderakshak-backend" >/dev/null 2>&1; then echo "Not running."; exit 0; fi
echo "Stopping TradeRakshak (saving open candles)..."
mkdir -p runtime-tmp && echo stop-requested > runtime-tmp/.shutdown
for i in $(seq 1 40); do pgrep -f "traderakshak-backend" >/dev/null 2>&1 || break; sleep 1; done
if pgrep -f "traderakshak-backend" >/dev/null 2>&1; then
    pkill -TERM -f "traderakshak-backend" 2>/dev/null
    for i in $(seq 1 20); do pgrep -f "traderakshak-backend" >/dev/null 2>&1 || break; sleep 1; done
fi
if pgrep -f "traderakshak-backend" >/dev/null 2>&1; then
    echo "Still running - forcing it. An in-progress candle may be lost."
    pkill -KILL -f "traderakshak-backend" 2>/dev/null
fi
rm -f runtime-tmp/.shutdown
echo "Stopped."
