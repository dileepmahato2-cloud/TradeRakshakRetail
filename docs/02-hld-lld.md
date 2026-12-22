# Market Health Checkup – HLD and LLD

Dec 21, 2026 · @Dileep Mahato

This design implements the requirements in Doc. Part 1 is the high-level design (HLD); part 2 is the low-level design (LLD).

## HLD: Summary and design goals

All three features (Health Score, support and resistance, Sector Strength) are batch-computed and read-heavy. Offline jobs compute the Health Score once per NSE trading day and support and resistance levels once per instrument per close; the page only reads cached JSON. All compute stays offline and the online path is a thin, cache-first read API.

**Design goals**

- Reproducible: every published number can be recomputed from stored inputs plus a methodology or calibration version.
- Health Score published by 21:00 IST on at least 95% of trading days; each instrument’s levels within its window.
- Read API p95 under 200 ms; it keeps serving the last published values if a job fails.
- Copy, zone ranges, colours, instrument lists and disclaimers are server-driven, so they change without a release.
- No level reaches the page unless its measured hold rate is at least 70% from at least 30 tests.

**Technology assumptions** (placeholders until your stack is confirmed)

| Layer | Choice | Why |
| --- | --- | --- |
| Batch compute | Python 3.12, pandas, numpy, scipy | Rolling statistics, ATR and swing detection are short to write |
| Orchestration | Airflow, or Kubernetes CronJobs | Retries, per-exchange schedules, run history |
| Read API | FastAPI or your existing API service | Same models as the batch |
| Database | PostgreSQL 16 | Relational, strong constraints |
| Cache | Redis plus CDN edge cache | Everyone reads the same few responses |
| Raw file store | S3-compatible object storage | Original source files for audit and replays |
| Client | TradeRakshak responsive web app, Market Health tab | Reuses the existing card, gauge, ladder and stat-card components |

The Health Score replaces the old points-based score. Its job reads Nifty 500 breadth inputs from the daily stock data Market Health already loads, and starts after that load finishes.

## HLD: Architecture

*Diagram: All compute runs offline; users only touch the cached read API (Architecture · offline pipeline, storage, online read path)*

Market data sources · NSE, MCX and global prices; FII OI, India VIX, options; gold\
Offline pipeline\
Scheduler · 19:30 IST start · retries 15 min\
Connectors · fetch, validate · archive files\
Score engine · 6 factors · 0–100 score\
Levels engine · S/R candidates · 70% gate\
Publisher · marks published · purges cache\
Object storage · raw source files\
PostgreSQL · inputs, factors, scores, markers\
Redis + CDN · cached responses\
Home · Market Health · TradeRakshak web\
Read API · 4 GET endpoints\
purge\
cache first\
JSON

The pipeline runs inside the shaded box: the score engine once per NSE trading day, the levels engine once per instrument after its own close. The app depends only on the read API, which serves from Redis and the CDN and falls back to the Postgres read replica.

## HLD: Components and responsibilities

Nine components, split into an offline pipeline and an online read path. Only the publisher changes what users see.

| Component | Path | Responsibility | Writes |
| --- | --- | --- | --- |
| Scheduler | Offline | One schedule per exchange calendar (NSE, MCX, US and other global); retries every 15 min until each cut-off | Run records |
| Source connectors | Offline | FII OI, VIX, option chain, gold, and daily OHLC for every instrument; validate and archive each file | Object store, hs\_raw\_inputs, price\_daily |
| Score engine | Offline | Six factors, 45-day statistics, z-scores, 0–100 scores, Health Score, zone, trajectory, markers | hs\_factor\_daily, hs\_daily, hs\_markers |
| Levels engine | Offline | Candidate levels, test detection, bucket lookup, 70% gate, nearest two per side | sr\_levels |
| Calibration job | Offline, monthly | Walk-forward replay of every instrument; hold rates per bucket | sr\_calibration |
| Publisher | Offline | Marks results published, clears Redis and CDN keys | Cache |
| Read API | Online | Health Score and levels endpoints, cache-first, read-only DB user | Redis on miss |
| Market Health page | Online | Health Score blocks and the Support & resistance card | Browser cache |
| Sector engine | Offline | Five sector signals, ranks, next-week and next-month scores, stage, daily snapshot, grading after 5 and 20 sessions, track record | sector\_signal\_daily, sector\_outlook\_snapshot, sector\_track\_record |
| Upload service | Online, Admin | Takes delivery files, the NSE industry classification and stock picks; validates, stores, logs, and starts the Sector Strength run when needed | equity\_delivery, industry\_classification, stock\_pick, upload\_log |
| Access control | Online | Roles (Super Admin, Admin, user) and grants (SECTOR\_ACTION\_LABELS, STOCK\_PICKS); checked on every API call; grants by Super Admin only, all logged | user\_permission, permission\_audit |

An internal admin tool lets the data team rerun a date or instrument, mark a score provisional, trigger a backfill, and switch the active calibration version.

## HLD: Daily run flow

Every run is idempotent per trade date (and per instrument for levels): a rerun overwrites only that date’s rows in one transaction.

**Health Score run** (NSE trading days)

1. 19:30 IST: the scheduler checks the NSE calendar and waits for the Market Health stock-data load to finish.
2. Connectors fetch FII OI, VIX, option chain and gold, validate them and write hs\_raw\_inputs.
3. The score engine loads the last 300 trading days (EMA90 needs about three times its span to settle) and writes six factor rows.
4. It computes the Health Score, zone, trajectory and markers.
5. Gates: score in 0–100, exactly six factor rows, no |z| above 5 without an alert.
6. The publisher sets published\_at and clears cache keys.
7. Inputs still missing at 23:00 IST give a provisional score from at least 5 factors, replaced when data arrives.

**Levels run** (per instrument, after its own close)

1. The connector loads the day’s OHLC into price\_daily; MCX futures are back-adjusted when the contract rolls.
2. The levels engine builds candidates from the last 250 bars, attaches each candidate’s bucket and looks up its hold rate in the active sr\_calibration version.
3. It keeps levels with hold rate ≥ 70% and ≥ 30 tests, merges any within 0.5 × ATR, and keeps the two nearest per side.
4. The publisher writes sr\_levels and clears that instrument’s cache key.

**Index registration** (each NSE evening, after the index close file loads and before the levels run)

1. Read every row of that day’s ind\_close\_all file.
2. For an index name not yet in instruments, insert it: code = the name in upper case with spaces as underscores, grp NSE, asset\_class NSE\_INDEX, category from a small name-to-category map (unknown names default to THEMATIC and are listed for an admin to check), tick 0.05, currency INR, auto\_registered true, first\_seen = that date.
3. Write price\_daily for every index with open, high, low and close. Skip a row with no high or low and log it.
4. The levels run then covers every visible NSE index. An index with fewer than 60 bars gets no levels; from 60 to 249 bars it uses the bars it has; calib.lookup falls back to the NSE\_INDEX pool until its own bucket has 30 tests.
5. The monthly calibration replays every index in parallel; an index that dropped out of the file keeps its history but gets no new levels.

**Sector Strength run** (NSE trading days, right after the 20:50 data load)

1. Starts when the day’s equity bhavcopy is loaded and the day’s delivery file is in (downloaded, or uploaded by an admin), whichever happens last.
2. Loads the last 320 trading days of prices and delivery for EQ, BE and BZ stocks, plus the active NSE industry classification.
3. Computes the five signals, ranks, both scores and the stage for every sector with at least 5 liquid stocks.
4. Writes the day’s rows and a snapshot, grades the snapshots from 5 and 20 sessions ago, and refreshes the track record.
5. Saves the stage, rank and outlook date on any new stock picks; saved values are never changed.
6. The publisher clears the sector cache keys. An admin Recalculate runs steps 2–6 again for the latest date.

**Calibration run** (first weekend of each month): walk-forward replay of every instrument, new sr\_calibration version, levels rebuilt with it before the switch.

Reads never wait on a job: until the publisher finishes, the API serves the previous published values.

## HLD: Deployment and cross-cutting concerns

The jobs and the API deploy separately, so a failed job cannot take the page down.

| Concern | Design |
| --- | --- |
| Deployment | Jobs as container images run by the scheduler; API as 2+ stateless pods behind a load balancer; Postgres primary plus one read replica for the API |
| Scalability | Every NSE index in the daily index file (well over 100), plus about 12 MCX and global instruments, and one score a day; the calibration replay is the heaviest job and runs instruments in parallel on weekends |
| Availability | API target 99.9%. Redis down: read the replica. Both down: the page shows its cached copy with an “as of” date |
| Data integrity | Raw files kept 7 years; every row carries a methodology or calibration version; reruns are transactional |
| Security | Read-only public API for logged-in users; only jobs hold write and vendor credentials, in a secrets manager; 60 requests/min per user; serve the app over HTTPS on a domain (it now runs over plain HTTP at an IP address on port 8080) |
| Observability | Metrics: job duration, publish time, input freshness, API latency, cache hit ratio, share of instruments with no qualifying level. Alerts: failed or late jobs, missing files, outliers |
| Disclaimers | The “not a buy or sell call” and market-risk lines are served from the meta endpoint with every response the page renders, so they cannot be left off |

## LLD: Module structure and interfaces

One repository, two deployables (jobs and API) sharing a domain package. Calculation code has no I/O, so it is unit-tested with plain arrays.

```text
market_health/
  domain/      models.py (RawInputs, FactorScore, ScoreDay, Marker, Instrument, Level), config.py
  score/       factors.py, normalise.py, aggregate.py, markers.py      # pure functions
  levels/      atr.py, swings.py, pivots.py, tests.py, calibrate.py, select.py   # pure functions
  sources/     base.py, nse_participant_oi.py, nse_vix.py, nse_option_chain.py,
               nse_index_ohlc.py, mcx_futures.py, global_index_ohlc.py, gold_price.py
  repo/        inputs_repo.py, score_repo.py, levels_repo.py, runs_repo.py
  jobs/        run_score.py, run_levels.py, run_calibration.py, backfill.py
  api/         main.py, routes_score.py, routes_levels.py, schemas.py, cache.py
  tests/
```

```python
class SourceConnector(Protocol):
    name: str
    def fetch(self, trade_date: date) -> bytes: ...           # raises SourceNotReady
    def parse(self, raw: bytes, trade_date: date) -> dict: ...
    def validate(self, values: dict) -> None: ...             # raises SourceInvalid

def compute_raw_factors(history: pd.DataFrame, cfg) -> pd.DataFrame: ...
def score_factors(raw: pd.DataFrame, cfg) -> tuple: ...
def aggregate(scores: pd.Series, prior_days: list, cfg) -> ScoreDay: ...
def detect_markers(series: pd.DataFrame, cfg) -> list: ...

def candidate_levels(bars: pd.DataFrame, cfg) -> list: ...      # swings, pivots, prior extremes
def find_tests(bars: pd.DataFrame, level, cfg) -> list: ...     # each test with outcome
def calibrate(instrument, bars: pd.DataFrame, cfg) -> pd.DataFrame: ...
def select_levels(cands: list, calib: pd.DataFrame, close: float, atr: float, cfg) -> list: ...
```

## LLD: Database schema

All tables live in a market\_health schema. Values are stored at full precision; rounding happens only in API responses.

```sql
CREATE SCHEMA market_health;
SET search_path = market_health;

CREATE TABLE trading_calendar (
  exchange text NOT NULL,            -- NSE, MCX, NYSE, ...
  trade_date date NOT NULL,
  is_trading boolean NOT NULL,
  PRIMARY KEY (exchange, trade_date)
);

CREATE TABLE hs_raw_inputs (
  trade_date date PRIMARY KEY,
  fii_idx_fut_long bigint, fii_idx_fut_short bigint,
  india_vix double precision, skew double precision,
  nifty500_close double precision,
  advances integer, declines integer, adv_volume bigint, dec_volume bigint,
  pct_near_52w_high double precision, pct_near_52w_low double precision,
  gold_price double precision,
  source_files jsonb NOT NULL DEFAULT '{}',
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE hs_factor_daily (
  trade_date date NOT NULL,
  factor_code text NOT NULL,         -- FII, VIX, SKEW, VOL_SKEW, MOMENTUM, BREADTH, PRICE_STRENGTH, GOLD
  methodology_version text NOT NULL,
  raw_value double precision, mean_45 double precision, sd_45 double precision,
  z double precision, score double precision CHECK (score BETWEEN 0 AND 100),
  PRIMARY KEY (trade_date, factor_code, methodology_version)
);

CREATE TABLE hs_daily (
  trade_date date NOT NULL,
  methodology_version text NOT NULL,
  score double precision NOT NULL CHECK (score BETWEEN 0 AND 100),
  zone text NOT NULL, came_from_zone text, trajectory_key text NOT NULL,
  nifty500_close double precision NOT NULL,
  factors_used smallint NOT NULL DEFAULT 6,
  is_provisional boolean NOT NULL DEFAULT false,
  run_id uuid NOT NULL, computed_at timestamptz NOT NULL, published_at timestamptz,
  PRIMARY KEY (trade_date, methodology_version)
);

CREATE TABLE hs_markers (
  methodology_version text NOT NULL,
  marker_type text NOT NULL CHECK (marker_type IN ('TOP','BOTTOM')),
  episode_start date NOT NULL, episode_end date, marker_date date NOT NULL,
  score double precision NOT NULL, nifty500_close double precision NOT NULL,
  PRIMARY KEY (methodology_version, episode_start, marker_type)
);

CREATE TABLE instruments (
  code text PRIMARY KEY,             -- NIFTY50, BANKNIFTY, MCX_GOLD, SPX, ...
  display_name text NOT NULL,
  grp text NOT NULL CHECK (grp IN ('NSE','MCX','GLOBAL')),
  category text,                     -- NSE only: BROAD, SECTORAL, THEMATIC, STRATEGY
  auto_registered boolean NOT NULL DEFAULT false,   -- added from the NSE index close file
  hidden boolean NOT NULL DEFAULT false,            -- admin can hide from the picker; history kept
  first_seen date,
  asset_class text NOT NULL,         -- calibration pooling: NSE_INDEX, MCX, GLOBAL_INDEX
  exchange text NOT NULL, currency text NOT NULL,
  tick_size double precision NOT NULL, active boolean NOT NULL DEFAULT true
);

CREATE TABLE price_daily (
  instrument text NOT NULL REFERENCES instruments(code),
  trade_date date NOT NULL,
  open double precision, high double precision, low double precision, close double precision,
  volume double precision, roll_adjusted boolean NOT NULL DEFAULT false,
  PRIMARY KEY (instrument, trade_date)
);

CREATE TABLE sr_calibration (
  version text NOT NULL,
  scope text NOT NULL,               -- instrument code or asset class
  bucket text NOT NULL,              -- kind|touches|age|distance, e.g. SWING|3|21-60|1-2
  side text NOT NULL CHECK (side IN ('SUPPORT','RESISTANCE')),
  tests integer NOT NULL, holds integer NOT NULL,
  hold_rate double precision GENERATED ALWAYS AS (holds::double precision / NULLIF(tests, 0)) STORED,
  PRIMARY KEY (version, scope, bucket, side)
);

CREATE TABLE sr_levels (
  instrument text NOT NULL REFERENCES instruments(code),
  trade_date date NOT NULL,
  side text NOT NULL, rank smallint NOT NULL,   -- 1 = nearest
  price double precision NOT NULL, kind text NOT NULL, touches smallint,
  hold_rate double precision NOT NULL CHECK (hold_rate >= 0.70),
  tests integer NOT NULL CHECK (tests >= 30),
  calibration_version text NOT NULL, published_at timestamptz,
  PRIMARY KEY (instrument, trade_date, side, rank)
);

CREATE TABLE job_runs (
  run_id uuid PRIMARY KEY, job text NOT NULL, scope text NOT NULL,
  trade_date date NOT NULL, state text NOT NULL, attempt smallint NOT NULL DEFAULT 1,
  missing text[] NOT NULL DEFAULT '{}', error text,
  started_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz
);
```

Sector Strength tables, in the same schema:

```sql
CREATE TABLE industry_classification (
  symbol text NOT NULL, effective_from date NOT NULL,
  isin text, company_name text,
  macro_sector text, sector text, industry text, basic_industry text,
  uploaded_by text NOT NULL, uploaded_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (symbol, effective_from)
);

CREATE TABLE sector_signal_daily (
  trade_date date NOT NULL, sector text NOT NULL,
  liquid_stocks smallint NOT NULL,
  ret_1m_vs_mkt double precision, ret_3m_vs_mkt double precision,
  strength double precision, momentum double precision,
  breadth_pct double precision, breadth_chg double precision,
  volume_ratio double precision, delivery_chg double precision,
  rank_strength double precision, rank_momentum double precision, rank_breadth double precision,
  rank_breadth_chg double precision, rank_volume double precision, rank_delivery double precision,
  score_week double precision NOT NULL, score_month double precision NOT NULL,
  rank_week smallint NOT NULL, rank_month smallint NOT NULL,
  stage text NOT NULL CHECK (stage IN ('LEADING','WEAKENING','EMERGING','LAGGING')),
  PRIMARY KEY (trade_date, sector)
);

CREATE TABLE sector_outlook_snapshot (
  trade_date date NOT NULL, sector text NOT NULL,
  stage text NOT NULL, rank_week smallint NOT NULL, rank_month smallint NOT NULL,
  fwd_5d_vs_mkt double precision,      -- filled 5 sessions later
  fwd_20d_vs_mkt double precision,     -- filled 20 sessions later
  published_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (trade_date, sector)
);

CREATE TABLE sector_track_record (
  as_of_date date NOT NULL, horizon smallint NOT NULL CHECK (horizon IN (5, 20)),
  source text NOT NULL CHECK (source IN ('BACKTEST','LIVE')),
  top3_hit_rate double precision, chance_rate double precision,
  top3_avg_vs_mkt double precision, bottom3_avg_vs_mkt double precision,
  emerging_hit_rate double precision, days_tested integer NOT NULL,
  PRIMARY KEY (as_of_date, horizon, source)
);

CREATE TABLE stock_pick (
  pick_id bigserial PRIMARY KEY,
  symbol text NOT NULL, run_date date NOT NULL, strategy text NOT NULL DEFAULT 'RSI_45',
  market_cap text, volume_prediction text,                         -- uploaded, optional
  entry_price numeric(16,4) NOT NULL,                               -- close on run_date
  run_volume bigint, run_delivery_pct numeric(7,2), volume_ratio numeric(8,2),
  rsi14 numeric(6,2), sma60 numeric(16,4),                          -- computed on run_date
  sector text, stage text, rank_week smallint, outlook_date date,   -- session before run_date, never updated
  horizon_days smallint NOT NULL DEFAULT 22,
  status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
  exit_date date, exit_price numeric(16,4),                         -- set automatically on the 22nd trading day
  uploaded_by bigint NOT NULL, upload_id bigint,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (symbol, run_date, strategy)
);

CREATE TABLE user_permission (
  user_id bigint NOT NULL,
  permission text NOT NULL CHECK (permission IN ('SECTOR_ACTION_LABELS','STOCK_PICKS')),
  granted_by bigint NOT NULL, granted_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, permission)
);

CREATE TABLE permission_audit (
  audit_id bigserial PRIMARY KEY, user_id bigint NOT NULL, permission text NOT NULL,
  action text NOT NULL CHECK (action IN ('GRANT','REVOKE')),
  done_by bigint NOT NULL, done_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE upload_log (
  upload_id bigserial PRIMARY KEY,
  upload_type text NOT NULL CHECK (upload_type IN ('DELIVERY','INDUSTRY_CLASSIFICATION','STOCK_PICKS')),
  file_name text NOT NULL, trade_date date, uploaded_by bigint NOT NULL,
  rows_loaded integer NOT NULL DEFAULT 0, rows_rejected integer NOT NULL DEFAULT 0,
  status text NOT NULL, message text, uploaded_at timestamptz NOT NULL DEFAULT now()
);
```

The CHECK constraints on sr\_levels make the 70% and 30-test gate impossible to bypass, even by a bug in the job.

## LLD: Health Score engine

Two pure functions over a date-indexed frame of NSE trading days only, so every window counts trading days.

```python
import numpy as np, pandas as pd
from scipy.stats import norm

SIGN = {"FII": +1, "VIX": -1, "SKEW": -1, "MOMENTUM": +1,
        "BREADTH": -1, "PRICE_STRENGTH": +1, "GOLD": -1}
FACTORS = ["FII", "VOL_SKEW", "MOMENTUM", "BREADTH", "PRICE_STRENGTH", "GOLD"]

def compute_raw_factors(df, cfg):
    out = pd.DataFrame(index=df.index)
    out["FII"] = 100 * df.fii_idx_fut_long / (df.fii_idx_fut_long + df.fii_idx_fut_short)
    out["VIX"] = df.india_vix
    out["SKEW"] = df.skew
    fast = df.nifty500_close.ewm(span=cfg.ema_fast, adjust=False).mean()   # 30
    slow = df.nifty500_close.ewm(span=cfg.ema_slow, adjust=False).mean()   # 90
    out["MOMENTUM"] = 100 * (fast - slow) / slow
    ad = df.advances / df.declines.clip(lower=1)
    av = df.adv_volume / df.dec_volume.clip(lower=1)
    out["BREADTH"] = np.log((ad / av).clip(0.1, 10))
    out["PRICE_STRENGTH"] = df.pct_near_52w_high - df.pct_near_52w_low
    n = cfg.gold_lookback                                                   # 10
    out["GOLD"] = 100 * (df.gold_price.pct_change(n) - df.nifty500_close.pct_change(n))
    return out

def score_factors(raw, cfg):
    w = cfg.window                                                          # 45
    mean = raw.rolling(w, min_periods=w).mean()
    sd = raw.rolling(w, min_periods=w).std(ddof=0)
    z = ((raw - mean) / sd).clip(-cfg.z_clip, cfg.z_clip).mask(sd == 0, 0.0)
    score = pd.DataFrame(100 * norm.cdf(z.mul(pd.Series(SIGN), axis=1)),
                         index=raw.index, columns=raw.columns)
    score["VOL_SKEW"] = score[["VIX", "SKEW"]].mean(axis=1)
    return mean, sd, z, score

def health_score(score_row, cfg):
    vals = score_row[FACTORS].dropna()
    if len(vals) < cfg.min_factors:                                         # 5
        raise NotEnoughFactors(sorted(set(FACTORS) - set(vals.index)))
    return float(vals.mean()), len(vals)
```

- The 45-day window includes today; SD is the population SD (ddof = 0). Both are fixed by the methodology version.
- A factor still warming up is NaN and drops out; below 5 factors nothing is published.
- The 57.86 worked example in the requirements is the golden test.

## LLD: Zone, trajectory and marker algorithms

Zones are decided on the value rounded to 1 decimal, so the zone always agrees with the number on screen (70.04 shows as 70.0 and is Greed).

```python
def zone_of(v):
    v = round(v, 1)
    if v < 30:  return "EXTREME_FEAR"
    if v < 50:  return "FEAR"
    if v <= 70: return "GREED"
    return "EXTREME_GREED"

def came_from(zone, history):          # published days, newest first, excluding today
    for day in history:
        if day.zone != zone:
            return day.zone
    return None

def trajectory(zone, prev):
    if zone in ("EXTREME_FEAR", "EXTREME_GREED"): return zone
    if zone == "FEAR":
        if prev == "EXTREME_FEAR": return "FEAR_EASING"
        if prev in ("GREED", "EXTREME_GREED"): return "FEAR_RISING"
    if zone == "GREED":
        if prev == "EXTREME_GREED": return "GREED_EASING"
        if prev in ("FEAR", "EXTREME_FEAR"): return "GREED_RISING"
    return zone

def detect_markers(s, cfg):            # s: trade_date, score, nifty500_close; ascending
    out, z = [], s.score.round(1)
    for kind, hit, pick in (("TOP", z > 70, "idxmax"), ("BOTTOM", z < 30, "idxmin")):
        for a, b in merge_runs(true_runs(hit), max_gap=cfg.marker_merge_gap):   # 5
            i = getattr(z.iloc[a:b + 1][hit.iloc[a:b + 1]], pick)()
            out.append(Marker(kind, s.trade_date[i], s.trade_date.iloc[a],
                              None if b == len(s) - 1 else s.trade_date.iloc[b],
                              s.score[i], s.nifty500_close[i]))
    return out
```

The change line is today’s score minus the previous published trading day’s score. The This week rows use the same rule, each day against the trading day before it.

## LLD: Support and resistance engine

The engine has three parts: candidate levels from data up to the latest close, a walk-forward calibration that measures how often each kind of level held, and a selector that shows only levels at or above 70% from at least 30 tests. Every distance is in ATR, so one rule set fits indices, metals and energy.

```python
def atr(bars, n=14):                                   # Wilder ATR
    prev = bars.close.shift(1)
    tr = pd.concat([bars.high - bars.low, (bars.high - prev).abs(),
                    (bars.low - prev).abs()], axis=1).max(axis=1)
    return tr.ewm(alpha=1 / n, adjust=False).mean()

def candidate_levels(bars, cfg):
    # bars: history up to and including the latest close
    a, close = atr(bars).iloc[-1], bars.close.iloc[-1]
    k = cfg.swing_k                                     # 5
    win = bars.iloc[-cfg.lookback:]                     # 250 bars
    hi = win.high[win.high == win.high.rolling(2 * k + 1, center=True).max()]
    lo = win.low[win.low == win.low.rolling(2 * k + 1, center=True).min()]
    swings = pd.concat([hi, lo])
    swings = swings[swings.index <= win.index[-1 - k]]  # confirmed only: k bars after the swing
    cands = cluster(swings, tol=cfg.cluster_atr * a, kind="SWING")   # 0.5 ATR; touches = size
    h, l, c = bars.high.iloc[-1], bars.low.iloc[-1], close
    p = (h + l + c) / 3
    cands += [Level("PIVOT", x) for x in (p, 2 * p - l, 2 * p - h, p + (h - l), p - (h - l))]
    cands += prior_period_extremes(bars, ("W", "M"))  # last full week and month high/low
    for lv in cands:
        lv.side = "SUPPORT" if lv.price < close else "RESISTANCE"
        lv.bucket = bucket(lv, close, a)                # kind|touches|age|distance
    return cands, a, close

def first_test(bars, lv, a, start, cfg):
    # first test of lv after bar `start`, and its outcome; None if no test in cfg.test_window
    band = cfg.touch_atr * a                            # 0.25 ATR
    sgn = 1 if lv.side == "SUPPORT" else -1
    end = min(len(bars), start + cfg.test_window)       # 20 sessions
    for t in range(start, end):
        before = sgn * (bars.close.iloc[t - 1] - lv.price) > band
        touch = (bars.low.iloc[t] <= lv.price + band) if sgn == 1 else (bars.high.iloc[t] >= lv.price - band)
        if before and touch:
            for u in range(t, min(len(bars), t + cfg.horizon)):   # 10 sessions
                d = sgn * (bars.close.iloc[u] - lv.price)
                if d <= -cfg.break_atr * a:  return t, False      # 0.5 ATR through: fail
                if d >= cfg.target_atr * a:  return t, True       # 1 ATR away: hold
            return t, False                                       # undecided counts as fail
    return None

def calibrate(instrument, bars, cfg):
    rows, seen = [], set()
    for t in range(cfg.warmup, len(bars) - 1, cfg.calib_step):   # every 5 sessions
        cands, a, _ = candidate_levels(bars.iloc[: t + 1], cfg)
        for lv in cands:
            res = first_test(bars, lv, a, t + 1, cfg)
            if res is None: continue
            key = (lv.kind, round(lv.price / (0.25 * a)), res[0])     # count each test once
            if key in seen: continue
            seen.add(key)
            rows.append((lv.bucket, lv.side, res[1]))
    return summarise(rows)                              # tests and holds per bucket and side

def select_levels(cands, calib, instrument, close, a, cfg):
    keep = []
    for lv in cands:
        rate, n = calib.lookup(lv.bucket, lv.side, scopes=[instrument.code, instrument.asset_class])
        if n >= cfg.min_tests and rate >= cfg.min_hold_rate:      # 30, 0.70
            keep.append(lv.with_stats(rate, n))
    keep = merge_near(keep, tol=cfg.merge_atr * a)      # 0.5 ATR; keep the higher hold rate
    sup = sorted((x for x in keep if x.side == "SUPPORT"), key=lambda x: close - x.price)[:2]
    res = sorted((x for x in keep if x.side == "RESISTANCE"), key=lambda x: x.price - close)[:2]
    return sup, res
```

- calib.lookup uses the instrument’s own bucket when it has at least 30 tests, otherwise the asset-class bucket.
- Swing detection uses a centred window, but only swings with at least 5 later bars are used, so nothing depends on future data at the time a level is built.
- Sampling every 5 sessions and the seen-set stop one test from being counted many times.
- An empty side is returned as an empty list; the page then says no level qualifies.

## LLD: Sector Strength engine

The engine compares each sector’s median stock with the median NSE stock, ranks five signals across sectors, combines them with fixed weights, and assigns a stage. It reads equity\_bhavcopy, equity\_delivery and the active industry\_classification (Industry level by default, set by sectors.classification\_level); it downloads nothing.

```python
WEEK  = {"momentum": .25, "strength": .15, "breadth": .15, "breadth_chg": .15, "volume": .15, "delivery": .15}
MONTH = {"momentum": .20, "strength": .30, "breadth": .20, "breadth_chg": .10, "volume": .10, "delivery": .10}

def stock_panel(px, cfg):
    # px: symbol, trade_date, series, close, prev_close, traded_value, delivery_pct (NSE days, ascending)
    px = px[px.series.isin(cfg.series)].copy()                               # EQ, BE, BZ
    px["idx"] = (px.close / px.prev_close).groupby(px.symbol).cumprod()   # NSE adjusts prev_close on ex-dates
    g = px.groupby("symbol")
    px["r21"] = g.idx.pct_change(21)
    px["r63"] = g.idx.pct_change(63)
    px["above50"] = px.close > g.close.transform(lambda s: s.rolling(50).mean())
    px["tv20"] = g.traded_value.transform(lambda s: s.rolling(20).mean())
    px["vol_ratio"] = g.traded_value.transform(lambda s: s.rolling(5).mean() / s.rolling(50).mean())
    px["deliv_chg"] = g.delivery_pct.transform(lambda s: s.rolling(5).mean() - s.rolling(50).mean())
    px["liquid"] = (px.close >= cfg.min_price) & (px.tv20 >= cfg.min_traded_value)   # Rs 10, Rs 50 lakh
    return px

def sector_day(day, sectors, cfg):
    # day: one trade_date of stock_panel joined with industry_classification at cfg.classification_level as sector, liquid rows only
    mkt21, mkt63 = day.r21.median(), day.r63.median()
    s = day.groupby("sector").agg(n=("symbol", "size"), r21=("r21", "median"), r63=("r63", "median"),
                                  breadth=("above50", "mean"), volume=("vol_ratio", "median"),
                                  delivery=("deliv_chg", "median"))
    s = s[s.n >= cfg.min_liquid]                                    # 5
    s["strength"] = 100 * ((s.r21 - mkt21) + (s.r63 - mkt63)) / 2
    s["breadth"] *= 100
    return s

def finish(history, cfg):
    # history: sector_day frames for consecutive days, indexed (trade_date, sector)
    h = history.sort_index()
    by = h.groupby(level="sector")
    h["momentum"] = by.strength.diff(5)
    h["breadth_chg"] = by.breadth.diff(5)
    ranks = h.groupby(level="trade_date")[list(WEEK)].rank(pct=True) * 100
    h["score_week"] = sum(ranks[k] * w for k, w in WEEK.items())
    h["score_month"] = sum(ranks[k] * w for k, w in MONTH.items())
    ahead, gaining = h.strength > 0, h.momentum > 0
    h["stage"] = np.select([ahead & gaining, ahead, gaining], ["LEADING", "WEAKENING", "EMERGING"], "LAGGING")
    return h
```

**Grading and track record**

- Forward return of a sector over k sessions = median of its liquid stocks’ idx(d + k) ÷ idx(d) − 1, minus the same for all liquid stocks. k = 5 and 20.
- Back-test: for every day after the warm-up (about 68 sessions), take the top 3 by score\_week (or score\_month for k = 20) using only rows up to that day, then grade them with the forward returns. Chance rate = share of all ranked sectors that beat the market on those days.
- Live record: each evening’s snapshot is graded when its 5th and 20th session arrive, and kept separately from the back-test.
- Leak check: rerun the back-test on prices whose daily returns are shuffled across days; the top-3 hit rate must stay close to the chance rate.

Momentum of exactly 0 counts as losing ground. A stock without a sector, or a sector below 5 liquid stocks, gets stage NOT\_RANKED in the stock list.

## LLD: Stock Picks evaluation

Each uploaded pick is enriched once at upload, then closed automatically on its 22nd trading day. Every number on the Stock Picks page comes from these stored values.

```python
def enrich_pick(p, px, deliv, outlook, cls, cal):
    # px: the symbol's equity_bhavcopy rows up to p.run_date (EQ/BE/BZ), ascending
    d = p.run_date
    p.entry_price = px.close[d]
    p.run_volume = px.total_traded_qty[d]
    p.run_delivery_pct = deliv.pct(p.symbol, d)
    p.volume_ratio = px.total_traded_qty.tail(5).mean() / px.total_traded_qty.tail(50).mean()
    p.rsi14 = wilder_rsi(px.close, 14).iloc[-1]
    p.sma60 = px.close.tail(60).mean()
    prev = cal.previous_trading_day(d)
    industry = cls.industry(p.symbol, as_of=prev)
    row = outlook.get(prev, industry)                       # sector_signal_daily
    if not outlook.has_history(prev):
        p.stage = "UNKNOWN"                                # before stage history starts
    elif row is None:
        p.stage = "NOT_RANKED"                             # no industry, or < 5 liquid stocks
    else:
        p.stage, p.rank_week = row.stage, row.rank_week
    p.sector, p.outlook_date = industry, prev

def close_due_picks(today, picks, cal, close_on):
    for p in picks.open():
        if cal.trading_days_after(p.run_date, today) >= p.horizon_days:       # 22
            exit_day = cal.nth_trading_day_after(p.run_date, p.horizon_days)
            p.exit_date = exit_day
            p.exit_price = close_on(p.symbol, exit_day)   # last close on or before, if suspended
            p.status = "CLOSED"

def pick_result(p, latest_close, cal, today):
    price = p.exit_price if p.status == "CLOSED" else latest_close
    ret = (price / p.entry_price - 1) * 100
    days = min(p.horizon_days, cal.trading_days_after(p.run_date, today))
    return ret, days, ret >= 0                              # win at 0% or more

def strategy_fit(results):
    by_stage = results.groupby("stage").agg(trades=("ret", "size"), win=("win", "mean"),
                                            avg=("ret", "mean"), median=("ret", "median"), days=("days", "mean"))
    ahead = results.stage.isin(["LEADING", "WEAKENING"])
    behind = results.stage.isin(["EMERGING", "LAGGING"])
    rank_bucket = pd.cut(results.rank_week, [0, 10, 25, 10_000], labels=["1-10", "11-25", "26+"])
    return by_stage, summarise(results[ahead]), summarise(results[behind]), results.groupby(rank_bucket)
```

- close\_due\_picks runs inside the daily job after the equity bhavcopy loads, so picks close on the evening of their 22nd trading day.
- Wilder RSI uses the standard 14-period smoothing on closes; SMA (60) is a simple 60-close average; both need 60 earlier sessions, otherwise the cell shows “—”.
- The “Since run date, by sector stage” strip uses the same pick\_result values, grouped by saved stage.

**Stock Outlook column (Eligible Stock 0–5% and Stock Picks)**

The existing Eligible Stock 0–5% query is not changed. The column is added by looking up each listed symbol after that query has run, so the list, its order and its other columns stay the same.

```python
def stock_outlook(symbols, list_date, user, outlook, cls, cal):
    run_date = outlook.latest_run_on_or_before(list_date)      # tonight's run may not be done yet
    if run_date is None:
        return {s: {"stage": "UNKNOWN"} for s in symbols}, None
    rows = outlook.day(run_date)                                # sector_signal_daily for that date
    total = len(rows)
    out = {}
    for s in symbols:
        industry = cls.industry(s, as_of=run_date)
        row = rows.get(industry)
        if row is None:
            out[s] = {"stage": "NOT_RANKED", "industry": industry}
            continue
        out[s] = {"stage": row.stage, "rank": row.rank_week, "of": total, "industry": industry,
                  "strength": row.strength, "momentum": row.momentum, "breadth": row.breadth,
                  "stockCounted": outlook.is_liquid(s, run_date)}
        if user.has("SECTOR_ACTION_LABELS") or user.is_admin:
            out[s]["label"] = ACTION_LABEL[row.stage]           # Confirmed, Watch, Skip
    return out, run_date                                       # run_date shown in the column header
```

- New endpoint: GET /v1/sectors/stock-outlook?symbols=A,B,C&date=YYYY-MM-DD, cache key sec:stock:{date}:{hash of symbols}, returns the map above plus asOf. Labels are added per user after the cache, so a cached response never carries another user’s labels.
- The Eligible Stock page calls it once per page load with the symbols on the page. If the call fails, the list still shows and the column says “Unavailable”.
- Stock Picks keeps using its saved stage and rank from the session before each run date, shown under the same column name.

## LLD: Job state machine

Each row in job\_runs moves through these states; the state column stores the current one.

*Diagram: Every run ends published, provisional, failed or skipped (Daily run states · job\_runs.state)*

Scheduled\
Fetching\
Computing + checks\
Published\
Skipped\
Waiting\
Failed\
Provisional\
trading day\
all inputs in\
6 factors, checks pass\
holiday\
input missing\
retry in 15 min\
23:00 cut-off\
under 5 factors\
or a check fails\
5 factors

Failed keeps the previous day live and pages the on-call engineer. A Provisional day is rerun from Fetching when the late input arrives, and becomes Published if it then passes with all six factors.

## LLD: API specification

All endpoints are GET, JSON, versioned, and served from cache. Scores are rounded to 1 decimal; prices to the instrument’s tick size; dates are ISO in IST.

| Endpoint | Query | Cache key | Returns |
| --- | --- | --- | --- |
| /v1/health-score/current | date (optional) | hs:current:{date} | Score, zone, trajectory, change, previous day, six factors |
| /v1/health-score/week | anchor date (optional) | hs:week:{anchor} | Five day rows with status |
| /v1/health-score/history | from, to | hs:hist:{from}:{to} | Daily series with Nifty 500 close, plus markers |
| /v1/levels/instruments | none | sr:instruments | Visible instruments grouped NSE (with category), MCX, GLOBAL |
| /v1/levels/{code} | none | sr:levels:{code} | Last close and date, supports and resistances |
| /v1/meta | locale | meta:{locale} | Zones, colours, guide copy, factor text, disclaimers |
| /v1/sectors/outlook | date (optional) | sec:outlook:{date} | Every ranked sector with signals, ranks, scores and stage |
| /v1/sectors/{sector} | date (optional) | sec:detail:{sector}:{date} | Signals, strongest stocks, full stock list with liquid flag |
| /v1/sectors/track-record | none | sec:track | Back-test and live rows for 5 and 20 sessions |
| /v1/sectors/strategy-fit | user from session | not cached | The user’s picks grouped by saved sector stage |
| POST /api/stock-picks/upload | multipart file | not cached | Loaded and rejected rows with reasons (STOCK\_PICKS) |
| GET /api/stock-picks, GET /api/stock-picks/results | strategy, from, to, stage | not cached | Picks with sector stage; results by stage (STOCK\_PICKS) |
| POST /api/admin/uploads/delivery | one or more CSV, or a ZIP | not cached | Per-file result; starts the Sector Strength run (Admin) |
| POST /api/admin/uploads/industry-classification | CSV, effective\_from | not cached | Rows loaded, unclassified traded symbols (Admin) |
| PUT /api/admin/users/{id}/permissions | list of permissions | not cached | Grants and removals, audited (Super Admin only) |

```json
GET /v1/levels/NIFTY50
{
  "instrument": { "code": "NIFTY50", "name": "Nifty 50", "group": "NSE", "currency": "INR" },
  "asOf": "2026-12-18",
  "close": 24850.4,
  "atr": 212.6,
  "calibrationVersion": "2026-12",
  "resistance": [
    { "rank": 1, "price": 25020.0, "distancePct": 0.68, "holdRate": 0.74, "tests": 61, "kind": "SWING", "touches": 3 },
    { "rank": 2, "price": 25310.5, "distancePct": 1.85, "holdRate": 0.71, "tests": 38, "kind": "PRIOR_MONTH_HIGH" }
  ],
  "support": [
    { "rank": 1, "price": 24605.0, "distancePct": -0.99, "holdRate": 0.72, "tests": 47, "kind": "SWING", "touches": 4 }
  ],
  "notes": { "supportShortfall": "Only one support clears 70% right now." }
}
```

Prices above are placeholders for the shape only. Health Score current responses carry tradeDate, score, zone, trajectory, change, previous (tradeDate, score, zone) and components (code, name, score, zone, raw text, 20-day series).

- Cache-Control: max-age until the instrument’s next publish; ETag on every response; the publisher purges keys.
- Errors: 400 bad dates or unknown code; 404 no data for a date; 429 over the rate limit; 503 only if neither cache nor database answers. Body: { “code”: “NO\_DATA”, “message”: “...” }.

## LLD: Web client (Market Health page)

The new blocks reuse the page’s existing components; only content, gauge bands and the levels card are new. The Health Score card loads with the page; the other blocks load when scrolled into view.

| Block | Existing component | What changes |
| --- | --- | --- |
| Health Score card | Health score card and gauge | New score, change line, four bands, zone line, guidance line, zone guide |
| This week | Moving-average ladder | Rows are days; bar is score / 100; delta vs previous trading day |
| Score factors | Stat card with sparkline | Label, factor score, raw-value line, 20-day series, border colour |
| Score breakdown | Score breakdown | Factor points out of 16.7; disclosure bullets |
| Score history | Standard card and chart library | Two panels on one date axis, markers |
| Support & resistance | Standard card and ladder rows | Group tabs, instrument picker, rows above and below the close |

| Gauge setting | Value |
| --- | --- |
| Sweep | 180 degrees, 0 at left, 100 at right |
| Needle angle | -90 + 1.8 x score degrees from straight up (57.9 gives +14.2) |
| Bands | 0-30 red, 30-50 pink, 50-70 light teal, 70-100 dark teal |
| Colours | Zone field from the API; never recomputed in the browser |

**Support & resistance card**

- Group tabs NSE, MCX, Global; a searchable picker lists that group’s instruments from /v1/levels/instruments (NSE grouped Broad, Sectoral, Thematic, Strategy; Nifty 50 by default); the last choice is remembered per user.
- Rows top to bottom: Resistance 2, Resistance 1, last close (highlighted, with date), Support 1, Support 2.
- Each row: price in the instrument’s currency, distance %, hold rate as a bar plus “74% of 61 tests”, and the kind (Swing, Pivot, Prior week, Prior month).
- A side with no qualifying level shows “No resistance clears 70% right now” (or support).

**Menus and pages**

- Home renders the Market Health Checkup section (Health Score, support and resistance, Sector Strength teaser) at the top of the existing Home page, route /. Sector Strength is its own top-level menu, route /sector-strength. Each page loads only its own data; the phone bottom bar’s Market Health item becomes Sectors.
- The Home section holds every block described above, plus a Sector Strength teaser card (top 3 for the next week, from /v1/sectors/outlook) that links to the Sector Strength menu.
- Sector Strength: rotation chart (scatter of strength vs momentum, quadrant labels, colour by stage, tap opens detail), watch list, all-sectors table (sortable), sector detail panel (/v1/sectors/{sector}), track-record card and strategy-fit card.
- Stage colours come from the same tokens as the gauge: Leading dark teal, Weakening light teal, Emerging amber, Lagging red.
- Stock-pick lists get a Sector stage column and an “Ahead of market” filter, reading the stage saved in stock\_pick. The API adds action labels (Confirmed, Watch, Skip) only for users with SECTOR\_ACTION\_LABELS or an Admin role; everyone else gets neutral labels.
- Stock Upload → Eligible Stock sub-menu (tabs: the existing Eligible Stock 0–5%, unchanged, at /stock-upload/eligible, and Stock Picks at /stock-upload/eligible/picks; the Stock Picks tab only for the Super Admin and users with STOCK\_PICKS): Stock Picks (template download, CSV or Excel upload, single-pick form, list with sector stage, results by stage). Data Warehouse → Market Data Upload & Backfill, route /data-warehouse/market-data, inside the existing Data Warehouse section and its access rules (Super Admin and Admins): delivery files, industry classification, backfill jobs (start, pause, resume, retry gaps through the backfill admin API) and upload history.
- Super Admin only: a user screen to grant or remove SECTOR\_ACTION\_LABELS and STOCK\_PICKS, showing the audit history.

**Disclaimers** (text from /v1/meta, always rendered)

- Under the Health Score card and the Support & resistance card: “Not a buy or sell call. For information only.”
- Page footer: “Investments in the securities market are subject to market risks. Read all related documents carefully before investing.” followed by the existing TradeRakshak disclaimer.

The needle eases in over 600 ms unless reduce-motion is on. Screen readers hear “Health Score 57.9, Greed zone” and each level’s side, price and hold rate.

## LLD: Configuration, error handling and testing

Every number that changes a score or a level sits in versioned config; schedules and endpoints are environment config.

```yaml
health_score:
  version: "1.0.0"
  window: 45
  z_clip: 3
  ema_fast: 30
  ema_slow: 90
  gold_lookback: 10
  near_52w_pct: 5
  universe: NIFTY500
  benchmark_index: NIFTY500
  min_factors: 5
  zones: { extreme_fear_below: 30, greed_from: 50, extreme_greed_above: 70 }
  marker_merge_gap: 5
levels:
  timeframe: daily
  atr_period: 14
  lookback: 250
  swing_k: 5
  cluster_atr: 0.5
  touch_atr: 0.25
  target_atr: 1.0
  break_atr: 0.5
  horizon: 10
  test_window: 20
  calib_step: 5
  min_tests: 30
  min_hold_rate: 0.70
  merge_atr: 0.5
  per_side: 2
schedules:
  health_score: { start: "19:30", cutoff: "23:00", publish_slo: "21:00" }
  levels_nse: { start: "18:00", publish_slo: "19:00" }
  levels_mcx: { start: "00:00", publish_slo: "01:00" }
  levels_global: { start: "04:00", publish_slo: "06:00" }
  calibration: { cron: "first Saturday 02:00" }
```

```yaml
sectors:
  series: [EQ, BE, BZ]
  min_price: 10
  min_traded_value: 5000000      # Rs 50 lakh, 20-day average
  min_liquid: 5
  classification_level: INDUSTRY   # SECTOR, INDUSTRY or BASIC_INDUSTRY
  lookback_days: 320
  warmup_days: 68
  weights_week:  { momentum: 0.25, strength: 0.15, breadth: 0.15, breadth_chg: 0.15, volume: 0.15, delivery: 0.15 }
  weights_month: { momentum: 0.20, strength: 0.30, breadth: 0.20, breadth_chg: 0.10, volume: 0.10, delivery: 0.10 }
  snapshot_keep_days: 400
```

| Error | Raised by | Handling |
| --- | --- | --- |
| SourceNotReady | Connector fetch | Retry each tick until the cut-off |
| SourceInvalid | Connector validate | No write; alert; after the cut-off treat as missing |
| NotEnoughFactors | health\_score | No publish; alert; the page keeps the previous day |
| CalibrationMissing | select\_levels | Keep yesterday’s levels with their date; alert |
| RollGap | MCX connector | Back-adjust history; if the roll cannot be matched, skip that day and alert |
| Cache or DB failure | API | Cache, then replica, then 503 |

**Testing**

- Unit: each factor; the 57.86 golden case; zone edges 29.9, 30.0, 49.9, 50.0, 70.0, 70.1; ATR against a hand-worked series; swing detection never using bars after the build date; a hold, a break and an undecided test case.
- Property: scores always in 0–100; flat input gives 50; no level row below 70% or 30 tests can be written.
- Integration: score and levels runs on recorded files for 10 dates, including a holiday, a missing file and an MCX roll.
- Backtest: a full walk-forward replay must reproduce the stored calibration table exactly.
- Client: gauge at 0, 30, 50, 57.9, 70, 100; levels card with two, one and zero levels per side; disclaimers always visible; light and dark themes.
- Sector engine: a hand-built panel of 3 sectors × 6 stocks with known medians gives the expected strength, momentum, ranks, scores and stage; a sector with 4 liquid stocks is not ranked; a 1:2 split day does not change the stock’s chained index; the shuffled-price back-test stays near chance.
- Access: each endpoint called as Super Admin, Admin, granted user and regular user returns the expected data or 403, and a regular user’s responses never contain action labels.
- Uploads: a delivery file with a DATE1 that differs from its file name is rejected; a classification upload reports unclassified traded symbols; a picks file with bad rows loads the good ones and saves each pick’s stage from the session before its pick date.

## LLD: Production readiness

Every function is tested as it is built, and the release is blocked until the gates below pass. The full test matrix and release checklist are in the requirements doc.

**Build pipeline** (runs on every commit)

1. Compile and static checks (lint, formatting, null-safety warnings as errors).
2. Unit tests; line coverage of calculation and parsing code must be at least 80%.
3. Integration tests against a throw-away PostgreSQL (Testcontainers) and a fake NSE server (WireMock) that returns 200, 404, 403, HTML pages and timeouts.
4. API access tests: every endpoint as Super Admin, Admin, granted user and regular user.
5. Dependency and security scan; no critical or high findings.
6. Package, deploy to staging, run smoke tests (health check, one ingest, one load each of Home, Sector Strength, Stock Picks and Market Data Upload & Backfill).
7. Manual approval, then deploy to production with the same artifact.

**Test data kept in the repository:** sample NSE files in both bhavcopy formats, delivery, index-close and participant-OI files; the Health Score worked example (57.86); a hand-built sector panel; a pick that crosses its 22nd trading day over a holiday.

**Staging parallel run:** for 10 trading days staging loads the same NSE data as production, and a comparison script checks row counts, Health Score, levels, sector stages and pick results between the two. Any difference blocks go-live until explained.

**Operability:** structured logs with run\_id and trade date; metrics for job duration, publish time, API latency and errors; alerts for failed or late jobs; daily database backups with a monthly restore test; one-command rollback to the previous release.
