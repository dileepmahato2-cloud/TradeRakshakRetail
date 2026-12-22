// Rules: one condition tree judged candle by candle. The same functions serve every place a rule is used,
// so a rule gives the same answer everywhere:
//   - condition markers on one stock's chart (evaluateRule, run in a Web Worker in the browser),
//   - a scan over many stocks (scanSymbols: the latest closed candle of each),
//   - an alert (the server runs scanSymbols on its own copy of this file, through Node).
// Only closed candles are judged and a candle's answer reads nothing after it, so a marker on a past
// candle never appears or disappears later (no repainting).

import type { Candle } from '../types/backtest';
import type { ConditionNode, GroupNode, Operand, Timeframe, TreeNode, UniverseId } from '../types/strategy';
import {
  anyN, conditionText, countEnabled, evaluateCondition, expressionText, groupDepth, newGroup, segmentsOf, SymbolContext,
  treeLookback,
} from './conditions';
import { parseFormula } from './formula';
import { getIndicator } from './indicators';
import { isTimeframe, tfLabel, tfMinutes, tfRank, type TradingCalendar } from './timeframes';
import { FORBIDDEN_MESSAGE, wordsAllowed } from './words';

/** A rule as saved: a strategy for the Scanner, the Chart and alerts alike. */
export interface RuleDefinition {
  schemaVersion: 1;
  kind: 'rule';
  /** The timeframe the rule is written for (a scan's candles). On a chart the chart's timeframe is used. */
  timeframe: Timeframe;
  /** Base Filter universe for a scan. A chart shows one stock, so it only checks that stock belongs. */
  universe: UniverseId | 'ALL';
  symbols: string[];
  /** Which prices a scan reads: cash (equity) candles, or futures candles. Missing = cash. */
  segment?: 'CASH' | 'FUTURES';
  /** Base Filter conditions: a candle counts only when these are met too. Empty = no filter. */
  baseFilter: GroupNode;
  condition: GroupNode;
}

export interface RuleLimits {
  /** Most clauses in condition and Base Filter together. */
  maxClauses: number;
  maxDepth: number;
  /** Most candles judged in one run. */
  maxCandles: number;
  /** Stop a run that takes longer than this (ms). */
  maxMillis: number;
}

export const DEFAULT_LIMITS: RuleLimits = { maxClauses: 40, maxDepth: 3, maxCandles: 30000, maxMillis: 4000 };

export const emptyRule = (timeframe: Timeframe = '1D'): RuleDefinition => ({
  schemaVersion: 1, kind: 'rule', timeframe, universe: 'ALL', symbols: [], baseFilter: newGroup('AND'), condition: newGroup('AND'),
});

export class RuleError extends Error {}

// ---------------------------------------------------------------- checks

export interface RuleProblem { level: 'error' | 'warning'; message: string; clauseId?: string }

/** Clauses in order, with the tree they belong to. */
export function clausesOf(def: RuleDefinition): Array<{ c: ConditionNode; base: boolean }> {
  const out: Array<{ c: ConditionNode; base: boolean }> = [];
  const visit = (n: TreeNode, base: boolean) => (n.type === 'group' ? n.items.forEach((x) => visit(x, base)) : out.push({ c: n, base }));
  visit(def.baseFilter, true);
  visit(def.condition, false);
  return out;
}

const operandsOf = (c: ConditionNode): Operand[] => [c.left, c.right, c.right2].filter((x): x is Operand => !!x);

/**
 * Names of the columns in a clause that cannot be worked out from candles: a field that is not in the
 * indicator catalogue (an uploaded-file column, Sector, ...). Empty when the clause can be calculated.
 */
export function uncomputableColumns(c: ConditionNode): string[] {
  const out: string[] = [];
  for (const op of operandsOf(c)) {
    if (op.kind === 'indicator' && !getIndicator(op.id)) out.push(op.id ?? '?');
    if (op.kind === 'formula') {
      const f = parseFormula(op.formula ?? '');
      if (!f.ok) out.push(`formula "${op.formula ?? ''}"`);
    }
  }
  return out;
}

/**
 * Problems that stop a rule from being judged on {@code baseTf} candles. A clause on a shorter timeframe than
 * the candles cannot be judged; a column candles cannot give is named, so the screen can offer to ignore it.
 */
const RULE_SHAPE_MESSAGE = 'The scan is not in the expected form: it needs a condition group and a base filter group (an empty group is fine).';
const isGroupNode = (g: unknown): boolean => !!g && typeof g === 'object' && (g as GroupNode).type === 'group' && Array.isArray((g as GroupNode).items)
  && (g as GroupNode).items.every((x) => !!x && typeof x === 'object' && (x.type !== 'group' || isGroupNode(x)));
/** A rule that arrived from outside has the two groups every other function relies on. */
export function ruleShapeOk(def: RuleDefinition | null | undefined): boolean { return !!def && isGroupNode(def.condition) && isGroupNode(def.baseFilter); }
/** Throws the plain message when a rule from outside is not in the expected form. */
export function assertRuleShape(def: RuleDefinition | null | undefined): asserts def is RuleDefinition { if (!ruleShapeOk(def)) throw new RuleError(RULE_SHAPE_MESSAGE); }

export function checkRule(def: RuleDefinition, baseTf: Timeframe, limits: RuleLimits = DEFAULT_LIMITS): RuleProblem[] {
  const out: RuleProblem[] = [];
  if (!ruleShapeOk(def)) return [{ level: 'error', message: RULE_SHAPE_MESSAGE }];
  const all = clausesOf(def);
  if (!countEnabled(def.condition)) out.push({ level: 'error', message: 'Add at least one clause to "when my condition is met".' });
  if (all.length > limits.maxClauses) out.push({ level: 'error', message: `A rule may have at most ${limits.maxClauses} clauses; this one has ${all.length}.` });
  if (groupDepth(def.condition) > limits.maxDepth || groupDepth(def.baseFilter) > limits.maxDepth)
    out.push({ level: 'error', message: `Groups may be nested at most ${limits.maxDepth} deep.` });
  const groups = (g: GroupNode, out: GroupNode[] = []): GroupNode[] => {
    out.push(g); g.items.forEach((x) => x.type === 'group' && groups(x, out)); return out;
  };
  for (const g of [...groups(def.condition), ...groups(def.baseFilter)]) {
    const need = anyN(g);
    const live = g.items.filter((x) => x.enabled).length;
    if (g.enabled && need > live)
      out.push({ level: 'error', message: `A group asks for any ${need} of its filters but has only ${live} switched on, so it can never be met.` });
  }
  for (const { c } of all) {
    if (!c.enabled) continue;
    const cols = uncomputableColumns(c);
    if (cols.length) out.push({ level: 'error', clauseId: c.id, message: `"${conditionText(c, baseTf)}" uses ${cols.join(', ')}, which the platform cannot calculate from candles.` });
    if (!isTimeframe(c.tf))
      out.push({ level: 'error', clauseId: c.id, message: `"${conditionText(c, baseTf)}" has a timeframe this platform does not know (${c.tf}).` });
    else if (tfMinutes(c.tf) > 0 && tfMinutes(baseTf) > 0 && tfMinutes(c.tf) % tfMinutes(baseTf) !== 0)
      out.push({ level: 'error', clauseId: c.id, message: `"${conditionText(c, baseTf)}" is on ${tfLabel(c.tf)} candles, which cannot be built from ${tfLabel(baseTf)} candles. Choose a width that is a whole number of ${tfLabel(baseTf)} candles.` });
    if (isTimeframe(c.tf) && tfRank(c.tf) < tfRank(baseTf))
      out.push({ level: 'error', clauseId: c.id, message: `"${conditionText(c, baseTf)}" is on ${c.tf} candles, shorter than the ${baseTf} candles it is judged on. Use a ${c.tf} chart or change the clause's timeframe.` });
    // A side may name its own timeframe, and it is held to exactly the same three rules as the
    // clause's. Skipping this would be the worst kind of gap: the side would still be EVALUATED,
    // on a timeframe nobody checked, and a missing series reads as "no value" rather than as an
    // error anyone can see.
    for (const [where, op] of [['left', c.left], ['right', c.right], ['upper bound', c.right2]] as const) {
      if (!op?.tf) continue;
      const q = `"${conditionText(c, baseTf)}"`;
      if (!isTimeframe(op.tf)) {
        out.push({ level: 'error', clauseId: c.id, message: `${q} reads its ${where} side on a timeframe this platform does not know (${op.tf}).` });
        continue;
      }
      if (tfMinutes(op.tf) > 0 && tfMinutes(baseTf) > 0 && tfMinutes(op.tf) % tfMinutes(baseTf) !== 0)
        out.push({ level: 'error', clauseId: c.id, message: `${q} reads its ${where} side on ${tfLabel(op.tf)} candles, which cannot be built from ${tfLabel(baseTf)} candles.` });
      if (tfRank(op.tf) < tfRank(baseTf))
        out.push({ level: 'error', clauseId: c.id, message: `${q} reads its ${where} side on ${tfLabel(op.tf)} candles, shorter than the ${tfLabel(baseTf)} candles it is judged on.` });
    }
    // A multiplier is a positive number (Close × 1.05). Zero, a negative or a non-number would quietly
    // turn the comparison into something else, so it is refused with the side named.
    for (const [where, op] of [['left', c.left], ['right', c.right], ['upper bound', c.right2]] as const) {
      if (op?.multiplier === undefined) continue;
      if (!Number.isFinite(op.multiplier) || op.multiplier <= 0 || op.multiplier > 1000)
        out.push({ level: 'error', clauseId: c.id, message: `"${conditionText(c, baseTf)}" multiplies its ${where} side by ${op.multiplier}; use a number above 0 and at most 1000.` });
    }
    if (c.candle === 'current')
      out.push({ level: 'warning', clauseId: c.id, message: `"${conditionText(c, baseTf)}" asks for the live candle; markers and alerts use closed candles only.` });
  }
  return out;
}

/** A copy with the given clauses switched off (the "ignore this clause" choice). */
export function withoutClauses(def: RuleDefinition, ids: string[]): RuleDefinition {
  if (!ids.length) return def;
  const skip = new Set(ids);
  const strip = (g: GroupNode): GroupNode => ({
    ...g, items: g.items.map((x) => (x.type === 'group' ? strip(x) : skip.has(x.id) ? { ...x, enabled: false } : x)),
  });
  return { ...def, baseFilter: strip(def.baseFilter), condition: strip(def.condition) };
}

/** The rule in plain English. */
export function ruleText(def: RuleDefinition, baseTf: Timeframe): string {
  const cond = expressionText(def.condition, baseTf) || '(no clause yet)';
  const base = expressionText(def.baseFilter, baseTf);
  return `When ${cond}${base ? `, among stocks where ${base}` : ''}`;
}

/** Rejects a name or label holding a forbidden word, with the platform's message. */
export function checkWords(...texts: Array<string | null | undefined>): void {
  for (const t of texts) if (!wordsAllowed(t)) throw new RuleError(FORBIDDEN_MESSAGE);
}

// ---------------------------------------------------------------- judging

export interface ClauseResult { id: string; text: string; base: boolean; met: boolean; values: Record<string, number | null> }

export interface RuleRun {
  /** For each candle: 1 = condition met, 0 = not met. Candles in warm-up are 0 (nothing to judge yet). */
  met: Uint8Array;
  /** Candles where the condition became met (met here, not met on the candle before). */
  firstMet: number[];
  /** Candles before this one cannot be judged yet (indicator warm-up). */
  warmup: number;
  millis: number;
}

function evaluateGroupFast(g: GroupNode, ctx: SymbolContext, i: number): boolean {
  const need = anyN(g);
  if (need) {
    let met = 0, left = 0;
    for (const it of g.items) if (it.enabled) left++;
    for (const it of g.items) {
      if (!it.enabled) continue;
      if (it.type === 'group' ? evaluateGroupFast(it, ctx, i) : evaluateCondition(it, ctx, i).result) met++;
      left--;
      if (met >= need) return true;
      if (met + left < need) return false;
    }
    return false;
  }
  const segs = segmentsOf(g);
  if (!segs.length) return false;
  for (const seg of segs) {
    let all = true;
    for (const it of seg) {
      all = it.type === 'group' ? evaluateGroupFast(it, ctx, i) : evaluateCondition(it, ctx, i).result;
      if (!all) break;
    }
    if (all) return true;
  }
  return false;
}

/** Candles that have closed: the last one is dropped when it is still in progress. */
export const closedCandles = (candles: Candle[], lastPartial: boolean): Candle[] =>
  (lastPartial && candles.length ? candles.slice(0, -1) : candles);

/** A context for judging one stock's closed candles; reused by evaluateRule, explain and scans. */
export function ruleContext(symbol: string, candles: Candle[], baseTf: Timeframe, calendar: TradingCalendar, limits: RuleLimits = DEFAULT_LIMITS,
  extra: Map<Timeframe, Candle[]> = new Map()): SymbolContext {
  if (candles.length > limits.maxCandles) throw new RuleError(`At most ${limits.maxCandles} candles can be judged at once.`);
  for (let i = 0; i < candles.length; i++) {
    const b = candles[i];
    if (![b.t, b.o, b.h, b.l, b.c].every(Number.isFinite) || (i > 0 && b.t <= candles[i - 1].t))
      throw new RuleError(`Candle ${i + 1} has a missing price or is out of order; the rule was not judged.`);
  }
  for (const [tf, list] of extra) for (let i = 1; i < list.length; i++)
    if (!Number.isFinite(list[i].c) || list[i].t <= list[i - 1].t) throw new RuleError(`The stored ${tf} candles have a missing price or are out of order; the rule was not judged.`);
  return new SymbolContext(symbol, candles, baseTf, calendar, extra);
}

/**
 * Judges the rule on every closed candle. Throws RuleError when the rule has an error, or when it runs
 * longer than the limit (checked every 256 candles).
 */
export function evaluateRule(def: RuleDefinition, ctx: SymbolContext, limits: RuleLimits = DEFAULT_LIMITS): RuleRun {
  const errors = checkRule(def, ctx.baseTf, limits).filter((p) => p.level === 'error');
  if (errors.length) throw new RuleError(errors[0].message);
  const start = Date.now();
  const n = ctx.n;
  const met = new Uint8Array(n);
  const firstMet: number[] = [];
  const hasBase = countEnabled(def.baseFilter) > 0;
  for (let i = 0; i < n; i++) {
    if ((i & 255) === 255 && Date.now() - start > limits.maxMillis)
      throw new RuleError(`The rule took longer than ${limits.maxMillis / 1000} seconds and was stopped. Use fewer clauses or fewer candles.`);
    const ok = evaluateGroupFast(def.condition, ctx, i) && (!hasBase || evaluateGroupFast(def.baseFilter, ctx, i));
    if (ok) { met[i] = 1; if (i === 0 || !met[i - 1]) firstMet.push(i); }
  }
  const look = Math.max(treeLookback(def.condition), treeLookback(def.baseFilter));
  return { met, firstMet, warmup: Math.min(n, look), millis: Date.now() - start };
}

/** Every clause's answer and values on candle i: what the marker's hover and the info table show. */
export function explain(def: RuleDefinition, ctx: SymbolContext, i: number): { met: boolean; clauses: ClauseResult[] } {
  const clauses: ClauseResult[] = [];
  for (const { c, base } of clausesOf(def)) {
    if (!c.enabled) continue;
    const r = evaluateCondition(c, ctx, i);
    clauses.push({ id: c.id, text: conditionText(c, ctx.baseTf), base, met: r.result, values: r.values });
  }
  const hasBase = countEnabled(def.baseFilter) > 0;
  const met = evaluateGroupFast(def.condition, ctx, i) && (!hasBase || evaluateGroupFast(def.baseFilter, ctx, i));
  return { met, clauses };
}

// ---------------------------------------------------------------- scans

/**
 * prevMet: the result on the closed candle before (null when there is none); "became met" = met && prevMet === false.
 * since: for a met row, the start time of the first candle of the current unbroken run of met candles (the Qualify
 * Date). sinceLimited: that run reaches back to the first candle that could be judged with the candles given, so
 * the true start may be earlier; the screen then says "on or before".
 */
export interface ScanRow {
  symbol: string; met: boolean; prevMet: boolean | null; t: number | null; close: number | null; clauses: ClauseResult[]; problem?: string;
  since?: number | null; sinceLimited?: boolean;
}

/**
 * The first candle of the unbroken run of met candles that ends on candle {@code last}: step back while the rule
 * is still met. Null when candle {@code last} is not met. {@code limited} is true when the run reaches the first
 * candle that could be judged (the warm-up of the longest indicator, or the first candle given), because nothing
 * earlier can be judged and the run may really have started before it.
 */
export function qualifySince(def: RuleDefinition, ctx: SymbolContext, last: number): { index: number; limited: boolean } | null {
  const hasBase = countEnabled(def.baseFilter) > 0;
  const met = (i: number) => evaluateGroupFast(def.condition, ctx, i) && (!hasBase || evaluateGroupFast(def.baseFilter, ctx, i));
  if (last < 0 || last >= ctx.n || !met(last)) return null;
  let i = last;
  while (i > 0 && met(i - 1)) i--;
  const look = Math.max(treeLookback(def.condition), treeLookback(def.baseFilter));
  return { index: i, limited: i === 0 || i <= look };
}

/**
 * Judges the latest closed candle of each stock: the Scanner's answer. Each stock's candles must already be
 * closed ones only (closedCandles). The same evaluator as the chart, so the last marker of a chart and the
 * scan row for that stock always agree.
 */
export function scanSymbols(def: RuleDefinition, data: Map<string, Candle[]>, baseTf: Timeframe, calendar: TradingCalendar,
  limits: RuleLimits = DEFAULT_LIMITS, extras: Map<string, Map<Timeframe, Candle[]>> = new Map()): ScanRow[] {
  const errors = checkRule(def, baseTf, limits).filter((p) => p.level === 'error');
  if (errors.length) throw new RuleError(errors[0].message);
  const rows: ScanRow[] = [];
  const start = Date.now();
  for (const [symbol, candles] of data) {
    if (Date.now() - start > limits.maxMillis * 10) throw new RuleError('The scan took too long and was stopped. Use a smaller universe.');
    if (!candles.length) { rows.push({ symbol, met: false, prevMet: null, t: null, close: null, clauses: [], problem: 'No closed candles stored.' }); continue; }
    try {
      const ctx = ruleContext(symbol, candles, baseTf, calendar, limits, extras.get(symbol));
      const last = ctx.n - 1;
      const e = explain(def, ctx, last);
      const q = e.met ? qualifySince(def, ctx, last) : null;
      rows.push({ symbol, met: e.met, prevMet: last > 0 ? explain(def, ctx, last - 1).met : null, t: candles[last].t, close: candles[last].c, clauses: e.clauses,
        since: q ? candles[q.index].t : null, sinceLimited: q ? q.limited : false });
    } catch (err) {
      rows.push({ symbol, met: false, prevMet: null, t: null, close: null, clauses: [], problem: err instanceof Error ? err.message : String(err) });
    }
  }
  return rows;
}

/** One stock's backtest: the candle times in the range on which the scan was met (closed candles only). */
export interface BacktestRow { symbol: string; hits: number[]; candles: number; more: boolean; problem?: string }

/**
 * Backtest by date: on which closed candles between from and to (inclusive, candle start times) each stock met
 * the scan. Only which stocks matched and when; nothing about prices afterwards. At most maxHits times per stock.
 */
export function backtestSymbols(def: RuleDefinition, data: Map<string, Candle[]>, baseTf: Timeframe, calendar: TradingCalendar,
  from: number, to: number, limits: RuleLimits = DEFAULT_LIMITS, extras: Map<string, Map<Timeframe, Candle[]>> = new Map(),
  maxHits = 400): BacktestRow[] {
  const errors = checkRule(def, baseTf, limits).filter((p) => p.level === 'error');
  if (errors.length) throw new RuleError(errors[0].message);
  const rows: BacktestRow[] = [];
  const start = Date.now();
  for (const [symbol, candles] of data) {
    if (Date.now() - start > limits.maxMillis * 10) throw new RuleError('The backtest took too long and was stopped. Use fewer stocks or a shorter range.');
    try {
      const ctx = ruleContext(symbol, candles, baseTf, calendar, limits, extras.get(symbol));
      const run = evaluateRule(def, ctx, limits);
      const hits: number[] = [];
      let inRange = 0;
      let more = false;
      for (let i = 0; i < ctx.n; i++) {
        const t = candles[i].t;
        if (t < from || t > to) continue;
        inRange++;
        if (!run.met[i]) continue;
        if (hits.length < maxHits) hits.push(t); else more = true;
      }
      rows.push({ symbol, hits, candles: inRange, more, ...(inRange === 0 ? { problem: 'No stored candles in this range.' } : {}) });
    } catch (err) {
      if (err instanceof RuleError && /took longer/.test(err.message)) throw err;
      rows.push({ symbol, hits: [], candles: 0, more: false, problem: err instanceof Error ? err.message : String(err) });
    }
  }
  return rows;
}
