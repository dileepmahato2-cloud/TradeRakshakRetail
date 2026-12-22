# Test server for this build (2 GB RAM, 2 vCPU, 60 GB SSD)

This sets up a **separate test server**, loaded with a copy of your existing local data, to try the
build on branch `feature/menu-sr-outlook` before anything goes near the live site. It never touches
the live server or its database. Every command runs on the new test machine, or on your PC where that
is said.

Sizes that matter on this box:

| | Measured / needed |
|---|---|
| Your local database | 2.4 GB on disk, a **110 MB** compressed dump |
| 5 years of NSE files from the backfill | about 3-5 GB more |
| Free disk after that | about 50 GB of the 60 GB |
| App memory | 742 MB heap (set by `start-server.sh` for ~2 GB of RAM) |
| PostgreSQL memory | about 400 MB with the settings in step 3 |
| Swap | **add 2 GB** (step 2): 2 GB of RAM with no swap leaves no room for a backup or a backfill |

---

## 1. Make the machine

- Ubuntu 24.04 LTS, 2 vCPU, 2 GB, 60 GB SSD (for example AWS Lightsail or EC2 t3.small).
- Firewall: allow **22, 80 and 443 from your own internet address only**. The copy of your data includes
  people's names, e-mail addresses and mobile numbers, and demo logins whose passwords are printed in the
  source code (step 7), so do not open the test server to everyone.

## 2. Swap, packages and the service user

```bash
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
echo 'vm.swappiness=10' | sudo tee /etc/sysctl.d/99-traderakshak.conf && sudo sysctl --system

sudo apt update
sudo apt install -y openjdk-17-jre-headless postgresql postgresql-contrib nginx unzip curl
curl -fsSL https://deb.nodesource.com/setup_20.x | sudo -E bash - && sudo apt install -y nodejs   # Strategy Builder

sudo useradd --system --home /opt/traderakshak --shell /usr/sbin/nologin traderakshak
sudo mkdir -p /opt/traderakshak /var/lib/traderakshak /var/backups/traderakshak
sudo chown -R traderakshak: /opt/traderakshak /var/lib/traderakshak /var/backups/traderakshak
```

## 3. PostgreSQL sized for 2 GB

```bash
PGV=$(ls /etc/postgresql) ; sudo tee /etc/postgresql/$PGV/main/conf.d/traderakshak.conf <<'EOF'
shared_buffers = 256MB
effective_cache_size = 768MB
work_mem = 4MB
maintenance_work_mem = 64MB
max_connections = 30
wal_buffers = 8MB
random_page_cost = 1.1
EOF
sudo systemctl restart postgresql
```

Create the database and its login. Pick the password yourself; it goes only into `/etc/traderakshak.env`.

```bash
sudo -u postgres createuser --pwprompt traderakshak
sudo -u postgres createdb -O traderakshak traderakshak
```

## 4. Copy your existing data (on your PC)

Make a fresh dump of your local database with the script you already have:

```powershell
.\BACKUP-DATABASE.bat
```

Copy the newest `.dump` file and the release folder (step 5) to the server, for example:

```powershell
scp "E:\Stock Market\backups\<newest>.dump" ubuntu@<test-server>:/tmp/traderakshak.dump
```

On the server, load it:

```bash
sudo -u postgres pg_restore --no-owner --role=traderakshak -d traderakshak -j 2 /tmp/traderakshak.dump
sudo -u postgres psql -d traderakshak -c "ANALYZE"
rm /tmp/traderakshak.dump
```

The dump is at migration V146 or V150, depending on when you take it. The app applies whatever is missing
(V145_1, V147-V150) when it starts.

## 5. The build

The release to test is built from branch `feature/menu-sr-outlook`; the 22 Dec release zip does
**not** contain this work. Copy the folder to `/opt/traderakshak/`:

```bash
sudo cp -r TradeRakshak-11.5-<date>/* /opt/traderakshak/ && sudo chown -R traderakshak: /opt/traderakshak
sudo cp /opt/traderakshak/deploy/traderakshak.env.example /etc/traderakshak.env && sudo chmod 600 /etc/traderakshak.env
sudo nano /etc/traderakshak.env
```

In `/etc/traderakshak.env` set:

```
SPRING_PROFILE=prod
DATABASE_URL=jdbc:postgresql://localhost:5432/traderakshak
POSTGRES_USER=traderakshak
POSTGRES_PASSWORD=<the password from step 3>
SERVER_SSL_ENABLED=false
JWT_SECRET=
CREDENTIAL_KEY=
SEED_DEMO_USERS=false
```

Leave `JWT_SECRET` and `CREDENTIAL_KEY` **empty** and **never copy `data/keys` from your PC**. The test
server then makes its own keys, so the broker login in your data (1 login, every secret in it is
encrypted, checked on 22 Dec) **cannot be decrypted there**. The test server cannot place orders or pull
prices with your real broker account. It shows "saved with a different key" instead, which is what you want.

## 6. Start it

```bash
sudo cp /opt/traderakshak/deploy/traderakshak.service /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now traderakshak
sudo cp /opt/traderakshak/deploy/nginx-traderakshak.conf /etc/nginx/sites-available/traderakshak
sudo ln -s /etc/nginx/sites-available/traderakshak /etc/nginx/sites-enabled/
sudo nano /etc/nginx/sites-available/traderakshak     # server_name; certificate lines, or use plain http for a test box
sudo nginx -t && sudo systemctl reload nginx
```

For the load test, also put these two lines in `/etc/nginx/nginx.conf` (explained in `CAPACITY-10000-USERS.md`):

```
worker_rlimit_nofile 65535;          # top level
events { worker_connections 8192; }  # replace the existing value
```

The service runs a backup first (it sees pending migrations), then starts. Watch it:

```bash
sudo journalctl -u traderakshak -f
```

## 7. Checks after start

| Check | Expect |
|---|---|
| `curl -s http://127.0.0.1:8080/api/actuator/health` | `{"status":"UP"}` |
| `sudo -u postgres psql -d traderakshak -Atc "select version from flyway_schema_history where success order by installed_rank desc limit 1"` | `150` |
| Log line `Memory :` | `742 MB heap (sized by start-server.sh)` |
| Sign in, open Home | Market Health Checkup at the top; Nifty 50 picked under Support and resistance |
| Sector Strength, Eligible Stock (two tabs), Data Warehouse → Market Data Upload & Backfill | open, each shows its "needs data" message until step 8 is done |

**Demo logins.** Your data has 17 logins whose passwords are printed in the source code (the app warns
about them at start). On the test server, change their passwords, or start once with
`DEACTIVATE_DEMO_ACCOUNTS=true` in `/etc/traderakshak.env` and remove it again. Before that, make your own
Super Admin password.

---

## 8. Data: what your copy has and what is missing

Measured in your local database on 22 Dec 2026:

| Data | In your copy | Needed for | How to fetch it |
|---|---|---|---|
| Daily stock prices | 1 Apr 2025 → 4 Dec 2026 and 21 Dec, about 2,900 stocks a day | everything | **Missing 7-18 Dec (10 trading days).** Data Warehouse → fetch Daily Bhavcopy from NSE for 05-12-2026 to 20-12-2026 |
| Hourly prices | 1 Apr 2025 → 8 Dec 2026 | RSI 45 hourly sections | Data Warehouse → Dhan backfill (needs a working broker token on that server) |
| Index closes (all NSE indices) | 30 Nov → 22 Dec 2026, **17 days**, 169 indices | Support and resistance (60+ days), Health Score (~300 days) | Market Data Upload & Backfill → Backfill, tick *Index closes*, From = 5 years back |
| NSE delivery file | **none** | Sector Strength, Stock Outlook, Stock Picks, Health Score breadth and gold | same page, tick *Delivery file*; or upload `sec_bhavdata_full` files by hand |
| Participant open interest (FII) | **none** | Health Score | same page, tick *Participant OI* |
| F&O bhavcopy | **none** | Health Score (Nifty skew) | same page, tick *F&O bhavcopy* |
| FII/DII cash | 1 day (21 Dec) | Market breadth block | Data Warehouse → FII/DII fetch |
| Nifty 500 member list | 500 stocks | breadth, Health Score | present |
| **NSE industry classification** | **none** | Sector Strength, Stock Outlook ranks, Stock Picks | **Only you can get this.** NSE does not offer it as a download the app may fetch. Save the industry list for Nifty Total Market / all listed stocks from the NSE website as CSV (Symbol and Industry columns), then upload it in Market Data Upload & Backfill → *NSE industry classification* |
| AMFI market-cap list | present (2 lists, 10,854 rows) | Market cap columns | present |

Order to fill it in:

1. Daily prices for 7-18 Dec (Data Warehouse).
2. Backfill, 5 years, all four boxes ticked. NSE is asked once every 1.2 s, so 5 years is about
   5,000 files, **roughly 2 hours**. It can be stopped and resumed, and *Retry failed* repeats only what
   failed. If NSE answers "refused" (HTTP 403) the run says so. It is never worked around. Try again
   later, or upload the files by hand.
3. Upload the industry classification file.
4. Press **Recalculate now**.

Then Home shows the Health Score and levels, and Sector Strength, Stock Outlook and Stock Picks fill in.
The test server's own daily job keeps it current after the close (20:50-23:30 IST).

---

## 9. Load test

See `LOAD-TEST-RESULTS.md` beside this file for what was measured and how to repeat it on the test
server.
