# Portfolio Allocation

**Route** `/portfolio/allocation` · **Component** `app-portfolio-allocation` · **Permission** `portfolio.view` (V138, granted to every role)

## Objective
Show a reader where their money actually sits — by stock, sector, size band, segment and exchange — from holdings that already exist.

## User roles
Every role. `portfolio.view` is granted to all eight in V138. The service reads the signed-in reader's own holdings and takes no parameter for whose portfolio to show, so there is no address to change to reach another reader's.

## Existing functionality
None. This screen is new; nothing was replaced. `/portfolio` (Paper Portfolio) is untouched and still loads `PortfolioComponent`.

## Input fields, filters, buttons
| Control | Effect |
|---|---|
| Group by: Sector / Size / Segment / Exchange | Redraws the donut and legend from the same payload; no second request |
| Column headers | Sort the holdings table; `aria-sort` follows |
| Refresh | Re-reads `/api/portfolio/allocation` |
| Stock-wise return | Link to the sister screen |
| Open | Chart for that symbol, `/chart?symbol=…` |

## API dependencies
`GET /api/portfolio/allocation` → `{ items[], by_sector[], by_size[], by_segment[], by_exchange[], totals{}, concentration[], lag_days, note, empty_reason? }`.
`signed_in` in `endpoints.txt`; `lagged portfolio-allocation` in `institute-data.txt`.

## Database dependencies
Reads only: `positions` (the holdings), `stock_master` (company name), `tracked_stocks` (the reader's own Large/Mid/Small band), `broker_market_candles` (the cut-off close, for lagged logins). No table is written.

## Business logic
Unchanged — there was none before. New: weights are each holding's share of the **current** value of the whole portfolio, because that is what the reader is exposed to now. Totals are returned unrounded alongside the rounded display figures, so the screen never has to add up rounded numbers.

## 30-day lag
`positions.current_price` is a live price. An institute-scope login may not read one, so when `lagDays > 0` the holdings are priced at the close of the session that login **is** allowed to see (`DataLagService.cutoffFor`). A holding with no close stored for that session shows a current value of zero rather than its live one — a figure the reader may not see is left out, not approximated. `lag_days` is returned so the screen can say so.

## Validation rules
None — the screen takes no input.

## Error handling, loading and empty states
Loading: "Reading the holdings…" with `role="status"`. Error: the server's message in a `mk mk-down` alert with `role="alert"`, never a blank table. Empty: the reason the server gave, which names the Portfolio and Paper Trading screens as where holdings come from. **No sample portfolio and no placeholder figure anywhere on this screen.**

## Accessibility
The donut carries `role="img"` and an `aria-label` listing every slice and its percentage, so a screen reader is told the figures rather than handed a picture. Profit and loss is an arrow plus a sign plus a colour, never colour alone. The treemap strip is `aria-hidden` because the legend above it already says the same thing.

## Acceptance criteria
- [x] Weights total 100% apart from rounding — shown in the table foot
- [x] Every figure comes from an existing table
- [x] A reader with no holdings sees a designed empty state
- [x] Visible to every role
- [ ] Verified on a running instance — **not done**: the application cannot boot in this shell and V137–V138 have never been applied
