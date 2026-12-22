# Changelog

## 11.5 — Market Health Checkup, Sector Strength, Stock Picks (branch feature/menu-sr-outlook, 2026-12-22)

Not deployed. Migrations V145_1 and V147–V150, each with a rollback file in `db/rollback/postgresql`.

### Menus (Part A)
- **Home** now opens with a **Market Health Checkup** section: the six-factor Health Score, support and resistance
  for every NSE index, a Sector Strength teaser, then the market breadth blocks moved from the old Market Health
  page (one section, no tabs; History, Alerts, Coverage and Download folded at the bottom). The old points score and
  its sector card are no longer shown there; the Health Score and the Sector Strength teaser replace them.
- **Sector Strength** is a top-level menu at `/sector-strength`; the phone bar shows it as "Sectors".
- **Stock Upload → Eligible Stock** has two tabs: *Eligible Stock 0-5%* (`/stock-upload/eligible`) and *Stock Picks*
  (`/stock-upload/eligible/picks`, only with the Stock Picks permission, which only the Super Admin grants).
- **Data Warehouse → Market Data Upload & Backfill** (`/data-warehouse/market-data`, administrators).
- Old addresses redirect: `/market-breadth*`, `/market-health*` → Home or Sector Strength; `/stock-tracker/*` →
  `/stock-upload/*`; `/stock-upload/picks`, `/stock-upload/market-data` → their new places.

### Support and resistance (Part B)
- Every NSE index in the stored index closes is registered automatically (157 locally); bond and rate indices are
  hidden; an administrator can hide or show one, with a reason, recorded in the audit log.
- Days with no high or low are skipped. Under 60 days: no levels. 60–249 days: hold rates pooled across all NSE
  indices. Only levels that held at least 70% of at least 30 tests are shown (the database refuses anything else).
- Searchable index picker grouped by category, Nifty 50 first. MCX and Global: "No data source configured yet".

### Stock Outlook column (Part C)
- New column on Eligible Stock 0-5%: "{Stage} · #{rank} of {total}" with the NSE Industry underneath and the run date
  in the header; "Not ranked" with the reason; "stock not counted" for thinly traded stocks; "Unavailable" when the
  lookup fails. Sortable, filterable by stage and "Ahead of market". Action labels only for Admins and logins granted
  them. The list itself, its conditions and its order are unchanged (EligibleListRegressionIT, three past sessions).

### Data and jobs
- NSE delivery file, participant open interest, F&O bhavcopy (Nifty skew only) and index closes: daily job after the
  close (20:50–23:30 IST, retried every 15 minutes) and a resumable, stoppable backfill of up to 10 years, one file
  every 1.2 s. A refused download (HTTP 403) is reported, never worked around.
- Uploads by hand: delivery files and the NSE industry classification (needed for Sector Strength).
- Institute logins read all of this on their 30-day delayed view; the Sector Strength track record is withheld there.

### Fixes
- **A brand-new database could not start the app**: V146 altered `dhan_backfill_batches`, which only a startup guard
  created after Flyway. V145_1 creates it first (and does nothing on existing databases). This affected any fresh
  install, including a new test server.
- The name of an outside app was removed from screens, code comments and a feature name (V150).

### Load (measured at 2 GB / 2 vCPU sizing, docs/test-server/LOAD-TEST-RESULTS.md)
- Market breadth on Home is computed once a minute per data cut-off and shared (was 2.7 s on every Home view).
- Live-price streams are capped at 90% of the server's connections; over the cap the stream is refused with
  503 and pages keep working (before: at 3,000 people 99.9% of requests were refused). The browser backs off
  3 s to 60 s between tries.
- Result: 2,500 people at once pass; 3,000 work with 300 of them on pages without live prices.
- Test-server guide: docs/test-server/TEST-SERVER-GUIDE.md.

### Not finished / needs data
- Sector Strength, Stock Outlook ranks and Stock Picks need the NSE industry classification file (not stored).
- The Health Score needs ~300 days of index closes, participant OI, F&O bhavcopies and delivery files; levels need
  60+ days of index closes. Load them from Market Data Upload & Backfill.
