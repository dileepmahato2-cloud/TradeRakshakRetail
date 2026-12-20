# Phase 7 — Regression and quality control

What was checked after phases 2, 3, 3A, 3B and 4, what passed, and — just as important — what
could **not** be checked here and therefore still has to be checked on a running instance.

## What this environment cannot do

Two limits shaped everything below, and neither is a matter of effort:

- **The application cannot boot in this shell.** Embedded Tomcat fails binding its loopback socket
  here. So nothing in this report comes from a running TradeRakshak: no screen was opened, no login
  was made, no role was signed in as. The database and Flyway part of startup does work; the HTTP
  part does not.
- **The local database could not be reached.** Attempts to read it were refused by this session's
  own safety classifier. So the migrations in this phase (V131–V135) have **never been run** —
  not here, not anywhere. They are reviewed SQL, not applied SQL.

Everything claimed below is therefore from compilation, automated tests, and reading built output.
That catches a great deal; it does not catch "the button is in the wrong place".

## Automated checks — results

| Check | Result |
| --- | --- |
| `tsc --noEmit -p tsconfig.app.json` | Clean |
| `ng build --configuration production` | Clean. Initial bundle **481.29 kB**, inside the 512 kB budget |
| Rule-engine suite (`vitest`, tools/strategy-builder) | **161 passed** |
| `AdminScreenFilesTest` | Passed, after removing `app-screener` and `app-watchlist` (phase 4 gave those routes ordinary permissions, so their chunks must reach ordinary users) |
| `EndpointRulesTest` | Passed. Every new address is registered and every registered address is used |
| `RealTradingCompanyOnlyTest` | Passed |
| `CatalogueEvaluatorContractTest` | Passed |
| `ProtectedLogicTest` (new) | **5 passed** |
| `EngineBundleFreshnessTest` (new) | **5 passed**, and verified to FAIL on the real stale bundle |
| Full `mvn package` | See the run recorded at the end of phase 8 |

## Defects found and fixed in this phase

**1. The server rule engine was two indicator outputs behind.** The engine is one TypeScript source
built into three bundles. `tools/strategy-builder` is not watched by any build or script, so a
change to the engine never triggers a rebuild. The browser bundle had been rebuilt on 20 Dec; the
server bundle `backend/src/main/resources/strategy-builder/engine.mjs` had not, and was missing
`cloudTop` and `cloudBottom`.

This is the quiet kind of wrong. A name the catalogue publishes but the evaluator does not know
evaluates to nothing, so an Ichimoku cloud scan would have returned "no stocks matched" and read as
an ordinary quiet day. Nothing would have reported an error.

Fixed by rebuilding, and then made un-shippable three ways:
- `EngineBundleFreshnessTest` fails the Maven build when any bundle does not know an indicator or
  output the catalogue publishes. It compares **content, not file dates**, because a clone or CI
  checkout gives every file the same timestamp and a date test would pass or fail by accident.
- `START.bat` now compares the engine source against all three bundles before anything starts and
  rebuilds them when Node is present, or says plainly what is wrong when it is not.
- The test was confirmed against the real fault: restoring the stale bundle produced
  `Missing: [cloudBottom, cloudTop]`, and restoring the rebuilt one went green again.

**2. Phase 4's last edit had half-applied.** A script failed on a stale anchor after an earlier
script had shifted the text, so the Market Health Checkup template referenced nine members that did
not exist and the build was broken. Repaired, and the regime band ladder it carried was applied.

**3. `/screener` and `/watchlist` were classified as admin screens.** Their routes had no permission
at all, which `AdminScreenFilesTest` reads as "administrators only". Giving them `scanner.view` and
`trading.view` in phase 4 was the fix; the stale entries then had to leave `admin-screens.txt`.

## The matrix that still needs a running instance

None of this could be done here. It is listed so it is not mistaken for done.

### Migrations
- [ ] Apply **V131** (menu regrouping), **V132** (menu additions + Auto Trade rename), **V133**
      (scanner rows removed), **V134** (exchange, market_segment), **V135** (`is_protected`).
- [ ] Confirm `acl_menu_items` holds **60** rows afterwards (62 regrouped, 5 added, 7 removed:
      `scanner` and `stock_screener`) and that every row's `route` still resolves.
- [ ] Confirm the pre-migration backup actually ran. `START.bat` only dumps when a migration file
      is newer than the newest dump; five new files should trigger it.
- [ ] Check each rollback script against a copy, never against live data.

### Every screen × every role
Super Admin, Employee, Institute Admin, Facilitator, Student, Retail, Distributor.
- [ ] Each role sees only its own menu, and the regrouped sections read sensibly for each.
- [ ] A role opening another role's URL directly is refused **by the server**, not just hidden.
- [ ] `/scanner` redirects to `/strategy-builder` for every role that could reach it before.
- [ ] `/strategy-builder/strategies`, `/backtest`, `/runs`, `/compare`, `/optimize` still open, and
      the "Strategies & backtests" link on the merged page reaches them.

### Protected logic (V135)
- [ ] A Super Admin marks a scan protected and shares it.
- [ ] A Student opening it sees the notice, **no clauses**, and can still press Run Scan and get
      results.
- [ ] The network tab shows no `definition` in the reply — this is the real test, not the screen.
- [ ] Clone is refused with the plain message, not a stack trace.
- [ ] The Super Admin and the owner still see the clauses.
- [ ] `RULE_STRATEGY_PROTECTED` appears in the audit log.

### Markets and segments (V134)
- [ ] System Settings → Markets & Segments lists NSE in use and the rest not, each with its reason.
- [ ] Switching NSE FUTURES' "scans can run" on makes the Scanner offer it; off restores the note.
- [ ] A non-Super-Admin administrator sees the tab read-only.
- [ ] `EXCHANGE_DISABLED` / `MARKET_SEGMENT_CHANGED` appear in the audit log.
- [ ] With every segment switched off, the Scanner still runs in cash — the deliberate fallback.

### Market Health Checkup
- [ ] Numbers match the old Market Breadth Trend Dashboard exactly. The calculation was not touched;
      only the words and the layout were.
- [ ] The five reworded regime sentences appear, and the daily-status CSV still carries the old
      status codes, which `MarketIntelService` parses and `market_health_history` stores.
- [ ] Sector sort, the heatmap toggle, the band ladder, the freshness chip and the conflict note.
- [ ] "No data" shows where new highs/lows were not measured, rather than a zero.

### Role dashboards (V136)
- [ ] Sign in as **Employee** and as **Distributor**: both should land on Home and see it in the menu.
- [ ] Their figures are their own, not the platform's - check the scope in /api/home/summary.
- [ ] Every other role still lands on Home exactly as before.

### The rest
- [ ] Widths 360, 768, 1024 and 1440 px on every changed screen.
- [ ] Dark and light mode, including the two deliberate deviations from the prototype palette.
- [ ] Browser console clean; backend log free of new exceptions.
- [ ] Market-data refresh, Download daily status, screener, F&O and option-strike workflows
      end to end.
