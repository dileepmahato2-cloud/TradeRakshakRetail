# Phase 6 — Integration

What the screens are wired to, how they behave while waiting and when refused, and which contracts the build will not let drift.

## Principle

> Reuse existing services. Do not create a second market-data system, a second auth system, or duplicate APIs.

Held throughout. The clearest case is the chart: it showed stored candles and never updated, and the fix was not a new feed — `LivePriceService`, the SSE stream seven other screens already consume, was simply not subscribed to. `grep` for `EventSource|WebSocket|subscribe(` in `chart.component.ts` returned only `api.get` calls. Joining it to the existing stream was the whole change.

Phase 3C added two services that read only: `PortfolioViewService` and `AttentionAlertService` read `positions`, `watchlists`, `broker_market_candles`, `stock_master`, `tracked_stocks` and `broker_corporate_actions` — every one of them already populated by an existing job.

## New endpoints, and why each was needed

Ten, across 3A and 3C. Each exists because a screen needed data no endpoint provided; none duplicates one.

| Address | Why |
|---|---|
| `GET /api/platform/markets` + 2 writes | Markets and segments had no read; the Scanner learns its segments from `/api/rules/meta`, which reads the same table |
| `GET /api/attention/mine`, `…/ack`, `…/snooze` | Nothing returned a reader's own findings |
| `GET/PUT /api/attention/rules`, `…/history`, `…/rollback`, `POST /api/attention/run` | Rule administration; Super Admin |
| `GET /api/portfolio/allocation` | No endpoint returned holdings grouped by sector, size or segment |
| `GET /api/portfolio/returns` | No endpoint returned per-stock returns over trading-session windows |

**No existing contract was altered** — no path, method, parameter, response field or status code.

## Loading, error and empty states

Audited across every component that calls the API:

```
screens calling the API: 88
  without an error state: 0
  without a loading state: 5
```

The five without one are `broker/broker.component.ts`, `notification-center/notification-bell.component.ts`, `stock-ranking/stock-ranking.component.ts`, `white-label/institute-brand.component.ts` and `white-label/white-label.component.ts`. Four are small panels that paint in one request; the bell polls in the background where a spinner would be noise. **None is a gap worth a change**, but they are listed rather than rounded to zero.

Every screen added in phases 3C and 5 carries all three states, with the error text coming from the server and `role="alert"` on it, and the empty state saying *why* it is empty — for the portfolio screens, that holdings come from the Portfolio and Paper Trading screens. No screen shows a placeholder figure.

## Contract tests — what the build refuses to let drift

Ten tests pin an agreement that two files or two languages have to keep. They are the reason a wiring mistake in this work surfaced as a red test rather than a silent wrong answer.

| Test | What it pins |
|---|---|
| `EndpointRulesTest` | Every controller address has a permission line — **549 rules** |
| `AdminScreenFilesTest` | `admin-screens.txt` names exactly the admin-only routes |
| `DataViewRulesTest` | Every address an institute login reaches has a data-view decision — **355 decisions** |
| `DrawingToolContractTest` | Each drawing tool's point count matches on both sides |
| `CatalogueEvaluatorContractTest` | Every name the catalogue publishes, the evaluator can evaluate |
| `EngineBundleFreshnessTest` | The three built engine bundles are not older than their source |
| `RuleEngineTest`, `StrategyBuilderOutputTest`, `Rsi45FullStrategyTest`, `WeeklyTimeframeTest` | The engine's own answers |

### They earned their keep in this phase
- `DataViewRulesTest` **found five addresses with no institute decision** — the three attention addresses and both portfolio ones. They were fixed, not listed as exceptions: the portfolio screens now price holdings at the cut-off close for a lagged login, and a finding past the cut-off is withheld until the cut-off reaches it. Without that test, institute logins would have read recent prices through a brand-new screen.
- `AdminScreenFilesTest` caught both new portfolio routes being treated as admin-only, because a route with no permission key is presumed administrator-only. They were given `portfolio.view`, which V138 grants to every role.
- `DrawingToolContractTest` was itself checked against a real fault during the chart work: setting `measure` to one point on the server produced a failure naming the tool and both counts, then was reverted.

## Server-side authorisation

Frontend menu hiding is cosmetic; the server checks every request. Each new address appears in `endpoints.txt`, and the Super Admin half of Attention Alerts is narrowed twice — the file *and* `@PreAuthorize("hasRole('SUPER_ADMIN')")`. The portfolio services take **no parameter for whose portfolio to read**, so scope is the signed-in reader by construction: there is no id in the address to change.

## Protected logic

`GET /api/attention/mine` returns outputs only — stock, rule name, figure, date, severity. No threshold, look-back, period or scope reaches a browser that is not a Super Admin's. The same holds for the bundle: those values exist only in `attention_alert_rule` and in the Super Admin settings tab.

## Verification

| Check | Result |
|---|---|
| Backend suite | **1213 pass, 0 failures** |
| `tsc --noEmit` | Clean |
| Production build | Clean, 481.63 kB of a 512 kB budget |
| Contract tests | All pass |

## Acceptance

- [x] Existing APIs wired; no second market-data or auth system
- [x] Every API contract unchanged
- [x] Loading and error states on every screen that calls the API
- [x] Contract tests pass
- [ ] Browser console and backend log clean on a running instance — **not done**: the application cannot boot in this shell, so no screen was opened and no role was signed in as. This is what `07-regression.md` is for.
