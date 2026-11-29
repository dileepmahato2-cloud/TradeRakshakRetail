# Backup, recovery and schema migration

This machine has lost its entire database twice. Everything below exists because of
that. If you are here in an emergency, go straight to **Recovery**.

---

## Backup

| | |
|---|---|
| What runs | `BACKUP-DATABASE.bat scheduled` |
| Scheduled as | Windows Task Scheduler task **TradeRakshak Database Backup** |
| How often | every 6 hours, from 00:15 |
| Where | `E:\TradeRakshak-Backups` — deliberately **outside** the application folder |
| Format | `pg_dump -Fc` (custom format, compressed, restorable table-by-table) |
| Retention | newest 20 dumps; older ones removed |
| Live database | never written to; `pg_dump` only reads |

A backup that lives inside the thing it protects is not a backup. On 2026-08-23 a
reset deleted the database directory and there was nothing anywhere on the machine
to restore from, which is why the destination is on a different path entirely.

`BACKUP-DATABASE.bat` refuses to report success unless the dump exists, clears a
size floor, can be read back by `pg_restore --list`, and is not less than half the
median size of the last three dumps. That last check caught a run on 2026-09-07
that finished in 13 seconds and wrote 56 MB where the previous good dump was 884 MB
— it held 6% of the candle history and passed every other check.

### Scheduled-task settings — fixed 2026-11-29

The task existed but could not be relied on, on a laptop. All four were corrected:

| Setting | Was | Now | Why it mattered |
|---|---|---|---|
| `DisallowStartIfOnBatteries` | `True` | `False` | On battery the run was simply refused. The last result before the fix was `0x800710E0` — "the operator or administrator has refused the request", the battery condition. |
| `StopIfGoingOnBatteries` | `True` | `False` | Unplugging mid-dump killed the backup part-written. |
| `StartWhenAvailable` | `False` | `True` | A slot slept through was skipped permanently, never caught up. `NumberOfMissedRuns` stood at 2. |
| `WakeToRun` | `False` | `True` | The machine was never woken for a backup. |

This is the same failure that lost four trading days of market data: a scheduled job
that never fires leaves no error, just an absence.

To confirm the task is still healthy:

```powershell
Get-ScheduledTaskInfo -TaskName 'TradeRakshak Database Backup' | Format-List LastRunTime,LastTaskResult,NextRunTime,NumberOfMissedRuns
```

`LastTaskResult` of `0` is success. Anything else, read the table above.

---

## Verifying a backup

A dump that lists its contents cleanly can still fail a real restore. The only proof
is to restore it.

```powershell
.\VERIFY-BACKUP.bat
```

It restores the newest dump into a throwaway database
(`traderakshak_restore_verify`), compares table and row counts against the live
database, prints `[OK]` or `[!] BACKUP VERIFICATION FAILED`, then drops the
throwaway. It never writes to `traderakshak`, so it is safe to run while the
application is running. Exit code 0 means the backup demonstrably restores.

```powershell
.\VERIFY-BACKUP.bat "E:\TradeRakshak-Backups\traderakshak-scheduled-20261127-121502.dump"
.\VERIFY-BACKUP.bat -KeepScratch     # leave the restored copy to inspect
```

Worth scheduling weekly. An unverified backup is a guess.

### Last verified restore

2026-11-29, dump `traderakshak-verify-20261129-112024.dump` (83.4 MB), restored into
a scratch database in 106 seconds with `pg_restore` exit 0:

| | Live | Restored |
|---|---|---|
| `broker_market_candles` rows | 3,269,842 | 3,269,842 |
| `stock_master` rows | 23,866 | 23,866 |
| `flyway_schema_history` rows | 61 | 61 |
| base tables | 319 | 319 |
| schema version | V62 | V62 |

The restored database reports 1572 MB against the live 2084 MB. That difference is
expected and not data loss: a fresh restore has no dead tuples and rebuilds every
index from scratch, so it is simply the same data without the bloat.

The newest candle in the backup is 2026-11-23, which matches the known gap in market
data for 24–27 November. The backup is faithful; the gap is upstream of it.

---

## Recovery

Work on a copy and rename it into place. Do **not** restore over the live database:
if the restore turns out to be bad you will have destroyed the only remaining
evidence along with it.

1. **Stop the application.** `STOP.bat`. Nothing may hold a connection.

2. **Choose a dump and prove it first.**
   ```powershell
   dir E:\TradeRakshak-Backups
   .\VERIFY-BACKUP.bat "E:\TradeRakshak-Backups\<chosen>.dump"
   ```
   If this fails, pick an older dump. Do not continue on a dump that failed.

3. **Restore into a new database, not the live one.**
   ```powershell
   $env:PGPASSWORD='<local password>'
   cd 'C:\Program Files\PostgreSQL\18\bin'
   .\psql -U postgres -d postgres -c "CREATE DATABASE traderakshak_new;"
   .\pg_restore -U postgres -d traderakshak_new -j 2 --no-owner --no-privileges "E:\TradeRakshak-Backups\<chosen>.dump"
   ```

4. **Check it before trusting it.**
   ```powershell
   .\psql -U postgres -d traderakshak_new -c "SELECT count(*) FROM broker_market_candles;"
   .\psql -U postgres -d traderakshak_new -c "SELECT max(installed_rank), count(*) FROM flyway_schema_history;"
   .\psql -U postgres -d traderakshak_new -c "SELECT max(trade_date) FROM broker_market_candles;"
   ```

5. **Swap the names. The damaged database is kept, not dropped.**
   ```powershell
   .\psql -U postgres -d postgres -c "ALTER DATABASE traderakshak RENAME TO traderakshak_broken_20261129;"
   .\psql -U postgres -d postgres -c "ALTER DATABASE traderakshak_new RENAME TO traderakshak;"
   ```
   Both renames need zero open connections. If one is refused, something is still
   attached — check with
   `SELECT datname, application_name FROM pg_stat_activity WHERE datname LIKE 'traderakshak%';`
   and close it. Do not kill the `postmaster` process to force this (see below).

6. **Run `ANALYZE` before starting the application.**
   ```powershell
   .\psql -U postgres -d traderakshak -c "ANALYZE;"
   ```
   A freshly restored database has **no query statistics at all**, and PostgreSQL will not
   create them on its own: autoanalyze only fires once a table has accumulated enough
   modifications, so a restored table that is merely being *read* stays un-analyzed
   indefinitely. The planner is then guessing, and the difference is not subtle. Measured on
   this database on 2026-11-29, before and after:

   | Query | Without statistics / wrong index | With statistics and the right index |
   |---|---|---|
   | one symbol's close for one session | 3.594 ms | **0.076 ms** |
   | 60 daily bars for one symbol (RSI) | — | **0.102 ms** |
   | latest bar for all 1,291 tracked symbols | — | **5.3 ms** |

   `ANALYZE` on this 2 GB database takes **under two seconds**. Skipping it is how a recovery
   gets blamed for "the application is slow since the restore".

   This is also worth checking on a database that has *not* been restored. On 2026-11-29 the
   four main tables had `last_analyze` and `last_autoanalyze` both NULL and `n_live_tup` of 0 -
   statistics had been reset at some point and, because nothing was writing to the candle
   table, autoanalyze never fired to replace them:
   ```powershell
   .\psql -U postgres -d traderakshak -c "SELECT relname, last_analyze, last_autoanalyze, n_live_tup FROM pg_stat_user_tables WHERE relname IN ('broker_market_candles','stock_master','dhan_instruments','tracked_stocks');"
   ```
   Both columns NULL means run `ANALYZE`.

7. **Start and read the log.** `START.bat`. Flyway will apply anything newer than the
   dump's schema version, in order.

8. **Only once the application is confirmed healthy**, drop the kept copy:
   `DROP DATABASE traderakshak_broken_20261129;`

### Do not hard-kill PostgreSQL on this machine

The `postgresql-x64-18` service is **Stopped**; PostgreSQL runs here as an orphaned
manual `postmaster`. Killing it has destroyed this database before. Stop the
application and close connections instead.

---

## Applying the schema to a production server

Flyway owns the schema and runs automatically at startup. The whole procedure is
therefore "back up, confirm what is pending, rehearse it on a copy, deploy".

### State as of 2026-11-29

- 61 migrations on disk, `V1`–`V62`. **`V59` does not exist** and never did — the gap
  in numbering is expected and is not a missing file.
- The local database has all 61 applied, `0` failed, and `0` baselines. It was built
  by real migrations, so it is a valid reference for what production should look like.

### Which migrations are destructive

Checked across all 61 files: **no `TRUNCATE` anywhere, and no unqualified
`DELETE FROM` anywhere.** Nothing in the migration set empties a table.

| Migration | What it does | Risk |
|---|---|---|
| `V40__storage_cleanup.sql` | `DROP TABLE IF EXISTS dhan_historical_candles`, plus drops two indexes (`idx_bmc_symbol_std` and one other) | The only `DROP TABLE` in the set. The table had zero rows and no references in the Java source; it was superseded by `broker_market_candles`. The dropped indexes are structurally redundant, not merely unused. Still: on a production server, confirm `SELECT count(*) FROM dhan_historical_candles;` is 0 before applying. |
| `V27`, `V30`, `V43`, `V54`, `V56` | contain `UPDATE` statements that rewrite existing rows in place | Not reversible by re-running a migration. `V56__rebuild_upload_history_base_price.sql` recomputes stored base prices. These are the migrations a backup actually protects you from. |

Everything else is additive — `CREATE TABLE`, `ADD COLUMN`, `CREATE INDEX`.

### Procedure

1. **Back up on the server and keep the dump off that server.**
   ```bash
   pg_dump -Fc -f /var/backups/traderakshak-premigration-$(date +%Y%m%d-%H%M%S).dump traderakshak
   ```
   Do not continue if this fails.

2. **List what is pending.** On the server:
   ```bash
   psql -d traderakshak -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 10;"
   ```
   Compare the highest `version` with the files in
   `backend/src/main/resources/db/migration/postgresql/`. Everything above it will be
   applied, in version order.

3. **Rehearse on a copy — this is the step that makes the procedure repeatable.**
   Restore the dump from step 1 into a scratch database on a non-production machine
   and start the new jar against it:
   ```bash
   createdb traderakshak_premigration_check
   pg_restore -d traderakshak_premigration_check -j 2 --no-owner --no-privileges <dump>
   SPRING_PROFILE=prod SERVER_SSL_ENABLED=false \
     DATABASE_URL='jdbc:postgresql://localhost:5432/traderakshak_premigration_check' \
     POSTGRES_USER=postgres POSTGRES_PASSWORD='<scratch password>' \
     ./start-server.sh
   ```
   Read the Flyway lines in the log. If migrations apply cleanly against a copy of
   production, they will apply cleanly to production. If they do not, you have found
   out at no cost. Drop the scratch database afterwards.

4. **Deploy and restart.** Ship the jar and restart the service. Flyway applies each
   pending migration in its own transaction and records it in
   `flyway_schema_history`. A migration that fails rolls itself back and stops
   startup rather than leaving the schema half-changed.

5. **Verify.**
   ```bash
   psql -d traderakshak -c "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;"
   ```
   Every row `success = t`, and the highest version matching the newest file.

### Guard rails now set in the prod profile

- `flyway.clean-disabled: true` — `flyway clean` drops every object in the schema.
  It can never run against production.
- `flyway.baseline-on-migrate: false` — the dev default is `true`, which against a
  **populated** production database with no `flyway_schema_history` would stamp
  whatever schema it finds as the baseline and mark every earlier migration as
  skipped. The schema would then silently diverge from the code with no error at
  all. `false` makes Flyway stop and say so, leaving the decision to a person.
- `flyway.validate-on-migrate: true` — a migration file edited after it was applied
  stops startup instead of being ignored.

### If production has tables but no `flyway_schema_history`

Only in that case, and only deliberately — after a backup — baseline it to the
version its schema actually matches, then restart:

```bash
psql -d traderakshak -c "SELECT count(*) FROM information_schema.tables WHERE table_schema='public';"
# then, with the Flyway CLI, naming the version the schema really is at:
flyway -url=jdbc:postgresql://127.0.0.1:5432/traderakshak -user=... -baselineVersion=<n> baseline
```

Choosing the wrong `baselineVersion` permanently skips real migrations. If you are
not certain which version the schema matches, restore the dump to a scratch database
and compare it against a locally migrated database first.
