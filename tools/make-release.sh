#!/bin/bash
# ---------------------------------------------------------------------------
#  Builds the server release folder and zip from the jar in backend/target.
#
#    bash tools/make-release.sh            -> release/TradeRakshak-11.5-<date>/ and .zip
#
#  Build the jar first (mvn package with the Angular app copied into static/). The script
#  refuses a jar that lacks the Angular app or the newest migration in the source tree, so a
#  stale build cannot be shipped by mistake. It never touches a server.
# ---------------------------------------------------------------------------
set -euo pipefail
cd "$(dirname "$0")/.."

JAR="$(ls -t backend/target/traderakshak-backend-*.jar 2>/dev/null | grep -v '\.original$' | head -1 || true)"
[ -n "$JAR" ] || { echo "No jar in backend/target. Build it first." >&2; exit 1; }

list() { if command -v unzip >/dev/null 2>&1; then unzip -Z1 "$1"; else jar tf "$1"; fi; }
CONTENT="$(list "$JAR")"
grep -q '^BOOT-INF/classes/static/index.html$' <<< "$CONTENT" || { echo "$JAR has no Angular app inside. Rebuild with the front end." >&2; exit 1; }
NEWEST="$(ls backend/src/main/resources/db/migration/postgresql | sed -n 's/^V\([0-9]*\)__.*/\1/p' | sort -n | tail -1)"
grep -q "^BOOT-INF/classes/db/migration/postgresql/V${NEWEST}__" <<< "$CONTENT" || { echo "$JAR lacks migration V$NEWEST from the source tree. Rebuild it." >&2; exit 1; }

NAME="TradeRakshak-11.5-$(date +%Y-%m-%d)"
OUT="release/$NAME"
rm -rf "$OUT" "release/$NAME.zip"
mkdir -p "$OUT/deploy"

cp "$JAR" "$OUT/traderakshak.jar"
( cd "$OUT" && sha256sum traderakshak.jar > traderakshak.jar.sha256 )
cp start-server.sh stop.sh restart-server.sh PREDEPLOY-BACKUP.sh DATABASE-RECOVERY.md REVAMP-CHANGES.md "$OUT/"
cp .env.example "$OUT/env.example"
cp deploy/DEPLOY.md deploy/nginx-traderakshak.conf deploy/traderakshak.env.example deploy/traderakshak.service "$OUT/deploy/"
# Shell scripts must keep LF line endings on Linux, whatever git did on Windows.
sed -i 's/\r$//' "$OUT"/*.sh "$OUT"/deploy/traderakshak.service "$OUT"/deploy/traderakshak.env.example "$OUT"/deploy/nginx-traderakshak.conf
chmod +x "$OUT"/*.sh

COMMIT="$(git rev-parse --short HEAD 2>/dev/null || echo unknown)"
DIRTY="$(git status --porcelain -- backend frontend 2>/dev/null | head -1)"
cat > "$OUT/README.txt" <<EOF
TradeRakshak v11.5 - production release, built $(date +%Y-%m-%d) from commit $COMMIT${DIRTY:+ (plus uncommitted changes)}

traderakshak.jar         the whole application (back end + Angular app + migrations up to V$NEWEST)
traderakshak.jar.sha256  checksum: sha256sum -c traderakshak.jar.sha256
start-server.sh          Linux launcher: sizes heap/pool to the server, checks prod settings
stop.sh                  graceful stop (saves the open candle)
restart-server.sh        one-step restart the right way (keeps settings; backup; memory check)
PREDEPLOY-BACKUP.sh      database backup before migrations (run by the service before start)
deploy/DEPLOY.md         step-by-step install and upgrade  <-- start here
deploy/traderakshak.env.example   production settings template (/etc/traderakshak.env)
deploy/traderakshak.service       systemd unit
deploy/nginx-traderakshak.conf    HTTPS + live-price stream proxy
env.example              every optional setting (SMTP, payments, SMS, ...)
DATABASE-RECOVERY.md     what to do if a start or migration fails
REVAMP-CHANGES.md        what changed in this release
EOF

( cd release && if command -v zip >/dev/null 2>&1; then zip -qr "$NAME.zip" "$NAME"; else powershell.exe -NoProfile -Command "Compress-Archive -Path '$NAME' -DestinationPath '$NAME.zip' -Force"; fi )
echo "Release: $OUT  ($(du -sh "$OUT" | cut -f1)), zip: release/$NAME.zip"
echo "Migrations up to V$NEWEST, commit $COMMIT${DIRTY:+ (plus uncommitted changes)}"
