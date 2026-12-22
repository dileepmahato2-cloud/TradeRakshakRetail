#!/bin/bash
# ---------------------------------------------------------------------------
#  TradeRakshak - Linux / EC2 launcher, sized to the server it runs on
#
#  Why this file exists: `java -jar traderakshak.jar` takes NO heap argument, so
#  the JVM falls back to its default maximum of one QUARTER of system RAM. On a
#  2 GB server that is a 512 MB ceiling, which is what the instrument refresh ran
#  into. The flags below state the budget explicitly instead of inheriting it.
#
#  The budget on a 2 GB box that also runs PostgreSQL:
#
#     PostgreSQL + its backends   ~500 MB
#     OS, sshd, agents            ~250 MB
#     JVM non-heap                ~250 MB   (metaspace, code cache, thread stacks)
#     JVM heap            -Xmx     768 MB
#                                 --------
#                                 ~1.77 GB, leaving headroom for page cache
#
#  Raising -Xmx past ~900m on this box does not buy anything: it takes the memory
#  from PostgreSQL's page cache, and a database that cannot cache its indexes will
#  cost more than the extra heap saves.
# ---------------------------------------------------------------------------
set -euo pipefail
cd "$(dirname "$0")"

JAR="${JAR:-traderakshak.jar}"
# Newest, not largest (ls -t, not ls -S): with two versions in target the larger one could be
# the older build - START.bat had the same fault and was fixed the same way.
[ -f "$JAR" ] || JAR="backend/target/$(ls -t backend/target 2>/dev/null | grep -E '^traderakshak-backend-.*\.jar$' | grep -v '\.original$' | head -1)"

if [ ! -f "$JAR" ]; then
  echo "  [!] No jar found. Set JAR=/path/to/traderakshak.jar or build first." >&2
  exit 1
fi

# ---------------------------------------------------------------------------
#  Sizing to THIS server. Measured at every start, so moving to a bigger instance
#  needs no edit: RAM (the container limit when there is one), CPU count, and
#  whether PostgreSQL shares the box (DATABASE_URL on localhost) - a local
#  database needs its own memory, a remote one leaves more for the JVM.
#
#  Every value can still be pinned in .env (JAVA_HEAP_OPTS, DB_POOL_MAX,
#  DB_POOL_MIN, SERVER_THREADS_MAX, SERVER_THREADS_MIN, SERVER_MAX_CONNECTIONS); a pinned value wins.
#
#  RAM tier         heap    GC      DB pool  web threads  open connections
#  < 1.5 GB         384m    Serial   4/1      15            1000  (below the supported minimum)
#  ~2 GB            768m    Serial   6/2      25            3000  (the budget reasoned about above)
#  ~4 GB           1536m    G1*     10/2      40            8000
#  ~8 GB             3g     G1      15/3      60           12000
#  larger      35% of RAM   G1      20/5     100           20000  (heap capped at 8g)
#  Open connections: every signed-in browser holds one for live updates, waiting without a thread.
#  The old fixed 200 refused EVERY request once ~200 people were signed in (measured 2026-12-18).
#  * Serial on a single CPU, where G1's background threads only compete.
#  With PostgreSQL on another host the heap may take up to 55% of RAM.
#  The DB pool is also capped at 4 connections per CPU.
# ---------------------------------------------------------------------------
detect_ram_mb() {
  local kb lim
  kb="$(awk '/^MemTotal:/ {print $2}' /proc/meminfo 2>/dev/null || true)"
  local mb=$(( ${kb:-2097152} / 1024 ))
  # cgroup v2, then v1: a container can be given far less than the host has.
  for f in /sys/fs/cgroup/memory.max /sys/fs/cgroup/memory/memory.limit_in_bytes; do
    if [ -r "$f" ]; then
      lim="$(cat "$f" 2>/dev/null || true)"
      case "$lim" in ''|max|*[!0-9]*) ;; *)
        lim=$(( lim / 1024 / 1024 ))
        [ "$lim" -gt 0 ] && [ "$lim" -lt "$mb" ] && mb="$lim" ;;
      esac
    fi
  done
  echo "$mb"
}

RAM_MB="$(detect_ram_mb)"
CPUS="$(nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || echo 1)"
case "${DATABASE_URL:-}" in
  ""|*localhost*|*127.0.0.1*|*"[::1]"*) DB_LOCAL=1 ;;
  *) DB_LOCAL=0 ;;
esac

if   [ "$RAM_MB" -lt 1536 ];  then HEAP_MB=384;  GC=serial; POOL=4;  POOL_MIN=1; THREADS=15;  META=160; MAXCONN=1000
elif [ "$RAM_MB" -lt 3072 ];  then HEAP_MB=768;  GC=serial; POOL=6;  POOL_MIN=2; THREADS=25;  META=192; MAXCONN=3000
elif [ "$RAM_MB" -lt 6144 ];  then HEAP_MB=1536; GC=g1;     POOL=10; POOL_MIN=2; THREADS=40;  META=256; MAXCONN=8000
elif [ "$RAM_MB" -lt 12288 ]; then HEAP_MB=3072; GC=g1;     POOL=15; POOL_MIN=3; THREADS=60;  META=256; MAXCONN=12000
else
  HEAP_MB=$(( RAM_MB * 35 / 100 )); [ "$HEAP_MB" -gt 8192 ] && HEAP_MB=8192
  GC=g1; POOL=20; POOL_MIN=5; THREADS=100; META=320; MAXCONN=20000
fi
if [ "$DB_LOCAL" = "0" ] && [ "$RAM_MB" -ge 3072 ]; then
  REMOTE_HEAP=$(( RAM_MB * 55 / 100 )); [ "$REMOTE_HEAP" -gt 8192 ] && REMOTE_HEAP=8192
  [ "$REMOTE_HEAP" -gt "$HEAP_MB" ] && HEAP_MB="$REMOTE_HEAP"
fi
[ "$CPUS" -le 1 ] && GC=serial
[ "$POOL" -gt $(( CPUS * 4 )) ] && POOL=$(( CPUS * 4 ))
[ "$POOL" -lt 4 ] && POOL=4

#   -Xms          start small; the heap grows on demand rather than reserving up front
#   -XX:+UseSerialGC on small heaps: the parallel collectors start a worker per core,
#                 each with its own stack and buffers, and with a sub-GB heap Serial's
#                 pauses stay in the low tens of milliseconds. G1 above that.
#   -XX:MaxMetaspaceSize
#                 metaspace is NOT part of -Xmx and has no default limit, so a leak there
#                 shows up as the kernel OOM-killing the process rather than as a Java error.
#   -Xss512k      this app runs many threads (live feed, schedulers, backfill workers);
#                 the 1 MB default stack each is real memory at that count.
if [ "$GC" = "g1" ]; then GC_OPT="-XX:+UseG1GC -XX:MaxGCPauseMillis=200"; else GC_OPT="-XX:+UseSerialGC"; fi
XMS=$(( HEAP_MB / 3 )); [ "$XMS" -lt 256 ] && XMS=256; [ "$XMS" -gt "$HEAP_MB" ] && XMS="$HEAP_MB"
AUTO_HEAP_OPTS="-Xms${XMS}m -Xmx${HEAP_MB}m $GC_OPT -XX:MaxMetaspaceSize=${META}m -Xss512k"

HEAP_SOURCE="sized for this server"
[ -n "${JAVA_HEAP_OPTS:-}" ] && HEAP_SOURCE="pinned by JAVA_HEAP_OPTS"
JAVA_HEAP_OPTS="${JAVA_HEAP_OPTS:-$AUTO_HEAP_OPTS}"

# Fail loudly and leave evidence instead of dying silently mid-request.
JAVA_DIAG_OPTS="${JAVA_DIAG_OPTS:--XX:+ExitOnOutOfMemoryError -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=./logs}"

# Connection pool and web threads. Each pooled connection is a forked PostgreSQL backend
# costing 5-10 MB server-side, so a big pool is paid for twice on a single host.
export DB_POOL_MAX="${DB_POOL_MAX:-$POOL}"
export DB_POOL_MIN="${DB_POOL_MIN:-$POOL_MIN}"
export SERVER_THREADS_MAX="${SERVER_THREADS_MAX:-$THREADS}"
export SERVER_THREADS_MIN="${SERVER_THREADS_MIN:-5}"
export SERVER_MAX_CONNECTIONS="${SERVER_MAX_CONNECTIONS:-$MAXCONN}"
export SERVER_ACCEPT_COUNT="${SERVER_ACCEPT_COUNT:-200}"
# Each open connection is a file descriptor: raise this shell's soft limit as far as the hard limit allows.
ulimit -n "$(ulimit -Hn)" 2>/dev/null || true

mkdir -p logs
# Market-data backups (Market Data Hub) are written under BACKUP_DIR; say so now rather than at the first backup.
BK="${BACKUP_DIR:-./backups}"
if ! mkdir -p "$BK" 2>/dev/null || [ ! -w "$BK" ]; then
  echo "  [!] BACKUP_DIR ($BK) is not writable by $(id -un). The app starts, but market-data backups will fail." >&2
fi
# The new Strategy Builder runs its backtests in Node.js 20+ (sb.engine.node_path, default "node").
command -v node >/dev/null 2>&1 || echo "  [!] Node.js was not found. The app starts, but Strategy Builder backtests will not run until Node.js 20+ is installed." >&2

# ---------------------------------------------------------------------------
#  Database environment guard.
#
#  SPRING_PROFILE is deliberately NOT set by this script - the operator chooses
#  it, because this same script is used to run a local jar as well. The guard
#  below only checks that the choice is coherent.
#
#  Under prod, application.yml requires DATABASE_URL, POSTGRES_USER and
#  POSTGRES_PASSWORD with no defaults. Spring would stop on a missing one, but
#  with "Could not resolve placeholder" and a stack trace. Checking here costs
#  nothing and says what to do about it.
# ---------------------------------------------------------------------------
PROFILE="${SPRING_PROFILE:-dev}"

if [ "$PROFILE" = "prod" ]; then
  MISSING=""
  for V in DATABASE_URL POSTGRES_USER POSTGRES_PASSWORD; do
    eval "VAL=\${$V:-}"
    [ -n "$VAL" ] || MISSING="$MISSING $V"
  done
  if [ -n "$MISSING" ]; then
    {
      echo ""
      echo "  [!] SPRING_PROFILE=prod, but these required variables are not set:"
      echo "        ${MISSING# }"
      echo ""
      echo "      The production profile has no fallback for them on purpose. Until"
      echo "      2026-11-29 it inherited the committed development credentials, so a"
      echo "      production host that had not set them connected as user 'postgres'"
      echo "      to localhost:5432/traderakshak - possibly a different database than"
      echo "      the one intended, with no warning at all."
      echo ""
      echo "      Set them for this host and start again, for example:"
      echo "        export DATABASE_URL='jdbc:postgresql://127.0.0.1:5432/traderakshak'"
      echo "        export POSTGRES_USER='traderakshak_app'"
      echo "        export POSTGRES_PASSWORD='<this server's password>'"
      echo ""
      echo "      Keep them in a root-owned file sourced before launch (chmod 600),"
      echo "      not in the repository. See DATABASE-ENVIRONMENTS.md."
      echo ""
    } >&2
    exit 1
  fi
  # HTTPS under prod: application.yml defaults server.ssl.enabled to true, and with no keystore
  # Spring stops with "SSL is enabled but no trust material is configured". Say which choice to make.
  if [ "${SERVER_SSL_ENABLED:-true}" != "false" ] && [ -z "${SERVER_SSL_KEY_STORE:-}" ]; then
    {
      echo ""
      echo "  [!] SPRING_PROFILE=prod serves HTTPS from Java by default, but no keystore is set."
      echo "      Choose one and start again:"
      echo "        TLS in nginx / a load balancer in front (usual):  export SERVER_SSL_ENABLED=false"
      echo "        TLS in Java itself:  export SERVER_SSL_KEY_STORE=/path/keystore.p12"
      echo "                             export SERVER_SSL_KEY_STORE_PASSWORD=..."
      echo "                             export SERVER_SSL_KEY_STORE_TYPE=PKCS12"
      echo "      See deploy/DEPLOY.md."
      echo ""
    } >&2
    exit 1
  fi
else
  # Not fatal: the dev profile is a legitimate way to run this jar. But the dev
  # profile DOES fall back to localhost/postgres/postgres, so if DATABASE_URL
  # names a remote host the operator almost certainly meant prod.
  case "${DATABASE_URL:-}" in
    ""|*localhost*|*127.0.0.1*|*"[::1]"*) : ;;
    *)
      echo "  [!] WARNING: profile is '$PROFILE' but DATABASE_URL points off-box." >&2
      echo "      The dev profile falls back to committed credentials when" >&2
      echo "      POSTGRES_USER/POSTGRES_PASSWORD are unset. For a real deployment" >&2
      echo "      use SPRING_PROFILE=prod. See DATABASE-ENVIRONMENTS.md." >&2
      echo "" >&2
      ;;
  esac
fi

echo "  Starting TradeRakshak"
echo "    jar       : $JAR"
echo "    server    : ${RAM_MB} MB RAM, ${CPUS} CPU(s), PostgreSQL $( [ "$DB_LOCAL" = "1" ] && echo "on this server" || echo "on another host" )"
echo "    heap      : $JAVA_HEAP_OPTS  ($HEAP_SOURCE)"
echo "    db pool   : max=$DB_POOL_MAX min=$DB_POOL_MIN    web threads: max=$SERVER_THREADS_MAX    open connections: max=$SERVER_MAX_CONNECTIONS"
if [ "$RAM_MB" -lt 1536 ]; then
  echo "    [!] Under 1.5 GB of RAM: below what this application is sized for. Expect slow"
  echo "        full-market scans and backfills; 2 GB is the practical minimum."
fi
echo "    profile   : $PROFILE"
if [ "$PROFILE" = "prod" ]; then
  # Host and database only - never the user or password.
  echo "    database  : $(printf '%s' "$DATABASE_URL" | sed -e 's#^jdbc:postgresql://##' -e 's#?.*$##')"
fi
echo ""

# The profile has to be HANDED to Java. This line used to omit it: the script checked the
# prod variables and printed "profile : prod", while Spring - which reads
# SPRING_PROFILES_ACTIVE, not SPRING_PROFILE - started on the default profile regardless.
# application.yml has no dev section, so passing "dev" changes nothing for a dev start.
exec java $JAVA_HEAP_OPTS $JAVA_DIAG_OPTS -Dspring.profiles.active="$PROFILE" -jar "$JAR"
