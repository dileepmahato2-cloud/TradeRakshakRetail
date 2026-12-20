# Phase 1 — Assessment

**Date:** 2026-12-20
**Branch at time of writing:** `revamp/11.5-2026-12-16`, HEAD `e21ef0c`
**Scope:** read-only analysis. No source file was modified in this phase.

> **Correction (Phase 3).** The menu inventory in §4.1 below was read from the `INSERT`
> statements in the migrations without replaying the later `UPDATE`s, so five of its rows are
> wrong: there are **62** items not 63, and `tracker`, `fno_signals`, `users` and `home` had all
> been changed by later migrations. The corrected inventory is in
> [03-navigation.md](03-navigation.md); read that one, not §4.1.

---

## 0. Workspace guard — PASSED

The workspace holds the real TradeRakshak source, not a starter template:

| Evidence | Found |
| --- | --- |
| Backend build file | `backend/pom.xml` (Spring Boot, 59 controllers) |
| Frontend build file | `frontend/package.json` (Angular 18) |
| Third build file | `tools/strategy-builder/package.json` (React 18 module) |
| Database migrations | 131 Flyway scripts, 382 tables created |
| Git | initialised, history present |

**Reference material was NOT supplied.** `docs/enhancement/reference/` does not exist — no functional
spec PDF, no screenshots of the current screens, no design-canvas export. Everything below is read
from the source. Three consequences, all listed again in §11:

- The "before" screenshots the per-screen process requires do not exist for most screens.
- The HLD/LLD could not be cross-checked against the code.
- Statements in the command about the live server (header text, the `13.201.233.79:8080`
  deployment) are **unverified** — this assessment never contacted that server.

---

## 1. Technology stack and versions

| Layer | Technology | Version |
| --- | --- | --- |
| Backend | Spring Boot (web, data-jpa, security, validation, mail, cache, actuator) | parent `spring-boot-starter-parent` |
| Language | Java | 17 |
| Build | Maven (`backend/mvnw.cmd`), `frontend-maven-plugin` builds the UI into the jar | — |
| Database | PostgreSQL, schema owned by Flyway (`flyway-core`, `flyway-database-postgresql`) | V1 … V131 |
| Auth | JWT (`jjwt-api/impl/jackson`) + a server-side session store (`SessionService`) | — |
| Docs | `springdoc-openapi-starter-webmvc-ui` | — |
| Rate limiting | `bucket4j-core` | — |
| Files | `poi-ooxml` (Excel), `commons-csv` | — |
| Frontend | Angular (standalone components, signals, `@if`/`@for`) | ^18.0.0 |
| Rule builder | React + Vite + Vitest, in `tools/strategy-builder`, embedded via Shadow DOM | React ^18.3.1 |
| Server port | `${PORT:8080}`, SSL block present in `application.yml` | — |

**There are two UI technologies already, on purpose.** Angular is the application shell and almost
every screen. The React module `tools/strategy-builder` is built to three bundles and mounted into
Angular pages through Shadow DOM (`mountRuleBuilder`); the Scanner, the Chart's condition markers and
alerts all mount the same component so a rule is written and judged identically everywhere. This is
**not** a half-finished migration and must not be "unified" — rule 1 of the command (no framework
migration) is already satisfied by leaving this split alone.

---

## 2. Project structure

```
backend/                 Spring Boot: 59 controllers, services by domain, Flyway migrations,
                         access-control text files (endpoints.txt, admin-screens.txt, institute-data.txt)
frontend/                Angular 18 app: app.routes.ts (107 routes), core/ (guards, interceptors,
                         services), features/ (69 feature folders), assets/styles/global.css (tokens)
tools/strategy-builder/  React rule/strategy module + its own vitest suite; built to dist-embed/
                         and copied into frontend/src/assets/strategy-builder/
deploy/                  DEPLOY.md, nginx-traderakshak.conf, traderakshak.service, env example
docs/, website/, sql/, screenshots/, tools/loadtest/
```

## 3. Build and run

| Task | Command |
| --- | --- |
| Backend tests | `backend/mvnw.cmd -o test` (1,182 tests at HEAD) |
| Backend package | `backend/mvnw.cmd -o package` (also builds the Angular app into the jar) |
| Frontend dev | `npm --prefix frontend run start` (proxy via `frontend/proxy.conf.json`) |
| Frontend prod | `npm --prefix frontend run build:prod` |
| Rule module | `npm --prefix tools/strategy-builder test` (161 tests), `… run build:embed` |
| Local all-in-one | `START.bat` / `STOP.bat` (Windows), `start.sh` / `stop.sh` |

After any change to `tools/strategy-builder`, `build:embed` must be run and
`dist-embed/script/strategy-builder.js` + `dist-embed/worker/rule-worker.js` copied into
`frontend/src/assets/strategy-builder/`. This copy is manual today and is easy to forget.

---

## 4. Menu inventory

**The single menu configuration the command asks for already exists, server-side.** It is the table
`acl_menu_items` (created in `V82__roles_and_permissions.sql`):

```
menu_key, parent_key, section, label, route, icon, permission_code, for_admin, sort_order
```

`PermissionService` reads it (`SELECT … FROM acl_menu_items ORDER BY sort_order`), filters by the
signed-in user's permissions, and returns it as `menu` inside the access payload. The Angular shell
consumes it with `navGroups() { return this.access.info()?.menu || []; }` (`app.component.ts:281`) and
derives the sidebar, the active-section highlight and the breadcrumb from the same list. **No role
checks are hardcoded in views.**

That means the Phase 3 requirement "one menu configuration holding label, icon, route, parent, order
and the existing permission key" is **already met**. Phase 3 becomes a *re-grouping and presentation*
job (data edits in `acl_menu_items` plus shell styling), not a new system.

### 4.1 Current menu — 63 items in 11 sections

| Section | Label | Route | Permission |
| --- | --- | --- | --- |
| Access Control | Audit Log | `/audit-log` | `audit_log.view` |
| Access Control | Institutes | `/institutes` | `users.view` |
| Access Control | Login Activity | `/login-activity` | `login_activity.view` |
| Access Control | Permissions | `/permissions` | `permissions.view` |
| Administration | Accounts | `/admin/accounts` | `accounts.view` |
| Administration | Application Insights | `/insights` | `insights.view` |
| Administration | Data Lag | `/admin/data-lag` | `data_lag.view` |
| Administration | Distribution | `/admin/distribution` | `distribution.edit` |
| Administration | Employee Templates | `/admin/employee-templates` | `employee_templates.view` |
| Administration | Enquiries and demos | `/admin/demos` | `demo_desk.view` |
| Administration | Feedback Desk | `/admin/feedback-desk` | `feedback_desk.view` |
| Administration | Institute Ceiling | `/admin/institute-ceiling` | `institute_ceiling.view` |
| Administration | Kill Switch | `/admin/kill-switch` | `kill_switch.view` |
| Administration | Market Data Hub | `/admin/data-hub` | `data_hub.view` |
| Administration | Registrations | `/admin/registrations` | `registrations.view` |
| Administration | Scanner settings | `/scanner-settings` | `permissions.view` |
| Administration | System Issue Desk | `/admin/issue-desk` | `issue_desk.view` |
| Administration | System Settings | `/system-settings` | `system.view` |
| Administration | Telegram alerts | `/admin/telegram-alerts` | `telegram_alerts.edit` |
| Administration | Unusual Alerts | `/admin/unusual-alerts` | `unusual_alerts.view` |
| Administration | Users | `/users` | `users.view` |
| Administration | White Label | `/admin/white-label` | `white_label.edit` |
| Distributor | My Network & Income | `/distributor` | `distributor.view` |
| Future & Option | F&O Volume Sell | `/futures-options` | `fno_signals.view` |
| Future & Option | Option Strike Price | `/option-strikes` | `option_strikes.view` |
| Institute | Brand | `/institute/brand` | `brand.edit` |
| Learning | Courses & Batches | `/learning/manage` | `learning.edit` |
| Learning | Fee Records | `/learning/fees` | `fees.edit` |
| Learning | My Learning | `/learning` | `learning.view` |
| Market Analytics | All Trade Details | `/journal/all` | `journal.view` |
| Market Analytics | Broker | `/broker` | `broker.view` |
| Market Analytics | Broker Connections | `/broker/connections` | `broker.view` |
| Market Analytics | Chart | `/chart` | `chart.view` |
| Market Analytics | Dashboard | `/home` | — (every role) |
| Market Analytics | Data Warehouse | `/data` | `data_warehouse.view` |
| Market Analytics | Events Calendar | `/events` | `events.view` |
| Market Analytics | FII / DII | `/fii-dii` | `fii_dii.view` |
| Market Analytics | Open Manual Positions | `/journal/open` | `journal.view` |
| Market Analytics | Profit & Loss | `/pnl` | `pnl.view` |
| Market Analytics | Qualified Stocks | `/qualified-stocks` | `qualified_stocks.view` |
| Market Analytics | Record Trade | `/journal/record` | `journal.view` |
| Market Analytics | Reports | `/reports` | `reports.view` |
| Market Analytics | Scanner | `/scanner` | `scanner.view` |
| Market Analytics | **Stock Tracker Dashboard** | `/market-breadth` | `tracker.view` |
| Market Analytics | Stock Upload | `/stock-tracker` | `stock_upload.view` |
| Market Analytics | Sync with Broker | `/journal/sync` | `journal.view` |
| Market Analytics | Trade Journal | `/journal` | `journal.view` |
| Market Analytics | Trading | `/trading` | `trading.view` |
| People | Facilitators | `/facilitators` | `facilitators.view` |
| People | Mapping | `/mapping` | `mapping.view` |
| People | My Students | `/my-students` | `my_students.view` |
| People | Students | `/students` | `students.view` |
| Settings | Feedback | `/feedback` | `feedback.view` |
| Settings | Indicator Engine | `/indicator-settings` | `indicator.view` |
| Settings | Issues | `/issues` | `issues.view` |
| Settings | My Requests | `/support/requests` | `notifications.view` |
| Settings | Notifications | `/notification-center` | `notifications.view` |
| Settings | Profile | `/profile` | `profile.view` |
| Settings | Two-factor | `/two-factor` | `profile.view` |
| Strategy | Auto Buy & Sell | `/auto-trade` | `auto_trade.view` |
| Strategy | Strategy Builder | `/strategy-builder` | `my_logic.view` |
| Strategy | Strategy Tester | `/strategy-tester` | `strategy_tester.view` |
| User Management | User Hierarchy | `/user-hierarchy` | `user_hierarchy.view` |

### 4.2 Routes that exist but are not in the menu

`app.routes.ts` declares **107 routes**; 63 are menu items. The rest are reached by link, redirect or
deep link and must still be preserved. They include:

`/agents`, `/backtesting`, `/billing`, `/book-demo`, `/change-password`, `/checklist`,
`/communication`, `/competitions`, `/login`, `/ml-engine`, `/notifications`, `/options`, `/pricing`,
`/register`, `/screener`, `/sector-intelligence`, `/stock-ranking`, `/stocks`, `/strategy`,
`/strategy-tester`, `/subscription`, `/verify/:token`, `/watchlist`, `/market-breadth/classic`,
`/tracker-dashboard`, `/portfolio`, `/paper`, `/project-health`, `/chart/builder`, and the
`/strategy-builder/*` family (`advanced`, `ai`, `backtesting`, `canvas`, `classic`, `edit/:id`,
`live-alerts`, `marketplace`, `my-strategies`, `optimization`, `performance`, `scanner`, `simple`,
`versions`, `visual`).

**Risk:** a re-grouping that only looks at `acl_menu_items` will silently leave these 44 routes
unexamined. They must appear in the Phase 3 Menu Mapping Table as "not in menu — reached by link".

---

## 5. Role and permission model

**104 permissions** across 54 modules, each `module.function` where function ∈
`view | create | edit | delete | export`. Tables: `acl_roles`, `acl_permissions`,
`acl_role_permissions`, `acl_menu_items`.

### 5.1 Roles that exist

| Code | Label | Note (as seeded) |
| --- | --- | --- |
| `SUPER_ADMIN` | Super Admin | Always has everything. Locked. |
| `ADMIN` | Admin | Runs the platform. |
| `RETAIL` | Retail | A subscriber of the main site. |
| `INSTITUTE` | Training Institute | Manages the people of one institute. |
| `FACILITATOR` | Facilitator | A trainer of an institute. |
| `STUDENT` | Student | A learner of an institute. |
| `STAFF` | Staff | Compliance, research, sales and support logins. |
| `DISTRIBUTOR` | Distributor | **Coming soon: these logins cannot sign in yet.** Locked. |

### 5.2 Mismatch against the command's role table

| Command says | Reality |
| --- | --- |
| Super Admin | `SUPER_ADMIN` ✔ |
| Retail | `RETAIL` ✔ |
| Institute Admin | `INSTITUTE` — labelled "Training Institute" ✔ (different label, same role) |
| Facilitator | `FACILITATOR` ✔ |
| Student | `STUDENT` ✔ |
| Distributor | `DISTRIBUTOR` exists but **cannot sign in**; its screens cannot be tested |
| *(not listed)* | **`ADMIN` and `STAFF` exist and are in daily use** |

**Decision needed (§11):** the command's test matrix names six roles. The application has eight. Any
"every screen × every role" matrix that omits `ADMIN` and `STAFF` leaves real logins untested, and
`DISTRIBUTOR` cannot be exercised at all until sign-in is enabled.

### 5.3 How authorisation is enforced

Three layers, all server-side, none cosmetic:

1. `backend/src/main/resources/access/endpoints.txt` — **535 entries** mapping method + path to the
   permission(s) that allow it. A test fails the build when a mapped endpoint has no entry.
2. `access/admin-screens.txt` — admin screens, checked the same way.
3. `access/institute-data.txt` — which data an institute login may see.

Plus `AccessGuard`, `DataViewInterceptor`, `EndpointRules`, `SessionService` (server-side sessions),
and JWT for the token itself. The command's requirement "keep server-side authorisation on every
endpoint" is already satisfied and is enforced by a test — **adding a screen without adding its
endpoints.txt line will fail the build**, which is the behaviour we want.

---

## 6. APIs and database

- **59 controllers**, 535 access-controlled endpoints.
- **131 Flyway migrations**, 382 tables created. Flyway owns the schema; nothing else may alter it.
- Rollback scripts exist alongside migrations in `db/rollback/postgresql/`.

The command's rule "DB migrations only if unavoidable, additive only, reversible" matches the
existing convention exactly (every recent migration has a `_down.sql` partner).

---

## 7. Integrations

| Integration | Where |
| --- | --- |
| Broker / market data | `DhanBrokerService`, `DhanHistoricalBackfillService`, a broker-role abstraction so features name the **role** not the vendor |
| Historical candles | `broker_market_candles` (daily bhavcopy + intraday + live-aggregated) |
| Index data | `broker_index_candles` (live, no volume) and `index_data` (NSE closes with volume) |
| Options | `OptionStrikeService` |
| Telegram | `TelegramAlertService` |
| Email / OTP | `spring-boot-starter-mail` |
| Scheduled jobs | `StartupSyncService`, `LiveCandleAggregator`, registry refresh, EOD catch-up |

New features are expected to use the **Market Data broker role**, never a vendor name.

---

## 8. Reusable components already present

- **Design tokens**: `frontend/src/assets/styles/global.css` defines a full token set for dark
  (`:root`) and light (`:root[data-theme="light"]`), with a no-flash theme switch applied before
  first paint. Generated light/dark maps exist (`tools/theme-codemod.py`, `theme-dark-map.js`).
- **Theme toggle**: `ThemeService` with `applied()` and a light/dark/system choice.
- **Shell**: `app.component.ts` — sidebar from the server menu, drawer on phones, section highlight,
  breadcrumb-style section naming, help links, profile menu.
- **Services**: `ApiService` (get/post/put/delete/blob/postBlob/upload), `AccessService`,
  `DataLagService`, `LivePriceService`, `RealtimeService`, `ScreenCacheService`, `BrandService`.
- **Rule builder**: the shared React component used by Scanner, Chart markers and alerts.
- **Excel/CSV export**: server-side via POI, with a formula-injection guard.

### 8.1 Design tokens — the command's palette vs the one in the app

The existing palette is **already extremely close** to the one the command proposes:

| Command token | Command dark | Existing variable | Existing dark |
| --- | --- | --- | --- |
| `--bg` | `#0B1220` | `--bg` | `#0b1220` — identical |
| `--surface` | `#121A2B` | `--surface` | `#121b2e` |
| `--surface-2` | `#1A2233` | `--surface-raised` | `#192540` |
| `--border` | `#243049` | `--border` | `#2a3855` |
| `--text` | `#E6EAF2` | `--text` | `#e6ecf5` |
| `--text-muted` | `#8A94A8` | `--text-muted` | `#9aabc7` |
| `--accent` (blue) | `#2F80FF` | `--primary` | `#2563eb` |
| `--brand` (saffron) | `#FF9F1C` | `--accent` | `#f5b83d` |
| `--bull` | `#22C55E` | `--success` | `#22c3a6` |
| `--bear` | `#EF4444` | `--danger` | `#f2545b` |
| `--neutral` | `#F5B70A` | `--warning` | `#f5b83d` |

**One collision must be resolved before Phase 2.** In the application, `--accent` is the **brand
amber**. In the command, `--accent` is the **electric blue** and `--brand` is the saffron. Adopting
the command's names verbatim would silently re-colour every element that uses `--accent` today.

Recommended: **keep the existing variable names** and adjust only the values where you want a shade
change. If the command's names are wanted, add them as aliases (`--accent-blue`, `--brand-saffron`)
rather than redefining `--accent`. This is an approval item (§11).

---

## 9. The screen the command focuses on

**"Market Breadth Trend Dashboard" → the command's "Market Health Checkup".**

| Fact | Value |
| --- | --- |
| Menu label today | **Stock Tracker Dashboard** |
| Route | `/market-breadth` (plus `/market-breadth/classic`) |
| Component | `frontend/src/app/features/market-breadth/market-breadth.component.ts`, 1,209 lines |
| Permission | `tracker.view` |
| APIs called | `/tracker/breadth`, `/tracker/market-health`, `/tracker/opportunity-scanner` |
| Backend | `MarketIntelService`, `MarketRegimeService`, `SectorSnapshotService`, `SectorOpportunityService` |

Elements from the command confirmed present in the component: Refresh Data, Download daily status,
Health Score, % above DMA tiles, New High/New Low, Volume Participation, Composite RSI, Composite
Trend, Universe, Score Breakdown, Sectors.

Two the grep did **not** find, needing confirmation on a running instance: the literal regime string
`NO TRADE MARKET` and the label `Advance/Decline` (the data may be present under a different
wording). Also note there is a **second** related screen, `/tracker-dashboard` (`stock_upload.view`),
and a separate `market-intel` feature — the three must not be confused when re-grouping.

Calculation logic is explicitly out of scope and will not be touched.

---

## 10. Known defects and risks

### 10.1 Defects the command lists (display-only, all accepted as in scope)

Long single-column page; no day-over-day change; red `0.00` for New High/New Low when both counts are
zero; unexplained "BULLISH" beside "NO TRADE MARKET"; text-only unsorted sector table with wrapping
labels; duplicate refresh buttons; truncated title; no colour/label legend.

### 10.2 Risks found in the repository

| # | Risk | Why it matters |
| --- | --- | --- |
| R1 | **49 files uncommitted** on the working branch (auth, two-factor, Telegram, deploy, SEBI audit, `REVAMP-CHANGES.md`) | A UI revamp started on top of this cannot be cleanly rolled back, and "before/after" comparisons are against an unverified baseline. Should be committed or stashed before Phase 2. |
| R2 | **Migration gap V125** | V125 is uncommitted while V126–V130 are committed. Flyway tolerates the gap, but a fresh database built from the repository will not match a developer's local one. |
| R3 | **44 routes are not in the menu** | Easy to miss in a re-grouping; each still needs a Mapping Table row. |
| R4 | `--accent` means different things in the app and in the command | Adopting the command's token names verbatim would re-colour the app. See §8.1. |
| R5 | **Two roles the command omits** (`ADMIN`, `STAFF`) and one that cannot sign in (`DISTRIBUTOR`) | The test matrix as written would leave real logins untested. |
| R6 | Rule-module bundles are copied into `frontend/src/assets/` **by hand** | A Phase 5 change to the rule UI will appear to do nothing if the copy is forgotten. |
| R7 | `ChartTimeframe` still hardcodes a timeframe list and spells `1H` where the registry says `1h` | A known inconsistency; the Scanner no longer depends on it, the Chart does. |
| R8 | Plain HTTP on the live address (per the command; **not verified by me**) | Phase 8 item. No production change will be made without written approval. |
| R9 | No reference screenshots in the repo | The per-screen "before/after" evidence the process requires cannot be produced for existing screens until these are supplied or captured. |

---

## 11. Open questions and items needing approval

1. **Reference files.** `docs/enhancement/reference/` is empty. Supply the functional spec PDF,
   current screenshots and the design-canvas export, or confirm I should capture screenshots myself
   from a running instance (which needs a signed-in session — I will not use your credentials).
2. **Design-token naming.** Keep the existing names (`--primary`, `--accent` = amber) and change only
   values, or introduce the command's names as new aliases? Redefining `--accent` is not safe. §8.1.
3. **Roles in the test matrix.** Confirm `ADMIN` and `STAFF` are added, and how `DISTRIBUTOR` should
   be handled given its logins cannot sign in. §5.2.
4. **Branch and tag.** The command says to create `feature/ui-revamp` and tag `pre-ui-revamp` before
   any change. With 49 files uncommitted (R1), branching now carries them along. Proposal: tag
   `pre-ui-revamp` at `e21ef0c` now, commit or stash the 49 files, then branch at the start of
   Phase 2.
5. **Menu re-grouping is a data change.** The target hierarchy means `UPDATE`s to `acl_menu_items`
   (section, label, sort_order) delivered as an additive, reversible migration. Routes and permission
   keys stay exactly as they are. Confirm this is the intended mechanism.
6. **Renames implied by the command.** "Stock Tracker Dashboard" → "Market Health Checkup",
   "F&O Volume Sell" → under "Derivatives", brand text → "TradeRakshak". These are **label changes**
   only (no route, no permission, no package). Rule 4 requires written approval for renames —
   please confirm each.
7. **Screens in the command's role table that do not exist today**, to be marked "New — needs
   approval" rather than built: Market Overview, Sector Performance (as its own screen), Trading
   Signals, Paper Trading as a role-level menu item, Performance, Courses/Batches as separate items,
   Clients / Sub-distributors / Onboarding / Commissions / Revenue, Subscriptions,
   System & API Monitoring, Data Coverage. Several exist as routes but not as menu items (§4.2) —
   each needs a decision: surface the existing route, or treat as new.
8. **Deployment facts are unverified.** I did not contact `13.201.233.79:8080`. Confirm the header
   text and HTTP status, or allow me to check from a running local instance instead.

---

## 12. What Phase 2 would touch (for the pre-phase declaration)

Files only: `frontend/src/assets/styles/global.css` (token values), the generated theme maps
(`tools/theme-codemod.py`, `theme-dark-map.js` — regenerated, not hand-edited),
`frontend/src/app/app.component.ts` (shell styling only). No business logic, no API, no migration.
Rollback: revert the Phase 2 commit; tokens are a single file plus generated maps.

**Phase 1 is complete. No source file was modified. Awaiting approval before Phase 2.**
