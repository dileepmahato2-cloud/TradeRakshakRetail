# Database environments

Two databases, one codebase, no code changes to move between them.

| | Local | Production |
|---|---|---|
| Used for | all development, testing, debugging | production only |
| Profile | `dev` (the default) | `prod` |
| Database | `traderakshak` on `localhost:5432` | the server's own PostgreSQL |
| Credentials | `.env` (gitignored) | environment variables on that host only |
| Schema owner | Flyway | Flyway |

**Never point a development run at the production database.** Nothing in the code
stops you, so the rule is the control: if you are not deliberately deploying, your
`DATABASE_URL` says `localhost`.

---

## The variables

These are the only things that differ between the two environments. All of them are
read from the environment, so switching needs no edit to any file that is committed.

| Variable | Default (dev) | Default (prod) | What it does |
|---|---|---|---|
| `SPRING_PROFILE` | `dev` | — | `dev` or `prod`. Chooses which block of `application.yml` applies. |
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/traderakshak` | **none — required** | Full JDBC URL. |
| `POSTGRES_USER` | `postgres` | **none — required** | Database user. |
| `POSTGRES_PASSWORD` | `postgres` | **none — required** | Database password. |
| `DB_DRIVER` | `org.postgresql.Driver` | `org.postgresql.Driver` | JDBC driver class. Rarely changed. |
| `DB_POOL_MAX` | `8` | `20` | Hikari maximum pool size. |
| `DB_POOL_MIN` | `2` | `5` | Hikari minimum idle connections. |
| `FLYWAY_ENABLED` | `true` | `true` | Set `false` only to start without running migrations. |
| `SERVER_SSL_ENABLED` | n/a | `true` | `false` when TLS is terminated by nginx/ALB in front of the app. |

Each pooled connection costs memory twice — a JDBC buffer in the JVM and a forked
backend process in PostgreSQL — so on a 2 GB box `start-server.sh` deliberately
exports `DB_POOL_MAX=6`, below the prod default.

---

## Running locally

Nothing to do. `START.bat` and `INSTALL.bat` set `dev` explicitly and read `.env`.

To set up `.env` the first time, copy `.env.example` to `.env` and fill in
`POSTGRES_PASSWORD` with your local PostgreSQL password. `.env.example` ships with
that field **blank on purpose** — it is a committed file and must not carry a real
password, not even a local one.

---

## Running against production

```bash
export SPRING_PROFILE=prod
export DATABASE_URL='jdbc:postgresql://127.0.0.1:5432/traderakshak'
export POSTGRES_USER='traderakshak_app'
export POSTGRES_PASSWORD='<this server's password>'
export SERVER_SSL_ENABLED=false     # only if nginx/ALB terminates TLS
./start-server.sh
```

Keep those in a root-owned file on the server, `chmod 600`, sourced before launch —
for example `/etc/traderakshak.env` — not in the repository and not in `.env`.

`start-server.sh` checks all three required variables before the JVM starts and exits
with a readable message naming the ones that are missing. It prints the host and
database it will use, and never the user or password.

### Why prod has no credential fallback

Until 2026-11-29 the `prod` profile overrode only `url`. `username` and `password`
fell through to the development defaults committed in `application.yml`, so a
production host that had not set `POSTGRES_USER`/`POSTGRES_PASSWORD` connected as
user `postgres` — quite possibly to a *local* database on that host that nobody
meant it to touch — and logged nothing unusual while doing it.

Now every prod placeholder resolves to a sentinel that cannot authenticate, so an
unset variable produces:

```
FATAL: password authentication failed for user "UNSET-POSTGRES_USER-set-it-on-this-host"
```

The application stops. It can no longer reach a working database by accident.

---

## Switching the live server to the prod profile

**This has not been done yet, and it is a deliberate separate step.** As of
2026-11-29 nothing in this repository ever sets `SPRING_PROFILE=prod`:
`START.bat`, `INSTALL.bat`, `docker-compose.yml` and `install.sh` all set `dev`,
and `start-server.sh` leaves it unset, which also means `dev`. The production
server is therefore running the **dev** profile today.

Before flipping it, on the server:

1. Create the application's own database user and set `POSTGRES_USER` /
   `POSTGRES_PASSWORD` / `DATABASE_URL` in the root-owned env file.
2. Decide TLS: behind nginx or an ALB set `SERVER_SSL_ENABLED=false`; to terminate
   in the JVM set `SERVER_SSL_KEY_STORE`, `SERVER_SSL_KEY_STORE_PASSWORD` and
   `SERVER_SSL_KEY_STORE_TYPE`. The prod profile has `server.ssl.enabled` true by
   default and **no keystore is configured anywhere**, so without one of these two
   choices it will not start (verified 2026-11-29: `SSL is enabled but no trust
   material is configured for the default host`).
3. Note that `prod` sets `flyway.baseline-on-migrate: false`. If that server's
   database has tables but no `flyway_schema_history`, Flyway will stop rather than
   silently baseline it. See `DATABASE-RECOVERY.md` for the deliberate baseline step.
4. Take a backup first. Then restart and read the log.

---

## What was actually verified, and what was not

Checked on 2026-11-29 against a scratch local database
(`traderakshak_restore_test`, restored from a real backup), never production:

- **The switch works with no code change.** With `SPRING_PROFILE=prod` and the three
  variables set, the application activated the `prod` profile and connected to the
  scratch database — Flyway reported `Successfully validated 61 migrations` against
  it, not against `traderakshak`.
- **prod refuses to fall back.** With `DATABASE_URL` set but `POSTGRES_USER` and
  `POSTGRES_PASSWORD` unset, startup failed with the sentinel user above and exit
  code 1. It did not connect with the committed dev credentials.
- **Not verified: a full HTTP boot.** In this session the embedded Tomcat could not
  start (`Unable to establish loopback connection`) — an environment restriction on
  the shell used, not a configuration fault: the unmodified `dev` profile fails in
  exactly the same way there, while `START.bat` runs normally. Everything up to and
  including the database connection and Flyway validation did run.

## Known remaining gap

The local development password `123456` is still a hardcoded fallback in
`START.bat`, `INSTALL.bat`, `RESET-DATABASE.bat`, `BACKUP-DATABASE.bat`,
`db-setup.bat` and `docker-compose.yml`. It has been removed from `.env.example`.
Removing it from the launchers as well needs a decision about how `INSTALL.bat`
provisions a local password on a fresh machine — it currently writes that value
into a new `.env` — so it was left alone rather than break the one-click start.
It is a local-only credential, and production can no longer inherit it.
