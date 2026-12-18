# TradeRakshak revamp: change log

Working copy of `TradeRakshak` (v11.5). The original folder is untouched.
Excluded from the copy: node_modules, .git, dist, target, backups, data, exports, logs.

## Decisions (15 Dec 2026)
- 30-day lag on price data applies to INSTITUTE scope only (Institute Admin, Facilitator, Student, any login with an institute); Retail, Super Admin, staff, jobs and Data Hub stay live. Corrected 15 Dec 2026 to match design v5 15.4 (this line first said ALL roles).
- Re-skin the existing Angular screens; no front-end rebuild.
- Distributor stays "Coming soon" until phase 5 of design v4.0.
- Broker connection becomes schema driven: any broker can be added without code (Dhan becomes one entry).

## Step 1 - design layer and shell (done)
- NEW  frontend/src/assets/styles/terminal.css: market-condition chips (.mk-up/.mk-down/.mk-warn/.mk-flat/.mk-info/.mk-trade, icon + word + colour), price-change classes (.chg-up/.chg-down), KPI tiles (.kpi), interactive cards (.tcard, .tcard-btn), condition strip, session chip, bottom navigation, stacked tables (.stack-sm + data-label), pop box styles. Additive only; no existing rule changed.
- EDIT frontend/angular.json: terminal.css added to styles after global.css.
- EDIT frontend/src/app/app.component.ts: bottom navigation bar below lg (first four menu pages + More), session-hours chip in the top bar (NSE hours Mon-Fri 09:15-15:30 IST, holidays not considered), bottom padding on main.
- Checked: production build passes (ng build --configuration production). Not yet checked in a browser with the live back end.

## Note
package-lock.json was already out of sync with package.json in the original (npm ci fails, npm install works). Not changed.

## Step 2a - Data Lag Service and data chip (done, 15 Dec 2026)
- NEW  backend/src/main/resources/db/migration/postgresql/V89__data_lag.sql: settings data.lag_days.institute (30, min 30) and data.lag_days.platform (0) in application_settings with is_editable = 0, so System Settings, bulk update and import cannot change them; table data_use_log; admin-only permissions data_lag.view, .edit, .export (view and export granted to ADMIN; edit only to SUPER_ADMIN, who has everything). No menu item: there is no screen yet.
- NEW  service/DataLagService.java: the one place that decides scope and cut-off. Scope from the account only: role INSTITUTE, FACILITATOR or STUDENT, or any institution_id other than 1 (except SUPER_ADMIN and ADMIN), is institute scope; an unknown caller is treated as institute. Institute lag is read as at least 30 whatever the row says. Cut-off = today (IST) minus lag; as-of = last trading day on or before it (MarketCalendarService, holiday-aware). Mode DELAYED / LIVE / CLOSE. requireLive() refuses live prices to institute scope; recordRead() writes data_use_log for institute reads only; update() is Super Admin only, refuses institute values below 30, audited in config_audit_log.
- NEW  controller/DataLagController.java: GET /api/tracker/data-lag (chip, any login), GET and PUT /api/settings/data-lag, GET /api/settings/data-lag/use-log?from&to (CSV, at most 366 days, formula cells neutralised).
- EDIT service/AppConfigService.java: updateLockedSetting() for module-owned read-only settings (min/max and audit still apply); setValue() refuses data.lag_days.* keys.
- EDIT controller/LivePriceController.java: /live-prices/status and /quotes refuse institute scope (403); /live-prices/stream answers a bare 403 to institute logins.
- EDIT resources/access/endpoints.txt: the four new addresses (chip line placed before /api/tracker/**).
- NEW  frontend core/services/data-lag.service.ts; EDIT core/services/live-price.service.ts (does not open the stream for institute scope; the server refuses it anyway); EDIT app.component.ts (data chip DELAYED n D amber with diamond, LIVE teal with dot, CLOSE grey with square, as-of date in the tooltip; live-feed pill hidden for institute logins; re-asks the server at session open and close); EDIT assets/styles/terminal.css (.mk-flat, .mk-live, .data-chip).
- NEW  tests: service/DataLagServiceTest.java (9 tests: scope rules, the design's 15 Dec -> 13 Nov example, holiday walk-back, LIVE/CLOSE, floor of 30, Super Admin only, live refusal, platform reads not logged), controller/DataLagControllerTest.java (CSV cells).
- Checked in a scratch copy (outside this folder): mvnw test: 877 run, 876 pass. The one failure, AdminScreenFilesTest, was there before this step: admin-screens.txt and V88 list app-option-strikes but this copy's frontend has no option-strikes component or route (the E: drive repo has frontend/src/app/features/futures-options/option-strikes.component.ts). ng build --configuration production passes, with a warning: initial bundle 512.75 kB against a 512 kB budget (749 bytes over). Migration V89 not yet run against a database; the app was not started; not checked in a browser.
- Still open: (1) the data chip is the only screen reading the service; the dashboard (step 2b) and every other price screen must call cutoffFor() and recordRead() - until then institute logins still get today's prices on tracker, scanners, option chain and charts; (2) white-label host as a source of institute scope (white label not built); (3) a Super Admin screen for the two values and the use-log export; (4) the bundle budget overrun (see the next entry).

## Option Strike Price screen copied in (15 Dec 2026)
- This copy had the backend of the Option Strike Price screen (V88, OptionStrikeController, OptionStrikeService, admin-screens.txt) but not its frontend, so AdminScreenFilesTest failed. On your instruction the screen was copied from the E: drive repo (E:\Stock Market\TradeRakshak, read only, not changed).
- NEW  frontend/src/app/features/futures-options/option-strikes.component.ts: byte-for-byte copy.
- EDIT frontend/src/app/app.routes.ts: route option-strikes (perm option_strikes.view, admin only), the same line as in the E: repo.
- Checked before copying: OptionStrikeController.java and OptionStrikeService.java are identical in both copies; ApiService is identical; AccessService.can, ThemeService.applied and ThemeService.cssVar, which the screen uses, exist in this copy.
- Checked in the scratch copy: mvnw test: 877 run, 877 pass. ng build --configuration production passes; initial bundle 513.68 kB against the 512 kB budget (1.68 kB over, a warning). Not checked in a browser.
- Still open: this copy is older than the E: drive working code, which has uncommitted changes in about 20 frontend files and many backend files. Other recent work may be missing here too; not compared yet.

## Comparison with the E: drive code (15 Dec 2026, read only, nothing changed)
- Compared E:\Stock Market\TradeRakshak (main working tree) with this copy, without node_modules, target, dist, .git, data, logs. 70 files differ: 53 only in line endings (CRLF vs LF), identical content. Database migrations V1-V88 and the backend are identical, apart from the step 2a files and StrategyBuilderService.java.
- Newer on the E: drive (this copy is behind), frontend only:
  - Forced password change removed (owner decision 14 Dec): auth.service.ts, access.guard.ts, error.interceptor.ts, change-password.component.ts, app.component.ts (one line in isAuthPage), institutes.component.ts and people.component.ts wording. This copy's backend already has it removed, so the frontend here still expects a server signal that no longer comes.
  - stock-tracker.component.ts: Eligible 0-5% day picker, "Why is a stock in the list, or not?" check, RSI 45 NOT JUDGED TODAY tag, Stoch RSI cross wording.
  - fno-volume-sell.component.ts: the V88 four-condition rule and Strategy Details sheet. This copy still describes the older five-condition rule with a cross, which the backend no longer applies.
  - global.css: --series-ce and --series-pe colours (both themes). The Option Strike Price screen copied in today uses them, so its CE/PE bars have no colour here until these are added.
- Only in this copy: StrategyBuilderService.java update fix (a partial update keeps saved conditions, risk settings, universe, timeframe and so on). It came from the D:\ original, where the file was written at 20:16 on 15 Dec; it is not on E: main or on any E: branch or worktree.
- E:-only folders mvn_home, reports, runtime-tmp, uploads are runtime output, not code.
- Open: whether to bring the 11 newer frontend files and the two colours into this copy; whether the StrategyBuilderService fix should also go to the E: code (not done: the E: folder is not changed from here).

## Newer E: drive frontend files brought in (15 Dec 2026)
- On your instruction, copied from E:\Stock Market\TradeRakshak (read only): core/services/auth.service.ts, core/guards/access.guard.ts, core/interceptors/error.interceptor.ts, features/auth/change-password/change-password.component.ts, features/institute/institutes.component.ts, features/institute/people.component.ts, features/stock-tracker/stock-tracker.component.ts, features/futures-options/fno-volume-sell.component.ts, assets/styles/global.css (--series-ce, --series-pe). app.component.ts: isAuthPage line taken from E: by hand (the rest of the file keeps the revamp changes). Only files identical to the D:\ original were replaced, so no revamp work was overwritten. No passwordDue reference is left.
- The StrategyBuilderService.java fix that exists only here was not sent to E: (that folder is not changed from here).

## Security re-check (15 Dec 2026)
- PASS 1 Endpoint rules deny by default: PermissionInterceptor.java:52 (no rule -> operator only). Note: an install that already had logins runs acl_mode LOG, where refusals are only recorded.
- FAIL->FIXED 2 Protected tables: DataController.isProtectedCleanTable (line 2179) listed 11 tables written before V82-V89 and guarded only clean. Now: every acl_ table, application_settings, config_audit_log, audit_log, login_activity, login_history, user_management_audit, trading/tracker/ai audit logs, broker_connections, broker_sessions, mfa_settings, password_reset_tokens, user_trading_permissions, role_permissions, data_use_log added; the check now guards download (line 1336), upload (1389) and clean (1436). REMOVE DATABASE keeps its own typed-confirmation path (unchanged).
- PASS 3 Broker secrets: SecretCipher.java:62 AES/GCM; BrokerController.java:301 masks. The DataController download of broker_credentials/users was the leak; closed by item 2.
- PASS 4 Role assignment: AccessGuard.java:41 mayAssign; UsersController.java:36 and :63 requireAssignable.
- PASS 5 Demo accounts: application.yml:150 SEED_DEMO_USERS default false; DataInitializer.java:93.
- PASS 6 Weak JWT secret: application.yml:121 default contains CHANGE-THIS; LocalKeys.java:47 and :72 replace a weak key.
- PASS 7 No passwords in audit: AuditLog.java:30 and :59 drop password/secret/token/totp/pin/api_key keys.
- PASS 8 Self-registration off: AuthService.java:46 default false, :159 refuses.
- FAIL->FIXED 9 String-built SQL with user input (hand-escaped with esc/escSql), now bound parameters:
  - AdminManagementController.java:102, :128, :144 (email checks on create/update)
  - SubscriptionAdminController.java:67 (users search), :175-177 (subscriptions status/search), :242-246 (payments status/gateway/mode/search), :347 (plan_category)
  - EventCalendarService.java:186-195 (events filters), :320 (upsert duplicate check)
  - TradingController.java:1614-1618 (journal search/strategy/outcome)
  - Still string-built but not user input (left as is): server dates and constants in DataController:1555, EnterpriseController:371, TradingController:1362, EventCalendarService:230-232, BrokerFundsService:135/166; whitelisted symbol lists in DhanHistoricalBackfillService:2279/3462.
- NEW test controller/DataControllerProtectionTest.java.

## Data Lag Service, design 15.4/21.6 changes (15 Dec 2026)
- EDIT DataLagService.update: the Super Admin may change the platform value only. Any institute value is refused (below 30 with the SEBI reason, otherwise "locked"). Every change goes through AppConfigService.updateLockedSetting -> config_audit_log.
- EDIT DataLagController: GET /settings/data-lag and GET /settings/data-lag/use-log also call AccessGuard.requireOperator, so they stay admin-only while acl_mode is LOG.
- EDIT DataLagServiceTest: update test now checks platform-only.
- Screen reads through the cut-off: done in the next entry (your answer: students paper-trade on 30-day prices).

## Design layer: pop box, cards, KPI grid (15 Dec 2026)
- terminal.css: no @layer (checked). Added pop box parts (head, title, buttons, job rows, progress bar with warn/fail variants, meta line, shrunk pill, phone bottom sheet), card parts (.tcard-head/-title/-body/-foot), .kpi-grid (two columns on phones), .kpi-delta; reduced-motion covers the bar. Uses only existing tokens, so dark and light both work; no new colours, so tools/theme-codemod.py was not needed.
- NEW core/services/pop-box.service.ts (job list: upsert, remove, clearFinished) and shared/pop-box.component.ts (drag by the head, snaps to the nearest corner on release, corner button for keyboard users, shrink to a pill, remembers corner and size per login in localStorage; status as word and icon). Mounted in app.component.ts with @defer (on idle); hidden while no job is listed. No screen pushes jobs yet (Market Data Hub step).
- Already present from step 1: market colour tokens, .mk chips, KPI tiles, session chip, bottom navigation.

## Checks (15 Dec 2026, scratch copy outside this folder)
- mvnw -o test: 879 run, 879 pass.
- ng build --configuration production: passes. Warning: initial bundle 522.03 kB against the 512 kB budget (10.03 kB over). The pop box is in its own lazy chunk; the growth came mostly with the E: files above. Not fixed (warning only).
- Not run: migration V89 against a database; the app was not started; nothing checked in a browser.

## Data view: institute screens read 30-day prices (15 Dec 2026)
- Decision (yours): students paper-trade on 30-day delayed prices.
- How it works: one interceptor (security/DataViewInterceptor, registered after the permission check) takes the scope from the signed-in account on the server. For an INSTITUTE login it opens service/DataView for the request; while open, the shared price reads return the last daily close on or before the cut-off (DataLagService.closesOnOrBefore). Platform logins and jobs get no view and read live. No parameter, header or body is read to decide it.
- Deny by default for institutes: NEW resources/access/institute-data.txt lists every address an institute login may call, as `none` (no market data) or `lagged <screen>` (prices through the view; one data_use_log row per request). Any other address is refused to institute scope even if a permission is granted later, so a market screen stays closed until it is checked and listed. Listed: the 84 addresses the institute roles reach by default; 11 of them are `lagged`.
- Queries and reads changed (all parameterised):
  - NEW DataLagService.LAGGED_CLOSE_SQL: `SELECT DISTINCT ON (UPPER(COALESCE(symbol,''))) ... FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,''))='DAILY' AND UPPER(COALESCE(symbol,'')) IN (?..) AND trade_date >= ? AND trade_date <= ? AND close > 0` (uses idx_bmc_daily_usym_date; 60-day lookback; no new table, no copy of data).
  - NEW DataLagService.instituteUserIds: `SELECT id, role_code, institution_id FROM users WHERE id IN (?..)`.
  - StockTrackerService.executablePricePoints (daily-close query + live_price_quotes): under the view returns the delayed close instead. Callers covered: TradingController /positions/open, PnlDashboardService.dashboard (open positions), JournalMarketService equities, PositionMonitorService.
  - StockTrackerService.resolveCurrentPricesBatch (tracked_stocks + live quotes + bulk cache): under the view returns the delayed close, before the cache, so nothing delayed is cached for live callers. Callers covered: TradingController.applyLivePnl (trading dashboard, /trading/journal) and the 19 tracker callers (tracker screens are refused to institutes anyway).
  - StockTrackerService.liveCurrentPrices (live_price_quotes): returns nothing under the view.
  - JournalMarketService.currentPrices: F&O contracts get the last stored close on or before the cut-off, no broker call. JournalMarketService.closes: the `trade_date BETWEEN :f AND :t` upper bound is cut to the cut-off (journal_mark_prices and broker_market_candles). JournalMarketService.recordLive: stores nothing under the view. Covers /journal/v2, /open, /export, /equity-curve.
  - TradingController /order/preview and /order/submit (paper, and bulk orders through submitPaperOrder): the fill price is set on the server to the delayed close, whatever price the browser sent; no close -> 400 TRADING-DELAYED-PRICE. Real orders are refused to institute logins (403). The preview answer adds price, priceAsOf, priceSource.
  - PositionMonitorService.sweep (scheduled job, no request): positions owned by institute logins are judged on the delayed close; everyone else stays live.
- Jobs, the Data Hub and platform logins keep live access. /live-prices/* keep their own 403 for institutes.
- NEW tests: security/DataViewInterceptorTest (institute view opened and logged; unlisted market screens refused; headers X-Data-Scope / X-Institution-Id / X-Lag-Days and parameters scope / lag_days / institutionId change nothing; platform stays live whatever it claims; view closed after the request and never inherited), security/DataViewRulesTest (every address institute roles reach is listed; every line is a real address; the price screens are `lagged`), service/DataViewPriceTest (tracker and journal reads under the view return nothing after the cut-off and touch no live source; the delayed query binds the cut-off and the symbols; platform has no view). EDIT config/WebConfigCachingTest (bean for the new interceptor).
- Checks: mvnw -o test 895 run, 895 pass. ng build --configuration production passes (frontend unchanged; same 522.03 kB budget warning).
- Not done / open: (1) dates fixed in a later entry; (2) done in the next entry; (3) no database test: the delayed query has not been run against Postgres, the app was not started, nothing checked in a browser; (4) work moved to another thread inside a request does not carry the view (none found on the listed addresses); (5) the white-label host as a source of institute scope (white label not built).

## Trading screen shows the delayed fill price (15 Dec 2026)
- EDIT frontend features/trading/trading.component.ts (uses the existing DataLagService; the scope still comes from GET /tracker/data-lag, decided on the server):
  - Institute logins: the Price box becomes a read-only "Fill price" with a "Delayed 30 D" chip (amber, diamond icon, and the words), filled from the server's preview, with "Close of <date>, set by the server." under it.
  - Order Calculation panel and the confirm dialog show the fill price and "Close of <date>" whenever the server priced the order.
  - When the server has no close on or before the cut-off (400 TRADING-DELAYED-PRICE), the panel says so instead of showing an empty calculation.
  - Platform logins: unchanged (editable price, live quotes).
- Checks: ng build --configuration production passes (same 522.03 kB budget warning); mvnw -o test 895 run, 895 pass (backend unchanged in this step). Not checked in a browser.

## Institute paper trades dated on the cut-off session (15 Dec 2026)
- On the institute data view a paper trade now carries the session of the delayed close it was filled at, not today. Platform logins and jobs are unchanged (today).
- EDIT controller/TradingController.java: new sessionDay(req) / sessionTime(req) (the priceAsOf session, else the view's as-of session; the time is that session's 15:30 close).
  - paper BUY: paper_trades.entry_date and the trade id date.
  - paper SELL: paper_trades.exit_date, never earlier than the position's entry_date (query now also reads entry_date).
  - trading_journal: the ref date, and signal_at set to the session close whatever the browser sent. created_at, updated_at and order_placed_at keep the real time the row was written, and trading_audit_log keeps real time, so the audit trail stays true.
  - Portfolio summary "today P&L": exit_date = the session day on the view.
- EDIT service/PositionMonitorService.java: exits of institute positions (scheduled sweep and own sweep) are dated on the cut-off session; the volbreakout time-exit compares with that session and its candle check is now bounded `trade_date > ? AND trade_date <= ?`, so it never looks past the judged session (for platform positions the bound is today, so no change).
- NEW test service/DataViewSessionDateTest.java (session date and time on the view, browser signalAt ignored, platform keeps today; time-exit bound).
- Checks: mvnw -o test 897 run, 897 pass. ng build --configuration production passes (frontend unchanged; same 522.03 kB budget warning). Not run against a database; not checked in a browser.
- Open: rows already written before this change keep today's date (none exist outside a database where V89 has run).

## Bundle budget warning fixed (15 Dec 2026)
- Measured with ng build --stats-json: @angular/animations was 60.8 kB of the initial JavaScript, loaded by provideAnimations() in app.config.ts, while no component uses an animation.
- EDIT frontend/src/app/app.config.ts: provideAnimations() -> provideAnimationsAsync() (same @angular/platform-browser package, no new library). Animations now load on first use, outside the first page.
- Result: initial bundle 522.03 kB -> 462.26 kB (about 50 kB under the 512 kB budget); no warning. The budget in angular.json was not changed.
- Checks: ng build --configuration production passes with no warnings; mvnw -o test 897 run, 897 pass. Not checked in a browser.

## Local database migration attempt, V83-V89 (15 Dec 2026) - STOPPED at V84
- Target: local Postgres `traderakshak` (localhost:5432), which was at V82 (V83-V88 were pending as well). On your choice, all pending migrations were applied in order.
- Backup first: `backups/traderakshak-before-V83-V89-2026-12-15.dump` (pg_dump custom format, 95 MB, 350 tables of data, readable by pg_restore -l). Restore with pg_restore into a new database if ever needed.
- Run with the app's own Flyway 10.10 library and the application.yml settings (baseline-on-migrate, validate, out-of-order), no Spring context, so no seeders or jobs ran. Validation passed for 89 migrations.
- Result: V83 and V84 committed (23:03:30). While committing V85 a PostgreSQL backend process crashed (Windows Application Error: postgres.exe, exception 0xc0000409 in ucrtbase.dll). The server reset itself and crash recovery rolled V85 back completely. V86-V89 did not run. **The database is at V84, consistent**; V89 (data lag) is NOT applied.
- Checked after recovery: flyway history ends at V84 success; users 17, daily candles 1,094,478, login_activity (V84) present, no V85 rows, no data_use_log.
- The server log has no record of the crash: since 14 Dec 20:00 its log writer fails with "could not write to log file: Permission denied" (seen in the Windows Application event log), so the cause cannot be read from Postgres.
- Not retried: a second crash would again reset every connection on the server.

## V83-V89 tested on a restored copy (15 Dec 2026)
- Restored the pre-migration backup into a new database `traderakshak_v85test` (pg_restore --no-owner --no-tablespaces, 1 min 36 s, no errors; 1,761 MB; at V82 with the same 1,094,478 daily candles).
- Ran the same Flyway runner against the copy only: all 7 migrations V83-V89 applied in 0.185 s, success. No crash this time (the only Application Error / Windows Error Reporting events tonight are the three from the 23:03 crash).
- V89 checked on the copy: data.lag_days.institute = 30 (min 30, max 365, not editable), data.lag_days.platform = 0 (min 0, max 365, not editable); acl_permissions data_lag.view/edit/export (admin only) with ADMIN granted view and export; table data_use_log with its columns and two indexes.
- Reading: V85 is not the cause; the 23:03 crash did not repeat with the same SQL on the same server, so it looks transient (cause unknown while the server log cannot be written).
- State: main `traderakshak` still at V84 (untouched by this test). `traderakshak_v85test` still exists (1.7 GB) for comparison.

## V85-V89 applied to the local database (15 Dec 2026)
- On your go-ahead after the clean test run. Fresh backup first: `backups/traderakshak-at-V84-before-V85-V89-2026-12-15.dump` (95 MB, 352 tables of data).
- Flyway (same runner, same settings): V85, V86, V87, V88, V89 applied at 23:09:05 in 0.146 s, success. **Local `traderakshak` is now at V89.**
- Checked: flyway history V83-V89 all success; data.lag_days.institute 30 (min 30, max 365, not editable), data.lag_days.platform 0 (min 0, max 365, not editable); data_lag.view/edit/export admin-only, ADMIN has view and export; data_use_log present with 3 indexes (pkey + 2), 0 rows; users 17 and daily candles 1,094,478 unchanged; server not in recovery; no new crash in the Windows event log.
- Afterwards, on your instruction, the test copy `traderakshak_v85test` was dropped (no connections were open). Remaining databases: postgres, traderakshak (V89). Both backup files stay in `backups/`. The Postgres log-folder permission fault is not fixed.
- Note: the E: drive app shares this database; its code has V1-V88, the same files as here, so it now sees one migration (V89) it does not have. Flyway ignores a future migration by default, so it still starts; the two data_lag settings and three permissions are inert there.

## Data Lag screen for the Super Admin (15 Dec 2026)
- NEW frontend/src/app/features/data-lag/data-lag-settings.component.ts (`app-data-lag-settings`, route /admin/data-lag, perm data_lag.view):
  - Institute card: 30 days, "Locked by SEBI rule" chip, today's cut-off and as-of date, institute reads logged in the last 7 days. Not editable.
  - Platform card: current value (Live or n days) with the LIVE / CLOSE / DELAYED chip; for the Super Admin a form with the new value (0-365) and a required reason (5+ characters), a warning and a confirm when the value is above 0, Undo; the top-bar chip refreshes after a save. Other admins see "Only the Super Admin can change the platform lag."
  - Data-use log: From/To dates (last 30 days by default, IST) and Download CSV, shown with data_lag.export.
  - Change history: every change from config_audit_log (when, which setting, from, to, by, reason), table scrolls sideways on phones.
  - Status by word and icon as well as colour; uses existing tokens, so dark and light both work.
- EDIT controller/DataLagController.java: GET /settings/data-lag also returns institute_now and platform_now (today's cut-off per scope), can_edit (decided on the server: Super Admin), history (last 50 changes) and institute_reads_7d. No new endpoint.
- EDIT service/DataLagService.java: history(limit) and useLogCount(from, to), both parameterised; update() now refuses a change without a reason of at least 5 characters.
- EDIT resources/access/admin-screens.txt (app-data-lag-settings), frontend app.routes.ts (route).
- NEW db/migration V90__data_lag_screen.sql: acl_menu_items row `data_lag` (Administration, "Data Lag", /admin/data-lag, data_lag.view, for_admin). No new permission (V89 has them); data_lag.edit stays granted to no role.
- EDIT tests: DataLagServiceTest checks the reason rule.
- Checks: ng build --configuration production passes, no warnings; mvnw -o test 897 run, 897 pass. V90 dry-run on the local database inside a transaction that was rolled back: inserts one row, no error. Not checked in a browser.
- V90 applied to the local `traderakshak` on your go-ahead (23:17:52, 0.011 s, success) after a backup: `backups/traderakshak-at-V89-before-V90-2026-12-15.dump` (95 MB). Checked: flyway history ends at V90; menu row data_lag (Administration, "Data Lag", /admin/data-lag, data_lag.view, admin only, sort 165) present; server not in recovery; no crash in the Windows event log. The E: drive app (code to V88) now sees two migrations it lacks (V89, V90); Flyway ignores future migrations by default.

## Market Intelligence dashboard (15-16 Dec 2026)
- NEW frontend features/market-intel/market-intel.component.ts (`app-market-intel`, perm tracker.view). Route /market-breadth loads it; the old screen is now /market-breadth/classic. Tabs: Overview, Breadth, Sectors (heatmap/table/drawer), History, Alerts, Coverage, Download. Shows "No data" instead of zero. Heatmap colours are blue/orange, always with arrows. The tab strip scrolls on phones.
- NEW controller/MarketIntelController.java: GET /tracker/intel and GET /tracker/intel/export?what=status|sectors.
- NEW service/MarketIntelService.java:
  - Platform logins: live engine plus a live sector scan, cached for 10 minutes.
  - Institute logins: the stored market_health_history row on or before the cut-off, with the breakdown rebuilt from it; sector_snapshot rows, index closes and the CSV are all bounded the same way. The live engine is never called.
- NEW service/SectorSnapshotService.java: weekdays and Saturday at 16:15–23:15 and 08:15. Each run writes the newest daily session only if it is missing, as one transaction.
- NEW migration V91__sector_snapshot.sql (table plus an index). NOT applied to the local database.
- EDIT MarketRegimeService: one shared score-breakdown formula (scoreBreakdown) used by the engine and the rebuild; history(limit, onOrBefore) and historyCsv(limit, onOrBefore); LIMIT is now a bound parameter.
- Access: endpoints.txt (2 lines, tracker.view); institute-data.txt (2 lines, lagged); admin-screens.txt (app-market-intel).
- NEW test MarketIntelServiceTest (10 tests).
- Checks: ng build --configuration production passes with no warnings (market-intel chunk 42.8 kB); mvnw -o test: 907 run, 907 pass.
- 16 Dec: ran the build from the Terminal panel on port 8095 against a COPY of the database (traderakshak_preview; broker tokens and secrets wiped in the copy so nothing can reach the broker). V90 and V91 applied cleanly on the copy. The copy has no Nifty 500 member list, so a stand-in list (500 symbols with the most daily candles, source PREVIEW-STAND-IN) was added to the copy only. Fixes from the screenshots: score moved below the gauge needle, KPI cards 3 per row (2 on phones), breakdown figures no longer wrap, index closes rounded to 2 decimals. Screenshots in screenshots/phase2-market-intel/ (1280 and 390 px). The local sector data has no sector names (all "Unclassified").
- Open: no Super Admin switch for the illustrative size guide yet (it is hidden for institute logins). The local DB has only 4 history rows, none on or before the cut-off, so institute logins will see "No data".

## Phase 3: roles, permissions, accounts (16 Dec 2026)
- NEW migration V92__accounts_templates_ceiling_mfa.sql. Applied to the preview COPY only (traderakshak_preview), NOT to the local database.
  - users: status_reason, status_changed_at/by, deleted_at, status_before_delete; old "blocked" becomes "suspended".
  - New tables: account_status_history, acl_role_templates, acl_template_permissions, acl_user_templates, acl_institute_permissions (the ceiling), mfa_challenge. mfa_settings gets last_used_step (stops a code being used twice).
  - New permissions (administrators only): accounts.view/edit/delete, employee_templates.view/edit/assign, institute_ceiling.view/edit. ADMIN gets accounts.view/edit, employee_templates.view, institute_ceiling.view. Menu items from acl_menu_items: Accounts, Employee templates, Institute ceiling, Two-factor (Settings, everyone).
  - Seven employee templates: Support, Sales, Finance, Content, Brand setup (empty until white label exists), Data operator, Data admin.
  - Settings: security.mfa.admin_mode=PROMPT, security.password.breach_check_online=true, security.lockout.admin_after=5, user_after=10, minutes=15, slow_from=3.
- Two-factor (security/Totp.java, service/TwoFactorService.java, SecurityAccessController):
  - Authenticator-app codes (RFC 6238; checked against the RFC test vectors), one step of clock drift allowed, replay refused. 10 one-time backup codes, stored hashed.
  - The secret is encrypted with SecretCipher, shown once at set-up, never returned again and never logged (checked in the log and in the copy's database).
  - Sign-in: a right password on a login with two-factor returns a 5-minute ticket and no token; POST /auth/mfa/verify finishes it (5 tries).
  - Required for Super Admin, Admin and Staff. Mode PROMPT (default): they are sent to the set-up screen at every sign-in until done. Mode ENFORCE: every other address refuses with MFA-SETUP until done. OFF: not asked. Admin logins cannot turn it off themselves; another admin can clear it from Accounts (lost phone) with a reason.
- Password rules (security/PasswordPolicy.java): 15 characters minimum, or 8 with two-factor on; up to 128; no forced symbols; refuses common and breached passwords, all-one-character passwords and ones equal to the email or name.
  - The online breached-password check sends only the first 5 characters of the SHA-1 hash (k-anonymity), gives up after 3 s, and is skipped if it fails.
  - The rules apply only when a password is set or changed. Nobody is forced to change an existing one.
- Lockout: admins after 5 wrong passwords, others after 10, for 15 minutes; a growing pause from the 3rd failure. Messages now say Pending, Locked or Suspended; a deleted login gets the same answer as a wrong password.
- Accounts (service/AccountStatusService.java, controller/AccountsController.java, screen /admin/accounts `app-accounts`):
  - Statuses Pending, Active, Locked, Inactive, Suspended, Deleted. Every change needs a reason (5+ characters), goes into account_status_history and the audit log, and is shown in the History pop-up.
  - Delete is soft and can be restored within 30 days, back to the earlier status. User IDs are never reused.
  - Suspend and delete pause the login's broker connections.
  - Still refused: changing your own login and switching off the last active Super Admin. NEW: switching off an institute's last active Institute Admin is refused too.
- Employee templates (`app-employee-templates`, /admin/employee-templates): edit a template; apply it to a Staff login, which replaces their own grants with exactly the template. Nobody can grant or template a permission they do not hold, and nobody changes their own access.
- Institute ceiling (`app-institute-ceiling`, /admin/institute-ceiling): what an institute may hold. It is applied when access is worked out (PermissionService.effective), so removing a permission takes it from every login of that institute at once. No rows = no ceiling. An Institute Admin passes permissions to their own facilitators and students only within the ceiling and within what they hold (GET/PUT /institute/people/{id}/permissions).
- Two-factor screen (`app-two-factor`, /two-factor, everyone): set up, backup codes (copy, print), new codes, turn off (non-admins only). The login screen has a second step for the code.
- Access: endpoints.txt has 21 new lines (auth/mfa/verify is public; two-factor is signed_in; the rest use the new permissions). institute-data.txt has 8 lines (no market data). admin-screens.txt has app-accounts, app-employee-templates and app-institute-ceiling. app-two-factor is open to all logins, so it is not on the admin list.
- Tests: NEW Phase3SecurityTest (7) and AccountStatusServiceTest (5). PasswordPolicy now makes its HTTP client on first use; before, merely loading the class opened a socket.
- Checks: ng build --configuration production passes with no warnings. mvnw -o test: 919 run, 919 pass. Preview on port 8095 against the copy: V92 applied cleanly. Two-factor was set up, signed out and signed in again with a code, end to end. Screenshots in screenshots/phase3-accounts/ (1280 and 390 px). The two frames showing the test key and backup codes were not saved.
- NOT done in Phase 3:
  - Limiting an employee to named institutes or distributors (design 2, "scope") is not built; employees see what their permissions allow, everywhere.
  - Suspending does not yet cancel open trade intents or live checks (those arrive in later phases).
  - Email/SMS alerts for status changes wait for the Phase 6 notification centre.
  - The online breached-password check was not exercised here: the sandbox has no internet. It is skipped when unreachable.
  - V92 is not applied to the local database. It needs the same restore-and-test routine as V85-V90 before the local DB.

## Phase 4: generic broker layer and Market Data Hub (16 Dec 2026)
- NEW migration V93__generic_broker.sql: tables broker, broker_field, broker_connection, secret_vault (one encrypted row per secret field), data_upload_batch, data_upload_row, data_quarantine, data_hub_request (a database CHECK stops the asker approving their own request). Permissions data_hub.view/create/delete/approve (admin only) and fii_dii.view; menu items Broker connections, Market Data Hub, FII / DII flows.
  - Broker catalogue: Dhan (working), and Angel One, Fyers and Groww as connect-only. Login fields were checked against each broker's developer docs (Angel One against its official SDK README, because its docs site would not render). Angel One: API key, client code, PIN, TOTP secret. Fyers: client (app) ID, secret key, redirect URL, Fyers ID. Groww: API key, API secret, TOTP secret.
  - Existing Dhan connections are linked to broker_connection. Their secrets stay in broker_credentials, where the Dhan adapter reads them; nothing was copied.
- Broker connections screen (`app-broker-connections`, /broker/connections). The connect form is drawn from broker_field.
  - Health chips always carry text and an arrow, never colour alone. There are Test, Replace (per secret field) and Static IP buttons; the static IP must be a public address.
  - Secrets are write-only: the API returns only "stored yes/no". Each one is encrypted on its own (SecretCipher, `enc1:`) and removed from audit entries.
  - For Dhan, Test runs the existing token check. For the other three it checks the details are complete and says plainly that their adapter is not built.
- Market Data Hub (`app-data-hub`, /admin/data-hub), in four tabs:
  - Upload: choose a template, download it, check the file, preview, then commit or discard. Each upload can be rolled back. Rollback is refused if a later upload changed the same days; if earlier figures were overwritten, they are put back.
  - Uploads also accept NSE's own FII/DII file: its headings are recognised and its title line is skipped.
  - Quarantine: failed rows wait at 10 per page. Each can be discarded, or fixed and re-checked as a new upload.
  - Tables: a viewer over a fixed list of tables, 10 rows per page. Columns whose names look like secrets are never shown.
  - Cleanup & approvals: a delete-by-date preview, then a request that a second person must approve.
  - Progress shows in the pop-box job list.
  - FII/DII rows go into the existing master table institutional_activity (data source 4 "Manual Entry"), with each change kept in institutional_activity_revision. No second FII table was made.
- FII / DII flows screen (`app-fii-dii`, /fii-dii): latest net figures, the sum of the sessions shown, and a table with ▲ bought / ▼ sold bars. It is bounded by the reader's data cut-off from DataLagService; institute logins get the 30-day delay and their reads are logged (institute-data.txt `lagged fii_dii`). A delay notice shows only when there is a delay.
- Fixed along the way:
  - FII/DII asks the shared list query once per category. Leaving the category out made Hibernate fail with "Gap between ?2 and ?4".
  - The table viewer and cleanup preview send dates as text, not milliseconds.
  - A row estimate is no longer shown as "~0" for a table that has never been analysed.
- Access: endpoints.txt has 22 new lines (broker-hub 7, fii-dii 1, data-hub 14), and institute-data.txt 2. admin-screens.txt has app-data-hub. Broker connections and FII/DII are open to logins that hold the permission, so they are not on the admin list.
- Tests: NEW Phase4BrokerDataHubTest (9). mvnw -o test: 928 run, 928 pass. ng build --configuration production passes.
- Checked on the preview copy (port 8095):
  - V93 applied cleanly.
  - A test Angel One connection was added with made-up values. GET /api/broker-hub contained none of them and no `enc1:`. The log and audit_log contain none of them. secret_vault holds only `enc1:` ciphertext.
  - An NSE-style file was uploaded: 3 good rows, 2 sent to quarantine with reasons. It was committed (3 new), shown on FII/DII, then rolled back (3 removed).
  - Screenshots in screenshots/phase4-broker-datahub/ at 1280 and 390 px. The pane shows the leftmost ~1024 px of the 1280 layout; the page itself has no sideways overflow.
- NOT done in Phase 4:
  - Dhan secrets are not moved into secret_vault, and the Dhan adapter does not read it. broker_credentials is still Dhan's store.
  - There are no adapters for Angel One, Fyers or Groww. They can be connected and checked for completeness only; prices and orders still come only from Dhan.
  - Angel One's token lifetime and static-IP rule are not confirmed from its docs.
  - Backup, restore and archive-clear are not built. Only cleanup has the second-person approval.
  - The progress pop box, Retry and Continue-after-failure cover Data Hub actions only, not the existing fetch jobs.
  - Only the FII/DII cash template exists. Other datasets need their own templates.
  - V93 is not on the local database (copy only).

## Phase 5: Strategy Builder embed and screen re-skin (16 Dec 2026)
- The Strategy Builder from TradeRakshak-Strategy-Builder-source.zip is brought in from the earlier, tested integration (E: branch `feature/strategy-builder`, 9 commits, never merged there). It was ported here, not rewritten.
  - Module source: tools/strategy-builder (with its own tests).
  - Built page bundle: frontend/src/assets/strategy-builder.
  - Server engine: backend/src/main/resources/strategy-builder/engine.mjs (Node 20+, one job at a time).
  - Java: controller/SbController, service/strategybuilder/*, security/StrategyBuilderFlag.
- Covers F1-F8 and F10-F11: wizard and condition builder; strategies with versions, drafts, duplicate, archive and JSON export; backtest with charges, the trade ledger, CSV and print; optimisation; compare; paper trading on simulated fills; notifications. F9 and F12 are deferred, as the brief says.
- NEW migration V94__strategy_builder_v2.sql (the branch's V89, renumbered because V89-V93 are taken here) and its hand-run undo, db/rollback/postgresql/V94__strategy_builder_v2_down.sql. The tables are strategy, strategy_version, backtest_run, backtest_trade, optimization_job, paper_session and paper_trade.
- Switch: Application Settings > New Strategy Builder (`feature.strategy_builder_v2`), default OFF. Off, /strategy-builder is the scanner as before. On, the scanner moves to /strategy-builder/scanner. Limits and engine settings are under STRATEGY_BUILDER.
- NEW test windows (SbRuns.checkWindow), enforced on the server: daily and weekly up to 3 years, hourly up to 1 year, below one hour up to 6 months. Every window ends at the login's data cut-off from DataLagService, which is 30 days back for institute logins. Longer windows, or an end after the cut-off, are refused with a plain message.
- Institute scope (institute-data.txt): the builder's data, backtest and optimisation addresses are `lagged strategy_builder`, so their reads are logged; strategy editing is `none`. Paper trading is not listed, so institute logins are refused it, because it follows today's prices.
- Re-skin, with no change to logic or calls:
  - Watchlist: a table instead of raw JSON, with empty and error states.
  - Screener: a table with every column. /api/screener has no server address, so the screen now says so and points to the Strategy Builder instead of showing a blank page.
  - Stock Ranking and Unusual Alerts: decorative emoji dropped from their headings.
  - Stock Upload and Qualified Stocks already use the design layer; at 390 px they have no sideways page overflow, and their tables scroll.
- Access: endpoints.txt has 37 new /api/sb lines (my_logic.*), and /api/sb/ is added to the interceptor's checked prefixes. No new admin screen: app-strategy-module needs my_logic.view, so it is not on admin-screens.txt (AdminScreenFilesTest passes).
- Tests: StrategyBuilderFlagTest and SbMarketDataTest came with the port. NEW SbWindowTest (4). mvnw -o test: 943 run, 943 pass. ng build --configuration production passes. StrategyBuilderIT and StrategyBuilderMigrationIT came too; they use throw-away databases of their own and do not run under `mvn test`.
- Checked on the preview copy:
  - V94 applied cleanly.
  - With the switch on (preview copy only), a strategy (RSI ≥ 45 and close > EMA 20, 10 large stocks) ran a 1-year daily backtest through the Node engine on stored NSE prices: 05 Dec 2025 → 04 Dec 2026, 209 trades.
  - A 5-year request was refused: "A test on this bar size may cover at most 3 years."
  - Screenshots in screenshots/phase5-strategy-builder/.
- NOT done in Phase 5:
  - The module runs daily and weekly bars only (first-release decision). Hourly and sub-hour backtests need intraday bars, which local storage lacks for Nov-2025 to Oct-2026 and for 5-minute bars; the window rules are in place for when they arrive.
  - The page still offers a 5Y range button. The server refuses it; removing the button needs a module rebuild (npm in tools/strategy-builder).
  - The Nifty 50 / 100 / 200 lists are empty in the local copy (no index membership rows), so those universes say "list is empty" here. The server has them.
  - The module's charge rates are still unconfirmed (see the integration notes). They differ from the app's own.
  - No "Opportunity Scanner" screen exists in this code. The closest, the Screener stub, was re-skinned.
  - V94 is not on the local database (copy only). The Node engine on the server needs Node 20+ once the switch is turned on.

## Phase 6: notification centre, System Issue and Feedback desks (16 Dec 2026)
- Built to TradeRakshak_Feedback_SystemIssue_Design (Part C). One request flow for everyone; two separate desks.
  - **System issues** are numbered SI-YYMM-NNNN. Statuses: New → Assigned → In progress → (Waiting on user) → Resolved → Closed, plus Reopened.
  - **Feedback** is numbered FB-YYMM-NNNN. Statuses: Submitted → Under review → Planned → Released → Closed, or Declined (a reason is required and the user sees it).
- NEW migration V95__support_desk_notifications.sql. It extends the existing tables instead of adding second copies (no-duplicate rule):
  - support_tickets gains ref_no, impact, steps, SLA due times, pause fields, escalation marks, reopen count and version. Old rows are converted: Open → NEW; High/Medium/Low → P2/P3/P4.
  - feedback gains ref_no, category, title, owner, decision reason and version.
  - ticket_messages is now used for replies on both kinds, through parent_type.
  - notification_delivery_log holds the in-app notices, with a new `link` column.
  - New tables: support_status_history (the timeline), support_sla_policy (targets, Super Admin editable) and support_ref_counter (gap-free numbers).
  - New permissions: issue_desk.view, feedback_desk.view, support_sla.edit (admin-only) and notifications.view (every role). New templates: "System Issue Executive" and "Feedback Executive". Four menu entries.
- SLA (SupportSla, SupportDeskService):
  - The impact suggests the priority: many blocked or security → P1; blocked → P2; workaround → P3; cosmetic → P4.
  - P1 is 15 min to respond and 2 h to resolve, on a 24x7 clock. P2 to P4 count business hours, Mon–Fri 09:00–18:00 IST, with NSE holidays off.
  - Waiting on user pauses both clocks and keeps the minutes left; the raiser's reply resumes them.
  - A job runs every minute. It sends one due-soon notice at 75% of the time used and one breach escalation to Super Admins and the desk. It auto-closes Resolved tickets after 3 business days.
  - Reopen is allowed within 7 days of resolution. The raiser can give a 1–5 satisfaction score.
  - Changing priority needs a reason, which goes to the timeline and the audit log.
- Visibility is decided on the server for every read and write:
  - Others see their own requests.
  - An Institute Admin sees the institute's; a Facilitator sees their own and their students' (users.parent_user_id).
  - The issue desk sees only issues, and the feedback desk only feedback.
  - A ticket outside scope answers 404. Staff-only notes are never sent to the raiser. A stale update answers 409.
- Excel, with the two supplied templates (shipped unchanged in resources/support-templates):
  - Each desk can download its template, upload a filled one and export its queue.
  - The upload checks every row: User ID exists, list values match the template's Lists sheet, mandatory cells, Observed On as DD-MM-YYYY HH:MM, at most 500 rows. Header names and order must match exactly, and a cell that looks like a password, OTP, PIN or long account number is refused.
  - Each row gets its own errors. Nothing is imported while any row fails; a clean file is previewed first, then imported for the user named on each row, and the timeline says it came from Excel.
  - The module, category and impact lists now match the templates.
- The old Issues and Feedback forms (/api/issues, /api/feedback) now go through the same service, so they get numbers, SLA and notices too. A rating the old form never asked for is stored as not given.
- Screens:
  - Notifications (/notification-center) and a header bell with the unread count. The /notifications address stays the existing notification settings page.
  - My Requests (/support/requests): raise, list, timeline, reply, reopen and rate.
  - System Issue Desk and Feedback Desk (/admin/issue-desk and /admin/feedback-desk, one component, app-support-desk): KPIs, a queue sorted by time left, assign to me, move, priority with reason, staff notes, and Super Admin response targets.
  - Every status and priority chip carries its words, and breaches add ⚠. Tables scroll sideways.
- Access:
  - endpoints.txt: 20 new lines (/api/support/*, /api/notification-center/*).
  - institute-data.txt: the same addresses as `none` (no market data).
  - admin-screens.txt: app-support-desk. app-my-requests and app-notification-center are open screens, so they are not listed.
- Tests: NEW SupportExcelTest (5): moved column, row errors, secret guard, clean import, wrong desk. NEW SupportDeskTest (9) covers business-hour maths with a holiday, P1 on the 24x7 clock, impact to priority, student/institute/facilitator scope, desk separation (403 both ways), flows and the 7-day reopen. mvnw -o test: 957 run, 957 pass. ng build --configuration production passes.
- Checked on the preview copy, with V95 applied, through the API:
  - Student 1 raised SI-2612-0001 as P1; Student 2 got 404 opening it, and the student got 403 on the desk.
  - Assign, then a second update with the old version: 409.
  - The student saw the public reply but not the staff note, and was refused a staff note (403).
  - Waiting on user paused the SLA; the student's reply moved it to In progress.
  - The trainer saw the linked student's issue only. The link was set in the preview copy only, because the demo students have no facilitator there.
  - With a due time backdated, the breach notice fired once, within 2.5 minutes.
  - The old form produced SI-2612-0002.
  - Excel: the template download was byte-identical to the supplied file, and export returned a workbook. An empty template or a non-Excel file was refused with a plain message, and a student was refused the export (403).
  - Screenshots in screenshots/phase6-support/ (1280 and 390).
- NOT done in Phase 6:
  - Notification centre, design section 12: email, SMS and browser push are not sent (in-app only). Preferences by category and channel, quiet hours, dedupe and retry are not built. The existing Notification Settings page is unchanged. notification_delivery_log is ready for more channels.
  - Attachments, the malware scan and screenshot capture are not built.
  - Known-incident banner, duplicate merge (the merged_into column exists, no screen), the 90-day VOC report and CSAT/SLA reports.
  - On a phone the header's status chips push the bell off-screen; the Notifications menu entry reaches the page. The header overflow is older.
  - V95 is not on the local database (copy only).

## Phase 7: white label and institute learning (16 Dec 2026)

- NEW migration V96__white_label_learning.sql:
  - brand_version (numbered versions; 0 is the draft, one live per institute), brand_asset (re-saved PNG/JPEG logos and favicon) and brand_domain (sub-domain now; custom domain with CNAME + TXT proof).
  - Learning: lessons.pdf_url, quiz_questions.chart_symbol, quiz_attempts.deadline_at, a new journal_comment table, and fee receipts (student_fee_payments.batch_id, receipt_no, fee_due, is_void, void_reason; fee_receipt_counter).
  - Permissions: white_label.edit (Super Admin, any institute), brand.edit (Institute Admin, own institute), learning.view (Institute, Facilitator, Student), learning.edit (Institute, Facilitator) and fees.edit (Institute). Menu entries for each.
- White label (design section 11):
  - Draft, then publish as version 1, 2, 3…; re-publish any earlier version (rollback). Every publish is audited.
  - The live preview shows the login page or "View as student": the institute's colours around the fixed up, down and warning colours and the DELAYED 30 D chip.
  - Checks before publishing: text on the primary and accent colours must reach 4.5:1, brand colours too close to the market colours are refused, and names that imitate the platform, a broker, an exchange or a regulator are reserved.
  - Logos: PNG or JPEG under 200 KB and 2000 px, re-drawn on the server; SVG is refused.
  - XML export and import (import becomes the draft after the same checks; no DTD or external entities).
  - Sub-domain under the platform domain; custom domain with a TXT code and CNAME, checked through DNS; only Super Admin marks it verified, and a verified domain that stops resolving is marked dangling.
  - Students, facilitators and the Institute Admin see their institute's name, colours, footer line and login page; modules the institute switches off leave the menu (support, notifications and profile always stay). "Powered by TradeRakshak" can be hidden by Super Admin only.
- Learning (design section 17), on the existing teaching tables:
  - Courses & Batches (/learning/manage): courses with modules and lessons (text, PDF link, video or image link, https only), publish, tests with multiple-choice questions, batches with seats and dates, enrol and remove, live classes (Zoom or Meet link plus recording link; the batch is told), progress per batch (lessons, best score, attempts, certificate, paper trades), and a read-only view of a student's trade journal with facilitator comments.
  - An Institute Admin manages the whole institute; a facilitator only their own courses and the batches they teach. Students can comment on nothing and see only their own data.
  - My Learning (/learning): enrolled and free courses, lessons, timed tests (the server sets the deadline and scores; answers are never sent before submit, late answers score 0), live classes, comments on the student's journal, and a printable certificate.
  - A certificate is issued once every published lesson is done and every published test is passed. Anyone can check it by its verification code at /api/learning/certificates/verify/{code} (name, course, date only).
  - Fee Records (/learning/fees, Institute Admin): record cash, bank, UPI or cheque payments with receipt numbers RCPT-YYYY-NNNNN, balances by student and batch, printable receipt, void with a reason (never edit or delete), CSV export. No payment gateway.
- Access:
  - endpoints.txt: 15 /api/brand lines and 39 /api/learning lines. GET /api/brand/public, /api/brand/asset/* and /api/learning/certificates/verify/* are public (also permitAll in SecurityConfig).
  - institute-data.txt: all of them `none` (no market data).
  - admin-screens.txt: app-white-label. app-institute-brand, app-brand-editor, app-learning-manage, app-my-learning and app-fee-records are open screens, so they are not listed.
- Fixes found while checking: certificates need an enrolment, so a free course taken without a batch gets a self-enrolment; batch dates are required (the table needs them); the fee date used the UTC day (yesterday before 05:30 IST); new form fields had no border; the brand editor ran off a phone screen.
- Tests: NEW BrandRulesTest (5) and NEW LearningRulesTest (4: https-only links, text limits, ISO dates, CSV formula guard). mvnw -o test: 966 run, 966 pass. ng build --configuration production passes.
- Checked on the preview copy, with V96 applied, through the API and the browser:
  - An empty course could not be published (409); an http:// video link was refused; a facilitator could not edit the Institute Admin's course (403); a one-seat batch refused a second student (409).
  - Student 1 finished both lessons and passed the test (100%); certificate TR-CERT-2026-… was issued and verified publicly. Student 2 got 404 on it, and a second submit of the same attempt got 409.
  - The trainer commented on Student 1's journal (the student was told) and got 403 on Student 2, who is not in the trainer's batch.
  - Fees: RCPT-2026-00001 and 00002, a future date refused, a short void reason refused, void kept the row struck through, the CSV export prefixed a "=" cell, and the trainer got 403 on fees.
  - Brand: grey #777777 failed the contrast check and could not be published (409); "NSE Official Academy" was reserved; the institute could not open the platform brand (403) or hide Powered by. Version 1 published; Student 1 then saw the academy brand and lost the Strategy Builder menu entry.
  - Screenshots at 1280 and 390 in screenshots/phase7-learning/ and screenshots/phase7-white-label/.
- NOT done in Phase 7:
  - Learner identity check (mobile and email codes, ID upload, staff review): one-time codes need an SMS and email provider, and storing ID documents needs the legal sign-off (Decision 16).
  - Protected video playback (signed links, moving watermark, one session per learner, view log): lessons are links to outside sites, so there is nothing on the platform to sign or watermark. This needs video hosting on the platform first.
  - The plan check that white label is included in the institute's plan is not enforced; brand-setup staff are not limited to their assigned institutes (white_label.edit opens every institute).
  - white_label.platform_domain is empty, so sub-domains cannot be issued until it is set; custom-domain TLS certificates are not issued.
  - Certificates print from the browser; there is no PDF file and no QR code.
  - Test charts name a symbol only; the chart is not drawn inside the test.
  - V96 is not on the local database (copy only).

## Phase 8: live logic check (skipped)

- Not built. The brief puts it after the legal confirmation (Decision 6), and that has not arrived. Nothing in the code depends on it.

## Phase 9: distributor network, income and TDS (2026-12-16)

- NEW migration V97__distributor_income.sql:
  - distributor_node: levels 1 to 3 (level 1 has no upline; 2 and 3 must have one), a unique referral code, status ACTIVE / SUSPENDED / CLOSED, a PAN-checked flag, and legacy_agent_id.
  - income_rule: dated, one product, event (sale or renewal) and level each, percent or fixed, optional cap and hold days. Two rules never overlap in dates.
  - tds_rule: dated section, rate, rate without a checked PAN, and a yearly threshold.
  - income_entry: kind SALE, RENEWAL, OTHER or REVERSAL.
  - other_income: needs a second person to approve.
  - income_statement: with a counter per financial year.
  - Database triggers refuse any UPDATE or DELETE of a statement, and any change to an entry except attaching it to a statement once.
  - Agent merge: agents become level-1 nodes, their sub-agents level 2 and 3; agent logins become level-1 distributors. RETAIL logins in the network become role distributor.
  - Permissions:
    - distributor.view: Distributor role, its own data only. It is a separate module because modules with any admin-only function are admin screens.
    - distribution.edit and distribution.approve: admin-only.
  - Menu: Administration › Distribution (/admin/distribution) and Distributor › My Network & Income (/distributor).
- NEW migration V98__distributor_landing.sql: the My Network & Income menu entry sorts first, so a distributor lands there. Only the Distributor role holds it, so nobody else's landing page changes.
- Distribution admin (/admin/distribution), with tabs Network, Income rules, Sales & entries, Other income, Statements, TDS and Calculator:
  - Network: add a login under an upline (level = upline + 1, at most 3, upline must be active); set status and PAN checked.
  - Income rules: add and close dated rules. Overlaps are refused; the three levels' percent rules for one product and event may not add up to more than 100%. A rule can only be closed earlier, and never before income it already paid.
  - Sales: book a sale or renewal by seller or referral code, with an invoice or payment reference. One entry is made for each active person in the chain that a rule covers. A reference can be booked once, and a sale nobody earns from is refused.
  - Reverse an entry with a reason (at most once; a reversal is a new negative entry).
  - Other income (prizes, adjustments): requested by one admin, approved or rejected by another.
  - Statements: for one distributor and one period that ended yesterday or earlier, inside one financial year, with no overlap. A statement collects every released entry not yet on a statement, including earlier leftovers. TDS follows the rule in force on the last day; the threshold counts the whole financial year, so the first statement that crosses it deducts on the full year's income. The higher rate applies while the PAN is not checked. The distributor is told.
  - Calculator: previews a split for a seller or a level and saves nothing.
- My Network & Income (/distributor, Distributor login):
  - Referral code, level, upline and status.
  - Held, released and stated totals, and the team two levels down.
  - Every entry with its state in words (⏳ Held to date, ✓ Released, ▣ Stated), not colour only.
  - Statements to view and print, and the same calculator, fixed to the distributor's own chain.
- Distributor login enabled: the Distributor card on the login page works, AUTH-010 is gone, and the role gets its own permissions instead of none.
- Access:
  - endpoints.txt: 18 /api/distribution lines.
    - GET /me and /me/statements/{id}: distributor.view.
    - POST /calculator: distributor.view|distribution.edit.
    - /admin/* : distribution.edit.
    - /admin/other-income/{id}/approve and /reject: distribution.approve.
  - institute-data.txt: all `none`.
  - admin-screens.txt: app-distribution-admin. app-my-income and app-statement-view are open screens, so they are not listed.
- Fixes found while checking:
  - Dates came back as epoch numbers; they are now YYYY-MM-DD.
  - A distributor landed on Notifications; now they land on their own page.
  - The statement's "PAN not checked" note read today's flag rather than the one at issue; removed, since the printed rate already records it.
- Tests:
  - NEW DistributionRulesTest (4): percent, fixed and cap; financial year; TDS threshold catch-up; input checks.
  - PermissionsIT now checks that a distributor signs in, reads /api/distribution/me (200) and is refused the admin overview (403).
  - mvnw -o test: 970 run, 970 pass. ng build --configuration production passes.
- Checked on the preview copy, with V97 and V98 applied:
  - Network:
    - agentl2 became a level-1 distributor; two RETAIL logins were added at levels 2 and 3.
    - A downline under level 3 was refused (409).
  - Rules:
    - Rules were L3 20%, L2 10% capped at ₹500, and L1 ₹200 fixed with a 30-day hold.
    - An overlapping rule was refused; 60% + 50% was refused as over 100%.
    - The calculator on ₹10,000 showed ₹2,000 / ₹500 (capped) / ₹200 held to 15 Jan.
  - Sales:
    - Booking a sale made 3 entries; the same invoice again was refused (409).
    - A renewal with no rule was refused, with nothing booked.
    - A reversal was accepted once, and the second attempt was refused.
  - Other income:
    - ₹15,000 other income could not be approved by the person who asked (403); a second admin approved it.
  - Statements:
    - Without a TDS rule, the statement was refused. With 194H 2% / 20% and a ₹20,000 threshold (test values only), IS-2026-27-00001 (₹2,000, TDS 0) and IS-2026-27-00002 were issued.
    - Overlapping periods and periods ending today were refused.
    - psql UPDATE and DELETE on income_entry and income_statement were refused by the triggers.
  - Distributor login:
    - The distributor signed in and landed on /distributor, and saw only their own menu.
    - The distributor got 403 on the admin overview and on booking a sale, and 404 on another distributor's statement. Their calculator showed only their own share.
  - No pin, TOTP, secret, password or token field in any distribution response.
  - Screenshots at 1280 and 390 in screenshots/phase9-distribution/.
  - The preview's compliance@demo.local was made a platform admin, in the copy only, to act as the second approver.
- NOT done in Phase 9:
  - Sales are booked by hand; payments and subscriptions do not book income automatically.
  - The referral code is not asked for at sign-up yet.
  - No payout or bank transfer, and no Form 16A.
  - No TDS rate is seeded: the admin enters the section, rates and threshold the tax adviser confirms.
  - A node cannot be moved to another upline; a suspended or closed node earns nothing on new sales.
  - The old /api/agents endpoints and agent tables are left as they were (the merge copies, it does not remove).
  - V97 and V98 are not on the local database (copy only).

## Paper trading opened further (2026-12-16)

- Decisions (yours):
  - Retail logins paper-trade on live prices (already the case on the Trading screen).
  - Institute logins (students, trainers, institute admins) stay on the 30-day delayed prices everywhere.
  - Open the Strategy Builder paper sessions to institutes, and the older paper page to students.
- Strategy Builder paper sessions for institute logins:
  - SbPaper decides the scope from the stored account, never the browser.
  - An institute session reads candles only up to the institute as-of session (DataLagService), so it moves forward one session a day, 30 days behind. Start, resume and the stale-feed check use the same delayed day.
  - NEW migration V99__paper_trading_open.sql: paper_session.data_scope (PLATFORM / INSTITUTE). A session started as INSTITUTE stays delayed.
  - institute-data.txt:
    - /api/sb/paper/{versionId}/start, /sessions and /sessions/{id}: lagged strategy_builder (reads are logged).
    - stop, pause, resume and delete: none.
  - Who may open the Strategy Builder at all is unchanged: my_logic.* (admins by default; a Super Admin can grant it on the Permissions screen).
- Paper Portfolio page (/portfolio and /paper, app-portfolio; the "old paper trading page"):
  - The route now needs trading.view (Retail and Student hold it by default), and app-portfolio is out of admin-screens.txt.
  - V99 adds the menu entry Market Analytics › Paper Portfolio.
  - endpoints.txt: GET and POST /api/enterprise/portfolios and GET /{id} / POST /{id}/trade under trading.view / trading.create. Rebalance and risk stay under the old /api/enterprise/** rule (admin tools).
  - Institute logins: POST /{id}/trade is `lagged paper_portfolio`. The server sets the fill price to the close on or before the cut-off and dates the trade on that session, whatever the browser sends. Without the data view an institute login gets 403.
  - Paper only: the Real-currency choice is gone from the page (its endpoint never existed). Real orders stay on the Trading screen behind real_trading.create.
- Fixes found while opening the page to more people:
  - A trade could be booked into anyone's portfolio by id; now only the owner's active portfolio is accepted.
  - Opening someone else's portfolio gave a 500; now "not found".
  - A SELL with nothing held still added cash; selling more than held was allowed. Both are refused now.
  - A sale added its charges to the cash instead of taking them off.
  - The browser could choose the portfolio type and any starting capital; now always paper, ₹1,000 to ₹1 crore, name up to 60 characters.
  - The page read table columns at the wrong positions: names, cash, trade rows and "invested" (which added up quantities). The cards that showed never-updated values (current value, unrealised P&L) now show starting capital and invested at cost, and the positions table no longer shows a "current price" nobody measures.
- Tests: mvnw -o test: 970 run, 970 pass. ng build --configuration production passes.
- Checked on the preview copy, with V99 applied:
  - Student portfolio:
    - Buying RELIANCE with price 1 and a forged date filled at ₹1,344.80, dated 2026-11-16 (the delayed close).
    - Selling 9 of 5 and selling TCS (not held) were refused; selling 2 filled at the delayed close.
    - Cash is ₹45,953.36 = 50,000 − 6,732.74 + 2,686.10.
    - Four reads were logged as paper_portfolio.
  - Retail portfolio:
    - Bought at the entered price, dated today.
    - Booking into the student's portfolio and opening it were both refused ("Portfolio not found").
  - Student Strategy Builder (preview copy only, my_logic granted for the test and removed afterwards):
    - The backtest ended at 2026-11-16.
    - The paper session started as INSTITUTE, first session 2026-11-17, cursor 2026-11-16; stop worked.
  - Screenshots at 1280 and 390 in screenshots/paper-trading/.
- Seen while checking, not changed:
  - The permission check is still in watching mode (acl_mode LOG). Logins without trading.* (trainer, institute admin, distributor) were not refused a paper order on /api/trading/order/submit; it was only recorded. That is the rollout setting, switched on the Permissions screen.
  - Test paper orders from this check are left on the preview copy.
- NOT done:
  - Retail fills on the Paper Portfolio page use the price the user types; the server does not look up the live price there (the Trading screen takes the screen's live price, as before).
  - Strategy Builder sessions read daily candles only, as before.
  - V99 is not on the local database (copy only).

## Production hosting check and release (2026-12-16)

- **Built:** every source and config file confirmed in the revamp folder; hosting gaps fixed; the production package is in `release/TradeRakshak-11.5-revamp-2026-12-16/` (and `.zip`).
- **Found and fixed:**
  - Earlier verification builds used an old `frontend/angular.json` without `src/assets/strategy-builder/theme-bridge.css`, so the Strategy Builder module was unstyled. The source was right; the release jar now carries it (checked in the bundle).
  - `PREDEPLOY-BACKUP.sh` found migrations only in a source checkout. On a server holding just the jar it saw "no pending migrations" and started without a backup. It now reads the migration list from the jar (`unzip -Z1`, or `jar tf`).
  - `start.sh`, `START.bat` and `install.sh` did not rebuild when `resources/access`, `resources/strategy-builder` or `resources/support-templates` changed, so a permission-file change could run on the old jar. Added.
  - `start-server.sh`: under `SPRING_PROFILE=prod` with no keystore and `SERVER_SSL_ENABLED` unset, Spring died with a stack trace. Now a readable message offers both choices (TLS in nginx or a Java keystore).
  - `.env.example` production block lists `SERVER_SSL_ENABLED`, `CORS_ORIGINS` and an absolute `DATA_DIR`.
- **New:** `deploy/DEPLOY.md` (requirements, layout, upgrade from V80+, first install, checks, rollback), `deploy/traderakshak.env.example`, `deploy/traderakshak.service` (systemd, backup before start), `deploy/nginx-traderakshak.conf` (HTTPS, Host passed through for white label, live-price stream unbuffered, 50 MB uploads, 600 s API timeout).
- **Checks:** 970/970 back-end tests; `ng build --configuration production` OK; jar packaged (89 MB). The jar was started with `SPRING_PROFILE=prod`, `SERVER_SSL_ENABLED=false` against the preview copy (V99): profile prod active, Flyway up to date, health UP, sign-in OK, unauthenticated API 401, `/api/v3/api-docs` not served (SPA page), theme-bridge.css served.
- **Open:** Node 20 is needed on the server only if `feature.strategy_builder_v2` is switched on. The server database needs migrations V81-V99 (whichever it lacks); the backup runs first. Demo logins must not exist on the server (`SEED_DEMO_USERS=false`, or start once with `DEACTIVATE_DEMO_ACCOUNTS=true`). Access control remains in watching mode.

### START.bat would not start the revamp folder (2026-12-16)

- **Cause:** the revamp folder had never been built in place (no `backend\target` jar, no `frontend\dist`). Maven was not installed (no `mvn_home`, no `mvn` on the PATH), so START.bat stopped with "Application not built yet and Maven was not found". The "system cannot find the drive specified" line in `logs\startup.err.log` is the known harmless message, not the cause.
- **Fix:** START.bat now falls back to the project's own Maven wrapper, `backend\mvnw.cmd`. The tested release jar and Angular build were placed in `backend\target` and `frontend\dist`.
- **Result:** START.bat backed up the local database (`E:\TradeRakshak-Backups\traderakshak-premigration-20261216-070230.dump`, 95.1 MB, verified), applied V91-V99 (local database now at V99), and the app is up on http://localhost:8080 (health UP).

## Strategy Builder on, Nifty 500 loaded, Market Intelligence menu, start scripts (2026-12-16)

What changed
- Local app: `feature.strategy_builder_v2` switched on (Application Settings). The new Strategy Builder menu (Create Strategy, My Strategies, Backtest, Optimize, Paper Trading) now shows.
- Local app: index membership fetched from NSE (Data > Index membership refresh): 24 lists, 1,821 rows, Nifty 500 = 500. The Market Intelligence dashboard had said `NIFTY500_MEMBERSHIP_MISSING`; it now reads 490 of 500 stocks (98% coverage) and shows a condition for 16 Dec.
- `V100__market_intelligence_menu.sql`: the menu entry and the permission module are now called "Market Intelligence" (labels only; keys, route and grants unchanged).
- START.bat and INSTALL.bat had lost their Windows (CRLF) line endings. cmd then broke the `^` line continuations of the java command: on every stop it printed a bogus "is not recognized" error that showed the database password. Both files are CRLF again; START.bat stop/start was run twice to confirm a clean stop.
- INSTALL.bat: removed a download address on a third-party GitHub account (the Apache mirrors remain). Added a fallback to Maven on the PATH or `backend\mvnw.cmd` when every mirror fails. Maven is run with `call` so the script continues after the build.
- START.bat and start-server.sh print a warning when Node.js is missing: the app still starts, but Strategy Builder backtests need Node.js 20+.
- STOP.bat checked: it finds the app by its port, asks it to close (open candles saved), and only forces as a last resort. No change.
- The revamp source was copied into `E:\Stock Market\TradeRakshak` (312 files; not committed). E:'s previous uncommitted work is backed up in `E:\TradeRakshak-Backups\source-before-revamp-20261216`.

Checks
- Backend tests 970/970; `ng build --configuration production` OK; jar packaged with V100.
- START.bat applied V100 to the local database; `/api/tracker/intel` returns `available: true`; the Strategy Builder and Market Intelligence screens were opened in the browser.

## Admins give access to every function (2026-12-16)

Owner's decision: the Super Admin can give any function to anyone; Admins can give and remove access too, within what they hold; an Institute Admin passes on to their facilitators and students only what the institute was given.

What changed
- `PermissionService`: "administrators only" no longer stops a function reaching other roles. Any role or login (Retail, Institute, Facilitator, Student, Staff, Distributor) can now be given Market Intelligence, F&O Volume Sell, Option Strike Price, Auto Buy & Sell, Strategy Tester, Data Warehouse and the rest. `permissions.edit` (changing permissions) can be held only by the Super Admin and Admins.
- Who may grant: the Super Admin, and an Admin holding `permissions.edit`. An Admin gives only what they hold, never `permissions.edit`. They cannot change the Super Admin or Admin roles or logins, their own access, the watching/enforcing mode, or the refused-requests list, and they cannot remove an institute's limit. Anything an Admin does not hold stays as it was when they save.
- Institute limit (ceiling): every function except `permissions.edit` can now be ticked. Institute logins still reach only the addresses in `access/institute-data.txt`, on 30-day delayed data, so a granted screen never shows them live prices.
- `AdminScreenFiles`: a login given at least one administrator function now gets the screen-file pass, so a granted admin screen opens instead of failing to load. The data behind every screen is still checked per address.
- `V101__admin_grants_access.sql`: the Admin role gets `permissions.edit`, `institute_ceiling.view/edit` and `employee_templates.view/edit/assign`. The Super Admin can untick any of them.
- Permissions screen: the Approve and Assign columns were missing, so `data_hub.approve`, `distribution.approve` and `employee_templates.assign` could not be ticked; both columns now show. The lock badge is replaced by a plain "Admin screen" label. Admins see only what they may tick. The mode switch and "Clear list" show for the Super Admin only.
- Unchanged by design: whose data a screen shows. A granted user sees their own rows; staff see everyone's. Approval actions that check the staff role also stay as they are.

## Server start failed at V96: missing table (2026-12-16)

What happened
- The server stopped at V96 with `relation "student_fee_payments" does not exist`. No migration had ever created that table. Development databases had it from an older build, so V96 and all 970 tests passed locally.
- Running every migration on an empty database reproduced the failure at V96. Comparing that database with the development one found one more table the code uses that nobody creates: `dhan_symbol_overrides` (Dhan backfill symbol corrections). The other tables found only on the development database are either created at startup by `SymbolSchemaGuard` or not used by any code.

What changed
- `V95_1__student_fee_payments_table.sql`: creates the table if missing, as it was before V96. It runs before V96 on a server at V95 and on a fresh install. On a database already past V96 it runs late (out-of-order, allowed in dev and prod) and changes nothing.
- `V102__dhan_symbol_overrides_table.sql`: creates that table if missing, with its unique key.
- V96 itself is unchanged, so databases that already applied it still validate.
- `deploy/DEPLOY.md`: upgrade target is now V102, plus what to do after a start that stopped at V96.

Checks
- Empty database: all 103 migrations applied, now at v102.
- Database stopped at V95 (like the server): 8 migrations applied, V95.1 before V96, now at v102.
- Laptop-style database at V99: V95.1 applied out of order, then V100-V102; no change to the existing table.

## Re-skin of every screen to the UI prototype, and Home for every role (2026-12-16)
- Built: the whole app now uses the approved prototype's look (TradeRakshak_UI_XHTML): dark navy shell, flat panels with a hairline, solid blue buttons, teal up / red down / amber warning, one page-title style. Every role, administrators included, now opens on Home: greeting, figures for its scope, market-condition cards with sparklines, events and quick links.
- How: through the shared layer, not screen by screen, so no screen's logic changed.
  - `global.css`: the dark and light tokens set to the prototype palette; cards, buttons, inputs, tables (zebra rows, panel2 header), badges, sidebar (active item filled blue), top bar and the first `h1` in the page area restyled.
  - New `tools/theme-dark-map.js` writes `theme-dark-map.css` (added to angular.json): 49 navy shades that screens wrote themselves now point at the matching rank in the new palette, the dark-theme twin of theme-light-map.css. Re-run it after adding colours to a component.
  - Default theme is now Dark (the prototype's). Anyone who chose Light keeps it.
  - The gradient title banners on Trading, Broker, Users, Events, Journal and P&L are replaced by the plain heading.
  - Phone top bar: the session chip is hidden below 640 px, so the bell no longer falls off the screen (open since Phase 6). The data chip stays.
- Home:
  - New `GET /api/home/summary` (HomeController; parameterised queries; endpoints.txt `dashboard.view`; institute-data.txt `none`, it returns no market data). It returns platform figures for Super Admin and Admin and institute figures for an institute admin; nothing for others. The scope comes from the account. A figure that cannot be read is null with a reason, never 0.
  - Market cards read the existing `/api/tracker/intel`, so institute logins get the delayed view the server decides.
  - V103: the existing Home item (`/home`, `dashboard.view`) is renamed from Dashboard to Home, put first in its own section and shown to administrators. PermissionService now lands everyone who holds it on `/home` (administrators used to land on Stock Upload). Notifications and My Requests move from sort 5 to 185/186; sort 5 had tied with the old Dashboard entry, so the Settings group could come straight after Home.
- Also fixed: the Journal equity curve returned 500 when a day could not be priced (`EquityCurveService`: `0.0 : value()` unboxed a null). An empty breakdown is 0; an unpriced one is now null and shows "—".
- Checked: backend tests 970/970; PermissionsIT 12/12 (its menu lists were stale since Phases 6-9 and are updated to the real menus; staff now land on FII/DII, their first page); `ng build --configuration production` passes. V103 applied to the local database. Screenshots on desktop of Home, Stock Upload, Trading, Data Warehouse, Qualified Stocks, Journal, Users, P&L, Broker, Events, Auto Buy & Sell, F&O Volume Sell, Option Strike Price, Strategy Tester, Reports, Market Data Hub and Permissions; Home and Trading on a 375 px phone; Home in the light theme.
- NOT done:
  - Screens were not each opened at every role. Screens not opened today (Learning, White Label, Distributor, Institute people) get the same shared layer and were not looked at.
  - The sidebar keeps the app's own groups; the prototype's exact menu order was not copied, because the menu comes from acl_menu_items and the screens differ.
  - Tab bars still differ per screen (pills on some, boxes on others).
  - Some bright one-off colours inside screens (gradient icons, green buttons) keep their own colour.
  - Not checked with an Admin or institute login in the browser (only Super Admin); the scopes are covered by the server code and PermissionsIT.

## Open features finished (2026-12-16)
Built every open feature that needed no outside decision. New migrations V104–V108; no old migration was edited. Every new address is in endpoints.txt and institute-data.txt (all `none`: no market data), and every new screen selector is in admin-screens.txt.

**Trading kill switch (V104)**
- New table trading_kill_switch with four scopes: whole platform, one broker, one connection, one user. New permissions kill_switch.view and kill_switch.edit, and a menu item at /admin/kill-switch.
- `KillSwitchService.blockedFor` fails closed: if the check cannot be read, the order is stopped. Real orders check it in TradingController and in DhanBrokerAdapter.placeOrder.
- Only a Super Admin stops other people. A user can stop their own real orders from the Trading screen (app-my-kill-switch), and only when they hold real_trading.create.
- When a platform or broker switch goes on or off, the owners of the affected active broker connections are told.
- Trading itself stays OFF behind its feature flag.

**Notification delivery (V105)**
- Nine categories, each with its own email and SMS defaults. SECURITY is mandatory and cannot be switched off.
- Each person sets preferences per category, and quiet hours are honoured (except for Security).
- Repeat notices are dropped: the same notice within 10 minutes, or within 30 days when it carries an explicit key. A category sends at most 20 per hour per person.
- Email goes through a queue every 60 s. Rows are claimed with SKIP LOCKED. Four or more due emails go as one summary. Retries wait 2, 10, 30 and 120 minutes, then the row is marked FAILED. With no SMTP server set, rows end as NOT_CONFIGURED.
- New tabs on the Notifications screen: Preferences, and a Delivery log that only admins holding notification_delivery.view can open.
- Security notices are now sent for a password change and for a new broker connection.
- SMS rows are queued but not sent: no SMS provider is chosen.

**Market-data backup, restore and archive-clear (V106)**
- Backups are files in {app.storage.backup-dir}/market-data. Each is encrypted (AES-256-CTR) and signed (HMAC-SHA-256), with keys derived from the local credential key. A manifest is written beside each file.
- Six tables can be backed up. The candle tables can be filtered by symbol, segment and timeframe.
- Verify checks the signature, the SHA-256 and the row count.
- Restore has a dry run and two modes:
  - MERGE adds only missing rows.
  - REPLACE swaps the whole selection, in one transaction.
- Archive-and-clear takes a backup and verifies it, then deletes. If the deleted count differs from the backup's row count, it rolls back.
- Restore and archive-clear go through the existing Data Hub approval, so a second person must approve them.
- New "Backup & restore" tab in the Market Data Hub.

**Referral income**
- Sign-up takes an optional referral code. It is filled from ?ref= in the link, and an unknown code is refused.
- Every successful payment books the distributor's income automatically: the first payment as SALE, later ones as RENEWAL. A payment is never booked twice. The booking never blocks the payment, and every booking or skip is audited.
- My Income shows the distributor's sign-up link with a copy button.
- Payouts, Form 16A and TDS are not built; they wait on the bank and the tax adviser.

**White-label scope (V107)**
- New switch institutions.white_label_allowed, off by default. It was switched on for the platform and for institutes that already had a brand.
- An institute's own brand shows only when the switch is on, and only a Super Admin can change it.
- New table acl_user_institutes: a Super Admin can give platform staff a list of institutes. Staff holding white_label.edit then work only on those, never on the platform brand; staff with no list work on all.
- Known gap: this staff list is enforced only on brand setup so far.

**Certificates as PDF with a QR code**
- New `GET /api/learning/certificates/{id}/pdf` (same access as viewing the certificate). It produces a hand-written A4 PDF with a QR code that opens the public check page /verify/{token}. That page needs no sign-in and shows genuine or withdrawn, name, course, institute and date.
- My Learning has a Download PDF button next to Print.
- Library added: com.google.zxing:core 3.5.3, to draw the QR code. It has no dependencies of its own; writing a QR encoder by hand (Reed–Solomon codes and masking) would be error-prone. The PDF itself needs no library.
- Known gap: the PDF uses the built-in Helvetica font, so letters outside Western European (for example Devanagari) print as "?". Print from the browser still shows them correctly.

**Support desk extras (V108; design TradeRakshak_Feedback_SystemIssue_Design FR-09, FR-10, FR-14)**
- Known problems: the issue desk opens a banner, optionally linked to an SI number. It shows on everyone's My Requests page with "This affects me too". Resolving the problem tells every follower once.
- Merge: the issue desk can close an open issue as a duplicate of another open one, using the existing merged_into column. Its raiser is told which number to follow, the other issue gets a staff note, and the action is audited. Rules:
  - a stale version is refused (409);
  - a merged or closed issue cannot be merged again;
  - an issue cannot be merged into itself.
- Reports (`GET /api/support/desk/reports?days=`, from 7 to 365, default 90; sample requests are left out). Each desk sees only its own part:
  - issues: weekly volume, SLA compliance per priority (response and resolution in time), the age of open issues, reopen rate, merged count, top modules and satisfaction by week;
  - feedback: weekly volume, categories, modules and rating trend.

**Checks**
- Backend: 980 tests, 0 failures. New: NotificationDeliveryServiceTest, MarketBackupFileTest and CertificatePdfTest. The certificate test decodes the QR code back and checks the PDF offsets.
- PermissionsIT: 18 of 18 pass, against its own database in ENFORCE mode. New tests cover the kill switch, notices, backup → archive → restore, referral booking, white-label scope, and incidents/merge/reports.
- `ng build --configuration production` passes.
- Deployed locally with START.bat.

**Still waiting on outside decisions (not built)**
- Live logic check (legal).
- Learner identity check (legal and SMS).
- Protected video (hosting).
- Angel One, Fyers and Groww adapters, and Zerodha/Upstox browser sign-in (API keys).
- SMS sending (provider).
- Payouts, Form 16A and TDS (bank and tax adviser).
- Custom domains (DNS and TLS).
- Hourly backtests (data).
- Malware scanning of attachments (scanner).

## Production release check (2026-12-16)
- New `tools/make-release.sh` builds `release/TradeRakshak-11.5-<date>/` and its zip from backend/target. It refuses a jar without the Angular app or without the newest migration, and writes scripts with LF endings.
- `deploy/DEPLOY.md`: the upgrade target is now V108, the check expects 108, and the after-start settings cover email, the kill switch, the white-label switch and market-data backups (keep KEY_DIR with them).
- `deploy/traderakshak.env.example`: SMTP lines and a note on BACKUP_DIR. `start-server.sh` warns when BACKUP_DIR is not writable.
- Fixed: public pages (the certificate check /verify and sign-up from a ?ref= link) sent visitors to the login page. A background sync-status call answered 401 and the interceptor logged out a visitor who had no session. The banner now checks only when someone is signed in, and a 401 without a token no longer redirects.
- Fixed: the startup log always printed port 8080 and Swagger links; it now prints the real port and profile.
- Checked: the release folder was started like the systemd unit (PREDEPLOY-BACKUP.sh --if-pending, then start-server.sh, SPRING_PROFILE=prod, HTTPS left to nginx) on an empty database. 109 migrations applied, none failed; health UP; API docs off; sign-in works; the kill switch, a market-data backup to BACKUP_DIR, incidents, reports and the public pages work. A restart with nothing to migrate also works. Backend 980/980.
- Not checked: a real Linux server, nginx/TLS, and SMTP sending (no mail server configured).

## Option Strike Price: daily store of traded options; F&O Volume trimmed (2026-12-17)
- Owner's decision (supersedes "option strikes are never stored"): store only the options that traded, not the whole chain. Each trading day after the close, the far-month expiry (third listed monthly, e.g. Feb 2027 during December) of every F&O stock is read through the Market Data broker role, and only the CE/PE contracts with volume above zero are kept: trade date, stock, expiry, strike, CE/PE, premium (LTP), OI, volume, lot size, and a First flag (no earlier saved day had a trade in that contract).
- V109: tables `option_daily_trade` (unique on date + stock + expiry + strike + type, so a re-run updates the row and never adds a second) and `option_daily_run` (one row per day: status, counts, attempts, error). V109 also renames the menu and permission label "F&O Volume Sell" to "F&O Volume".
- `OptionDailyTradeService`: checks every 10 minutes from 15:40 IST on a trading day (polling, so a machine that slept still catches up the same evening), at most 6 attempts a day, a run left RUNNING by a stopped process is retried after 30 minutes. A failure is stored with its reason and the Super Admins get one notice a day (`DATA_OPTION_DAILY_FAILED`, link /option-strikes).
- Endpoints: `GET /api/option-strikes/daily/dates`, `GET /api/option-strikes/daily?date=`, `POST /api/option-strikes/daily/run` (Super Admin only; endpoints.txt line added). Not open to institutes.
- Option Strike Price screen rewritten around the store: date picker and saved-days list (old days stay), filters for stock, expiry and CE/PE, search, "First trades only", sortable columns, run status line (saved / not saved with the reason / saving), Super Admin "Save today now". The table scrolls sideways with the Stock column pinned on a phone; no column is hidden. Education wording only.
- F&O Volume (was F&O Volume Sell): the Stoch RSI 1-hour choice is gone (Daily only); the OTM Strike, Option Type, Expiry, Premium, Lot Size and OI Outcome columns are removed, and so are the trade plan, the PE buy suggestion and the win-rate card; headers shortened (Open Interest -> OI, Volume -> Vol, ...). No buy, sell, target or stop-loss wording remains on the screen. The backend that computed the removed parts is unchanged.
- DEPLOY.md now expects V109.
- Safety added after the first local run: each run has its own thread and is stopped after 20 minutes (recorded FAILED, Super Admins told), so a call that never returns can no longer keep the day marked busy until a restart. Each step is logged (`[OptionDaily]`). A far month less than two calendar months ahead is refused: when the broker cannot answer, the expiries come from the last stock-list download, and the local one ends at the Jan 2027 expiry, which would have been stored as if it were the far month.
- Checks: backend 984/984, PermissionsIT 19/19 (new test: two saves give one row, First is set right on the next day, retail is refused, two failed captures give one notice), `ng build --configuration production` passes. Screenshots at 1280 and 390 px in `screenshots/option-strike-daily/`, taken on a throwaway database with sample rows marked "TEST sample" (dropped afterwards).
- Not checked: a real capture from the broker. The first local start after the build began a capture at 23:53 on 16 Dec while the Dhan login had expired; it was interrupted by a stop and is recorded as FAILED with that reason. The first real capture is due 17 Dec from 15:40 with a valid broker login.

## Compact layout on every screen (2026-12-17)

Owner: "Cards and boxes are too big... compact, professional look like a trading terminal... same card
padding and the same heading size on every page... work on mobile." Spacing and sizing only, in
`frontend/src/assets/styles/global.css` (new block at the end); no screen's markup or logic changed.

- One card padding (12px laptop, 10px phone) for `.card`, `.tcard` and the Tailwind `p-5/p-6/p-8`
  bodies screens used (p-6 appeared 63 times); page gaps and `mb-6/mt-6/space-y-*` down to 12px.
- One page-title size (1.2rem, 1.1rem on a phone) for the first `h1` of every page, including the ones set
  inline (P&L 23px) or in component styles (Events/Trading/Profile/Issues/Feedback 28px `div.title`).
- Buttons and inputs share one height (32px), so a button sits level with the field beside it; table
  rows shorter (6px cell padding); sidebar rows a little tighter so more of the menu fits.
- Phone: Home stat tiles two to a row instead of four stacked; fields keep 16px text (stops iOS zoom);
  touch screens keep 36px buttons and 40px menu rows. Tables still scroll sideways, never collapse.
- Checked at 1366x768 and 375x812 on Home, Market Intelligence, Qualified Stocks, Stock Upload, Trading,
  Paper Portfolio, P&L, Data Warehouse, Events, Broker, Reports, Users, Institutes; no page scrolls sideways.

## Telegram alerts (2026-12-17)

New Super Admin screen **Administration > Telegram alerts** (`/admin/telegram-alerts`, V110).

- **Settings**: bot token (stored encrypted with SecretCipher; the screen and API only ever get its last 4
  characters), channel/group link, chat ID, opening note (default "This is not a buy or sell call. It is
  only for education purpose."), switches Daily alert / Weekly report / Post when no stock qualifies.
  Status chip: Not connected / Connected / Last post failed (with icon and word, not colour alone).
  Every save, disconnect, test and run is written to the audit log (`TELEGRAM_*` actions).
- **Daily alert**: the RSI 45 Volume list frozen at 15:15 - what Stock Upload shows under "Heading into
  tomorrow - Provisional" once finalized. Polled every 5 minutes from 15:40 IST on trading days (survives
  a sleeping or restarting server the same day). Each stock: name, symbol, time (the 15:15 data time)
  and price (the 15:15 entry price); at most 20 stocks per message. Never the same day twice: a dedupe key
  per message part with a unique index on live rows. "Run daily alert now" posts the list the section
  currently shows (today's after 15:15, otherwise the last session's).
- **Weekly report**: Friday from 20:00 IST (until Sunday if the server was down). Every stock whose daily
  alert went out the week before (read back from the outbox and the stored 15:15 freeze, so nothing is
  copied), alert date and price, this Friday's close (the last trading day's if Friday is a holiday; the
  date is printed when it differs), Return %, and a total line (count, positive, negative, not available).
- **30-day price-data lag**: when the platform lag is on, the daily alert posts the list of the lagged day
  (DataLagService decides it) and the weekly report uses the Friday on or before the cut-off.
- **Rules**: the stock details never contain Buy, Sell, Target or Stop-loss (a company name carrying one is
  shown by its symbol; unit-tested). A missing price or close says "not available", never a guess.
- **Outbox and retries**: every message is a row of the existing `notification_delivery_log`, channel
  TELEGRAM (types TELEGRAM_TEST/DAILY/WEEKLY). A failed post is retried 3 times (1, 2, 5 minutes) with
  status RETRYING, which the email/SMS queue never picks up; then FAILED and the Super Admins get an
  in-app notice (DATA_TELEGRAM_FAILED). Post history on the screen; a row opens in the preview.
- **Demo mode**: `DemoTelegramSender` only stores the message; no call to Telegram. The live preview uses
  sample rows labelled "Demo data - sample stocks, not market data" and is built by the same formatter as
  real posts. A demo-only box makes the next test fail, to see the retries. To go live, add a `@Primary`
  `TelegramSender` that POSTs `chat_id` and `text` to `https://api.telegram.org/bot<token>/sendMessage`;
  the screens do not change.
- Files: `V110__telegram_alerts.sql`, `TelegramAlertService`, `TelegramAlertController`,
  `service/telegram/{TelegramSender,DemoTelegramSender,TelegramMessages}`, `TelegramMessagesTest`,
  `features/telegram-alerts/telegram-alerts.component.ts`, route, endpoints.txt (7 lines),
  admin-screens.txt (`app-telegram-alerts`). Permission `telegram_alerts.edit`, granted to no role (the
  Super Admin holds all); the controller also refuses any role but SUPER_ADMIN.
- Checked: 991 backend tests pass; production build passes; in the browser Save (with validation), token
  hidden after save, Send test, forced failure -> 3 retries -> FAILED -> Super Admin notice, Run daily
  (posted the 04 Dec list, the newest stored locally) and a second run refused, Run weekly (nothing to
  report, switch off). Laptop and phone screenshots in `screenshots/telegram-alerts/`.

## START.bat works while the app is already running (2026-12-17)

- Problem: double-clicking START.bat while the app was running flashed a window and
  closed, and no browser opened. The START.bat that runs the app keeps
  `logs\startup.err.log` open, so the second START failed on its first line with
  "The process cannot access the file because it is being used by another process",
  before it reached the "ALREADY RUNNING - opening your browser" step.
- Fix: START.bat now writes to `logs\startup.err.2.log` (or a numbered spare) when the
  main error log is held, so it reaches the already-running check and opens
  http://localhost:8080. A fresh start, with the app stopped, is unchanged.
- Checked: START.bat run with the app up now prints "ALREADY RUNNING on port 8080"
  and opens the browser. The file stays CRLF.

## Data Warehouse as a Data Management Center, and Strategy Builder check (2026-12-17)

Source: `D:\System Devlopment logic for data wherehouse.txt` (the user named it as the instruction)
and `D:\TradeRakshak_Strategy_Builder_Requirements.txt`. Screens stay Angular (standing rule "do
not rewrite the front end"), although the file's output list says "React Screen Design".

- **Navigation:** the 14 developer tabs are replaced by the file's 10 business centres. A centre with more than one view shows them as a second row of tabs. No view was removed; each moved under a centre.
  1. Data Overview: the 13 figures the file lists, all measured. Anything that cannot be measured shows "Not measured". The database health score is points earned out of points possible over five measured checks (recent backup, failed jobs in 24 h, open quality issues, deleted-row share, reads from memory), and the checks are shown in a table beneath. The last backup now counts the pg_dump archives too.
  2. Technical Data Center: technical data, broker fetch, manual upload and repair, instruments, exchanges and indices.
  3. Fundamental Data Center: fundamental data, fetch and import.
  4. Data Ingestion Center: the job monitor.
  5. Backfill Center: split out of the monitor. Current backfill card with source broker, progress %, completed, pending and failed stocks, missing symbols, missing candle chunks and estimated completion (worked out from the rate so far). Buttons: Start / Restart, Resume, Pause. Pause is the old Stop: it keeps progress, and Resume continues.
  6. Data Quality Center.
  7. Database Maintenance (Super Admin only; hidden from others and refused by the server):
     - VACUUM status of the 15 largest data areas, sizes, unused indexes, wasted space, connections, longest query and partitions;
     - an "Optimise database" button that runs VACUUM (ANALYZE) on a background thread and is audited;
     - the Cleaning tab.
     - Index rebuild and partitioning are shown as status only, not buttons: on this server they lock the candle store.
  8. Backup & Restore Center: new automatic daily / weekly / monthly backup schedule (V111 `dw_backup_schedule`).
     - Each run backs up the candles, index closes and FII / DII activity for the last finished day, week or month.
     - Each backup goes through the existing checksummed market-data backup (`MarketBackupService.startScheduled`), and the switch changes are audited.
     - The scheduler polls for an unbacked period every 15 minutes, so a machine that slept still catches up.
     - All three schedules are off by default.
  9. Broker Data Management: market data, backfill and trading broker; connected brokers with status and login-token expiry; broker-wise records (counted once, then cached for 5 minutes); API limits; failure and switch log. The old "API & Sources" placeholder is gone.
  10. Audit & History Center: built (it was a "Not built yet" placeholder). Shows who changed what (filters: all, imported, deleted, restored), backfill history, data jobs with who started them, broker API history and the error log.
- **Business language:** page title "Data Management Center". The "Backend Table" column is removed. "Saved To" shows the data set's name instead of the table name. Data-set names drop the trailing "Table".
- **Fixes found on the way:**
  - The History and API views were nested inside the Backup block, so they could never display.
  - Choosing a section rewrote the address to `/#section`, so a refresh landed on Home.
  - The engine statistics row showed on every centre; it now shows on Overview and Jobs only.
- **New:**
  - back end: `DataCentreService`, `DataCentreController` (`/api/data/centre/*`, 7 endpoints, each with its own line in endpoints.txt) and V111;
  - tests: `DataCentreServiceTest` (6).
- **Not done:** the file's User Management, Institute Mode and Retail Mode sections. They already exist as the access-control phases (V81-V101), the institute portal and the role-based menus; they were not rebuilt here.
- **Strategy Builder:**
  - Checked against the requirements file. All section 4 indicators and all 11 operators of section 5 are in the module.
  - The 5Y button is removed from the Backtest and Optimise screens: the server allows at most 3 years on daily and weekly bars, so it could only be refused. The module was rebuilt (39 module tests pass) and copied to `frontend/src/assets/strategy-builder`.
  - What makes it look unbuilt on a server:
    - its switch (Application Settings > New Strategy Builder) is off by default, as approved on 14 Dec, and it needs Node 20;
    - the server runs the pre-revamp code from GitHub `main`.
- **Checks:**
  - `ng build --configuration production` passes; backend tests 997 run, 0 fail.
  - All 8 centre endpoints answer OK on the local database.
  - The schedule switch was turned on and off, both changes are audited, and no backup ran.
  - Laptop (1366) and phone (375, no sideways scroll) screenshots are in `screenshots/data-centre/`.
  - "Optimise database" was not pressed.

## Old Strategy Builder removed (2026-12-17)

The owner approved removing all of it ("delete all"), which overrides requirements section 18's "keep existing screens".

- **Removed screens:**
  - the Chartink-style scanner;
  - the canvas (Backtest, Monte Carlo, alerts);
  - the classic hub;
  - the Strategy Tester;
  - three unused folders (advanced-builder, ai-builder, strategy-builder/backtesting).
- **/strategy-builder is always the new Strategy Builder.**
  - The `feature.strategy_builder_v2` switch is gone (seed removed; V112 deletes the setting row).
  - The sub-menu no longer lists "Stock Scanner".
  - The server no longer refuses `/api/sb/*` or pauses the paper-trading worker while a switch is off.
- **Old addresses redirect:**
  - `/strategy-tester` goes to Backtest.
  - `/strategy-builder/scanner`, `/canvas`, `/classic` and the earlier aliases go to the builder.
- **V112** deletes the Strategy Tester menu entry.
- **No data deleted:**
  - Saved scanner strategies and backtest results stay in their tables.
  - The old `/api/strategy-builder/**` endpoints stay, and so do their `strategy_tester.*` permissions.
- `admin-screens.txt` loses app-strategy-tester, app-strategy-canvas and app-strategy-hub.
- **Server:** Node 20 is now required for backtests, optimisation and paper trading; without it those screens say "Node.js was not found". DEPLOY.md is updated (Amazon Linux: `sudo dnf install -y nodejs20`, `sb.engine.node_path` = `/usr/bin/node-20`).
- **Checks:**
  - `ng build --configuration production` passes; back-end tests: 996 run, 0 fail.
  - V112 applied locally.
  - Browser: /strategy-builder shows the new builder; /strategy-tester and /strategy-builder/scanner redirect; there is no Strategy Tester menu item.

## Qualified Stocks: own stock list, strategies, Telegram alerts; Option strategy names (2026-12-17)

**Why Telegram alerts never arrived.** Only a demo sender existed: every "sent" post was stored in the
outbox and never reached Telegram. There is now a real sender (Telegram Bot API `sendMessage`) behind a
**Live sending** switch on Telegram alerts, off by default. Posts made while it is off are marked demo
(V114) and the history says "stored (demo, not sent)". All earlier posts are marked demo.

**Qualified Stocks** (the 3:15 PM lists stay below, unchanged, under "Daily lists at 3:15 PM"):
- *Upload*: .xlsx or .csv, at most 1 MB / 10,000 rows / 60 columns. Checked on the server by content,
  not by name: wrong type, renamed files, missing Symbol / Stock Name / Price, empty cells, text in a
  number column, duplicate symbols. Errors are listed with row numbers and nothing is saved. A preview
  (first 10 rows) and rows read / saved / skipped come before saving. "Download sample template" (.xlsx).
  The upload history (date, file, uploaded by, rows) lets you pick an earlier upload to view.
- *Stock table*: the columns of the file, 10 per page (Previous, Next, page numbers, Go to page),
  search, column sort and show/hide, paged and sorted on the server.
- *Strategy builder*: rules (Column + operator + number or another column); operators >, <, >=, <=, =, !=,
  between, crosses above / below (against the owner's previous upload); AND / OR with brackets up to 4
  deep; add, edit, delete, move up/down, copy. Read out in plain English. Saved by name; Load, Clone,
  Delete. The base filter is applied first. Rules are checked by a fixed evaluator; user text is never run.
- *Results*: Run strategy; total uploaded / after base filter / qualified; 10 per page with the rules each
  stock matched; "No stock qualified"; CSV export (disclaimer on line 1).
- *Telegram per strategy*: "Send qualified stocks to Telegram" and "No stock today" switches. Message in
  the given format, 20 stocks per message, never twice a day per strategy, banned words refused, 3 retries
  then the Super Admin is told (existing outbox). Institute logins post only to their own institute's
  channel (new *Institute channels* table on Telegram alerts, token encrypted); Retail to the platform
  channel. Alerts end with the owner's plan; the end date and time is shown on the screen.
- *Who sees what* (decided on the server for every list, id, search, page, export and post history):
  Student / Retail / Distributor own only; Facilitator own plus students mapped to them (dropped at once
  when unmapped), read-only; Institute Admin the whole institute, may edit; Super Admin all; Admin and
  Employees nothing until granted. Another person's record by id answers "not found". Owner and
  Institute columns and an Owner filter only for logins that see more than their own. Suspended users
  cannot upload, run or post. Audit: QS_UPLOAD, QS_STRATEGY_CREATED/UPDATED/CLONED/DELETED,
  QS_STRATEGY_RUN, QS_TELEGRAM_POSTED, QS_EXPORT, QS_VIEW_OTHERS_DATA, TELEGRAM_LIVE_ON/OFF,
  TELEGRAM_INSTITUTE_CHANNEL_*.
- *Permissions* (V113): qs_upload.create, qs_run.create, qs_strategy.edit, qs_alert.create,
  qs_others.view (export uses qualified_stocks.export). Given to Retail, Distributor, Student,
  Facilitator, Institute; qs_others.view only to Facilitator and Institute. Not added to any institute
  ceiling. Institute logins reach the module through `access/institute-data.txt` (no market data).
- *30-day lag*: the module shows only what the user uploaded, never platform prices.

**Option Strike Price**: new "Option strategy" column. Rows of the same stock and expiry are named by
their shape (single call/put, straddle, strangle, call/put spread, butterfly, ladder, condor, iron
butterfly, iron condor, ...). The stored rows do not say bought or written, so it is the shape only.

Also fixed: the "file too large" message printed the storage settings (folder paths) instead of the limit.

Files: V113, V114 (+ rollback scripts); service/qsw/* (QswRules, QswFile, QswMessages, QswScope,
QswService); QualifiedWorkbenchController; telegram/BotApiTelegramSender, RoutingTelegramSender;
TelegramAlertService/Controller; OptionStrategyPattern; endpoints.txt, institute-data.txt;
qs-workbench.component.ts, qualified-stocks, telegram-alerts and option-strikes components.
Tests: 1028 back-end tests pass, plus tools/qs-e2e.mjs (77 checks against a running local app; sample
file screenshots/qualified-stocks/sample-55-stocks.csv). Screenshots: screenshots/qualified-stocks/.

## Search Stock on Stock Upload & Performance Tracker (2026-12-17)

New "Search Stock" card just above Uploaded Stock Details. Type a symbol and Search shows, in one row
(scrolls sideways on a narrow screen): Symbol, Company Name, Sector, Health, Phase, Type,
Stoch RSI %K / %D, Status and Health score. Every figure comes from a screen that already computes it
(GET /api/tracker/stock-search, `StockSearchService`; needs stock_upload.view and tracker.view):
- Company name, sector and Health: the stock's row in the Nifty 500 scan Market Intelligence reads
  (`stock_health_score`, 0-100). A stock outside that scan has no Health, and the note says so.
- Phase: Market Intelligence keeps phase per sector only, so this is the phase of the stock's sector.
- Type (F&O Stock / Equity Stock), Stoch RSI (RSI 14) 28,3,3 and Status: Eligible Stocks (0 to 5%).
  Status is Qualified / Not qualified (with the unmet conditions) / Not tested (with the reason, e.g.
  not uploaded with a base price, or the day's closes are missing). When the day could not be judged,
  %K / %D come from the stored daily closes and the note gives their date.
- Health score: the market-wide Market Health score. Its Buy / Sell status words are not shown.
The Market Intelligence scan is reused for 5 minutes between searches. Files: StockSearchService,
StockTrackerController, EligibleStockQualificationService (stochOnStoredCloses, isFno; check() also
returns %K / %D), endpoints.txt, stock-tracker.component.ts, StockSearchServiceTest.

## Indicator audit against TA-Lib (2026-12-17)

Every indicator was compared bar for bar with TA-Lib 0.8.4 on RELIANCE, TCS and YESBANK
(416 stored daily candles each). The full report, with the sample values, is INDICATOR-AUDIT.md.
- **Already correct:** RSI, SMA, EMA, WMA, Bollinger (population SD), slow stochastic, the
  Stoch RSI 28,3,3 behind Eligible / F&O / Search Stock, CCI, Williams %R, MFI, OBV, Parabolic SAR,
  and the whole Strategy Builder Node engine.
- **Fixed in TechnicalIndicatorEngine:**
  - ATR is now Wilder's average (it was a plain average, up to 20.5 off).
  - ADX / +DI / -DI now use Wilder smoothing, and ADX is the average of DX (up to 64 off).
  - The 2-argument Stoch RSI is now 14,14,3,3 (it had no smoothing and %D = %K, up to 88 off).
  - MACD and Supertrend no longer round halfway through.
  - SUPERTREND_BULL now uses the real Supertrend direction.
- **Fixed in Market Intelligence:** the Stock Health RSI read only 30 closes (up to 11 off). It
  now reads 250 sessions.
- **Not enough data:** the indicator API (computeAll) returns null and lists the keys in
  insufficient_data, instead of RSI 50 / last price / ADX 25. Strategy conditions fail instead of
  comparing those stand-ins. sma_200 / ema_200 are null below 200 sessions. The indicator API no
  longer reads a missing price as 0.
- **One shared module:** the formulas live in scanner/ScanIndicators (new: rma, trueRange, atr,
  dmi, supertrend). The engine, SectorTrendService, FnoSellRules and SupportResistanceService call
  it instead of carrying copies.
- **Tests:**
  - IndicatorReferenceTest checks every function against TA-Lib, plus edge cases: short history,
    flat prices, a gap, a null price. Its fixtures and make_ref.py are in
    test/resources/indicators.
  - tools/indicator-node-compare.mjs does the same check for the Node engine.
  - TechnicalIndicatorEngineTest.stochasticRsi_range now expects "not enough data" on 30 closes.
- **Not verified:** TradingView directly; split-adjusted history (none is stored); hourly candles
  (history gap).

## Upload size message (2026-12-17)

GlobalExceptionHandler: an upload over the limit now says "File too large. Maximum size is N MB."
It used to print the storage settings, folder paths included.

## Qualified Stocks strategy calculation audit (2026-12-17)

Full report: QS-STRATEGY-CALCULATION-AUDIT.md. Only the calculation, its text, its counts and
tests changed.
- **Uploads:**
  - Empty, N/A, NA, #N/A, "-" and "—" count as empty.
  - Text in a number column (not Price) is a warning and reads as empty.
  - A repeated symbol is a warning, and the latest row is used.
  - Before, all three refused the whole file.
  - Numbers may carry $ € £ ₹, Rs/INR before or after, inner spaces, (45) and a Unicode minus.
  - Placeholders no longer count against a column being numeric.
- **Rules:**
  - Text compares ignore case and all extra spaces.
  - > and < share the tolerance of =.
  - "between" from two columns with the low end above the high end matches nothing (it used to
    swap them).
  - An empty bracket is ignored (inside OR it used to let every stock through).
- **Runs:**
  - The loop moved to QswRules.run() (pure, testable).
  - New counts: stocks skipped for missing data, and stocks with no earlier value for "crosses".
    They are shown on the results and in the CSV export, and stored by migration V115 (undo
    script in db/rollback).
- **Plain English:** "between ... (both included)", "crosses above ... since the previous upload".
- **Screen:** an upload warning list and a "Skipped: missing data" chip with two short notes;
  nothing else changed.
- **Tests:**
  - QswCalculationAuditTest: 133 table cases, all pass.
  - tools/qs-handcheck: 10 real stocks, 2 strategies, independent Python check, 20/20 match.
  - QswFileTest and QswRulesTest updated to the new behaviour.
- **Your decision:** a column is numeric only when 80% of its filled cells are numbers, so a tiny
  file with one junk value becomes a text column.

## Chart menu, phase 1, and a Telegram fix (2026-12-17)

**Chart (new, Market Analytics > Chart, /chart, V116)**
- Uses TradingView Lightweight Charts 5.4 (open source, Apache 2.0; the TradingView logo and link are kept as
  its licence asks). Added because the app had no financial chart library; it is loaded only with the Chart screen.
- Every price comes from one server-side data provider (ChartDataProvider). For now it is DemoChartDataProvider:
  20 stocks, labelled "Demo data (not real prices)" on screen, in the API and on downloaded images. It runs
  from Jan 2005 (5,000+ daily candles) with 1-minute bars behind 1m/5m/15m/1H, so every timeframe agrees. A
  licensed feed replaces it by implementing the same interface.
- The 30-day lag is applied on the server from the account (DataLagService); institute reads are logged
  (institute-data.txt: lagged chart).
- Screen:
  - symbol search with suggestions and a watchlist (add, remove, click to open);
  - timeframes 1m to 1M; candlestick, bar, line, area and Heikin Ashi;
  - volume, crosshair read-out, last-price line, log scale, auto-fit;
  - 1M to All ranges and a date picker;
  - full screen, the app's light/dark theme, PNG download;
  - data source and "as of"; "For education only. Not a buy or sell call.";
  - older candles load as you scroll back; touch and pinch work on phones.
- Up candles are hollow and down candles filled, so colour is not the only sign.
- Permissions added for all phases: chart.view, chart_indicator.view, chart_drawing.edit,
  chart_layout.edit, chart_builder.edit, chart_share.assign, chart_marker.edit, chart_strategy.view,
  chart_alert.create and chart_others.view.
  - Retail, Distributor, Student, Facilitator and Institute get them; Facilitator and Institute also get
    chart_others.view.
  - Institute ceilings are not raised.
- QswScope.where/maySee take the module's "view others" permission, so the Chart reuses the same visibility
  rule.
- Tests: DemoChartDataProviderTest covers 20 symbols, 5,000+ bars, every timeframe against the minutes,
  pages fitting together, past bars never changing, nothing after the cut-off, bars in progress, and speed.

**Telegram (V117)**
- Fixed: a post stored in demo mode blocked the real post of the same list after live sending was switched
  on (both the code check and the unique index counted demo rows). Demo and real are now unique separately,
  and the demo flag is set when the row is created.
- Fixed: a bot's username (ending in "bot") is refused as the chat ID with a clear reason. A bot cannot post
  to a bot.
- deploy/DEPLOY.md has the steps to make posts reach the channel.

**Build:** the release jar had shipped every earlier front-end build (1,068 chunk files) because the
scratch build did not clear target/classes/static. Now it does: 97 files, 82 MB release.

## Chart menu, phase 2: indicators, drawings, saved layouts (2026-12-18)

**Indicators.** SMA, EMA, Bollinger Bands and VWAP over the candles; RSI, Stoch RSI, MACD and ATR in
panes of their own (RSI with 70/30 lines, Stoch RSI 80/20, MACD 0). Every number can be changed;
at most 10 indicators per chart. The values are worked out on the server by `ScanIndicators`, the
app's one formula module, and never in the browser. `ScanIndicators` gained `bollinger` (population
SD, as TA-Lib) and `vwap` (starts again each trading day, so it is offered on 1m to 1H only). The
server reads extra older candles first (10 x the longest period, 300 to 4,000) so the first candle
shown already has settled values. The indicator list is read by a fixed pattern
(`name:number:number`), never run. Indicators follow the 30-day data lag like the candles, and an
institute login's indicator read is written to `data_use_log` (screen `chart`).

**Drawing tools.** Trend line, horizontal line, vertical line, rectangle and a one-line note (at
most 40 characters), in six colours. Drawings are kept per login and stock and show on every
timeframe at the same moment and price. The list beside the chart removes one or all. A note with
a word the platform never shows (Buy, Sell, Long, Short, Bull(ish), Bear(ish), Target, Stop-loss,
Entry, Exit, Signal, and their plurals) is refused with "This word is not allowed. This platform
is for education only." (`ChartWords`, checked on the server; the screen checks the same list
first). The downloaded image includes the drawings.

**Saved layouts.** "Save as…", "Save", "Delete" and a Layout list: chart type, timeframe, log scale
and indicators (not the stock, so a layout fits any stock). At most 30 per login, names up to 40
characters, also checked for those words.

**Who sees what.** Layouts and drawings are the owner's. `?owner=` lets a Facilitator (own
students), an Institute Admin (own institute) and the Super Admin read someone else's, read-only;
anyone else gets "not found", also by editing the address. Only the owner can change or delete.
Every create, change and delete, and every look at someone else's items, is in the audit log
(`CHART_LAYOUT_*`, `CHART_DRAWINGS_*`, `CHART_VIEW_OTHERS_*`). The screen has no picker for another
person's items yet; the server side is in place.

**Permissions.** `/api/chart/indicators` needs "Use indicators", saving layouts "Save layouts",
saving drawings "Use drawing tools" (all from V116); the buttons hide without them. The MACD lines
are sent as `macd`, `average`, `histogram`.

**Database.** V118: `chart_layout`, `chart_drawing` (JSON built by the server from checked fields).
Undo: `db/rollback/postgresql/V118__chart_layouts_drawings_down.sql`.

**Also changed.** The full-screen button now reads "Close full screen" (it used one of the words).

**Tests.** `ChartIndicatorsTest`: the chart's values against TA-Lib on RELIANCE, TCS and YESBANK
(SMA 20/50, EMA 20/50, BB, RSI, Stoch RSI, MACD, ATR, last 200 candles; 0.01 for prices, 0.1 for
0-100 values), VWAP by hand, the indicator list refusing bad input, and the warm-up giving the same
values as the full history. `ChartSavedServiceTest`: words, layout settings and names, drawings.
`IndicatorReferenceTest` now also checks the shared Bollinger Bands and MACD histogram. 1,060 tests
pass; production build OK. Checked in the browser as a student (indicators, panes, trend line,
saving and applying layouts) on a laptop and at 375 px; by API: Institute Admin reads a student's
layouts read-only and gets "not found" on change and delete; a student editing the address to
another student gets "not found"; no login gets 401.

**Not checked.** The local database runs access control in watching mode (`acl_mode = LOG`), so a
login without "Use indicators" was logged in `acl_refusals` (matched to the right permission) but
not refused locally; on a server in normal mode it is refused.

## Chart menu, phases 3 to 6 and the phase 2 gaps (2026-12-18)

**Phase 2 gaps filled.** Re-reading the phase 2 spec showed missing pieces; they are now in:
- Indicator search box; each indicator has its own colour, line width (1-4 px), Hide/Show and Edit
  (new numbers keep its place, colour and width).
- Fibonacci retracement tool (0, 23.6, 38.2, 50, 61.8, 78.6 and 100 %, each labelled with its price).
- Drawings can be selected (tap or click), moved by dragging, recoloured, a note re-worded, locked
  (a locked drawing cannot be moved, changed or removed) and deleted (Delete key too). Undo and
  redo (buttons, Ctrl+Z, Ctrl+Y) cover every change; each change is saved.
- Layouts now also keep the stock and the drawings. Applying one opens that stock and asks before
  its drawings replace different ones.

**Phase 3: indicator builder** (Chart › Indicator builder, `/chart/builder`, "Use indicator builder").
- An indicator is a list of named steps (Add, Edit, Delete, Move up/down, Duplicate). Blocks:
  - data: open, high, low, close, volume, hl2, hlc3, ohlc4;
  - functions: SMA, EMA, RMA, WMA, RSI, Stoch RSI, MACD, ATR, Bollinger, Highest, Lowest, Change,
    Rate of change, Average volume;
  - maths: add, subtract, multiply, divide, absolute, min, max;
  - compare and combine: greater, less, crosses above, crosses below, AND, OR, NOT.
- A step's input is candle data, a number or an earlier step.
- Each step is checked as you type, and the server checks again: missing period, a step that uses
  itself, a step used before it comes, a deleted step in use, divide by zero, a condition used as a
  number.
- The screen also shows the whole indicator in plain English, a live preview on a chosen stock and
  timeframe, overlay or own pane, and up to 5 levels.
- Save, Save as, Load, Clone, Delete, and Share with your institute ("Share indicators", read-only for
  others). There are 10 templates. Export and import use a JSON file; an import is read as data
  (never run), checked for format, version, size (100 KB) and shape, then checked step by step.
- Saved indicators appear under "My indicators" in the chart's Indicators menu.
- Every value comes from the shared `ScanIndicators` module. It gained WMA, Highest, Lowest, Change
  and ROC, and the old engine's WMA now uses it.
- Warm-up candles and a forming candle stay empty, never 0.

**Phase 4: condition markers** (◆ Markers, "Use markers").
- A marker rule is your own condition (from 8 starting conditions or one of your indicators) plus
  its look:
  - shape: arrow, triangle, circle, square, diamond, flag or cross;
  - position: above, below or on the close;
  - size, and a colour from a neutral set (blue and grey first, no red or green);
  - a label of up to 12 characters, with the forbidden words refused.
- Hovering a marker shows the date, time, rule name and the rule's values.
- A movable info table shows "✓ Condition met" (blue) or "○ Condition not met" (grey) for the latest
  closed candle.
- The Markers list on the right jumps to a date and counts the markers in view.
- Only closed candles are marked, so markers never repaint (tested). No profit, loss or win rate is
  shown. The footer says markers are not a buy or sell call.

**Phase 5: strategies on the chart** (▤ Strategy, "Run strategy on chart").
- Lists the saved Qualified Stocks strategies you may see, with their rules in plain English.
- Each candle is judged by the same rule engine as the table (`QswRules`), on column values worked
  out from candles with `ScanIndicators`:
  - names it recognises include Close/LTP, Open, High, Low, Volume, Prev close, Change, Change %,
    RSI n, EMA n, SMA n, WMA n, ATR n, ROC n, Avg volume n, MACD lines, Stoch RSI, Bollinger bands
    and 52-week high/low (1D only);
  - "crosses" compares a candle with the one before it.
- A column the chart cannot work out (a sector, market cap…) is named, with "Ignore that rule" or
  "Cancel".
- The latest closed candle is marked on the chart with its result.
- Qualified Stocks results have an "📈 Open chart" button. It opens the stock with the strategy and
  shows the table's answer next to the chart's, with the file values beside the chart values; when
  they differ, the screen says why (file values vs candle values).
- A test judges all 20 demo stocks both ways and they agree.

**Phase 6: Telegram alerts** (✈ Telegram alerts, "Send marker alerts").
- "Send to Telegram" on a marker rule or a strategy, on 15m, 1H, 1D or 1W candles, over the stocks
  on your chart watchlist (up to 50).
- Checked every 5 minutes (and by "Check now"). A stock is posted once per candle, only when the rule
  becomes true on a newly closed candle (table `chart_alert_sent`).
- The message is the agreed format: disclaimer first, Date, Strategy, then Stock name, Symbol, Time
  (when the candle closed, IST) and Price. It splits at 20 stocks, and a message with a forbidden word
  is not posted.
- Posts go only to the owner's institute channel (the platform channel for a login with no
  institute). In demo mode they go to the Outbox. They follow the same plan-expiry rule as Qualified
  Stocks alerts.
- "Preview" shows the message without posting.

**Who sees what.**
- Builder indicators, marker rules and alerts belong to their owner. `?owner=` gives a Facilitator
  (own students), an Institute Admin (own institute) or the Super Admin a read-only view; anyone
  else gets "not found", also by editing an id in the address.
- Strategies follow the Qualified Stocks visibility rules.
- Create, change, delete, share, unshare, every alert created, removed and posted, and every look at
  someone else's items are audited (`CHART_INDICATOR_*`, `CHART_MARKER_*`, `CHART_ALERT_*`,
  `CHART_VIEW_OTHERS_*`).
- Marker, strategy, preview and alert reads respect the 30-day lag (`lagged chart` in
  institute-data.txt).

**Database.**
- V119: `chart_custom_indicator`.
- V120: `chart_marker_rule`, `chart_alert`, `chart_alert_sent`, and a trigger removing a deleted
  rule's alerts.
- Undo scripts are in `db/rollback/postgresql/`.

**Tests.**
- `ChartBuilderTest` (9): templates, a 5-step chain by hand, crosses at the exact boundary, a loop,
  divide by zero, a bad import, a forming candle, 5,000 candles × 10 indicators.
- `ChartMarkersStrategiesTest` (12): marker look and forbidden words, starting conditions, markers
  against RSI by hand, no repaint, "became true", 5,000 candles × 10 rules, column recognition,
  ignoring rules, table-vs-chart agreement on 20 stocks, crosses on the first candle and at the
  boundary, the alert message format and the split at 20.
- 1,081 back-end tests pass; the production build is OK.
- Local checks (28 API checks):
  - a student previews with the 30-day cut-off and saves; forbidden names and labels are refused;
  - another student gets "not found" using, deleting or running someone else's items by id;
  - the Institute Admin reads a student's list read-only;
  - no login gets 401.
- In the browser as a student: markers, strategy, info table, markers list, builder with preview;
  the phone width (375 px) has no overflow.

**Not checked.**
- No Telegram channel is set up locally, so the real post refused with "The platform Telegram
  channel is not connected yet". The student's alert also refused because the local institute has
  no plan end date. The preview showed the exact message. The once-per-candle guard is a database
  constraint, but no post reached it locally.
- Local access control runs in watching mode (`acl_mode = LOG`), as in phase 2.

## Real trading for company logins only (2026-12-18)
Asked: remove the real trade option from Retail and Training Institute logins, keep paper trading for them, and keep real trading only for company Employees, Admins and the Super Admin.
- **Rule, on the server** (`PermissionService`): Real orders (`real_trading.create`), Broker connection (`broker.*`) and Auto Buy & Sell (`auto_trade.*`) can be held only by `SUPER_ADMIN`, `ADMIN` and `STAFF` (Employee). For Retail, Training Institute, Facilitator, Student and Distributor they are refused when a role, login or institute is saved, and ignored if already stored.
- **Every real-order path** goes through `TradingController.submitRealOrder`, which now refuses a non-company login with `TRADING-REAL-COMPANY` (403) even in watching-only access mode. The Auto Buy & Sell real switch (`realTradingAllowed`) is true only for company logins, and the user admin form refuses a real-trading switch for others (`TRADE-COMPANY-ONLY`).
- **V121** removes the stored grants from those roles, logins and institute limits and turns off their `real_trading_enabled`. Saved broker details are kept but are no longer reachable or usable for orders. The rollback note explains a manual undo.
- **Screens**: the Trading page offers only Paper Trading to these logins, and its confirm box says no real money is used. The Broker Connections and Auto Buy & Sell menus disappear with their permissions. On the Permissions screen these rows show "Company logins only" and cannot be ticked for those roles.
- **Employees (owner's choice, same day)**: V122 gives the Employee role (STAFF) the Trading page, Real orders and Broker connection, so Employees get real trading by default. Auto Buy & Sell stays with Admins. A login-level deny on the Permissions screen still wins. Every real order still passes the pre-trade gate, needs a verified, trading-enabled broker, and stops at the kill switch. Admin keeps its existing grants.
- **Checked**: 1,083 back-end tests (new `RealTradingCompanyOnlyTest`), the production build, and local start applying V121. By API: Super Admin `realOrders=true`; Student, Retail and Employee `false`; real orders from Student and Retail refused (403); granting Real orders, Broker or Auto Buy & Sell to Retail or Student refused; granting Real orders to an Employee accepted (then restored). No real order was sent from a company login.
- **Checked after V122**: Employee logins (compliance, sales manager) get `realOrders=true`, broker access and no Auto Buy & Sell. Retail and Student logins are unchanged (`false`, no broker).
- **START.bat start lock**: the lock was released only after java exited, and closing the window (the normal way to stop) skipped that, so a START within 15 minutes said "Another start is already in progress". It is now released as soon as the app listens on its port. Checked: the lock is gone once the app is up; the file is still CRLF.
- **Release**: `release/TradeRakshak-11.5-2026-12-18` rebuilt with migrations up to V122.

## SEBI and security audit fixes (2026-12-18)
Code items from SEBI-SECURITY-AUDIT.md. No Flyway migration; nothing deployed.
- A1 EDIT service/qsw/QswService.java `alertAccess`: Retail and Distributor logins can no longer post Telegram alerts (live prices in the company's channel need SEBI research-analyst registration). Chart alerts use the same check. Institute logins still post to their own channel on delayed prices.
- A7 EDIT service/DataLagService.java: institute cut-off = today minus (lag + 1) days, so no shown price is exactly 30 days old. Tests DataLagServiceTest (new aPriceExactlyThirtyDaysOldIsNotServed) and DataViewPriceTest updated.
- B5 Content-Security-Policy: EDIT config/SecurityConfig.java sends it on every response (scripts from this site only, styles also from Google Fonts, no framing, no plugins); EDIT config/AppProperties.java `DEFAULT_CSP`; EDIT application.yml `app.security.content-security-policy: ${CONTENT_SECURITY_POLICY:}` (empty = the default). NEW frontend/src/assets/js/theme-init.js holds the former inline theme script of index.html; EDIT angular.json `inlineCritical: false`, so the build adds no inline `onload` handler. Checked in a browser with the policy applied: login, home, chart (with live feed) and trading pages load with no CSP refusals.
- B6 Two-factor: EDIT service/TwoFactorService.java. A Super Admin, Admin or Employee login that can place real orders (`real_trading.create`) or connect a broker (`broker.edit`) must set up two-factor before any other screen opens, whatever *Two-factor for admins and employees* says, and cannot switch it off. Other staff follow the setting as before; Retail, Institute and Student logins are never forced. EDIT security/two-factor.component.ts explains why. NEW test TwoFactorMoneyLoginTest (4). Recovery: backup codes, Accounts › Clear two-factor, or the SQL in DEPLOY.md §8. Seen in the browser: the local Super Admin is sent to the two-factor page after sign-in.
- B7/B10 EDIT deploy/nginx-traderakshak.conf: request limits per client address (sign-in 30/min burst 30, API 30/s burst 100, answer 429) and no access log for the live-price stream (its token is in the address). `nginx -t` not run (no nginx on this machine).
- B8 string-built SQL replaced with bound parameters in TradingController, EnterpriseController, DataController, AdminManagementController, SubscriptionAdminController and VolumeBreakoutAutoTradeService. Each new statement was prepared against the local database with the parameter types the app sends.
- B4 EDIT backend/pom.xml: Spring Boot 3.3.0 → 3.3.13 (last 3.3 patch). Spring Security 6.3 there: `contentSecurityPolicy` is called before `permissionsPolicy`, whose deprecated form returns its own object. Angular is already 18.2.14 (last 18.x); `npm audit --omit=dev` still reports 4 high and 5 moderate that need Angular 19+. Recommended separately: Spring Boot 3.5.x and Angular 20+.
- DOCS: SEBI-SECURITY-AUDIT.md marks each item fixed or open; deploy/DEPLOY.md §6 (nginx limits, CSP setting, close 8080) and §8 (two-factor and recovery, the 30-day boundary, no Retail alerts).
- Checked: `mvnw test` 1,089 run, 0 failures (Spring Boot 3.3.13); `ng build --configuration production` passes. The browser check served the new build with the same policy from a small test server in front of the running 8080 app; the 8080 app itself was not redeployed, so the header as sent by Spring was not seen live.
- Still open (server or legal): B1 HTTPS, B2 close 8080 and restrict SSH, B3 switch access control to refusing, B9 server secrets, B11 operations, A2–A6.

## Registration with OTP for Retail and Distributor, and demo booking (2026-12-18)
Asked: replace the sign-in page registration with a short form verified by codes, Retail and Distributor only, and keep (rebuild) demo booking.
- **Register (sign-in page > Register, `/register`).** Step 1 "I am a": Retail or Distributor (no Training Institute: institutes join by enquiry or onboarding). Step 2: full name, email, Indian mobile, the ticked declaration "I declare that I am 18 years of age or older." and the terms and privacy notice. Nothing else. Each field is checked on leaving it and on submit, with the message next to it; an unticked declaration says "You must be 18 or older to register." The old under-18 / parental-consent path and the PAN form are gone (`POST /api/auth/register` refuses with `REG-OLD`). A distributor's `?ref=` link is still carried through silently.
- **Codes** (`OtpService`): one 6-digit code to the email and one to the mobile; 10 minutes, single use, kept only as a keyed hash, 5 wrong tries then start again, a new code after 30 seconds and at most 3 more an hour. Limits per email, mobile, device and address (5/5/5/20 attempts a day) and a simple sum check with a hidden field (`BotCheck`). Messages for a wrong, expired or used-up code and too many tries. An email or mobile that already has an account gets the same neutral answer and no code; the owner is emailed that someone tried.
- **After both codes:** the user ID is chosen (RT-xxxxxx or DS-xxxxxx), the user sets a password (8+, upper, lower, number, strength bar, show/hide) and only then is the account created. Sign-in now accepts the user ID, the email or the mobile. Retail is Active at once and gets the ID by email and SMS. Distributor is Pending with reference REG-xxxxxx; Super Admins get a bell; it appears in **Administration > Registrations** with a count in the menu; approve or reject (reason required). The applicant is told by bell, email and SMS; a rejected one sees the reason when signing in.
- **Book a demo (`/book-demo`):** name, email, mobile, Online or In person, and a free slot (next 14 days, Monday to Saturday, 10:00, 12:00, 15:00, 17:00 India time; taken slots hidden). Confirmed after a code to the email or the mobile; a unique index makes a double booking impossible. Confirmation shows the reference (DEMO-xxxxxx), sends an email and SMS, and offers a calendar file (.ics). Manage booking moves or cancels it with the reference and a new code. Reminders one day and one hour before (scheduled job every 5 minutes).
- **Administration > Enquiries and demos:** Super Admin and Admins see every demo, assign it to an employee (bell to them), set Requested / Confirmed / Completed / No-show / Cancelled and add an outcome note; an employee sees only demos assigned to them. Every change and the full history are in the audit log.
- **Demo mode** (`OTP_DEMO`, on by default): nothing is sent; codes and messages go to the existing Outbox marked DEMO and a labelled "Demo OTP" note shows on screen. Turn it off for production (DEPLOY.md). Outside demo mode codes are never stored, logged or shown.
- **Privacy and rules:** a short note under each form says why email and mobile are asked and that nothing else is collected; "TradeRakshak is for education only. It does not give buy or sell advice." under both forms; no other message uses those words. Registrations, verifications, approvals, rejections and demo changes are in the audit log; the declaration is in the consent log.
- **Files:** V124 (+ rollback); `service/registration/` (OtpService, BotCheck, PreAccountMessages, RegistrationService, DemoBookingService); SignupController, RegistrationDeskController; `AuthService` (sign-in by mobile, pending/rejected messages, old register closed); `NotificationDeliveryService.sendDirect`; Angular `auth/register`, `auth/demo/book-demo`, `registration-desk/*`, login page buttons, menu count; access files; `RegistrationRulesTest`; `tools/registration-e2e.mjs` and its cleanup SQL.
- **Fixed during testing:** a wrong code is now counted even though the request is refused (the count was rolled back with the refusal, so the 5-try limit never triggered); a taken slot raises its own error (409 `DEMO-TAKEN`) so nothing half-done is saved; the demos desk crashed when no filter was given; the desk addresses moved from `/api/admin/...` to `/api/registration-desk` and `/api/demo-desk`, because `/api/admin` is open only to admin roles and an Employee could never reach their assigned demos; `/book-demo` showed inside the signed-in frame and its day strip pushed the page sideways; the Registrations cards now show Approved and Rejected counts; the two form checkboxes are linked to their text by id. The cleanup SQL no longer touches the audit log, which cannot be deleted from.
- **Tested (18 Dec, throwaway database `traderakshak_regtest` on port 8091, demo mode):** `tools/registration-e2e.mjs` 77/77: options, every field error, unticked declaration, valid Retail with sign-in by ID, email and mobile, wrong / expired / reused code, the 5-try limit, the 30-second wait and the 3-an-hour resend limit, already-used email and mobile (neutral answer, owner told), Distributor approve and reject (reason shown at sign-in), bells and the menu count, demo booking, a double booking of one slot, reschedule, cancel, reminders, the Super Admin desk, an Employee seeing only assigned demos, the audit rows. In the browser at 1366 px and 375 px: login, Register (Retail through to sign-in), Book a demo, both desks. Backend 1108 tests pass (one Insights test needs `tools/insights-sample.sql` beside the build); `ng build --configuration production` passes.
- **Not tested:** real email and SMS delivery (demo mode only, no SMTP or MSG91 keys here); the production server.
- **Deployed locally (18 Dec, 12:46):** 8080 rebuilt by START.bat; database backed up first, then V123 and V124 applied.
- **Sign-in with an unexpected field** (for example `username` instead of `email`) returned SYS-500 because an unreadable request body was not handled; `GlobalExceptionHandler` now answers 400 `VAL-002` naming the field.

## Application Insights (2026-12-18)

New menu **Administration > Application Insights** (`/insights`, migration **V123**). Nothing else changed in behaviour,
except one new audit row when a forbidden word is refused (below).

- **Users:** headline cards for Total, Active and Inactive users; one card per category (Retail, Distributor,
  Institute with its Admins, Facilitators and Students, Employees, Super Admins) with status counts (Active, Pending,
  Locked, Inactive, Suspended, Deleted, each with its icon and word); new this week and month, new in the chosen dates,
  signed in in the last 7 and 30 days, never signed in; a trend line of users over time (click a point to list them).
  Filters: from/to dates, "view a past date" (users as they were that day), institute, category, status.
- **Every number is a button.** It opens a side panel with a breadcrumb (Insights › Users › Retail › Locked) and Back,
  10 rows a page, search, sorting, column show/hide and CSV export. The count and the list are built from the same
  FROM and WHERE (`InsightCatalog`), so they cannot disagree; `InsightsCountMatchesListTest` checks every number for
  four kinds of viewer against the local database. A user row opens the user's details: profile, status, institute,
  last sign-in, features used, sign-ins, reported issues and feedback with their replies, audit history.
- **Risks** in seven segments (accounts, institutes, Retail and Distributor, access control, alerts and data,
  compliance, security) plus demos not confirmed within a day: count, Low/Medium/High (icon and word), since when,
  owner and next step. The Super Admin edits the rules and levels on the Settings tab (audited, `INSIGHT_RULE_SAVED`).
  Under-18 users without parental consent shows **Not recorded**: no date of birth or consent is collected anywhere,
  so it is never counted as 0.
- **Help and feedback:** open issues, new today, overdue, average first reply and resolution time, average rating,
  counts by screen, institute and status. A row opens the thread; replies and staff notes go through the existing
  support desk (`SupportDeskService.comment`), which sends the bell and outbox notice; staff notes are never shown to
  users. Assigning, status, priority and merging stay on the Issue and Feedback desks. A **Help and feedback** button
  in the header links every role to Report an issue, Give feedback and My requests.
- **Usage:** features most and least used with a bar per day, sign-ins by day and hour, laptop vs mobile, Telegram
  posts sent and failed by institute.
- **Enquiries, demos and distributors:** enquiries new and converted with the percentage; demo bookings (from V124)
  by status with rates, the next 7 days, not confirmed after a day, by mode, by employee, per day, and bookings
  followed by a registration with the same email or mobile; a booking opens its track (its audit rows in time order);
  referred users and sales per distributor.
- **Who sees what (decided on the server for every number, list, export and link):** Super Admin everything; Admin
  everything, or the institutes on their list; Employee only the sections granted to them, the platform's own logins
  plus listed institutes, and only the demos assigned to them; Institute Admin their own institute; Facilitator their
  mapped students; Student, Retail and Distributor nothing (edited addresses and ids answer "Not found").
- **Privacy:** lists mask email (`dxxx@domain`) and mobile (`98xxxxx210`); without "open user details" names show as
  initials. Full values only in the user detail view. Opening a user (`INSIGHTS_USER_OPEN`), a demo and every export
  (`INSIGHTS_EXPORT`) is in the audit log. CSV cells cannot start a formula.
- **Forbidden words:** when Chart or Qualified Stocks refuses a word, one `WORDS_REJECTED` audit row is written for
  the login (the text itself is not stored). The refusal message is unchanged.
- **Sample data for testing:** `tools/insights-sample.sql` (216 users, 36 issues with replies, 24 feedback, sign-ins,
  Telegram posts, enquiries, referrals, commissions, uploads, demos) and `tools/insights-sample-cleanup.sql`.
  Local only, never on the server. No audit rows are faked (the audit log cannot be deleted from), so feature
  usage and security counts are real activity. `tools/insights-roles-check.js` signs in as each role and checks
  the refusals.
- **Browser check fixes:** list and CSV times show as `2026-12-18 14:05` (India time) instead of milliseconds;
  clickable cards keep the card look; day bars show every day of the chosen dates (zero days drawn flat, up to
  62 days); the header Help button shows its words only on wide screens so the header fits a 1024 px laptop;
  sample replies and resolve times never fall in the future.

## Public marketing website (2026-12-18)

- **New:** `website/TradeRakshak_Website.html`, one self-contained file (all CSS and JavaScript inside) that also opens
  straight from disk. Pages: Home, About, Features, Strategy Builder, Academy, Pricing & Subscription, Distributor
  Programme, Contact, Legal (7 documents) and a Sitemap & specs page (site map, what each page does, reusable parts,
  integrations needing approval). No invented prices, figures or reviews; SEBI disclaimer on every page; the
  forbidden trading words do not appear.
- **Hosted with the app:** the build copies it into the jar (pom.xml `copy-angular-build`); it opens at `/site`
  (`WebConfig` view mapping). `SitePagePolicy` gives only `/site` a security header that allows the website's own inline
  script by its SHA-256 hash; every other page keeps `script-src 'self'`. START.bat rebuilds when the website file
  changes. Test: `SitePagePolicyTest`.
- **Tested (18 Dec):** all pages, menus, filter, cards, forms, cookie banner at 1366 px and 375 px, no sideways
  overflow; on a test copy of the built jar (port 8091) `/site` ran with no console errors under the server's header
  and its Register button opened the app's `/register`. 1116 backend tests and the production Angular build passed.
- **Not done / needs approval:** contact and newsletter services, domain, prices, legal wording, company and
  grievance details. Whether the bare domain should show the website is your choice (one nginx line in DEPLOY.md).
- **Bare address opens the website (18 Dec, later):** decided by the owner ("Start should land on the website; work the
  same as on the server"). The Angular root route now sends a visitor who is not signed in to `/site` (`websiteGuard`);
  signed-in users still go to their home page. No nginx line needed, so local START and the server match. Tested:
  `/` -> `/site` signed out, website Sign in -> `/login`, `/` -> `/home` signed in; production build passed.

## Two-factor refusal opens the set-up page (2026-12-18)

- **Problem:** a money login (Super Admin, Admin, Employee) without two-factor saw "Access denied. Insufficient
  permissions." on Chart and every other panel. The gate refused with MFA-SETUP, but the error handler turned every
  refusal into the generic AUTH-403, so the screen could not tell it should open the set-up page.
- **Fix:** the handler keeps the code (`MFA-SETUP`); the error interceptor opens `/two-factor` when it sees it.
  Other refusals are unchanged. Test: `AccessDeniedCodeTest`. Tested in the browser: Super Admin without two-factor
  opening `/chart` lands on the set-up page.

## Server-like check of the whole app (2026-12-18)

- **How:** the built jar run with the production profile (`SPRING_PROFILE=prod`, HTTP as behind nginx) on port 8091 against the
  throwaway database `traderakshak_regtest` (migrated to V125). 8080 and the main database were not used.
- **First landing:** a visitor who is not signed in at the bare address lands on the website (`/site`), on laptop and phone,
  with no console errors; a signed-in user lands on Home.
- **Screens:** every sidebar screen opened with no error message and no failed request: 51 as Super Admin, 17 as an
  institute student. Registration and demo booking end-to-end: 77 of 77.
- **Fixed:**
  - Qualified Stocks showed "Access denied. Insufficient permissions." to institute logins: the screen asked for the 3:15 PM
    lists, which the server refuses to institute scope (same-day prices). It now asks the data-lag answer first and, for
    institute scope, shows a note instead of the lists; their own uploads work as before.
  - The sidebar logo linked to `/stock-tracker` (Stock Upload), so logins without upload rights were bounced to Home. It now
    opens Home for everyone.
  - Trading priced an empty order on opening; institute logins saw "Symbol is required." before typing. No price check
    is made until a stock is named.
- **Tests:** 1120 backend, 20 front-end, production Angular build: all passed.
