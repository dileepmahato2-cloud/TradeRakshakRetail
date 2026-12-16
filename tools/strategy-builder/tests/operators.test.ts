// Acceptance 10.4 (3): every listed operator, on fields, indicators and numbers, with its exact rule (spec 9.2).
import { describe, expect, it } from 'vitest';
import type { Candle } from '../src/types/backtest';
import type { Comparator, Operand } from '../src/types/strategy';
import { evaluateCondition, indicatorOperand, newCondition, newGroup, SymbolContext, valueOperand } from '../src/core/conditions';
import { isoToTs } from '../src/core/timeframes';

const closes = [10, 11, 12, 11, 10, 9, 12, 12, 12.0005];
const candles: Candle[] = closes.map((c, i) => ({ t: isoToTs('2026-01-05') + i * 86_400_000, o: c, h: c + 0.5, l: c - 0.5, c, v: 1000 + i }));
const ctx = new SymbolContext('T', candles, '1D', { name: 'every day', isTradingDay: () => true });
const close = indicatorOperand('CLOSE');
const prev = indicatorOperand('PREV_CLOSE');

/** Bars where the condition holds. */
function bars(cmp: Comparator, right: Operand = valueOperand(11), extra: { right2?: Operand; n?: number } = {}): number[] {
  const c = newCondition('1D', { left: close, cmp, right, ...extra });
  return candles.map((_, i) => i).filter((i) => evaluateCondition(c, ctx, i).result);
}

describe('every operator (spec 9.2)', () => {
  it('compares with a number', () => {
    expect(bars('gt')).toEqual([2, 6, 7, 8]);
    expect(bars('lt')).toEqual([0, 4, 5]);
    expect(bars('gte')).toEqual([1, 2, 3, 6, 7, 8]);
    expect(bars('lte')).toEqual([0, 1, 3, 4, 5]);
    expect(bars('eq')).toEqual([1, 3]);
    expect(bars('neq')).toEqual([0, 2, 4, 5, 6, 7, 8]);
  });

  it('treats values within 0.0001 x |B| as equal, to absorb rounding', () => {
    expect(bars('eq', valueOperand(12))).toEqual([2, 6, 7, 8]);
  });

  it('compares a field with another field or indicator', () => {
    expect(bars('gt', prev)).toEqual([1, 2, 6, 8]);
    expect(bars('lt', prev)).toEqual([3, 4, 5]);
  });

  it('counts a cross only on the bar where it happens', () => {
    expect(bars('crosses_above', valueOperand(11))).toEqual([2, 6]);
    expect(bars('crosses_below', valueOperand(11))).toEqual([4]);
    expect(bars('crosses_above', prev)).toEqual([6, 8]); // not bar 1: bar 0 has no previous close to have been below
  });

  it('between takes both ends, in either order', () => {
    expect(bars('between', valueOperand(10), { right2: valueOperand(11) })).toEqual([0, 1, 3, 4]);
    expect(bars('between', valueOperand(11), { right2: valueOperand(10) })).toEqual([0, 1, 3, 4]);
  });

  it('increasing and decreasing need n bars in a row', () => {
    expect(bars('increasing', valueOperand(0), { n: 2 })).toEqual([2]);
    expect(bars('decreasing', valueOperand(0), { n: 2 })).toEqual([4, 5]);
    expect(bars('decreasing', valueOperand(0), { n: 3 })).toEqual([5]);
  });

  it('never fires on a bar whose history is missing', () => {
    expect(bars('crosses_above', prev).includes(0)).toBe(false);
    expect(bars('increasing', valueOperand(0), { n: 5 })).toEqual([]);
  });
});

describe('indicator parameters stay within their limits (spec 9.1)', () => {
  it('accepts the default and refuses values outside the published range', async () => {
    const { validateDefinition } = await import('../src/core/validation');
    const { defaultDefinition } = await import('../src/core/defaults');
    const { getIndicator } = await import('../src/core/indicators');
    const rsi = getIndicator('RSI')!;
    const period = rsi.params.find((p) => p.key === 'period')!;
    const withPeriod = (n: number) => {
      const def = defaultDefinition();
      const rsiN = { ...indicatorOperand('RSI'), params: { ...indicatorOperand('RSI').params, period: n } } as Operand;
      def.entry.long = newGroup('AND', [newCondition('1D', { left: rsiN, cmp: 'gt', right: valueOperand(50) })]);
      return validateDefinition(def).filter((m) => m.code === 'V02' && /RSI/.test(m.message));
    };
    expect(withPeriod(period.default)).toEqual([]);
    expect(withPeriod(period.max + 1)).toHaveLength(1);
    expect(withPeriod(period.min - 1)).toHaveLength(1);
  });
});
