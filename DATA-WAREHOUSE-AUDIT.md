# Data Warehouse — Phase 1: existing system audit

Audited 2026-11-29 against the live local database and the current source tree.
Everything below was read from the code or queried from the database; nothing is assumed.

**Conclusion up front:** this is not a greenfield build. A substantial Data Warehouse
already exists — 60+ endpoints, a generic fetch engine, a persisted job/batch model and
a working retry path. The enhancement is therefore mostly *consolidation, persistence and
coverage*, not new machinery. Three things are genuinely missing: a durable operation
model that survives a restart, a usable fundamental data model, and a single reusable
fetch popup. Those are where the work belongs.

---

## 1. What exists today

### The menu

| Item | Location |
|---|---|
| Nav entry | `frontend/src/app/app.component.ts:60` — `Data Warehouse` → `/data` |
| Component | `frontend/src/app/features/data-management/data-management.component.ts` (3,410 lines) |
| Controller | `backend/src/main/java/com/traderakshak/controller/DataController.java` (1,858 lines) |

There is **one** Data Warehouse component and **one** controller. The spec's instruction
to enhance rather than duplicate maps cleanly onto these two files.

The screen is currently a single long page, not a sidebar of 14 sections. It has no tab or
section state at all (no `activeTab`, no router children) — so the navigation structure in
the spec is genuinely new UI, but it wraps existing functionality rather than replacing it.

### Services behind it

`DataImportService`, `DhanBrokerService`, `DhanHistoricalBackfillService`,
`NseExchangeFetchService`, `IndexMembershipService`, `IndexHistoryFetchService`,
`DataFetchEngine`.

`DataFetchEngine` (1,088 lines) already provides much of what the spec asks for:

| Capability | Method |
|---|---|
| Generic fetch dispatch | `smartFetch(dataType, source, fromDate, toDate)` |
| Live progress | `getLiveProgress()` |
| Dashboard figures | `getDashboardStats(userId)` |
| Fetch log persistence | `saveFetchLog(...)`, `getFetchLogs(userId, page, size)` |
| Typed error catalogue | `enum ErrorCode` with `title` + `description` |
| Trading-calendar awareness | `isTradingDay`, `previousTradingDay`, `nextTradingDay`, `validateDateRange` |

The spec's section 17 (error reference IDs and recommended actions) should extend
`ErrorCode`, not introduce a second error vocabulary.

### Existing endpoints (grouped)

Already present, and all must keep working:

- **Overview / stats** — `GET /data`, `/data/activity`, `/data/dashboard-stats`, `/data/stats`
- **Fetching** — `POST /data/activity/fetch`, `/data/activity/stop`, `GET /data/fetch-progress`, `/data/fetch-logs`, `POST /data/fetch-cache/clear`
- **Dhan historical backfill** — `POST /data/dhan/historical-backfill` plus `/latest`, `/stop`, `/clean`, `/retry-failed`, `/retry-skipped`, `/skipped`, `/skipped-symbols`, `/batches`, `/batches/{id}/retry`, `/fetch-from-file`, `/errors/download`, `/missing-data/download`, `/symbol-overrides` (list/save/upload/delete)
- **Instruments** — `POST /data/dhan/instruments/refresh`, `GET .../refresh/status`
- **Stock master** — `GET /data/stock-master/preview`, `/stats`, `/logs`
- **Index data** — `POST /data/index-history/fetch`, `GET /data/index-history/coverage`, `POST /data/index-membership/refresh`, `GET /data/index-membership`, `/index-membership/symbol`
- **Backend tables** — `GET /data/backend-tables`, `/{key}/download`, `POST /{key}/upload`, `/{key}/clean`
- **Cleanup** — `GET /data/cleanup/summary`, `POST /data/cleanup/stock-master-duplicates`
- **Backup / restore** — `POST /data/database/backup`, `/database/backup/upload`, `/database/remove`, `GET /data/database/remove/status`
- **Manual import** — `POST /data/activity/manual-upload`, `POST /data/upload`
- **Fundamentals** — `GET /data/fundamentals/preview`
- **Support** — `GET /data/validate-dates`, `/error-codes`, `/market-holidays`, `POST /data/market-holidays/fetch`, `GET /data/dependencies`

So of the spec's 14 sections, the ones with real backing already are: Overview,
Instrument Master, Data Import, Fetching Monitor, Cleaning, Backup, Restore.
The ones that are mostly absent are: Exchange & Market Management, Fundamental Data
Management, Data Quality & Validation, Manual Data Management (as a workflow rather than
a file upload), API & Data Source Management, and Operation History as an audited trail.

---

## 2. Database state (queried, not assumed)

### Tables that matter

| Table | Rows | Size | Role |
|---|---:|---|---|
| `broker_market_candles` | 3,241,772 | 1935 MB | **the** master OHLCV table, all timeframes via `candle_mode` |
| `dhan_instruments` | 204,521 | 76 MB | broker instrument master |
| `stock_master` | 23,866 | 13 MB | tracked universe |
| `dhan_historical_jobs` | 21 | 288 kB | **existing operation record** |
| `dhan_backfill_batches` | 146 | 144 kB | **existing per-batch checkpoints** |
| `market_holidays` | — | 80 kB | exchange calendar |
| `data_fetch_logs`, `activity_logs`, `upload_logs` | — | 48 kB ea. | logging |
| `broker_api_fetch_jobs`, `processing_jobs`, `processing_job_details` | — | 32–40 kB | other job tracking |
| `stock_index_membership`, `index_data` | — | 40 kB | index data |
| `fundamentals`, `broker_fundamentals`, `broker_corporate_actions` | **0, 0, 0** | — | **empty** |

Daily history: **408 sessions, 2025-04-01 → 2026-11-23.** 61 Flyway migrations applied,
0 failed, 0 baselines (`V59` never existed — the gap in numbering is expected).

### `dhan_historical_jobs` already models an operation

`id, user_id, institution_id, status, mode, interval_minutes, from_date, to_date,
requested_from_date, requested_to_date, exchanges, segments, instrument_filter,
total_instruments, processed_instruments, total_chunks, processed_chunks,
imported_candles, failed_chunks, current_symbol, message, started_at, completed_at,
stop_requested, created_at, updated_at, successful_instruments, failed_instruments,
skipped_instruments, dismissed`

And `dhan_backfill_batches` gives the checkpoint grain:

`id, job_id, batch_index, month_label, from_date, to_date, status, total_instruments,
processed_instruments, imported_candles, failed_instruments, skipped_instruments,
successful_instruments, error_message, started_at, completed_at, created_at`

**This is the checkpoint mechanism the spec asks for, already built — but only for the
Dhan historical backfill.** The correct design is to generalise this pair into an
exchange- and data-type-agnostic operation model that the backfill becomes one case of,
*not* to invent a parallel set of tables beside it.

---

## 3. The three real gaps

### Gap 1 — operation state is in memory, so a restart loses it

`DataController` holds:

```java
private final Map<Long, Map<String, Object>> userActivities  = new ConcurrentHashMap<>();
private final Map<Long, Map<String, Object>> removalProgress = new ConcurrentHashMap<>();
```

Every operation started through `POST /data/activity/fetch` lives only in that map. A
server restart, a crash, or a redeploy loses the operation entirely — there is nothing to
detect as interrupted and nothing to resume from. The spec's section 9 ("server restart",
"application crash", "recovery after server restart") cannot be satisfied while this is
the storage. `dhan_historical_jobs` shows the pattern to follow; `/data/activity/fetch`
simply does not use it.

This is the single highest-value fix in the whole brief.

### Gap 2 — fundamental data has no usable model

All three tables are empty, and `fundamentals` is missing most of what sections 6 and 10
require:

- **No `publication_date`.** Only `period`. Without the date a figure became public,
  section 6's requirement to prevent look-ahead bias in backtesting **cannot be met** —
  there is no way to ask "what was known on this date".
- **No consolidated/standalone flag**, which section 11 asks to validate mismatches on.
- **No restatement history** — one row per symbol/period, so a revised result overwrites
  the original rather than being preserved beside it.
- **Missing fields:** PBT, tax, interest, depreciation, operating profit, total/current/
  non-current assets, total liabilities, borrowings, shareholders' equity, reserves, cash
  and equivalents, net worth, all five cash-flow lines, ROA, operating/EBITDA/net margins,
  promoter pledge, mutual fund holding, insurance holding, retail holding, CAGR columns.

This needs a new, properly keyed set of tables. It is additive — the existing `fundamentals`
table is empty, so nothing is at risk, but it is referenced by `GET /data/fundamentals/preview`
and must not be dropped.

### Gap 3 — no single reusable fetch popup

Fetching is currently started from several places with their own UI and their own progress
reads (`/data/fetch-progress`, `/data/dhan/historical-backfill/latest`,
`/data/dhan/instruments/refresh/status`). Section 7/8/15 require one modal driven by one
backend progress contract. The modal is new UI, but it should read a single generalised
operation endpoint rather than the three it would otherwise have to special-case.

---

## 4. Protection surface — what must not break

`broker_market_candles` is read by **25** classes. Any schema or semantic change to it is a
platform-wide change:

`BacktestEngine`, `StrategyBuilderService`, `StrategyConditionEvaluator`,
`StockRankingService`, `StockTrackerService`, `EligibleStockQualificationService`,
`SupportResistanceService`, `MarketRegimeService`, `SectorOpportunityService`,
`IndicatorCacheService`, `LiveCandleAggregator`, `StartupSyncService`,
`StockUploadHistoryService`, `MarketDataGapDetector`, `DeadSymbolService`,
`SymbolSchemaGuard`, `TimeframeCatalogue`, `PositionMonitorService`,
`DhanHistoricalBackfillService`, `DhanBrokerService`, `DataImportService`,
`DataFetchEngine`, `DataController`, `DashboardController`, `HealthController`.

Rules this imposes, in addition to the brief's own:

- **One master table per feed.** New views, never a second copy of candle data.
- `broker_market_candles` changes are **additive only** (new nullable columns, new indexes).
  No column renames, no type narrowing, no `DELETE`/`TRUNCATE` in a migration.
- The 20 scheduled jobs (live feed, EOD catch-up, indicator warm-up, reconciliation,
  regime, position monitor) all write or read through these services. Nothing in this work
  may change their cadence or their write paths.

### Known destructive migration

Of 61 migrations: **no `TRUNCATE` and no unqualified `DELETE FROM` anywhere.** The only
`DROP TABLE` is `V40__storage_cleanup.sql` (`dhan_historical_candles`, which had zero rows
and no Java references). Five migrations rewrite rows in place: `V27`, `V30`, `V43`, `V54`,
`V56`.

---

## 5. Implementation plan

Ordered so that each phase is useful on its own and nothing later depends on
un-reviewed earlier work.

| Phase | Work | Risk |
|---|---|---|
| 1 | **This audit.** | none |
| 2 | Sidebar navigation + section shells inside the existing component; dashboard cards wired to real `/data/dashboard-stats` and new counters. No backend writes. | low — additive UI |
| 3 | Generalise `dhan_historical_jobs`/`dhan_backfill_batches` into `dw_operation` + `dw_operation_checkpoint` (new tables, additive). Make `/data/activity/fetch` persist through them. Backfill keeps its own tables and is adapted to read/write the new ones. | medium — new write path |
| 4 | One reusable fetch modal reading one generalised progress endpoint; operation monitor tabs over the persisted operations. | low |
| 5 | Checkpoint recovery: interruption detection on startup, Fetch Remaining Data, Retry Failed, idempotent upsert, duplicate-job guard. | medium |
| 6 | Fundamental data model (new tables with `publication_date`, consolidated/standalone, restatement history) + manual entry, bulk upload, maker-checker approval. | low — tables are empty |
| 7 | Data quality: issue register, duplicate/invalid-OHLC/missing-session detection over existing data. Read-only detection first, correction second. | low |
| 8 | Backup/restore screens over the existing `BACKUP-DATABASE.bat`, `VERIFY-BACKUP.bat` and `/data/database/*` endpoints. | medium — restore |
| 9 | Test pass against the 20 acceptance cases in the brief. | none |

### Decisions taken, with reasons

1. **Generalise, don't duplicate.** `dw_operation` supersedes the in-memory map and becomes
   the parent of the existing backfill job rows rather than a rival to them. The brief
   forbids duplicate tables and the platform already has 25 readers depending on the
   current shape.
2. **Exchange is a column from day one** (`exchange`, `segment`), defaulting to NSE, so BSE,
   MCX, NASDAQ and crypto need data rather than migrations.
3. **Fundamentals get `publication_date` and a restatement key**, because without them the
   brief's own look-ahead-bias requirement is unimplementable later.
4. **Never silently fix data.** Quality detection writes issues; correction goes through the
   manual workflow with maker-checker, per sections 10E and 11.
5. **Progress comes from the database**, not from a frontend timer and not from an in-memory
   counter — that is the only way "recoverable after restart" and "accurate percentage" can
   both hold.

### Where estimates are refused

The brief says twice not to invent record estimates or processing times. `dw_operation`
therefore stores `total_expected` as **nullable**, and the UI shows an indeterminate
progress indicator when it is null rather than a percentage computed from a guess.
