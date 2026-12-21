# Stock-wise Return

**Route** `/portfolio/returns` · **Component** `app-stock-returns` · **Permission** `portfolio.view` (V138, granted to every role)

## Objective
One row a stock: what it returned over 1D, 1W, 1M, 3M, 6M, 1Y and year-to-date, and since it was bought.

## User roles
Every role, own data only. Same scoping as Portfolio Allocation.

## Existing functionality
None. New screen.

## Input fields, filters, buttons
| Control | Effect |
|---|---|
| My holdings / My watchlist / All NSE stocks | Re-requests with `?scope=` |
| Search symbol or name | Client-side filter |
| Sector | Client-side filter, options built from the rows returned |
| Column headers | Sort; a period with no history sorts to the end either way, because it is not a small number — it is no number |
| CSV | Downloads the filtered rows, UTF-8 with BOM, fields quoted |
| Open | Chart for that symbol |

## API dependencies
`GET /api/portfolio/returns?scope=holdings|watchlist|all` → `{ scope, items[], session_date, lag_days, periods[], note, empty_reason? }`. `signed_in`; `lagged stock-returns`.

## Database dependencies
Reads only: `positions`, `watchlist_items` + `watchlists`, `broker_market_candles`, `stock_master`.

## Business logic
New. **Every period is counted in trading sessions, not calendar days**, through `MarketCalendarService`, so a holiday week does not shorten "1W" — the same counting the Attention Alerts use. A period the stored history does not reach returns `null` and the cell shows a dash, with the reason stated once at the foot: *a blank cell is a period the stored history does not reach, not a zero return.*

| Column | Sessions back |
|---|---|
| 1D | 1 |
| 1W | 5 |
| 1M | 22 |
| 3M | 66 |
| 6M | 132 |
| 1Y | 252 |
| YTD | the first stored session on or after 1 January of the as-of year |
| Since bought | from `positions.avg_price`, only for a holding |

## Performance
The symbol filter is pushed into SQL in batches of 500 so `idx_bmc_daily_usym_date` can serve it. The predicate is written exactly as that partial index is defined. A query naming only a date range cannot use it and scans the whole daily partition — about half a million rows for a year of the NSE list; V45 records that the last time this happened, ranking went from 0.6 s to 16.7 s.

## Error handling, loading and empty states
As Portfolio Allocation. The empty reason differs per scope, so "no watchlist" and "no holdings" do not read the same.

## Accessibility
Every column stays in the row — the table scrolls sideways; no column chooser and no detail sub-row. Sortable headers carry `aria-sort`; the sparkline is `aria-hidden` and the figures beside it carry the meaning.

## Acceptance criteria
- [x] Periods counted in trading sessions
- [x] A period beyond the stored history is blank, not zero
- [x] Every column visible, table scrolls
- [x] CSV quotes a company name containing a comma
- [ ] Verified on a running instance — **not done**, same reason
