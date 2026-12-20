import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { Candle } from '../src/types/backtest';
import type { Comparator, ConditionNode, GroupNode, Operand, Timeframe } from '../src/types/strategy';
import { indicatorOperand, newCondition, newGroup, valueOperand } from '../src/core/conditions';
import { evalFormula, parseFormula } from '../src/core/formula';
import { DAY_MS, isoToTs, resample, type TradingCalendar } from '../src/core/timeframes';
import {
  checkRule, checkWords, closedCandles, emptyRule, evaluateRule, explain, RuleError, ruleContext, ruleText, scanSymbols,
  uncomputableColumns, withoutClauses, type RuleDefinition,
} from '../src/core/rules';
import { FORBIDDEN_MESSAGE, FORBIDDEN_SOURCE, wordsAllowed } from '../src/core/words';
import { dailyCandles, DEMO_CALENDAR, SYMBOLS } from './support/demoData';

const WEEKDAYS: TradingCalendar = { name: 'weekdays', isTradingDay: (t) => { const d = new Date(t).getUTCDay(); return d !== 0 && d !== 6; } };
const day0 = isoToTs('2024-01-01'); // a Monday

/** Daily candles on weekdays from 2024-01-01 with the given closes (o = c, h = c + 1, l = c - 1). */
function days(closes: number[]): Candle[] {
  const out: Candle[] = [];
  let t = day0;
  for (const c of closes) {
    while (!WEEKDAYS.isTradingDay(t)) t += DAY_MS;
    out.push({ t, o: c, h: c + 1, l: c - 1, c, v: 1000 });
    t += DAY_MS;
  }
  return out;
}

/** Hourly candles 09:15 ... 15:15 (7 a day) for the given days; close of hour k on day d = closes[d][k]. */
function hours(closes: number[][]): Candle[] {
  const out: Candle[] = [];
  let t = day0;
  for (const dayCloses of closes) {
    while (!WEEKDAYS.isTradingDay(t)) t += DAY_MS;
    dayCloses.forEach((c, k) => out.push({ t: t + (9 * 60 + 15 + 60 * k) * 60_000, o: c, h: c + 1, l: c - 1, c, v: 100 }));
    t += DAY_MS;
  }
  return out;
}

const close = (): Operand => indicatorOperand('CLOSE');
const cond = (cmp: Comparator, right: Operand, p: Partial<ConditionNode> = {}): ConditionNode =>
  newCondition('1D', { left: close(), cmp, right, ...p });
const rule = (items: ConditionNode[] | GroupNode, base: ConditionNode[] = [], tf: Timeframe = '1D'): RuleDefinition => ({
  ...emptyRule(tf),
  condition: Array.isArray(items) ? newGroup('AND', items) : items,
  baseFilter: newGroup('AND', base),
});
const run = (def: RuleDefinition, candles: Candle[], tf: Timeframe = '1D') =>
  Array.from(evaluateRule(def, ruleContext('X', candles, tf, WEEKDAYS)).met);

describe('operators at the boundary', () => {
  const c = days([9, 10, 11]);
  const at = (cmp: Comparator, v: number) => run(rule([cond(cmp, valueOperand(v))]), c);
  it('compares exactly at the value', () => {
    expect(at('gt', 10)).toEqual([0, 0, 1]);
    expect(at('gte', 10)).toEqual([0, 1, 1]);
    expect(at('lt', 10)).toEqual([1, 0, 0]);
    expect(at('lte', 10)).toEqual([1, 1, 0]);
    expect(at('eq', 10)).toEqual([0, 1, 0]);
    expect(at('neq', 10)).toEqual([1, 0, 1]);
  });
  it('between includes both ends, in either order', () => {
    expect(run(rule([cond('between', valueOperand(10), { right2: valueOperand(11) })]), c)).toEqual([0, 1, 1]);
    expect(run(rule([cond('between', valueOperand(11), { right2: valueOperand(10) })]), c)).toEqual([0, 1, 1]);
  });
  it('crosses use the previous candle: touching is not a cross, leaving the level is', () => {
    const x = days([9, 10, 11, 11, 10, 9]);
    expect(run(rule([cond('crosses_above', valueOperand(10))]), x)).toEqual([0, 0, 1, 0, 0, 0]);
    expect(run(rule([cond('crosses_below', valueOperand(10))]), x)).toEqual([0, 0, 0, 0, 0, 1]);
  });
  it('the first candle has no previous candle, so it never crosses', () => {
    expect(run(rule([cond('crosses_above', valueOperand(5))]), days([9, 9]))).toEqual([0, 0]);
  });
});

describe('n candles ago, groups and Base Filter', () => {
  const c = days([1, 2, 3, 4, 5]);
  it('n candles ago reads that many candles back and is empty before the start', () => {
    expect(run(rule([cond('gte', valueOperand(3), { offset: 2 })]), c)).toEqual([0, 0, 0, 0, 1]);
  });
  it('AND before OR, and a bracket group', () => {
    const a = cond('gte', valueOperand(5));
    const b = cond('lte', valueOperand(1));
    const or: GroupNode = { ...newGroup('OR', [a, b]) };
    expect(run(rule(or), c)).toEqual([1, 0, 0, 0, 1]);
    const inner = newGroup('OR', [cond('eq', valueOperand(2)), cond('eq', valueOperand(4))]);
    const outer: GroupNode = newGroup('AND', [cond('gte', valueOperand(2)), inner]);
    expect(run(rule(outer), c)).toEqual([0, 1, 0, 1, 0]);
  });
  it('Base Filter: a candle counts only when the filter is met too', () => {
    expect(run(rule([cond('gte', valueOperand(2))], [cond('lte', valueOperand(3))]), c)).toEqual([0, 1, 1, 0, 0]);
  });
  it('a switched-off clause is left out', () => {
    const off = cond('gte', valueOperand(100), { enabled: false });
    expect(run(rule([cond('gte', valueOperand(4)), off]), c)).toEqual([0, 0, 0, 1, 1]);
  });
});

describe('functions', () => {
  const c = days([5, 7, 6, 9, 8, 3]);
  const ctx = ruleContext('X', c, '1D', WEEKDAYS);
  const f = (text: string, i: number) => {
    const p = parseFormula(text);
    if (!p.ok) throw new Error(p.error);
    return evalFormula(p.ast, (op, back) => ctx.valueAt(op, '1D', back, i));
  };
  it('Highest, Lowest, Sum and Count look back over n candles and are empty until n exist', () => {
    expect(f('HIGHEST(Close, 3)', 1)).toBeNull();
    expect(f('HIGHEST(Close, 3)', 3)).toBe(9);
    expect(f('LOWEST(Close, 3)', 5)).toBe(3);
    expect(f('SUM(Close, 2)', 5)).toBe(11);
    expect(f('COUNT(Close > 6, 4)', 4)).toBe(3);
  });
  it('Min, Max, Round, Floor, Absolute and Percent change', () => {
    expect(f('MIN(Close, 6)', 1)).toBe(6);
    expect(f('MAX(Close, 6)', 0)).toBe(6);
    expect(f('ROUND(Close / 3, 2)', 1)).toBe(2.33);
    expect(f('ROUND(Close / 2)', 0)).toBe(3);
    expect(f('FLOOR(Close / 2)', 1)).toBe(3);
    expect(f('ABS(Close - 10)', 5)).toBe(7);
    expect(f('PCTCHANGE(Close, 1)', 1)).toBeCloseTo(40);
    expect(f('PCTCHANGE(Close, 1)', 0)).toBeNull();
  });
  it('a bad formula is refused with a reason, and nothing typed is run', () => {
    expect(parseFormula('HIGHEST(Close)').ok).toBe(false);
    expect(parseFormula('COUNT(Close, 3)').ok).toBe(false);
    expect(parseFormula('Close > Open').ok).toBe(false);
    expect(parseFormula('HIGHEST(Close, 501)').ok).toBe(false);
    expect(parseFormula('alert(1)').ok).toBe(false);
  });
});

describe('higher-timeframe clauses on intraday candles', () => {
  // Day 1 closes at 100, day 2 at 200; every hourly close equals the day's figure until its last hour.
  const h = hours([[90, 91, 92, 93, 94, 95, 100], [150, 160, 170, 180, 190, 195, 200]]);
  it('a daily clause reads the last CLOSED day: day 2 hours see day 1 until day 2 closes at 15:30', () => {
    const daily: ConditionNode = { ...cond('gte', valueOperand(150)), tf: '1D' };
    const met = run(rule([daily], [], '1h'), h, '1h');
    expect(met).toEqual([0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1]);
    const prev: ConditionNode = { ...cond('eq', valueOperand(100)), tf: '1D' };
    expect(run(rule([prev], [], '1h'), h, '1h')).toEqual([0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0]);
  });
  it('a day whose data stops early is not treated as closed', () => {
    const part = h.slice(0, 10); // day 2 stops at 11:15
    const r = resample(part, '1D', WEEKDAYS, '1h');
    expect(r.completedAt[9]).toBe(0);
  });
  it('a daily clause on a weekly chart is refused with a reason', () => {
    const p = checkRule(rule([cond('gte', valueOperand(1))], [], '1W'), '1W');
    expect(p[0].message).toContain('shorter than the 1W candles');
  });
  it('weekly clause on daily candles uses the last completed week', () => {
    const c = days([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);
    const wk: ConditionNode = { ...cond('gte', valueOperand(5)), tf: '1W' };
    expect(run(rule([wk]), c)).toEqual([0, 0, 0, 0, 1, 1, 1, 1, 1, 1]);
  });
});

describe('first candles, bad data and columns a chart cannot calculate', () => {
  it('warm-up candles are never marked', () => {
    const c = days(Array.from({ length: 30 }, (_, i) => 100 + i));
    const sma: ConditionNode = newCondition('1D', { left: close(), cmp: 'gt', right: { ...indicatorOperand('SMA'), params: { period: 20 } } });
    const r = evaluateRule(rule([sma]), ruleContext('X', c, '1D', WEEKDAYS));
    expect(Array.from(r.met.slice(0, 19))).toEqual(new Array(19).fill(0));
    expect(r.met[19]).toBe(1);
    expect(r.warmup).toBeGreaterThanOrEqual(20);
  });
  it('a missing price or out-of-order candle stops the run with a message', () => {
    const c = days([1, 2, 3]);
    expect(() => ruleContext('X', [c[0], { ...c[1], c: NaN }, c[2]], '1D', WEEKDAYS)).toThrow(RuleError);
    expect(() => ruleContext('X', [c[1], c[0]], '1D', WEEKDAYS)).toThrow(/out of order/);
  });
  it('a column candles cannot give is named, and can be ignored', () => {
    const sector: ConditionNode = newCondition('1D', { left: { kind: 'indicator', id: 'SECTOR' }, cmp: 'eq', right: valueOperand(1) });
    expect(uncomputableColumns(sector)).toEqual(['SECTOR']);
    const def = rule([cond('gte', valueOperand(2)), sector]);
    expect(checkRule(def, '1D')[0].message).toContain('SECTOR');
    expect(() => evaluateRule(def, ruleContext('X', days([1, 2]), '1D', WEEKDAYS))).toThrow(/SECTOR/);
    expect(run(withoutClauses(def, [sector.id]), days([1, 2]))).toEqual([0, 1]);
  });
  it('a rule with too many clauses or no clause is refused', () => {
    expect(checkRule(emptyRule(), '1D')[0].message).toContain('at least one clause');
    const many = rule(Array.from({ length: 41 }, () => cond('gt', valueOperand(1))));
    expect(checkRule(many, '1D').some((p) => p.message.includes('at most 40'))).toBe(true);
  });
  it('plain English text', () => {
    expect(ruleText(rule([cond('gt', valueOperand(10))], [cond('gt', valueOperand(1))]), '1D')).toBe('When Close > 10, among stocks where Close > 1');
  });
});

describe('forbidden words', () => {
  it('names and labels with a trading word are refused with the platform message', () => {
    for (const w of ['Buy zone', 'sell', 'LONG', 'short', 'Bullish', 'bear', 'Target 1', 'Stop-loss', 'stop loss', 'Entry', 'exit', 'Signal'])
      expect(() => checkWords(w)).toThrow(FORBIDDEN_MESSAGE);
    for (const w of ['Above EMA 20', 'Volume rise', 'Longevity', 'Shortlisted']) expect(wordsAllowed(w)).toBe(true);
  });
  it('uses exactly the server pattern', () => {
    const java = readFileSync(new URL('../../../backend/src/main/java/com/traderakshak/service/chart/ChartWords.java', import.meta.url), 'utf8');
    const m = /Pattern\.compile\(\s*([\s\S]*?),\s*Pattern\.CASE_INSENSITIVE/.exec(java);
    expect(m).not.toBeNull();
    const javaSource = [...m![1].matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((x) => x[1].replace(/\\\\/g, '\\')).join('');
    expect(javaSource).toBe(FORBIDDEN_SOURCE);
  });
});

// A mixed rule used by the repaint, agreement and speed tests: daily and weekly clauses, a cross, a function.
const mixed = (): RuleDefinition => rule(newGroup('AND', [
  newCondition('1D', { left: { ...indicatorOperand('EMA'), params: { period: 9 } }, cmp: 'crosses_above', right: { ...indicatorOperand('EMA'), params: { period: 21 } } }),
  newGroup('OR', [
    newCondition('1W', { left: indicatorOperand('RSI'), cmp: 'gt', right: valueOperand(50) }),
    newCondition('1D', { left: { kind: 'formula', formula: 'COUNT(Close > Open, 5)' }, cmp: 'gte', right: valueOperand(3) }),
  ]),
]), [newCondition('1D', { left: close(), cmp: 'gt', right: valueOperand(20) })]);

describe('no repainting', () => {
  it('a candle\'s answer never changes when later candles arrive', () => {
    const c = dailyCandles('RELIANCE').slice(-400);
    const full = evaluateRule(mixed(), ruleContext('R', c, '1D', DEMO_CALENDAR)).met;
    for (const cut of [120, 200, 201, 260, 333, 399]) {
      const part = evaluateRule(mixed(), ruleContext('R', c.slice(0, cut), '1D', DEMO_CALENDAR)).met;
      // The last candle of a cut may sit in a week still in progress; the weekly clause then reads the
      // week before - exactly what the full run read on that candle.
      expect(Array.from(part)).toEqual(Array.from(full.slice(0, cut)));
    }
  });
  it('the same on hourly candles with a daily clause', () => {
    const rows: number[][] = [];
    let x = 100;
    for (let d = 0; d < 60; d++) rows.push(Array.from({ length: 7 }, () => (x += Math.sin(d * 7 + rows.length) * 2 + 0.3)));
    const h = hours(rows);
    const def = rule([
      newCondition('1D', { left: close(), cmp: 'gt', right: { ...indicatorOperand('SMA'), params: { period: 5 } }, tf: '1D' }),
      newCondition('1h', { left: close(), cmp: 'crosses_above', right: { ...indicatorOperand('EMA'), params: { period: 10 } }, tf: '1h' }),
    ], [], '1h');
    const full = evaluateRule(def, ruleContext('H', h, '1h', WEEKDAYS)).met;
    for (const cut of [50, 100, 101, 102, 250, 333]) {
      const part = evaluateRule(def, ruleContext('H', h.slice(0, cut), '1h', WEEKDAYS)).met;
      expect(Array.from(part)).toEqual(Array.from(full.slice(0, cut)));
    }
  });
  it('a candle still in progress is never judged', () => {
    const c = days([1, 2, 3]);
    expect(closedCandles(c, true)).toHaveLength(2);
    expect(closedCandles(c, false)).toHaveLength(3);
  });
});

describe('chart and scanner agree for 20 stocks', () => {
  it('the latest closed candle of each chart equals the scan row', () => {
    const syms = SYMBOLS.slice(0, 20).map((s) => s.symbol);
    expect(syms).toHaveLength(20);
    const data = new Map(syms.map((s) => [s, dailyCandles(s).slice(-500)]));
    const def = mixed();
    const scan = scanSymbols(def, data, '1D', DEMO_CALENDAR);
    let metCount = 0;
    for (const row of scan) {
      const ctx = ruleContext(row.symbol, data.get(row.symbol)!, '1D', DEMO_CALENDAR);
      const chart = evaluateRule(def, ctx);
      expect(row.met).toBe(chart.met[ctx.n - 1] === 1);
      expect(explain(def, ctx, ctx.n - 1).clauses.map((c) => c.met)).toEqual(row.clauses.map((c) => c.met));
      if (row.met) metCount++;
    }
    // A looser rule so the agreement is also checked on stocks where it is met.
    const loose = rule([newCondition('1D', { left: close(), cmp: 'gt', right: { ...indicatorOperand('SMA'), params: { period: 50 } } })]);
    const rows = scanSymbols(loose, data, '1D', DEMO_CALENDAR);
    for (const row of rows) {
      const ctx = ruleContext(row.symbol, data.get(row.symbol)!, '1D', DEMO_CALENDAR);
      const met = evaluateRule(loose, ctx).met;
      expect(row.met).toBe(met[ctx.n - 1] === 1);
      // the alert's "became met" needs the candle before, from the same calculation
      expect(row.prevMet).toBe(met[ctx.n - 2] === 1);
    }
    expect(rows.some((r) => r.met)).toBe(true);
    expect(rows.some((r) => !r.met)).toBe(true);
    expect(metCount).toBeGreaterThanOrEqual(0);
  });
});

describe('speed', () => {
  it('5,000 candles with 10 rules', () => {
    const c = dailyCandles('TCS').slice(-5000);
    expect(c.length).toBeGreaterThanOrEqual(1500);
    const big: Candle[] = [];
    // Repeat the series forward in time to reach 5,000 candles.
    while (big.length < 5000) {
      for (const b of c) { if (big.length >= 5000) break; big.push({ ...b, t: day0 + big.length * DAY_MS }); }
    }
    const allDays: TradingCalendar = { name: 'all', isTradingDay: () => true };
    const rules = Array.from({ length: 10 }, (_, k) => rule(newGroup('AND', [
      newCondition('1D', { left: { ...indicatorOperand('EMA'), params: { period: 5 + k } }, cmp: 'crosses_above', right: { ...indicatorOperand('SMA'), params: { period: 30 + k } } }),
      newCondition('1W', { left: indicatorOperand('RSI'), cmp: 'gt', right: valueOperand(40 + k) }),
      newCondition('1D', { left: { kind: 'formula', formula: `HIGHEST(High, ${10 + k})` }, cmp: 'gt', right: close() }),
    ])));
    const t0 = Date.now();
    for (const r of rules) evaluateRule(r, ruleContext('B', big, '1D', allDays));
    const ms = Date.now() - t0;
    expect(ms).toBeLessThan(3000);
  });
});

describe('the builder catalogue and library', () => {
  it('every name, label and help text is free of forbidden words', async () => {
    const { catalogForRules } = await import('../src/core/ruleCatalog');
    const cat = catalogForRules();
    const texts: string[] = [];
    for (const d of cat.indicators) texts.push(d.name, d.short, d.description, ...d.outputs.map((o) => o.label), ...d.params.map((p) => p.label));
    for (const f of cat.functions) texts.push(f.label, f.help);
    for (const c of cat.comparators) texts.push(c.label, c.symbol);
    for (const l of cat.library) texts.push(l.name, l.description);
    expect(texts.filter((t) => !wordsAllowed(t))).toEqual([]);
  });
  it('every ready-made rule is valid and can be judged', async () => {
    const { LIBRARY } = await import('../src/core/ruleCatalog');
    const c = dailyCandles('INFY').slice(-300);
    for (const l of LIBRARY) {
      const def = l.build('1D');
      expect(checkRule(def, '1D').filter((p) => p.level === 'error')).toEqual([]);
      expect(evaluateRule(def, ruleContext('I', c, '1D', DEMO_CALENDAR)).met.length).toBe(300);
    }
  });
});
