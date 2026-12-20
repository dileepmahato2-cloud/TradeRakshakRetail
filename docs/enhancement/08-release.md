# Phase 8 — Release notes, rollback, and what "production level" still needs

## What is in this release

**Design system.** Dark and light tokens moved to the new palette, with two deliberate deviations
that are documented at the point of change because the prototype's values fail WCAG 2.2 AA:
`--primary` stays `#2563eb` (white on the prototype's `#4ba8ff` is 2.3:1) and light `--text-muted`
is `#5c6e89` (the prototype's `#61748f` measured 4.48:1). `--border-strong` rose to `#51698f`,
fixing a 1.76:1 control boundary that was already failing before this work.

**Navigation.** 62 menu rows regrouped into ten sections (V131). Five screens that had routes but
no menu row were added (V132), and `Auto Buy & Sell` became `Auto Trade`. The sidebar gained a
search box, a Recently visited group and a collapse rail.

**Market Health Checkup.** Renamed from Market Breadth Trend Dashboard. A band ladder under the
score, a freshness chip, a note when the measures disagree, sortable sector columns and a heatmap.
The five regime action sentences were reworded at source to describe breadth rather than instruct a
trade.

**One screener.** `/strategy-builder` now opens on the screener; `/scanner` redirects to it and its
two menu rows are gone (V133). The Strategy Builder's own screens keep their addresses and are
reached from a link on the merged page.

**Markets as configuration (V134).** Which exchanges and segments the platform works in moved from
two hard-coded Java constants into two tables a Super Admin can change, seeded exactly as the
constants stood.

**The last two role dashboards (V136).** Employee and Distributor had never been granted the Home
page, so they landed on whatever was first in their menu. Both now land on the same adaptive Home
every other role uses.

**Protected logic (V135).** A scan can be marked as carrying the platform's own logic: whoever holds
it may run it and read every result, and the clauses are withheld on the server from anyone who is
neither its owner nor a Super Admin. Cloning such a scan is refused.

## Build result

`mvn clean package` on 2026-12-21: **1192 tests, 0 failures, 0 errors, BUILD SUCCESS** in 47s.
Frontend `ng build --configuration production`: clean, initial bundle 481.29 kB against a 512 kB
budget. Rule-engine suite: 161 passed.

## Deploying it

The existing `deploy/DEPLOY.md` procedure is unchanged. Three things are specific to this release.

**1. Five migrations run on first start: V131, V132, V133, V134, V135.** `START.bat` and
`PREDEPLOY-BACKUP.sh --if-pending` both dump the database before Flyway touches it when a migration
file is newer than the newest dump; five new files will trigger that. **Confirm the dump exists
before letting it proceed** — do not take the script's word for it.

**2. Rebuild the rule engine bundles, or let the build refuse.** The engine is one TypeScript source
built into three artefacts that no Maven step regenerates. `EngineBundleFreshnessTest` now fails the
build if any of them is behind the catalogue, so a stale bundle cannot be packaged silently. If it
fails:

```
cd tools/strategy-builder
npm run build:embed
npm run build:server
cp dist-embed/script/*.js dist-embed/worker/*.js ../../frontend/src/assets/strategy-builder/
```

**3. Package before you release.** `make-release` copies the newest jar from `backend/target`; it
does not build one. Run `mvn package` first and check the jar's timestamp.

## Rolling back

Each migration has a rollback script in `backend/src/main/resources/db/rollback/postgresql/`. Run
them in reverse order, and **only against a copy first**.

| Undo | Script | Effect |
| --- | --- | --- |
| V135 | `V135__protected_logic_down.sql` | Drops `is_protected`. Every scan becomes readable to whoever it is shared with again — only do this if protected logic is being withdrawn. |
| V134 | `V134__platform_markets_and_segments_down.sql` | Drops `market_segment` then `exchange`. The code falls back to the built-in `CASH, FUTURES` list, so the Scanner keeps working. |
| V133 | `V133__merge_scanner_into_strategy_builder_down.sql` | Puts the `scanner` and `stock_screener` menu rows back. The routes still redirect until the frontend is rolled back too. |
| V132 | `V132__menu_additions_down.sql` | Removes the five added rows and restores the old `Auto Buy & Sell` label. |
| V131 | `V131__menu_regrouping_down.sql` | Restores every row's previous section and sort order, from measured before-values. |

The frontend rolls back with the previous jar. Nothing in this release alters or drops an existing
column, so a code rollback alone is safe even with the migrations left applied — the one exception
being the two removed menu rows, which need V133's rollback to reappear.

## HTTPS for `13.201.233.79:8080`

**Recommended, and not implemented — this needs your approval and a domain name.**

The server currently answers on plain HTTP on port 8080. Every login, every session token and every
page of market data crosses the network in the clear, and any network between the user and the box
can read or change it. `deploy/nginx-traderakshak.conf` is already written for TLS and
`deploy/DEPLOY.md` already covers certbot, so the work is configuration, not code.

It cannot be done on an IP address: a certificate authority will not issue for `13.201.233.79`. It
needs a domain pointed at the box. Once there is one:

1. Point the domain's A record at the server.
2. Set `server_name` and the certificate paths in `deploy/nginx-traderakshak.conf`.
3. `certbot --nginx -d your-domain.in -d '*.your-domain.in'`.
4. Close 8080 to the outside so only nginx reaches it.

Say the word and the domain, and this can be prepared as its own change.

## What "production level" still needs

Honest list. None of these is a code change I can make unattended.

1. **The migrations have never run.** Not here, not anywhere. They are reviewed SQL.
2. **No screen has been opened.** The application cannot boot in this shell, so every visual and
   role-based claim in `07-regression.md` is unverified. The matrix there is the work.
3. **HTTPS**, above.
4. **The six role dashboards** of phase 4 were not built. Market Health Checkup was.
5. **Phase 5 is untouched.** The brief asks for the remaining screens "one at a time, with
   per-screen sign-off", which is a sequence of approvals rather than a batch of work.
6. **Database environment separation** is being handled in its own session and is not part of this
   release.
