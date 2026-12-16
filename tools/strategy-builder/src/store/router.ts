// Router with two modes:
//  - "hash"   (standalone page): routes live in location.hash, so links can be bookmarked.
//  - "memory" (embedded in a host app): routes live in memory and the host URL is never
//             touched, so the module cannot clash with the host's own router.

import { useEffect, useState } from 'react';

export type Route =
  | { name: 'strategies'; id?: string }
  | { name: 'create'; id?: string }
  | { name: 'backtest'; id?: string }
  | { name: 'runs' }
  | { name: 'results'; id: string }
  | { name: 'compare'; id?: string }
  | { name: 'optimize'; id?: string }
  | { name: 'paper'; id?: string };

export type RoutingMode = 'hash' | 'memory';

let mode: RoutingMode = 'hash';
let memoryHash = '#strategies';
const listeners = new Set<() => void>();
let onRouteChange: ((hash: string, replace?: boolean) => void) | undefined;

/** Called once by the module root. */
export function configureRouter(m: RoutingMode, initial?: string, onChange?: (hash: string, replace?: boolean) => void) {
  mode = m;
  onRouteChange = onChange;
  if (m === 'memory') memoryHash = initial ?? '#strategies';
  else if (initial && !window.location.hash) window.location.hash = initial;
}

export const routingMode = () => mode;
export const currentHash = () => (mode === 'memory' ? memoryHash : window.location.hash);

/**
 * Routes are plain hash names so they survive hosts that only pass "#name" through:
 * #strategies, #create, #create-<id>, #backtest-<id>, #results-<runId>, #runs, #optimize, #paper.
 * Legacy "#/create/<id>" links are still understood.
 */
export function parseHash(hash: string): Route {
  let raw = hash.replace(/^#\/?/, '');
  try { raw = decodeURIComponent(raw); } catch { /* keep as is */ }
  const cut = raw.search(/[-/]/);
  const head = cut < 0 ? raw : raw.slice(0, cut);
  const id = cut < 0 ? undefined : raw.slice(cut + 1).replace(/\/$/, '') || undefined;
  switch (head) {
    case 'create': return { name: 'create', id };
    case 'backtest': return { name: 'backtest', id };
    case 'runs': return { name: 'runs' };
    case 'results': return id ? { name: 'results', id } : { name: 'runs' };
    case 'compare': return { name: 'compare', id };
    case 'optimize': return { name: 'optimize', id };
    case 'paper': return { name: 'paper', id };
    case 'strategies': return { name: 'strategies', id };
    default: return { name: 'strategies' };
  }
}

function notify() {
  for (const fn of listeners) fn();
  onRouteChange?.(currentHash());
}

export const navigate = (href: string) => {
  if (mode === 'memory') {
    if (memoryHash !== href) { memoryHash = href; notify(); }
  } else if (window.location.hash !== href) {
    window.location.hash = href;
  }
  scrollModuleTop();
};

/** Changes the current route without adding a history entry or remounting the screen. */
export const replaceRoute = (href: string) => {
  if (mode === 'memory') {
    // The host's own address has to follow, or its menu thinks the previous screen is still open.
    if (memoryHash !== href) { memoryHash = href; onRouteChange?.(href, true); }
  } else if (window.location.hash !== href) history.replaceState(null, '', href);
};

let moduleRoot: HTMLElement | null = null;
export const setModuleRoot = (el: HTMLElement | null) => { moduleRoot = el; };
export function scrollModuleTop() {
  if (mode === 'hash') { window.scrollTo({ top: 0 }); return; }
  const top = moduleRoot?.getBoundingClientRect().top;
  if (top !== undefined && top < 0) moduleRoot?.scrollIntoView({ block: 'start' });
}

/** Current route plus a counter that changes on every navigation (used to remount screens). */
export function useRoute(): { route: Route; nonce: number } {
  const [state, setState] = useState(() => ({ route: parseHash(currentHash()), nonce: 0 }));
  useEffect(() => {
    const onChange = () => setState((s) => ({ route: parseHash(currentHash()), nonce: s.nonce + 1 }));
    listeners.add(onChange);
    const onHash = () => { if (mode === 'hash') { onChange(); onRouteChange?.(currentHash()); } };
    window.addEventListener('hashchange', onHash);
    return () => { listeners.delete(onChange); window.removeEventListener('hashchange', onHash); };
  }, []);
  return state;
}
