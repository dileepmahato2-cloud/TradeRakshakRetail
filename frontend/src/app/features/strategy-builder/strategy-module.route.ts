import { inject } from '@angular/core';
import { CanMatchFn, UrlMatcher } from '@angular/router';
import { map } from 'rxjs';
import { AccessService } from '../../core/services/access.service';

const SCREENS = new Set(['strategies', 'create', 'backtest', 'runs', 'results', 'compare', 'optimize', 'paper']);

/**
 * /strategy-builder, /strategy-builder/<screen> and /strategy-builder/<screen>/<id> as ONE route, so moving between screens keeps the
 * module mounted instead of starting it again. Any other address under it (scanner, canvas, classic)
 * is left to the routes that own it.
 */
export const strategyModuleMatcher: UrlMatcher = segments => {
  if (segments[0]?.path !== 'strategy-builder' || segments.length > 3) return null;
  if (segments.length === 1) return { consumed: segments };
  if (!SCREENS.has(segments[1].path)) return null;
  return { consumed: segments, posParams: { screen: segments[1], ...(segments[2] ? { id: segments[2] } : {}) } };
};

/** On only while the server says so. Off, or with no answer, the addresses mean what they always did. */
export const strategyModuleOn: CanMatchFn = () =>
  inject(AccessService).ready().pipe(map(a => a?.features?.['strategy_builder_v2'] === true));
