import { UrlMatcher } from '@angular/router';

const SCREENS = new Set(['strategies', 'create', 'backtest', 'runs', 'results', 'compare', 'optimize', 'paper']);

/**
 * /strategy-builder, /strategy-builder/<screen> and /strategy-builder/<screen>/<id> as ONE route, so moving between screens keeps the
 * module mounted instead of starting it again. Any other address under it (the removed scanner,
 * canvas and classic pages) is left to the redirects in app.routes.ts.
 */
export const strategyModuleMatcher: UrlMatcher = segments => {
  if (segments[0]?.path !== 'strategy-builder' || segments.length > 3) return null;
  if (segments.length === 1) return { consumed: segments };
  if (!SCREENS.has(segments[1].path)) return null;
  return { consumed: segments, posParams: { screen: segments[1], ...(segments[2] ? { id: segments[2] } : {}) } };
};

