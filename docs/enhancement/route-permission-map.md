# Route permission map

Item 1, step 1. Every route inside the signed-in shell that carries no `data.perm`, with the
endpoints its screen calls and what the server demands for each.

Produced by reading `frontend/src/app/app.routes.ts`, each component's API calls, and
`backend/src/main/resources/access/endpoints.txt` through the same first-match-wins order the
server uses (Spring `AntPathMatcher`, where `/a/**` also matches `/a`).

## The count is 13, not 18

| | |
|---|---|
| Routes in `app.routes.ts`, excluding redirects | 89 |
| Public, before sign-in (`/`, `/login`, `/register`, `/book-demo`, `/verify/:token`, `/change-password`) | 6 |
| Inside the shell with a permission key | 69 |
| Inside the shell with `perm: ''` — deliberately any signed-in login (`/home`) | 1 |
| **Inside the shell with no key at all** | **13** |

The six public routes have no key because nobody is signed in yet; `/change-password` is behind
`authGuard` but cannot ask for a permission, since a login forced to change its password has not
finished signing in. `/home` names `perm: ''`, which the guard reads as "any login" — that is a
decision already taken, not an omission.

## These 13 are not open

A route with no key is **not** ungoverned. Three separate things already close it:

1. `permissionGuard` (`core/guards/access.guard.ts`) reads
   `route.data['perm'] ?? 'other_tools.view'`. The fallback is a real permission, and
   `other_tools` is `admin_only = TRUE` in `V82__roles_and_permissions.sql`. Non-admin roles are
   granted only `WHERE NOT p.admin_only`, so no ordinary role holds it.
2. `AdminScreenFilesTest` fails the build if a route without a key is missing from
   `backend/src/main/resources/access/admin-screens.txt`. All 13 are listed there (44 entries).
3. `AdminScreenFiles` refuses to send those components' script files to anyone else, so the screen
   is not merely hidden — it is not delivered.

So **Item 1 step 4 (default-deny for routes added in future) is already in force and already
enforced at build time.** Nothing was added for it; the verification is above.

## The 13 routes

Permission column: what the server itself demands, from `endpoints.txt`.

| Route | Component | Endpoint(s) called | Server demands | Proposed key |
|---|---|---|---|---|
| `/stocks` | `features/stocks/stocks.component.ts` | `GET /api/tracker/stocks` | `stock_upload.view` | **`stock_upload.view`** |
| `/checklist` | `features/checklist/checklist.component.ts` | `GET /api/trading/checklists` | `trading.view` | **`trading.view`** |
| `/strategy` | `features/strategy/strategy.component.ts` | `GET /api/strategies` | `other_tools.view` | **`other_tools.view`** |
| `/agents` | `features/agents/agents.component.ts` | `GET /api/agents` | `other_tools.view` | **`other_tools.view`** |
| `/competitions` | `features/competitions/competitions.component.ts` | `GET /api/enterprise/competitions`<br>`POST /api/enterprise/competitions/{id}/register`<br>`GET /api/enterprise/competitions/{id}/leaderboard` | `other_tools.view`<br>`other_tools.edit`<br>`other_tools.view` | needs your decision |
| `/subscription` | `features/subscription/subscription.component.ts` | `GET /api/subscriptions/my`<br>`POST /api/subscriptions/activate` | `other_tools.view`<br>`other_tools.edit` | needs your decision |
| `/pricing` | `features/billing/pricing.component.ts` | `GET /api/subscriptions/my`<br>`POST /api/subscriptions/activate` | `other_tools.view`<br>`other_tools.edit` | needs your decision |
| `/notifications` | `features/notification-settings/notification-settings.component.ts` | `GET /api/admin/features/platform-config`<br>`GET /api/admin/features/channels`<br>`POST /api/admin/features/channels/{c}/test`<br>`PUT /api/admin/features/channels` | `system.view`<br>`system.view`<br>`system.edit`<br>`system.edit` | needs your decision |
| `/backtesting` | `features/backtesting/backtesting.component.ts` | `GET /api/backtesting` | **no rule — no controller** | needs your decision |
| `/options` | `features/options/options.component.ts` | `GET /api/options` | **no rule — no controller** | needs your decision |
| `/billing` | `features/billing/billing.component.ts` | `GET /api/billing` | **no rule — no controller** | needs your decision |
| `/ml-engine` | `features/ml-engine/ml-engine.component.ts` | `GET /api/ml-engine` | **no rule — no controller** | needs your decision |
| `/communication` | `features/communication/communication.component.ts` | `GET /api/communication` | **no rule — no controller** | needs your decision |

## Step 2 collides with Item 2, and Item 2 wins

Four routes qualify under step 2, each calling exactly one endpoint:

| Route | Key the server already demands |
|---|---|
| `/stocks` | `stock_upload.view` |
| `/checklist` | `trading.view` |
| `/strategy` | `other_tools.view` |
| `/agents` | `other_tools.view` |

**All four are stub screens** — 15 lines each, rendering `{{ data | json }}`. That was not
visible until the keys were applied and `AdminScreenFilesTest` failed on `/checklist`.

The failure was correct and worth keeping. `trading.view` is held by RETAIL and STUDENT, so
assigning it would have opened `/checklist` to them — and `/checklist` is a raw JSON dump.
Item 2 step 2 says plainly: *no raw JSON is ever shown to non-admin users*. Step 2 of Item 1 and
step 2 of Item 2 pull in opposite directions here, and the stricter one must win: a correct
permission key on a screen that should not be open yet is still a screen that should not be open.

So **the four assignments were reverted**. All ten stub screens, these four included, take
`dev.stubScreens` instead, under Item 2. The keys above stand as the record of what each route
should ask for once its screen is really built, which is what this document is for.

The one claim in step 2 that does not hold here is "this only makes the screen guard match what
the server already enforces". For `/stocks` and `/checklist` it would also have made a stub
visible to ordinary logins, which is a second effect and not an approved one.

## Assigned under step 2 — none, for the reason above

Step 2 approves a key where every endpoint the screen calls needs the **same** permission. Four
qualify, each calling exactly one endpoint:

- `/stocks` → `stock_upload.view`
- `/checklist` → `trading.view`
- `/strategy` → `other_tools.view`
- `/agents` → `other_tools.view`

For `/strategy` and `/agents` the key is identical to the fallback the guard already applies, so
those two change no behaviour at all — they only stop the rule being implicit.

`/stocks` and `/checklist` are the two that matter: both screens are reachable today by anyone
holding `other_tools.view`, while the data behind them belongs to `stock_upload` and `trading`.
After this the screen guard asks for exactly what the server asks for.

## Needs your decision

**Mixed view and edit (4).** Step 3 says not to guess when endpoints differ, so these are
unchanged. In each case the screen both reads and writes, so the honest route key is the `.view`
of the module and the server keeps refusing the write to anyone without `.edit` — but that is a
judgement, not a fact, so it is yours:

| Route | Recommendation | Effect if you approve |
|---|---|---|
| `/competitions` | `other_tools.view` | none — same as today's fallback |
| `/subscription` | `other_tools.view` | none — same as today's fallback |
| `/pricing` | `other_tools.view` | none — same as today's fallback |
| `/notifications` | `system.view` | narrows from `other_tools.view` to `system.view`. Both are admin-only and `ADMIN` holds every permission except `permissions.edit`, so no one in practice loses the screen. |

**No endpoint behind them (5).** `/backtesting`, `/options`, `/billing`, `/ml-engine` and
`/communication` call addresses that no controller serves. A permission key for a screen with
nothing behind it would be meaningless; these are stub screens and are dealt with in
`stub-screens.md` (Item 2), where the recommendation for each is BUILD, MERGE or REMOVE. Leaving
them keyless keeps them administrator-only in the meantime.

## A mismatch found on a route that *does* have a key

`/sector-intelligence` is guarded by `perm: 'tracker.view'`, but the endpoint it calls,
`GET /api/sector-intelligence/**`, demands `other_tools.view` — administrator-only.

So a login holding `tracker.view` and not `other_tools.view` passes the route guard, the screen
opens, and the server refuses the data. Today that produces an empty screen, because the component
is one of the stubs and its error branch only clears the loading flag.

This is outside the 13, and outside what step 2 approves, so **nothing was changed**. It is the
clearest example of why Item 1 step 5 matters: the fix is either to make the route ask for
`other_tools.view`, or to open the endpoint to `tracker.view`. The first is a screen change; the
second changes server authorisation, which step 7 forbids without your word.

## Step 7 — server authorisation, verified not changed

No file under `backend/src/main/java/.../security/`, no `endpoints.txt` rule and no
`@PreAuthorize` was touched. The server's refusal for each endpoint above is quoted from
`endpoints.txt` as it already stands, and `EndpointRulesTest` (549 rules) passes unchanged.
