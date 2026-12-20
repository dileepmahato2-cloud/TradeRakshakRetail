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

---

## The role dashboards (closing phase 4)

The brief asks for "each role dashboard". **Six of them were not built, and should not be** — one
already exists and serves every role.

`/home` is that page. Its own header comment calls it the role dashboard, and every block on it sits
behind the permission it needs, so a Student sees their paper account, an Institute Admin sees their
institute's figures, a Super Admin sees the platform's, and a Facilitator sees neither. The server
decides the scope, not the screen: `/api/home/summary` returns `platform`, `institute` or `own`
from the account itself. Building six copies would have been the duplication rule 6 forbids, and six
places for the same figure to drift.

### What was actually missing

Two of the seven roles had no Home at all.

V82 granted the `dashboard` module to RETAIL, STUDENT, INSTITUTE and FACILITATOR; V103 added ADMIN
and wrote down the intent that "every role opens on Home, administrators included". **STAFF
(Employee)** was seeded with `profile` and nothing else. **DISTRIBUTOR** was not in that list — it
was added as a role later and granted things one migration at a time, never this one. So both landed
on whatever happened to be their first menu item.

That also tied their landing page to `sort_order`, which V131 had just rewritten. Every other role
matches `/home` by name, so the order cannot move them; those two could be moved by it.

**V136** grants `dashboard.view` to both. It opens nothing that was closed:

- the `/home` **route** is already `perm: ''` — any login could always reach it by typing the
  address;
- `/api/home/summary` decides its own scope from the account, so an Employee sees their own figures,
  not the platform's;
- `dashboard.view` guards nothing else — it appears once in `endpoints.txt`, for that one address.

For a role with few permissions Home is still a real page rather than an empty one: the "Go to"
block is ungated and lists every screen that login actually holds.

### A correction

I wrote earlier in this phase that `home` had `for_admin = FALSE` and that administrators therefore
could not reach it. That was wrong, and wrong the same way the phase 1 menu inventory was wrong: I
read V82's `INSERT` without replaying V103's `UPDATE`, which sets `for_admin = TRUE`. Administrators
have landed on Home since V103.
