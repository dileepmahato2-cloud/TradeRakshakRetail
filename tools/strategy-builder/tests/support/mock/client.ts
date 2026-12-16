// API client. Method names follow the endpoint contract in the functional spec (Section 8):
//   GET  /api/sb/catalog/indicators          -> catalog.indicators()
//   POST /api/sb/strategies/validate         -> strategies.validate()
//   GET/POST /api/sb/strategies              -> strategies.list() / create()
//   GET/PUT/DELETE /api/sb/strategies/{id}   -> get() / saveVersion() / remove()
//   POST /api/sb/strategies/{id}/duplicate   -> duplicate()
//   GET  /api/sb/strategies/{id}/versions    -> versions()
//   POST /api/sb/data/coverage               -> data.coverage()
//   POST /api/sb/backtests                   -> backtests.start()
//   GET  /api/sb/backtests/{runId}[/trades]  -> backtests.get() / trades()
// This implementation runs in the browser against demo data so the UI can be used
// without a server. Swap the bodies for fetch() calls when the backend is ready.

import type { BacktestRun, BacktestSettings, CoverageReport, ValidationMessage } from '../../../src/types/backtest';
import type { IndicatorMeta } from '../../../src/types/catalog';
import type {
  Strategy, StrategyDefinition, StrategyMeta, StrategySetup, StrategyVersion,
} from '../../../src/types/strategy';
import { cloneWithNewIds, makeId, treeLookback } from '../../../src/core/conditions';
import { catalogMeta } from '../../../src/core/indicators';
import { hasErrors, validateDefinition, validateMeta, validateSettings } from '../../../src/core/validation';
import { DEMO_CALENDAR } from '../demoData';
import { coverageReport, loadCandles, resolveRange } from '../marketData';
import { runBacktest } from '../../../src/engine/backtest';
import { events } from './events';
import { load, save } from './storage';

export const CURRENT_USER = { id: 'demo-user', name: 'Demo trader', plan: 'Pro' as const };
export const PLAN_LIMITS = { concurrentBacktests: 2, storedRuns: 25, optimizationCombos: 200, storedOptimizations: 10, activePaperSessions: 3 };

export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly details: ValidationMessage[] = []) {
    super(message);
  }
}

const delay = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
const now = () => new Date().toISOString();
const clone = <T,>(x: T): T => JSON.parse(JSON.stringify(x)) as T;

// ------------------------------------------------------------------ persistence

interface Db { strategies: Strategy[]; versions: StrategyVersion[]; runs: BacktestRun[] }

const db: Db = {
  strategies: load<Strategy[]>('strategies', []),
  versions: load<StrategyVersion[]>('versions', []),
  runs: load<BacktestRun[]>('runs', []),
};

// Runs interrupted by a page reload cannot resume in the browser demo.
for (const r of db.runs) {
  if (r.status === 'QUEUED' || r.status === 'RUNNING') { r.status = 'FAILED'; r.error = 'Interrupted: the page was closed while the run was in progress.'; }
}

function persist(part: keyof Db) {
  if (part !== 'runs') { save(part, db[part]); return; }
  // Keep the newest runs that fit in storage.
  let keep = db.runs.slice(0, PLAN_LIMITS.storedRuns);
  while (keep.length && !save('runs', keep)) keep = keep.slice(0, -1);
}

const findStrategy = (id: string): Strategy => {
  const s = db.strategies.find((x) => x.id === id && x.userId === CURRENT_USER.id);
  if (!s) throw new ApiError('Strategy not found.', 404);
  return s;
};

const touch = (s: Strategy) => { s.updatedAt = now(); persist('strategies'); events.emit({ type: 'strategy.updated', strategy: clone(s) }); };

function assertValid(meta: StrategyMeta, def: StrategyDefinition) {
  const msgs = [...validateMeta(meta), ...validateDefinition(def)];
  if (hasErrors(msgs)) throw new ApiError('The strategy has validation errors.', 422, msgs);
}

function assertUniqueName(name: string, exceptId?: string) {
  const n = name.trim().toLowerCase();
  if (db.strategies.some((s) => s.id !== exceptId && s.status !== 'ARCHIVED' && s.name.trim().toLowerCase() === n)) {
    throw new ApiError(`You already have a strategy named "${name.trim()}".`, 409,
      [{ code: 'V13', level: 'error', message: 'Strategy name must be unique.', path: 'meta.name' }]);
  }
}

// ------------------------------------------------------------------ strategies

const strategies = {
  async list(): Promise<Strategy[]> {
    await delay(80);
    return clone(db.strategies.filter((s) => s.userId === CURRENT_USER.id)
      .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)));
  },

  async get(id: string): Promise<{ strategy: Strategy; version: StrategyVersion | null }> {
    await delay(60);
    const s = findStrategy(id);
    const v = db.versions.find((x) => x.id === s.currentVersionId) ?? null;
    return clone({ strategy: s, version: v });
  },

  async validate(meta: StrategyMeta, def: StrategyDefinition): Promise<ValidationMessage[]> {
    return [...validateMeta(meta), ...validateDefinition(def)];
  },

  /** Creates a strategy. With asDraft the definition is stored unvalidated as a working copy. */
  async create(meta: StrategyMeta, def: StrategyDefinition, opts: { asDraft: boolean; changeNote?: string }): Promise<Strategy> {
    await delay(150);
    const errors = validateMeta(meta);
    if (hasErrors(errors)) throw new ApiError('Give the strategy a name before saving.', 422, errors);
    assertUniqueName(meta.name);
    if (!opts.asDraft) assertValid(meta, def);
    const s: Strategy = {
      id: makeId(), userId: CURRENT_USER.id, ...meta, name: meta.name.trim(),
      status: 'DRAFT', currentVersionId: null, currentVersionNo: 0,
      draft: opts.asDraft ? clone(def) : null, lastBacktest: null, createdAt: now(), updatedAt: now(),
    };
    db.strategies.push(s);
    if (!opts.asDraft) addVersion(s, meta, def, opts.changeNote ?? 'Initial version');
    touch(s);
    return clone(s);
  },

  /** Autosave of the working copy. Never creates a version. */
  async saveDraft(id: string, meta: StrategyMeta, def: StrategyDefinition): Promise<Strategy> {
    await delay(40);
    const s = findStrategy(id);
    Object.assign(s, { name: meta.name.trim() || s.name, description: meta.description, tags: meta.tags, draft: clone(def) });
    touch(s);
    return clone(s);
  },

  /** PUT /strategies/{id}: validates and stores a new immutable version when the definition changed. */
  async saveVersion(id: string, meta: StrategyMeta, def: StrategyDefinition, changeNote: string): Promise<{ strategy: Strategy; version: StrategyVersion; created: boolean }> {
    await delay(150);
    const s = findStrategy(id);
    assertUniqueName(meta.name, id);
    assertValid(meta, def);
    const cur = db.versions.find((v) => v.id === s.currentVersionId);
    Object.assign(s, { name: meta.name.trim(), description: meta.description, tags: meta.tags, draft: null });
    if (cur && JSON.stringify(cur.definition) === JSON.stringify(def) && JSON.stringify(cur.meta) === JSON.stringify(meta)) {
      touch(s);
      return clone({ strategy: s, version: cur, created: false });
    }
    const v = addVersion(s, meta, def, changeNote);
    touch(s);
    return clone({ strategy: s, version: v, created: true });
  },

  async duplicate(id: string): Promise<Strategy> {
    await delay(120);
    const src = findStrategy(id);
    const v = db.versions.find((x) => x.id === src.currentVersionId);
    const def = clone(src.draft ?? v?.definition);
    if (!def) throw new ApiError('Nothing to duplicate yet.', 400);
    def.entry.long = cloneWithNewIds(def.entry.long);
    def.entry.short = cloneWithNewIds(def.entry.short);
    let name = `Copy of ${src.name}`.slice(0, 80);
    for (let k = 2; db.strategies.some((s) => s.name === name); k++) name = `Copy ${k} of ${src.name}`.slice(0, 80);
    const meta = { name, description: src.description, tags: [...src.tags] };
    const s: Strategy = {
      id: makeId(), userId: CURRENT_USER.id, ...meta, status: 'DRAFT', currentVersionId: null, currentVersionNo: 0,
      draft: null, lastBacktest: null, createdAt: now(), updatedAt: now(),
    };
    db.strategies.push(s);
    if (v || !hasErrors(validateDefinition(def))) addVersion(s, meta, def, `Duplicated from "${src.name}"`);
    else s.draft = def;
    touch(s);
    return clone(s);
  },

  async setWatched(id: string, watched: boolean): Promise<Strategy> {
    const s = findStrategy(id);
    s.watched = watched;
    persist('strategies');
    events.emit({ type: 'strategy.updated', strategy: clone(s) });
    return clone(s);
  },

  async setArchived(id: string, archived: boolean): Promise<Strategy> {
    await delay(80);
    const s = findStrategy(id);
    if (archived && s.status === 'PAPER') throw new ApiError('Stop its paper-trading session before archiving.', 409);
    if (archived) s.status = 'ARCHIVED';
    else s.status = s.lastBacktest ? 'BACKTESTED' : s.currentVersionId ? 'SAVED' : 'DRAFT';
    touch(s);
    return clone(s);
  },

  /** Only drafts can be deleted; other strategies must be archived first (spec Section 5). */
  async remove(id: string): Promise<void> {
    await delay(80);
    const s = findStrategy(id);
    if (s.status !== 'DRAFT' && s.status !== 'ARCHIVED') throw new ApiError('Archive the strategy before deleting it.', 409);
    db.strategies = db.strategies.filter((x) => x.id !== id);
    db.versions = db.versions.filter((x) => x.strategyId !== id);
    db.runs = db.runs.filter((x) => x.strategyId !== id);
    persist('strategies'); persist('versions'); persist('runs');
  },

  async versions(id: string): Promise<StrategyVersion[]> {
    await delay(60);
    findStrategy(id);
    return clone(db.versions.filter((v) => v.strategyId === id).sort((a, b) => b.versionNo - a.versionNo));
  },

  async restoreVersion(id: string, versionId: string): Promise<StrategyVersion> {
    await delay(100);
    const s = findStrategy(id);
    const v = db.versions.find((x) => x.id === versionId && x.strategyId === id);
    if (!v) throw new ApiError('Version not found.', 404);
    const nv = addVersion(s, v.meta, v.definition, `Restored from v${v.versionNo}`);
    Object.assign(s, v.meta, { draft: null });
    touch(s);
    return clone(nv);
  },
};

function addVersion(s: Strategy, meta: StrategyMeta, def: StrategyDefinition, changeNote: string): StrategyVersion {
  const v: StrategyVersion = {
    id: makeId(), strategyId: s.id, versionNo: s.currentVersionNo + 1, definition: clone(def),
    meta: clone({ ...meta, name: meta.name.trim() }), changeNote: changeNote.trim() || `Version ${s.currentVersionNo + 1}`, createdAt: now(),
  };
  db.versions.push(v);
  s.currentVersionId = v.id;
  s.currentVersionNo = v.versionNo;
  if (s.status === 'DRAFT') s.status = 'SAVED';
  persist('versions');
  return v;
}

// ------------------------------------------------------------------ data

const data = {
  async coverage(setup: StrategySetup, settings: BacktestSettings, def?: StrategyDefinition): Promise<CoverageReport> {
    await delay(120);
    const lookback = def ? Math.max(treeLookback(def.entry.long), treeLookback(def.entry.short)) : 50;
    return coverageReport(setup, settings, lookback);
  },
};

// ------------------------------------------------------------------ backtests (job orchestrator)

const cancelled = new Set<string>();

function updateRun(run: BacktestRun, patch: Partial<BacktestRun>, event: 'run.updated' | 'run.completed' | 'run.failed' = 'run.updated') {
  Object.assign(run, patch);
  if (event !== 'run.updated' || patch.status) persist('runs');
  events.emit({ type: event, run: clone(run) });
}

async function execute(run: BacktestRun, def: StrategyDefinition) {
  await delay(400);
  if (cancelled.has(run.id)) { updateRun(run, { status: 'CANCELLED', finishedAt: now() }, 'run.failed'); return; }
  updateRun(run, { status: 'RUNNING', startedAt: now(), progress: 1 });
  try {
    const out = await runBacktest({
      definition: def,
      versionNo: run.versionNo,
      settings: run.settings,
      data: loadCandles(run.symbolsTested, run.to, def.setup.timeframe),
      calendar: DEMO_CALENDAR,
      from: run.from,
      to: run.to,
      onProgress: (p) => { if (p > run.progress) updateRun(run, { progress: p }); },
      yieldFn: () => delay(30),
      isCancelled: () => cancelled.has(run.id),
    });
    updateRun(run, {
      status: 'COMPLETED', progress: 100, finishedAt: now(), metrics: out.metrics, trades: out.trades,
      equity: out.equity, warnings: [...run.warnings, ...out.warnings], log: out.log.slice(0, 500),
    }, 'run.completed');
    const s = db.strategies.find((x) => x.id === run.strategyId);
    if (s) {
      if (s.status === 'SAVED' || s.status === 'DRAFT') s.status = 'BACKTESTED';
      s.lastBacktest = { runId: run.id, netReturnPct: out.metrics.totalReturnPct, maxDrawdownPct: out.metrics.maxDrawdownPct, finishedAt: run.finishedAt! };
      touch(s);
    }
  } catch (e) {
    const wasCancelled = cancelled.has(run.id);
    updateRun(run, {
      status: wasCancelled ? 'CANCELLED' : 'FAILED', finishedAt: now(),
      error: wasCancelled ? 'Cancelled by user.' : (e as Error).message || 'Calculation error',
    }, 'run.failed');
  } finally {
    cancelled.delete(run.id);
  }
}

const backtests = {
  async start(strategyId: string, settings: BacktestSettings): Promise<BacktestRun> {
    await delay(150);
    const s = findStrategy(strategyId);
    const v = db.versions.find((x) => x.id === s.currentVersionId);
    if (!v) throw new ApiError('Save the strategy before running a backtest.', 409);
    if (s.status === 'ARCHIVED') throw new ApiError('Archived strategies cannot be backtested. Restore it first.', 409);
    const active = db.runs.filter((r) => r.status === 'QUEUED' || r.status === 'RUNNING').length;
    if (active >= PLAN_LIMITS.concurrentBacktests) {
      throw new ApiError(`Your plan allows ${PLAN_LIMITS.concurrentBacktests} backtests at a time. Wait for one to finish.`, 429);
    }
    const def = v.definition;
    const settingsMsgs = validateSettings(settings, def);
    if (hasErrors(settingsMsgs)) throw new ApiError('Fix the backtest settings first.', 422, settingsMsgs);
    const cov = coverageReport(def.setup, settings, Math.max(treeLookback(def.entry.long), treeLookback(def.entry.short)));
    if (!cov.runnable) throw new ApiError(cov.messages.find((m) => m.level === 'error')?.message ?? 'Data coverage check failed.', 422, cov.messages);
    const { from, to } = resolveRange(settings);
    const run: BacktestRun = {
      id: `R${Date.now().toString(36).toUpperCase()}`, strategyId: s.id, strategyName: s.name, versionId: v.id, versionNo: v.versionNo,
      settings: clone({ ...settings, timeframe: def.setup.timeframe }), snapshotId: cov.snapshotId, dataSource: cov.dataSource,
      from, to, status: 'QUEUED', progress: 0, createdAt: now(), startedAt: null, finishedAt: null,
      metrics: null, equity: [], trades: [], warnings: [...settingsMsgs, ...cov.messages.filter((m) => m.level === 'warning')],
      log: [], error: null, symbolsTested: cov.symbols.filter((x) => x.included).map((x) => x.symbol),
    };
    db.runs.unshift(run);
    persist('runs');
    events.emit({ type: 'run.updated', run: clone(run) });
    void execute(run, def);
    return clone(run);
  },

  async cancel(runId: string): Promise<void> {
    const r = db.runs.find((x) => x.id === runId);
    if (r && (r.status === 'QUEUED' || r.status === 'RUNNING')) cancelled.add(runId);
  },

  async get(runId: string): Promise<BacktestRun> {
    await delay(40);
    const r = db.runs.find((x) => x.id === runId);
    if (!r) throw new ApiError('Backtest run not found. Older runs are removed after 25 runs.', 404);
    return clone(r);
  },

  async list(strategyId?: string): Promise<Array<Omit<BacktestRun, 'trades' | 'equity' | 'log'>>> {
    await delay(60);
    return db.runs
      .filter((r) => !strategyId || r.strategyId === strategyId)
      .map(({ trades: _t, equity: _e, log: _l, ...rest }) => clone(rest));
  },

  async remove(runId: string): Promise<void> {
    db.runs = db.runs.filter((r) => r.id !== runId);
    persist('runs');
  },
};

export const api = {
  catalog: { async indicators(): Promise<IndicatorMeta[]> { await delay(50); return catalogMeta(); } },
  strategies,
  data,
  backtests,
};

export type RunSummary = Awaited<ReturnType<typeof backtests.list>>[number];

/** Shared helpers for the Phase 3 job modules (optimisation, paper trading). Not part of the public API. */
export const internal = {
  findStrategy,
  touch,
  currentVersion: (s: Strategy) => db.versions.find((v) => v.id === s.currentVersionId) ?? null,
  completedRunsFor: (versionId: string) => db.runs.filter((r) => r.versionId === versionId && r.status === 'COMPLETED'),
  clone,
  now,
  delay,
};
