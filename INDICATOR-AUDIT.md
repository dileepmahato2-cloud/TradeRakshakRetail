# Indicator audit (2026-12-17)

Every indicator the app calculates, compared with **TA-Lib 0.8.4** on three real NSE stocks:
RELIANCE, TCS and YESBANK, with 416 stored daily candles each (1 Apr 2025 to 4 Dec 2026).
Each value is computed the way the app computes it: from the closes up to that bar, oldest
first. It is compared on the last 200 bars, well past every warm-up period.

- Tolerance is 0.01 for price-type values and 0.1 for 0–100 oscillators.
- The candles are clean: no gaps over 4 days, no move over 15% (so no unadjusted split), and no
  zero-volume day.
- TA-Lib is not added to the app. It was installed once in a scratch Python environment to
  produce the reference values. Those values are kept as test data in
  `backend/src/test/resources/indicators/`, together with the script that made them
  (`make_ref.py`).
- The comparison now runs with every back-end build: `IndicatorReferenceTest` for Java and
  `node-compare.mjs` for the Node engine (see the last section).

## 1. Where indicators are calculated

| Module | Used by | Indicators |
|---|---|---|
| `service/scanner/ScanIndicators.java` (**the shared module**) | Strategy Builder scanner, Qualified Stocks base filter and Telegram alerts; now also called by every module below | SMA, EMA (2/(n+1), SMA seed), RMA (Wilder), RSI (Wilder), MACD, slow stochastic, Stoch RSI, ATR (Wilder), DMI/ADX (Wilder), Supertrend |
| `service/TechnicalIndicatorEngine.java` | Screens, strategy conditions (`StrategyConditionEvaluator`), indicator API (`computeAll`), Market Intelligence, Stock Upload | All of the above through ScanIndicators. Its own code remains for WMA, Bollinger (SMA20 ± 2 × **population** SD), CCI, Williams %R, MFI, OBV, Parabolic SAR, Keltner, Donchian, Ichimoku, VWAP, pivots and CPR |
| `EligibleStockQualificationService`, `FnoStochSellRules` | Eligible 0–5%, F&O Volume, Search Stock | Stoch RSI (RSI 14) 28,3,3 via the engine; RSI via `rsiExact` |
| `SectorOpportunityService` | Market Intelligence stock Health and Phase | RSI 14, DMA 20/50 (plain averages of closes), 20-day average volume |
| `MarketRegimeService` | Market Health score, breadth | % above 20/50/100/200 DMA (SQL averages of completed daily closes), advance/decline, 52-week high/low, average volume, composite RSI |
| `SectorTrendService`, `FnoSellRules`, `SupportResistanceService` | Sector trend, F&O sell rules, S/R grades | RSI / EMA: these were copies and now call ScanIndicators |
| `resources/strategy-builder/engine.mjs` (Node.js) | Strategy Builder backtests | Its own SMA, EMA, RMA, RSI, Stoch, Stoch RSI, MACD, ATR, ADX, BB, CCI, MFI, Supertrend, PSAR and others. It runs as a separate Node program, so it cannot call Java code. It is checked against the same TA-Lib values instead. |

- **Timeframe:** these screens use **daily** candles. A day's candle is written only at the 15:40
  close, so no screen uses a half-formed candle. The breadth screen's live mode replaces only
  today's price, never the moving averages.
- **Hourly figures:** the hourly figures on the RSI 45 screens use the same RSI function.

## 2. Results

| Indicator | Status | Max difference vs TA-Lib (after) | Notes |
|---|---|---|---|
| RSI 14 (Wilder) | Correct | 0.000 (0.05 when shown to 1 decimal) | Same in the engine, scanner, Eligible, sector trend and Node |
| Stock Health RSI (Market Intelligence) | **Fixed** | 0.05 (was **11.2**) | Was given only the newest 30 closes |
| SMA 20 / 50 / 200 | Correct | 0.005 (2-decimal rounding) | |
| EMA 20 / 50 | Correct | 0.005 | Seeded with the SMA of the first n values, as TA-Lib and TradingView |
| WMA 20 | Correct | 0.005 | |
| MACD 12,26,9 | **Fixed** | 0.005 (histogram was 0.014) | EMAs were rounded before the line was taken |
| Bollinger 20, 2 | Correct | 0.005 | Population SD (÷ n), as TA-Lib and TradingView |
| ATR 14 | **Fixed** | 0.005 (was **20.5** on TCS) | Was a plain average, not Wilder |
| ADX 14 | **Fixed** | 0.05 (was **63.7**) | Was one bar's DX from plain averages, not ADX |
| +DI / −DI 14 | **Fixed** | 0.05 (was 16.9) | Plain averages instead of Wilder |
| Slow stochastic 14,3,3 | Correct | 0.055 | |
| Stoch RSI (RSI 14) 28,3,3: Eligible, F&O, Search Stock | Correct | 0.000 | |
| Stoch RSI 14,14 (2-argument form: indicator API, STOCH_RSI_K condition) | **Fixed** | 0.05 (was **88**) | Returned raw %K as both %K and %D, from an RSI rounded to 1 decimal. Now 14,14,3,3. |
| Supertrend 10,3 | **Fixed** (small) | 0.005 (was 0.020) | ATR was rounded before ×3. Direction always matched. |
| SUPERTREND_BULL condition | **Fixed** | direction matches on every bar | Was "close > hl2 − 3×ATR", true almost always |
| CCI 20, Williams %R 14, MFI 14 | Correct | 0.05 | |
| OBV | Correct | 0 | Starts at 0 as TradingView; TA-Lib starts at the first bar's volume |
| Parabolic SAR (Java) | Correct | 0.005 | |
| Parabolic SAR (Node, Strategy Builder) | Correct, convention note | 0.10 on 4 of 1,248 bars | Differs only on the bar after a reversal. SAR libraries disagree on that step. Not changed. |
| Node engine (all other indicators) | Correct | ≤ 0.00002 | |
| DMA breadth, 52-week high/low, average volume | Correct by inspection | – | Plain SQL averages / max / min over completed daily candles; average volume excludes today |
| VWAP | Needs data | – | Cumulative over the bars passed in. On daily bars it is not a session VWAP; intraday VWAP comes from the broker quote. |
| Market Health / Stock Health scores | Correct inputs | – | They are composites of the indicators above, not standard indicators. There is no reference to compare them against. |

### Fixes (indicator, what was wrong, before → after on TCS, last bar)

1. **ATR**: the plain average of the last 14 true ranges. Now Wilder's average.
   - Max error 20.51 → 0.005.
   - ATR% on the Stock Upload screens changes slightly, because ATR is now computed the standard way.
2. **ADX / +DI / −DI**: plain 14-bar averages, and the "ADX" was that bar's DX.
   - Now Wilder smoothing, with ADX = Wilder average of DX.
   - Max error 63.7 → 0.05.
3. **Stoch RSI, 2-argument form**: no %K smoothing, %D = %K, built on a rounded RSI.
   - Now the standard 14,14,3,3 form.
   - Max error 74.9 → 0.05.
4. **Stock Health RSI**: RSI on 30 closes, where Wilder's average has not settled.
   - Now 250 sessions are read.
   - Max error 10.98 → 0.05.
5. **MACD**: built from EMAs already rounded to 2 decimals.
   - Histogram error 0.0135 → 0.005.
6. **Supertrend**: built on a rounded ATR.
   - Error 0.015 → 0.005.
   - `SUPERTREND_BULL` now uses the real Supertrend direction.
7. **Warm-up**: the indicator API (`computeAll`) and strategy conditions now say "not enough data"
   instead of using a made-up value.
   - API: too few bars gives null, and the key is listed in `insufficient_data`.
   - Strategy conditions: the condition fails instead of comparing RSI 50, an average equal to the
     last price, or ADX 25.
   - `sma_200` / `ema_200` were an average of whatever bars existed when there were fewer than
     200. They are now null.
8. **Missing prices**: the indicator API read a missing price as 0 (a crash to zero). It now skips
   those rows. A null close now makes RSI unknown instead of throwing an error.
9. **One shared module**: `SectorTrendService`, `FnoSellRules` and `SupportResistanceService` had
   their own copies of RSI/EMA. They, and the engine, now call `ScanIndicators`.

### Sample values: RELIANCE, 30 Nov to 4 Dec 2026 (app / TA-Lib)

| Indicator | App | TA-Lib |
|---|---|---|
| RSI 14 | 67.55 / 62.45 / 56.08 / 52.23 / 53.73 | 67.55 / 62.45 / 56.08 / 52.23 / 53.73 |
| SMA 20 | 1346.53 / 1349.98 / 1352.04 / 1353.28 / 1354.69 | 1346.53 / 1349.98 / 1352.04 / 1353.28 / 1354.68 |
| EMA 20 | 1338.28 / 1341.21 / 1341.96 / 1341.37 / 1341.39 | 1338.28 / 1341.21 / 1341.96 / 1341.37 / 1341.39 |
| MACD 12,26,9 line | 37.88 / 35.66 / 31.91 / 27.54 / 24.28 | 37.88 / 35.66 / 31.91 / 27.54 / 24.28 |
| Bollinger 20,2 upper | 1403.67 / 1403.71 / 1402.20 / 1400.46 / 1398.59 | 1403.67 / 1403.71 / 1402.20 / 1400.46 / 1398.59 |
| ATR 14 | 29.34 / 28.69 / 28.72 / 28.81 / 28.47 | 29.34 / 28.69 / 28.72 / 28.81 / 28.47 |
| ADX 14 | 38.30 / 38.30 / 36.40 / 34.10 / 31.80 | 38.35 / 38.34 / 36.43 / 34.13 / 31.81 |
| Stochastic 14,3,3 %K | 85.30 / 73.10 / 57.10 / 35.10 / 23.80 | 85.32 / 73.06 / 57.11 / 35.14 / 23.79 |
| Stoch RSI 14,28,3,3 %K | 82.85 / 74.12 / 64.06 / 50.45 / 42.70 | 82.85 / 74.12 / 64.06 / 50.45 / 42.70 |
| Stoch RSI 14,14,3,3 %K | 40.50 / 17.10 / 8.80 / 0.00 / 2.20 | 40.45 / 17.12 / 8.77 / 0.00 / 2.15 |
| Supertrend 10,3 | 1293.70 (all five) | 1293.70 (all five) |

The ADX, stochastic and Stoch RSI 14,14 values are shown to 1 decimal on screen; that rounding is
the whole difference.

## 3. Edge cases (tests in IndicatorReferenceTest)

- **Fewer bars than the period:** RSI, EMA, ATR and Stoch RSI give no value (null or NaN). The
  indicator API returns null with `insufficient_data`. Supertrend claims no trend.
- **Flat prices:**
  - EMA and SMA equal the price; ATR is 0; Bollinger width is 0.
  - Stoch RSI is unknown, because the RSI did not move.
  - **RSI is 100** in Java (TradingView's rule: no losses means 100). TA-Lib gives 0 and the Node
    engine 50. This only happens after 14 identical closes (a suspended stock).
- **A big gap:** the gap is carried in the true range (31 points for a ₹100 → ₹130 gap). ATR
  follows Wilder's formula exactly.
- **Missing price:** never read as 0.
- **Older callers:** the single-value engine methods (`rsi()`, `ema()`, `atr()`…) still return
  their old stand-ins on short data, because about 30 older screens check the length themselves
  and depend on them. That is documented on the class; new code should use `rsiExact` or
  ScanIndicators.

## 4. What could not be verified

- **TradingView itself.** There is no access to TradingView from here. TA-Lib is the reference.
  For these formulas TA-Lib and TradingView agree once the seed has faded, except for:
  - OBV's starting point;
  - RSI on perfectly flat prices;
  - the Parabolic SAR reversal step.

  To spot-check, open RELIANCE daily on TradingView, add RSI 14 / ATR 14 / ADX 14, and compare
  30 Nov to 4 Dec with the sample table above.
- **Splits and bonus issues.** The stored candles have no split in this period, and the broker
  feed is not adjusted. A split would show as a large move in every indicator until enough bars
  pass. Nothing in the app adjusts history; that needs corporate-action data, which is not stored.
- **Hourly candles.** Hourly history has a gap from Nov 2025 to Oct 2026, so hourly indicators
  were not compared with TA-Lib. They use the same functions as daily.
- **Holidays / missing days.** No gaps in the test data. Indicators count sessions, not calendar
  days, so a holiday is simply not a bar.

## 5. Re-running

- Back end: `IndicatorReferenceTest` runs with every `mvn test`. It also writes
  `target/indicator-samples.csv`.
- Node engine: `node tools/indicator-node-compare.mjs` from the project folder (expects only the PSAR note).
- New reference data: install TA-Lib in a separate Python environment, export a stock's daily
  candles to CSV, then run `python -I make_ref.py in.csv out.csv`.
