import { describe, expect, it } from 'vitest';
import type { ConditionNode, GroupNode, Operand, Timeframe, TreeNode } from '../src/types/strategy';
import { indicatorOperand, newCondition, newGroup, valueOperand } from '../src/core/conditions';
import { backtestSymbols, emptyRule, evaluateRule, ruleContext, scanSymbols, type RuleDefinition } from '../src/core/rules';
import { parseScanText, scanText } from '../src/core/ruleTextParse';
import { demoCandles, demoSymbols, WEEKDAYS } from './support/scannerDemo';

// Scanner Phase 3: backtest by date lists only which stocks met the scan on which closed candles, and each of
// those answers is exactly what the Scanner would have said on that day (no look-ahead).

const ind = (id: string, params: Record<string, number> = {}): Operand => ({ ...indicatorOperand(id), params: { ...indicatorOperand(id).params, ...params } });
const clause = (tf: Timeframe, left: Operand, cmp: ConditionNode['cmp'], right: Operand): ConditionNode => newCondition(tf, { left, cmp, right });
const all = (...items: TreeNode[]): GroupNode => newGroup('AND', items);
const rule = (tf: Timeframe, condition: GroupNode): RuleDefinition => ({ ...emptyRule(tf), timeframe: tf, condition });

const def = rule('1D', all(
  clause('1D', ind('CLOSE'), 'gt', ind('EMA', { period: 20 })),
  clause('1D', ind('RSI', { period: 14 }), 'gt', valueOperand(50)),
  clause('1W', ind('CLOSE'), 'gt', ind('SMA', { period: 5 })),
));
const symbols = demoSymbols(12);
const data = new Map(symbols.map((s) => [s, demoCandles(s, '1D', 400)]));

describe('backtest by date', () => {
  it('lists, per stock, only the candles in the range where the scan was met', () => {
    const candles = data.get(symbols[0])!;
    const from = candles[300].t, to = candles[349].t;
    const rows = backtestSymbols(def, data, '1D', WEEKDAYS, from, to);
    expect(rows).toHaveLength(12);
    for (const r of rows) {
      expect(r.candles).toBe(50);
      for (const t of r.hits) { expect(t).toBeGreaterThanOrEqual(from); expect(t).toBeLessThanOrEqual(to); }
      expect(Object.keys(r).sort()).toEqual(['candles', 'hits', 'more', 'symbol']);   // nothing about price moves after
    }
    expect(rows.reduce((n, r) => n + r.hits.length, 0)).toBeGreaterThan(0);
  });

  it('gives on each day the same answer the Scanner gave that day', () => {
    const candles = data.get(symbols[0])!;
    const from = candles[330].t, to = candles[345].t;
    const rows = backtestSymbols(def, data, '1D', WEEKDAYS, from, to);
    for (let i = 330; i <= 345; i++) {
      const t = candles[i].t;
      const cut = new Map([...data].map(([s, c]) => [s, c.filter((x) => x.t <= t)]));
      const scan = scanSymbols(def, cut, '1D', WEEKDAYS);
      for (const r of rows) expect(r.hits.includes(t)).toBe(scan.find((x) => x.symbol === r.symbol)!.met);
    }
  });

  it('is the same every run and says when a stock has no candles in the range', () => {
    const t0 = Date.UTC(2030, 0, 1), t1 = Date.UTC(2030, 1, 1);
    const empty = backtestSymbols(def, data, '1D', WEEKDAYS, t0, t1);
    expect(empty.every((r) => r.hits.length === 0 && r.problem === 'No stored candles in this range.')).toBe(true);
    const c = data.get(symbols[0])!;
    const a = backtestSymbols(def, data, '1D', WEEKDAYS, c[200].t, c[399].t);
    const b = backtestSymbols(def, data, '1D', WEEKDAYS, c[200].t, c[399].t);
    expect(a).toEqual(b);
  });

  it('caps the times listed per stock and says there were more', () => {
    const always = rule('1D', all(clause('1D', ind('CLOSE'), 'gt', valueOperand(0))));
    const c = data.get(symbols[0])!;
    const [r] = backtestSymbols(always, new Map([[symbols[0], c]]), '1D', WEEKDAYS, c[0].t, c[399].t, undefined, undefined, 100);
    expect(r.hits).toHaveLength(100);
    expect(r.more).toBe(true);
  });
});

describe('AGO: a value some candles ago, in maths', () => {
  it('Close > AGO(Close, 1) is met exactly where the close rose, ties included', () => {
    const c = data.get(symbols[1])!.map((x, i) => (i % 7 === 3 ? { ...x, c: data.get(symbols[1])![i - 1].c } : x));   // some equal closes
    const r = rule('1D', all(newCondition('1D', { left: ind('CLOSE'), cmp: 'gt', right: { kind: 'formula', formula: 'AGO(Close, 1)' } })));
    const run = evaluateRule(r, ruleContext('X', c, '1D', WEEKDAYS));
    for (let i = 1; i < c.length; i++) expect(run.met[i]).toBe(c[i].c > c[i - 1].c ? 1 : 0);
    expect(run.met[0]).toBe(0);
  });

  it('pasted text with candles ago on the right becomes AGO and copies back the same', () => {
    const p = parseScanText('When Close [1W] > Close [1W, 1 bars ago] AND EMA(20) [1D] crosses above EMA(20) [1D, 3 bars ago]');
    expect(p.ok).toBe(true);
    if (!p.ok) return;
    const def2 = { ...emptyRule('1D'), condition: p.condition, baseFilter: p.baseFilter };
    const again = parseScanText(scanText(def2));
    expect(again.ok).toBe(true);
    if (again.ok) expect(again.condition.items.map((x: any) => x.right.formula)).toEqual(['AGO(Close, 1)', 'AGO(EMA(20), 3)']);
  });
});

describe('a scan sent from outside in the wrong form', () => {
  it('is refused with a plain message, not a program error', async () => {
    const { checkRule, ruleShapeOk, assertRuleShape } = await import('../src/core/rules');
    const bad = { ...emptyRule('1D'), baseFilter: null } as unknown as RuleDefinition;
    expect(ruleShapeOk(bad)).toBe(false);
    expect(checkRule(bad, '1D')[0].message).toMatch(/not in the expected form/);
    expect(() => assertRuleShape(bad)).toThrow(/not in the expected form/);
    expect(ruleShapeOk({ ...emptyRule('1D'), condition: { type: 'group', items: [null] } } as unknown as RuleDefinition)).toBe(false);
    expect(ruleShapeOk(emptyRule('1D'))).toBe(true);
  });
});
