#!/usr/bin/env bash
# Copies the Strategy Builder into an existing application.
#
#   ./scripts/integrate.sh --app <path-to-existing-app> --type <react|nextjs|script> [options]
#
# Options
#   --app <dir>        Root folder of your existing application (required).
#   --type <kind>      react   : React app (Vite, CRA). Copies the ES module build.
#                      nextjs  : Next.js app. Same build, with a client-only page example.
#                      script  : Any other web app (Angular, PHP, Laravel, .NET, jQuery, plain HTML).
#   --dest <dir>       Where to put the files, relative to --app.
#                      Default: src/vendor/strategy-builder (react, nextjs) or public/strategy-builder (script).
#   --replace <path>   Old Strategy Builder file or folder, relative to --app. It is MOVED to
#                      .strategy-builder-backup/<timestamp>/ (never deleted). Repeat for several paths.
#   --no-branch        Do not create a git branch.
#   --dry-run          Show what would happen; change nothing.
#
# Nothing in your app is deleted. Undo with: git checkout <your previous branch>
# or move the backup folder back (the command is printed at the end).

set -euo pipefail

APP="" TYPE="" DEST="" BRANCH=1 DRY=0
REPLACE=()
here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

die() { echo "Error: $*" >&2; exit 1; }
run() { if [ "$DRY" = 1 ]; then echo "  [dry-run] $*"; else "$@"; fi; }

while [ $# -gt 0 ]; do
  case "$1" in
    --app) APP="${2:-}"; shift 2 ;;
    --type) TYPE="${2:-}"; shift 2 ;;
    --dest) DEST="${2:-}"; shift 2 ;;
    --replace) REPLACE+=("${2:-}"); shift 2 ;;
    --no-branch) BRANCH=0; shift ;;
    --dry-run) DRY=1; shift ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    *) die "unknown option $1 (see --help)" ;;
  esac
done

[ -n "$APP" ] || die "--app is required"
[ -d "$APP" ] || die "app folder not found: $APP"
APP="$(cd "$APP" && pwd)"
case "$TYPE" in react|nextjs|script) ;; *) die "--type must be react, nextjs or script" ;; esac
if [ -z "$DEST" ]; then
  if [ "$TYPE" = script ]; then DEST="public/strategy-builder"; else DEST="src/vendor/strategy-builder"; fi
fi
case "$DEST" in /*|*..*) die "--dest must be a path inside the app, without .." ;; esac

BUILD="react"; [ "$TYPE" = script ] && BUILD="script"
STAMP="$(date +%Y%m%d-%H%M%S)"

echo "Strategy Builder → $APP/$DEST  (type: $TYPE)"

# 1. Safety branch
if [ "$BRANCH" = 1 ] && git -C "$APP" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  if [ -n "$(git -C "$APP" status --porcelain)" ]; then
    die "your app has uncommitted changes. Commit or stash them first (or pass --no-branch)."
  fi
  PREV="$(git -C "$APP" rev-parse --abbrev-ref HEAD)"
  echo "• Creating branch feature/strategy-builder-$STAMP (from $PREV)"
  run git -C "$APP" checkout -b "feature/strategy-builder-$STAMP"
else
  PREV=""
  echo "• No git branch created"
fi

# 2. Build the embed bundles
if [ ! -f "$here/dist-embed/$BUILD/strategy-builder.js" ] || [ "$here/src" -nt "$here/dist-embed/$BUILD/strategy-builder.js" ]; then
  echo "• Building the module"
  (cd "$here" && { [ -d node_modules ] || run npm install; } && run npm run build:embed)
fi

# 3. Move (not delete) the old Strategy Builder
BACKUP="$APP/.strategy-builder-backup/$STAMP"
for old in "${REPLACE[@]+"${REPLACE[@]}"}"; do
  case "$old" in /*|*..*) die "--replace must be a path inside the app, without .." ;; esac
  if [ -e "$APP/$old" ]; then
    echo "• Moving old $old → .strategy-builder-backup/$STAMP/$old"
    run mkdir -p "$BACKUP/$(dirname "$old")"
    run mv "$APP/$old" "$BACKUP/$old"
  else
    echo "• Skipping --replace $old (not found)"
  fi
done

# Keep the backup folder out of commits (local-only ignore; no tracked file is changed).
if [ ${#REPLACE[@]} -gt 0 ] && git -C "$APP" rev-parse --git-dir >/dev/null 2>&1; then
  ex="$(git -C "$APP" rev-parse --git-dir)/info/exclude"
  case "$ex" in /*) ;; *) ex="$APP/$ex" ;; esac
  grep -qx '.strategy-builder-backup/' "$ex" 2>/dev/null || { [ "$DRY" = 1 ] || echo '.strategy-builder-backup/' >> "$ex"; }
fi

# 4. Copy the new module
echo "• Copying files"
run mkdir -p "$APP/$DEST"
run cp "$here/dist-embed/$BUILD/strategy-builder.js" "$APP/$DEST/"
# The rule engine worker (Chart condition markers) goes beside the script.
[ -f "$here/dist-embed/worker/rule-worker.js" ] && run cp "$here/dist-embed/worker/rule-worker.js" "$APP/$DEST/"
[ -f "$here/dist-embed/$BUILD/strategy-builder.js.map" ] && run cp "$here/dist-embed/$BUILD/strategy-builder.js.map" "$APP/$DEST/"
if [ "$BUILD" = react ]; then
  run cp "$here/integration/strategy-builder.d.ts" "$APP/$DEST/strategy-builder.d.ts"
else
  run cp "$here/integration/global.d.ts" "$APP/$DEST/strategy-builder.global.d.ts"
fi
if [ ! -e "$APP/$DEST/theme-bridge.css" ]; then
  run cp "$here/integration/theme-bridge.css" "$APP/$DEST/theme-bridge.css"
fi

# 5. Next steps for this app type
cat <<EOF

Done. Files are in $DEST/
Next, add the page (full examples in INTEGRATION.md):
EOF
case "$TYPE" in
  react) cat <<EOF
  // e.g. src/pages/StrategyBuilderPage.tsx
  import { StrategyBuilderHost } from '../vendor/strategy-builder/strategy-builder.js';
  export default function StrategyBuilderPage() {
    return <StrategyBuilderHost initialRoute="#strategies" />;
  }
  // router:  <Route path="/strategy-builder" element={<StrategyBuilderPage />} />
EOF
  ;;
  nextjs) cat <<EOF
  // app/strategy-builder/page.tsx
  'use client';
  import dynamic from 'next/dynamic';
  const StrategyBuilderHost = dynamic(
    () => import('@/vendor/strategy-builder/strategy-builder.js').then((m) => m.StrategyBuilderHost),
    { ssr: false },
  );
  export default function Page() { return <StrategyBuilderHost initialRoute="#strategies" />; }
EOF
  ;;
  script) cat <<EOF
  <div id="strategy-builder"></div>
  <script src="/strategy-builder/strategy-builder.js"></script>
  <script>TradeRakshakStrategyBuilder.mount('#strategy-builder', { initialRoute: '#strategies' });</script>
EOF
  ;;
esac
echo
echo "Theme: your colours and font are picked up automatically where possible; adjust $DEST/theme-bridge.css if not."
if [ ${#REPLACE[@]} -gt 0 ]; then
  echo "Restore the old Strategy Builder:  cp -R \"$BACKUP/.\" \"$APP/\""
fi
if [ -n "$PREV" ]; then
  echo "Undo everything:  git -C \"$APP\" checkout $PREV && git -C \"$APP\" branch -D feature/strategy-builder-$STAMP"
fi
