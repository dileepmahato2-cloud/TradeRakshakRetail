# Update plan: new menus, support and resistance for every index, Stock Outlook column

Branch `feature/menu-sr-outlook`, based on `release/11.5-2026-12-22-combined` (a7e1f58), the code in the 22 Dec release.
Written 2026-12-22. **No feature code has been changed.** This plan waits for your approval.

Spec: `docs/01-requirements.md`, `docs/02-hld-lld.md`, `docs/03-data-ingestion.md`, `docs/04-calculation-logic.md`.
Screen reference: `docs/ui-reference/TradeRakshak-sample-screens.html`.

---

## 1. The most important finding

Prompt 4 says "move features to the new menus". But most of what the new screens show is built by
**engines that do not exist yet**:

- the six-factor Health Score;
- Sector Strength (Sector Outlook);
- Stock Picks;
- industry classification.

These are features F2, F4, F5 and F6 of the kit's Prompt 1. They have never been built.

Moving pages cannot fill them. Without the Sector Strength engine and an NSE industry list, the new
Stock Outlook column (Part C) would show "Not ranked" for every stock.

The input data is also missing in our database today:

| Input the spec needs | In our database now | Status |
| --- | --- | --- |
| NSE industry classification (symbol → Industry) | `stock_master.industry` is "Unknown" for all 24,846 rows | MISSING: needs your NSE classification file |
| Delivery % per stock per day | `broker_delivery_volumes` exists but has 0 rows locally (server not checked) | PARTIAL |
| FII index-futures long and short (participant OI) | no table | MISSING |
| India VIX, Nifty 50, Nifty 500 daily closes | `index_data`: 169 indices, only 17 days locally (30 Nov to 22 Dec) | PARTIAL: needs the 5-year backfill |
| Near-month Nifty option IVs (skew) | option chain is a current snapshot only, NIFTY | MISSING as history |
| Gold price series (MCX gold near-month) | none | MISSING |
| MCX futures and global index OHLC (support and resistance tabs) | none | MISSING |

**Decision needed (Q1):** see section 9. My recommendation is to build in phases:

- **Phase 1:** Parts A, B and C as Prompt 4 describes them, with the empty blocks saying plainly
  "Not available yet" until their data or engine exists. Never sample figures.
- **Phase 2:** the industry classification upload and the Sector Strength engine. Part C needs these
  to show anything real.
- **Phase 3:** the Health Score and Stock Picks.

---

## 2. Discovery: what exists today (EXISTS / PARTIAL / MISSING)

### Part A: menus

| Item | Status | Evidence | Notes |
| --- | --- | --- | --- |
| Home page | EXISTS | `frontend/src/app/features/home/home.component.ts` (route `/home`) | Sections: Your paper account, Market conditions, Events in the next 7 days, Go to |
| Main menu | EXISTS | Rows of `acl_menu_items` are sent by the server. Sidebar: `frontend/src/app/app.component.ts` | Menu order comes from `sort_order` |
| Phone bottom bar | EXISTS | `app.component.ts`, `bottomItems()` | It shows the **first four menu items**: Paper Portfolio, Home, Market Health Checkup, Chart. "Market Health becomes Sectors" means giving Sector Strength that menu position |
| Router | EXISTS | `frontend/src/app/app.routes.ts` | |
| Market Health Checkup page | EXISTS (different design) | `features/market-intel/market-intel.component.ts` at `/market-breadth` (plus `/market-breadth/classic`). Backend: `MarketIntelService`, `/tracker/intel/*` | Tabs: Overview, Breadth, Sectors, History, Alerts, Coverage, Download. Its score is the **old points score** (Strong Buy 80+ … Strong Sell under 20), not the spec's six-factor Health Score |
| Health Score (six factors, 0–100 normal curve) | MISSING | none | Spec F2 |
| Sector Strength page `/sector-strength` | MISSING | Closest are `/sector-intelligence` ("Sector Performance", `SectorOpportunityService`) and `sector_snapshot` (V91). Both group by **our own Nifty 500 sector scan**, not NSE Industry | Spec F4 |
| Stock Upload menu | EXISTS (different names) | "Stock Upload & Performance" → Upload Stock / Eligible Stocks / Top 5 Qualified Stocks; routes `/stock-tracker/:view` (upload, eligible, top5); one component, `features/stock-tracker/stock-tracker.component.ts` | The spec has Stock List Upload and Eligible Stock (two tabs). It has **no Top 5**. I keep Top 5: see Q5 |
| Eligible Stock 0–5% | EXISTS | Section 3 below | |
| Stock Picks | MISSING | none | Spec F5. Needs Sector Strength for its stage column |
| Data Warehouse | EXISTS | `features/data-management/data-management.component.ts` at `/data`; backend `DataController` | |
| Market Data Upload & Backfill page | PARTIAL | The index-close backfill exists (`POST /data/index-history/fetch`, via `IndexHistoryFetchService.fetchRange`). The Dhan candle backfill exists (`/data/dhan/historical-backfill/*`, with Stop, retry-failed, retry-skipped). The bhavcopy fetch exists (`DataFetchEngine`). | **MISSING:** delivery-file upload; industry classification upload; one backfill job covering the five NSE files with Pause / Resume / Retry gaps; upload history (there is `upload_logs`, for other uploads) |
| Old routes `/market-health*`, `/stock-upload/*` | Do not exist | | Our old routes are `/market-breadth`, `/stock-tracker/*` and `/data`. Section 5 lists their redirects |
| Permissions STOCK_PICKS, SECTOR_ACTION_LABELS | MISSING | Access control exists: `acl_permissions`, `acl_user_permissions`, `PermissionInterceptor`, `access/endpoints.txt` | They will be added as two ordinary permissions. See Q4 about who may grant them |

### Part B: support and resistance

| Item | Status | Evidence | Notes |
| --- | --- | --- | --- |
| Index daily close loader (`ind_close_all`) | EXISTS | `IndexHistoryFetchService`: hourly gap check after 18:00, plus `fetchRange`. Stores OHLC, volume and turnover for every index into `index_data` | Already stores all ~169 NSE indices every evening. It does not skip rows without high or low; the levels engine will |
| Index registry (code, NSE name, category, auto_registered, first_seen, hidden) | MISSING | `index_symbols` is a 4-index option-chain config table (0 rows locally) | Needs a new table (V147) |
| 5-year index backfill | PARTIAL | `fetchRange` can do it, one day per request. Locally only 17 days are stored | About 1,250 trading days. A one-off run on the server, after approval |
| Support and resistance engine | PARTIAL, **different method** | `SupportResistanceService` (737 lines), `/sr/indices`, `/sr/index/{key}`. Cache tables `sr_cache`, `sr_levels_cache`, `sr_alerts` | Today: pivots, Fibonacci, fractals, volume zones, round numbers and a strength score, for **4 indices** from broker candles, with no hold-rate gate. The spec needs: swing clusters, pivots and prior week/month extremes; ATR test and hold rules; walk-forward calibration; **show only ≥70% with ≥30 tests**; every index. See Q2 |
| The service's header comment names an outside app | Must change | `SupportResistanceService.java` lines 3–8 | Prompt 4 forbids naming any outside app. The comment will be rewritten |
| MCX and Global tabs | MISSING | no MCX futures or global index data | They will show "No data source configured yet" until one is set up (Q3) |

### Part C: Stock Outlook column

| Item | Status | Evidence |
| --- | --- | --- |
| The Eligible list | EXISTS | Section 3 |
| `GET /v1/sectors/stock-outlook` | MISSING | |
| Sector Strength run to read from | MISSING | (Q1) |
| NSE Industry per stock | MISSING | (Q1) |

---

## 3. The existing Eligible Stock 0–5% conditions (Part C, step 1)

**Which section this is.** The Eligible Stocks page (`/stock-tracker/eligible`) has two cards:

1. "Eligible Stocks 0 to 5%": a download button only. It downloads `/tracker/export/eligible/qualified`.
2. "Eligible Stocks — Qualified": the on-screen table of the same rows.

The spec's "Eligible Stock 0–5%" is therefore **the Qualified table**, and the download carries the same rows. The new column goes on that table and into the CSV.

**Code**

- Server: `backend/src/main/java/com/traderakshak/service/EligibleStockQualificationService.java`
  - `qualify(userId, institutionId, date)`, lines 428–660
  - `evaluate(...)`, lines 838–931
  - `resolve(...)`, the day used, lines 664–681
- Endpoints in `StockTrackerController`:
  - `GET /tracker/eligible/qualified`: the screen
  - `GET /tracker/export/eligible/qualified`: CSV
  - `GET /tracker/eligible/check`: "Why is a stock in the list?"
- Screen: `frontend/src/app/features/stock-tracker/stock-tracker.component.ts`
  - template lines 857–1010
  - `loadEligibleQualified()`, line 5429

**Data source**

- **The stocks tested:** this login's uploaded stocks, `universe()` (lines 350–367).
  - Table `tracked_stocks`, same login and institute, `is_active = 1`, not deleted, `base_price > 0`.
  - One row per symbol (the newest upload).
  - Each login sees only its own uploads.
- **Prices:** stored daily candles, through `StockTrackerService`.
  - While the market is open, today's running live bar is used instead of a close.

**Day used** (`resolve`, lines 664–681):

- With a date picked: that day, judged on its closes.
- Without a date, during market hours, when the newest stored close is before today: **today, LIVE**.
  - The list refreshes every minute.
  - The "previous close" is the newest stored close.
- Otherwise: the newest day with closes for ≥80% of the uploaded stocks.
- If the market day before the chosen day is not stored, a LIVE list is **withheld** and a past
  day shows a "behind" warning.

**Conditions**, all must pass, in this order:

| # | Condition | Exact rule in code | Where |
| --- | --- | --- | --- |
| 1 | Previous close below base | `prevClose < base` (prevClose ≥ base fails) | `qualify`, line ~536 |
| 2 | Price at or above base | `price >= base` (price < base fails) | line ~540 |
| 3 | 0–5% above base | `ret = round2((price − base) / base × 100)`, pass when `0 ≤ ret ≤ 5` | line ~541 |
| 4 | Volume | today's (or cumulative live) volume > average of the previous **20 completed** sessions; all 20 must exist | `evaluate`, `volOk` |
| 5 | RSI(14) | daily Wilder RSI(14) over the full stored history, **45.0 to 65.0 inclusive** | `rsiQualifies` |
| 6 | Month return | `round2((price − ref) / ref × 100)`; ref = the close of the previous month's last session; pass when **> 0 and < 10** | `monthReturnQualifies` |
| 7 | Stochastic RSI | Stochastic RSI (RSI 14) 28,3,3: %K crossed above %D on this session, **or** on the session before and %K is still above %D | `evaluate`, `stochOk` |
| 8 | SMA 50 | price ≥ average close of the last **50 completed** sessions, compared unrounded; fewer than 50 closes means INSUFFICIENT_DATA and never qualifies | `smaQualifies` |

**Sort order.** `StockTrackerService.RS_ORDER`:

1. RS vs Nifty 500 over 55 sessions, highest first. Stocks without RS go after those with it.
2. Volume ratio, highest first.

RS never rejects a stock. With "Show stocks that failed" ticked, the failed stocks follow, sorted by symbol.

**On-screen columns** (in order):

- Identity: #, Symbol, Type (F&O Stock or Equity Stock), Sector.
- Prices: Base, Prev Close, Close (Live Price while live), Elig. Return %.
- Volume: Volume, 20D Avg Vol, Vol Ratio.
- Indicators: RSI(14), Month Return %, Stoch RSI %K / %D, RS 55D, SMA 50, Price vs SMA 50 (%).
- Result per condition: Vol, RSI, Month, Stoch RSI, SMA 50.
- Status.

The Reason column was removed from the screen on 22 Dec; it remains in the CSV and in Check.

**Things that look different from the spec. I have NOT changed any of them. Please confirm (Q6):**

- **a. The 0–5% band and the month return are rounded to 2 decimals before they are compared.**
  - Example: a return of 5.004% is rounded to 5.00 and passes, although it is above 5%.
  - The SMA 50 rule compares unrounded, because you asked for that on 22 Dec.
  - The spec says "store full precision, round only when displaying".
- **b. The "Sector" column comes from the upload file** (`tracked_stocks.sector`), not from NSE's industry list. The new Stock Outlook column uses NSE Industry, so the two can differ on one row.
- **c. The list is per login.** Each login judges its own uploads. Stock Outlook will be looked up for the symbols each login's list returns.

---

## 4. What moves where

| Today | After | How |
| --- | --- | --- |
| Market Health Checkup page `/market-breadth`: Overview, Breadth, Sectors, History, Alerts, Coverage, Download tabs | **Home**: a "Market Health Checkup" section at the top (`/home`; `/` already lands there) | The existing **component is moved**, not copied. It renders as one section with no tabs. The Overview and Breadth blocks (moving-average ladder, A/D, 52-week highs/lows, volume participation, composite RSI) appear as "breadth blocks". The History, Alerts, Coverage and Download blocks need a home: see Q7 |
| Its old points score card and breakdown | Replaced by the six-factor Health Score card when Phase 3 is built | Until then, see Q1 |
| Its "Sectors" tab card | The **Sector Strength teaser** (top 3), when Phase 2 is built | Until then the existing card stays |
| — | **Sector Strength** menu `/sector-strength`, new | A new page. Placed in the 3rd menu position, so the phone bar shows "Sectors" |
| Stock Upload & Performance → Eligible Stocks (`/stock-tracker/eligible`) | Stock Upload → **Eligible Stock** → tab **Eligible Stock 0–5%** (`/stock-upload/eligible`) | The same component, re-routed |
| — | Eligible Stock → tab **Stock Picks** (`/stock-upload/eligible/picks`) | A new page (Phase 3); the tab is hidden without STOCK_PICKS |
| Upload Stock (`/stock-tracker/upload`), Top 5 (`/stock-tracker/top5`) | `/stock-upload/upload`, `/stock-upload/top5` | Re-routed; nothing else changes (Q5) |
| — | Data Warehouse → **Market Data Upload & Backfill** (`/data-warehouse/market-data`) | A new page in the Data Warehouse section. It reuses the existing index and bhavcopy fetchers |
| Support & resistance (`/sr/*`, currently shown elsewhere) | A card in the Home section | See Q2 |

## 5. Routes and redirects

Old routes keep working as redirects, so bookmarks still open:

- `/market-breadth` → `/home`
- `/market-breadth/classic` → `/home`
- `/market-health`, `/market-health/intelligence` → `/home`
- `/market-health/sectors` → `/sector-strength`
- `/stock-tracker`, `/stock-tracker/upload` → `/stock-upload/upload`
- `/stock-tracker/eligible` → `/stock-upload/eligible`
- `/stock-tracker/top5` → `/stock-upload/top5`
- `/stock-upload/picks` → `/stock-upload/eligible/picks`
- `/stock-upload/market-data` → `/data-warehouse/market-data`

The **menu rows change by migration**, only after the new pages work, and that migration has a rollback.

## 6. Schema migrations

All are versioned and backward compatible. Each has a rollback file in `db/rollback/postgresql`. No column is dropped and no data is deleted.

| Version | What |
| --- | --- |
| V147 | `index_registry`: index code, NSE name, category (Broad / Sectoral / Thematic / Strategy), auto_registered, first_seen, hidden, hidden_by, hidden_at. Filled from the `index_data` names already stored |
| V148 | Support and resistance tables: `sr_calibration` (version, asset class or instrument, bucket, tests, holds, hold rate) and `sr_levels` (instrument, trade date, rank, side, price, kind, touches, hold rate, tests). A **CHECK constraint enforces hold_rate ≥ 0.70 and tests ≥ 30**. The old `sr_cache` and `sr_levels_cache` are left in place, unused |
| V149 | Permissions `sector_labels.view` (SECTOR_ACTION_LABELS) and `stock_picks.view` (STOCK_PICKS), plus menu rows: Sector Strength, Eligible Stock, Market Data Upload & Backfill. Old menu rows are re-pointed, not deleted |
| V150 (Phase 2) | `industry_classification` (symbol, effective_from, ISIN, company, macro sector, sector, industry, basic industry; earlier versions kept), `sector_signal_daily`, `sector_outlook_snapshot`, `sector_track_record`, `upload_log` for the new uploads |
| V151 (Phase 3) | `hs_raw_inputs`, `hs_factor_daily`, `hs_daily`, `hs_markers`, `stock_pick` |

Before any migration runs locally, a backup is taken. Nothing runs on the server: you deploy it.

## 7. Access, enforced on the server

| Endpoint or page | Super Admin | Admin | Granted user | Regular user |
| --- | --- | --- | --- | --- |
| Home section, `/sr/*` and the new levels API, Sector Strength, `GET /v1/sectors/stock-outlook` | yes | yes | yes | yes |
| Action labels inside stock-outlook / sector replies | yes | yes | with SECTOR_ACTION_LABELS | **never sent** (neutral wording) |
| Stock Picks API and page | yes | **only with STOCK_PICKS** (403 otherwise) | with STOCK_PICKS | 403 |
| Market Data Upload & Backfill, `POST /api/admin/sectors/recalculate`, hiding an index | yes | yes | 403 | 403 |
| Granting the two permissions | yes | see Q4 | no | no |

How this is wired:

- Every new endpoint gets a line in `access/endpoints.txt`.
- Every new admin screen gets a line in `access/admin-screens.txt`.
- New endpoints that refuse in either mode go into `PermissionInterceptor.NEW_WITH_ROLES`.

## 8. Tests

- **Part C regression, written and run first, before any change.**
  - Run `qualify()` against the real local database for 3 past sessions that have stored closes (picked from the dates the database has closes for), for the login that holds the uploads.
  - Save every row's symbol, order and every existing column value as a golden JSON file.
  - After the change, the same call must give identical rows; the only addition allowed is the new outlook fields.
- **Golden tests from docs/04:**
  - Health Score 57.86 (shown 57.9, Greed);
  - zone edges;
  - gauge angles;
  - Nifty 50 pivots P/R1/S1/R2/S2 and the merged support;
  - Pharma week score 92.05 → 92 and month score 93.5 → 94;
  - a pick at +6.8%.
  - These test the engines when they are built. The Health Score and pick cases belong to Phase 3.
- **Index registration:**
  - a new index in the file is registered once;
  - a row with no high or low is skipped;
  - fewer than 60 days of history gives no levels;
  - 60–249 days uses the pooled rates;
  - no level below 70% or 30 tests can be stored (the database CHECK) or shown.
- **Stock Outlook:**
  - the previous run is used when tonight's run is not finished, and the header says so;
  - labels appear only for permitted users;
  - a stock with no Industry shows "Not ranked";
  - an Industry with fewer than 5 counted stocks shows "Not ranked";
  - "stock not counted";
  - when the call fails, the list still loads and the column shows "Unavailable".
- **Access:** every new endpoint, called as each of the 4 roles, returns data or 403. Every old route redirects.
- **Backfill panel:** tested against a fake NSE server returning 200, 404, 403, an HTML page and a timeout. Never the real site.
- **UI checks:**
  - phone (390 px) and desktop;
  - light, dark and high contrast;
  - Chrome and Firefox (Safari cannot be run on this Windows machine; I will say so).
- **Full suites:** all Java tests and Angular tests pass. None are skipped or deleted.

## 9. Questions for you

- **Q1. Scope: what do you want in this round?**
  - **Recommended:** Phase 1 now (moves, index support and resistance, the Stock Outlook column with honest "Not ranked / Not available yet" states). Then Phase 2 (industry upload and the Sector Strength engine), then Phase 3 (Health Score, Stock Picks).
  - Alternatively, all three phases in one go. That is a large build, and the Health Score also needs the FII participant OI, skew and gold series, which we do not load today.
- **Q2. Support and resistance method.**
  - The spec's method (show only levels that held ≥70% in ≥30 past tests) **replaces** today's method: Fibonacci, fractals, round numbers and a strength score, with no hold-rate gate.
  - Shall the old method be retired (its `/sr/*` endpoints then return the new levels), or kept on its own page?
  - **Recommended:** retire it, because two different "support" numbers for one index would confuse users.
- **Q3. MCX and Global tabs.** We have no MCX futures or global index price feed.
  - Show the tabs with "No data source configured yet"?
  - Or hide them until a source is chosen?
- **Q4. Who may grant STOCK_PICKS and SECTOR_ACTION_LABELS?**
  - The spec says only the Super Admin.
  - Your decision of 16 Dec lets Admins grant any permission they hold.
  - **Recommended:** follow the spec for these two (Super Admin only), with every change in the audit log.
- **Q5. Top 5 Qualified Stocks.** The spec's Stock Upload menu has no Top 5. I plan to keep it as a third item under Stock Upload, unchanged. Correct?
- **Q6. The 0–5% band and the month return are rounded before they are compared (3a).** Keep as is? I will not change it unless you say so.
- **Q7. The History, Alerts, Coverage and Download tabs of today's Market Health page.** Home has no sub-tabs. Move them:
  - to the bottom of the Home section, collapsed (recommended);
  - or to a "Market Health details" page under Home?
- **Q8. NSE industry classification file.** Do you have NSE's classification CSV (symbol, ISIN, company, macro sector, sector, industry, basic industry)? Without it, Part C can only show "Not ranked".

## 10. Order of work after approval

1. Write the Part C regression test and run it on the untouched code. Save the golden files.
2. Part B:
   - index registry (V147);
   - registration in the evening loader;
   - skip days without high or low;
   - the support and resistance engine with calibration;
   - the levels API and the picker;
   - tests.
3. Part A:
   - new routes and pages;
   - the moved component on Home;
   - Sector Strength page shell;
   - Data Warehouse page;
   - menu migration (V149);
   - redirects;
   - access tests.
4. Part C:
   - the outlook API;
   - the column, filter and sort;
   - "Unavailable" handling;
   - the disclaimer line;
   - the regression test passes again.
5. Phases 2 and 3 as approved in Q1.
6. Full test suites, browser checks, CHANGELOG.md, commit on `feature/menu-sr-outlook`. No deploy.
