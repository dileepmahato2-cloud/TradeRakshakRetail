// Parameter optimisation and validation (spec Section 14, LLD module engine.optimize).
// - The user picks up to 3 tunable parameters and a range for each.
// - "split": every combination runs on an in-sample period and an out-of-sample period.
// - "walkforward": anchored windows; each window picks the best combination on its training
//   period and tests it, unseen, on the next period.
// Results are ranked on several metrics, never on net profit alone, and flagged for
// small samples and likely overfitting. The original strategy is never modified.

import type { BacktestSettings, Candle, Metrics } from '../types/backtest';
import type { GroupNode, Operand, StrategyDefinition, TreeNode } from '../types/strategy';
import { conditionText, operandLabel, SymbolContext } from '../core/conditions';
import { getIndicator } from '../core/indicators';
import { DAY_MS, isoToTs, tsToIso, type TradingCalendar } from '../core/timeframes';
import { runBacktest } from './backtest';

export interface Tunable {
  key: string;
  label: string;
  group: string;
  current: number;
  min: number;
  max: number;
  step: number;
  integer: boolean;
}

export interface TunableRange { key: string; from: number; to: number; step: number }

export type RankMetric = 'score' | 'oosReturn' | 'oosProfitFactor' | 'oosDrawdown' | 'isReturn';

export interface OptimizeConfig {
  ranges: TunableRange[];
  mode: 'split' | 'walkforward';
  /** In-sample share of the period for "split" mode, in %. */
  splitPct: number;
  /** Number of test windows for walk-forward. */
  windows: number;
  rankBy: RankMetric;
  minTrades: number;
}

export interface ComboMetrics {
  trades: number;
  returnPct: number;
  profitFactor: number | null;
  winRatePct: number;
  maxDrawdownPct: number;
  expectancy: number;
}

export interface ComboResult {
  id: number;
  values: Record<string, number>;
  is: ComboMetrics;
  oos: ComboMetrics;
  score: number;
  flags: Array<'small_sample' | 'overfit' | 'losing_oos'>;
  isOriginal: boolean;
}

export interface WalkWindow {
  index: number;
  trainFrom: string;
  trainTo: string;
  testFrom: string;
  testTo: string;
  chosen: Record<string, number> | null;
  train: ComboMetrics | null;
  test: ComboMetrics | null;
}

export interface OptimizeOutput {
  combos: ComboResult[];
  windows: WalkWindow[];
  isRange: { from: string; to: string };
  oosRange: { from: string; to: string };
  summary: {
    combinations: number;
    flaggedOverfit: number;
    flaggedSmall: number;
    walkForwardReturnPct: number | null;
    walkForwardEfficiency: number | null;
  };
}

export const MAX_COMBINATIONS = 200;
export const MAX_PARAMS = 3;
export const MAX_VALUES_PER_PARAM = 25;

// ------------------------------------------------------------------ tunables

const round = (x: number, step: number) => {
  const d = Math.max(0, (String(step).split('.')[1] ?? '').length);
  return Number(x.toFixed(d));
};

/** Closest "round" step (1, 2, 5, 10, 20, 25, 50…) to a raw step size. */
function niceStep(raw: number): number {
  const steps = [1, 2, 5, 10, 20, 25, 50, 100];
  return steps.reduce((best, s) => (Math.abs(s - raw) < Math.abs(best - raw) ? s : best), 1);
}

function walkTree(g: GroupNode, prefix: string, group: string, out: Tunable[]) {
  const visit = (n: TreeNode) => {
    if (n.type === 'group') { n.items.forEach(visit); return; }
    const where = conditionText(n, n.tf);
    const sides: Array<['left' | 'right' | 'right2', Operand | undefined]> = [['left', n.left], ['right', n.right], ['right2', n.right2]];
    for (const [side, op] of sides) {
      if (!op) continue;
      const base = `${prefix}/${n.id}/${side}`;
      if (op.kind === 'value' && op.value !== undefined && Number.isFinite(op.value)) {
        const v = op.value;
        const span = Math.max(Math.abs(v) * 0.5, 5);
        out.push({ key: `${base}/value`, label: `Value ${v} in “${where}”`, group, current: v, min: v - span * 4, max: v + span * 4, step: Math.abs(v) >= 20 ? 5 : 1, integer: false });
      }
      if (op.kind === 'indicator') {
        const d = getIndicator(op.id);
        for (const p of d?.params ?? []) {
          const v = op.params?.[p.key] ?? p.default;
          out.push({ key: `${base}/params/${p.key}`, label: `${operandLabel(op)} ${p.label.toLowerCase()} in “${where}”`, group, current: v, min: p.min, max: p.max, step: p.step >= 1 ? niceStep(v / 4) : p.step * 5, integer: p.step >= 1 });
        }
      }
    }
  };
  g.items.forEach(visit);
}

/** Every number in a strategy that the optimiser can vary. */
export function listTunables(def: StrategyDefinition): Tunable[] {
  const out: Tunable[] = [];
  if (def.setup.direction !== 'SHORT') walkTree(def.entry.long, 'entry.long', 'Long entry', out);
  if (def.setup.direction !== 'LONG') walkTree(def.entry.short, 'entry.short', 'Short entry', out);
  walkTree(def.exit.indicatorExitLong, 'exit.indicatorExitLong', 'Long indicator exit', out);
  walkTree(def.exit.indicatorExitShort, 'exit.indicatorExitShort', 'Short indicator exit', out);
  const x = def.exit;
  const unit = (t: string) => (t === 'pct' ? '%' : t === 'atr' ? '× ATR' : '₹');
  if (x.stopLoss) out.push({ key: 'exit.stopLoss.value', label: `Stop-loss (${unit(x.stopLoss.type)})`, group: 'Exits', current: x.stopLoss.value, min: 0.1, max: x.stopLoss.type === 'price' ? 1e7 : 50, step: x.stopLoss.type === 'pct' ? 0.5 : 0.5, integer: false });
  if (x.target) out.push({ key: 'exit.target.value', label: `Target (${unit(x.target.type)})`, group: 'Exits', current: x.target.value, min: 0.1, max: x.target.type === 'price' ? 1e7 : 100, step: 1, integer: false });
  if (x.trailing) out.push({ key: 'exit.trailing.value', label: `Trailing distance (${unit(x.trailing.type)})`, group: 'Exits', current: x.trailing.value, min: 0.1, max: 50, step: 0.5, integer: false });
  if (x.maxHoldBars) out.push({ key: 'exit.maxHoldBars', label: 'Max holding period (bars)', group: 'Exits', current: x.maxHoldBars, min: 1, max: 500, step: 5, integer: true });
  return out;
}

/** Default range for a tunable: a few steps either side of the current value. */
export function defaultRange(t: Tunable): TunableRange {
  const from = Math.max(t.min, t.current - 2 * t.step);
  const to = Math.min(t.max, t.current + 2 * t.step);
  return { key: t.key, from: round(from, t.step), to: round(to, t.step), step: t.step };
}

export function rangeValues(r: TunableRange): number[] {
  if (!(r.step > 0) || !Number.isFinite(r.from) || !Number.isFinite(r.to) || r.to < r.from) return [];
  const out: number[] = [];
  for (let v = r.from, k = 0; v <= r.to + 1e-9 && k <= MAX_VALUES_PER_PARAM; v += r.step, k++) out.push(round(v, r.step));
  return out;
}

export function combinationCount(ranges: TunableRange[]): number {
  return ranges.reduce((a, r) => a * Math.max(0, rangeValues(r).length), ranges.length ? 1 : 0);
}

export function validateConfig(cfg: OptimizeConfig, tunables: Tunable[]): string[] {
  const errs: string[] = [];
  if (!cfg.ranges.length) errs.push('Pick at least one parameter to vary.');
  if (cfg.ranges.length > MAX_PARAMS) errs.push(`Pick at most ${MAX_PARAMS} parameters.`);
  for (const r of cfg.ranges) {
    const t = tunables.find((x) => x.key === r.key);
    if (!t) { errs.push('A selected parameter no longer exists in this version.'); continue; }
    const vals = rangeValues(r);
    if (!vals.length) errs.push(`${t.label}: “to” must be at or above “from”, with a step above 0.`);
    if (vals.length > MAX_VALUES_PER_PARAM) errs.push(`${t.label}: at most ${MAX_VALUES_PER_PARAM} values per parameter.`);
    if (vals.some((v) => v < t.min || v > t.max)) errs.push(`${t.label}: values must stay between ${t.min} and ${t.max}.`);
    if (t.integer && vals.some((v) => !Number.isInteger(v))) errs.push(`${t.label}: use whole numbers.`);
  }
  const n = combinationCount(cfg.ranges);
  if (n > MAX_COMBINATIONS) errs.push(`${n} combinations is above the limit of ${MAX_COMBINATIONS}. Narrow a range or use a larger step.`);
  if (cfg.mode === 'split' && (cfg.splitPct < 50 || cfg.splitPct > 90)) errs.push('In-sample share must be 50–90%.');
  if (cfg.mode === 'walkforward' && (cfg.windows < 2 || cfg.windows > 6)) errs.push('Walk-forward needs 2–6 windows.');
  if (cfg.mode === 'walkforward' && n * cfg.windows > 600) errs.push(`Walk-forward would run ${n * cfg.windows} backtests; keep combinations × windows at 600 or less.`);
  return errs;
}

/** Copy of the definition with the given values applied. */
export function applyValues(def: StrategyDefinition, values: Record<string, number>): StrategyDefinition {
  const d: StrategyDefinition = JSON.parse(JSON.stringify(def));
  for (const [key, v] of Object.entries(values)) {
    if (key === 'exit.stopLoss.value' && d.exit.stopLoss) d.exit.stopLoss.value = v;
    else if (key === 'exit.target.value' && d.exit.target) d.exit.target.value = v;
    else if (key === 'exit.trailing.value' && d.exit.trailing) d.exit.trailing.value = v;
    else if (key === 'exit.maxHoldBars') d.exit.maxHoldBars = Math.round(v);
    else {
      const [root, nodeId, side, field, param] = key.split('/');
      const tree = root === 'entry.long' ? d.entry.long : root === 'entry.short' ? d.entry.short
        : root === 'exit.indicatorExitLong' ? d.exit.indicatorExitLong : d.exit.indicatorExitShort;
      const find = (g: GroupNode): TreeNode | undefined => {
        for (const it of g.items) {
          if (it.id === nodeId) return it;
          if (it.type === 'group') { const r = find(it); if (r) return r; }
        }
        return undefined;
      };
      const node = find(tree);
      if (!node || node.type !== 'condition') continue;
      const op = node[side as 'left' | 'right' | 'right2'];
      if (!op) continue;
      if (field === 'value') op.value = v;
      else if (field === 'params' && param) op.params = { ...(op.params ?? {}), [param]: v };
    }
  }
  return d;
}

// ------------------------------------------------------------------ running

const pick = (m: Metrics): ComboMetrics => ({
  trades: m.trades, returnPct: m.totalReturnPct, profitFactor: m.profitFactor, winRatePct: m.winRatePct,
  maxDrawdownPct: m.maxDrawdownPct, expectancy: m.expectancy,
});

function splitRange(from: string, to: string, pct: number): { is: { from: string; to: string }; oos: { from: string; to: string } } {
  const a = isoToTs(from); const b = isoToTs(to);
  const cut = a + Math.round(((b - a) * pct) / 100 / DAY_MS) * DAY_MS;
  return { is: { from, to: tsToIso(cut) }, oos: { from: tsToIso(cut + DAY_MS), to } };
}

function anchoredWindows(from: string, to: string, k: number): Array<{ trainFrom: string; trainTo: string; testFrom: string; testTo: string }> {
  const a = isoToTs(from); const b = isoToTs(to);
  const part = Math.floor((b - a) / DAY_MS / (k + 1));
  const at = (i: number) => a + i * part * DAY_MS;
  return Array.from({ length: k }, (_, i) => ({
    trainFrom: from, trainTo: tsToIso(at(i + 1) - DAY_MS), testFrom: tsToIso(at(i + 1)), testTo: i === k - 1 ? to : tsToIso(at(i + 2) - DAY_MS),
  }));
}

function cartesian(ranges: TunableRange[]): Array<Record<string, number>> {
  let out: Array<Record<string, number>> = [{}];
  for (const r of ranges) {
    const vals = rangeValues(r);
    out = out.flatMap((o) => vals.map((v) => ({ ...o, [r.key]: v })));
  }
  return out;
}

const annualise = (retPct: number, from: string, to: string) => {
  const years = Math.max(1 / 52, (isoToTs(to) - isoToTs(from)) / DAY_MS / 365);
  return (Math.pow(1 + retPct / 100, 1 / years) - 1) * 100;
};

/** Average rank across four metrics (lower is better): OOS return, OOS profit factor, OOS drawdown, IS→OOS stability. */
function rankScores(rows: ComboResult[], isR: { from: string; to: string }, oosR: { from: string; to: string }) {
  const rankBy = (val: (r: ComboResult) => number, asc: boolean) => {
    const sorted = [...rows].sort((x, y) => (asc ? val(x) - val(y) : val(y) - val(x)));
    const m = new Map<number, number>();
    sorted.forEach((r, i) => m.set(r.id, i + 1));
    return m;
  };
  const a = rankBy((r) => r.oos.returnPct, false);
  const b = rankBy((r) => r.oos.profitFactor ?? 0, false);
  const c = rankBy((r) => r.oos.maxDrawdownPct, true);
  const d = rankBy((r) => Math.abs(annualise(r.is.returnPct, isR.from, isR.to) - annualise(r.oos.returnPct, oosR.from, oosR.to)), true);
  for (const r of rows) r.score = (a.get(r.id)! + b.get(r.id)! + c.get(r.id)! + d.get(r.id)!) / 4;
}

export function sortCombos(rows: ComboResult[], by: RankMetric, minTrades: number): ComboResult[] {
  const eligible = (r: ComboResult) => (r.is.trades >= minTrades && r.oos.trades >= Math.max(1, Math.floor(minTrades / 3)) ? 0 : 1);
  const key: Record<RankMetric, (r: ComboResult) => number> = {
    score: (r) => r.score,
    oosReturn: (r) => -r.oos.returnPct,
    oosProfitFactor: (r) => -(r.oos.profitFactor ?? 0),
    oosDrawdown: (r) => r.oos.maxDrawdownPct,
    isReturn: (r) => -r.is.returnPct,
  };
  return [...rows].sort((x, y) => eligible(x) - eligible(y) || key[by](x) - key[by](y) || x.id - y.id);
}

export interface OptimizeInput {
  definition: StrategyDefinition;
  settings: BacktestSettings;
  data: Map<string, Candle[]>;
  calendar: TradingCalendar;
  from: string;
  to: string;
  config: OptimizeConfig;
  tunables: Tunable[];
  onProgress?: (pct: number) => void;
  yieldFn?: () => Promise<void>;
  isCancelled?: () => boolean;
}

export async function runOptimization(input: OptimizeInput): Promise<OptimizeOutput> {
  const { definition, settings, data, calendar, config } = input;
  const cache = new Map<string, SymbolContext>();
  const combos = cartesian(config.ranges);
  const current = Object.fromEntries(config.ranges.map((r) => [r.key, input.tunables.find((t) => t.key === r.key)?.current ?? NaN]));
  const isOriginal = (v: Record<string, number>) => Object.entries(v).every(([k, x]) => Math.abs(x - current[k]) < 1e-9);
  const run = async (values: Record<string, number>, from: string, to: string) => {
    if (input.isCancelled?.()) throw new Error('Optimisation cancelled');
    const out = await runBacktest({ definition: applyValues(definition, values), versionNo: 0, settings, data, calendar, from, to, contextCache: cache });
    return pick(out.metrics);
  };
  const total = config.mode === 'split' ? combos.length * 2 : combos.length * config.windows + config.windows;
  let done = 0;
  const tick = async () => {
    done++;
    input.onProgress?.(Math.min(99, Math.round((done / total) * 100)));
    if (done % 4 === 0 && input.yieldFn) await input.yieldFn();
  };

  const { is, oos } = splitRange(input.from, input.to, config.mode === 'split' ? config.splitPct : 100 * (1 - 1 / (config.windows + 1)));
  const rows: ComboResult[] = [];
  const windows: WalkWindow[] = [];

  if (config.mode === 'split') {
    for (let k = 0; k < combos.length; k++) {
      const v = combos[k];
      const a = await run(v, is.from, is.to); await tick();
      const b = await run(v, oos.from, oos.to); await tick();
      rows.push({ id: k, values: v, is: a, oos: b, score: 0, flags: [], isOriginal: isOriginal(v) });
    }
  } else {
    const wins = anchoredWindows(input.from, input.to, config.windows);
    const lastTrain: ComboResult[] = [];
    for (let w = 0; w < wins.length; w++) {
      const win = wins[w];
      const trained: Array<{ v: Record<string, number>; m: ComboMetrics; id: number }> = [];
      for (let k = 0; k < combos.length; k++) { trained.push({ v: combos[k], m: await run(combos[k], win.trainFrom, win.trainTo), id: k }); await tick(); }
      const eligible = trained.filter((t) => t.m.trades >= config.minTrades);
      const pool = eligible.length ? eligible : trained;
      const best = [...pool].sort((x, y) => (y.m.returnPct - y.m.maxDrawdownPct * 0.5) - (x.m.returnPct - x.m.maxDrawdownPct * 0.5) || x.id - y.id)[0];
      const test = await run(best.v, win.testFrom, win.testTo); await tick();
      windows.push({ index: w + 1, ...win, chosen: best.v, train: best.m, test });
      if (w === wins.length - 1) for (const t of trained) lastTrain.push({ id: t.id, values: t.v, is: t.m, oos: t.m, score: 0, flags: [], isOriginal: isOriginal(t.v) });
    }
    // For the table: every combination on the final training period (IS) and the final test window (OOS).
    const last = wins[wins.length - 1];
    for (const r of lastTrain) { r.oos = await run(r.values, last.testFrom, last.testTo); rows.push(r); }
  }

  const isR = config.mode === 'split' ? is : { from: input.from, to: windows[windows.length - 1]?.trainTo ?? input.to };
  const oosR = config.mode === 'split' ? oos : { from: windows[windows.length - 1]?.testFrom ?? input.from, to: input.to };
  for (const r of rows) {
    if (r.is.trades < config.minTrades || r.oos.trades < Math.max(1, Math.floor(config.minTrades / 3))) r.flags.push('small_sample');
    const isAnn = annualise(r.is.returnPct, isR.from, isR.to);
    const oosAnn = annualise(r.oos.returnPct, oosR.from, oosR.to);
    if (isAnn > 0 && oosAnn < isAnn * 0.5) r.flags.push('overfit');
    if (r.oos.returnPct < 0) r.flags.push('losing_oos');
  }
  rankScores(rows, isR, oosR);

  let wfReturn: number | null = null;
  let wfEff: number | null = null;
  if (windows.length) {
    wfReturn = (windows.reduce((a, w) => a * (1 + (w.test?.returnPct ?? 0) / 100), 1) - 1) * 100;
    const trainAnn = windows.reduce((a, w) => a + annualise(w.train?.returnPct ?? 0, w.trainFrom, w.trainTo), 0) / windows.length;
    const testAnn = windows.reduce((a, w) => a + annualise(w.test?.returnPct ?? 0, w.testFrom, w.testTo), 0) / windows.length;
    wfEff = trainAnn !== 0 ? testAnn / trainAnn : null;
  }
  input.onProgress?.(100);
  return {
    combos: rows,
    windows,
    isRange: isR,
    oosRange: oosR,
    summary: {
      combinations: combos.length,
      flaggedOverfit: rows.filter((r) => r.flags.includes('overfit')).length,
      flaggedSmall: rows.filter((r) => r.flags.includes('small_sample')).length,
      walkForwardReturnPct: wfReturn,
      walkForwardEfficiency: wfEff,
    },
  };
}
