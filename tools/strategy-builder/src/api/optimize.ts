// Optimisation jobs (spec Section 14): /api/sb/optimizations.

import type { BacktestSettings, ValidationMessage } from '../types/backtest';
import type { Strategy } from '../types/strategy';
import type { OptimizeConfig, OptimizeOutput, Tunable } from '../engine/optimize';
import { watchJobs } from './activity';
import { events } from './events';
import { call, id } from './http';

export interface OptimizationJob {
  id: string;
  strategyId: string;
  strategyName: string;
  versionId: string;
  versionNo: number;
  config: OptimizeConfig;
  tunables: Tunable[];
  settings: BacktestSettings;
  from: string;
  to: string;
  combinations: number;
  status: 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';
  progress: number;
  createdAt: string;
  finishedAt: string | null;
  error: string | null;
  warnings: ValidationMessage[];
  result: OptimizeOutput | null;
}

export const optimize = {
  /** Tunable parameters of a strategy's current version. */
  tunables: (strategyId: string) =>
    call<{ strategy: Strategy; versionNo: number; tunables: Tunable[] }>('GET', `/strategies/${id(strategyId)}/tunables`),

  async start(strategyId: string, config: OptimizeConfig, settings: BacktestSettings): Promise<OptimizationJob> {
    const job = await call<OptimizationJob>('POST', '/optimizations', { strategyId, config, settings });
    events.emit({ type: 'opt.updated', job });
    watchJobs();
    return job;
  },
  async cancel(jobId: string): Promise<void> { await call('POST', `/optimizations/${id(jobId)}/cancel`); watchJobs(); },
  list: () => call<OptimizationJob[]>('GET', '/optimizations'),
  get: (jobId: string) => call<OptimizationJob>('GET', `/optimizations/${id(jobId)}`),
  remove: (jobId: string) => call<void>('DELETE', `/optimizations/${id(jobId)}`),

  /** Saves one combination as a NEW strategy; the original strategy and its versions are untouched. */
  async saveVariant(jobId: string, values: Record<string, number>): Promise<Strategy> {
    const strategy = await call<Strategy>('POST', `/optimizations/${id(jobId)}/variants`, { values });
    events.emit({ type: 'strategy.updated', strategy });
    return strategy;
  },
};
