# Adding the Strategy Builder to your existing TradeRakshak application

The Strategy Builder ships as a self-contained module that sits **inside your existing layout**
(your header, sidebar and login stay as they are). It brings its own sub-menu bar
(Create Strategy · My Strategies · Backtest · Optimize · Paper Trading, each with its sub-menu)
and notification bell.

- **Your theme is used.** Colours, font and corner radius are read from your existing theme
  (Bootstrap 5.3 variables, `--primary-color`, `--color-primary`, MUI / Ant Design CSS variables,
  and your page font). Dark mode follows `data-bs-theme="dark"`, `data-theme="dark"` or a `dark`,
  `dark-mode` or `theme-dark` class. Anything else: edit `theme-bridge.css` (below).
- **Your app is not affected.** The module renders in a Shadow DOM: your CSS classes
  (`.btn`, `.card`, `.modal`, `.toast` …) cannot reach it and its CSS cannot reach your pages.
- **Your URL is not touched.** Navigation inside the module is kept in memory (`routing: 'memory'`),
  so it never conflicts with your router. Use `onRouteChange` if you want to mirror it in your URL.
- **Nothing is deleted.** The script works on a new git branch and *moves* the old Strategy Builder
  into `.strategy-builder-backup/<timestamp>/`.

## 1. Commands

Run these from the unzipped `strategy-builder` folder. Replace the paths with yours.

```bash
cd strategy-builder
npm install
npm test                     # 31 tests must pass
npm run build:embed          # builds dist-embed/react and dist-embed/script

# Preview first (changes nothing):
./scripts/integrate.sh --app ../traderakshak-web --type react \
  --replace src/pages/StrategyBuilder --dry-run

# Then for real:
./scripts/integrate.sh --app ../traderakshak-web --type react \
  --replace src/pages/StrategyBuilder
```

| Your app | `--type` | Files go to (default) |
| --- | --- | --- |
| React (Vite, Create React App) | `react` | `src/vendor/strategy-builder/` |
| Next.js | `nextjs` | `src/vendor/strategy-builder/` |
| Angular, PHP/Laravel, .NET, jQuery, plain HTML | `script` | `public/strategy-builder/` |

Options: `--dest <folder>` to choose another folder, `--replace <path>` (repeatable) for each old
Strategy Builder file or folder, `--no-branch` to skip the git branch, `--dry-run` to preview.

The script stops if your app has uncommitted changes, so commit or stash first.

## 2. Add the page

### React (Vite / CRA, React 18+)

```tsx
// src/pages/StrategyBuilderPage.tsx
import { StrategyBuilderHost } from '../vendor/strategy-builder/strategy-builder.js';

export default function StrategyBuilderPage() {
  return <StrategyBuilderHost initialRoute="#strategies" />;
}

// In your router:
<Route path="/strategy-builder" element={<StrategyBuilderPage />} />
```

### Next.js (App Router)

```tsx
// app/strategy-builder/page.tsx
'use client';
import dynamic from 'next/dynamic';

const StrategyBuilderHost = dynamic(
  () => import('@/vendor/strategy-builder/strategy-builder.js').then((m) => m.StrategyBuilderHost),
  { ssr: false }, // the module uses browser storage
);

export default function Page() {
  return <StrategyBuilderHost initialRoute="#strategies" />;
}
```

### Angular

Add the script to `angular.json` → `projects.<app>.architect.build.options.scripts`:
`"src/assets/strategy-builder/strategy-builder.js"` (run the script with `--dest src/assets/strategy-builder`).

```ts
// strategy-builder.component.ts
import { AfterViewInit, Component, ElementRef, OnDestroy, ViewChild } from '@angular/core';
declare const TradeRakshakStrategyBuilder: any;

@Component({ selector: 'app-strategy-builder', standalone: true, template: '<div #host></div>' })
export class StrategyBuilderComponent implements AfterViewInit, OnDestroy {
  @ViewChild('host') host!: ElementRef<HTMLDivElement>;
  private sb?: { unmount(): void };
  ngAfterViewInit() { this.sb = TradeRakshakStrategyBuilder.mount(this.host.nativeElement, { initialRoute: '#strategies' }); }
  ngOnDestroy() { this.sb?.unmount(); }
}
```

### PHP / Laravel / .NET / plain HTML

```html
<!-- inside your existing layout, where the old Strategy Builder content was -->
<div id="strategy-builder"></div>
<script src="/strategy-builder/strategy-builder.js"></script>
<script>
  window.sb = TradeRakshakStrategyBuilder.mount('#strategy-builder', { initialRoute: '#strategies' });
</script>
```

## 3. Point your existing menu at it

Keep your current "Strategy Builder" menu item and link it to the new page. To open a specific
screen from one of **your** sub-menu items, pass `initialRoute`, or call `navigate` on the mounted module.

| Your menu item | `initialRoute` / `navigate(...)` |
| --- | --- |
| Strategy Builder (home) | `#strategies` |
| Create Strategy | `#create` |
| My Strategies – Drafts / Backtested / Archived / Watchlist | `#strategies-draft`, `#strategies-backtested`, `#strategies-archived`, `#strategies-watchlist` |
| Backtest | `#backtest` |
| Run history | `#runs` |
| Compare runs | `#compare` |
| Optimize | `#optimize` |
| Paper Trading / Live signal monitor | `#paper` |

Example for a React app that uses a query string such as `/strategy-builder?view=paper`:

```tsx
const view = new URLSearchParams(location.search).get('view') ?? 'strategies';
<StrategyBuilderHost key={view} initialRoute={`#${view}`}
  onRouteChange={(r) => history.replaceState(null, '', `?view=${r.slice(1)}`)} />
```

The module's own menu bar can be hidden only by editing the source (`src/StrategyBuilder.tsx`);
it is recommended to keep it, because the sub-menus change with the user's data (running
backtests, live paper sessions).

## 4. Theme

Works without changes for Bootstrap 5.3 and apps that define `--primary-color` / `--color-primary`.
Otherwise, include the copied `theme-bridge.css` once, after your own theme, and map the variables:

```css
:root {
  --trsb-primary: var(--brand-600);
  --trsb-surface: var(--card-bg);
  --trsb-text: var(--text-default);
  --trsb-border: var(--border-subtle);
  --trsb-success: var(--profit);
  --trsb-danger: var(--loss);
  --trsb-sticky-top: 64px;   /* height of your fixed header */
}
```

Options for the component / `mount()`:

| Option | Default | Meaning |
| --- | --- | --- |
| `initialRoute` | `#strategies` | First screen |
| `theme` | `auto` | `auto` follows your dark-mode marker; or force `light` / `dark` |
| `routing` | `memory` | `hash` puts the screen in `location.hash` (only if your app does not use the hash) |
| `isolate` | `true` | Shadow DOM isolation; `false` renders into the page with styles scoped under `.trsb` |
| `examples` | `true` | Adds two example strategies on first use |
| `onRouteChange` | – | Called with the route on every navigation |

## 5. Before going live

- **Data**: this build stores strategies, runs and paper sessions in the user's browser
  (`localStorage`, keys `traderakshak.sb.v1.*`) and uses **synthetic demo prices**. Connect your
  backend by replacing the method bodies in `src/api/client.ts`, `src/api/optimize.ts` and
  `src/api/paper.ts` with calls to your APIs (endpoint names are in each file), and the demo data
  provider in `src/data/` with your market-data service. Then rebuild and re-run the script.
- **Charges**: confirm the default brokerage, STT, stamp duty and GST rates in `src/core/defaults.ts`.
- **Live orders** are intentionally not built.

## 6. Undo

The script prints both commands at the end. In general:

```bash
git -C ../traderakshak-web checkout <your previous branch>      # drop everything
cp -R ../traderakshak-web/.strategy-builder-backup/<timestamp>/. ../traderakshak-web/   # put the old files back
```
