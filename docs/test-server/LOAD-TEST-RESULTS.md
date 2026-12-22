# Load test: how many people can use the 2 GB / 2 vCPU server at once? (22 Dec 2026)

**Answer: 2,500 people at the same moment, all with live prices. 3,000 also works, but 300 of them get pages
without live prices.** 10,000 needs a bigger server (see the end).

## How it was measured

Not on your server: I have no access to it, and the live site was not touched. The build from branch
`feature/menu-sr-outlook` ran on this PC exactly as `start-server.sh` sizes a ~2 GB server:

- 742 MB heap, Serial GC, 6 database connections, 25 web threads, 3,000 open connections
- **pinned to 2 CPU cores**, on your existing local data (no demo data)

One simulated person = one open live-price stream (as every signed-in browser holds) + a **Home page view
every 30 s on average**. A view sends the 11 requests Home sends, all at once, as a browser does: summary,
demo account, open positions, events, notification count, Health Score (current and week), index list,
Nifty 50 levels, sector outlook and market breadth. Page time = the slowest of the 11. Each level ran for
60 s. A level passes with at most 1% failed requests, page p95 at most 3 s, and every stream open.

## Results

| People at once | Streams with live prices | Failed requests | Page p50 | Page p95 | Requests / s | Result |
|---:|---:|---:|---:|---:|---:|---|
| 500 | 500 | 0% | 13 ms | 258 ms | 153 | pass |
| 1,000 | 1,000 | 0% | 13 ms | 109 ms | 339 | pass |
| 1,500 | 1,500 | 0% | 14 ms | 62 ms | 513 | pass |
| 2,000 | 2,000 | 0% | 16 ms | 273 ms | 711 | pass |
| **2,500** | 2,500 | **0%** | 19-38 ms | 96 ms - 2.6 s | 772 | **pass** (two runs) |
| 3,000 | **2,700** (300 refused, by design) | **0%** | 30 ms | 969 ms | 1,066 | pages fine; 300 without live prices |

App memory at 3,000: about 1 GB in total (heap plus everything else). With PostgreSQL at ~400 MB and the
system at ~300 MB, that is close to the 2 GB limit, which is why the guide adds 2 GB of swap.

## Two problems the test found, both fixed in this build

1. **Home was slow from the first person.** The market breadth blocks, which moved onto Home, were
   recomputed on every view: 2.7 s each and only 2 a second across the whole server. At 100 people,
   Home took 7-15 s. Now one computation is shared for 60 seconds by everyone on the same data cut-off
   (`MarketIntelService`): **2 → 1,819 a second, p95 14 ms**.
2. **At 3,000 people the server refused 99.9% of everyone's requests.** The 3,000 live streams took all
   3,000 connections, leaving none for pages. Live streams are now capped at 90% of the connections
   (2,700 on this server). Over the cap, the stream is refused ("busy, try in a minute") while pages keep
   working. The browser retries 3 s → 6 s → … up to 1 minute (`LivePriceController`,
   `live-price.service.ts`).

The test client was also corrected. Run directly against the app, its own idle connections counted
against the 3,000 and made 2,500 look like a failure (2.5% refused). Through nginx, as on the real
server, the app sees only requests in progress, so the runs above use `LOAD_API_SOCKETS=256` to
model that.

## What this did not cover

- **Sign-ins.** A sign-in costs about 0.25 s of CPU (bcrypt 12), so 2 vCPU manage about 6-8 a second.
  3,000 people signing in within the same minutes (market open) queue for **about 7 minutes**. Once signed
  in they stay signed in.
- **Live market ticks.** No broker feed here, so prices were not flowing. During market hours each
  stream gets one batch a second; expect some more CPU.
- **Heavy screens**: scans, backtests, uploads, the Eligible list refresh (about 0.5 s each and up to
  384 MB of Node.js for backtests). Many at once will slow everyone; they are not part of a Home view.
- **Real network, nginx and TLS**, and a CPU like the server's. This PC's cores are faster than a cloud
  vCPU, so treat the numbers as the best case. **Repeat the test on the test server** (below) before
  relying on them.

## Repeat it on the test server

From **another machine** (not the server itself), with Node.js 20, at a quiet time. Use a **test account**
you created on the test server, never the Super Admin. Give it the Market Health permission so Home's
requests are included.

```bash
ulimit -n 65535
export LOAD_EMAIL=loadtest@your-domain LOAD_PASSWORD='<its password>'
node tools/loadtest/load.mjs https://<test-server> users 500,1000,1500,2000,2500,3000 60 30
node tools/loadtest/load.mjs https://<test-server> login 60 20      # sign-ins per second
```

The script refuses to run against anything but this PC unless `LOAD_EMAIL` and `LOAD_PASSWORD` are set.
It prints one line per level and "Highest level that passed". For `https` addresses, put nginx's address in
the command and, if the certificate is your own, run with `NODE_TLS_REJECT_UNAUTHORIZED=0` on the test
machine only. nginx limits each address to 30 requests a second, so run from several machines or raise
`limit_req` on the **test** server for the test.

## 10,000 people at once

Not possible on 2 GB / 2 vCPU: memory runs out at about 3,000 streams and sign-ins would queue for over 20
minutes. As measured on 18 Dec (`CAPACITY-10000-USERS.md`):

| People at once | Server |
|---:|---|
| up to ~2,500 | 2 vCPU, 2 GB (this test) |
| up to ~4,000 | 2-4 vCPU, 8 GB |
| **10,000** | **4 vCPU, 16 GB** (for example AWS m6i.xlarge), or 4 vCPU / 8 GB for the app plus a separate database |
