# Attention Alerts

**Component** `app-attention-alerts`, mounted in the app shell (`@defer (on idle)`), not a route · **Settings tab** System Settings → Attention Alerts, Super Admin

## Objective
After signing in, tell a reader what the platform's own rules noticed about the stocks they hold or watch — once a day, results only.

## User roles
The pop-up: every signed-in role whose role code is in the rule's audience (`*` by default). The rules: Super Admin only, enforced twice — `@PreAuthorize("hasRole('SUPER_ADMIN')")` and `system.view` in `endpoints.txt`.

## The three rules
| Key | What it looks for | Default |
|---|---|---|
| `WEEKLY_RETURN` | A move of more than the threshold over N sessions | above 2% over 5, *For information* |
| `RETURN_TARGET_MISSED` | A return that has not reached the threshold over a longer stretch | below 15% over 22, *Worth a look* |
| `CONSECUTIVE_LOSSES` | A run of lower closes, or of closed trades that lost | 4 in a row, *Needs attention* |

Each has: on/off, severity, threshold, period, scope (holdings / watchlist / a fixed list), audience roles, the sentence shown above the figure, and whether it runs after the close and/or hourly while the market is open.

## Protected logic
`GET /api/attention/mine` returns the stock, the rule's **name**, the figure as text, the session date, the severity and the corporate-action basis. It returns **no threshold, no look-back, no period and no scope**. Those are the platform's own logic: phase 3B says a reader may use it without reading it. Nothing on the reader's side of this feature can reveal them — not the payload, not the bundle, not an error message.

## Versioning and rollback
Every save writes the row it replaces into `attention_alert_rule_version` first and bumps `version`. The settings tab lists past versions with who changed them and when, and puts one back on request. A change takes effect **at the next run, with no redeploy**.

## Schedule
`@Scheduled(cron = "0 45 16 * * MON-FRI", zone = "Asia/Kolkata")` after the close, and `0 20 10-15 * * MON-FRI` hourly while the market is open for rules with `run_hourly`. Super Admin can also press **Evaluate now**.

## Trading days and holidays
Every look-back is counted in sessions through `MarketCalendarService`, so a holiday week is not a special case — it is the same five places back over a longer stretch of the calendar. `AttentionRulesTest.holidayWeekChangesNothingBecauseTheListIsSessionsNotDays` states this explicitly, because it is the thing most likely to be got wrong by a later change.

## Boundary behaviour
The rules read "above 2%" and "below 15%". A figure sitting exactly on the line is neither, so the comparison carries a 1e-9 epsilon. Without it, `102 / 100 - 1` is `2.0000000000000018` and a stock that moved **exactly** the threshold was reported as having moved past it; a stock up exactly 15% was reported as having missed a 15% target. Two tests hold this down.

## Corporate actions
`broker_corporate_actions.ratio_text` is free text and is not parsed. A finding whose window contains an action carries `basis = 'ACTION_IN_WINDOW'` and the row says *"spans a corporate action"*; otherwise `'CLEAN'`. No adjustment is invented.

## 30-day lag
A reader held behind the rule may not be told about a session they cannot see, because the finding names a stock and a figure from it. `mine()` withholds a finding whose `session_date` is past that reader's cut-off; their findings arrive as the cut-off reaches them, which is the point of the rule. If the cut-off cannot be read at all, the reader is shown nothing rather than too much.

## API dependencies
| Address | Who |
|---|---|
| `GET /api/attention/mine` | signed in · `lagged attention-alerts` |
| `POST /api/attention/mine/{id}/ack` | signed in · `none` |
| `POST /api/attention/mine/snooze` | signed in · `none` |
| `GET /api/attention/rules` | `system.view` + Super Admin |
| `PUT /api/attention/rules/{key}` | `system.view` + Super Admin |
| `GET /api/attention/rules/{key}/history` | `system.view` + Super Admin |
| `POST /api/attention/rules/{key}/rollback` | `system.view` + Super Admin |
| `POST /api/attention/run` | `system.view` + Super Admin |

A reader may only acknowledge their own finding — the update is scoped by `user_id`, not by the id alone.

## Database dependencies
V137 adds `attention_alert_rule`, `attention_alert_rule_version`, `attention_alert_result` and one partial index on open rows per reader. Nothing existing is altered. The rollback script is at `db/rollback/postgresql/V137__attention_alerts_down.sql`.

## Audit log
`ATTENTION_RULE_SAVE` and `ATTENTION_RULE_ROLLBACK` record the actor, the rule and the settings.

## Vocabulary
Rule 1 forbids buy, sell, long, short, target, stop-loss, entry, exit, signal, bull and bear anywhere a reader can see. Every finding text and every rule name is checked against that list by `noFindingUsesAWordTheProductForbids`. The pop-up opens with the mandated line: *This is not a buy or sell call. It is only for education purpose.*

## Behaviour
Shown once a day per browser (`localStorage`), because appearing at every navigation trains a reader to dismiss it unread. **Acknowledge** marks a finding seen; **Remind me later** and Esc put every open finding aside for eight hours without marking any seen. Focus moves into the dialog, Tab stays inside it, and focus returns to where it was on close. At most 25 findings a reader.

## Performance
The nightly job fetches closes once for every symbol in the audience, then writes its findings in **one batch**. One INSERT a finding is a quarter of a million round trips at the capacity this platform is sized for, and it runs after the close while the same pool is serving the evening's readers. The per-reader holding and trade reads remain one query a reader a rule — bounded by the number of readers, and reads; noted rather than restructured.

## Acceptance criteria
- [x] Rules changeable by Super Admin without a redeploy
- [x] Past versions kept and restorable
- [x] Trading-day counting across a holiday week
- [x] Pop-up after login for every role in the audience
- [x] Acknowledge and remind-later
- [x] A non-admin cannot reach the rules by menu, address or API
- [x] No forbidden word in any reader-visible string
- [ ] Verified on a running instance — **not done**: the application cannot boot in this shell and V137 has never been applied
