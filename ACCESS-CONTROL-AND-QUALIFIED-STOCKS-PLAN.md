# Access Control & Qualified Stocks: Audit and Plan

Date: 13-Dec-2026 (IST). Status: **waiting for your approval. No code, database or configuration has been changed.**

**How this was checked.** By reading the code and running read-only queries on the local database. No endpoint was called to exploit anything, and the live server was not touched. "Confirmed in code" means the code path was read end to end. File references are `File.java:line` under `backend/src/main/java/com/traderakshak/`; line numbers are as of today and other work is in progress on some of these files.

**Your Project Context placeholders were empty.** Assumed from the repository: web app; Spring Boot 3.3 (Java) + Angular 18; PostgreSQL with Flyway migrations (latest V79); live server in use; IST.

---

## 1. Read this first: urgent security holes

These exist today, separately from the new feature. Self-registration is open (`AuthController.java:50`), so "any logged-in user" means **anyone who can reach the site**.

| # | Hole | Evidence | Effect |
|---|---|---|---|
| U1 | Any logged-in user can download **any database table** as CSV | `DataController.java:1327`, no role check; every table is offered (`:2094`) | Exposes `users` (password hashes, PAN, API keys) and `broker_credentials` |
| U2 | Broker access token, PIN and TOTP secret are only **Base64-encoded, not encrypted** | `BrokerController.java:1104-1122` | With U1, broker login secrets are readable |
| U3 | Any logged-in user can **upload rows into, empty, or wipe** tables | `DataController.java:1370`, `:1417`, `:1786` | Upload has no protected-table list, so a new super-admin row could be inserted. Wipe keeps only `users`, `institutions`, `backup_registry` |
| U4 | An institute admin can **become a super admin** or reset anyone's password | `AdminManagementController.java:65`, `:140`; `UsersController.java:25`, `:49` | Full takeover |
| U5 | Demo accounts with known passwords, including a super admin, are **re-created at every start** if missing | `config/DataInitializer.java:28-100` | Anyone who has seen the code can try them |
| U6 | The sign-in token secret has a **default in the code** | `application.yml:118`, `START.bat:124` | If the server ever runs on the default, tokens can be forged. `install.sh:50` does generate one; please check the server's `.env` |
| U7 | Any logged-in user can **change platform-wide auto-trade settings** and switch PAPER/REAL mode | `VolumeBreakoutAutoTradeService.java:353`, `:427` | Changes the settings your account trades with. Real orders still need your own authorisation and broker |
| U8 | **SQL injection** in the marketplace category filter (any user), audit-log and user-report filters (admins) | `StrategyBuilderController.java:537`; `EnterpriseController.java:281`, `:375` | Can read other tables |
| U9 | Creating a user stores the **typed password in plain text** in the audit table | `AdminManagementController.java:104` | Passwords readable in `user_management_audit` (0 rows locally) |

**Recommendation: approve Phase 0 (section 8) on its own and deploy it first.** It only locks these down and changes nothing you see as Admin. After it is live, change the broker PIN/TOTP secret, and all admin passwords.

---

## 2. Audit

### 2.1 Summary table

| Requirement | Exists | Partial | Missing | Files |
|---|:--:|:--:|:--:|---|
| 1. Login with role-type choice | | | X | `login.component.ts`, `AuthController`, `AuthService` |
| 1. Role stored and checked | | X | | `User.java` (`user_type`, 17 values), `SecurityConfig.java:124-127` |
| 1. Distributor placeholder | | | X | |
| 2. Role-wise menus from a table | | | X | Menu is hardcoded: `app.component.ts:200-233` |
| 3. Institute creates its users | | X | | `UserHierarchyService.java` (never checks the institute) |
| 3. Username, forced password change | | | X | Login is by email only |
| 3. Password hashing | X | | | BCrypt 12 |
| 3. Bulk upload with error report | | X | | `AdminManagementController` `/users/bulk`, `/users/template` (admin only) |
| 3. Student to facilitator mapping + history | | | X | |
| 3. Max users per institute | | X | | `institutions.max_users`, `max_students` exist; not enforced |
| 4. Data isolation | | X | | See 2.4 |
| 5A. System logic hidden | | | X | See 2.5 |
| 5B. User logic owner-only | | X | | New builder (`ScannerService`) correct; older one leaks |
| 6. Admin sees everything | | X | | Screens are spread out; no filters by institute/facilitator |
| 6. Login activity | | X | | Successful logins only, in `activity_logs` |
| 6. Audit log of admin actions | | X | | `user_management_audit`, `activity_logs`; not complete |
| 7. Permission tables and screen | | X | | `permissions` has 10 rows (2 modules); `hasPermission()` is never called |
| 7. Super-admin protection | | | X | |
| 8A. Daily 3:15 history | | X | | RSI 45 and F&O are stored per day; Eligible 0-5% is not |
| 8B. Date-wise screen | | | X | Only Eligible has a single-date picker |
| 8C. Excel + CSV download by range | | | X | CSV only, one day at a time. Excel library (Apache POI 5.2.5) is already installed |
| 8D. Export permission | | | X | |

### 2.2 Your Step 1 questions

**Current login and role field.** Email + password, plus the SEBI tick box. JWT, 30-minute access token and 24-hour refresh token, no server-side session. Lockout after 5 wrong passwords for 30 minutes. Role is `users.user_type`, with an older `role` column kept in step. Two defects: a refresh token is accepted as an access token (`JwtService.java:77` does not check the type), and logout does nothing on the server (`AuthController.java:76`).

**Existing permission system.** Hardcoded role lists on some endpoints, plus the rule that `/api/admin/**` needs an admin. About 490 endpoints exist and only about 40 carry a role annotation. `institution_admin` counts as an admin everywhere (`User.java:135`, `auth.service.ts isAdmin()`). The role order also lets a *trainer* manage an *institution admin* (`User.java:156-157`).

**Institute, facilitator, student structure.** `institutions` has 2 rows (TradeRakshak, Sahi Traders Academy) and `users.institution_id` links users to it. There is no facilitator-student mapping. Unused tables from an older system (`inst_students`, `inst_faculty`, `faculty_batch_assignments` and others) will be left alone.

**Existing admin panel.** Users, User Hierarchy, Unusual Alerts, Feature Config, System Settings, Project Health, Agents, ML Engine and Communication screens. Admin can create, suspend, reset, bulk-upload and change plans.

**Login activity.** Only successful logins (39 rows locally). Failed attempts, logout, device and last-active are not recorded. `login_history` and `audit_login` exist, but nothing writes to them.

**Can users build their own logic?** Yes. *Strategy Builder* (`scanner_strategies`) stores and checks the owner. The older canvas (`strategies`) stores the owner but mostly does not check it.

### 2.3 Current Admin menu (in order)

| Group | Items |
|---|---|
| Market Analytics | Stock Tracker Dashboard, Stock Upload, Trading, Trade Journal, Profit & Loss, Data Warehouse, Events Calendar, Broker, Reports |
| Future & Option | F&O Volume Sell |
| Strategy | Auto Buy & Sell, Strategy Builder, Strategy Tester |
| User Management | User Hierarchy |
| Administration (admin only) | Users, Unusual Alerts |
| Settings | Indicator Engine, Profile, Issues, Feedback |

Only "Administration" is hidden from non-admins today; every other item shows for everyone. About 25 more screens open by typing the address, for example `/admin/feature-config`, which has no guard (`app.routes.ts`). The client reads its role from browser storage, so the browser's view of "admin" can be edited by the user; only server checks count.

### 2.4 Where one user can see or change another user's data

Critical items are U1-U9 above. The rest, worst first:

| Severity | Endpoint | Problem |
|---|---|---|
| High | `DELETE /journal/{id}` (`TradeJournalController.java:111`) | Deletes anyone's older journal entry |
| High | `PUT`, `DELETE /strategies/{id}` (`StrategyController.java:37-52`) | Edits or disables anyone's strategy |
| High | `GET /strategies` (`StrategyController.java:22`) | Lists **all users'** strategies with their logic |
| High | `/strategy-builder/strategies/{id}` and its delete, workflow, scan, backtest, walk-forward, versions, restore, performance, health, last-scan (`StrategyBuilderController.java:284-616`) | No owner check; only edit and publish check |
| High | `/strategy-builder/backtests/{id}`, `/alerts/{id}/history`, `/backtests/{id}/monte-carlo` | No owner check |
| High | `GET /user-hierarchy/users`, `/users/{id}` (`UserHierarchyController.java:60-83`) | Users of **all institutes**, including API keys. A paid subscriber can list, suspend and reset free-trial users |
| High | `POST /user-hierarchy/users/{id}/reset-password` (`:156`) | Any institute; returns the new password |
| High | `GET /users`, `/admin/management/users/dashboard`, `/users/download` | Institute admins see every institute |
| High | `GET /journal` (`TradeJournalController.java:38`) | Institute admins see all users' trades |
| Medium | `/ranking/results/{runId}`, `/ranking/export/{runId}` (`StockRankingController.java:92`, `:146`) | No owner check |
| Medium | `/enterprise/scanners/{id}/run` (`EnterpriseController.java:117`) | Runs anyone's scanner |
| Medium | `/tracker/trade-batches/{id}` delete (`StockTrackerService.java:19580`) | Checks the institute, not the user. Stock rows are deleted before the check |
| Medium | `/tracker/jobs/{jobId}` view, pause, resume, cancel | No owner check |
| Medium | `/trading/checklists/{id}` toggle, delete | Shared by the whole institute |
| Medium | All of `/data/**` (82), `/events` create/edit/delete, `/sync/run`, `/live-prices/restart`, `/api/api/indicators/settings` and cache clear | Platform operations open to any login |
| Medium | `/api/api/admin/project-health/**` (10) | Double `/api` prefix puts it **outside** the admin rule (`WebConfig.java:37`, `ProjectHealthController.java:14`). Same cause on `AppConfigController`, which is protected by its own annotations |
| Low | `/enterprise/branding/{institutionId}`, `/subscriptions/activate` (free plan change in testing mode) | By design today; review |

**Already correct:** broker connections, watchlists, paper trades, portfolios, v2 journal, Strategy Builder (`ScannerService`).

### 2.5 Where system logic is visible to non-admins

| Place | What shows |
|---|---|
| Stock Upload screen | Full rule text for Eligible 0-5%, rule tooltips, RSI 45 "entry test" panel, "why each stock was removed", per-condition pass/fail, Reason column |
| F&O Volume Sell | Conditions, score, checklist, backtest |
| Stock Tracker Dashboard, Tracker Dashboard, Stock Ranking | Rank weights, score breakdowns |
| Auto Buy & Sell | Entry and exit conditions, limits |
| Indicator Engine, Feature Config | Settings |
| APIs | `/tracker/config`, `/tracker/automation/config`, `/ranking/weights`, `/trading/volbreakout/settings`, `/tracker/volbreakout/*` (screening steps), `/tracker/eligible/qualified` (`*_condition_status`, `qualification_reason`), `/tracker/fno-volume-sell*`, `/strategy-builder/ai/next-day/model`, `/api/admin/config/public` |
| CSV files | Rules are written into the headers, for example `StockTrackerService.java:14986-15004` |
| Login page | Mentions "RSI and stochastic rules". To be reworded |
| List names | "RSI 45 Previous Close Less Than Base Price with Volume & Stochastic" **is** the rule. Non-admins need neutral names |

### 2.6 The 3:15 PM scan

| List | Where | Stored per day? | Re-run | Missed run |
|---|---|---|---|---|
| RSI 45, two lists | `StockTrackerService.java:9480`, every minute, acts at the configured time (15:15 IST) | Yes, `volbreakout_shortlist`, **top 5 per list** (configurable) out of all that qualify | Never overwritten | Rebuilt and stored next morning, marked late (`:8437`) |
| F&O Volume Sell | `FnoVolumeSellService.java` `lockIfDue`, 15:15-15:29 IST | Yes, all that qualify, with a run record | Never overwritten | Late lock up to 15:29, then lost |
| Eligible 0-5% | `EligibleStockQualificationService.java:692` | **Only if someone opens the screen after the day is complete**; never at 3:15 | Overwrites that day | Lost |
| User strategies | `scanner_strategies` | **No.** Only the last run time and count | | |

- The timezone is IST on every schedule, even when the server runs in UTC. Weekends and holidays are skipped using the NSE holiday table, which currently ends at 25-Dec-2026.
- All stored lists belong to user 1. **A Retail or Student login sees empty lists today**, because the scan uses each user's own uploaded stocks.

---

## 3. Proposed roles and menus

### 3.1 Role mapping for existing users

`user_type` stays as it is, so nothing existing breaks. A new `role_code` column drives access.

| Existing type | New role |
|---|---|
| super_admin | Super Admin (protected) |
| platform_admin, admin | Admin |
| institution_admin | Training Institute |
| trainer | Facilitator |
| paid_subscriber, free_trial, level_1-3 and agent_* in TradeRakshak (institute 1) | Retail |
| The same types in any other institute | Student |
| compliance_officer, research_analyst, sales_manager, support_executive | Staff: Profile only, until you grant more |
| none | Distributor: role exists, login refused with "Coming Soon" |

Before migrating the live server you get a read-only script that lists each user and the proposed role, to check first.

### 3.2 Menus, item by item

Same sidebar design and icons. **V** = view, **E** = export, "own" = own data only.

**Admin:** unchanged, plus a new group **Access Control**: Users & Institutes, Permissions, Login Activity, Audit Log, Qualified Stocks (all users).

| Item | Retail | Institute | Facilitator | Student |
|---|:--:|:--:|:--:|:--:|
| Dashboard (new, simple, role-specific) | V | V | V | V |
| Qualified Stocks (new) | V, E | off | off | off (can allow) |
| Trading, paper only | V own | | | V own |
| Trade Journal | V, E own | | | V own |
| Profit & Loss | V own | | | V own |
| Events Calendar, read only | V | | | V |
| Broker, own connection | V own | | | |
| My Logic (Strategy Builder) | off (can allow) | | | off (can allow) |
| Reports | V own | V own institute | | |
| Facilitators (new) | | V, create, edit | | |
| Students (new) | | V, create, edit | | |
| Mapping (new) | | V, edit | | |
| Login Activity (new) | | V own institute | V assigned students | |
| My Students (new) | | | V assigned | |
| Profile, Issues, Feedback | V | V | V | V |

**Never offered to non-admins:** Stock Tracker Dashboard, Stock Upload, Data Warehouse, F&O Volume Sell, Auto Buy & Sell, Strategy Tester, User Hierarchy, Users, Unusual Alerts, Indicator Engine, and every settings screen. Their results reach users through Qualified Stocks. The Permissions screen shows these items locked for non-admin roles, so they cannot be granted by mistake.

---

## 4. Technical design

### 4.1 Database (migrations start at V81; V80 is reserved for the F&O update in progress)

Two of your table names already exist with a different shape (`permissions`, `role_permissions`), and `institutions` already holds the institutes. To avoid breaking the current app or storing the same thing twice:

| You asked for | Will be |
|---|---|
| roles | `acl_roles` |
| permissions | `acl_permissions` (module, function: view/create/edit/delete/export; admin_only flag) |
| role_permissions | `acl_role_permissions` |
| user_permissions | `acl_user_permissions` (allow or deny, overrides the role) |
| institutes | existing `institutions` + `max_facilitators`, `can_create_users` (uses existing `max_students`) |
| institute_users | a view over `users` (`institution_id`, `role_code`). One user, one institute, by design |
| student_facilitator_mapping | same name; unique on student; database check that both are in the same institute |
| mapping_history | `student_facilitator_mapping_history` (from, to, who, when) |
| qualified_stocks | same name, plus `qualified_lists` and `qualified_runs` |

New on `users`: `role_code`, `username` (unique, ignoring case), `must_change_password`, `password_changed_at`, `token_version` (lets a reset or deactivation end sessions at once), `last_active_at`. `username` for existing users is filled from the part of the email before the @, with a number added on a clash. Email login keeps working.

New `login_activity`: user, typed login name, success, reason, IP, device, login, last active, logout times. New `audit_log` for admin, institute and download actions; insert only.

### 4.2 `qualified_stocks`

| Column | Notes |
|---|---|
| id, qualified_date, qualified_at | DATE, and TIMESTAMPTZ always displayed in IST |
| symbol, stock_name, exchange, sector | Exchange is NSE |
| source_type, logic_id, owner_user_id | SYSTEM or USER_LOGIC. For SYSTEM, `logic_id` points to `qualified_lists` and the owner is empty |
| institution_id | Owner's institute, for Admin filters |
| rank_no, price, prev_close, change_pct, volume, signal_label | **Result columns: everyone with permission** |
| admin_detail (JSONB) | Base price, volume ratio, 20-day average, RSI, stochastic, RS, score: **Admin only**. Never read by the non-admin query, so it cannot leak |
| origin | LIVE, LATE, BACKFILL |
| created_at | |

- **Unique key:** (qualified_date, symbol, source_type, logic_id, owner_user_id), as a unique index using `COALESCE(...,0)`, because PostgreSQL otherwise treats empty values as different and allows duplicates.
- **Write rule:** insert, and do nothing if the row exists. A stored day can never change. A database trigger refuses UPDATE and DELETE.
- **Indexes:** (qualified_date desc, symbol), (owner_user_id, qualified_date desc), (symbol, qualified_date desc).
- **`qualified_lists`:** internal name (Admin) and public name (others), and whether non-admins may see it.
- **`qualified_runs`:** one row per list per day: DONE, LATE or FAILED, time and count. This is how the screen tells "0 qualified" from "scan did not run". Without it a failed scan would look like an empty day.

### 4.3 Server checks, in order

1. **Login check:** valid token, *access* type, current `token_version`, active user. Role and institute come from the database, never from the request.
2. **Password check:** if a change is due, only the change-password call works.
3. **Permission check:** each endpoint is tagged with module and function. **An endpoint with no tag is refused to non-admins**, and a test fails the build if one is untagged. This closes the ~490 endpoints in one move.
4. **Ownership and institute check:** one shared guard; another user's ID returns 403 (an ID that does not exist also returns 403, so IDs cannot be probed).
5. **Response cleaning:** non-admins receive purpose-built results with a fixed list of allowed fields, for both lists and files. An allow-list is safer than removing known fields, because a new field stays hidden by default.
6. **Generic errors** for non-admins; details go to the server log.

**Super-admin protection:** its permissions cannot be edited, its account cannot be deactivated or demoted by another role, and the last active super admin can never be removed (checked in code and by a database trigger).

### 4.4 APIs

| API | Purpose |
|---|---|
| `POST /auth/login` (+ role type), `/auth/logout`, `/auth/change-password` | |
| `GET /me/menu` | Allowed menu and functions; drives the sidebar and buttons |
| `GET /qualified-stocks` | from, to, search, sort, page, list; Admin also user, role, institute, source, logic |
| `GET /qualified-stocks/summary` | Date-wise counts, total, pending/holiday/failed status |
| `GET /qualified-stocks/export` | Same filters, `format=xlsx` or `csv` |
| `/institute/users`, `/institute/users/bulk`, `/institute/users/template` | Create, edit, activate, reset, upload |
| `/institute/mapping`, `/bulk`, `/history`, `/unassigned` | |
| `/facilitator/students`, `/login-activity` | Scoped by role |
| `/admin/access/*` | Roles, permissions, overrides, institutes, limits, audit log |

The role type chosen on the login screen only picks the right form. If it does not match the account, login is refused with the same generic message as a wrong password.

### 4.5 Changes to the 3:15 job

A new `QualifiedStocksRecorder`, called after each list is finalised and again by a catch-up check every 5 minutes until 15:45:

1. **RSI 45:** copy the frozen rows from `volbreakout_shortlist`. The existing freeze is not changed.
2. **F&O Volume Sell:** copy the locked rows from `fno_volume_sell_signals`, after the update in progress is finished.
3. **Eligible 0-5%:** run the existing qualification once at 15:15 on live prices and store it. This is new.
4. **User logic:** run each saved strategy with "Track daily at 3:15" switched on, and store the result for its owner only. Limit: 10 per user.

Each list has its own transaction, so one failure cannot lose the others. Rows whose prices are not from that day are not recorded as qualified; the run is marked FAILED. Next-morning rebuilt RSI 45 lists are stored as LATE.

### 4.6 Can past days be rebuilt?

| List | Answer |
|---|---|
| RSI 45, both | **Yes, for every day already frozen** on the server: copied as they are, "Qualified" rows only. Days never frozen can be recalculated only where hourly prices exist (locally Apr-Oct 2025, and Nov 2026 on), and the result is approximate |
| F&O Volume Sell | **Yes, for every day already locked.** No other days: past intraday cumulative volume was not kept |
| Eligible 0-5% | Only days someone opened, and those hold **closing** values, not 3:15 values. Recommended: do not copy |
| User logic | No. Starts on deployment day |

All source tables are empty on the local database, so the number of days recoverable must be counted on the live server. **You** would run a read-only count script and send me the output. Recommended: copy stored records only (marked BACKFILL) and do not fill gaps with estimates.

---

## 5. Qualified Stocks screen

```
 Qualified Stocks                                              [ Download v ]
 [Today] [Yesterday] [Single date] [Range] [Last 7 days] [This month] [All]
 From [07-Dec-2026]  To [09-Dec-2026]   List [All v]   Search [__________]
 ---------------------------------------------------------------------------
 TOTAL 15     09-Dec: 6  |  08-Dec: 5  |  07-Dec: 4
 ---------------------------------------------------------------------------
 v 09-Dec-2026 (Wed): 6 stocks
   Date         Time      Symbol   Stock Name   Price   Chg %   Volume  Signal
   09-Dec-2026  03:15 PM  ABC      ABC Ltd      512.40  +1.82   1.2 M   ...
 v 08-Dec-2026 (Tue): 5 stocks
 v 07-Dec-2026 (Mon): 4 stocks
                                                     < 1 2 3 >  50 per page
```

- Opens on the latest trading day. Every column stays on one line with sideways scroll, as you prefer.
- Before 3:15 PM today shows "Scan pending at 3:15 PM", never 0 stocks. Other states: "Market holiday", "No stocks qualified on this date", "Scan did not run on this date".
- Search and sort run on the server across the whole range, not only the visible page. Sorting by another column keeps the date groups.
- Admin sees extra columns and filters: Owner, Role, Institute, Source, Logic, and the indicator values.

**Download.** The server repeats the same query with the same filters, so file rows always equal the on-screen total. Excel: sheet "Qualified Stocks" (frozen header, filters, date then symbol) and sheet "Date-wise Summary" with a grand total. Both formats are streamed in batches, with no row limit and no silent cut-off; if a download fails midway the screen says so. File name `qualified_stocks_07-Dec-2026_to_09-Dec-2026.xlsx`; a single date uses that date only. A pending-scan note appears on the Summary sheet, and for CSV on the screen only, so the CSV stays clean data. Text that could run as an Excel formula is neutralised. Every download is written to the audit log.

---

## 6. Other screens

- **Login:** four cards: Admin, Retail, Training Institute, Distributor (greyed, "Coming Soon"). Institute, facilitators and students all use Training Institute. Login by email or username. The SEBI tick box stays.
- **Institute:** Facilitators, Students (add, edit, activate, reset, bulk upload with a row-by-row error file) and Mapping (search, filters, bulk assign, unassigned list, history). A temporary password is shown **once**, to the person who created it, and must be changed at first login.
- **Admin Permissions:** Roles, then Menus, then Functions with tick boxes, and a user override tab showing "from role", "allowed" or "denied".

---

## 7. Existing records without an owner

| Records | Proposal |
|---|---|
| `strategies` with no owner, or created by the system | Super Admin (user 1); Admin-only |
| `strategies.is_public = 1`, marketplace listings | Set to private. You asked for owner-only, so the marketplace is switched off for non-admins |
| `scanner_strategies` | Already have an owner |
| Users with no institute | TradeRakshak (institute 1) |
| Facilitators and students | Start unassigned; the institute maps them |
| Uploaded stocks, shortlists, F&O signals | Stay with Admin as system data |

Nothing is deleted.

---

## 8. Delivery in phases

Each phase can be deployed alone and is tested before the next.

| Phase | Content | Visible change |
|---|---|---|
| **0. Lockdown (urgent)** | Fix U1-U9 and the High rows in 2.4. Encrypt broker secrets (existing ones are converted in place). Stop creating demo accounts unless a development setting is on. Refuse to start on the default secret. Clean plaintext passwords from the audit table | None for Admin. Non-admins lose screens they should not have |
| **1. Roles and permissions** | Tables, role mapping, permission check on all endpoints, menu from the server, Permissions screen | Sidebar depends on role |
| **2. Login, activity, audit** | Role cards, username, forced change, login activity, audit log | New login screen |
| **3. Qualified Stocks** | Tables, recorder, copy of stored history, screen, Excel/CSV | New menu item |
| **4. Institute** | Facilitators, students, mapping, limits, bulk upload | New menus |
| **5. Logic separation** | Owner-only logic, result-only responses, neutral names, My Logic, strategy tracking | Rules hidden from non-admins |

If the 3:15 history matters most, the recorder from Phase 3 can ship with Phase 0, because **each day before it is live is a day of Eligible 0-5% history lost**. I recommend this.

**Live server safety.** I do not touch the server. You deploy with the existing scripts, which already take a backup when a migration is pending. Every migration only adds tables and columns. A permission switch starts in "log only" mode: it records what *would* be refused for a day or two before it starts refusing (Phase 0 fixes refuse at once). The many uncommitted changes in the working folder must be committed before any phase is deployed.

---

## 9. Test plan

- All tests in your Step 4, automated, including 4/5/6 = 15 rows on screen and in both files, 9 rows before 3:15, re-run without duplicates, and UTC server time.
- **Every endpoint against every role**, generated from the live endpoint list, so a new endpoint cannot be missed.
- Two users and two institutes trying each other's IDs on every by-ID endpoint: expect 403.
- A scan of every non-admin response and file for forbidden field names.
- Migration tested on a copy of the local database, with existing logins still working.
- The full existing test suite and a production build.

---

## 10. Decisions needed

Reply "approve with defaults", or change any line.

| # | Question | Recommended default |
|---|---|---|
| 1 | Which lists count as Qualified Stocks? | All four: RSI 45 Stochastic, RSI 45 Volume, Eligible 0-5%, F&O Volume Sell |
| 2 | A stock in two lists on one day: one row or two? | One row per list, with a List filter. Counts are of rows |
| 3 | RSI 45: store the final 5, or everything that qualified? | The final 5, as on the screen. The total that qualified is kept for Admin |
| 4 | What may non-admins see? | Price, change %, volume, sector, signal. RSI, stochastic, base price, ratios, RS and score are Admin only |
| 5 | List names for non-admins? | Swing List 1, Swing List 2, Swing List 3, F&O List. You can rename them |
| 6 | Is the F&O list visible to Retail? | Off until you allow it |
| 7 | Retail real-money trading? | Off; paper only. You can allow individual users |
| 8 | Keep open self-registration? | Yes, as Retail only, once Phase 0 is live. Phase 0 adds an on/off switch, starting at off |
| 9 | Demo accounts on the live server? | Deactivate all, after you confirm your own admin login works |
| 10 | Staff roles (compliance, analyst, sales, support)? | Profile only until you grant more |
| 11 | Order of work? | Phase 0 with the 3:15 recorder first, then 1 to 5 |

**Business point, not a technical one:** showing daily stock lists to paying users may need SEBI registration. Please check this before opening Qualified Stocks to Retail.
