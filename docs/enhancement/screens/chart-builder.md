# Screen — Chart indicator builder (`/chart/builder`)

Component `frontend/src/app/features/chart/chart-builder.component.ts`.

| | |
| --- | --- |
| **Objective** | Build and preview a custom indicator against stored candles before using it on a chart. |
| **Roles** | `chart_builder.edit` |
| **Permission (route)** | `chart_builder.edit` |
| **Business logic** | **Unchanged.** Previews run through the shared indicator module. |
| **API** | `GET /api/chart/builder` — needs `chart.view` + (`chart_indicator.view` \| `chart_builder.edit`) |

## Changed in Phase 5

| Item | Before | After |
| --- | --- | --- |
| Attribution notice | **None on this screen** | "Charts by TradingView Lightweight Charts™", linking to tradingview.com, in the footer below the warm-up note |
| On-chart TradingView mark | `attributionLogo: true` | `attributionLogo: false` — only because the notice above now exists |

The order matters: the notice was added first. Switching the mark off without it would have left
the screen with no attribution at all, which the licence does not allow.

## Acceptance criteria

- The footer shows the attribution and the link on every load, with no condition around it.
  **Verified in source; not seen rendered.**
- The warm-up note, preview and every existing control are unchanged. **Not verified.**
