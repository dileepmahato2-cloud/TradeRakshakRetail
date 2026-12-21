# Screen — Charts (`/chart`)

Component `frontend/src/app/features/chart/chart.component.ts` (3,191 lines).
Library: `lightweight-charts` 5.4.0.

| | |
| --- | --- |
| **Objective** | Show stored broker candles for one instrument with indicators, saved layouts, drawings and rule markers, for study. |
| **Roles** | Any login holding `chart.view`. Editing indicators needs `chart_indicator.view`; saving a layout `chart_layout.edit`; saving a drawing `chart_drawing.edit`; the builder `chart_builder.edit`. |
| **Permission (route)** | `chart.view` |
| **Business logic** | **Unchanged.** Indicator formulas come from the one shared module (`ScanIndicators` / the rule engine), not from this screen. |

## API dependencies

| Method | Address | Needs |
| --- | --- | --- |
| GET | `/api/chart/meta` | `chart.view` |
| GET | `/api/chart/symbols` | `chart.view` |
| GET | `/api/chart/bars` | `chart.view` |
| GET, POST, DELETE | `/api/chart/watchlist` | `chart.view` |
| GET | `/api/chart/indicators` | `chart.view` + `chart_indicator.view` |
| GET, POST, PUT, DELETE | `/api/chart/layouts` | `chart.view` (+ `chart_layout.edit` to write) |
| GET, PUT | `/api/chart/drawings` | `chart.view` (+ `chart_drawing.edit` to write) |
| GET | `/api/chart/builder` | `chart.view` + (`chart_indicator.view` \| `chart_builder.edit`) |
| GET | `/api/rules/strategies`, `/api/rules/markers`, `/api/rules/markers/order` | rule-marker overlay |

Database: `chart_layout`, `chart_drawing` (V116, V118); candles from the stored broker tables.

## Changed in Phase 5

| Item | Before | After |
| --- | --- | --- |
| On-chart TradingView mark | `attributionLogo: true` | `attributionLogo: false` |
| Attribution notice | Already in the footer, and stamped on the PNG export | Unchanged — it is what makes the switch licence-compliant |
| Palette | Theme-aware already (`colors()` reads `theme.applied()`) | Unchanged; codemod wrapped the remaining CSS |

Nothing else on this screen was touched. Every button, filter, timeframe, indicator, layout and
marker control is where it was.

## Open defect — prices do not update (brief, Charts §1)

**Root cause found.** The live feed exists and works: `LivePriceService` is a server-sent-events
stream at `GET /api/live-prices/stream`, already consumed by seven screens (`app.component`,
Dashboard, Stock Tracker, Tracker Dashboard, Trading, the sync banner, `realtime.service`).

**The chart never subscribes to it.** It fetches `GET /api/chart/bars` once and redraws only when
the symbol, timeframe or indicator set changes. There is no WebSocket, no `EventSource`, no poll.

So this is not missing infrastructure and needs no second data system — the chart has to be joined
to the feed the rest of the application already uses. That work (update the last candle in place,
start a new one on the interval boundary, last-price line, Live / Delayed / Market closed /
Disconnected chip, reconnect with back-off) is **not done** and is left for your go-ahead.

## Open gap — drawing tools (brief, Charts §3)

Present: `hline`, `vline`, `rect`, `fib`, `text` — **5 of the ~16** the brief lists.
Missing: trend line, ray, extended line, horizontal ray, parallel channel, Fibonacci extension,
long/short position, price range / measure, arrow, callout, brush.

Persistence is already built — `chart_drawing` and `GET`/`PUT /api/chart/drawings` exist — so new
tools would save through the mechanism that is there.

## Loading, empty and error states

19 loading branches, 80 error paths, 81 `aria-` attributes — the best-covered large screen in the
application. No change needed.

## Acceptance criteria

- No TradingView mark on the chart canvas; the notice and the link remain in the footer and on the
  exported PNG. **Verified in source; not seen rendered.**
- Every existing control behaves as before. **Not verified — the app does not boot here.**
