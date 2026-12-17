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
| Node.js | 20 | **only** if you switch on the new Strategy Builder (`feature.strategy_builder_v2`); its backtests run in Node. Set `sb.engine.node_path` if `node` is not on the PATH. |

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
3. Copy the new `traderakshak.jar`, `start-server.sh`, `stop.sh` and `PREDEPLOY-BACKUP.sh` into `/opt/traderakshak`.
4. Copy `DATA_DIR/keys` from the old install if it lived somewhere else. Without the same keys,
   stored broker logins cannot be read and everyone signs in again.
5. `sudo systemctl restart traderakshak` (or `./stop.sh` then `./start-server.sh`).
6. Watch the start: `journalctl -u traderakshak -f`. Expect
   `Successfully applied N migrations ... now at version v110`.

Migrations this release may apply (V81 to V110, whichever the server lacks):
access control and roles (V81-V88), the 30-day data lag (V89-V90), sector snapshot (V91),
accounts, ceiling and MFA (V92), generic broker (V93), Strategy Builder v2 (V94, undo script in
`db/rollback/postgresql/V94__strategy_builder_v2_down.sql`), support desk and notifications (V95),
white label and learning (V96), distributor network and income (V97-V98), paper trading (V99),
Market Intelligence menu (V100), Admins grant access (V101), and two tables no earlier migration
created: `student_fee_payments` (V95.1, runs before V96) and `dhan_symbol_overrides` (V102),
the Home menu (V103), trading kill switch (V104), notification preferences and email queue (V105),
market-data backups (V106), white-label switch and staff institute lists (V107) and support
known problems (V108), and the daily store of traded far-month stock options (V109) and Telegram alerts (V110). V104-V110 only add
tables, columns and permissions; no existing row is changed except that V107 switches white label on for the platform
and for institutes that already have a brand, and V109 renames the "F&O Volume Sell" menu to "F&O Volume".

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

## 7. Checks after start

| Check | Expect |
|---|---|
| `curl -s http://127.0.0.1:8080/api/actuator/health` | `{"status":"UP"}` |
| `psql ... -c "select max(version::int) from flyway_schema_history where success"` | `110` |
| Open `https://your-domain.in/verify/000000000000000000000000` without signing in | the certificate check page ("No certificate has this code") |
| `./PREDEPLOY-BACKUP.sh --verify` | all migrations applied, none failed |
| Open `https://your-domain.in`, sign in as super admin | dashboard loads |
| Log (`logs/`) | no `ERROR` at start; no "published password" warning (demo logins off) |

## 8. Settings to make in the app after the first start

- **Data lag:** Super Admin › Data Lag. Institute lag is 30 days (values below 30 are refused).
- **Access control:** Permissions screen. It starts in *watching* mode (refusals are recorded,
  not enforced). Switch to refusing once the refusal list looks right.
- **White label:** set `white_label.platform_domain` before issuing institute sub-domains.
- **Strategy Builder v2** (`feature.strategy_builder_v2`) stays off unless Node 20 is installed.
- **Trading:** real orders stay off (`real_trading.create` is admin-only; live trading flag off).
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
