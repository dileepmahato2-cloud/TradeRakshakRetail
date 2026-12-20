# Phase 3 — Navigation

**Date:** 2026-12-20 · **Baseline tag:** `pre-ui-revamp` (`e21ef0c`)

## Correction to the Phase 1 inventory

Phase 1 read the menu from the `INSERT` statements in the migrations and never replayed the
later `UPDATE`s, so four rows in that table were out of date. The real current state was rebuilt
by replaying every migration in version order (`acl_menu_items` inserts, updates and deletes):

| Phase 1 said | Actually |
| --- | --- |
| 63 menu items | **62** — `strategy_tester` was deleted in V112 |
| `tracker` label "Stock Tracker Dashboard" | **"Market Intelligence"** — V100 had already renamed it |
| `fno_signals` label "F&O Volume Sell" | **"F&O Volume"** — V109 already removed the word "Sell" |
| `users` in Administration | **Access Control** — moved by V84 |
| `home` in Market Analytics, label "Dashboard" | section **Home**, label **"Home"** — V103 |

The "F&O Volume Sell" rule-1 concern I raised at the end of Phase 2 was therefore already
fixed; there is nothing to do about it.

I could not confirm this against the live database: the connection was blocked by the agent's
auto mode. Replaying the migrations gives the state of a database built from this repository,
which is the same thing unless somebody has edited `acl_menu_items` by hand.

## What changed

`V131__menu_regrouping.sql` — 62 `UPDATE` statements, one per menu item.

**Only `section` and `sort_order` move.** The migration contains no assignment to `route`,
`permission_code` or `icon` — verified mechanically, not by eye. So every deep link still
resolves, and `PermissionService` filters exactly the same list by exactly the same permission
codes: no role gains or loses a screen. That is the Phase 3 gate.

**One label changes:** `tracker` → **"Market Health Checkup"**, which you approved. Its
`acl_permissions.module_label` follows, as V100 did for the same pair. The old label
"Market Intelligence" would otherwise have collided with the new section of that name.

Sections are numbered in hundreds so later items have room to slot in between.

Reversible: `db/rollback/postgresql/V131__menu_regrouping_down.sql` restores every previous
section, order and label, generated from the measured before-values rather than written by hand.

## Shell additions

| Feature | Note |
| --- | --- |
| Quick search, Ctrl/⌘+K | Filters the list the server already sent, so it can never surface a screen this login may not open, and makes no request. Escape clears it. |
| Recently visited, last 5 | Per user, in this browser. Entries no longer in the server menu are dropped, so a revoked screen cannot linger as a dead link. |
| Collapsible sidebar | Icons-only from 1024px up, remembered. Below that the sidebar is already a drawer, where an icon strip would help nobody. Ctrl+K expands it first, since the search box is hidden while collapsed. |
| Groups with no permitted children | Already hidden — the server sends no empty group, and the search filter drops one whose items all fall away. |

Cost to the first bundle: **+4.26 kB** (476.82 → 481.08 kB). The first attempt used `[(ngModel)]`,
which pulled `@angular/forms` into the bundle every visitor downloads and blew the 512 kB budget
by 9 kB for one text box; a plain `(input)` handler does the same job for nothing.

## Menu Mapping Table

Every one of the 62 items appears below.

| New section | Item | Was in | Label change | Route (unchanged) | Permission (unchanged) |
|---|---|---|---|---|---|
| **Dashboard** | Home | Home | — | `/home` | `dashboard.view` |
| **Market Intelligence** | Market Health Checkup | Market Analytics | was "Market Intelligence" | `/market-breadth` | `tracker.view` |
|  | Chart | Market Analytics | — | `/chart` | `chart.view` |
|  | FII / DII | Market Analytics | — | `/fii-dii` | `fii_dii.view` |
|  | Events Calendar | Market Analytics | — | `/events` | `events.view` |
|  | Data Warehouse | Market Analytics | — | `/data` | `data_warehouse.view` |
| **Screening & Strategy** | Scanner | Market Analytics | — | `/scanner` | `scanner.view` |
|  | Strategy Builder | Strategy | — | `/strategy-builder` | `my_logic.view` |
|  | Qualified Stocks | Market Analytics | — | `/qualified-stocks` | `qualified_stocks.view` |
|  | Stock Upload | Market Analytics | — | `/stock-tracker` | `stock_upload.view` |
| **Derivatives (F&O)** | F&O Volume | Future & Option | — | `/futures-options` | `fno_signals.view` |
|  | Option Strike Price | Future & Option | — | `/option-strikes` | `option_strikes.view` |
| **My Trading** | Trading | Market Analytics | — | `/trading` | `trading.view` |
|  | Auto Buy & Sell | Strategy | — | `/auto-trade` | `auto_trade.view` |
|  | Trade Journal | Market Analytics | — | `/journal` | `journal.view` |
|  | Record Trade | Market Analytics | — | `/journal/record` | `journal.create` |
|  | Open Manual Positions | Market Analytics | — | `/journal/open` | `journal.view` |
|  | All Trade Details | Market Analytics | — | `/journal/all` | `journal.view` |
|  | Sync with Broker | Market Analytics | — | `/journal/sync` | `broker.view` |
|  | Profit & Loss | Market Analytics | — | `/pnl` | `pnl.view` |
|  | Broker | Market Analytics | — | `/broker` | `broker.view` |
|  | Broker Connections | Market Analytics | — | `/broker/connections` | `broker.view` |
| **Reports** | Reports | Market Analytics | — | `/reports` | `reports.view` |
| **Learning** | My Learning | Learning | — | `/learning` | `learning.view` |
|  | Courses & Batches | Learning | — | `/learning/manage` | `learning.edit` |
|  | Fee Records | Learning | — | `/learning/fees` | `fees.edit` |
|  | Students | People | — | `/students` | `students.view` |
|  | Facilitators | People | — | `/facilitators` | `facilitators.view` |
|  | My Students | People | — | `/my-students` | `my_students.view` |
|  | Mapping | People | — | `/mapping` | `mapping.view` |
| **Business** | My Network & Income | Distributor | — | `/distributor` | `distributor.view` |
| **Administration** | Users | Access Control | — | `/users` | `users.view` |
|  | User Hierarchy | User Management | — | `/user-hierarchy` | `user_hierarchy.view` |
|  | Institutes | Access Control | — | `/institutes` | `users.view` |
|  | Permissions | Access Control | — | `/permissions` | `permissions.view` |
|  | Accounts | Administration | — | `/admin/accounts` | `accounts.view` |
|  | Employee Templates | Administration | — | `/admin/employee-templates` | `employee_templates.view` |
|  | Institute Ceiling | Administration | — | `/admin/institute-ceiling` | `institute_ceiling.view` |
|  | Registrations | Administration | — | `/admin/registrations` | `registrations.view` |
|  | Enquiries and demos | Administration | — | `/admin/demos` | `demo_desk.view` |
|  | System Issue Desk | Administration | — | `/admin/issue-desk` | `issue_desk.view` |
|  | Feedback Desk | Administration | — | `/admin/feedback-desk` | `feedback_desk.view` |
|  | Application Insights | Administration | — | `/insights` | `insights.view` |
|  | Market Data Hub | Administration | — | `/admin/data-hub` | `data_hub.view` |
|  | Data Lag | Administration | — | `/admin/data-lag` | `data_lag.view` |
|  | Unusual Alerts | Administration | — | `/admin/unusual-alerts` | `unusual_alerts.view` |
|  | Telegram alerts | Administration | — | `/admin/telegram-alerts` | `telegram_alerts.edit` |
|  | Kill Switch | Administration | — | `/admin/kill-switch` | `kill_switch.view` |
|  | Scanner settings | Administration | — | `/scanner-settings` | `permissions.view` |
|  | System Settings | Administration | — | `/system-settings` | `system.view` |
|  | White Label | Administration | — | `/admin/white-label` | `white_label.edit` |
|  | Brand | Institute | — | `/institute/brand` | `brand.edit` |
|  | Distribution | Administration | — | `/admin/distribution` | `distribution.edit` |
|  | Login Activity | Access Control | — | `/login-activity` | `login_activity.view` |
|  | Audit Log | Access Control | — | `/audit-log` | `audit_log.view` |
| **Settings** | Indicator Engine | Settings | — | `/indicator-settings` | `indicator.view` |
|  | Notifications | Settings | — | `/notification-center` | `notifications.view` |
|  | My Requests | Settings | — | `/support/requests` | `notifications.view` |
|  | Profile | Settings | — | `/profile` | `profile.view` |
|  | Two-factor | Settings | — | `/two-factor` | `profile.view` |
|  | Issues | Settings | — | `/issues` | `issues.view` |
|  | Feedback | Settings | — | `/feedback` | `feedback.view` |

## Routes that are not menu items

44 of the 107 routes in `app.routes.ts` have no row in `acl_menu_items` and are reached by link,
redirect or deep link. This migration does not touch them and they continue to work:

`/agents`, `/backtesting`, `/billing`, `/book-demo`, `/change-password`, `/chart/builder`,
`/checklist`, `/communication`, `/competitions`, `/login`, `/market-breadth/classic`,
`/ml-engine`, `/notifications`, `/options`, `/paper`, `/portfolio`, `/pricing`,
`/project-health`, `/register`, `/screener`, `/sector-intelligence`, `/stock-ranking`,
`/stocks`, `/strategy`, `/strategy-tester`, `/subscription`, `/tracker-dashboard`,
`/verify/:token`, `/watchlist`, and the `/strategy-builder/*` family (`advanced`, `ai`,
`backtesting`, `canvas`, `classic`, `edit/:id`, `live-alerts`, `marketplace`, `my-strategies`,
`optimization`, `performance`, `scanner`, `simple`, `versions`, `visual`).

Several of them are the screens the brief's role table asks for — **Market Overview**
(`/market-intel`, `/sector-intelligence`), **Stock Screener** (`/screener`), **Watchlist**
(`/watchlist`), **Paper Trading** (`/paper`), **Performance** (`/portfolio`), **Historical
Analysis** (`/stock-ranking`). Giving any of them a menu row is a new item, which rule 4 says
needs your written approval, so none was added. Say the word and each becomes one `INSERT`.

## Still open

- **"Auto Buy & Sell"** (`/auto-trade`) carries two words rule 1 forbids outright. Renaming it
  needs your approval, so it is untouched. "Auto Trade" or "Automated Orders" would both comply.
- **Nothing is verified against a running instance.** The migration has not been applied — no
  database was reachable. Apply it on your local database, sign in as each role, and confirm the
  new grouping and that every screen still opens.
