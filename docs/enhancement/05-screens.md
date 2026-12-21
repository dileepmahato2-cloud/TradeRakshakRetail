# Phase 5 — Screens

Phase 2 applied the new palette **to the app shell only**, by its own gate. Phase 5 is where the
remaining screens are brought onto the design system, one at a time, each with a Function Map.

This file is the phase report and the screen inventory. The per-screen Function Maps live beside
it in `docs/enhancement/screens/`.

---

## 1. What the audit measured

The question "does this screen follow the design system?" was made answerable rather than left to
opinion. The app themes itself through a generated map: a colour written straight into a component
is rewritten as `var(--<role>-<hex>, <hex>)`, the fallback **is** the dark value, and
`theme-light-map.css` supplies the light counterpart. So a screen conforms when every colour it
writes has been through `frontend/tools/theme-codemod.py`.

Running that tool reports the drift exactly, because it is idempotent — whatever it rewrites is
what has been written by hand since it last ran.

**It rewrote 29 component files and `global.css`: 83 colours.** Those screens were not following
the light theme at all.

| Measure | Before | After |
| --- | ---: | ---: |
| Component files out of step | 29 | 0 |
| Colours written by hand, unwrapped | 83 | 0 |
| Raw colour declarations in `features/` | ~140 | 91 |
| Light-theme variables defined | 133 | 125 |

The 91 that remain are deliberate: white or coloured text sitting on a saturated fill, which the
tool leaves alone because a filled button keeps its colour in both themes. The map shrank because
16 variables stopped being referenced when the tool *un*wrapped exactly those cases; every one was
checked to be absent from source before the change was accepted.

### A second theming mechanism, removed

The Scanner's clause chips were the one screen that themed itself twice: light values as the base
with a `:host-context([data-theme=dark])` override, alongside the app's generated map. Two
mechanisms over one set of colours is how a screen drifts. The chips now state their dark value
literally, like every other screen, and the generated map supplies the light one.

Noted and not changed: `.c-op`'s border `#5b21b6` is a saturated mid-tone, so the tool leaves it
as is in light mode while its two sibling chips get pale borders. Making it map would mean
darkening the border in dark mode, which is the default theme — not worth it for the nit.

---

## 2. Chart attribution — the licence question from the brief

**Library: `lightweight-charts` 5.4.0.** This is the brief's second case, where the on-chart mark
may be switched off *only if* the notice and a link to tradingview.com sit elsewhere on a page the
reader can reach.

- `/chart` already carried that notice in its footer, unconditionally, and the PNG export already
  stamps it onto the image. Switching the mark off there needed nothing else.
- `/chart/builder` had **no** notice. It was given the same footer line first; only then was the
  mark switched off.

Both now run `layout: { attributionLogo: false }`. No logo appears on a chart; the attribution and
the link remain, off-chart, on both screens. Nothing was hidden with CSS and no notice was deleted.

---

## 3. Findings for your decision

### 3.1 Eighteen routes carry no permission key

`app.routes.ts` gives most routes a `perm`, which the guard checks before the screen loads. Of 85
screen routes, **18 have none**, so any signed-in user can open them.

This is not by itself a hole — the server decides, and `EndpointRulesTest` fails the build if an
address has no rule. The defect is what the user then sees: the API refuses, and the screen shows
a blank page with no explanation. The brief asks for a designed empty, loading or error state on
every screen.

### 3.2 Twelve of those are stub screens on live routes

`/agents`, `/ml-engine`, `/strategy`, `/backtesting`, `/options`, `/stocks`, `/checklist`,
`/communication`, `/competitions` and a few siblings are 15-line placeholders that print raw JSON
from an endpoint. Four of them — `/api/backtesting`, `/api/options`, `/api/ml-engine`,
`/api/communication` — are called by **no controller at all**, so those screens fetch a 404.

None has a row in `acl_menu_items`, so none is reachable from the menu; only by typing the URL.

**They are left in place.** Removing a route needs your written approval under rule 4. The
proposal is to delete the twelve components and their routes, or to give each a permission key and
a "Not available yet" state.

### 3.3 Forty-nine screens have no `aria-` attribute at all

Including the two largest: Stock Tracker (8,052 lines) and Data Management (6,032). The brief asks
for `aria-label` on icon buttons and WCAG 2.2 AA. This is a real gap and it is per-screen work, so
it belongs to the screens as they come up for sign-off rather than to one sweeping change.

---

## 4. What this phase did **not** verify

The application cannot boot in this environment — embedded Tomcat fails on a loopback socket — so
**no screen was opened and no role was signed in as.** Everything above is static analysis, a
clean production build, and the test suites.

In particular: that the light theme now reads correctly on these 29 screens is inferred from the
generated map, not seen. The first thing to do on a running instance is switch to light mode and
walk the screens in section 5.

---

## 5. Screen inventory

Raw colours = colour declarations the codemod deliberately left literal (text on a fill).
`aria-` = count of accessibility attributes in the component.

| Route | Component | Permission | Lines | `aria-` | Raw colours |
| --- | --- | --- | ---: | ---: | ---: |
| `/admin/accounts` | accounts/accounts.component | `accounts.view` | 225 | 8 | 0 |
| `/admin/data-hub` | data-hub/data-hub.component | `data_hub.view` | 388 | 4 | 0 |
| `/admin/data-lag` | data-lag/data-lag-settings.component | `data_lag.view` | 248 | 0 | 0 |
| `/admin/demos` | registration-desk/demo-desk.component | `demo_desk.view` | 167 | 3 | 0 |
| `/admin/distribution` | distribution/distribution-admin.component | `distribution.edit` | 253 | 1 | 0 |
| `/admin/employee-templates` | accounts/employee-templates.component | `employee_templates.view` | 168 | 4 | 0 |
| `/admin/feature-config` | admin-feature-config/admin-feature-config.component | `system.view` | 374 | 0 | 0 |
| `/admin/feedback-desk` | support/support-desk.component | `feedback_desk.view` | 249 | 0 | 1 |
| `/admin/institute-ceiling` | accounts/institute-ceiling.component | `institute_ceiling.view` | 129 | 0 | 0 |
| `/admin/issue-desk` | support/support-desk.component | `issue_desk.view` | 249 | 0 | 1 |
| `/admin/kill-switch` | kill-switch/kill-switch.component | `kill_switch.view` | 146 | 0 | 0 |
| `/admin/registrations` | registration-desk/registrations-desk.component | `registrations.view` | 123 | 1 | 0 |
| `/admin/telegram-alerts` | telegram-alerts/telegram-alerts.component | `telegram_alerts.edit` | 306 | 4 | 1 |
| `/admin/unusual-alerts` | unusual-alerts/unusual-alerts.component | `unusual_alerts.view` | 46 | 0 | 0 |
| `/admin/white-label` | white-label/white-label.component | `white_label.edit` | 62 | 0 | 0 |
| `/agents` | agents/agents.component | `(none)` | 16 | 0 | 0 |
| `/audit-log` | activity/activity.component | `audit_log.view` | 147 | 0 | 0 |
| `/auto-trade` | auto-trade/auto-trade.component | `auto_trade.view` | 1178 | 0 | 1 |
| `/backtesting` | backtesting/backtesting.component | `(none)` | 16 | 0 | 0 |
| `/billing` | billing/billing.component | `(none)` | 16 | 0 | 0 |
| `/book-demo` | auth/demo/book-demo.component | `(none)` | 369 | 18 | 0 |
| `/broker` | broker/broker.component | `broker.view` | 1161 | 3 | 4 |
| `/broker/connections` | broker/broker-connections.component | `broker.view` | 203 | 10 | 0 |
| `/change-password` | auth/change-password/change-password.component | `(none)` | 63 | 0 | 0 |
| `/chart` | chart/chart.component | `chart.view` | 2428 | 67 | 8 |
| `/chart/builder` | chart/chart-builder.component | `chart_builder.edit` | 704 | 17 | 4 |
| `/checklist` | checklist/checklist.component | `(none)` | 16 | 0 | 0 |
| `/communication` | communication/communication.component | `(none)` | 16 | 0 | 0 |
| `/competitions` | competitions/competitions.component | `(none)` | 65 | 0 | 0 |
| `/data` | data-management/data-management.component | `data_warehouse.view` | 6034 | 0 | 4 |
| `/distributor` | distribution/my-income.component | `distributor.view` | 95 | 0 | 0 |
| `/events` | events/events.component | `events.view` | 304 | 0 | 1 |
| `/facilitators` | institute/people.component | `facilitators.view` | 238 | 1 | 0 |
| `/feedback` | feedback/feedback.component | `feedback.view` | 164 | 0 | 1 |
| `/fii-dii` | fii-dii/fii-dii.component | `fii_dii.view` | 98 | 3 | 0 |
| `/futures-options` | futures-options/fno-volume-sell.component | `fno_signals.view` | 558 | 6 | 3 |
| `/home` | home/home.component | `(any login)` | 251 | 5 | 0 |
| `/indicator-settings` | indicator-settings/indicator-settings.component | `indicator.view` | 482 | 0 | 0 |
| `/insights` | insights/insights.component | `insights.view` | 691 | 22 | 0 |
| `/institute/brand` | white-label/institute-brand.component | `brand.edit` | 27 | 0 | 0 |
| `/institutes` | institute/institutes.component | `users.view` | 125 | 0 | 0 |
| `/issues` | issues/issues.component | `issues.view` | 173 | 0 | 1 |
| `/learning` | learning/my-learning.component | `learning.view` | 208 | 4 | 1 |
| `/learning/fees` | learning/fee-records.component | `fees.edit` | 107 | 0 | 0 |
| `/learning/manage` | learning/learning-manage.component | `learning.edit` | 238 | 2 | 1 |
| `/login` | auth/login/login.component | `(none)` | 245 | 2 | 0 |
| `/login-activity` | activity/activity.component | `login_activity.view` | 147 | 0 | 0 |
| `/mapping` | institute/mapping.component | `mapping.view` | 132 | 3 | 0 |
| `/market-breadth` | market-intel/market-intel.component | `tracker.view` | 621 | 20 | 0 |
| `/market-breadth/classic` | market-breadth/market-breadth.component | `tracker.view` | 1450 | 9 | 4 |
| `/ml-engine` | ml-engine/ml-engine.component | `(none)` | 16 | 0 | 0 |
| `/my-students` | institute/people.component | `my_students.view` | 238 | 1 | 0 |
| `/notification-center` | notification-center/notification-center.component | `notifications.view` | 197 | 10 | 2 |
| `/notifications` | notification-settings/notification-settings.component | `(none)` | 409 | 0 | 0 |
| `/option-strikes` | futures-options/option-strikes.component | `option_strikes.view` | 228 | 7 | 0 |
| `/options` | options/options.component | `(none)` | 16 | 0 | 0 |
| `/paper` | paper-trading/paper-trading.component | `trading.view` | 628 | 0 | 8 |
| `/permissions` | permissions/permissions.component | `permissions.view` | 345 | 4 | 0 |
| `/pnl` | pnl/pnl-dashboard.component | `pnl.view` | 446 | 0 | 1 |
| `/portfolio` | paper-trading/paper-trading.component | `trading.view` | 628 | 0 | 8 |
| `/pricing` | billing/pricing.component | `(none)` | 244 | 0 | 2 |
| `/profile` | profile/profile.component | `profile.view` | 122 | 0 | 1 |
| `/project-health` | project-health/project-health.component | `system.view` | 768 | 0 | 0 |
| `/qualified-stocks` | qualified-stocks/qualified-stocks.component | `qualified_stocks.view` | 343 | 4 | 0 |
| `/register` | auth/register/register.component | `(none)` | 388 | 28 | 0 |
| `/reports` | reports/reports.component | `reports.view` | 62 | 0 | 0 |
| `/scanner-settings` | rules/scanner-settings.component | `permissions.view` | 258 | 16 | 2 |
| `/screener` | screener/screener.component | `scanner.view` | 61 | 0 | 0 |
| `/sector-intelligence` | sector-intelligence/sector-intelligence.component | `tracker.view` | 16 | 0 | 0 |
| `/stock-ranking` | stock-ranking/stock-ranking.component | `tracker.view` | 973 | 0 | 3 |
| `/stock-tracker` | stock-tracker/stock-tracker.component | `stock_upload.view` | 7861 | 0 | 5 |
| `/stocks` | stocks/stocks.component | `(none)` | 16 | 0 | 0 |
| `/strategy` | strategy/strategy.component | `(none)` | 16 | 0 | 0 |
| `/strategy-builder` | rules/scanner.component | `my_logic.view` | 1337 | 54 | 2 |
| `/students` | institute/people.component | `students.view` | 238 | 1 | 0 |
| `/subscription` | subscription/subscription.component | `(none)` | 365 | 0 | 2 |
| `/support/requests` | support/my-requests.component | `notifications.view` | 173 | 4 | 1 |
| `/system-settings` | system-settings/system-settings.component | `system.view` | 586 | 2 | 0 |
| `/tracker-dashboard` | tracker-dashboard/tracker-dashboard.component | `stock_upload.view` | 695 | 0 | 1 |
| `/trading` | trading/trading.component | `trading.view` | 441 | 2 | 2 |
| `/two-factor` | security/two-factor.component | `profile.view` | 198 | 1 | 0 |
| `/user-hierarchy` | user-hierarchy/user-hierarchy.component | `user_hierarchy.view` | 540 | 0 | 0 |
| `/users` | users/users.component | `users.view` | 792 | 0 | 6 |
| `/verify/:token` | learning/verify-certificate.component | `(none)` | 47 | 0 | 0 |
| `/watchlist` | watchlist/watchlist.component | `trading.view` | 63 | 0 | 0 |
