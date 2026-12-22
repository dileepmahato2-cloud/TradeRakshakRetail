# Market Health Checkup – Product and technical requirements

Dec 21, 2026 · @Dileep Mahato

## Overview and navigation

The features sit in four places in the existing menus. **Home** gets a Market Health Checkup section with the new Health Score and support and resistance levels. **Sector Strength** is a new top-level menu with the Sector Outlook, which ranks NSE industries every evening. **Stock Upload → Eligible Stock** holds the existing Eligible Stock 0–5% section and the new Stock Picks. **Data Warehouse** (an existing section) gets Market Data Upload & Backfill. All are end-of-day features built on the daily NSE data load.

| Menu | Sub-menu or section | What it shows | Built from |
| --- | --- | --- | --- |
| Home | Market Health Checkup section | Health Score card, this week, score factors, score breakdown, score history, breadth blocks, support & resistance, Sector Strength teaser | Health Score and support and resistance sections below |
| Sector Strength (new menu) | – | Sector Outlook: rotation chart, watch list, all-industry table, industry detail, track record | Sector Strength section below |
| Stock Upload | Eligible Stock (new) → Eligible Stock 0–5% | The existing Eligible Stock 0–5% section, moved here with its conditions unchanged, plus a new Stock Outlook column | Existing feature |
| Stock Upload | Eligible Stock (new) → Stock Picks | Upload and track stock picks (for example RSI 45); sector stage column and filter; strategy fit by sector stage | Stock Upload section below |
| Data Warehouse (existing) | Market Data Upload & Backfill (new) | Upload NSE delivery files and the NSE industry classification straight into the database; start, pause and resume backfills of past dates | Data Warehouse section below |

The Market Health Checkup section sits at the top of Home, above the existing Home sections, and has no sub-menu of its own. Sector Strength opens at /sector-strength. Eligible Stock is a sub-menu of Stock Upload with two tabs (Eligible Stock 0–5% first, opened by default; Stock Picks second), at /stock-upload/eligible and /stock-upload/eligible/picks. Market Data Upload & Backfill is a page inside Data Warehouse at /data-warehouse/market-data, built with that section’s existing layout and access rules. On phones, the bottom bar’s Market Health item becomes Sectors.

**Goals**

- Health Score: one number for market sentiment after each close, with its trajectory and history.
- Support and resistance: levels shown only where our own backtest shows at least a 70% hold rate.
- Sector Strength: show which sectors are ahead of the market and gaining, and use that as a second check on stock picks.

**In scope (v1):** the Health Score engine, the support and resistance engine, the Sector Outlook engine, daily jobs, APIs, the Home section, the Sector Strength page, the Stock Picks tab and the Data Warehouse upload and backfill page.

**Out of scope (v1):** intraday updates, alerts, chart overlays and CSV export.

## Roles and access

What a user sees depends on their role. Only the Super Admin can grant extra access, and every grant or removal is logged with who, whom, what and when.

| Role | Market Intelligence | Sector Strength | Action labels on picks | Stock Picks | Market Data Upload | Grant access |
| --- | --- | --- | --- | --- | --- | --- |
| Super Admin | Yes | Yes | Yes | Yes | Yes | Yes |
| Admin | Yes | Yes | Yes | Only if granted | Yes | No |
| Granted user | Yes | Yes | If granted | If granted | No | No |
| Regular user | Yes | Yes | No: neutral labels | No | No | No |

The Super Admin grants two separate permissions: SECTOR\_ACTION\_LABELS (see Confirmed, Watch or Skip next to a sector stage) and STOCK\_PICKS (use the Stock Picks menu). The server checks permissions on every API call; hiding a button is not enough.

| Sector stage | Label for Admin and granted users | Label for everyone else |
| --- | --- | --- |
| Leading | Confirmed (strongest when ranked 1–10) | Sector ahead of market, gaining |
| Weakening | Confirmed, with smaller size or a tighter stop-loss | Sector ahead of market, lead shrinking |
| Emerging | Watch only; wait for Leading | Sector behind market, catching up |
| Lagging | Skip | Sector lagging |
| Not ranked | Unconfirmed | Sector not ranked |

Even users who see action labels keep the “Not a buy or sell call” line and the market-risk disclaimer.

## How the Health Score works

The Health Score is the plain average of six factor scores. Each factor score compares today’s value with that factor’s own last 45 trading days and turns the gap into a 0–100 number.

1. After market close, collect the inputs: FII index-futures open interest, India VIX, option skew, Nifty 500 closes, advance/decline counts and volumes for Nifty 500 stocks, their 52-week highs and lows, and gold prices.
2. Compute the six raw factor values.
3. For each factor, measure how far today sits from its 45-day rolling average, in standard deviations (a z-score).
4. Flip the sign for factors where a high value means fear (volatility and skew, the Arms index, gold demand), so that higher always means greedier.
5. Map each z-score onto 0–100.
6. Health Score = average of the six factor scores, shown to 1 decimal.
7. Assign the zone, and compare with earlier values to get the trajectory.

| Design choice | Value |
| --- | --- |
| Factors | Six, equal weight |
| Comparison window | 45 trading days, rolling |
| Scale | 0–100 through the normal curve |
| Zones | Below 30, 30–50, 50–70, above 70 |
| Benchmark index | Nifty 500 |
| Stock universe | Nifty 500 constituents |

## Data inputs

All inputs are end-of-day values. The Health Score needs at least 45 trading days of history before its first value; both features need about 5 years of backfill for the history chart and the support and resistance backtest.

| Input | Used by | Source | Notes |
| --- | --- | --- | --- |
| FII long and short contracts in index futures | Health Score: FII activity | NSE participant-wise open interest | Published after close |
| India VIX close | Health Score: volatility and skew | NSE |  |
| Near-month Nifty option implied volatilities | Health Score: skew | NSE option chain or a data vendor | EOD snapshot |
| Nifty 500 close | Health Score: momentum, gold demand, history chart | NSE |  |
| Advances, declines and their volumes for Nifty 500 stocks | Health Score: market breadth | NSE bhavcopy, already loaded for Market Health |  |
| Each Nifty 500 stock’s close, 52-week high and low | Health Score: price strength | NSE bhavcopy plus a 52-week window |  |
| Gold price in INR | Health Score: gold demand | MCX gold or a gold ETF | Keep one series fixed |
| Daily open, high, low, close for every tracked instrument | Support and resistance | NSE indices, MCX near-month futures, global index feeds | See the support and resistance section |
| Trading calendars (NSE, MCX, US exchanges) | Schedulers, weekly rows | Exchange holiday lists | One calendar per exchange |
| Security-wise bhavcopy with delivery % for every stock | Sector Strength: returns, traded value, delivery | NSE delivery file, downloaded daily on the server (admin upload as fallback) | Holds previous close and delivery % |
| NSE industry classification (macro sector, sector, industry, basic industry) | Sector Strength: grouping | NSE classification file, uploaded by an admin | Ranked at NSE Industry level; unclassified stocks are not ranked |

## Component calculations

Each factor produces one raw number per trading day. The sign says whether a higher raw value pushes the Health Score up (+, greed) or down (−, fear).

| # | Component | Raw value | High value means | Sign |
| --- | --- | --- | --- | --- |
| 1 | FII activity | FII long ÷ (long + short) index-futures contracts × 100 | FIIs bullish | + |
| 2a | Volatility | India VIX close | More expected risk | − |
| 2b | Skew | Near-month Nifty put IV minus call IV at equal distance from spot (25-delta or ±5%) | More demand for crash protection | − |
| 3 | Momentum | (EMA30 − EMA90) ÷ EMA90 × 100 on Nifty 500 closes | Uptrend | + |
| 4 | Market breadth | Arms index for Nifty 500 stocks = (advances ÷ declines) ÷ (advancing volume ÷ declining volume) | Weak, low-volume moves (below 1 = strong) | − |
| 5 | Price strength | % of Nifty 500 stocks within 5% of their 52-week high minus % within 5% of their low | Broad strength | + |
| 6 | Gold demand | 10-trading-day gold return minus 10-day Nifty 500 return | Flight to safety | − |

**Notes**

- Volatility and skew are one component: score each, then average the two, so the factor keeps one sixth of the weight.
- India VIX and skew come from Nifty 50 options because Nifty 500 has no listed options. Every other factor uses Nifty 500.
- FII activity uses the long share, so growth in total contracts over the years does not distort it.
- Momentum is a percentage of EMA90, so values stay comparable as the index level rises.
- Market breadth uses log(Arms index), because the raw ratio is skewed. If declines or declining volume is 0, cap the ratio between 0.1 and 10.

## Normalisation and aggregation

Each raw value becomes a z-score against its own last 45 trading days, then a 0–100 score through the normal curve. The Health Score is the mean of the six scores.

```latex
z_{i,t} = \frac{x_{i,t} - \mu_{i,t}}{\sigma_{i,t}} \qquad \mu, \sigma \text{ over the 45 trading days ending } t
```

```latex
s_{i,t} = 100 \cdot \Phi\left(d_i \cdot \operatorname{clip}(z_{i,t}, -3, 3)\right) \qquad d_i \in \{+1, -1\}
```

```latex
\mathrm{HS}_t = \frac{1}{6} \sum_{i=1}^{6} s_{i,t} \qquad s_{\text{vol\&skew}} = \frac{s_{\text{VIX}} + s_{\text{skew}}}{2}
```

- Φ is the standard normal cumulative distribution: z = 0 gives 50, z = +1 gives 84.13, z = −1 gives 15.87.
- d is the sign from the components table. If σ = 0, the factor score is 50.
- Store full precision; round only the displayed score, to 1 decimal.
- A linear mapping, 50 + 50 × clip(z, −3, 3) ÷ 3, is the fallback. Choose after the backtest.

**Worked example**

| Factor | Raw today | 45-day mean | 45-day SD | z | Sign | Score |
| --- | --- | --- | --- | --- | --- | --- |
| FII activity (long %) | 38.0 | 32.0 | 4.0 | 1.50 | + | 93.32 |
| India VIX | 13.2 | 14.0 | 0.8 | −1.00 | − | 84.13 |
| Skew (IV points) | 3.1 | 3.0 | 0.5 | 0.20 | − | 42.07 |
| Volatility and skew (average) |  |  |  |  |  | 63.10 |
| Momentum (%) | 1.2 | 1.5 | 0.6 | −0.50 | + | 30.85 |
| Market breadth (Arms index) | 0.95 | 1.00 | 0.20 | −0.25 | − | 59.87 |
| Price strength (pts) | 12 | 8 | 10 | 0.40 | + | 65.54 |
| Gold demand (%) | 0.8 | 0.2 | 1.5 | 0.40 | − | 34.46 |

Health Score = (93.32 + 63.10 + 30.85 + 59.87 + 65.54 + 34.46) ÷ 6 = **57.86**, shown as 57.9, in the Greed zone. This is the golden test case.

## Zones and trajectory

The zone comes from the level; the message comes from the level plus the zone the score came from. Colours follow the Market Health gauge by position: red at the low end, teal at the high end.

| Zone | Range (1-decimal value) | Gauge band colour | Meaning |
| --- | --- | --- | --- |
| Extreme Fear | below 30 | Red | Market likely oversold |
| Fear | 30 to below 50 | Pink | Investors fearful |
| Greed | 50 to 70 | Light teal | Investors greedy |
| Extreme Greed | above 70 | Dark teal | Market likely overbought |

50.0 and 70.0 are Greed. Unlike the old points score, a very high Health Score is a caution sign; the zone line under the gauge says so in words.

**Trajectory rule.** “Came from” is the last zone, different from today’s, that the score was in. Find it by walking back through daily values until the zone changes.

| Current zone | Came from | Key | Message (compliance to review) |
| --- | --- | --- | --- |
| Extreme Fear | any | EXTREME\_FEAR | Sentiment is at an extreme low; such phases have often come near market bottoms |
| Fear | Greed or Extreme Greed | FEAR\_RISING | Fear is building; it may deepen before it eases |
| Fear | Extreme Fear | FEAR\_EASING | Fear is easing from an extreme |
| Greed | Fear or Extreme Fear | GREED\_RISING | Greed is building; be cautious about fresh positions |
| Greed | Extreme Greed | GREED\_EASING | Greed is cooling from an extreme; patience is suggested |
| Extreme Greed | any | EXTREME\_GREED | Sentiment is at an extreme high; such phases have often come near market tops |

**Change line.** “▲ or ▼ {change, 1 decimal} since {previous trading date}” in the Market Health red (down) and green (up) monospace style, e.g. “▼ 3.4 since 2026-12-17”.

## History chart and markers

The history chart puts Nifty 500 above the Health Score on one date axis, with a “top” marker for every Extreme Greed episode and a “bottom” marker for every Extreme Fear episode.

- Upper panel: Nifty 500 close as a line with a light fill.
- Lower panel: Health Score line with dotted lines at 70 and 30. Parts above 70 are dark teal, below 30 red, the rest blue.
- Markers: dark teal “topped out” and red “bottomed out” dots on the Nifty 500 line, joined to the score panel by a dotted line.
- Ranges 1M, 6M, 1Y, 3Y, All. Tap or hover shows date, Nifty 500 close, score and zone.

**Marker rule**

1. Find runs of consecutive trading days with the score above 70 (greed) or below 30 (fear).
2. Merge two runs of the same type when 5 or fewer trading days separate them.
3. The marker date is the day of the highest score in a greed run, or the lowest in a fear run.
4. Plot it at that day’s Nifty 500 close.
5. Rebuild all markers after each daily run, since an open run’s peak can still move.

Markers are drawn after the fact; the chart carries a note that past patterns do not predict future moves.

## Support and resistance

For every tracked instrument, the app shows up to two support and two resistance levels for the coming sessions. A level is shown only if levels of its kind held at least 70% of the time in our own walk-forward backtest on that instrument. Each level shows its measured hold rate and number of past tests.

No single published method holds 70% everywhere, and a high rate of price touching a level is not the same as the level holding. So the 70% bar is applied to measured results, instrument by instrument, rather than to a method’s reputation. The approach builds on research showing that levels with more past bounces are more likely to bounce again, and that the effect fades with time ([Chung and Bellotti, 2021](https://arxiv.org/abs/2101.07410); [Osler, 2000](https://www.newyorkfed.org/research/epr/00v06n2/0007osle)).

**Instruments (v1, daily timeframe)**

| Group | Instruments | Price series |
| --- | --- | --- |
| NSE indices (all) | Every index in NSE’s daily index close file (ind\_close\_all): broad market, sectoral, thematic and strategy indices. A new index is added automatically the first evening it appears in the file | Index daily open, high, low, close from that file |
| MCX | Gold, Silver, Crude Oil, Natural Gas, Copper | Near-month futures, back-adjusted at each roll |
| Global | S&P 500, Nasdaq 100, Dow Jones Industrial Average; FTSE 100, DAX, Nikkei 225, Hang Seng by config | Index daily OHLC |

Instruments live in a config table (code, name, group, exchange, calendar, tick size, currency). NSE indices are registered automatically from the index close file each evening, with NSE’s own name and a group (Broad, Sectoral, Thematic, Strategy); an admin can hide an index from the picker without deleting its history. MCX and global instruments are added by config, with no code change. An index is skipped on a day its row has no high or low, because ATR needs both. With fewer than 60 trading days of history an index shows no levels; from 60 to 249 days it uses the bars it has, and its hold rates come from the pooled NSE index class until its own buckets reach 30 tests. Index close history is backfilled for at least 5 years (10 where NSE has it).

**Step 1: candidate levels** (from data up to the latest close only)

1. Swing levels: a swing high is a bar whose high is above the highs of the 5 bars on each side; swing lows mirror it. Use the last 250 bars and only confirmed swings. Cluster swings within 0.5 × ATR(14); the level is the cluster’s average, and its touch count is the number of swings in it.
2. Floor pivots from the last session: P = (H + L + C) ÷ 3; R1 = 2P − L; S1 = 2P − H; R2 = P + (H − L); S2 = P − (H − L).
3. Prior-period extremes: last week’s and last month’s high and low.

A candidate below the last close is support; above it is resistance.

**Step 2: what counts as a hold** (ATR-based, so one rule fits indices, metals and energy)

- A test of support happens when a bar’s low comes within 0.25 × ATR of the level after the previous close was above that band.
- The test holds if, within 10 sessions, a close reaches 1 × ATR above the level before any close goes 0.5 × ATR below it. If price breaks first, or neither happens in 10 sessions, the test fails.
- Resistance mirrors this. Hold rate = holds ÷ tests.

**Step 3: walk-forward calibration**

- Replay at least 5 years per instrument (10 where data exists). Each day, build levels from data up to that day only, then record every later test and its outcome.
- Group results into buckets: candidate kind, touch count (1, 2, 3, 4+), sessions since last touch (up to 20, 21–60, over 60) and distance from the close (under 1, 1–2, over 2 ATR).
- Use the instrument’s own bucket rate when it has at least 30 tests; otherwise pool the asset class (NSE indices, MCX, global).
- Recalibrate monthly and version each calibration table.

**Step 4: what is shown**

- Only levels whose bucket hold rate is at least 70% with at least 30 tests.
- The two nearest qualifying supports below and resistances above the last close. Levels closer than 0.5 × ATR to each other merge into one.
- Each level: price, distance from the last close in %, hold rate, number of tests and kind (swing, pivot, prior week or month).
- If no level qualifies on a side, the card says so instead of lowering the bar.
- Levels are recalculated after each instrument’s own close (NSE, MCX evening session, US close the next IST morning).

The backtest must not use future data, and it must count every test, not only the bounces a chart makes obvious afterwards.

## Sector Strength: Sector Outlook

Every trading evening the Sector Outlook ranks NSE sectors by how their typical stock is doing against the typical NSE stock, sorts them into four stages, and tracks how often that ranking was right before. Its main use is as a second check on a stock pick: a dip inside a sector that is ahead of the market and gaining.

**Data**

- The NSE daily bhavcopy with delivery: one file per trading day listing every stock’s close, previous close, traded value and delivery %. Prices come from the daily equity bhavcopy load; delivery % comes from the NSE delivery file, downloaded daily by the data loader on the server; an admin can also upload it straight into the database (Data Warehouse → Market Data Upload & Backfill) as a fallback. The Sector Outlook makes no downloads of its own.
- Returns are chained from NSE’s previous close, which NSE adjusts on the ex-date, so splits and bonuses do not show as crashes.
- Counted stocks: series EQ, BE and BZ; price at least Rs 10; average traded value at least Rs 50 lakh a day over 20 sessions. Thinly traded stocks are listed but not counted.
- Sectors follow NSE’s industry classification, ranked at NSE’s Industry level. An admin uploads the classification file. A sector needs at least 5 liquid stocks to be ranked.
- About 250 trading days of history are needed before the first ranking.

**The five signals** (each sector’s median stock versus the median NSE stock, every trading day)

| Signal | What it measures | Why it matters |
| --- | --- | --- |
| Strength | (1-month return + 3-month return) ÷ 2, minus the market’s, in percentage points | Is the sector ahead of or behind the market? |
| Momentum | Change in strength over the last 5 trading days | Is that lead growing or shrinking now? |
| Breadth | % of the sector’s stocks above their 50-day average, and its 5-day change | Is the move broad, or driven by a few stocks? |
| Volume | 5-day average traded value ÷ 50-day average | Is money coming into the sector? |
| Delivery | 5-day average delivery % minus the 50-day average | Are buyers taking delivery or only trading intraday? |

Each signal is ranked 0–100 against the other sectors and combined with fixed weights chosen in advance, not tuned to past data:

| Score | Momentum | Strength | Breadth | Breadth change | Volume | Delivery |
| --- | --- | --- | --- | --- | --- | --- |
| Next week | 25% | 15% | 15% | 15% | 15% | 15% |
| Next month | 20% | 30% | 20% | 10% | 10% | 10% |

**Track record (must be shown on the page)**

- Every past day is scored using only data known that day, then checked against what each sector did over the next 5 and 20 trading days. A sector beats the market when its median stock outperforms the median NSE stock.
- The page shows: how often the top 3 sectors beat the market, the chance rate for any sector, the average edge of the top 3 and bottom 3, how often Emerging beat the market, and the number of days tested.
- Each day’s ranking is saved and graded after 5 and 20 sessions, building a live record alongside the back-test.
- Results so far show only a small edge for the next week and almost none for the next month. The page must say plainly that the ranking is a filter, not a buy signal.

**Strategy fit:** picks entered in Stock Upload → Eligible Stock → Stock Picks are grouped by the stage their sector had the session before each pick, with win rate, average and median return and days held per stage. All results on these pages are the app’s own measurements; no figures from other systems are shown.

**Stages**

*Diagram: A stage is: ahead of the market or not, and gaining or losing ground (Sector stages · strength across, momentum up)*

Emerging · Behind the market, but catching up · Watch list, not yet confirmed\
Leading · Ahead of the market and still gaining · Strongest group to study\
Lagging · Behind the market and falling further · Weakest group\
Weakening · Still ahead, but the lead shrank · Still an uptrend\
Momentum: lead growing\
lead shrinking\
Strength 0 or below: behind the market\
Strength above 0: ahead of the market

The rotation chart uses the same layout: right is ahead of the market, up is a growing lead. “Ahead of market” means Leading plus Weakening. Emerging uses only 5 days of momentum, so a sector can flip between Emerging and Lagging from week to week.

## Screen requirements

These screens reuse the Market Health components: white cards with a header rule, the half-circle gauge, ladder rows, stat cards with sparklines and the points breakdown. Responsive web, light and dark themes.

### Home → Market Health Checkup

1. Health Score card (replaces the old card)
2. This week
3. Score factors (six stat cards)
4. Score breakdown (replaces the old breakdown)
5. Score history
6. Moving-average ladder and breadth stat cards (existing, unchanged)
7. Support & resistance
8. Sector Strength teaser: top 3 sectors for the next week with their stage, linking to the Sector Strength menu (replaces the old Sectors card)
9. Disclaimer

| Block | Content |
| --- | --- |
| Health Score card | Title, change line, gauge, value to 1 decimal, zone line (“Greed zone · greed is building”), guidance line starting “Illustrative reading, not advice:”, disclosure “How to read the zones” |
| This week | Rows Mon–Fri: day, bar of score ÷ 100, score, ▲/▼ change; holidays show “Holiday” |
| Score factors | FII ACTIVITY, VOLATILITY & SKEW, MOMENTUM, MARKET BREADTH, PRICE STRENGTH, GOLD DEMAND: factor score, raw value, 20-day sparkline, border in the zone colour |
| Score breakdown | Each factor’s score ÷ 6 out of 16.7; total equals the Health Score |
| Score history | Nifty 500 vs Health Score with markers and range chips |
| Support & resistance | Tabs NSE, MCX, Global; searchable instrument picker (the NSE tab lists every NSE index, grouped Broad, Sectoral, Thematic, Strategy; Nifty 50 by default); two resistances above and two supports below the last close, each with price, distance %, hold rate, tests and kind |

Gauge: 180°, needle angle from straight up = −90° + 1.8° × score; bands 0–30 red, 30–50 pink, 50–70 light teal, 70–100 dark teal.

### Sector Strength

1. Header: as-of date, stage legend, and a Recalculate button visible to admins only
2. Rotation chart
3. Watch list: top 5 for the next week, and sectors in Emerging
4. All sectors table
5. Sector detail (opens on tapping a sector)
6. Track record
7. Strategy fit (from Stock Upload → Eligible Stock → Stock Picks; Super Admin and granted users)
8. Disclaimer

| Block | Content |
| --- | --- |
| Rotation chart | Each sector as a dot: x = strength (right = ahead of the market), y = momentum (up = lead growing); four labelled quadrants; dot colour = stage; optional 5-day trail; tap opens the detail |
| Watch list | Rank, sector, stage chip, next-week score |
| All sectors table | Rank, sector, stage, next-week and next-month score, 1-month and 3-month return vs market, breadth % and 5-day change, volume ×, delivery change, liquid stock count; every column sortable |
| Sector detail | The five signals with value and rank; strongest stocks; full stock list with “Illiquid, not counted” tags |
| Track record | Top 3 hit rate vs chance for next week and next month, average edge of top 3 and bottom 3, Emerging hit rate, days tested, and the sentence “The ranking is a filter, not a buy signal” |
| Strategy fit | Picks grouped by their sector’s stage the session before the pick: count, win rate, average and median return, days held |

Stage colours, from the Market Health palette: Leading dark teal, Weakening light teal, Emerging amber, Lagging red.

**Sector stage on stock picks:** the Stock Picks list has a Stock Outlook column (sortable, strongest first) and an “Ahead of market” filter (Leading + Weakening). Admin and users granted SECTOR\_ACTION\_LABELS see the action labels from the Roles and access table; everyone else sees the neutral labels.

**Disclaimers** (always shown, text served by the API)

- Under the Health Score, Support & resistance and Sector Strength cards: “Not a buy or sell call. For information only.”
- Page footer on the Home section and the Sector Strength page: “Investments in the securities market are subject to market risks. Read all related documents carefully before investing.”

### Stock Upload → Eligible Stock → Stock Picks

Eligible Stock is a new sub-menu of Stock Upload with two tabs. **Eligible Stock 0–5%** is the existing section, moved here with no change to its eligibility conditions or results; it gains one new column, Stock Outlook (below). **Stock Picks** is the new tab described below. A user who cannot see Stock Picks sees only the first tab.

**Stock Outlook column (Eligible Stock 0–5%).** Shows the sector strength of each listed stock’s NSE Industry, so the list can be read against the sector trend. The column only adds information: which stocks appear, their order and every existing column stay exactly as they are today.

1. **Existing conditions first.** Before the column is added, the current conditions that put a stock in Eligible Stock 0–5% are read from the code and written down in the build plan, with a regression test that the list is the same before and after.
2. **What it shows:** the stage chip and Week rank out of all ranked Industries (for example “Leading · #1 of 42”), with the Industry name under it.
3. **Which day:** the latest completed Sector Strength run on or before the list’s date. If tonight’s run has not finished, the previous run is used and the header says so (“Stock Outlook · as of 18 Dec”).
4. **Wording by role:** Admin and users granted SECTOR\_ACTION\_LABELS also see the action label (Confirmed, Watch, Skip, Unconfirmed) from the Roles and access table; everyone else sees the neutral wording only.
5. **Not ranked:** the stock has no Industry, or its Industry has fewer than 5 counted stocks. A thinly traded stock in a ranked Industry still shows its Industry’s outlook, marked “stock not counted”.
6. **Sort and filter:** sortable (Leading, Weakening, Emerging, Lagging, Not ranked; by rank within a stage); filters by stage and “Ahead of market”. The default sort of the list does not change.
7. **Details:** tap or hover shows Strength, Momentum and Breadth, and links to that Industry on the Sector Strength page.
8. The line “Not a buy or sell call. For information only.” sits under the list.

The Stock Picks tab uses the same column name, Stock Outlook, for its saved stage and rank from the session before each run date.

Visible only to the Super Admin and users the Super Admin grants STOCK\_PICKS. Picks are shared: everyone with access sees the same list. All results shown here are measured from these picks.

**Upload template** (CSV or Excel, one row per pick)

| Column | Required | Notes |
| --- | --- | --- |
| symbol | Yes | NSE symbol; must exist in the equity bhavcopy |
| run\_date | Yes | Date the stock was picked; must be a trading day |
| strategy | No | For example RSI 45; RSI 45 if blank |
| market\_cap | No | Largecap, Midcap or Smallcap; filled from the market-cap list if blank |
| volume\_prediction | No | For example Go Long; shown as uploaded |

Everything else is computed by the app from the bhavcopy and delivery data, so it cannot be mistyped. The same symbol, run date and strategy cannot be uploaded twice; bad rows are listed with the reason and the rest of the file still loads.

**Pick list columns:** #, Symbol, Run Date, Market Cap, Sector (NSE Industry), Stock Outlook (the Industry’s stage with next-week rank, from the session before the run date, saved and never changed), Volume (run-date traded quantity, shown in L or K), Delivery % (run date, with a small bar), Volume Prediction with the volume ratio (5-day ÷ 50-day average, e.g. 1.30× vol), RSI (14) on the run date, SMA (60) with the close’s % distance from it, and % Return. Sortable by any column; Stock Outlook sorts strongest first. Filters: strategy, run-date range, sector stage, “Ahead of market”.

**22-working-day rule**

- Entry price is the close on the run date; no exit price is entered.
- A pick stays open for 22 trading days after its run date. While open, % Return uses the latest close and days held counts the trading days so far.
- On the 22nd trading day the pick closes automatically at that day’s close. Its return and days held are then fixed.
- A pick counts as up (a win) when its return is 0% or more.

**Since run date, by sector stage:** one chip per stage (Leading, Weakening, Emerging, Lagging, Not ranked) showing picks, % up and average return, the average in green or red.

**Strategy fit card**

- Headline built from the data, e.g. “Picks entered when the sector was ahead of the market won X% of the time (avg Y%), against Z% when it was behind.”
- Table by stage at entry: trades, win rate with a bar, average return, median return, average days held; an Unknown row for picks before stage history starts; an All trades total.
- Side panels: ahead of vs behind the market (Leading + Weakening against Emerging + Lagging), and by sector rank at entry (1–10, 11–25, 26 or lower), each with win %, average and number of trades.
- Footnote explaining the 22-trading-day horizon, that open picks use the latest close, and that a win is 0% or more.
- A “Show every pick with its stage” button opens the full list.

### Data Warehouse → Market Data Upload & Backfill

A new page inside the existing Data Warehouse section, using its layout, menu and access rules. Visible to Super Admin and Admin only. The page also shows the status of tonight’s 8:50 PM fetch for each of the five files.

- **Delivery file:** upload one or many NSE delivery files (sec\_bhavdata\_full\_DDMMYYYY.csv, or a ZIP of them) straight into the database. The trade date comes from the file’s DATE1 column and must match the file name; that date’s rows are replaced in one transaction. Each file shows its result (rows loaded, rejected lines). Uploading the latest date starts the Sector Strength run; uploading older dates rebuilds sector history from the earliest uploaded date.
- **Industry classification:** upload NSE’s classification as CSV with symbol, ISIN, company, macro-economic sector, sector, industry and basic industry. It replaces the active list and keeps earlier versions with their effective date. The page lists traded symbols that have no classification, because those stocks cannot be ranked.
- **Backfill:** pick a date range and the files to fetch (equity bhavcopy, F&O bhavcopy, index close, participant OI, delivery), with “skip dates already loaded” on by default. The page shows the trading days and files the job will cover before it starts. Each job lists its progress in days, its status (Running, Done with gaps, Stopped) and a Pause, Resume or Retry gaps button. It uses the same backfill job as the admin API.
- **Upload history:** who uploaded what and when, with the result of each file.

## Backend, API and data model

Two daily batch jobs write to the database; the page reads cached, read-only endpoints. Full detail is in the HLD and LLD.

| Table | Key | Holds |
| --- | --- | --- |
| hs\_raw\_inputs | trade\_date | FII long and short, India VIX, skew, nifty500\_close, advances, declines and their volumes, % near 52-week high and low, gold price |
| hs\_factor\_daily | trade\_date, factor\_code | Raw value, 45-day mean and SD, z, score |
| hs\_daily | trade\_date | Score, zone, came-from zone, trajectory, nifty500\_close, provisional flag |
| hs\_markers | episode\_start, type | Top or bottom, marker date, score, nifty500\_close |
| instruments | code | Group, exchange, calendar, currency, tick size, active flag |
| price\_daily | instrument, trade\_date | Open, high, low, close, volume |
| sr\_calibration | version, asset class or instrument, bucket | Tests, holds, hold rate |
| sr\_levels | instrument, trade\_date, rank | Side, price, kind, touches, hold rate, tests |
| sector\_signal\_daily | trade\_date, sector | Five signals and their ranks, next-week and next-month scores, stage, rank, liquid stock count |
| sector\_outlook\_snapshot | trade\_date, sector | Stage and ranks as published that evening, graded after 5 and 20 sessions |
| sector\_track\_record | as\_of\_date, horizon | Back-test and live hit rates, average edges, days tested |
| stock\_pick | pick id | Uploaded picks (symbol, pick date, strategy, entry, exit) plus sector, stage, rank and outlook date saved at upload and never changed |
| industry\_classification | symbol, effective\_from | ISIN, company, macro-economic sector, sector, industry, basic industry; earlier versions kept |
| user\_permission | user\_id, permission | SECTOR\_ACTION\_LABELS or STOCK\_PICKS, granted by, granted at; removals and grants also written to an audit log |
| upload\_log | upload\_id | Who uploaded which file, type, trade date, rows loaded, rejected lines, result |

| Endpoint | Returns |
| --- | --- |
| GET /v1/health-score/current | Score, zone, trajectory, change, six factor scores |
| GET /v1/health-score/week | Five day rows |
| GET /v1/health-score/history | Daily series with Nifty 500 close, plus markers |
| GET /v1/levels/instruments | Instruments grouped as NSE, MCX, Global |
| GET /v1/levels/{instrument} | Last close and date, up to two supports and two resistances with hold rate and tests |
| GET /v1/sectors/outlook | Latest ranking: every sector with signals, stage, scores and ranks |
| GET /v1/sectors/{sector} | Signals, strongest stocks and the full stock list |
| GET /v1/sectors/track-record | Back-test and live hit rates |
| GET /v1/sectors/strategy-fit | The user’s picks grouped by sector stage |
| POST /api/admin/sectors/recalculate | Recompute today’s outlook (admin only) |
| POST /api/stock-picks/upload, GET /api/stock-picks, GET /api/stock-picks/results | Upload picks, list them with sector stage, results by stage (STOCK\_PICKS permission) |
| POST /api/admin/uploads/delivery, POST /api/admin/uploads/industry-classification | Upload delivery files or the classification straight into the database (Admin) |
| PUT /api/admin/users/{id}/permissions | Grant or remove SECTOR\_ACTION\_LABELS and STOCK\_PICKS (Super Admin only) |

## Scheduling, edge cases and non-functional requirements

The Health Score publishes once per NSE trading day by 21:00 IST. Support and resistance runs once per instrument after that instrument’s own close.

| Job | Start (IST) | Publish by |
| --- | --- | --- |
| Health Score | 19:30, after NSE end-of-day files | 21:00 |
| Levels: NSE indices | 18:00 | 19:00 |
| Levels: MCX | 00:00, after the evening session | 01:00 |
| Levels: US and other global indices | 04:00, after the US close | 06:00 |
| Sector Strength | Right after the 20:50 data load finishes | 21:15 |

- Retries every 15 minutes until a cut-off (Health Score 23:00). A missing Health Score input after the cut-off gives a provisional score from at least 5 factors, badged and replaced when the data arrives.
- Holidays come from each exchange’s calendar; windows count trading days only.
- MCX futures are back-adjusted at each contract roll so old swing levels stay on the same price scale.
- Global prices stay in their own currency; nothing is converted to INR.
- Methodology and calibration tables are versioned; a change triggers a full recompute.
- API p95 under 200 ms from cache; responses cached until the next publish.
- Alerts on job failure, late publish, missing source files and outlier inputs.
- Tests: unit tests per factor and per level rule, the 57.86 golden case, zone edges, and a walk-forward backtest before launch.

## Compliance, licensing and risks

The first three rows need sign-off from legal and compliance before launch. This document flags them; it is not legal advice.

| Risk | Why it matters | Action |
| --- | --- | --- |
| Market data licences | Showing NSE, MCX and global index data in a commercial app usually needs a licence from each exchange or index provider, or a licensed vendor | Confirm terms for NSE, MCX and each global index before launch |
| Advice wording | Zone messages and support and resistance levels may be read as recommendations under SEBI rules | Show “Not a buy or sell call” under both cards and the market-risk line in the footer, keep the page disclaimer, and have compliance review all copy |
| Hold rates read as promises | A 70% past hold rate does not mean a level will hold next time | Label rates as measured on past data; show the number of tests |
| Backtest bias | Levels and markers judged with hindsight look better than they trade | Walk-forward only, count every test, recalibrate monthly |
| Score meaning change | Users of the old Health score expect high = good | Explain the change in the zone guide and in a one-time notice |
| Sector stage on stock picks | Labels like Confirmed or Skip read as buy or sell calls | Regular users see neutral labels; action labels only for Admins and users the Super Admin grants, with every grant logged; keep the track record and disclaimers next to them |

## Production readiness and testing

No function is called complete until it has been tested and meets the production standards below. Testing happens while each function is built, not after the whole build.

**Definition of done, for every function**

- Code reviewed; unit and integration tests written and passing.
- Its acceptance criteria met on staging with real NSE data.
- Logs, metrics and alerts in place; errors handled with clear messages.
- Documentation and configuration updated.

| Test level | What is tested | Pass bar |
| --- | --- | --- |
| Unit | Health Score factors and zones, ATR and swing levels, sector signals and stages, RSI (14), SMA (60), 22-day returns, all file parsers, URL builder | At least 80% line coverage on calculation and parsing code; every golden case matches |
| Integration | Jobs against PostgreSQL and a fake NSE server returning 200, 404, 403, HTML pages and timeouts | All scenarios pass, no duplicate rows |
| API and access | Every endpoint called as Super Admin, Admin, granted user and regular user | Expected data or 403; regular users never receive action labels |
| End-to-end UI | Home section, Sector Strength, Stock Picks, Data Warehouse upload and backfill, light and dark, phone and desktop, Chrome, Safari and Firefox | All key journeys pass |
| Data accuracy | Loaded rows against file line counts; prices and index values against NSE for 10 sample dates | Exact match |
| Performance | API at 50 concurrent users; daily jobs; one-year backfill | API p95 under 200 ms; jobs inside their windows; backfill time recorded |
| Security | Auth on every admin and upload endpoint; upload checks (type, size, ZIP bombs); SQL injection; secrets; HTTPS | No critical or high findings |
| Resilience | NSE down, file late, database restart, server restart at 20:55 | Jobs recover by themselves with correct statuses |
| User acceptance | Super Admin and one granted user check real trading days | Signed off |

**Environments:** development, staging (same OS, Java and PostgreSQL versions as production, real NSE data) and production. Staging runs the daily jobs for 10 consecutive trading days and its results are compared before go-live.

**Production standards**

- Configuration and secrets come from the environment; no passwords, tokens or URLs in code.
- HTTPS on a domain; admin and upload endpoints always require authentication.
- Every job is idempotent, logged, and alerts on failure by email or Telegram.
- Database changes go through versioned migrations; daily backups with a restore tested every month.
- A health-check endpoint and a monitoring dashboard for job status and API latency.
- Rollback: the previous release can be redeployed within 15 minutes, and migrations stay backward compatible.
- Users never see stack traces; uploads report problems row by row.

**Release checklist** (all ticked before go-live): tests green in the build pipeline; staging run clean for 10 trading days; backups and restore verified; alerts tested; compliance review of all labels and disclaimers done; Super Admin sign-off.

## Acceptance criteria and open questions

Both features are done when these checks pass on a 5-year backfill and on 20 consecutive live trading days.

- [ ] Given the worked-example inputs, the engine returns 57.86, shown as 57.9, zone Greed.
- [ ] Zone edges: 29.9 Extreme Fear; 30.0 and 49.9 Fear; 50.0 and 70.0 Greed; 70.1 Extreme Greed.
- [ ] Needle angle from straight up: 0 gives −90°, 57.9 gives +14.2°, 100 gives +90°.
- [ ] Health Score published by 21:00 IST on at least 95% of trading days.
- [ ] Every shown level has a bucket hold rate of at least 70% from at least 30 tests, and the card shows both numbers.
- [ ] A rerun of the backtest on the same data and calibration version gives identical levels and rates.
- [ ] When no level qualifies on a side, the card says so and shows nothing on that side.
- [ ] Each instrument’s levels are published within its window in the scheduling table.
- [ ] Both disclaimer lines are visible on every load, in both themes, and cannot be hidden by a missing API field.
- [ ] Home shows the Market Health Checkup section; Sector Strength is its own menu; Stock Upload → Eligible Stock holds Eligible Stock 0–5% and Stock Picks; Data Warehouse holds Market Data Upload & Backfill. Each page has its own URL.
- [ ] Sector Outlook ranks only sectors with at least 5 liquid stocks, and a rerun on the same data gives the same ranks and stages.
- [ ] The sector back-test uses only data known on each day: run on shuffled prices, the top-3 hit rate stays near chance.
- [ ] A regular user never receives action labels from the API, even by calling it directly; an Admin and a granted user do.
- [ ] Only the Super Admin can grant or remove permissions, and each change appears in the audit log.
- [ ] An uploaded delivery file whose DATE1 differs from its file name is rejected; a valid one replaces that date’s rows and starts the Sector Strength run.
- [ ] A Stock Picks upload with bad rows loads the good rows, lists the bad ones with reasons, and saves each pick’s sector stage from the session before its pick date.
- [ ] Support and resistance covers every index in NSE’s daily index close file; a new index appears in the picker the evening after it first shows in the file, and each index with enough history shows only levels that pass the 70% and 30-test gate.
- [ ] Eligible Stock 0–5% returns the same stocks, in the same order, before and after the change; the only difference is the new Stock Outlook column.
- [ ] Stock Outlook shows each stock’s Industry stage and Week rank from the latest completed Sector Strength run, with action labels only for Admins and granted users.
- [ ] A pick closes automatically at the close of its 22nd trading day after the run date, and its return and days held stay fixed afterwards.
- [ ] Pick list columns, the stage strip and the Strategy fit card match the specification, and an Admin without STOCK\_PICKS gets 403 from the Stock Picks API.

**Open questions**

- Normal-curve or linear mapping for the Health Score? Decide on the backtest.
- Skew definition: 25-delta or a fixed ±5% strike distance?
- Data vendors and licence costs for NSE, MCX and global indices.
- Gauge colours: keep position-based colours, or show Extreme Greed in a caution colour?
- Should the 70% gate also require a statistical floor (for example, the lower bound of a 90% confidence interval above 60%)?
- Intraday levels (5- or 15-minute) for v2?
- Which extra global indices beyond the US three go live first?
