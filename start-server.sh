#!/bin/bash
# ---------------------------------------------------------------------------
#  TradeRakshak - Linux / EC2 launcher, sized for a 2 GB box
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

# Heap. Override with JAVA_HEAP_OPTS for a larger instance.
#   -Xms256m      start small; the heap grows on demand rather than reserving up front
#   -Xmx768m      the ceiling reasoned about above
#   -XX:+UseSerialGC
#                 on a heap this size the parallel collectors cost more than they save:
#                 G1 reserves region metadata and starts a worker per core (four here),
#                 each with its own stack and buffers. Serial has one, and with a sub-GB
#                 heap its pauses stay in the low tens of milliseconds.
#   -XX:MaxMetaspaceSize=192m
#                 metaspace is NOT part of -Xmx and has no default limit, so a leak there
#                 shows up as the kernel OOM-killing the process rather than as a Java error.
#   -Xss512k      this app runs many threads (live feed, schedulers, backfill workers);
#                 the 1 MB default stack each is real memory at that count.
JAVA_HEAP_OPTS="${JAVA_HEAP_OPTS:--Xms256m -Xmx768m -XX:+UseSerialGC -XX:MaxMetaspaceSize=192m -Xss512k}"

# Fail loudly and leave evidence instead of dying silently mid-request.
JAVA_DIAG_OPTS="${JAVA_DIAG_OPTS:--XX:+ExitOnOutOfMemoryError -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=./logs}"

# Connection pool, sized for this box. Each pooled connection is a forked PostgreSQL
# backend costing 5-10 MB server-side, so a big pool is paid for twice on a single host.
export DB_POOL_MAX="${DB_POOL_MAX:-6}"
export DB_POOL_MIN="${DB_POOL_MIN:-2}"

mkdir -p logs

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
echo "    heap      : $JAVA_HEAP_OPTS"
echo "    db pool   : max=$DB_POOL_MAX min=$DB_POOL_MIN"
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
