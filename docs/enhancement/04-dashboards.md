# Phase 4 — Dashboards (part 1: Market Health Checkup)

**Date:** 2026-12-20 · **Baseline tag:** `pre-ui-revamp` (`e21ef0c`)

Display only. No calculation, weight, threshold, regime rule or schedule was touched, and no
API contract changed.

## Defects from the brief, and what was done

| Brief's defect | Done |
| --- | --- |
| Two refresh buttons doing different work under the same word | Merged into one **Refresh**. Both handlers still run — `loadData` re-reads breadth and itself calls `loadHealth`, which recomputes the score. Nothing was removed, only the false choice. |
| New High / New Low shows a red `0.00` when both counts are 0 | Now grey **"No data"** with the reason: 52-week extremes need a year of daily candles. Zero highs *and* zero lows is missing data, not a reading of zero. The calculation is untouched. |
| Composite Trend disagreeing with the regime, unexplained | A **"Readings disagree"** note appears in place, computed in the browser from values already on the page. It says the trend follows one composite line while the regime weighs seven measures — neither reading is wrong. |
| No legend for colours | Legend added: favourable / mixed / weak / no-data, with the thresholds spelled out, so colour is never the only signal. |
| Truncated title | Heading is now **Market Health Checkup**, matching the approved menu rename. |
| No freshness indicator | **Live / Delayed / Stale** chip. Live is within the 70-minute recompute window; Delayed is past it; Stale means the reading describes an earlier session, which refreshing cannot fix. |

Also fixed, not in the brief's list: **Composite Trend and Composite RSI printed "BULLISH" and
"BEARISH"**, two words rule 1 forbids outright. They now read **Uptrend / Downtrend / Sideways**.
The stored value is unchanged — the mapping happens on the way to the screen — so
`market_health_history` and the daily-status CSV keep their existing vocabulary and nothing that
reads them has to change.

## A compliance conflict that needs your decision

Rule 1 says these words must never appear on a screen: Buy, Sell, Long, Short, Bull, Bullish,
Bear, Bearish, Target, Stop-loss, Entry, Exit, Signal. On this screen they still do, in places I
have deliberately **not** changed:

| Where | Text shown today |
| --- | --- |
| The regime headline, largest text on the page | `STRONG BUY MARKET`, `BUY MARKET`, `NO TRADE MARKET`, `SELL MARKET`, `STRONG SELL MARKET` |
| The action sentence beneath it | e.g. "Avoid new swing positions. **Reduce position size by 50%.**" — position-size advice, which rule 1 also forbids |
| Score explanation | "Score is 80+, but **Strong Buy** also needs: …" |
| Sector scanner cards | "Early **Bullish** Sectors", "Early **Bearish** Sectors", "**Bearish** Confirmed" |
| Sector table columns | "**Buy** / Hold / **Sell**", "**Bearish** %" |

Three reasons I stopped rather than renaming them:

1. **The regime labels are stored data.** `market_health_history.market_status` holds the literal
   string, and the Download-daily-status CSV exports it. Changing the source would alter stored
   records and a file people already keep.
2. **The brief reserves this for you.** "Any proposed change to bands or labels goes into the
   assessment report as a recommendation for my approval."
3. **The brief contradicts itself.** Its own description of the sectors table says the trend
   labels are "**Bearish Confirmation**, Early Weakness, Neutral, Improving", and its own menu
   tree lists "Trading **Signals**". So the forbidden list and the specification disagree, and
   guessing which one you meant is not mine to do.

A display-only mapping, exactly like the one now used for Composite Trend, would clear all of it
without touching a stored value or the CSV. Suggested wording, for your yes or no:

| Stored (unchanged) | Shown |
| --- | --- |
| `STRONG BUY MARKET` | Strongly favourable |
| `BUY MARKET` | Favourable |
| `NO TRADE MARKET` | No-trade conditions |
| `SELL MARKET` | Weak |
| `STRONG SELL MARKET` | Strongly weak |
| Early Bullish / Early Bearish / Bearish Confirmed | Early strength / Early weakness / Weakness confirmed |
| "Buy / Hold / Sell" column | "Strong / Neutral / Weak" |

The action sentence is a separate problem: "Reduce position size by 50%" is position-size
guidance whatever it is called, and the fix is to reword it at source, not to relabel it.

## Still to do in Phase 4

- Five-band regime ladder beside the gauge
- Sector table: sortable, heatmap toggle, filter by band
- Day-over-day change on each metric — needs a second reading per metric from
  `market_health_history`; worth checking whether the stored row already carries every component
- Role dashboards (Super Admin, Retail, Institute Admin, Facilitator, Student, Distributor) —
  **not started**

## Files touched

| Path | What |
| --- | --- |
| `frontend/src/app/features/market-breadth/market-breadth.component.ts` | Heading, merged refresh, freshness chip, NH/NL no-data state, conflict note, legend, compliant trend wording, styles |

## Verification

`tsc --noEmit` clean. `ng build --configuration production` clean, initial bundle **481.19 kB**
(+0.11 kB). Nothing was verified against a running instance: no database was reachable, so the
screen has not been seen with real values.
