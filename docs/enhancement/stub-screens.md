# Stub screens

Item 2. Every screen whose whole body is a raw JSON dump — `{{ data | json }}` inside a `<pre>`.

## The count is 10, not 12

Found by searching every component for a raw JSON dump, not by route, so screens on routes that
*do* carry a permission key are included. All ten are 15 lines, all share one shape, and
**all ten were last touched on 2026-08-28 by `dileepmahato2-cloud`** — scaffolding from four
months ago that nothing has returned to.

The shape, in full:

```ts
ngOnInit() { this.api.get<any>('/billing').subscribe({
  next: r => { this.data = r.data || r; this.loading.set(false); },
  error: () => this.loading.set(false) }); }
```

Note the error branch: it clears the loading flag and does nothing else. That is why a stub whose
endpoint does not exist shows an empty screen rather than a message.

## Step 3 — what the JSON would expose

Required before anything else. Two findings, both **administrator-only today** (see "Who can
reach these" below), neither a secret or a credential.

### 1. `/strategy` dumps a `logic` field

`GET /api/strategies` returns `List<Strategy>`, and `entity/Strategy.java` carries:

```
private String name; private String description; private String mode;
private String logic; private String timeframe; private String tags; private Double rating;
```

`logic` is the strategy's rule definition. The controller returns every strategy where
`isPublic == 1`, plus the caller's own. So the dump prints **other people's rule definitions**
for anything marked public, as plain text, on screen.

A reader's own strategy logic reaching their own browser is ordinary and necessary. Another
author's is a product decision — "public" may well be intended to mean shared. What is not a
decision is printing it raw on a screen nobody designed, which is how it stands.

### 2. `/agents` dumps personal data

`AgentController.list` runs `SELECT a.*, u.name, u.email, u.mobile FROM agents a LEFT JOIN users u`,
so the dump prints **name, email address and mobile number** for every agent an administrator can
see, alongside the agent rows' own commission columns.

### Nothing else

The other eight call endpoints that either return no personal data or do not exist. No API key,
broker token, password or licence key appears in any of the ten, their templates or the payloads
they request.

## Who can reach these

**No ordinary role can reach any of the ten.** Checked rather than assumed:

- Nine of the ten are **not in `acl_menu_items` at all** — there is no link to them anywhere; they
  open only if someone types the address.
- All nine keyless ones fall back to `other_tools.view` in `permissionGuard`, and `other_tools` is
  `admin_only = TRUE`, granted to no ordinary role.
- The tenth, `/sector-intelligence`, **is** in the menu (`V132__menu_additions.sql`, "Sector
  Performance") and is guarded by `tracker.view` — but `tracker` is also `admin_only = TRUE` and
  the menu row is `for_admin TRUE`, so only administrators see or reach it.

So the two findings above are an administrator-to-administrator exposure, not a public one. That
is why this is reported rather than treated as an incident — but it is still raw data on an
undesigned screen, and the quarantine below closes it.

## The ten

| Route | Component | Endpoint | Controller? | Server demands | In menu | Recommendation |
|---|---|---|---|---|---|---|
| `/strategy` | `features/strategy/` | `GET /api/strategies` | `StrategyController` | `other_tools.view` | no | **MERGE** into Strategy Builder (`/strategy-builder/strategies`), which already lists saved strategies properly |
| `/agents` | `features/agents/` | `GET /api/agents` | `AgentController` | `other_tools.view` | no | **BUILD** — a real Distributor/agent screen, or MERGE into User Hierarchy |
| `/stocks` | `features/stocks/` | `GET /api/tracker/stocks` | `StockTrackerController` | `stock_upload.view` | no | **MERGE** into Stock Tracker, which shows the same data |
| `/checklist` | `features/checklist/` | `GET /api/trading/checklists` | `TradingController` | `trading.view` | no | **BUILD** — the endpoint is real and ordinary roles hold `trading.view`; this is the one with a genuine audience |
| `/sector-intelligence` | `features/sector-intelligence/` | `GET /api/sector-intelligence` | `SectorIntelligenceController` | `other_tools.view` | **yes** | **BUILD** — it is in the menu, so today it is a live blank screen |
| `/backtesting` | `features/backtesting/` | `GET /api/backtesting` | **none** | no rule | no | **MERGE** into Strategy Builder's backtest screen, which exists and works |
| `/options` | `features/options/` | `GET /api/options` | **none** | no rule | no | **MERGE** into Option Strike Price / F&O, which cover this |
| `/billing` | `features/billing/billing.component.ts` | `GET /api/billing` | **none** | no rule | no | **MERGE** into `/pricing` + `/subscription`, which are real screens (244 and 365 lines) |
| `/ml-engine` | `features/ml-engine/` | `GET /api/ml-engine` | **none** | no rule | no | **REMOVE** — no endpoint, no menu entry, no plan it maps to |
| `/communication` | `features/communication/` | `GET /api/communication` | **none** | no rule | no | **REMOVE** — Telegram Alerts and Notification Settings already cover messaging |

**Five call an address no controller serves** — `/backtesting`, `/options`, `/billing`,
`/ml-engine`, `/communication`. The brief said four; the fifth is `/billing`.

## Step 4 — nothing deleted

No route, file or component was removed or renamed. The REMOVE recommendations above are
recommendations only, for you to approve in writing, route by route.
