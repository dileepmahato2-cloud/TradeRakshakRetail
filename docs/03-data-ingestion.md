# Market Data Ingestion – Bhavcopy Loader Design

Dec 21, 2026 · @Dileep Mahato

This service downloads NSE end-of-day files every trading day at 8:50 PM IST, stores the equity and F&O bhavcopy in PostgreSQL, and can load any past date range. It feeds Doc, designed in Doc.

## Summary and scope

A Java 17 / Spring Boot service, separate from the web app, downloads five NSE end-of-day files into PostgreSQL (an admin can also upload the delivery file directly, as a fallback). It runs on its own at 8:50 PM IST every weekday and has an admin API to backfill any date range.

| Dataset | What it holds | Used for |
| --- | --- | --- |
| Equity bhavcopy (CM) | OHLC, volume, value and trades for every listed security | Market breadth, 52-week highs and lows, stock screens |
| F&O bhavcopy (FO) | Every future and option contract: OHLC, settle price, open interest | Option analytics, OI studies |
| All-index close | Daily OHLC of all NSE indices, including Nifty 500 and India VIX | Health Score inputs, support and resistance for NSE indices |
| Participant-wise OI | Long and short contracts for Client, DII, FII and Pro | Health Score FII activity factor |
| Security-wise delivery (CM\_DELIVERY) | Previous close, close, traded quantity and value, delivered quantity and delivery % for every stock | Sector Strength (Sector Outlook) |

**In scope:** download, unzip, archive raw files, parse both NSE formats, store, daily schedule with retries, gap fill, backfill, admin API, logging.

**Out of scope (later connectors):** MCX commodities, global indices, gold price, option-chain implied volatility, intraday data. Each will plug into the same pipeline with its own source and parser.

The project lives in a new module, market-data-service, inside Revamp\_TradeRakshak (Java 17, Maven).

## Data sources

All files come from NSE’s public archive host, https://nsearchives.nseindia.com. NSE replaced the old bhavcopy files with the UDiFF format from 8 July 2024, so dates before that use the legacy files ([NSE discontinuation circular](https://nsearchives.nseindia.com/content/circulars/INVG61292.pdf); [new file address confirmed](https://tradingqna.com/t/has-nse-changed-bhavcopy-location/169551)).

| Dataset | Dates | Path on the archive host | Format |
| --- | --- | --- | --- |
| Equity bhavcopy | From 8 Jul 2024 | /content/cm/BhavCopy\_NSE\_CM\_0\_0\_0\_{yyyyMMdd}\_F\_0000.csv.zip | UDiFF CSV in ZIP |
| Equity bhavcopy | Up to 5 Jul 2024 | /content/historical/EQUITIES/{yyyy}/{MMM}/cm{ddMMMyyyy}bhav.csv.zip | Legacy CSV in ZIP |
| F&O bhavcopy | From 8 Jul 2024 | /content/fo/BhavCopy\_NSE\_FO\_0\_0\_0\_{yyyyMMdd}\_F\_0000.csv.zip | UDiFF CSV in ZIP |
| F&O bhavcopy | Up to 5 Jul 2024 | /content/historical/DERIVATIVES/{yyyy}/{MMM}/fo{ddMMMyyyy}bhav.csv.zip | Legacy CSV in ZIP |
| All-index close | All dates | /content/indices/ind\_close\_all\_{ddMMyyyy}.csv | CSV |
| Participant-wise OI | All dates | /content/nsccl/fao\_participant\_oi\_{ddMMyyyy}.csv | CSV with a title line above the header |
| Security-wise delivery | All dates | /products/content/sec\_bhavdata\_full\_{ddMMyyyy}.csv (confirm on the server; admin upload as fallback) | CSV |

The index close file carries open, high, low and close for every NSE index, so it is the price source for support and resistance on all NSE indices. Each evening’s load also registers any index seen for the first time. Backfill it for at least 5 years (10 where NSE has it) so every index has enough history for the support and resistance backtest.

Placeholders: {yyyyMMdd} = 20261218, {ddMMyyyy} = 18122026, {ddMMMyyyy} = 18DEC2026, {MMM} = DEC, {yyyy} = 2026. All paths live in configuration, so a change at NSE needs no code change.

- The cut-over date (8 Jul 2024) is a setting. If the expected format is missing for a date, the loader tries the other format once before giving up.
- Every path above must be checked against live downloads in the first test run. The index-close and participant-OI paths are not covered by the circulars cited.

## Architecture

*Diagram: Both triggers feed one queue, so a date is never loaded twice at once (Ingestion architecture · triggers, queue, pipeline, storage)*

Daily scheduler · 20:50 IST, retries, gap fill\
Admin API · backfill, ingest, delivery upload\
Single worker queue · one date at a time, oldest first\
Downloader · cookies, throttle, · retries\
Unzip + archive · raw file kept · as received\
Parser · UDiFF or legacy, · date check\
Store · replace the day · in one transaction\
NSE archive · nsearchives.nseindia.com\
Raw file store · data/raw/dataset\
PostgreSQL · equity\_bhavcopy, fo\_bhavcopy, · index\_close, participant\_oi, · ingest\_log, backfill\_job\
HTTPS\
rows + ingest\_log

The daily scheduler and the admin API never download anything themselves: they put dates on one worker queue, and every date goes through the same four steps. The NSE archive (dashed) is the only outside system.

## Download mechanism

One HTTP client does every download, so throttling, cookies and retries behave the same for the daily job and for backfill.

1. **Warm-up.** Before the first download of a run, open https://www.nseindia.com once to collect session cookies. Later requests reuse the cookie store.
2. **Headers.** Send a desktop browser User-Agent, Accept: \*/\*, Accept-Language: en-US and Referer: https://www.nseindia.com/. NSE often refuses requests without them.
3. **Throttle.** Wait at least 1.2 seconds between any two requests (a setting). Only one download runs at a time.
4. **Outcomes.**
   - HTTP 200 with a ZIP or CSV body: success.
   - HTTP 404, or HTTP 200 with an HTML page: the file does not exist for that date.
   - HTTP 401 or 403: clear cookies, warm up again, retry.
   - Timeouts and HTTP 5xx: retry up to 3 times, waiting 2, 4 and 8 seconds.
5. **Unzip.** A body starting with the ZIP signature (PK) is unzipped and its first .csv entry used.
6. **Archive.** The file is saved as received under data/raw/{dataset}/{yyyy}/{MM}/, so any day can be re-parsed without downloading again.
7. **Parse and store.** The parser turns the CSV into rows; the store step replaces that date’s rows in one transaction.
8. **Log.** The result (status, rows, URL, file path, message) goes to the ingest\_log table.

**Date check.** If a file’s trade date differs from the requested date, nothing is stored and the run is marked FAILED. This stops a stale or misnamed file from being saved under the wrong day.

**Possible blocking.** NSE is known to refuse some cloud and data-centre IP addresses. If downloads from the server return 403 even after warm-up, run the service from a machine with an Indian broadband connection, or buy the data from a licensed vendor.

## File formats and column mapping

Parsers read columns by header name, not position, and detect the format from the header: a TckrSymb column means UDiFF, otherwise legacy. Blank, “-” and “NA” become NULL; thousands separators are removed. Dates are read in any of yyyy-MM-dd, dd-MMM-yyyy (any case), dd-MM-yyyy and dd/MM/yyyy.

**Equity bhavcopy**

| Database column | UDiFF column | Legacy column |
| --- | --- | --- |
| trade\_date | TradDt | TIMESTAMP |
| symbol | TckrSymb | SYMBOL |
| series | SctySrs | SERIES |
| isin | ISIN | ISIN |
| instrument\_name | FinInstrmNm | (none) |
| open\_price, high\_price, low\_price, close\_price | OpnPric, HghPric, LwPric, ClsPric | OPEN, HIGH, LOW, CLOSE |
| last\_price | LastPric | LAST |
| prev\_close | PrvsClsgPric | PREVCLOSE |
| total\_traded\_qty | TtlTradgVol | TOTTRDQTY |
| total\_traded\_value (rupees) | TtlTrfVal | TOTTRDVAL |
| total\_trades | TtlNbOfTxsExctd | TOTALTRADES |

**F&O bhavcopy**

| Database column | UDiFF column | Legacy column |
| --- | --- | --- |
| trade\_date | TradDt | TIMESTAMP |
| instrument\_type | FinInstrmTp, mapped below | INSTRUMENT |
| symbol | TckrSymb | SYMBOL |
| expiry\_date | XpryDt | EXPIRY\_DT |
| strike\_price | StrkPric (blank = 0) | STRIKE\_PR |
| option\_type | OptnTp (blank = XX) | OPTION\_TYP |
| open, high, low, close | OpnPric, HghPric, LwPric, ClsPric | OPEN, HIGH, LOW, CLOSE |
| settle\_price | SttlmPric | SETTLE\_PR |
| underlying\_price | UndrlygPric | (none) |
| open\_interest, change\_in\_oi | OpnIntrst, ChngInOpnIntrst | OPEN\_INT, CHG\_IN\_OI |
| contracts | (none) | CONTRACTS |
| traded\_volume | TtlTradgVol | (none) |
| traded\_value (rupees) | TtlTrfVal | VAL\_INLAKH × 100,000 |
| total\_trades | TtlNbOfTxsExctd | (none) |
| lot\_size | NewBrdLotQty | (none) |

UDiFF instrument codes map to the legacy names: IDF → FUTIDX, STF → FUTSTK, IDO → OPTIDX, STO → OPTSTK. Any other code is stored as received.

Legacy files count volume in contracts; UDiFF reports TtlTradgVol, whose unit (contracts or shares) must be confirmed on a live file. They are kept in separate columns so the two are never mixed.

**All-index close:** Index Name, Index Date, Open/High/Low/Closing Index Value, Points Change, Change(%), Volume, Turnover (Rs. Cr.), P/E, P/B, Div Yield.

**Participant-wise OI:** the loader skips the title line and starts at the row containing “Client Type”. Columns: Future Index Long/Short, Future Stock Long/Short, Option Index Call/Put Long/Short, Option Stock Call/Put Long/Short, Total Long/Short Contracts; one row each for Client, DII, FII, Pro and TOTAL.

**Security-wise delivery:** SYMBOL, SERIES, DATE1, PREV\_CLOSE, OPEN\_PRICE, HIGH\_PRICE, LOW\_PRICE, LAST\_PRICE, CLOSE\_PRICE, AVG\_PRICE, TTL\_TRD\_QNTY, TURNOVER\_LACS, NO\_OF\_TRADES, DELIV\_QTY, DELIV\_PER. Headers and values carry leading spaces, so every field is trimmed; TURNOVER\_LACS × 100,000 gives rupees; DELIV\_PER “-” (no delivery data, e.g. some series) becomes NULL. The upload screen shows the columns it found and rejects a file missing SYMBOL, SERIES, DATE1, CLOSE\_PRICE or DELIV\_PER.

## Database schema

Six tables, created by a Flyway migration. Loading a date deletes that date’s rows and inserts the new ones in one transaction, so re-running a day never duplicates data. F&O is by far the largest table (every strike of every expiry, every day), so it is partitioned by year.

```sql
CREATE TABLE equity_bhavcopy (
  trade_date         date          NOT NULL,
  symbol             varchar(50)   NOT NULL,
  series             varchar(10)   NOT NULL,
  isin               varchar(12),
  instrument_name    varchar(200),
  open_price         numeric(16,4),
  high_price         numeric(16,4),
  low_price          numeric(16,4),
  close_price        numeric(16,4),
  last_price         numeric(16,4),
  prev_close         numeric(16,4),
  total_traded_qty   bigint,
  total_traded_value numeric(24,2),
  total_trades       bigint,
  source_format      varchar(10)   NOT NULL,          -- UDIFF or LEGACY
  loaded_at          timestamptz   NOT NULL DEFAULT now(),
  PRIMARY KEY (trade_date, symbol, series)
);
CREATE INDEX ix_equity_symbol_date ON equity_bhavcopy (symbol, trade_date);

CREATE TABLE fo_bhavcopy (
  trade_date       date          NOT NULL,
  instrument_type  varchar(10)   NOT NULL,            -- FUTIDX, FUTSTK, OPTIDX, OPTSTK
  symbol           varchar(50)   NOT NULL,
  expiry_date      date          NOT NULL,
  strike_price     numeric(16,4) NOT NULL DEFAULT 0,
  option_type      varchar(2)    NOT NULL,            -- CE, PE, XX for futures
  open_price       numeric(16,4),
  high_price       numeric(16,4),
  low_price        numeric(16,4),
  close_price      numeric(16,4),
  settle_price     numeric(16,4),
  underlying_price numeric(16,4),
  open_interest    bigint,
  change_in_oi     bigint,
  contracts        bigint,                            -- legacy files
  traded_volume    bigint,                            -- UDiFF files
  traded_value     numeric(24,2),
  total_trades     bigint,
  lot_size         integer,
  source_format    varchar(10)   NOT NULL,
  loaded_at        timestamptz   NOT NULL DEFAULT now(),
  PRIMARY KEY (trade_date, instrument_type, symbol, expiry_date, strike_price, option_type)
) PARTITION BY RANGE (trade_date);

DO $$ BEGIN
  FOR y IN 2000..2035 LOOP
    EXECUTE format('CREATE TABLE fo_bhavcopy_%s PARTITION OF fo_bhavcopy FOR VALUES FROM (%L) TO (%L)',
                   y, make_date(y, 1, 1), make_date(y + 1, 1, 1));
  END LOOP;
END $$;
CREATE TABLE fo_bhavcopy_default PARTITION OF fo_bhavcopy DEFAULT;
CREATE INDEX ix_fo_symbol_date   ON fo_bhavcopy (symbol, trade_date);
CREATE INDEX ix_fo_symbol_expiry ON fo_bhavcopy (symbol, expiry_date, trade_date);

CREATE TABLE index_close (
  trade_date date NOT NULL, index_name varchar(100) NOT NULL,
  open_value numeric(16,4), high_value numeric(16,4), low_value numeric(16,4), close_value numeric(16,4),
  points_change numeric(16,4), change_pct numeric(10,4), volume bigint, turnover_cr numeric(20,2),
  pe numeric(10,2), pb numeric(10,2), div_yield numeric(10,2),
  PRIMARY KEY (trade_date, index_name)
);

CREATE TABLE participant_oi (
  trade_date date NOT NULL, client_type varchar(20) NOT NULL,   -- Client, DII, FII, Pro, TOTAL
  fut_idx_long bigint, fut_idx_short bigint, fut_stk_long bigint, fut_stk_short bigint,
  opt_idx_call_long bigint, opt_idx_put_long bigint, opt_idx_call_short bigint, opt_idx_put_short bigint,
  opt_stk_call_long bigint, opt_stk_put_long bigint, opt_stk_call_short bigint, opt_stk_put_short bigint,
  total_long bigint, total_short bigint,
  PRIMARY KEY (trade_date, client_type)
);

CREATE TABLE ingest_log (
  trade_date  date        NOT NULL,
  dataset     varchar(20) NOT NULL,                    -- CM_BHAV, CM_DELIVERY, FO_BHAV, INDEX_CLOSE, PARTICIPANT_OI
  status      varchar(15) NOT NULL,                    -- SUCCESS, NOT_FOUND, NOT_AVAILABLE, FAILED
  rows_loaded integer     NOT NULL DEFAULT 0,
  attempts    integer     NOT NULL DEFAULT 1,
  source_url  text, raw_file text, message text,
  updated_at  timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (trade_date, dataset)
);

CREATE TABLE backfill_job (
  job_id uuid PRIMARY KEY, from_date date NOT NULL, to_date date NOT NULL,
  datasets text NOT NULL, force_reload boolean NOT NULL,
  status varchar(15) NOT NULL,                         -- RUNNING, DONE, CANCELLED, FAILED
  days_total integer NOT NULL, days_done integer NOT NULL DEFAULT 0,
  loaded integer NOT NULL DEFAULT 0, not_available integer NOT NULL DEFAULT 0, failed integer NOT NULL DEFAULT 0,
  processing_date date, created_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz
);
```

Delivery data for Sector Strength:

```sql
CREATE TABLE equity_delivery (
  trade_date     date          NOT NULL,
  symbol         varchar(50)   NOT NULL,
  series         varchar(10)   NOT NULL,
  prev_close     numeric(16,4),
  close_price    numeric(16,4),
  avg_price      numeric(16,4),
  traded_qty     bigint,
  traded_value   numeric(24,2),                  -- TURNOVER_LACS x 100,000
  total_trades   bigint,
  deliv_qty      bigint,
  deliv_pct      numeric(7,2),
  loaded_at      timestamptz   NOT NULL DEFAULT now(),
  PRIMARY KEY (trade_date, symbol, series)
);
CREATE INDEX ix_delivery_symbol_date ON equity_delivery (symbol, trade_date);
```

Sector Strength reads equity\_bhavcopy, equity\_delivery and the app’s stock master (symbol to sector) directly, so no separate price copy is kept. The full history stays in these tables; only sector snapshots older than 400 days are cleaned up.

The Health Score and support and resistance tables in the HLD/LLD read from these tables; they do not download anything themselves.

## Daily job at 8:50 PM IST

A Spring scheduled task fires at 20:50 Asia/Kolkata, Monday to Friday (cron `0 50 20 * * MON-FRI`), and loads today’s five files. Files not yet published are retried every 15 minutes until 23:30.

1. 20:50: skip Saturday and Sunday (a setting allows weekend special sessions).
2. For each dataset, skip it if ingest\_log already shows SUCCESS for today; otherwise download, parse and store it.
3. Any dataset that was not found or failed is retried every 15 minutes.
4. At 23:30, a dataset still not found is marked NOT\_AVAILABLE (usually a trading holiday). A FAILED one stays FAILED and raises an alert.
5. Gap fill: the same run re-checks the last 10 calendar days and loads any weekday whose status is not SUCCESS, up to 5 attempts per day and dataset. This recovers days missed while the server was down.
6. On start-up, if the service starts after 20:50 and today is not loaded, it runs today’s load and the gap fill straight away.
7. The Sector Strength run starts once today’s equity bhavcopy is loaded and today’s delivery file is in (downloaded, or uploaded by an admin), whichever comes last (rankings for the Market Health Checkup → Sector Strength page). Until both are in, the Sector Strength page keeps showing the previous day.

| Status | Meaning | What happens next |
| --- | --- | --- |
| SUCCESS | Loaded | Nothing; later runs skip it |
| NOT\_FOUND | Today’s file is not published yet | Retried every 15 minutes |
| NOT\_AVAILABLE | No file for that date (holiday or past cut-off) | Gap fill rechecks it until 5 attempts |
| FAILED | Download, parse or date check failed | Alert; gap fill retries it |

All loading runs on one worker thread, so the daily job and a backfill never load the same day at the same time. A long backfill processes one date per task, so the daily job slots in between dates instead of waiting for the whole backfill.

## Backfill of historical dates

An admin call starts a backfill job for a date range and a list of datasets. The job walks the range oldest first, one date at a time, through the same download, parse and store steps as the daily job.

1. Validate: from ≤ to, to ≤ yesterday, range at most 9,000 days, datasets known.
2. Create a backfill\_job row with status RUNNING and the number of days.
3. For each date: skip weekends; for each dataset, skip it if already SUCCESS (unless force = true), otherwise load it. The legacy or UDiFF format is picked by date.
4. A missing file for a past weekday is recorded as NOT\_AVAILABLE straight away (a holiday), with no retries.
5. After each date, update days\_done, loaded, not\_available, failed and processing\_date, so progress can be watched.
6. Cancel stops the job after the current date. Restarting the same range later skips everything already loaded, so a stopped job simply resumes.
7. When the range is done, status becomes DONE with finished\_at set.

**How long it takes:** the 1.2-second gap between requests, plus download and parse time for the large F&O file, means roughly 5–10 seconds per trading day for all five files. That is about 30–40 minutes per year of history, or several hours for ten years. Measure it on the first year and adjust the plan. Load one year per job so progress is easy to follow.

**Recommended order:** load the last 2 years first (enough for the Health Score's 45-day window and the support and resistance lookback), check them, then go further back.

**Using it** (PowerShell on Windows; the same works with curl on Linux):

```powershell
$h = @{ 'X-Admin-Token' = $env:MD_ADMIN_TOKEN; 'Content-Type' = 'application/json' }
$body = '{"from":"2025-01-01","to":"2025-12-31","datasets":["CM_BHAV","FO_BHAV","INDEX_CLOSE","PARTICIPANT_OI"],"force":false}'
Invoke-RestMethod -Method Post -Uri http://localhost:8081/api/admin/market-data/backfill -Headers $h -Body $body
# -> { "jobId": "...", "status": "RUNNING", "daysTotal": 365 }

Invoke-RestMethod -Uri http://localhost:8081/api/admin/market-data/backfill/<jobId> -Headers $h
```

## Direct upload of delivery files

Once the service runs on the server, the delivery file is downloaded daily and backfilled like the other files. Upload is the fallback: if NSE blocks the server or a day is missing, an admin uploads the file straight into the database from Data Warehouse → Market Data Upload & Backfill, or through the admin API, one day or many at once. Backfill jobs can also be started, paused and resumed from that page; it calls the same backfill admin API.

1. Accept one or more sec\_bhavdata\_full\_DDMMYYYY.csv files, or one ZIP holding many; at most 300 files or 200 MB per request.
2. For each file, read the header, trim every field, and check the required columns (SYMBOL, SERIES, DATE1, CLOSE\_PRICE, DELIV\_PER).
3. The trade date comes from DATE1 and must equal the date in the file name; otherwise the file is rejected.
4. Parse with the same rules as downloads (blank and “-” become NULL; TURNOVER\_LACS × 100,000 = rupees), then replace that date’s rows in equity\_delivery in one transaction.
5. Keep the original file under data/raw/CM\_DELIVERY/{yyyy}/{MM}/ and write one upload\_log row: who, file, date, rows loaded, lines rejected, result.
6. If the latest uploaded date is today and today’s equity bhavcopy is loaded, start the Sector Strength run. If older dates were uploaded, rebuild sector history from the earliest of them.

Uploading the same date again replaces it, so a corrected file can simply be uploaded on top. Files are processed oldest date first, on the same single worker queue as downloads.

```powershell
$h = @{ 'X-Admin-Token' = $env:MD_ADMIN_TOKEN }
Invoke-RestMethod -Method Post -Uri http://localhost:8081/api/admin/uploads/delivery -Headers $h `
  -Form @{ files = Get-Item .\sec_bhavdata_full_18122026.csv }
# -> [ { "file": "sec_bhavdata_full_18122026.csv", "tradeDate": "2026-12-18", "rowsLoaded": 2950, "rejected": 0, "status": "SUCCESS" } ]
```

The row count in the example is only an illustration of the response shape.

## Admin API, configuration and security

The service listens on port 8081, so it never clashes with the web app on 8080. Every admin call needs the X-Admin-Token header; if no token is configured, the admin API refuses all calls.

| Method and path | Body or query | Does |
| --- | --- | --- |
| POST /api/admin/market-data/ingest | date, datasets, force | Loads one date now and returns the result per dataset |
| POST /api/admin/market-data/backfill | from, to, datasets, force | Starts a backfill job; returns jobId |
| GET /api/admin/market-data/backfill/{jobId} | none | Progress and counts |
| POST /api/admin/market-data/backfill/{jobId}/cancel | none | Stops after the current date |
| GET /api/admin/market-data/status | from, to | ingest\_log rows for the range |
| POST /api/admin/uploads/delivery | one or more CSV files, or a ZIP | Loads NSE delivery files straight into equity\_delivery; returns a result per file |

```yaml
server:
  port: 8081
spring:
  datasource:
    url: ${MD_DB_URL:jdbc:postgresql://localhost:5432/traderakshak}
    username: ${MD_DB_USER:traderakshak}
    password: ${MD_DB_PASSWORD:}
    hikari:
      data-source-properties:
        reWriteBatchedInserts: true
nse:
  archive-base-url: https://nsearchives.nseindia.com
  home-url: https://www.nseindia.com/
  min-request-gap-ms: 1200
  max-retries: 3
  udiff-from: 2024-07-08
  storage-dir: ./data/raw
ingest:
  daily-cron: "0 50 20 * * MON-FRI"
  zone: Asia/Kolkata
  retry-every-minutes: 15
  cutoff: "23:30"
  gap-fill-days: 10
  max-attempts: 5
  include-weekends: false
  datasets: [CM_BHAV, CM_DELIVERY, FO_BHAV, INDEX_CLOSE, PARTICIPANT_OI]
  admin-token: ${MD_ADMIN_TOKEN:}
```

- Database password and admin token come from environment variables, never from the code repository.
- Use a dedicated database user that owns only these tables; the web app gets a read-only user.
- Keep port 8081 closed to the internet; call the admin API from the server itself or over a VPN.

## Deployment, monitoring and storage

The 8:50 PM job only runs while the service is running, so it must live on a machine that is always on, such as the server that hosts the web app.

| Topic | Plan |
| --- | --- |
| Package | One executable JAR built with Maven (Java 17) |
| Run on Linux | systemd service with restart on failure, starting at boot |
| Run on Windows | Windows service (for example via WinSW or NSSM), or a Task Scheduler task “at startup” that launches the JAR |
| Server clock | Any time zone; the cron uses Asia/Kolkata explicitly |
| Database | PostgreSQL 14 or later; Flyway creates and upgrades the tables on start-up |
| Raw files | data/raw on local disk; copy to S3 or another backup weekly |
| Logs | One line per dataset and date: status, rows, seconds taken, URL |
| Alerts | Email or Telegram when a dataset is FAILED, or when today’s equity or F&O file is still missing at 23:30 on a weekday |
| Health check | GET /actuator/health shows the database connection and the time of the last SUCCESS |

**Storage:** equity rows are small; the F&O table grows fastest because every option strike and expiry is a row every day. Check the database size after the first month of backfill and plan disk from that. Yearly partitions let old years be moved or dropped without touching recent data.

**Housekeeping:** run VACUUM ANALYZE after each large backfill; keep raw files for at least 1 year.

## Testing, acceptance criteria and open questions

The loader is done when these checks pass on the target server.

- [ ] A manual ingest of the latest trading day loads all five datasets with SUCCESS and non-zero rows.
- [ ] One UDiFF date (after 8 Jul 2024) and one legacy date (before 5 Jul 2024) load for both equity and F&O, and their row counts match the number of data lines in the files.
- [ ] Re-running the same date with force = true leaves the same row count (no duplicates).
- [ ] A weekday holiday is recorded as NOT\_AVAILABLE, not FAILED.
- [ ] With the service stopped over 20:50 and started at 21:30, today’s files load within minutes of start-up.
- [ ] A file whose trade date differs from the requested date is rejected and logged as FAILED.
- [ ] A one-year backfill finishes, can be cancelled and resumed, and reports correct counts.
- [ ] The daily job runs at 20:50 IST for 10 consecutive trading days without manual help.
- [ ] Admin calls without the right token get 401 or 403.

**Tests to write:** parser tests with sample files in both formats (including blank strikes, “-” values and the participant-OI title line); a URL-builder test for each placeholder; an integration test against a local PostgreSQL with a fake NSE server that serves 200, 404, 403 and HTML responses.

**Production readiness:** the loader is built and tested function by function, and no function counts as complete until it passes the checks above on staging with real NSE data. Release gates: unit and integration tests green in the build pipeline, at least 80% coverage on parsers and URL building, a clean 10-trading-day staging run compared row by row with production, alerts tested, backups and restore verified, and one-command rollback ready. The full production standards are in the requirements doc.

**Open questions**

- Unit of UDiFF TtlTradgVol in the F&O file: contracts or shares? Check on a live file.
- Does the server’s IP address download from NSE without being blocked? Test before go-live.
- How far back should the backfill go: 2 years, 5 years, or from 2016?
- Will NSE data be shown to users, and does that need a data licence? This needs compliance review.
- Alert channel: email, Telegram or both?
- After deployment, confirm on the server that the delivery file downloads, then backfill at least 250 trading days of it before the first Sector Strength ranking.
