import { describe, expect, it } from 'vitest';
import type { ConditionNode, GroupNode, Operand, Timeframe, TreeNode } from '../src/types/strategy';
import { indicatorOperand, newCondition, newGroup, valueOperand } from '../src/core/conditions';
import { checkRule, emptyRule, evaluateRule, ruleContext, scanSymbols, type RuleDefinition } from '../src/core/rules';
import { parseQuickFilter, QUICK_EXAMPLES, splitQuick } from '../src/core/quickFilter';
import { clauseScanText } from '../src/core/ruleTextParse';
import { demoCandles, demoSymbols, WEEKDAYS } from './support/scannerDemo';

// Scanner Phase 4: the Quick filters box turns plain phrases into normal clauses (never code), and the spec's
// example scans (40 clauses, sub-groups under "any 1", weekly sub-groups, nested cash groups) run on demo data.

const FORBIDDEN = /\b(buy|sell|long|short|bull|bullish|bear|bearish|target|stop[\s-]?loss|entry|exit|signal)s?\b/i;
const ind = (id: string, params: Record<string, number> = {}, output?: string): Operand => ({ ...indicatorOperand(id, output), params: { ...indicatorOperand(id, output).params, ...params } });
const clause = (tf: Timeframe, left: Operand, cmp: ConditionNode['cmp'], right: Operand): ConditionNode => newCondition(tf, { left, cmp, right });
const rule = (tf: Timeframe, condition: GroupNode): RuleDefinition => ({ ...emptyRule(tf), condition });
const texts = (r: ReturnType<typeof parseQuickFilter>) => r.clauses.map((c) => clauseScanText(c));

describe('Quick filters', () => {
  it('splits on + , and, keeping "between A and B" together', () => {
    expect(splitQuick('Up 4% + High volume, RSI above 60 and price between 100 and 500')).toEqual(['up 4%', 'high volume', 'rsi above 60', 'price between 100~500']);
  });

  it('turns the examples into clauses with nothing left over', () => {
    for (const ex of QUICK_EXAMPLES) {
      const r = parseQuickFilter(ex, '1D');
      expect(r.problems, ex).toEqual([]);
      expect(r.clauses.length, ex).toBe(splitQuick(ex).length);
    }
  });

  it('writes what it understood as normal clauses', () => {
    const r = parseQuickFilter('up 4% + high volume + close above EMA 20 + EMA 9 crosses above EMA 21 + price between 100 and 500', '1D');
    expect(r.problems).toEqual([]);
    expect(texts(r)).toEqual([
      '[PCTCHANGE(Close, 1)] [1D] >= 4',
      'Volume [1D] > [AvgVolume(20) * 2]',
      'Close [1D] > EMA(20)',
      'EMA(9) [1D] crosses above EMA(21)',
      'Close [1D] between 100 and 500',
    ]);
  });

  it('counts days in candles of the chosen timeframe and refuses windows that are too long', () => {
    expect(texts(parseQuickFilter('52 week high', '1D'))).toEqual(['Close [1D] >= [HIGHEST(High, 260)]']);
    expect(texts(parseQuickFilter('52 week high', '1W'))).toEqual(['Close [1W] >= [HIGHEST(High, 52)]']);
    expect(texts(parseQuickFilter('up 10% in 5 days', '1h'))[0]).toContain('PCTCHANGE(Close, 31)');
    const long = parseQuickFilter('52 week high', '1h');
    expect(long.clauses).toEqual([]);
    expect(long.problems[0]).toMatch(/most is 500/);
  });

  it('names what it did not understand and never guesses', () => {
    const r = parseQuickFilter('up 4% + moon soon + rm -rf', '1D');
    expect(r.clauses).toHaveLength(1);
    expect(r.parts.filter((p) => p.problem).map((p) => p.text)).toEqual(['moon soon', 'rm -rf']);
    expect(r.problems.at(-1)).toMatch(/^Try:/);
  });

  it('VWAP needs an intraday timeframe', () => {
    expect(parseQuickFilter('above vwap', '1D').problems[0]).toMatch(/intraday/);
    expect(parseQuickFilter('above vwap', '15m').clauses).toHaveLength(1);
  });

  it('never writes a forbidden word, even when the person typed one', () => {
    const r = parseQuickFilter('macd crosses above signal line + rsi oversold + gap up + red candle', '1D');
    expect(r.problems).toEqual([]);
    for (const t of texts(r)) expect(t).not.toMatch(FORBIDDEN);
  });

  it('"up 4%" means a close at least 4% above the previous close, exactly', () => {
    const c = demoCandles('DEMO001', '1D', 300);
    const r = rule('1D', newGroup('AND', parseQuickFilter('up 1%', '1D').clauses));
    const run = evaluateRule(r, ruleContext('X', c, '1D', WEEKDAYS));
    for (let i = 1; i < c.length; i++) expect(run.met[i]).toBe((c[i].c - c[i - 1].c) / c[i - 1].c * 100 >= 1 - 1e-9 ? 1 : 0);
  });

  it('long input and too many phrases are refused', () => {
    expect(parseQuickFilter('up 1% + '.repeat(20), '1D').problems[0]).toMatch(/At most 12/);
    expect(parseQuickFilter('   ', '1D').problems[0]).toMatch(/Describe a filter/);
  });
});

describe('the example scans from the spec run on demo data', () => {
  const stocks = demoSymbols(500);
  const daily = new Map(stocks.map((s) => [s, demoCandles(s, '1D', 300)]));

  it('a 40-clause daily scan over 500 stocks finishes in a few seconds and gives the same answer twice', () => {
    const items: TreeNode[] = [];
    for (let k = 0; k < 40; k++) {
      const p = 5 + k;
      items.push(k % 2 ? clause('1D', ind('CLOSE'), 'gt', ind('SMA', { period: p })) : clause('1D', ind('RSI', { period: 2 + (k % 20) }), 'gt', valueOperand(5)));
    }
    const def = rule('1D', newGroup('AND', items));
    expect(checkRule(def, '1D').filter((p) => p.level === 'error')).toEqual([]);
    const t0 = Date.now();
    const a = scanSymbols(def, daily, '1D', WEEKDAYS);
    const ms = Date.now() - t0;
    expect(a).toHaveLength(500);
    expect(ms).toBeLessThan(5000);
    expect(scanSymbols(def, daily, '1D', WEEKDAYS)).toEqual(a);
  });

  it('a 30-minute scan with 3 sub-groups under "any 1" (futures segment)', () => {
    const data = new Map(stocks.slice(0, 20).map((s) => [s, demoCandles(s, '30m', 400)]));
    const g = (items: TreeNode[]) => newGroup('AND', items);
    const any1 = { ...newGroup('OR', [
      g([clause('30m', ind('RSI'), 'gt', valueOperand(55)), clause('30m', ind('CLOSE'), 'gt', ind('EMA', { period: 20 }))]),
      g([clause('30m', ind('MACD', {}, 'line'), 'gt', ind('MACD', {}, 'signal')), clause('30m', ind('ADX', {}, 'adx'), 'gt', valueOperand(20))]),
      g([clause('30m', ind('CLOSE'), 'gt', ind('SUPERTREND', {}, 'value'))]),
    ]) };
    const def = { ...rule('30m', newGroup('AND', [any1])), segment: 'FUTURES' as const };
    const rows = scanSymbols(def, data, '30m', WEEKDAYS);
    expect(rows).toHaveLength(20);
    for (const r of rows) expect([0, 1]).toContain(r.met ? 1 : 0);
  });

  it('a weekly scan with 2 sub-groups', () => {
    const weekly = new Map(stocks.slice(0, 30).map((s) => [s, demoCandles(s, '1W', 200)]));
    const def = rule('1W', newGroup('AND', [
      newGroup('AND', [clause('1W', ind('CLOSE'), 'gt', ind('EMA', { period: 20 })), clause('1W', ind('EMA', { period: 10 }), 'gt', ind('EMA', { period: 30 }))]),
      newGroup('OR', [clause('1W', ind('RSI'), 'gt', valueOperand(50)), clause('1W', ind('ADX', {}, 'adx'), 'gt', valueOperand(25))]),
    ]));
    expect(scanSymbols(def, weekly, '1W', WEEKDAYS)).toHaveLength(30);
  });

  it('a cash scan with nested groups (three deep)', () => {
    const def = rule('1D', newGroup('AND', [
      clause('1D', ind('CLOSE'), 'gt', valueOperand(50)),
      newGroup('OR', [
        clause('1D', ind('RSI'), 'gt', valueOperand(60)),
        newGroup('AND', [clause('1D', ind('CLOSE'), 'gt', ind('SMA', { period: 50 })), clause('1D', ind('VOLUME'), 'gt', { kind: 'formula', formula: 'AVG_VOLUME(20)' })]),
      ]),
    ]));
    const rows = scanSymbols({ ...def, segment: 'CASH' }, new Map([...daily].slice(0, 50)), '1D', WEEKDAYS);
    expect(rows).toHaveLength(50);
  });
});
