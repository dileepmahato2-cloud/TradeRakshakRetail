import { describe, expect, it } from 'vitest';
import {
  CROSSOVER_TEMPLATES, crossPartner, evaluateCondition, indicatorOperand, newCondition, operandLabel, SymbolContext, suggestRight, valueOperand,
} from '../src/core/conditions';
import { defaultDefinition } from '../src/core/defaults';
import { validateDefinition } from '../src/core/validation';
import { dailyCandles, DEMO_CALENDAR } from './support/demoData';

describe('crossover building helpers', () => {
  it('picks the natural partner for the left side', () => {
    expect(operandLabel(crossPartner(indicatorOperand('MACD', 'line'))!)).toBe('MACD(12,26,9) Average line');
    expect(operandLabel(crossPartner(indicatorOperand('STOCHRSI', 'k'))!)).toBe('Stoch RSI(14,14,3,3) %D');
    expect(operandLabel(crossPartner({ ...indicatorOperand('EMA'), params: { period: 9 } })!)).toBe('EMA(21)');
    expect(operandLabel(crossPartner(indicatorOperand('EMA'))!)).toBe('EMA(50)');
    expect(operandLabel(crossPartner(indicatorOperand('CLOSE'))!)).toBe('EMA(20)');
    expect(operandLabel(crossPartner(indicatorOperand('RSI'))!)).toBe('50');
  });

  it('replaces a number or an identical indicator when the operator becomes a crossover', () => {
    const ema = indicatorOperand('EMA');
    expect(operandLabel(suggestRight(ema, valueOperand(45), 'crosses_above')!)).toBe('EMA(50)');
    expect(operandLabel(suggestRight(ema, indicatorOperand('EMA'), 'gt')!)).toBe('EMA(50)');
    // an oscillator crossing a level is kept as typed
    expect(suggestRight(indicatorOperand('RSI'), valueOperand(60), 'crosses_above')).toBeNull();
    // a different indicator the user chose is kept
    expect(suggestRight(ema, indicatorOperand('SMA'), 'crosses_above')).toBeNull();
  });

  it('flags a condition that compares an indicator with itself (V25)', () => {
    const def = defaultDefinition();
    def.entry.long.items = [newCondition('1D', { left: indicatorOperand('EMA'), cmp: 'crosses_above', right: indicatorOperand('EMA') })];
    expect(validateDefinition(def).some((m) => m.code === 'V25')).toBe(true);
  });

  it('every crossover template is valid and fires on demo data', () => {
    const candles = dailyCandles('RELIANCE');
    const ctx = new SymbolContext('RELIANCE', candles, '1D', DEMO_CALENDAR);
    for (const t of CROSSOVER_TEMPLATES) {
      const def = defaultDefinition();
      const c = t.build('1D');
      def.entry.long.items = [c];
      expect(validateDefinition(def).filter((m) => m.level === 'error'), t.key).toEqual([]);
      const fired = candles.filter((_, i) => evaluateCondition(c, ctx, i).result).length;
      expect(fired, t.key).toBeGreaterThan(0);
      expect(fired, t.key).toBeLessThan(candles.length / 2);
    }
  });
});

import { parseFormula } from '../src/core/formula';
describe('custom formulas (spec 4.8)', () => {
  it('parses, normalises and evaluates arithmetic over indicators', () => {
    const f = parseFormula('(close - ema(20)) / atr(14)');
    expect(f.ok && f.text).toBe('(Close - EMA(20)) / ATR(14)');
    const g = parseFormula('MACD(12,26,9).signal * -2 + 1');
    expect(g.ok && g.text).toBe('MACD(12,26,9).average * -2 + 1');
    const candles = dailyCandles('TCS');
    const ctx = new SymbolContext('TCS', candles, '1D', DEMO_CALENDAR);
    const i = 300;
    const v = ctx.valueAt({ kind: 'formula', formula: '(Close - EMA(20)) / ATR(14)' }, '1D', 0, i)!;
    const manual = (ctx.valueAt(indicatorOperand('CLOSE'), '1D', 0, i)! - ctx.valueAt(indicatorOperand('EMA'), '1D', 0, i)!) / ctx.valueAt(indicatorOperand('ATR'), '1D', 0, i)!;
    expect(v).toBeCloseTo(manual, 10);
  });
  it('reports clear errors', () => {
    expect(parseFormula('Close +').ok).toBe(false);
    const u = parseFormula('Foo(3)');
    expect(!u.ok && u.error).toMatch(/Unknown field/);
    const def = defaultDefinition();
    def.entry.long.items = [newCondition('1D', { left: { kind: 'formula', formula: 'RSI(500) / 2' }, cmp: 'gt', right: valueOperand(1) })];
    expect(validateDefinition(def).some((m) => m.code === 'V02')).toBe(true);
  });
});
