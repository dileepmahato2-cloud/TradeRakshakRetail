// Optimisation jobs (spec Section 14): POST /api/sb/optimizations and friends.

import type { BacktestSettings, ValidationMessage } from '../../../src/types/backtest';
import type { Strategy } from '../../../src/types/strategy';
import { treeLookback } from '../../../src/core/conditions';
import { DEMO_CALENDAR } from '../demoData';
import { coverageReport, loadCandles, resolveRange } from '../marketData';
import {
  applyValues, combinationCount, listTunables, runOptimization, validateConfig,
  type OptimizeConfig, type OptimizeOutput, type Tunable,
} from '../../../src/engine/optimize';
import { api, ApiError, internal, PLAN_LIMITS } from './client';
import { events } from './events';
import { load, save } from './storage';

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

let jobs: OptimizationJob[] = load<OptimizationJob[]>('optimizations', []);
for (const j of jobs) if (j.status === 'QUEUED' || j.status === 'RUNNING') { j.status = 'FAILED'; j.error = 'Interrupted: the page was closed while it was running.'; }
const cancelled = new Set<string>();

function persist() {
  let keep = jobs.slice(0, PLAN_LIMITS.storedOptimizations);
  while (keep.length && !save('optimizations', keep)) keep = keep.slice(0, -1);
}

function update(job: OptimizationJob, patch: Partial<OptimizationJob>, type: 'opt.updated' | 'opt.completed' | 'opt.failed' = 'opt.updated') {
  Object.assign(job, patch);
  if (type !== 'opt.updated' || patch.status) persist();
  events.emit({ type, job: internal.clone(job) });
}

export const optimize = {
  /** Tunable parameters of a strategy's current version. */
  async tunables(strategyId: string): Promise<{ strategy: Strategy; versionNo: number; tunables: Tunable[] }> {
    const s = internal.findStrategy(strategyId);
    const v = internal.currentVersion(s);
    if (!v) throw new ApiError('Save the strategy as a version first.', 409);
    return internal.clone({ strategy: s, versionNo: v.versionNo, tunables: listTunables(v.definition) });
  },

  async start(strategyId: string, config: OptimizeConfig, settings: BacktestSettings): Promise<OptimizationJob> {
    await internal.delay(120);
    const s = internal.findStrategy(strategyId);
    const v = internal.currentVersion(s);
    if (!v) throw new ApiError('Save the strategy as a version first.', 409);
    if (jobs.some((j) => j.status === 'QUEUED' || j.status === 'RUNNING')) throw new ApiError('An optimisation is already running. Wait for it to finish or cancel it.', 429);
    const tunables = listTunables(v.definition);
    const errs = validateConfig(config, tunables);
    if (errs.length) throw new ApiError(errs[0], 422, errs.map((m) => ({ code: 'V30', level: 'error' as const, message: m })));
    const def = v.definition;
    const cov = coverageReport(def.setup, settings, Math.max(treeLookback(def.entry.long), treeLookback(def.entry.short)));
    if (!cov.runnable) throw new ApiError(cov.messages.find((m) => m.level === 'error')?.message ?? 'Data coverage check failed.', 422, cov.messages);
    const { from, to } = resolveRange(settings);
    const job: OptimizationJob = {
      id: `O${Date.now().toString(36).toUpperCase()}`, strategyId: s.id, strategyName: s.name, versionId: v.id, versionNo: v.versionNo,
      config: internal.clone(config), tunables: tunables.filter((t) => config.ranges.some((r) => r.key === t.key)),
      settings: internal.clone({ ...settings, timeframe: def.setup.timeframe }), from, to, combinations: combinationCount(config.ranges),
      status: 'QUEUED', progress: 0, createdAt: internal.now(), finishedAt: null, error: null,
      warnings: cov.messages.filter((m) => m.level === 'warning'), result: null,
    };
    jobs.unshift(job);
    persist();
    events.emit({ type: 'opt.updated', job: internal.clone(job) });
    void (async () => {
      await internal.delay(300);
      update(job, { status: 'RUNNING', progress: 1 });
      try {
        const result = await runOptimization({
          definition: def, settings: job.settings, data: loadCandles(cov.symbols.filter((x) => x.included).map((x) => x.symbol), to, def.setup.timeframe),
          calendar: DEMO_CALENDAR, from, to, config, tunables,
          onProgress: (p) => { if (p > job.progress) update(job, { progress: p }); },
          yieldFn: () => internal.delay(0),
          isCancelled: () => cancelled.has(job.id),
        });
        update(job, { status: 'COMPLETED', progress: 100, finishedAt: internal.now(), result }, 'opt.completed');
      } catch (e) {
        const c = cancelled.has(job.id);
        update(job, { status: c ? 'CANCELLED' : 'FAILED', finishedAt: internal.now(), error: c ? 'Cancelled by user.' : (e as Error).message }, 'opt.failed');
      } finally {
        cancelled.delete(job.id);
      }
    })();
    return internal.clone(job);
  },

  async cancel(id: string) { cancelled.add(id); },
  async list(): Promise<OptimizationJob[]> { return internal.clone(jobs.map((j) => ({ ...j, result: j.result ? { ...j.result, combos: [], windows: j.result.windows } : null }))); },
  async get(id: string): Promise<OptimizationJob> {
    const j = jobs.find((x) => x.id === id);
    if (!j) throw new ApiError('Optimisation not found. Only the latest 10 are kept.', 404);
    return internal.clone(j);
  },
  async remove(id: string) { jobs = jobs.filter((j) => j.id !== id); persist(); },

  /** Saves one combination as a NEW strategy; the original strategy and its versions are untouched. */
  async saveVariant(jobId: string, values: Record<string, number>): Promise<Strategy> {
    const j = jobs.find((x) => x.id === jobId);
    if (!j) throw new ApiError('Optimisation not found.', 404);
    const s = internal.findStrategy(j.strategyId);
    const { version } = await api.strategies.get(s.id);
    const base = version && version.id === j.versionId ? version.definition : null;
    if (!base) throw new ApiError(`v${j.versionNo} is no longer the current version; rerun the optimisation on the current version.`, 409);
    const def = applyValues(base, values);
    const label = j.tunables.map((t) => `${t.label.split(' in “')[0]} ${values[t.key]}`).join(', ');
    let name = `${s.name} – optimised`.slice(0, 70);
    for (let k = 2; (await api.strategies.list()).some((x) => x.name === name); k++) name = `${s.name} – optimised ${k}`.slice(0, 78);
    return api.strategies.create(
      { name, description: `Variant of “${s.name}” v${j.versionNo} from optimisation ${j.id}: ${label}.`.slice(0, 500), tags: [...new Set([...s.tags, 'Optimised'])].slice(0, 8) },
      def, { asDraft: false, changeNote: `From optimisation ${j.id}: ${label}`.slice(0, 200) },
    );
  },
};
