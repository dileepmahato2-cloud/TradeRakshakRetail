# Deploying TradeRakshak v11.5 (revamp) to a server

The release is one file, `traderakshak.jar`: the Spring Boot back end with the Angular app inside.
Database changes run by themselves at start (Flyway), after an automatic backup.

## 1. What the server needs

| Need | Version | Why |
|---|---|---|
| Java | 17 or newer | runs the jar |
| PostgreSQL | 14 or newer (built and tested on 18) | the database |
| PostgreSQL client tools (`psql`, `pg_dump`, `pg_restore`) | same major as the server | backup before migrations |
| `unzip` (or the JDK's `jar`) | any | lets the backup script read the migration list from the jar |
| nginx | any recent | HTTPS and the live-price stream (`nginx-traderakshak.conf`) |
| Node.js | 20 | for the Strategy Builder: its backtests, optimisation and paper trading run in Node. Without it those screens say "Node.js was not found". On Amazon Linux 2023: `sudo dnf install -y nodejs20`, then set `sb.engine.node_path` to `/usr/bin/node-20`. |

Memory: 2 GB is the practical minimum (PostgreSQL on the same box). `start-server.sh` sizes the
heap, connection pool and threads to the RAM it finds; never start with a bare `java -jar`.

## 2. Folder layout

```
/opt/traderakshak/                  owned by user traderakshak
    traderakshak.jar
    start-server.sh  stop.sh  PREDEPLOY-BACKUP.sh
    logs/                           created at start
/etc/traderakshak.env               settings, root-owned, chmod 600
/var/lib/traderakshak/              DATA_DIR, keys, uploads, exports (back up data/keys!)
/var/backups/traderakshak/          pre-migration dumps (PREDEPLOY_BACKUP_DIR)
```

```bash
sudo useradd --system --home /opt/traderakshak --shell /usr/sbin/nologin traderakshak
sudo mkdir -p /opt/traderakshak /var/lib/traderakshak /var/backups/traderakshak
sudo chown -R traderakshak: /opt/traderakshak /var/lib/traderakshak /var/backups/traderakshak
```

## 3. Settings

```bash
sudo cp deploy/traderakshak.env.example /etc/traderakshak.env
sudo chmod 600 /etc/traderakshak.env && sudo nano /etc/traderakshak.env
```

Required: `DATABASE_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, and the HTTPS choice
(`SERVER_SSL_ENABLED=false` behind nginx). `start-server.sh` stops with a clear message when one
is missing.

## 4. Upgrading the existing server (database already in use)

1. **Back up first, by hand, even though start does it too:**
   `sudo -u traderakshak bash -c 'set -a; . /etc/traderakshak.env; cd /opt/traderakshak; ./PREDEPLOY-BACKUP.sh'`
   It lists the migrations this jar will apply.
2. Keep the old jar: `cp traderakshak.jar traderakshak.jar.previous`.
3. Copy the new `traderakshak.jar`, `start-server.sh`, `stop.sh`, `restart-server.sh` and `PREDEPLOY-BACKUP.sh` into `/opt/traderakshak`.
4. Copy `DATA_DIR/keys` from the old install if it lived somewhere else. Without the same keys,
   stored broker logins cannot be read and everyone signs in again.
5. `sudo systemctl restart traderakshak`. Without the service: `bash restart-server.sh`, never a bare
   `java -jar traderakshak.jar` (that gets about 512 MB on a 2 GB server and none of the sizing; it ran out of
   memory before). restart-server.sh keeps the running app's folder and settings, refuses before stopping
   anything if a needed setting is missing, backs up before migrations, starts it detached so closing the
   terminal does not stop it, and checks the memory setting took (`ps -ef | grep traderakshak` shows `-Xmx`).
6. Watch the start: `journalctl -u traderakshak -f`. Expect
   `Successfully applied N migrations ... now at version v120`.

Migrations this release may apply (V81 to V124, whichever the server lacks):
access control and roles (V81-V88), the 30-day data lag (V89-V90), sector snapshot (V91),
accounts, ceiling and MFA (V92), generic broker (V93), Strategy Builder v2 (V94, undo script in
`db/rollback/postgresql/V94__strategy_builder_v2_down.sql`), support desk and notifications (V95),
white label and learning (V96), distributor network and income (V97-V98), paper trading (V99),
Market Intelligence menu (V100), Admins grant access (V101), and two tables no earlier migration
created: `student_fee_payments` (V95.1, runs before V96) and `dhan_symbol_overrides` (V102),
the Home menu (V103), trading kill switch (V104), notification preferences and email queue (V105),
market-data backups (V106), white-label switch and staff institute lists (V107) and support
known problems (V108), and the daily store of traded far-month stock options (V109), Telegram alerts (V110) and the Data Warehouse backup schedule (V111, all three schedules off) and the removal of the old Strategy Builder (V112: deletes its switch and the Strategy Tester menu entry, no data), the Qualified Stocks upload, strategies and per-institute Telegram channels (V113, live Telegram sending off; undo script in `db/rollback/postgresql/V113__qualified_stocks_workbench_down.sql`) and a demo flag on Telegram posts (V114: marks every earlier Telegram post as demo, because none of them was really sent) and two counts on Qualified Stocks runs (V115: stocks skipped for missing data, and stocks with no earlier value for "crosses"; earlier runs show 0), the Chart menu with its watchlist and permissions (V116; undo script in `db/rollback/postgresql/V116__chart_down.sql`) and Telegram posting once in demo and once for real (V117: a demo copy no longer blocks the real post) and saved Chart layouts and drawings (V118: two new tables; undo script in `db/rollback/postgresql/V118__chart_layouts_drawings_down.sql`), saved builder indicators (V119: one new table; undo script in `db/rollback/postgresql/V119__chart_custom_indicator_down.sql`) and Chart marker rules and their Telegram alerts (V120: three new tables and a trigger that removes a deleted rule's alerts; undo script in `db/rollback/postgresql/V120__chart_markers_alerts_down.sql`) and real trading for company logins only (V121: removes Real orders, Broker connection and Auto Buy & Sell from Retail, Training Institute, Facilitator, Student and Distributor roles, logins and institute limits, and turns off their real-trading switch; they keep paper trading) and real trading for Employees (V122: gives the Employee role the Trading page, Real orders and Broker connection; Auto Buy & Sell stays with Admins; undo script in `db/rollback/postgresql/V122__employee_real_trading_down.sql`). V104-V120 only add
tables, columns and permissions; no existing row is changed except that V107 switches white label on for the platform
and for institutes that already have a brand, and V109 renames the "F&O Volume Sell" menu to "F&O Volume". V121 deletes grants as described above; saved broker details are kept.

### If a start stopped at V96 with `relation "student_fee_payments" does not exist`

Releases built before the V95.1 fix stop there. Nothing was half-applied:
PostgreSQL rolls the failed migration back. Check, then deploy this release as above:

```bash
sudo -u postgres psql -d traderakshak -c "SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 3;"
```
The top row should be `95 | t`. If a row shows `f` (false), remove only that row before starting:
`DELETE FROM flyway_schema_history WHERE success = false;` (after the backup in step 1).

A populated database with **no** `flyway_schema_history` table stops at start on purpose
(`baseline-on-migrate` is off in prod). Follow `DATABASE-RECOVERY.md` for the first baseline.

## 5. First install (empty database)

```bash
sudo -u postgres createuser -P traderakshak_app
sudo -u postgres createdb -O traderakshak_app traderakshak
```
Start the service; Flyway builds every table. The super admin's first password is
`FIRST_ADMIN_PASSWORD`, or a random one written to `DATA_DIR/FIRST-LOGIN.txt`.

## 6. Service and nginx

```bash
sudo cp deploy/traderakshak.service /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now traderakshak

sudo cp deploy/nginx-traderakshak.conf /etc/nginx/sites-available/traderakshak
sudo ln -s /etc/nginx/sites-available/traderakshak /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
```
Edit `server_name` and the certificate paths first. The live-price stream needs the
`proxy_buffering off` block in that file; without it prices stop updating.

The file also limits requests per client address (sign-in 120 a minute, the API 30 a second, with bursts;
over the limit the answer is 429) and keeps the live-price stream out of the access log, because its
sign-in token is in the address. Then close port 8080 to the internet (AWS security group: only 80 and
443 open to everyone, 22 to your own address), so nobody can go around nginx.

The app sends a Content-Security-Policy on every response. If a page shows a blank area and the browser
console says "Refused to load ... Content Security Policy", set `CONTENT_SECURITY_POLICY` in
`/etc/traderakshak.env` (the default is in `AppProperties.Security.DEFAULT_CSP`); do not add a second one in nginx.

## 7. Checks after start

| Check | Expect |
|---|---|
| `curl -s http://127.0.0.1:8080/api/actuator/health` | `{"status":"UP"}` |
| `psql ... -At -c "select version from flyway_schema_history where success order by installed_rank desc limit 1"` | `120` (`max(version::int)` fails: one version is `53.1`) |
| Open `https://your-domain.in/verify/000000000000000000000000` without signing in | the certificate check page ("No certificate has this code") |
| `./PREDEPLOY-BACKUP.sh --verify` | all migrations applied, none failed |
| Open `https://your-domain.in`, sign in as super admin | dashboard loads |
| Log (`logs/`) | no `ERROR` at start; no "published password" warning (demo logins off) |

### Reading the log after an upgrade (seen on the server on 2026-12-17)

- `[Security] N active login(s) still use a password printed in the source code`: the demo logins
  (including superadmin@traderakshak.local) still have their published passwords. Change the Super Admin
  password in the app first, then start once with `DEACTIVATE_DEMO_ACCOUNTS=true` in
  `/etc/traderakshak.env` (and set it back to false). Doing it the other way round can lock you out.
- `JWT_SECRET is missing`: the app uses its own key from `DATA_DIR/keys`, which works. Setting
  `JWT_SECRET` (`openssl rand -base64 48`) only matters if you run more than one server.
- `Dhan authentication is not verified` / `Daily candles stop at ...`: the Dhan token expired
  (about every 24 hours). Re-authenticate on Broker Connect; the missing days are then fetched.
- `404 GET /chunk-XXXX.js`: a browser tab left open across the upgrade asked for a file of the old
  build. Reloading the page fixes it; index.html is served no-cache.
- `Invalid character found in method name`: something tried HTTPS on the plain HTTP port. Harmless.

## 8. Settings to make in the app after the first start

- **Data lag:** Super Admin › Data Lag. Institute lag is 30 days (values below 30 are refused). Since 18 Dec 2026 a price exactly 30 days old is no longer shown either (the cut-off is one day further back), so every institute price is more than 30 days old.
- **Two-factor:** company logins that can place real orders or connect a broker (the Super Admin, Admins and Employees by default) must set up two-factor at their next sign-in; other screens stay closed until they do, whatever *Two-factor for admins and employees* says. Keep the backup codes. A lost phone: another Super Admin or Admin clears it under Accounts › Clear two-factor. If the only Super Admin loses both phone and backup codes, on the server run `sudo -u postgres psql traderakshak -c "DELETE FROM mfa_settings WHERE user_id = (SELECT id FROM users WHERE email = 'superadmin@your-domain.in');"` and sign in again to set it up anew.
- **Telegram alerts for Retail and Distributor logins** are refused since 18 Dec 2026: they would name stocks on live prices in the company's channel (SEBI circular of 8 May 2026). Institute logins still post to their institute channel on 30-day-delayed prices.
- **Access control:** Permissions screen. It starts in *watching* mode (refusals are recorded,
  not enforced). Switch to refusing once the refusal list looks right.
- **White label:** set `white_label.platform_domain` before issuing institute sub-domains.
- **Strategy Builder** is always the new one since V112 (the old scanner, canvas and Strategy Tester are removed). Install Node 20 before upgrading, or its backtests cannot run.
- **Telegram:** posts stay in the outbox (demo) until the Super Admin presses *Switch live sending on* in Telegram alerts. Before that, check the server can reach Telegram: `curl -sI https://api.telegram.org | head -1` must print an HTTP line. Each institute that wants strategy alerts needs its own bot token and chat ID in *Institute channels* on the same screen. Retail and Distributor logins get no strategy or chart alerts (see above); the platform channel carries the platform's own posts only.
- **Plan end dates:** a strategy alert is posted only while the owner's plan runs (Retail and Distributor: `users.plan_expiry`; institute logins: the institute's `subscription_expiry`, else `plan_expiry`). A login with no end date on record gets no alerts, and the screen says so. A date with no time ends at 23:59 IST.
- **Upload size:** Qualified Stocks files are capped at 1 MB and 10,000 rows. The cap is in the module itself (`QswFile.MAX_BYTES`), so raising `MAX_FILE_SIZE_MB` alone does not allow bigger files there.
- **Trading:** real orders are for company logins only (Super Admin, Admin, Employee; V121/V122), behind the live trading flag and the pre-trade gate.
- **Distributor income:** no TDS rate is seeded; enter the section, rates and threshold your tax adviser confirms.
  Payments now book income automatically when the payer signed up with a referral code.
- **Email:** set SMTP (Settings screen, or `SMTP_*` in `/etc/traderakshak.env`). Until then
  notices are in-app only; Notifications › Delivery log shows them as NOT_CONFIGURED.
- **Kill switch:** Super Admin › Kill Switch stops real orders platform-wide, per broker or per user.
- **White label:** each institute's own brand shows only after a Super Admin switches white label on
  for it (White Label screen).
- **Market-data backups** go to `BACKUP_DIR/market-data`, encrypted with the key in `KEY_DIR`.
  Back up `KEY_DIR` with them: without it no backup can be restored, here or on a new server.
  Restore and archive-and-clear need a second person's approval in the Market Data Hub.

## 9. Rolling back

Migrations are not undone by an old jar. To go back: stop the service, restore the dump the
backup step made (`pg_restore --clean --if-exists -d traderakshak <dump>`), put
`traderakshak.jar.previous` back, start. Keep `DATA_DIR/keys` as it was.

## Windows server

Same jar. Use `START.bat` / `STOP.bat` from the source folder, or run
`java -Xmx1536m '-Dspring.profiles.active=prod' -jar traderakshak.jar` (keep the quotes in PowerShell) with the variables above set
as system environment variables. Back up with `BACKUP-DATABASE.bat` before an upgrade.

## Telegram: making posts really reach the channel (after this release)

The Telegram alerts page has two states. **Demo** (the default) stores every post in the outbox only; the history shows it as "Stored (demo, not sent)". **Live** sends through the Telegram Bot API.

1. Super Admin > Administration > Telegram alerts.
2. **Chat ID** must be the channel or group, never the bot. For the link https://t.me/Investmentgurudm the chat ID is `@Investmentgurudm` (a public channel), or the -100... number of a private one. `@Investmentgurudmbot` is the bot itself: Telegram refuses a bot posting to a bot, and this release refuses to save it.
3. In Telegram, add the bot to that channel as an **administrator** allowed to post messages.
4. Save, then press **Switch live sending on** and confirm.
5. Press **Send test message**. The history row must say sent, without "demo". If it fails, the row shows Telegram's own reason (for example "chat not found": wrong chat ID or bot not added).
6. From the server, check it can reach Telegram: `curl -sI https://api.telegram.org | head -1` must print an HTTP status line. If it hangs, open outbound HTTPS (port 443) in the AWS security group / network ACL.

A list already posted in demo mode is still posted for real once live sending is on (V117). Two real posts of the same list are still refused.

## Application Insights (V123)
- **V123** adds the menu Administration > Application Insights (`/insights`), the permissions
  `insights.view`, `insights.export`, `insights_user.view` (open user details), `insights_reply.edit` and one
  per section (`insights_users`, `insights_risks`, `insights_support`, `insights_usage`, `insights_sales`
  `.view`). Admins get all of them; Institute Admins all but the sales section; Facilitators view, user
  details and four sections. Employees get none until the Super Admin grants them on the Permissions screen.
- It adds the table `insight_risk_rule` (30 editable risk rules; only the Super Admin edits them) and the
  function `insight_ts(text)`, which reads the old text date columns as India time (and gives NULL for junk).
  No existing data changes. Undo script: `db/rollback/postgresql/V123__application_insights_down.sql`.
- **Never run `tools/insights-sample.sql` on the server.** It is sample data for local testing only
  (remove it with `tools/insights-sample-cleanup.sql`).

## Two-factor off by default (V125)

- V125 sets `security.mfa.admin_mode` to `OFF`: nobody is asked for a code, required to set it up, or blocked,
  money logins included. Existing set-ups are kept and work again when it is switched on.
- To switch it on: sign in as the Super Admin, Settings › Two-factor, "Two-factor for everyone", choose Ask or
  Required, Save. Audited as `MFA_MODE_CHANGED`. Rollback: `db/rollback/postgresql/V125__two_factor_off_by_default_down.sql`.

## Registration with codes and demo booking (V124)
- **V124** adds the tables `reg_attempt`, `otp_code`, `demo_booking` and `demo_booking_draft`, the
  permissions `registrations.*` and `demo_desk.*` (Admins get all four; Employees get `demo_desk.view`,
  which shows only the demos assigned to them) and two menu items, Registrations and Enquiries and demos.
  It also lets an Outbox row have no user, for messages sent before an account exists. Undo script:
  `db/rollback/postgresql/V124__registration_otp_demo_booking_down.sql`. V124 needs V123 first.
- **Demo mode for codes: `OTP_DEMO`.** On by default: no email or SMS is sent, and every code and
  message goes to the Outbox marked DEMO and appears in a "Demo OTP" note on screen. **Before real
  users register, set `OTP_DEMO=false`** in the service environment (or `traderakshak.otp.demo: false`),
  after the SMTP and SMS (`msg91_api_key`) settings are filled in. With it off, codes are sent and never
  stored or shown; if email or SMS is not set up, registration answers "Codes cannot be sent right now".
- **The Register button** shows only when Settings > `auth.self_registration` is on (unchanged switch).
  Book a demo is always on the sign-in page.
- **Behind nginx** keep `X-Forwarded-For` set by nginx (the config here does); the per-address limits on
  the register, code and demo forms use it.
- The old one-step PAN registration (`POST /api/auth/register`) now refuses with `REG-OLD`.
- **Two-factor first:** the Super Admin and any Admin or Employee holding real trading or broker editing
  must set up two-factor before the Registrations and Enquiries and demos screens (and every other
  non-sign-in screen) open for them. This is the security-audit rule, not new here.

## Public website (/site)

- The marketing website (`website/TradeRakshak_Website.html`) is built into the same jar. Nothing extra to copy:
  after deploying this build it opens at `https://your-domain.in/site`, next to the app.
- Its Sign in, Register and Book a demo buttons open `/login`, `/register` and `/book-demo` on the same site.
- Security header: only `/site` allows the website's one inline script, by its SHA-256 hash, which the app
  works out from the shipped file at start-up. Every other page keeps `script-src 'self'`. Editing the website
  file and rebuilding updates the hash by itself; START.bat rebuilds when the file changes.
- **The bare domain shows the website (decided 18 Dec), with no nginx change:** the app itself sends a visitor
  who is not signed in from `/` to `/site`; a signed-in user opening `/` goes to their home page as before. The
  website's Sign in button opens `/login`. Local START opens `http://localhost:8080`, so it behaves the same.
- The contact and newsletter forms send nothing until a receiving service is approved and set in the
  file's `CONFIG`. If that service is on another domain, its address must also be added to `connect-src`
  (`app.security.content-security-policy`).

## This release: one screener, markets as configuration, protected logic (V131–V135)

Five migrations run on first start. All five are additive: no existing column is altered or
dropped, and every one has a rollback script in `db/rollback/postgresql/`.

| Migration | What it does |
| --- | --- |
| V131 | Regroups all 62 menu rows into ten sections. Assigns no route, permission or icon, so no role gains or loses a screen. |
| V132 | Adds five menu rows for screens that had routes but no row, and renames `Auto Buy & Sell` to `Auto Trade`. |
| V133 | Removes the `scanner` and `stock_screener` menu rows. `/scanner` redirects to `/strategy-builder`, which now opens on the screener. `scanner.view` is kept — it still guards `/api/rules/*`. |
| V134 | New `exchange` and `market_segment` tables: which markets the platform works in. Seeded as the hard-coded constants stood, so nothing behaves differently on the day it runs. |
| V135 | Adds `rule_strategy.is_protected`. A protected scan may be run by whoever holds it, and its clauses are withheld on the server from anyone who is neither its owner nor a Super Admin. |

### Before you package

The rule engine is one TypeScript source built into **three** bundles that no Maven step
regenerates: `backend/src/main/resources/strategy-builder/engine.mjs` (the server evaluator, run as
a Node process), and `strategy-builder.js` and `rule-worker.js` under
`frontend/src/assets/strategy-builder/`.

A bundle left behind is the quiet kind of wrong: a name the catalogue publishes but the evaluator
does not know evaluates to nothing, so a scan returns "no stocks matched" and reads as a quiet day.
This happened — on 20 Dec the server bundle was two Ichimoku outputs behind and nothing reported it.

`EngineBundleFreshnessTest` now fails the build rather than let that ship. If it does:

```sh
cd tools/strategy-builder
npm run build:embed
npm run build:server
cp dist-embed/script/*.js dist-embed/worker/*.js ../../frontend/src/assets/strategy-builder/
```

On Windows, `START.bat` checks this before anything starts and rebuilds it for you when Node is
present. `make-release` copies the newest jar and never builds one, so run `mvn package` first and
check the jar's timestamp.

### After the start

- `acl_menu_items` should hold **60** rows. Spot-check that each row's `route` still opens.
- Open **Strategy Builder** from the menu: it is the screener now. `/scanner` should redirect to it,
  and `/strategy-builder/strategies` should still open the saved strategies and backtests.
- **System Settings → Markets & Segments**: NSE in use, the rest listed as not in use with a reason.
  Only a Super Admin sees the switches.
- Mark a scan protected, share it, and open it as a student. Check the browser's network tab, not
  just the screen: the reply must carry no `definition`. Run Scan must still return results.

**V136** grants the Home page to Employee and Distributor, the two roles that never had it. Check
after the start: sign in as each and confirm they land on Home with their own figures, and that no
other role's landing page moved.

### On Linux

`start.sh` and `install.sh` carry the same two checks as their Windows counterparts: `start.sh`
compares the engine source against all three bundles and rebuilds them when npm is present, and
`install.sh` warns when Node.js is missing. Both skip the engine check without comment when
`tools/strategy-builder` is not present, which is the normal case on a server where only a jar was
deployed — there, the check that matters already ran at package time as `EngineBundleFreshnessTest`.

`stop.sh` and `STOP.bat` needed nothing: they stop the application by port and a shutdown trigger
file, and correctly leave PostgreSQL alone.
