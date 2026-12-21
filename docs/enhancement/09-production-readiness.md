# Production readiness — Start, Stop, Install, and hosting on the server

Written 21 December 2026, on branch `revamp/11.5-2026-12-16`, after phase 3C.

Two questions were asked: **are the new features covered by START / STOP / INSTALL**, and **will this run smoothly once hosted**. Both are answered below from checks that were actually run, with the things that could not be checked here named as such rather than passed over.

---

## 1. Do the scripts cover everything that was added?

**Yes, with no change needed** — and that was verified, not assumed.

The scripts do not list features. They compare file dates against the built jar, so anything added under a watched directory is picked up automatically. Everything from this phase sits under one:

| What was added | Watched directory | Picked up by |
|---|---|---|
| `AttentionAlertService`, `AttentionRules`, `PortfolioViewService`, two controllers | `backend/src/main/java` | jar rebuild |
| `V137__attention_alerts.sql`, `V138__portfolio_menu.sql` | `backend/src/main/resources/db` | jar rebuild **and** pre-migration backup |
| `endpoints.txt`, `institute-data.txt` | `backend/src/main/resources/access` | jar rebuild |
| Three new screens, two routes, the System Settings tab | `frontend/src` | full frontend rebuild |

Both safety nets were run by hand against today's tree:

```
jar:      21/12/2026 01:51:33
backend:  21/12/2026 07:19:26     backend newer than jar: True
frontend: 21/12/2026 07:22:45     frontend newer than jar: True

newest migration: V138__portfolio_menu.sql  21/12/2026 07:14:11
newest dump:      traderakshak-premigration-20261220-204530.dump  20/12/2026 20:45:44
=> pre-migration backup WILL run
```

So the next START rebuilds, and dumps the database before Flyway touches it. If that dump fails, the application **does not start** — applying a schema change with no backup is how a database gets lost, and this machine has lost one twice.

The rule-engine check was also run. The three built bundles that no Maven step regenerates are all newer than their source, so nothing stale would ship:

```
newest engine source: indicators.ts  21/12/2026 01:52:21
  ok  engine.mjs            21/12/2026 01:52:45
  ok  strategy-builder.js   21/12/2026 01:52:45
  ok  rule-worker.js        21/12/2026 01:52:45
```

`INSTALL.bat` needs nothing new either: it installs Java, Node and Maven, builds, prepares PostgreSQL, backs up before a pending migration, registers the monthly backup, and starts. The new tables arrive through Flyway at boot like every other migration. `install.sh` and `start.sh` keep the same source lists — the comment in `start.sh` says "kept in step with START.bat and install.sh", and they still are.

`STOP.bat` and `stop.sh` stop a process; nothing in this phase changes that.

---

## 2. Hosting on the server

### Needs no configuration change
- **No new paths.** Every new address is under `/api/`, which `deploy/nginx-traderakshak.conf` already proxies. The SSE stream keeps its own `location` with `proxy_buffering off` and a 24-hour read timeout.
- **Heap is already explicit.** `start-server.sh` sets `-Xmx768m` for the 2 GB box with the reasoning written down. A bare `java -jar` gets ~512 MB and dies on the bars load, so the unit file must keep calling that script and not the jar directly — `deploy/traderakshak.service` does (`ExecStart=/bin/bash /opt/traderakshak/start-server.sh`).
- **Backup before deploy.** `ExecStartPre=…/PREDEPLOY-BACKUP.sh --if-pending` dumps only when the build has unapplied migrations.
- **Timezone.** The new scheduled jobs carry `zone = "Asia/Kolkata"` explicitly; the server runs UTC, and this is the only thing that makes 16:45 mean 16:45 in Mumbai.

### Checked for this phase
| Check | Result |
|---|---|
| Backend test suite | **1213 pass, 0 failures** (18 new) |
| Production frontend build | Clean, **481.63 kB** initial against a 512 kB budget — unchanged from before the phase |
| `tsc --noEmit` | Clean |
| Endpoint rules in step with the controllers | `EndpointRulesTest` passes — all 8 new addresses registered |
| Admin-only screen list in step with the routes | `AdminScreenFilesTest` passes |
| Institute data view decided for every reachable address | `DataViewRulesTest` passes — it **found five addresses with no decision** and they were fixed, not listed as exceptions |
| Secrets in new code or logs | None. The new logs carry counts, rule keys and dates — nothing a reader owns |
| Forbidden vocabulary in new screens | None. Every match is Angular's `signal()` or the mandated "Not a buy or sell call" disclaimer |
| Query plans | The symbol filter is pushed into SQL in batches of 500, written to match `idx_bmc_daily_usym_date` exactly. A date-range-only query cannot use that partial index and scans the daily partition; V45 records that this cost ranking 0.6 s → 16.7 s the last time |
| Nightly write cost | Findings are gathered and written in one batch, not one INSERT each |

### What this phase deliberately did not do
- **No index was added.** Two were considered for the date-range case and rejected: V42, V44 and V45 are three migrations arguing about indexes on this one table, and the cheaper fix — naming the symbols in the query — uses an index that already exists.
- **No corporate-action adjustment was invented.** `ratio_text` is free text. A figure whose window spans an action says so instead.
- **No market-cap thresholds were invented.** The size band is read from the reader's own uploads, which already carry it.

---

## 3. What is still open, and what it blocks

### Blocking a clean first boot on the server
1. **The migration gap, measured rather than guessed.** An earlier draft of this page said "V101 – V138, 38 migrations", from the note that the local database sat at V100. Running the rehearsal on the 20 December dump read `START_VERSION=130`, so locally the gap is **V131 → V138, eight migrations**. The 38 was inferred from a stale note and was wrong.

   **The server's Flyway version is still unknown from here**, and that is the number that matters. Read it before deploying, either from a fresh server dump through `REHEARSE-MIGRATION.bat`, or directly:

   ```powershell
   ssh ubuntu@13.201.233.79 "psql -U traderakshak -d traderakshak -tAc \"SELECT max(version::numeric) FROM flyway_schema_history WHERE success\""
   ```

   Until that is known, treat the first boot as the largest risk in the release: whatever the gap turns out to be, Flyway applies all of it at once with only the pre-deploy dump behind it. **Rehearse it on a copy of the SERVER database, not the local one** - this machine's history is not the server's.
2. **Nothing in this phase has been seen running.** The application cannot start in this shell — embedded Tomcat fails on a loopback socket — so no screen was opened and no role was signed in as. Every claim above about behaviour comes from the code and the tests; none comes from a screen. `docs/enhancement/07-regression.md` is written and unworked for exactly this reason.

   The **database** is reachable: the rehearsal restored a 100 MB dump into a scratch copy in 196 s and read its Flyway history, so the earlier note that it could not be reached no longer holds.

### Not blocking, but worth deciding
3. **HTTPS for `13.201.233.79:8080`** — recommended in `08-release.md`, needs a domain name and your approval. Until then sessions and passwords cross the network in the clear.
4. **The branch is unpushed** — `git push` cannot authenticate from this shell and `gh` is not installed.
5. **Three findings from phase 5 still await a written decision**: 12 stub routes with no controller behind them, routes with no permission key, and 49 screens with no `aria-` attribute.
6. **Per-reader reads in the nightly job.** `heldAt` and `closedTrades` run one query a reader a rule. Bounded by the number of readers and they are reads, so it finishes well before the next session; worth revisiting only if reader counts reach the 10,000 the capacity test was sized for.

---

## 4. Recommended order for going live

1. Push the branch from your own terminal:
   `git -C "E:\Stock Market\TradeRakshak" push origin revamp/11.5-2026-12-16`
2. **Rehearse the migrations on a copy.** Do not skip this.

   ```powershell
   .\COPY-SERVER-BACKUP.bat -User ubuntu -Key "C:\keys\server.pem"
   ```

   ```powershell
   .\REHEARSE-MIGRATION.bat
   ```

   It restores that dump into a throwaway database, applies this build's migrations to it with
   **production's** Flyway settings, and prints the version it started at, the version it ended at
   and anything still outstanding. It never opens the real local database and never starts the
   application, so no scheduled job, broker call or Telegram post can fire while a copy of real
   data is open. Add `-Keep` to keep the copy and point the app at it afterwards.

   Exit 0 means every migration applied. Exit 2 means it did not - the copy is left in place with
   the failing row in `flyway_schema_history`, and the release should not go out.
3. Work `07-regression.md` on that instance — every screen against every role, both themes, the four widths.
4. Take a fresh dump of the live database, then deploy.
5. After the first boot, confirm `flyway_schema_history` ends at V138 and that the two new menu rows appear for a non-admin login.
6. Decide HTTPS.
