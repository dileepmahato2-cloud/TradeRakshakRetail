# F&O Short-Selling Strategy Backtesting — design, before any code

The seven deliverables section 17 asks for, in its order, after reading the existing module and
measuring the data. Nothing has been built. Three findings below change what is worth building, so
they come first.

---

## 0. Three findings that shape everything else

### 0.1 Six of the eight timeframes have no data at all

Section 7 asks for 1, 3, 5, 10, 15, 30 and 60 minutes and Daily. `broker_market_candles` stores two
`candle_mode` values and no others:

| mode | rows | range | symbols |
|---|---:|---|---:|
| `INTRADAY` | 2,610,730 | 2025-04-01 → 2026-12-08 | 3,176 |
| `DAILY` | 1,094,478 | 2025-04-01 → 2026-12-04 | 3,143 |

`INTRADAY` is **hourly**. A liquid name on a full session has exactly seven bars — 09:15, 10:15,
11:15, 12:15, 13:15, 14:15, 15:15 — and 46,885 symbol-days carry 7 bars against 1,316 carrying 5.
There is no 1, 3, 5, 10, 15 or 30-minute data anywhere in the database, so those six timeframes
cannot be backtested, derived or approximated. A 5-minute bar cannot be cut out of an hourly one.

Worse, hourly history has a **twelve-month hole**:

| month | sessions | symbols |
|---|---:|---:|
| 2025-04 → 2025-09 | 19–23 each | ~2,500 |
| 2025-10 | 21 | **552** |
| 2025-11 → 2026-09 | **0** | **0** |
| 2026-10 | 1 | 62 |
| 2026-11 | 20 | 3,038 |
| 2026-12 | 3 | 3,020 |

So usable hourly history is six clean months in 2025 plus about six weeks from November 2026 — two
disjoint windows, not a series. A backtest spanning them would silently join September 2025 to
November 2026 and compute an indicator across a fourteen-month gap.

**Daily is the only timeframe with continuous history**: every month from 2025-04 to 2026-12,
19–23 sessions each, 2,440 → 3,115 symbols. About 420 sessions.

My recommendation: ship **Daily** and **Hourly** — the two the existing module already judges — with
hourly restricted to a window inside one of the two intact stretches, and show the other six as
present but disabled with the reason, which is what section 7's "Only enable timeframes supported by
the available historical data" asks for. Building six timeframe options that cannot return a number
would be building the screen the spec forbids in section 2's last line.

### 0.2 Historical F&O eligibility does not exist

Section 2 asks for historical F&O eligibility "wherever historical constituent data is available".
It is not available. The universe comes from `dhan_instruments`, and that table holds **expiries from
2026-11-23 onward only** — 70,302 contract rows, 236 underlyings, earliest expiry 2026-11-23,
234 underlyings live today. Expired contracts are not retained.

So for any backtest date before about November 2026 — which is almost the whole usable range — the
query `expiry_date >= :day` returns **today's** 234 names, not that day's. A stock added to F&O in
2026 would be tested on 2025 data it was never eligible for, and one dropped from F&O would be
missing entirely. That is survivorship and look-ahead bias in the universe itself, and it flatters
results in a way no amount of careful execution modelling can undo.

It cannot be fixed from data we hold. It must be **stated on the results screen**, not buried, since
section 10 forbids look-ahead bias and section 11 asks for honest ranking. I propose a fixed line on
every result: *"Universe: the 234 stocks in F&O today, applied to past dates. Historical
eligibility is not stored, so results include stocks not then in F&O."*

### 0.3 F&O transaction charges currently compute as zero

This one is a live bug, and it decides whether net P&L means anything.

`BrokerageCalculator.derivativeCharges` reads `charges.fno.futures.brokerage.pct`,
`charges.txn.nse.futures.pct`, `charges.stt.futures.sell.pct` and
`charges.stampduty.futures.buy.pct`. Its own comment says *"The rates are configuration keys
(charges.fno.*) like the equity ones, so a change in the statutory rate is a setting, not a
release."* But unlike the equity ones:

- `application_settings` holds **13** `charges.%` rows, **none** of them F&O — measured, not assumed;
- the in-code `DEFAULTS` map holds twelve entries, **none** of them F&O;
- `pct()` is `appConfig.getDouble(key, DEFAULTS.getOrDefault(key, 0.0)) / 100.0`.

Every F&O rate therefore resolves to **0.0**. Futures brokerage is
`min(20, turnover × 0)` — which is **0**, not ₹20, because the cap is applied with `Math.min`.
Transaction charges, STT and stamp duty are all 0. Only `charges.sebi.pct` and `charges.ipft.pct`
have defaults and survive.

On a ₹1,00,000 futures leg that is about **₹0.12** of charges where the real figure is **₹24–46**.
Net P&L would be overstated by two to three orders of magnitude on costs, across every trade of
every combination — precisely the "optimistic backtesting" section 6 and section 10 warn against.

**This must be fixed before the module reports a net figure**, and it is a small fix: seed the seven
missing `charges.fno.*` / `charges.txn.nse.*` / `charges.stt.*` / `charges.stampduty.*` keys with
the current statutory rates and add them to `DEFAULTS` so a database without the rows is still
right. It also silently affects the existing Journal, which shares this calculator.

---

## 1. Existing F&O Volume architecture

### Screen and route

`/futures-options`, permission `fno_signals.view`, component
`frontend/src/app/features/futures-options/fno-volume-sell.component.ts`, 557 lines. The sibling
`/option-strikes` is a separate screen on `option_strikes.view`.

### Backend

| file | lines | what it does |
|---|---:|---|
| `FnoVolumeSellService` | 620 | the scan: universe, quotes, conditions 1–3, persistence |
| `FnoSellRules` | 578 | enrichment rules |
| `FnoStochSellRules` | 179 | condition 4, Stoch RSI (14, 28, 3, 3), both %K and %D above 80 |
| `FnoStochSellService` | — | the Stoch RSI pass |
| `FnoSellEnrichmentService` | — | option-chain enrichment |

**Conditions 1–3 are already a pure function** — `FnoVolumeSellService.evaluate(symbol, sector,
price, volume, pastNewestFirst, quoteTime)`, where `pastNewestFirst` is `[close, volume]` of
previous full sessions, newest first, needing `LOOKBACK` (20) of them. It computes a 20-day average
volume, refuses a session with no recorded volume rather than averaging a hole, and then tests
exactly the spec's three conditions:

```java
boolean rvol             = volume > avg20;
boolean moreThanYesterday = volume > prevVolume;
boolean lowerClose        = price < prevClose;
```

That is section 3's default logic, already written and already live. The operators are fixed in
code, which is the one thing section 3 wants configurable.

**The indicator is already the shared one.** `FnoStochSellRules` documents that the formula is the
same one the Eligible section uses, and the single source is
`ScanIndicators.stochasticRsi(double[] c, int rsiPeriod, int period, int smoothK, int smoothD)`
returning `[%K, %D]` — the four parameters section 4 wants editable, already parameters. It is used
by the Chart module and Eligible Stocks too, and was TA-Lib-checked in the December audit. **The
backtest must call it and must not reimplement Stoch RSI.**

**Warm-up is already worked out.** `FnoStochSellRules.Timeframe` carries `minBars` — 150 for hourly,
100 for daily — with the reasoning that this is more than the formula's 47 because Wilder's RSI
remembers its seed, and these counts leave under 1% of that seed in the oldest RSI used. Section
10's "prevent trades when warm-up data is unavailable" is this number, and it should be reused
rather than guessed again.

### Storage

`fno_volume_sell_runs`, `fno_volume_sell_signals`, `fno_stoch_sell_runs`, `fno_stoch_sell_signals`.
The first pair is noted in code as no longer written, with its history kept.

### What can be reused

| asset | reuse |
|---|---|
| `ScanIndicators.stochasticRsi` | **as is** — the only formula source |
| `FnoVolumeSellService.evaluate` | generalise to configurable operators, live path unchanged |
| `FnoStochSellRules.Timeframe.minBars` | as is, for warm-up |
| `BrokerageCalculator.derivativeCharges` | as is, **once 0.3 is fixed** |
| `BacktestOptimizerService` (200 lines) | its grid cap and "spread across the grid" reporting |
| `BacktestEngine` (826 lines) | bar loading and trade walking; **not** its cost model, a single percentage of P&L |
| `dhan_instruments` F&O query | as is, with the 0.2 caveat shown |

Nothing in the list needs a second market-data path, which rule 6 forbids.

---

## 2. Proposed screen layout

One new screen under the existing section, reached from the F&O Volume screen — not replacing it.
The request's title says "replacing F&O Volume", while instruction 5, instruction 6 and the Final
Objective all say the existing functionality must remain fully operational. I have taken the three
explicit instructions over the title; see "Needs your decision".

Route `/futures-options/backtest`, permission `fno_signals.view` (the same key; no new permission,
so no role gains anything — but see decision 6: that key is held by **ADMIN alone** today, so no
student or retail login can open the existing F&O Volume screen, and none would open this one
either), lazy-loaded like its siblings, with a tab strip on `/futures-options`
carrying **Live scan** and **Backtesting study**.

```
F&O Volume  ▸  [ Live scan ] [ Backtesting study ]
───────────────────────────────────────────────────────────────
Configuration (collapsible, remembers its state)
  ┌ Universe ─────────┬ Period ──────────┬ Timeframe ────────┐
  │ ◉ All F&O (234)   │ From [ ] To [ ]  │ ☑ Daily           │
  │ ○ Selected…       │ ~420 sessions    │ ☐ Hourly (window) │
  │ [search] [all]    │                  │ ☐ 30m  no data    │
  └───────────────────┴──────────────────┴───────────────────┘
  ┌ Screening ────────┬ Indicator ───────┬ Capital ──────────┐
  │ Avg vol period 20 │ RSI       14     │ Capital           │
  │ Vol vs avg   >    │ Stoch     28     │ Per trade  %/fixed│
  │ Vol vs prev  >    │ %K smooth  3     │ Max open          │
  │ Price vs ref <    │ %D smooth  3     │ Max daily         │
  │ Reference prev cl │                  │ Charges →         │
  │ [+ condition] AND │                  │                   │
  └───────────────────┴──────────────────┴───────────────────┘
  ┌ Opening rules ────────────┬ Closing rules ────────────────┐
  │ ☑ %K crosses below 80     │ ☑ %K crosses above 20         │
  │ ☑ … 70  60  50  40  30    │ ☑ … 30  40  50  60  70        │
  │ ☑ %K below %D, both >80…  │ ☑ %K crosses above %D         │
  │ [+ custom]   any/all      │ Protective % ▢  Objective % ▢ │
  │                           │ Max hold ▢  Max bars ▢        │
  │                           │ Session close close-out ☑     │
  │                           │ Priority ⇅ (drag)             │
  └───────────────────────────┴───────────────────────────────┘
  [Run all combinations]  [Run selected]  [Stop]  [Save]  [Reset]
───────────────────────────────────────────────────────────────
Results   combinations 36 · stocks 234 · sessions 420
  Heatmap  Opening ↓ / Closing →   metric [ Win rate ▾ ]
  Table    sortable, min-sample filter, in/out-of-sample split
  Trades   per combination, Excel + CSV
  Charts   equity curve, drawdown, monthly, by timeframe, by stock
```

Design rules already settled in this codebase and kept here: tables keep every column in one row
with horizontal scroll and never collapse columns into sub-rows; colours come from the generated
theme maps, not raw hex; dark is the default.

---

## 3. Functional workflow

```
Configure ──► Validate ──► Estimate cost ──► Run ──► Results ──► Save / export
                 │              │             │
                 │              │             └─ progress, cancellable
                 │              └─ refuses an oversized grid up front
                 └─ refuses: no data in range, warm-up short, bad operator
```

1. The screen loads the universe (234), the timeframes that have data, and the saved configurations.
2. The reader configures, or picks a saved configuration.
3. **Validate** before any work: the range has sessions, each selected timeframe has data covering
   the range plus warm-up, the grid is within the cap, at least one opening and one closing rule.
4. **Estimate** combinations × stocks × sessions and show it; refuse past the cap with the figure,
   the way `BacktestOptimizerService` already refuses rather than timing out half way.
5. **Run** on the server, reporting progress, stoppable. Indicators are computed **once per stock
   per timeframe** and shared by every combination — see 6.5.
6. **Results**: heatmap, ranked table with sample sizes, per-combination trades, charts.
7. **Save** the configuration and the run; compare saved runs.

---

## 4. Database impact analysis

Additive only, seven new tables, no change to any existing table or column, no data touched. Flyway
migration **V140** with a matching rollback in `db/rollback/postgresql/`, as the repo already does.

| table | holds | key relationships |
|---|---|---|
| `fno_bt_config` | a saved configuration, owner, name, timestamps | → user |
| `fno_bt_config_param` | every scalar setting as key/value/type | → config |
| `fno_bt_condition` | opening and closing rules: side, kind, operand, operator, level, order, enabled, group, any/all | → config |
| `fno_bt_run` | one execution: config snapshot, range, timeframe, status, progress, counts, who, when | → config |
| `fno_bt_combination` | one entry×exit pair within a run, plus its 16 metrics | → run |
| `fno_bt_trade` | one simulated position: symbol, dates, times, prices, %K and %D at both ends, rule names, quantity, gross, charges, net, outcome | → combination |
| `fno_bt_universe_snapshot` | the symbols a run actually used, so a result stays reproducible when the universe changes | → run |

Three points of substance:

- **No market data is copied.** Bars are read from `broker_market_candles` at run time. Rule 6 and
  memory's "one master table per broker feed" both forbid a second copy.
- **The configuration is snapshotted onto the run.** A result must stay readable after its
  configuration is edited; without the snapshot, editing a configuration silently rewrites history.
- **`fno_bt_trade` is the only table that can grow fast.** 36 combinations × 234 stocks over 420
  sessions is tens of thousands of rows a run. It needs an index on `(combination_id)` and a
  retention rule — I propose keeping trades for the most recent N runs per user and metrics for all,
  since metrics are small and trades are the bulk.

---

## 5. Backend / API modification plan

New controller `FnoBacktestController` under the existing `/api` convention, every endpoint behind
`fno_signals.view` with a rule added to `access/endpoints.txt` so `EndpointRulesTest` keeps passing.

| method | path | purpose |
|---|---|---|
| GET | `/fno/backtest/meta` | universe, timeframes **with data coverage and a reason when disabled**, operators, defaults, charge rates |
| GET/POST/PUT/DELETE | `/fno/backtest/configs…` | save, duplicate, edit, delete |
| POST | `/fno/backtest/estimate` | combinations, stocks, sessions, and whether it exceeds the cap |
| POST | `/fno/backtest/runs` | start; returns a run id |
| GET | `/fno/backtest/runs/{id}` | status and progress |
| POST | `/fno/backtest/runs/{id}/stop` | stop |
| GET | `/fno/backtest/runs/{id}/combinations` | the ranked metrics |
| GET | `/fno/backtest/runs/{id}/combinations/{cid}/trades` | the trade list |
| GET | `/fno/backtest/runs/{id}/export…` | Excel and CSV |

New services: `FnoBacktestService` (orchestration, progress, cancellation),
`FnoBacktestConditionEvaluator` (the configurable rules), `FnoBacktestMetrics` (the 16 figures),
`FnoBacktestConfigService` (persistence). Excel follows whatever the Qualified Workbench screen
already uses, rather than adding a library.

Changed, minimally: `FnoVolumeSellService.evaluate` gains an overload taking the operators and
look-back, with the existing signature delegating to it at today's fixed values — so the live scan
calls the same code it calls now. And `BrokerageCalculator`'s missing F&O keys are seeded, which is
finding 0.3 and is a fix, not a feature.

No existing endpoint changes path, method, parameters, response fields or status codes.

---

## 6. Backtesting calculation methodology

### 6.1 Screening, per session

For each stock and each session in range, conditions 1–3 are evaluated **against completed sessions
only**: the 20 sessions before the one being judged. On a daily backtest "current volume" is that
session's full volume and "previous day volume" is the one before — both completed, so the
intraday-versus-completed ambiguity section 3 raises does not arise in a daily study. On an hourly
study the same day's cumulative volume is **not** used; the comparison stays day-against-day, and
this is stated on screen so the reader knows which it was.

### 6.2 Indicator

`ScanIndicators.stochasticRsi(closes, rsiPeriod, stochPeriod, smoothK, smoothD)`, the one shared
formula, on the selected timeframe's closes. A stock is skipped for a session when fewer than
`minBars` completed bars precede it — 150 hourly, 100 daily. No trade is opened on a warm-up-short
window, which is section 10's last bullet.

### 6.3 Rules, and the two biases

A rule is evaluated on the **last completed bar**. A crossing needs the previous bar on the other
side of the level, so it cannot repaint. The position is opened at the **open of the next bar**,
never the close of the bar that produced the rule — using the close would be the classic
look-ahead, since that price was not knowable when the rule fired.

Where the next bar does not exist — session end, holiday, a gap in the data, the last bar in range —
**no position is opened**. It is not carried to the next available bar, because the gap means the
price in between is unknown.

### 6.4 Closing, and the same-bar conflict

Section 6 asks for a documented conservative rule when several closing conditions fire on one bar.
Mine: **the worst outcome for the position is taken.** Within one bar, a protective level is
assumed hit before an objective level whenever both lie inside the bar's range. The bar's OHLC does
not record the order in which its high and low occurred, so assuming the favourable one is
unprovable and systematically flatters the result. Priority is then: protective, objective,
indicator rule, maximum holding, session close-out — with the priority list editable, as asked, and
the worst-outcome rule applied inside whatever order is set.

One open position per stock per combination by default, with multiple entries available as a
setting.

### 6.5 Why indicators are computed once

A combination grid re-runs the same stock over the same bars. Stoch RSI depends only on the
indicator settings and the timeframe — not on the rules — so it is computed **once per stock per
timeframe per run** and shared by all 36 combinations. Recomputing per combination would be 36×
the arithmetic for an identical answer, and the difference is minutes against hours on 234 stocks.

### 6.6 Costs, and the detail that matters for a short

Charges come from `BrokerageCalculator.derivativeCharges`, which is already itemised into
brokerage, exchange transaction charges, STT, SEBI, IPFT, stamp duty and GST, already reads its
rates from configuration, and already knows GST is charged on brokerage and fees but **not** on STT
or stamp duty, which are taxes rather than services.

The asymmetry to get right: **STT on futures is charged on the sell leg only, and for a short
position the sell leg is the opening one.** Stamp duty is on the buy leg, which is the closing one.
Treating a short as a mirror of a long would put both on the wrong side. Slippage is a configurable
number of basis points applied against the position on both legs.

All of which is worth nothing until finding 0.3 is fixed, since today every one of those F&O rates
reads as zero.

### 6.7 Metrics

The 16 of section 11, computed from the trade list. Drawdown from the equity curve in order of
closing time, peak to trough. Profit factor as gross profit over gross loss, reported as undefined
rather than infinite where there is no loss. Average holding period in bars and in calendar days.

Ranking is never win rate alone: every row carries its trade count, a minimum-sample filter sits
above the table, and the range is split in-sample and out-of-sample so a combination that only
works in one half shows it. Following `BacktestOptimizerService`'s existing reasoning, the spread
across neighbouring combinations is shown beside the best row, because a result far better than its
neighbours is usually the sample speaking rather than the setting.

---

## 7. Development implementation plan

Six phases, each ending in a working screen, tests, and a commit. I stop after each for your
go-ahead, as instructed.

| phase | what | why first |
|---|---|---|
| **0** | Fix the F&O charges (0.3): seed the seven keys, add defaults, test a futures round trip against hand-computed rates | every net figure depends on it, and it is a live bug in the Journal too |
| **1** | Tables V140 + rollback, configuration save/duplicate/edit/delete, the `meta` endpoint reporting real data coverage | nothing can be run before it can be configured |
| **2** | Screening and indicator over history, with the configurable operators; Daily only; verified against the live scan on a day both can see | correctness before breadth |
| **3** | Rule builders, the single-combination engine, trade list, the 16 metrics, Excel and CSV | one combination correct before 36 |
| **4** | The combination grid, progress, cancellation, the cap; shared indicator computation | performance work, once the engine is right |
| **5** | Heatmap, ranked table, charts, in/out-of-sample, saved-run comparison | presentation last |
| **6** | Hourly as a second timeframe, restricted to an intact window | needs the window logic phases 1–5 make possible |

Tests at each phase: the existing F&O scan still returns the same signals for a given day; the
shared indicator is unchanged for every other caller; `EndpointRulesTest`,
`AdminScreenFilesTest` and `DataViewRulesTest` pass; the migration is rehearsed on a copy of the
real database with `REHEARSE-MIGRATION.ps1` before it is committed, as the last four migrations were.

---

## Needs your decision

1. **"Replacing F&O Volume" against instructions 5, 6 and the Final Objective.** The title says
   replace; three instructions say the existing F&O Volume must remain fully operational and
   unaffected. I have designed it as a second tab alongside the live scan, deleting nothing. Say if
   you do mean the live scan to go.

2. **The vocabulary rule.** Your standing rule 1 — restated at the top of this very request — forbids
   the words Buy, Sell, Short, Target, Stop-loss, Entry, Exit and Signal anywhere on a screen, and
   requires "Condition met" / "Condition not met". The feature as specified is named "Short Selling"
   with "Entry Conditions", "Exit Conditions", "Stop Loss" and "Target Profit". Both cannot hold on
   the same screen. My proposal, used throughout the layout above: the module does exactly what you
   describe, while screen labels read **Backtesting study**, **Opening rules**, **Closing rules**,
   **Protective level** and **Objective level**. Tell me to use the plain words instead and I will.

3. **The six timeframes with no data.** Shown but disabled with the reason, as section 7's own last
   line implies — or left out of the screen entirely?

4. **Hourly.** Offer it restricted to one intact window, or leave it out until the gap is backfilled?

6. **Who may open it.** `fno_signals.view` is `admin_only` and granted to **ADMIN only** — measured
   in the database. So today's F&O Volume screen is invisible to Retail, Student, Institute Admin,
   Facilitator and Distributor, and the backtesting study would inherit that. For a paid education
   product a study screen is plausibly for students, so say whether to widen it. Since V101 any
   function can be granted to any role from the Permissions screen bar real trading, so this is a
   setting you can change yourself, not a migration.

7. **Trade retention.** Keep trade rows for the most recent N runs per user and metrics for all —
   what should N be? I suggest 10.

Nothing has been coded. On your go-ahead I start with phase 0, the charges fix, since every net
figure in the module rests on it.
