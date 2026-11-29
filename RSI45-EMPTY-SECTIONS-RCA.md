# Why the RSI 45 sections were empty while their charts were full

Root-cause analysis, 2026-11-29. Diagnosed from the code paths and the figures the screen
itself reported for the **2026-11-27** server session; the server database was not touched.

---

## The short answer

**The chart and the stock list answer different questions over different data.**

- The **chart** is a backtest over 43–45 *historical* sessions. That history is complete, so
  the chart renders.
- The **stock list** screens **one** session — 2026-11-27 — whose candles arrived **with
  prices but without volume**.

Of 256 stocks that reached the entry test on that session, **23 had genuinely crossed their
base price** and were discarded at the volume test, having never been judged on volume, RSI or
stochastic. The screen then reported *"No stock met the entry test"*, which states that every
stock was evaluated and failed. That was not true.

---

## The arithmetic that gives it away

The screen reported, for both strategies:

> Of **256** stock(s) tested: **233** had a previous close at or above the base price,
> **23** had no volume recorded for the session.

`233 + 23 = 256`. The funnel is strictly sequential — a stock is counted against the **first**
condition it fails — so every one of the 256 was eliminated by just two checks, and **nothing
reached the RSI or stochastic tests at all**.

From `StockTrackerService`, in order:

| Order | Check | Counter | Count | Meaning |
|---|---|---|---:|---|
| 1 | `bars.size() < 2` | `fNoBars` | 0 | — |
| 2 | `prevClose <= 0` | `fNoPrevClose` | 0 | — |
| 3 | `prevClose >= base` | `fNotCrossing` | **233** | **Legitimate.** Already above base the day before, so no crossing on this session. |
| 4 | `todayVol <= 0` | `fNoVolume` | **23** | **Data gap.** These DID cross — and were dropped. |
| 5+ | volume vs average, RSI, stochastic | — | 0 | Never reached. |

The 233 are a correct result: a crossing strategy rejects stocks that were already above base.
The **23 are the lost stocks**, and they are lost to a pipeline fault, not to the strategy.

---

## Why the gap could never heal itself

This is the part that made it permanent.

`DhanHistoricalBackfillService.hasStoredCandles()` decided whether a symbol's window was
already fetched using:

```sql
COUNT(DISTINCT trade_date)
```

**Row existence only.** A candle carrying a close but no volume satisfied that check, so the
backfill skipped the symbol — and every re-run skipped it again. Re-running the backfill, which
is the obvious remedy, could never repair the very rows that were broken.

---

## The second fault: staleness measured in calendar days

The screen said **"2 days behind today"**. 2026-11-27 is a **Friday**; it was read on
**Sunday** 2026-11-29. Zero trading sessions had closed in between — nothing was missing.

`days_behind_today` was computed as `ChronoUnit.DAYS.between(newestStored, today)` — calendar
subtraction. It cannot tell a weekend from an outage, so it reported a fully current dataset as
two days stale and sent the operator to backfill sessions that never existed.

---

## What was changed

### 1. A volume-less daily candle is no longer "stored"

`hasStoredCandles()` now counts a DAILY day as present only when it has **both** a close and a
volume:

```sql
COUNT(DISTINCT trade_date) FILTER (WHERE close > 0 AND COALESCE(volume,0) > 0)
```

Verified against the live local database: on healthy data old and new counts are **identical
(16 = 16)**, so nothing is needlessly re-fetched; on a priced candle with no volume the old
logic answers "stored" and the new answers "not stored", so the backfill repairs it.

Intraday is deliberately left alone — a quiet minute legitimately trades nothing.

If the provider truly holds no volume for a session, the re-fetch records it as `SKIPPED` in
`dhan_historical_errors` and the quality scan raises it. Visible, rather than a silent hole that
survives every repair attempt.

### 2. Pending is separated from Rejected

The funnel always counted both; nothing told them apart, so an outage and a result were printed
in the same words. The API now returns:

- `evaluated_count`, `rejected_count`, `pending_count`
- `pending_breakdown` — missing daily candle / previous close / volume / history / RSI
- `reconciles` — asserts `qualified + rejected + pending == evaluated`, so a dropped stock
  cannot hide
- `data_complete`

And the message leads with the outage when there is one:

> 0 stocks qualified from the available verified records on 2026-11-27. 23 stocks are pending
> because required market data is missing (23 with no session volume). Backfill that session,
> then screen again — those stocks have not been judged, only skipped.

### 3. Staleness is measured in trading sessions

`tradingSessionsBetween(newest, today, holiday)` counts only **closed** sessions, skipping
weekends and exchange holidays, and excluding today (a session still in progress is not
missing). Both sections now show *"N completed trading session(s) behind"*, or **"Up to date"**
when nothing has closed since. 9 tests cover it, including the exact Friday→Sunday case.

### 4. The condition is now detected automatically

A `MISSING_VOLUME` detector in the data-quality scan finds sessions where candles are priced but
volume-less, reported **per session** (one bad fetch is one issue, not 2,900), severity HIGH
past ten affected stocks, routed to `FETCH_REMAINING`.

---

## What was deliberately NOT changed

- **The strategy definitions.** Both entry tests are untouched: previous close < base price,
  current price ≥ base price, volume above the 20-session average, RSI(14) ≥ 45, and for
  Strategy A the stochastic %K/%D cross. The brief forbids changing them without approval, and
  nothing here needed changing — the conditions were being applied correctly to data that was
  incomplete.
- **The chart.** Its backtest calculation is independent and remains so. Chart values are not
  forced to match the qualified count.
- **The 233 rejections.** They are a correct outcome, not a bug.

---

## What this does not fix by itself

The 23 stocks will only reappear once **the volume for 2026-11-27 is actually re-fetched on the
server**. The changes above make that possible (the backfill will no longer skip them),
visible (the screen now says they are pending, not failed) and detectable (the quality scan
raises it) — but the data still has to be fetched.

On the server, after deploying this build: run the Dhan historical backfill in DAILY mode
covering 2026-11-27, then re-open either section. The pending count should fall to zero and any
genuinely qualifying stocks will appear.
