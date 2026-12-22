# Market Health Checkup – Calculation Logic

Dec 22, 2026 · @Dileep Mahato

Every number on the Home Market Health section, Sector Strength and Stock Picks is worked out from end-of-day NSE data, using only TradeRakshak’s own logic. This document gives each formula, in the order the screens show them, with worked examples a developer can test against. None of these numbers is a buy or sell call.

## Health Score

The Health Score is the plain average of six factor scores, each 0–100, computed once per NSE trading day after the close. A factor score says where today’s raw value sits against that factor’s own last 45 trading days.

### Step 1: raw value of each factor

| # | Factor | Raw value for day t | Higher raw value means | Sign d |
| --- | --- | --- | --- | --- |
| 1 | FII activity | FII long ÷ (FII long + FII short) index-futures contracts × 100, from NSE participant-wise open interest | FIIs more bullish | +1 |
| 2a | Volatility | India VIX close | More expected risk | −1 |
| 2b | Skew | Near-month Nifty 50 put IV at spot − 5% minus call IV at spot + 5% | More demand for crash protection | −1 |
| 3 | Momentum | (EMA30 − EMA90) ÷ EMA90 × 100 on Nifty 500 closes | Uptrend | +1 |
| 4 | Market breadth | ln(Arms index), Arms = (advances ÷ declines) ÷ (advancing volume ÷ declining volume) over Nifty 500 stocks | Weak, low-volume moves | −1 |
| 5 | Price strength | % of Nifty 500 stocks with close ≥ 0.95 × 52-week high, minus % with close ≤ 1.05 × 52-week low | Broad strength | +1 |
| 6 | Gold demand | Gold 10-trading-day return % minus Nifty 500 10-trading-day return % | Flight to safety | −1 |

Rules for the raw values:

- **EMA:** α = 2 ÷ (n + 1); seed with the simple average of the first n closes; EMA\_t = α × close\_t + (1 − α) × EMA\_t−1. Load at least 300 days before the first score so EMA90 has settled.
- **Arms index:** a stock advances if close > previous close, declines if close < previous close; unchanged stocks are left out. If any of the four parts is 0, cap the Arms ratio between 0.1 and 10 before taking ln.
- **52-week high and low:** highest high and lowest low of the last 250 trading days, today included.
- **10-day return:** (close\_t ÷ close\_t−10 − 1) × 100. Gold uses one fixed series throughout (MCX gold near-month, back-adjusted at each roll).
- India VIX and skew use Nifty 50 options because Nifty 500 has no listed options. Everything else uses Nifty 500.

### Step 2: z-score against the last 45 days

```latex
z_{i,t} = \frac{x_{i,t} - \mu_{i,t}}{\sigma_{i,t}}
```

μ and σ are the mean and sample standard deviation (divide by n − 1) of the raw values over the 45 trading days ending on day t, today included. If σ = 0, the factor score is 50.

### Step 3: factor score 0–100

```latex
s_{i,t} = 100 \cdot \Phi\left(d_i \cdot \operatorname{clip}(z_{i,t}, -3, 3)\right)
```

Φ is the standard normal cumulative distribution: z = 0 gives 50, z = +1 gives 84.13, z = −1 gives 15.87. The sign d flips fear factors so that a higher score always means more greed. Volatility and skew are scored separately and averaged, so together they count as one factor.

### Step 4: Health Score and score breakdown

```latex
\mathrm{HS}_t = \frac{1}{6}\sum_{i=1}^{6} s_{i,t}
```

The score breakdown card shows each factor’s points as s ÷ 6, out of 16.7. The six points add up to the Health Score.

### Worked example (golden test case)

| Factor | Raw today | 45-day mean | 45-day SD | z | d | Score | Points |
| --- | --- | --- | --- | --- | --- | --- | --- |
| FII activity (long %) | 38.0 | 32.0 | 4.0 | 1.50 | +1 | 93.32 | 15.6 |
| India VIX | 13.2 | 14.0 | 0.8 | −1.00 | −1 | 84.13 |  |
| Skew (IV points) | 3.1 | 3.0 | 0.5 | 0.20 | −1 | 42.07 |  |
| Volatility and skew (average) |  |  |  |  |  | 63.10 | 10.5 |
| Momentum (%) | 1.2 | 1.5 | 0.6 | −0.50 | +1 | 30.85 | 5.1 |
| Market breadth (Arms) | 0.95 | 1.00 | 0.20 | −0.25 | −1 | 59.87 | 10.0 |
| Price strength (pts) | 12 | 8 | 10 | 0.40 | +1 | 65.54 | 10.9 |
| Gold demand (%) | 0.8 | 0.2 | 1.5 | 0.40 | −1 | 34.46 | 5.7 |

Health Score = (93.32 + 63.10 + 30.85 + 59.87 + 65.54 + 34.46) ÷ 6 = **57.86**, shown as **57.9**, Greed zone. (The breadth row uses z on the plain Arms values for readability; production uses ln(Arms) throughout.)

### Zone, gauge, change line and trajectory

| Zone | Score (1 decimal) | Gauge band |
| --- | --- | --- |
| Extreme Fear | below 30.0 | Red |
| Fear | 30.0 to 49.9 | Pink |
| Greed | 50.0 to 70.0 | Light teal |
| Extreme Greed | above 70.0 | Dark teal |

- **Gauge needle:** angle = −90° + 1.8 × score (0 points left, 50 straight up, 100 points right). For 57.9 the needle sits at +14.2°.
- **Change line:** today’s score minus the previous trading day’s score, 1 decimal: “▼ 3.4 since 2026-12-17”, red when down, green when up.
- **This week rows:** each trading day’s score from Monday to today, with its change from the day before.
- **Trajectory:** walk back through daily scores until the zone differs from today’s; that zone is “came from”. Greed after Fear gives “greed is building”; Greed after Extreme Greed gives “greed is cooling”; Fear after Greed gives “fear is building”; Fear after Extreme Fear gives “fear is easing”. Both extreme zones show their own message whatever came before.

### History chart markers

1. Find runs of consecutive trading days with the score above 70 (greed) or below 30 (fear).
2. Merge two runs of the same type when 5 or fewer trading days separate them.
3. The marker sits on the day of the highest score in a greed run, or the lowest in a fear run, at that day’s Nifty 500 close.
4. Rebuild all markers after each daily run, because an open run’s peak can still move.

## Support and resistance

For each instrument the card shows up to two supports below and two resistances above the last close, and only levels whose kind held at least 70% of the time in at least 30 past tests on that instrument. All distances are measured in ATR so one rule fits indices, metals and energy.

**Which instruments:** every index in NSE’s daily index close file (broad, sectoral, thematic and strategy), registered automatically the first evening it appears, plus the configured MCX futures and global indices. The same steps run for each one after its own close.

| Index history | What happens |
| --- | --- |
| Under 60 trading days | No levels shown (“Not enough history yet”) |
| 60 to 249 days | Swing levels use the bars available; hold rates come from the pooled NSE index class |
| 250 days or more | Full method; the index’s own bucket rate is used once a bucket has 30 tests |
| A day with no high or low in the file | That day is skipped for this index |

### Step 0: ATR (14)

True range TR = max(H − L, |H − previous C|, |L − previous C|). ATR14 starts as the average of the first 14 TRs, then ATR\_t = (13 × ATR\_t−1 + TR\_t) ÷ 14 (Wilder smoothing).

### Step 1: candidate levels

Only data up to the latest close is used.

1. **Swing levels:** a swing high is a bar whose high is above the highs of the 5 bars on each side (a swing low mirrors it). Look back 250 bars and use only confirmed swings, so the newest 5 bars cannot form one. Group swings within 0.5 × ATR of each other; the level is the group’s average price and its touch count is the number of swings in it.
2. **Floor pivots** from the last session’s H, L, C: P = (H + L + C) ÷ 3; R1 = 2P − L; S1 = 2P − H; R2 = P + (H − L); S2 = P − (H − L).
3. **Prior-period extremes:** last week’s high and low, last month’s high and low.

A candidate below the last close is support; above it is resistance.

### Step 2: what counts as a test and a hold

| Event | Support (resistance mirrors it) |
| --- | --- |
| Test | A bar’s low comes within 0.25 × ATR above the level, after the previous close was above that band |
| Hold | Within the next 10 sessions, a close reaches level + 1 × ATR before any close falls to level − 0.5 × ATR |
| Fail | A close reaches level − 0.5 × ATR first, or neither happens within 10 sessions |

Hold rate = holds ÷ tests.

### Step 3: walk-forward calibration (monthly)

1. Replay at least 5 years per instrument (10 where data exists). On each past day, build candidates from data up to that day only, then record every later test and whether it held.
2. Put each test in a bucket: kind (swing, pivot, prior week, prior month) × touch count (1, 2, 3, 4+) × sessions since last touch (≤20, 21–60, >60) × distance from close (<1, 1–2, >2 ATR).
3. Bucket hold rate = holds ÷ tests in that bucket. Use the instrument’s own rate when the bucket has at least 30 tests; otherwise use the pooled rate of its asset class (NSE indices, MCX, global).
4. Save the table with a version number; daily runs read the latest version.

### Step 4: what is shown

1. Look up each of today’s candidates in the calibration table by its bucket.
2. Keep only those with hold rate ≥ 70% and tests ≥ 30.
3. Merge kept levels closer than 0.5 × ATR to each other (keep the higher hold rate).
4. Show the two nearest below the close as Support 1 and 2, and the two nearest above as Resistance 1 and 2.
5. Distance % = (level − last close) ÷ last close × 100.
6. If a side has no level left, the card says so; the 70% bar is never lowered.

### Worked example (Nifty 50)

Last session H 24,920.00, L 24,700.00, C 24,850.40; ATR14 = 180.

| Candidate | Calculation | Level |
| --- | --- | --- |
| P | (24,920 + 24,700 + 24,850.40) ÷ 3 | 24,823.47 |
| R1 | 2 × 24,823.47 − 24,700 | 24,946.93 |
| S1 | 2 × 24,823.47 − 24,920 | 24,726.93 |
| R2 | 24,823.47 + 220 | 25,043.47 |
| S2 | 24,823.47 − 220 | 24,603.47 |

A swing-low group at 24,605.00 (4 touches) falls in a bucket with 34 holds in 47 tests = 72%, so it is shown as Support 1 at −0.99% from the close. S2 at 24,603.47 is within 0.5 × ATR (90 points) of it, so the two merge. For that support, a test starts when a day’s low touches 24,650 or below; it holds if a close reaches 24,785 within 10 sessions before any close falls to 24,515.

## Sector Strength

Every trading evening, each NSE Industry is compared with the market by its median stock, scored on five signals, ranked, and placed in one of four stages. Medians are used throughout so one big stock cannot move a whole industry.

### Step 1: which stocks count

- Series EQ, BE or BZ; close at least Rs 10; 20-session average traded value at least Rs 50 lakh. Other stocks are listed on the page but not counted.
- Each stock gets its NSE Industry from the active classification as of that day. Stocks with no Industry are not counted.
- An Industry needs at least 5 counted stocks to be ranked. The **market** is all counted stocks that day.

### Step 2: per-stock values

| Value | Formula |
| --- | --- |
| Price index idx | idx\_t = idx\_t−1 × close\_t ÷ prev\_close\_t, starting at 1. NSE adjusts prev\_close on ex-dates, so splits and bonuses do not look like crashes |
| 1-month return r21 | idx\_t ÷ idx\_t−21 − 1 |
| 3-month return r63 | idx\_t ÷ idx\_t−63 − 1 |
| Above 50-day average | close\_t > average of the last 50 closes (yes or no) |
| Volume ratio | 5-session average traded value ÷ 50-session average |
| Delivery change | 5-session average delivery % minus 50-session average, in points |

### Step 3: the five signals for each Industry

| Signal | Formula | Screen column |
| --- | --- | --- |
| Strength | 100 × \[(median r21 − market median r21) + (median r63 − market median r63)\] ÷ 2, in points | 1M vs mkt, 3M vs mkt show the two parts |
| Momentum | Strength today − Strength 5 trading days ago | Rotation chart, up axis |
| Breadth | % of the Industry’s counted stocks above their 50-day average | Breadth |
| Breadth change | Breadth today − Breadth 5 trading days ago | 5d chg |
| Volume | Median volume ratio of its stocks | Volume (×) |
| Delivery | Median delivery change of its stocks | Delivery |

### Step 4: rank, score and order

1. For each signal, give every ranked Industry a percentile rank among all ranked Industries that day: 100 = best, ties share the average rank.
2. Combine with fixed weights:

| Score | Momentum | Strength | Breadth | Breadth change | Volume | Delivery |
| --- | --- | --- | --- | --- | --- | --- |
| Week | 25% | 15% | 15% | 15% | 15% | 15% |
| Month | 20% | 30% | 20% | 10% | 10% | 10% |

3. Week and Month on the screen are these two scores, rounded to whole numbers. **Rank** is the position by Week score, highest first. The watch list shows the top 5 by Week score.

### Step 5: stage

| Stage | Strength | Momentum |
| --- | --- | --- |
| Leading | above 0 | above 0 |
| Weakening | above 0 | 0 or below |
| Emerging | 0 or below | above 0 |
| Lagging | 0 or below | 0 or below |

“Ahead of market” = Leading + Weakening. The rotation chart places each Industry at x = Strength, y = Momentum, so the four corners are the four stages. The Emerging watch list is sorted by Momentum, highest first.

### Step 6: action labels (Admin and granted users only)

A stock’s label comes from its Industry’s stage the session before. Only Admins and users with SECTOR\_ACTION\_LABELS get the action label; the API sends everyone else the neutral wording.

| Stage | Admin and granted users | Everyone else |
| --- | --- | --- |
| Leading | Confirmed (strongest when ranked 1–10) | Sector ahead of market, gaining |
| Weakening | Confirmed, with smaller size or a tighter stop-loss | Sector ahead of market, lead shrinking |
| Emerging | Watch only; wait for Leading | Sector behind market, catching up |
| Lagging | Skip | Sector lagging |
| Not ranked (no Industry, under 5 stocks, or before stage history starts) | Unconfirmed | Sector not ranked |

### Worked example (Pharmaceuticals & Biotechnology)

Industry median 1-month return beats the market median by 5.2 points and 3-month return by 7.6 points, so Strength = (5.2 + 7.6) ÷ 2 = **+6.4**. Five days ago Strength was +5.2, so Momentum = **+1.2**. Both are above 0, so the stage is **Leading**.

| Signal | Value | Percentile rank |
| --- | --- | --- |
| Momentum | +1.2 | 94 |
| Strength | +6.4 | 100 |
| Breadth | 72% | 90 |
| Breadth change | +4 | 80 |
| Volume | 1.34× | 95 |
| Delivery | +2.1 | 92 |

Week score = 0.25 × 94 + 0.15 × (100 + 90 + 80 + 95 + 92) = 23.5 + 68.55 = **92.05**, shown as 92. Month score = 0.20 × 94 + 0.30 × 100 + 0.20 × 90 + 0.10 × (80 + 95 + 92) = 18.8 + 30 + 18 + 26.7 = **93.5**, shown as 94 (93.5 rounds half up).

### Step 7: track record

A forward result for an Industry over k sessions = median over its counted stocks of (idx\_t+k ÷ idx\_t − 1), minus the same median over the whole market. It **beats the market** when this is above 0. k = 5 for Week, 20 for Month.

| Measure | How it is counted |
| --- | --- |
| Top 3 beat the market | Over all tested days: top 3 Industries by score that beat the market ÷ (3 × days tested) |
| Any industry, by chance | Over the same days: all ranked Industries that beat the market ÷ all ranked Industries |
| Top 3, average vs market | Average forward result of the top 3, in % |
| Bottom 3, average vs market | Average forward result of the bottom 3, in % |
| Emerging beat the market | Emerging Industries that beat the market ÷ all Emerging Industries |
| Days tested | Days with a full score and a known forward result |

- **Back-test:** every past day after the warm-up (about 250 sessions of prices) is scored using only data known that day, then graded.
- **Live record:** each evening’s ranking is saved and graded when its 5th and 20th sessions arrive; it is kept apart from the back-test.
- **Leak check:** rerun the back-test with daily returns shuffled across days; the top-3 rate must fall to about the chance rate, or the code is using future data.

## Stock Outlook column (Eligible Stock 0–5%)

The column shows the sector strength of each listed stock’s NSE Industry. It is looked up after the existing Eligible Stock 0–5% conditions have picked the stocks, so those conditions, the list and its order do not change.

1. **Run date:** the latest completed Sector Strength run on or before the list’s date. If tonight’s run is not finished, the previous run is used and its date shows in the column header.
2. **Industry:** the stock’s NSE Industry from the classification in force on that run date.
3. **Look-up:** that Industry’s row from the run gives Stage, Week rank and the number of ranked Industries.
4. **Shown:** “{Stage} · #{rank} of {total}” with the Industry name under it, for example “Leading · #1 of 42, Pharmaceuticals & Biotechnology”.
5. **Action label:** added only for Admins and users granted SECTOR\_ACTION\_LABELS, from the table in Step 6 of Sector Strength. Others see the neutral wording.
6. **Not ranked:** no Industry, or the Industry has fewer than 5 counted stocks. A thinly traded stock in a ranked Industry shows its Industry’s outlook with “stock not counted”.
7. **Sort order** when the user sorts by this column: Leading, Weakening, Emerging, Lagging, Not ranked; by Week rank inside each stage.

The Stock Picks tab shows the same column name, but its value is saved at upload from the session before the run date and never changes (Stock Picks, Step 1).

## Stock Picks

Each uploaded pick is filled in once at upload from that day’s data, held for 22 trading days, and closed automatically at the close of the 22nd trading day. A pick wins when its return is 0% or more. Values saved at upload never change afterwards.

### Step 1: columns filled at upload

Run date = day 0. All values use data up to and including the run date, from the equity bhavcopy (series EQ, BE, BZ) and the NSE delivery file.

| Column | Formula |
| --- | --- |
| Entry price | Close on the run date |
| Volume | Total traded quantity on the run date, shown in lakh shares (18.4L = 18,40,000) |
| Delivery % | Deliverable quantity ÷ traded quantity × 100 on the run date |
| Volume ratio | Average traded quantity of the last 5 sessions ÷ average of the last 50 sessions |
| RSI 14 | Wilder RSI on closes (below) |
| SMA 60 | Average of the last 60 closes |
| Market cap, Volume prediction | Taken from the upload file as given; blank if not given |
| Strategy | From the upload file; “RSI 45” if not given |
| Sector, Stock Outlook (stage and rank) | The stock’s NSE Industry, and that Industry’s stage and Week rank, from the trading day **before** the run date |

**Wilder RSI (14)**

1. Change\_t = close\_t − close\_t−1. Gain = the change if positive, else 0; Loss = minus the change if negative, else 0.
2. First average gain and average loss = simple averages over the first 14 changes.
3. After that: avg\_t = (13 × avg\_t−1 + today’s value) ÷ 14, for gain and loss separately.
4. RS = average gain ÷ average loss; RSI = 100 − 100 ÷ (1 + RS). If average loss is 0, RSI = 100.

RSI and SMA need at least 60 earlier sessions; with fewer, the cell shows “—”. The stage is “Unknown” before stage history starts and “Not ranked” when the stock has no Industry or its Industry has fewer than 5 counted stocks.

### Step 2: daily update and close

| Value | Formula |
| --- | --- |
| Days held | Trading days after the run date up to today, capped at 22 |
| Return % (open) | (latest close ÷ entry price − 1) × 100 |
| Exit | On the 22nd trading day after the run date, exit price = that day’s close; status becomes Closed |
| Return % (closed) | (exit price ÷ entry price − 1) × 100, fixed from then on |
| Win | Return % ≥ 0 |
| Status column | “Day n · Open” while open; “Day 22 · Win” or “Day 22 · Loss” when closed |

The close runs in the evening job after the equity bhavcopy loads. If the stock did not trade on the 22nd day (suspended), the exit uses its last close on or before that day. Trading days follow the NSE holiday calendar.

**Example:** entry 1,000.00 on the run date; close on the 22nd trading day 1,068.00. Return = (1,068 ÷ 1,000 − 1) × 100 = **+6.8%**, a win.

### Step 3: “Since run date, by sector stage” strip

For each stage saved on the picks (open and closed together): number of picks, average Return %, and how many are at 0% or above (for example “5/6 up”).

### Step 4: Strategy fit card

Only closed picks of the chosen strategy count, so every result covers the full 22 days.

| Block | Groups | Shown for each group |
| --- | --- | --- |
| By sector stage at run date | Leading, Weakening, Emerging, Lagging | Picks, win rate (wins ÷ picks), average return, median return |
| Ahead vs behind market | Ahead = Leading + Weakening; Behind = Emerging + Lagging | Win rate · average return |
| By sector rank | Week rank 1–10, 11–25, 26 and lower | Win rate · average return |

A group with fewer than 10 closed picks shows “too few to judge” instead of its numbers. Picks with stage Unknown or Not ranked are left out of these groups but still count in the pick list.

## Rounding, missing data and edge cases

Store every value at full precision and round only when displaying, half up.

| Shown value | Display rule |
| --- | --- |
| Health Score, factor scores, change line | 1 decimal |
| Score breakdown points | 1 decimal each; they can add up to 0.1 away from the score because each is rounded on its own |
| Support and resistance levels | 2 decimals, or the instrument’s tick size |
| Distance %, Return %, average returns | 1 decimal for returns, 2 for distance |
| Hold rate, win rate, breadth | Whole % |
| Sector Week and Month scores, percentile ranks | Whole numbers |
| Volume ratio | 2 decimals with × |
| RSI 14 | 1 decimal |

| Situation | What happens |
| --- | --- |
| A Health Score input is missing at the 23:00 cut-off | Score from the factors present if at least 5 of 6; marked provisional. Fewer than 5: no new score; yesterday’s stays with its date |
| Fewer than 45 days of history for a factor | No score for that factor yet; no Health Score until all have 45 days |
| Standard deviation is 0 | Factor score 50 |
| Arms index part is 0 | Ratio capped between 0.1 and 10 |
| Non-trading day (holiday or weekend) | Nothing is computed; the screens keep the last trading day’s values and date |
| Delivery file missing for a day | Sector Strength waits; it runs as soon as the file is fetched or uploaded. Picks uploaded for that date show Delivery % as “—” until then |
| Stock suspended on a pick’s 22nd day | Exit at its last close on or before that day |
| Classification changes | The Industry in force on each day is used for that day; saved pick stages never change |
| Back-dated data uploaded or backfilled | Health Score, levels and sector history are rebuilt from the earliest changed date; closed picks keep their saved values |

None of these numbers is a buy or sell call. Investments in the securities market are subject to market risks; read all related documents carefully before investing.
