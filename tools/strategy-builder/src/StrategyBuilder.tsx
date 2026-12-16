// The Strategy Builder module root. Used two ways:
//  - standalone page (src/main.tsx): own header, sidebar, hash routing, follows the OS theme;
//  - embedded in an existing app (src/embed/index.tsx): sits inside the host's layout, keeps
//    its own sub-menu bar, memory routing, and takes colours and font from the host theme.

import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { startWatching, stopWatching } from './api/activity';
import { setRequest, type RequestFn } from './api/http';
import { setStorageOwner, storageMode } from './api/storage';
import { startBacktestNotifier } from './notifications/backtestNotifier';
import { notify, reloadNotifications } from './notifications/store';
import { seedExamples } from './seed';
import { resetApp, useApp } from './store/app';
import { useEditor } from './store/editor';
import { configureRouter, navigate, routingMode, setModuleRoot, useRoute, type Route, type RoutingMode } from './store/router';
import { MenuBar, MenuDrawer, Sidebar } from './ui/components/Nav';
import { NotificationBell, Toasts } from './ui/components/Notifications';
import { prepareDownloads } from './ui/download';
import { setPortalClasses } from './ui/portal';
import { BacktestScreen } from './ui/screens/BacktestScreen';
import { CompareScreen } from './ui/screens/CompareScreen';
import { OptimizeScreen } from './ui/screens/OptimizeScreen';
import { RunsScreen } from './ui/screens/OtherScreens';
import { PaperScreen } from './ui/screens/PaperScreen';
import { ResultsScreen } from './ui/screens/ResultsScreen';
import { StrategiesScreen } from './ui/screens/StrategiesScreen';
import { CreateStrategy } from './ui/wizard/CreateStrategy';

export interface StrategyBuilderOptions {
  /** true when rendered inside an existing application (no own header or sidebar). */
  embedded?: boolean;
  /** "hash" changes location.hash; "memory" never touches the host URL. Default: hash standalone, memory embedded. */
  routing?: RoutingMode;
  /** Start screen, e.g. "#strategies", "#create", "#backtest", "#optimize", "#paper". */
  initialRoute?: string;
  /** "auto" follows the host's dark-mode marker (embedded) or the OS (standalone). */
  theme?: 'auto' | 'light' | 'dark';
  /** Add the two example strategies on first use. Default true. */
  examples?: boolean;
  /** How to call the server: the host's own client, with its login. Default: plain fetch to /api/sb. */
  request?: RequestFn;
  /** Who is signed in. What the browser keeps is kept apart for each; nothing carries over. */
  user?: string;
  /** Called with the new route on every navigation, so the host can sync its own URL or breadcrumbs.
   *  replace = the address changed but the screen did not (a new strategy got its id). */
  onRouteChange?: (route: string, replace?: boolean) => void;
  /** Element the module is mounted in; used to follow the host's dark-mode marker. */
  hostElement?: HTMLElement;
}

/** True when the host page (or a container around the module) is in dark mode. */
function hostIsDark(host?: HTMLElement): boolean {
  const html = document.documentElement;
  const marks = (el: Element | null) => !!el && (el.getAttribute('data-theme') === 'dark' || el.getAttribute('data-bs-theme') === 'dark'
    || el.classList.contains('dark') || el.classList.contains('dark-mode') || el.classList.contains('theme-dark'));
  if (marks(html) || marks(document.body)) return true;
  const near = host?.closest('[data-theme],[data-bs-theme],.dark,.light,.dark-mode,.theme-dark,.theme-light');
  return marks(near ?? null);
}

export const TITLES: Record<Route['name'], string> = {
  strategies: 'My Strategies', create: 'Create Strategy', backtest: 'Backtest', runs: 'Backtest runs', results: 'Backtest results',
  compare: 'Compare runs', optimize: 'Optimize', paper: 'Paper Trading',
};

function Screen({ route }: { route: Route }): ReactNode {
  switch (route.name) {
    case 'create': return <CreateStrategy id={route.id} />;
    case 'backtest': return <BacktestScreen id={route.id} />;
    case 'runs': return <RunsScreen />;
    case 'results': return <ResultsScreen id={route.id} />;
    case 'compare': return <CompareScreen id={route.id} />;
    case 'optimize': return <OptimizeScreen id={route.id} />;
    case 'paper': return <PaperScreen id={route.id} />;
    default: return <StrategiesScreen filter={route.id} />;
  }
}

let configured = false;
let lastUser: string | undefined;

/**
 * Called by mount() before anything is drawn, and again for every later mount.
 *
 * Doing this on the first render instead had two faults. A page left and opened again kept the first
 * mount's start screen and callback. And React draws after mount() returns, so a host calling
 * navigate() straight away reached a router still in hash mode, and the host's address was changed.
 */
export function configureModule(opts: StrategyBuilderOptions) {
  configureRouter(opts.routing ?? (opts.embedded ? 'memory' : 'hash'), opts.initialRoute, opts.onRouteChange);
  setRequest(opts.request);
  setStorageOwner(opts.user);
  // Everything is read again from the server; an open edit survives only for the same person.
  resetApp();
  if (configured && lastUser !== opts.user) useEditor.getState().loadNew();
  lastUser = opts.user;
  reloadNotifications();
  configured = true;
}

export function StrategyBuilder(opts: StrategyBuilderOptions) {
  const embedded = !!opts.embedded;
  if (!configured) configureModule(opts);
  const { route, nonce } = useRoute();
  const ready = useApp((s) => s.ready);
  const bootError = useApp((s) => s.bootError);
  const boot = useApp((s) => s.boot);
  const rootRef = useRef<HTMLDivElement>(null);
  const theme = opts.theme ?? 'auto';
  const [hostDark, setHostDark] = useState(() => embedded && hostIsDark(opts.hostElement));

  // Embedded + auto: follow the host's dark-mode marker as it changes.
  useEffect(() => {
    if (!embedded || theme !== 'auto') return undefined;
    const update = () => setHostDark(hostIsDark(opts.hostElement));
    const mo = new MutationObserver(update);
    const watch = { attributes: true, attributeFilter: ['class', 'data-theme', 'data-bs-theme'] };
    mo.observe(document.documentElement, watch);
    mo.observe(document.body, watch);
    const near = opts.hostElement?.closest('[data-theme],[data-bs-theme],.dark,.light,.dark-mode,.theme-dark,.theme-light');
    if (near && near !== document.body && near !== document.documentElement) mo.observe(near, watch);
    return () => mo.disconnect();
  }, [embedded, theme]); // eslint-disable-line react-hooks/exhaustive-deps

  const rootClass = useMemo(() => [
    'trsb',
    embedded ? 'trsb-embedded' : 'trsb-standalone',
    theme === 'dark' || (theme === 'auto' && embedded && hostDark) ? 'trsb-dark' : theme === 'light' ? 'trsb-light' : !embedded ? 'trsb-follow-os' : '',
  ].filter(Boolean).join(' '), [embedded, theme, hostDark]);

  useEffect(() => { setPortalClasses(rootClass); }, [rootClass]);
  useEffect(() => { setModuleRoot(rootRef.current); return () => setModuleRoot(null); }, []);

  useEffect(() => {
    let alive = true;
    startBacktestNotifier();
    prepareDownloads();
    void (async () => {
      if (opts.examples !== false) await seedExamples();
      await boot();
      if (alive) startWatching();
      if (storageMode === 'memory') {
        notify({ level: 'warning', topic: 'system', title: 'Browser storage is unavailable', body: 'Strategies and runs will be lost when you close this page.' });
      }
    })();
    return () => { alive = false; stopWatching(); };
  }, [boot]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => { if (!embedded) document.title = `${TITLES[route.name]} · TradeRakshak Strategy Builder`; }, [route.name, embedded]);

  // In memory routing, in-module "#..." links must not change the host URL.
  useEffect(() => {
    if (routingMode() !== 'memory') return;
    const onClick = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      // composedPath() sees through the Shadow DOM, where e.target is retargeted to the host element.
      // Capture phase: runs before React handlers that may remove the clicked menu item.
      const path = e.composedPath();
      const a = path.find((n): n is HTMLAnchorElement => n instanceof HTMLAnchorElement && (n.getAttribute('href') ?? '').startsWith('#'));
      if (!a || a.target === '_blank' || !path.some((n) => n instanceof Element && n.classList.contains('trsb'))) return;
      e.preventDefault();
      const href = a.getAttribute('href') ?? '#strategies';
      setTimeout(() => navigate(href), 0);
    };
    document.addEventListener('click', onClick, true);
    return () => document.removeEventListener('click', onClick, true);
  }, []);

  const screen = bootError && !ready
    ? (
      <div className="empty">
        <strong>The Strategy Builder could not be opened</strong>
        <span>{bootError}</span>
        <button type="button" className="btn btn-primary" onClick={() => void boot().then(startWatching)}>Try again</button>
      </div>
    )
    : ready
    ? <Screen key={`${route.name}-${route.name === 'create' ? nonce : ''}`} route={route} />
    : <div className="empty"><span className="spinner" /> Loading…</div>;

  return (
    <div className={rootClass} ref={rootRef} data-trsb-route={route.name}>
      {embedded ? (
        <div className="embed-shell">
          <div className="embed-bar" role="navigation" aria-label="Strategy Builder menu">
            <span className="embed-drawer"><MenuDrawer route={route} /></span>
            <MenuBar route={route} />
            <span className="spacer" />
            <NotificationBell />
          </div>
          <main className="content">{screen}</main>
        </div>
      ) : (
        <div className="shell">
          <Sidebar route={route} />
          <div className="main">
            <header className="topbar">
              <span className="topbar-brand brand-mark" aria-hidden>TR</span>
              <span className="topbar-brand brand-name">TradeRakshak&nbsp;<span className="muted" style={{ fontWeight: 500 }}>Strategy Builder</span></span>
              <span className="drawer-only"><MenuDrawer route={route} /></span>
              <span className="crumb">{TITLES[route.name]}</span>
              <span className="spacer" />
              <NotificationBell />
            </header>
            <div className="menubar-wrap"><MenuBar route={route} /></div>
            <main className="content" id="main">{screen}</main>
          </div>
        </div>
      )}
      <Toasts />
    </div>
  );
}
