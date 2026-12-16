# TradeRakshak Strategy Builder – web UI (Phases 1–3)

A no-code strategy builder and backtester, built from the Strategy Builder functional
specification and its HLD & LLD. This is a fresh, standalone module: it does not depend on
any earlier TradeRakshak screens or APIs.

## What works

| Area | Spec section | Status |
| --- | --- | --- |
| Menu with sub-menus: Create Strategy (5 steps), My Strategies (All / Drafts / Saved / Backtested / Paper / Watchlist / Archived), Backtest (New / Run history / Latest results / Compare runs), Optimize (New / Latest results), Paper Trading (Live signal monitor / active sessions / All sessions). Sidebar on wide screens (≥1000px), menu bar with drop-downs on medium screens, drawer on phones | 3 | Done |
| 5-step wizard with autosaved draft | 4 | Done |
| Condition builder: 40+ indicators/fields, 11 operators, timeframe, candle reference, offset, nested AND/OR groups (depth 3), reorder, duplicate, enable/disable, delete, live logic preview, inline validation | 4.2, 9.1, 9.2 | Done |
| Entry rules: next-open / signal-close timing, market / limit / stop, slippage cap, re-entry | 4.3 | Done |
| Exit rules: stop-loss, target (% / ATR / price), trailing stop, max holding, indicator exit, opposite signal | 4.4 | Done (time and end-of-session exits apply to intraday data only) |
| My Strategies: search, status filter, edit, duplicate, versions with compare and restore, archive, delete drafts, JSON export | 5 | Done |
| Backtest: date range, data-coverage check per symbol, capital and sizing (4 methods), risk limits, charges template, slippage, same-candle rule | 6.1, 6.2 | Done |
| Engine: six-step per-candle loop, no look-ahead, exchange calendar, gaps through stops, repeatable runs | 6.3 | Done |
| Results: metric cards, equity and drawdown chart, all Section 9.3 metrics, trade ledger with filters, sorting, paging, row detail, CSV export, settings used and engine log | 6.4, 6.5 | Done |
| Notifications: bell inbox (persisted, unread count, filters, per-topic preferences), toasts with actions (View results, Undo), optional browser alert when a backtest finishes in the background | – | Done |
| AND / OR: a connector between every two rows that can be set on its own, "Join all with" shortcut, bracket groups ( ), AND-before-OR rule shown in the builder, plain-language "Buy when…" summary; older strategies load unchanged | 4.2, 6 | Done |
| Crossovers: smart partner on the right side, 17 one-click templates, plain-language explanation per row, same-indicator check (V25) | 4.2, 9.2 | Done |
| Custom formulas: + − × ÷ and brackets over any field or indicator, e.g. `(Close - EMA(20)) / ATR(14)`, with live parsing and errors (V26) | 4.8 | Done |
| Strategy watchlist (★) | 15 | Done |
| **Optimize**: up to 3 parameters with from/to/step, combination count before running (limit 200), in-sample/out-of-sample split or anchored walk-forward, ranking on several metrics (robustness score = average rank of OOS return, OOS profit factor, OOS drawdown and IS→OOS stability), overfitting and small-sample flags, save a variant as a new strategy | 14 | Done |
| **Compare runs**: 2–4 completed backtests, overlaid cumulative return and metrics side by side with the best value marked | 15, Phase 3 | Done |
| **Paper trading**: start from a backtested version, candle-by-candle sessions with simulated fills, open positions, waiting orders, signal log with condition values, closed trades, paper vs backtest comparison, pause/resume/stop, 3 active sessions per plan; strategy status becomes Paper trading | 16 | Done |
| **Live signal monitor**: latest signals across active sessions, feed-health status per session, automatic pause when the feed is stale for more than 2 candles (with a "simulate outage" control), notifications on fills and stale feeds | 16 | Done |
| Live broker orders | 16 | Not built by design: shown as "Not enabled" (needs separate permission, risk limits and audit logs) |
| Validation codes V01–V26 | 10.1 | Done |

## Add it to your existing application

See **INTEGRATION.md**: one command copies the module into a React, Next.js, Angular or
PHP/HTML app on a new git branch, moves the old Strategy Builder to a backup folder, and the
module then uses your existing theme colours, font and dark mode.

```bash
npm install && npm run build:embed
./scripts/integrate.sh --app ../traderakshak-web --type react --replace src/pages/StrategyBuilder --dry-run
```

## Run it

```bash
npm install
npm run dev        # http://localhost:5173
npm test           # 31 unit and integration tests
npm run build      # production build to dist/
npm run build:single  # one self-contained HTML file in dist-single/
npm run build:embed   # bundles for embedding: dist-embed/react and dist-embed/script
```

## Project layout (maps to LLD modules)

```
src/types/          Strategy definition, backtest and catalog types (spec Section 8 JSON)
src/core/           Pure library: indicators, conditions (tree + evaluator), timeframes,
                    execution (charges, slippage), metrics, validation, defaults
src/engine/         BacktestRunner (six-step loop) and optimiser (ranges, IS/OOS, walk-forward)
src/data/           Demo market data provider and Data service (coverage, ranges, loading)
src/api/            API client (mock, follows Section 8 endpoints), optimisation jobs, paper sessions, events, storage
src/notifications/  Notification store, toasts, backtest notifier
src/store/          Router, app data store, wizard/editor store
src/ui/             Screens, wizard steps, condition builder, components, CSS
tests/              Engine, look-ahead, metrics, validation and API tests
```

## Going to production

1. **Backend.** Every method in `src/api/client.ts` names the endpoint it stands for. Replace each
   body with a `fetch()` call; the UI does not change. Run `src/core` and `src/engine` on the
   server (Node workers) so web and server compute identical values.
2. **Live job events.** `src/api/events.ts` is the seam for job progress; feed it from a
   WebSocket or SSE channel from the Job orchestrator.
3. **Market data.** Replace `src/data/demoData.ts` with the Data service. Prices in this build
   are **synthetic** and the calendar only knows weekends and fixed-date holidays.
4. **Charges.** Default rates in `src/core/defaults.ts` are editable estimates. Confirm
   current exchange, STT, stamp duty and GST rates before relying on results.
5. **Auth and plans.** `CURRENT_USER` and `PLAN_LIMITS` in the API client stand in for the
   real session and subscription limits.

## Known limits of this build

- Intraday timeframes are selectable but have no demo data, so the coverage check blocks them.
- Paper trading uses a **replay feed** of the demo history (one candle per tick). In production, drive `src/api/paper.ts` from live candle-close events; the session logic stays the same.
- Optimisation and paper sessions run in the browser tab. Production runs them as server jobs (HLD: Optimization worker, Paper-trading runner) so they continue when the page is closed.
- Exports are CSV (opens in Excel); a native .xlsx writer and PDF report are not included.
- Shorts block 100% of notional as margin; leverage and F&O lot sizes are not modelled.
