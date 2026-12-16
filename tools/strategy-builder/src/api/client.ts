// API client: every method is one endpoint of API.md. The work is done on the server.

import type { BacktestRun, BacktestSettings, CoverageReport, ValidationMessage } from '../types/backtest';
import type { IndicatorMeta } from '../types/catalog';
import type { Strategy, StrategyDefinition, StrategyMeta, StrategySetup, StrategyVersion } from '../types/strategy';
import { watchJobs } from './activity';
import { events } from './events';
import { ApiError, call, id } from './http';

export { ApiError };
export type RunSummary = Omit<BacktestRun, 'trades' | 'equity' | 'log'>;

/** Tells the lists on screen that a strategy changed. */
function changed(strategy: Strategy): Strategy { events.emit({ type: 'strategy.updated', strategy }); return strategy; }

const strategies = {
  list: () => call<Strategy[]>('GET', '/strategies'),
  get: (sid: string) => call<{ strategy: Strategy; version: StrategyVersion | null }>('GET', `/strategies/${id(sid)}`),
  validate: (meta: StrategyMeta, definition: StrategyDefinition) =>
    call<ValidationMessage[]>('POST', '/strategies/validate', { meta, definition }),

  /** With asDraft the definition is stored unchecked as a working copy. */
  create: async (meta: StrategyMeta, definition: StrategyDefinition, opts: { asDraft: boolean; changeNote?: string }) =>
    changed(await call<Strategy>('POST', '/strategies', { meta, definition, ...opts })),
  /** Autosave of the working copy. Never creates a version. */
  saveDraft: async (sid: string, meta: StrategyMeta, definition: StrategyDefinition) =>
    changed(await call<Strategy>('PUT', `/strategies/${id(sid)}/draft`, { meta, definition })),
  /** A new version when the definition changed. */
  saveVersion: async (sid: string, meta: StrategyMeta, definition: StrategyDefinition, changeNote: string) => {
    const r = await call<{ strategy: Strategy; version: StrategyVersion; created: boolean }>('PUT', `/strategies/${id(sid)}`, { meta, definition, changeNote });
    changed(r.strategy);
    return r;
  },
  duplicate: async (sid: string) => changed(await call<Strategy>('POST', `/strategies/${id(sid)}/duplicate`)),
  setWatched: async (sid: string, watched: boolean) => changed(await call<Strategy>('PUT', `/strategies/${id(sid)}/watched`, { watched })),
  setArchived: async (sid: string, archived: boolean) => changed(await call<Strategy>('PUT', `/strategies/${id(sid)}/archived`, { archived })),
  remove: (sid: string) => call<void>('DELETE', `/strategies/${id(sid)}`),
  versions: (sid: string) => call<StrategyVersion[]>('GET', `/strategies/${id(sid)}/versions`),
  restoreVersion: (sid: string, versionId: string) => call<StrategyVersion>('POST', `/strategies/${id(sid)}/versions/${id(versionId)}/restore`),
};

const data = {
  coverage: (_setup: StrategySetup, settings: BacktestSettings, definition: StrategyDefinition) =>
    call<CoverageReport>('POST', '/data/coverage', { definition, settings }),
  /** Stocks with stored prices whose symbol or name matches. */
  symbols: (q: string) => call<Array<{ symbol: string; name: string }>>('GET', `/data/symbols?q=${id(q)}`),
};

const backtests = {
  async start(strategyId: string, settings: BacktestSettings): Promise<BacktestRun> {
    const run = await call<BacktestRun>('POST', '/backtests', { strategyId, settings });
    events.emit({ type: 'run.updated', run });
    watchJobs();
    return run;
  },
  async cancel(runId: string): Promise<void> { await call('POST', `/backtests/${id(runId)}/cancel`); watchJobs(); },
  get: (runId: string) => call<BacktestRun>('GET', `/backtests/${id(runId)}`),
  list: (strategyId?: string) => call<RunSummary[]>('GET', `/backtests${strategyId ? `?strategyId=${id(strategyId)}` : ''}`),
  remove: (runId: string) => call<void>('DELETE', `/backtests/${id(runId)}`),
};

export const api = {
  catalog: { indicators: () => call<IndicatorMeta[]>('GET', '/catalog/indicators') },
  strategies,
  data,
  backtests,
};
