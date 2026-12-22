# Can TradeRakshak serve 10,000 users? (checked 2026-12-18)

Tested on a local copy run exactly as the server runs it (production profile, the 2 GB server's sizing:
768 MB heap, 25 web threads, 6 database connections), with a throwaway database and a load script.
The real server was not touched. Numbers come from a 12-core Windows PC, so treat speeds as best case.

## What would have broken (fixed in this change)

| # | Problem | What happened in the test | Fix |
|---|---------|---------------------------|-----|
| 1 | **Login deadlock.** A login held one database connection and asked for a second to write its session row. | 4 logins at once: fine. **6 at once: the whole server hung for 30 s**, every request, every user. Six wrong passwords sent together did the same, so anyone could freeze the site. | The session row is written in the login's own transaction (security/SessionService.java). After: 25 logins at once all succeed, about 20 a second. |
| 2 | **200-connection cap.** Every signed-in browser keeps one connection open for live updates. Tomcat allowed 200. | At about 199 open browsers, **every new request was refused** (ECONNREFUSED): user number 200 locked everybody out. | max-connections is now sized per server in start-server.sh (3,000 on 2 GB, 8,000 on 4 GB, 12,000 on 8 GB, 20,000 larger); accept queue 50 to 200. After: 2,000 open browsers, other requests still answer in 1-4 ms. |
| 3 | **Every price tick to every browser.** One thread wrote each changed tick to each connected browser. | Not measurable without the broker feed, but in market hours that is hundreds of ticks a second times thousands of browsers: the queue fills and prices are silently dropped. | Prices are batched: the latest price of each stock goes to each browser once a second as one event (LivePriceBroadcaster.java and live-price.service.ts). |
| 4 | Open-file limits | Each connection is a file. The service default (1024) caps the site near 1,000 people. | `LimitNOFILE=65536` in deploy/traderakshak.service, and start-server.sh raises its own limit. |
| 5 | nginx | Stock `worker_connections` (768-1024), and each live stream uses two nginx connections, caps the site at a few hundred people. | Comment in deploy/nginx-traderakshak.conf with the two lines to put in /etc/nginx/nginx.conf. |
| 6 | Hidden tabs | The notification bell asked the server every minute even in a background tab. | It asks only while the tab is visible, and once when you come back. |

## What was measured after the fixes (2 GB sizing)

| Test | Result |
|------|--------|
| 60 logins, 20 at once | all succeeded, about 20 a second (about 1 s each while 20 wait) |
| Light requests (notification count, chart settings), 50 at once | 3,400 to 5,700 requests a second, p95 13 to 30 ms, no errors |
| 2,000 browsers holding live updates open | all connected; other requests p50 1-2 ms, p95 3-4 ms |
| Memory per open browser | about **100 KB** (long-lived heap 93 MB without, 289 MB with 2,000 open) |

## The server you need

"10,000 users" can mean registered accounts or people signed in at the same moment. Plan for the second.

| People signed in at the same time | Server (app and PostgreSQL on one machine) | Example AWS size |
|-----------------------------------|--------------------------------------------|------------------|
| up to ~1,500 | 2 vCPU, 4 GB | t3.medium |
| up to ~4,000 | 2-4 vCPU, 8 GB | t3.large / m6i.large |
| **10,000** | **4 vCPU, 16 GB** (or 4 vCPU 8 GB for the app plus a separate database such as RDS) | **m6i.xlarge** |

The present 2 GB server is now set to accept up to 3,000 connections, but its 768 MB heap carries roughly
3,000 to 4,000 open browsers before memory runs short (100 KB each on top of the app itself). With the fixes
it no longer falls over at 200, but it will not carry 10,000 at once.

Why 4 vCPU for 10,000: passwords are checked with bcrypt strength 12, about 0.25 s of CPU per login. Two
cores manage about 6-8 logins a second, so 10,000 people signing in within the same few minutes (market
open) would queue for 20 minutes or more. Four cores halve that. Once signed in, people stay signed in
through the refresh token, so this is a morning peak, not a constant load.

## Decided

- **Classroom sign-in limit raised (owner's choice, 2026-12-18).** nginx now allows 120 sign-ins a minute per
  internet address with a burst of 100 (was 30 and 30), so a class of 60 behind one school connection can sign in
  together. Password guessing from one address is faster as a result; the per-account lockout still applies.
- Still at 30 requests a second per address (burst 100) for the rest of the site. A full class on one connection
  opening heavy pages together could still meet "429 Too many requests"; watch for it before raising.

## Not tested

- The real server, its network, TLS through nginx (never touched).
- 10,000 real connections: one Windows PC opened 2,000 cleanly. 2,900 opened in the same instant overflowed
  the accept queue (about 1,300 turned away while the server kept answering others in 1 ms); real browsers
  arrive spread out.
- Live prices during market hours (no broker feed here), so the batching is checked by build and tests, not
  under real ticks. Browsers that still have the old page open receive no prices until they reload.
- Heavy screens under load (backtests, scans, uploads), each of which can start a Node.js process of up to
  384 MB. Scans in the new Scanner have no limit on how many run at once yet; that was passed to the
  condition-markers session to add.
- A load test on the server itself: after you deploy, run the script below from another machine at a quiet
  time.

## How to repeat the test

The script is `tools/loadtest/load.mjs` (Node.js, no extra libraries). It was run as:

```
node load.mjs http://127.0.0.1:8092 login 60 20      # 60 logins, 20 at once
node load.mjs http://127.0.0.1:8092 api 15 50 /notification-center/unread-count
node load.mjs http://127.0.0.1:8092 sse 2000 10      # hold 2,000 live-update streams open
```

It signs in as one account, so on a real server use a test account and never the Super Admin password
from the source code.
