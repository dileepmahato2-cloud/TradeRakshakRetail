# TradeRakshak: SEBI and security review before launch (18 Dec 2026)

**This is a technical review, not legal advice.** It compares what the code and the live server do with the SEBI rules I could confirm. Before you take paying users, have a SEBI-practice lawyer confirm the findings marked **Legal**. I could not tell from the code whether your company holds any SEBI registration (Research Analyst, Investment Adviser or stock broker). If it does, several findings below change.

Severity: **Blocker** = fix before launch. **High** = fix before paying users. **Medium** = fix soon. **Low** = good practice.

**Status after the code fixes (18 Dec 2026):** fixed in code: A1, A7, B5, B6, B7, B8 (controllers and the auto-trade service), B10, and B4 in part (Spring Boot 3.3.13). Still open, needing you or a lawyer: B1, B2, B3 (server steps), the B4 major upgrades, B9 (server env file), B11, and A2 to A6 (legal). Each item below is marked.

---

## Part A: SEBI and market rules

### What already complies

| Rule | What the app does | Source |
|---|---|---|
| Education may use price data only after a **30-day lag** (SEBI circular of 8 May 2026, in force since 1 Jul 2026) | Institute logins (Institute Admin, Facilitator, Student) see prices ending at least 30 days back. One server service (`DataLagService`) decides the cut-off. Only the Super Admin can change it, never below 30 days, and every change is logged. Institute reads go into a data-use log. | Circular HO/47/17/12(11)2025-MRD-POD3/I/11107/2026, para 6.2 and para 7 |
| No buy/sell calls in education content | Chart and alert wording uses only "Condition met" and "Condition not met". Every alert carries "This is not a buy or sell call. It is only for education purpose." A word check blocks Buy/Sell/Target/Stop-loss and similar words. | Same circular, FAQ 8 |
| Real money only for company logins | Retail and institute logins are paper-only, enforced on the server (V121/V122). | Your instruction |
| Retail algo: static IP | The broker screen stores a static IP for each connection. | SEBI circular of 4 Feb 2025, fully in force from 1 Apr 2026 |

### Findings

**A1. Blocker (Legal): Retail alerts go to the company's own Telegram channel, built on live prices.** ✅ **Fixed in code:** Retail and Distributor logins can no longer post Telegram alerts (`QswService.alertAccess`, used by both Qualified Stocks and Chart alerts); the screen says why. Institute logins still post to their institute's channel on 30-day-delayed prices.
- A Retail user's Qualified Stocks or Chart alert posts to the **platform** channel (`QswService.targetFor` falls back to `telegram.platformTarget()` for any login with no institute). Retail logins see live prices (lag 0).
- In effect, the company broadcasts named stocks that "met a condition" on current prices to everyone in its channel.
- SEBI's FAQ 8 says someone engaged solely in education must not use price data from the preceding 30 days to name a security in a way that indicates future price, advice or recommendation. SEBI also took action in 2026 against unregistered people giving stock recommendations over Telegram and social media.
- The disclaimer does not change what the message does.
- **Fix:** do one of the following, or register as a Research Analyst:
  - stop Retail alerts going to the platform channel (send them only to the user's own chat, or not at all); or
  - run Retail alerts on 30-day-lagged data like institutes.

**A2. High (Legal): Retail subscribers get live prices and live screening.**
- Retail is "PLATFORM" scope (lag 0). Retail users build their own screens (Qualified Stocks, Chart markers and strategies) and see the matching stock names on today's prices.
- Self-built screeners are common and are not the same as the company giving picks. The risk lies in anything the **company** supplies: built-in templates, shared strategies, rankings, "top" lists.
- Today the company's own rankings (RSI 45, Top 10, F&O signals, Auto Buy & Sell) are for Admin logins only. Keep it that way.
- **Fix:** have a lawyer confirm the Retail product is a "tool" and not "research services". Do not show company-made stock lists to Retail without RA registration.

**A3. High (Legal): Live NSE prices are redistributed without a data licence.**
- Live prices come from the company's broker API (Dhan) and are shown to Retail subscribers.
- NSE charges separately for each display medium (website and app) and requires NSE Data & Analytics' written consent to pass data to clients.
- Broker API terms usually forbid passing market data to third parties.
- **Fix:** get an NSE (and BSE, if used) display licence, or a licensed data vendor feed, before showing live prices to paying users. Or give Retail delayed or end-of-day data, which NSE prices separately and more cheaply.

**A4. High (Legal): Company algo trading must follow the retail algo framework.**
- The RSI 45 / Auto Buy & Sell engine places orders through a broker API. Since 1 Apr 2026, API orders need a static IP whitelisted with the broker, and any strategy above 10 orders a second needs exchange registration through the broker.
- If Employees run the company's strategy on their **own** accounts, the company may count as an algo provider, which must be empanelled with the exchanges through the broker.
- **Fix:**
  - trade only the company's own account through the broker's registered algo route;
  - keep order rates far below 10 a second;
  - confirm the algo ID and tagging with the broker;
  - get legal advice before Employees run it on their own accounts.

**A5. Medium (Legal): The login consent text does not match how the product works.**
- The login box says the platform is "NOT a SEBI-registered Investment Advisor" and that "All content is for educational purposes only". Retail content is live, not education under the circular's 30-day test.
- **Fix:** after A1–A3 are settled, rewrite this text with the lawyer.
- Also add (A6):
  - full Terms of Use;
  - a Privacy Notice;
  - a risk disclosure;
  - a grievance contact.

**A6. Medium: Personal data law (DPDP Act 2023 and Rules 2025).**
- The Rules were notified in November 2025. The core duties apply from about May 2027: notice, consent, security safeguards, breach reporting (preliminary notice without delay, details within 72 hours), and retention or deletion.
- I found no privacy notice, data-deletion request flow or grievance-officer contact in the app. Login consent covers only the SEBI statement.
- **Fix, before May 2027:**
  - a privacy notice with a consent record;
  - an account and data deletion flow;
  - a named grievance officer;
  - a written breach-response procedure.

**A7. Low: 30-day boundary.** ✅ **Fixed:** the cut-off is now one day further back, so every institute price is more than 30 days old (`DataLagService.compute`, tested).
- The cut-off is today minus 30 calendar days, and prices dated **on** the cut-off day are still served.
- "Preceding thirty days" could be read to include that day.
- **Fix:** use 31 days, or exclude the cut-off day, to stay clearly inside the rule.

**A8. Not applicable unless you are registered.**
- SEBI's Cybersecurity and Cyber Resilience Framework (CSCRF), the RA website and record-keeping rules, and the requirement to disclose AI use apply to SEBI-regulated entities.
- If you register as an RA (the usual fix for A1/A2), they will apply.

---

## Part B: Security

### Already built in (checked in the code)

- **Passwords:** stored with BCrypt.
  - Length-based policy following NIST 800-63B, with a breached-password check.
  - Lockout after 5 wrong tries for admins and employees, and 10 for others, with slow-down from the 3rd try.
- **Two-factor sign-in:** available (app code or backup codes), and an admin can reset it.
- **Sign-in tokens:** expire after 30 minutes, with a 24-hour refresh.
  - The signing secret refuses weak or default values. If none is set, a strong one is generated and kept outside the database.
- **Broker secrets:**
  - encrypted per field with AES-GCM;
  - the key is kept outside the database;
  - PIN and TOTP are write-only.
- **Permissions:** checked on the server for every address (`endpoints.txt`), with role locks in `SecurityConfig` as a second barrier.
- **Data isolation:** institute users are limited to their own institute, and a request for another institute's data gets "not found".
- **Logging:**
  - audit log for important actions;
  - data-use log for institute reads;
  - config audit log for lag changes.
- **Trading safety:** kill switch; pre-trade gate; a verified, trading-enabled broker required for real orders; real orders limited to company logins.
- **Security headers:** clickjacking blocked (`X-Frame-Options: DENY`), `nosniff`, referrer and permissions policies.
- **Admin surfaces:** API docs off by default. Only the health check is public among the actuator endpoints.
- **SQL:** no injectable SQL found. Every text value pasted into SQL is a constant, a date, a number, or stripped to letters and digits first.
- **Uploads:** 1 MB file limit, plus format checks on imported files.
- **Deployment design:** HTTPS through nginx with HSTS, a non-root service user, a separate database user, and a database backup before each migration.

### Findings

**B1. Blocker: the live server has no HTTPS.** ⏳ **Open (server step):** needs your domain and certificate; the config and steps are in `deploy/DEPLOY.md` §6.
- `http://13.201.233.79:8080` answers in plain HTTP. Ports 80 and 443 are closed.
- Passwords, sign-in tokens and broker details cross the internet unencrypted.
- **Fix:**
  - get a domain;
  - install nginx with a Let's Encrypt certificate (`deploy/nginx-traderakshak.conf` is ready);
  - set `CORS_ORIGINS` to the https address.

**B2. Blocker: port 8080 is open to the internet.** ⏳ **Open (server step):** the AWS security group change is yours; DEPLOY.md §6 says how.
- The app is reached directly, bypassing nginx (and so HTTPS, HSTS and any rate limits).
- **Fix:**
  - close 8080 in the AWS security group, so only 80 and 443 are open to the world;
  - restrict SSH (22) to your own IP;
  - optionally bind the app to 127.0.0.1.

**B3. Blocker: access control may be in "watching only" mode.** ⏳ **Open (server step):** review refusals, then switch to refusing on the Permissions screen.
- An install that already had users starts in LOG mode. In that mode the per-address permission list only records refusals instead of blocking them; the role locks in `SecurityConfig` still hold.
- The local copy is in LOG mode. I did not log in to production to check it.
- **Fix:**
  - before launch, read the refusals list on the Permissions screen;
  - fix any legitimate refusals;
  - switch to ENFORCE.

**B4. High: the frameworks are past their free security support.** 🔶 **Partly fixed:** Spring Boot 3.3.0 → 3.3.13 (last 3.3 patch). Angular was already 18.2.14, the last 18.x, so the npm audit findings stay until a major upgrade. Still recommended: Spring Boot 3.5.x / 4.x and Angular 20+, as a separate project.
- Spring Boot **3.3.0** (May 2024; free support ended mid-2025, so no further patches) and Angular **18**.
- `npm audit` reports 4 high and 5 moderate issues in Angular packages, including XSS in i18n bindings and XSRF token leakage.
- **Fix:**
  - upgrade to a supported Spring Boot 3.x/4.x and Angular release;
  - re-run the tests;
  - re-run `npm audit` and a Maven dependency check (OWASP Dependency-Check).

**B5. High: no Content-Security-Policy; tokens kept in browser localStorage.** ✅ **Fixed (CSP):** the app sends a strict policy on every response (scripts from this site only; the inline theme script moved to a file; critical-CSS inlining off so no inline handlers). Configurable with `CONTENT_SECURITY_POLICY`. Tokens in localStorage stay (a larger change).
- Any XSS (see B4) could read the sign-in token.
- **Fix:**
  - add a strict CSP (in nginx or Spring);
  - later, consider httpOnly cookies for the refresh token.

**B6. High: two-factor is optional.** ✅ **Fixed:** a company login that can place real orders or connect a broker must set up two-factor before any other screen opens, whatever the mode setting; it cannot be switched off for them. Recovery steps are in DEPLOY.md §8.
  ⚠ **Reopened by the owner, 18 Dec 2026:** two-factor is now OFF for every login by default (V125), money logins
  included. The Super Admin switches it on (Settings › Two-factor); while it is on, the rule above applies again.
  Until it is switched on, a stolen password alone opens a login that can place real orders.
- **Fix:** make it mandatory for the Super Admin, Admins and every login holding Real orders or Broker connection.

**B7. Medium: no rate limit on sign-in or the API at the edge.** ✅ **Fixed in `deploy/nginx-traderakshak.conf`** (applies once nginx is in front, B1/B2).
- Account lockout exists, but nothing limits requests per IP (password spraying, or flooding the server).
- **Fix:** add `limit_req` in nginx for `/api/auth/` and a general limit for `/api/`.

**B8. Medium: the parameterised-queries rule is not followed everywhere.** ✅ **Fixed for the controllers** (Trading, Enterprise, Data, Admin management, Subscription admin) **and the auto-trade service**; each new query was checked against the database with the parameter types the app sends. The remaining spots in other services are constants and server-side numbers; convert them over time.
- About 180 spots paste numbers, dates or constants into SQL (for example `" AND user_id=" + userId`). None is injectable today, but the pattern is one edit away from a real hole.
- **Fix:** convert them to `?` parameters over time, starting with controllers.

**B9. Medium: the database password `123456` is in the Windows scripts in git.** ⏳ **Open (server step):** check `/etc/traderakshak.env` as below.
- The scripts are `START.bat`, `INSTALL.bat`, `BACKUP-DATABASE.bat` and others. This is fine for a home PC, but never reuse it on the server.
- The server reads its password from `/etc/traderakshak.env`; make sure that file is `chmod 600`, owned by root, and holds strong unique values for `JWT_SECRET`, `CREDENTIAL_KEY` and the DB password.

**B10. Medium: the live-price stream passes the token in the URL.** ✅ **Fixed in nginx** (access log off for that path).
- `?token=` on `/api/live-prices/stream` can end up in nginx access logs.
- **Fix:** turn off access logging for that path, or use a short-lived stream ticket.

**B11. Low: operations.**
- Off-server encrypted backups with a tested restore.
- OS patching.
- Fail2ban or AWS GuardDuty.
- Uptime monitoring and alerting.
- A written incident-response plan (also needed for A6).

---

## Launch checklist (shortest path)

1. B1, B2: domain, HTTPS through nginx, close 8080, restrict SSH.
2. B3: review refusals, switch access control to ENFORCE.
3. A1: stop Retail alerts going to the platform Telegram channel (or lag them 30 days).
4. A3: settle the live data licence, or give Retail delayed data.
5. B4: upgrade Spring Boot and Angular; fix the npm audit findings.
6. B5–B7: CSP, mandatory two-factor for company logins, nginx rate limits.
7. A2, A4, A5: lawyer review of the Retail product, company algo use and the consent/terms text.
8. A6: privacy notice, deletion flow and grievance officer, before May 2027.

## Sources

- SEBI circular, 8 May 2026, "Norms for sharing and usage of price data for educational purposes" (read in full): https://www.sebi.gov.in/legal/circulars/may-2026/norms-for-sharing-and-usage-of-price-data-for-educational-purposes_101293.html
- SEBI RA Regulations amendments, Dec 2024: https://www.scconline.com/blog/post/2024/12/19/sebi-research-analyst-third-amendment-regulations-2024/ and https://www.azbpartners.com/bank/overhaul-of-the-regulatory-framework-for-investment-advisers-and-research-analysts/
- Retail algo framework, full from 1 Apr 2026: https://www.taxscan.in/top-stories/sebi-extends-timeline-for-retail-algo-trading-framework-full-implementation-from-apr-1-2026-1433982 and https://zerodha.com/z-connect/business-updates/explaining-the-latest-sebi-algo-trading-regulations
- SEBI action against unregistered stock tips (2026): https://taxguru.in/sebi/sebi-cracks-telegram-stock-tips-due-unregistered-advisory-services.html and https://www.informistmedia.com/MoneyWire/51281/SEBI-Crackdown-SEBI-bans-family-of-finfluencers-from-securities-mkt-impounds-INR-202-5-mln
- NSE data policy and tariffs: https://www.nseindia.com/market-data/nse-data-policy and https://nsearchives.nseindia.com/web/sites/default/files/inline-files/Non_Display_Policy.pdf
- DPDP Rules 2025: https://www.taxmann.com/post/blog/analysis-indias-dpdp-act-and-rules/ and https://www.mondaq.com/india/data-protection/1708164/digital-personal-data-protection-rules-2025-notified

Secondary sources (law firm and broker explainers) were used where I could not read SEBI's own text; confirm them with your lawyer.
