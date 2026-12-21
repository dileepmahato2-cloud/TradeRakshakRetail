import { describe, expect, it } from 'vitest';
import { conditionText, evaluateCondition, indicatorOperand, newCondition, SymbolContext, valueOperand } from '../src/core/conditions';
import { dailyCandles, DEMO_CALENDAR } from './support/demoData';

/**
 * The clause shape in the specification is
 *   [timeframe] indicator [operator] [Number | another [timeframe] indicator]
 * so each SIDE may name its own timeframe and its own candles back. Before this the clause carried
 * one timeframe for the whole row, which made the specification's own third example - "Weekly Close
 * crossed above 1 week ago Max(36, Weekly High)" - impossible to write.
 */
describe('a side on its own timeframe', () => {
  const ctx = () => new SymbolContext('RELIANCE', dailyCandles('RELIANCE'), '1D', DEMO_CALENDAR);

  it('reads the same as before when no side names a timeframe', () => {
    const c = newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: indicatorOperand('EMA') });
    const plain = conditionText(c, '1D');
    expect(plain).not.toContain('[');
    // and the value is whatever it always was
    expect(evaluateCondition(c, ctx(), 120)).toHaveProperty('result');
  });

  it('says in plain words which timeframe each side is read on', () => {
    const c = newCondition('1W', {
      left: indicatorOperand('CLOSE'),
      cmp: 'crosses_above',
      right: { ...indicatorOperand('DONCHIAN', 'upper'), params: { period: 36 }, offset: 1 },
    });
    const text = conditionText(c, '1D');
    expect(text).toContain('1 week ago');
    expect(text).not.toContain('?');   // '?' is what an id the catalogue lacks renders as
  });

  it('counts a side\u2019s offset in that side\u2019s own candles, not the clause\u2019s', () => {
    const weekly = { ...indicatorOperand('CLOSE'), tf: '1W' as const, offset: 1 };
    const c = newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: weekly });
    expect(conditionText(c, '1D')).toContain('1W');
    expect(conditionText(c, '1D')).toContain('week ago');
  });

  it('a side offset shifts the value it reads', () => {
    const k = ctx();
    const now = newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: valueOperand(0) });
    const back = newCondition('1D', { left: { ...indicatorOperand('CLOSE'), offset: 5 }, cmp: 'gt', right: valueOperand(0) });
    const a = Object.values(evaluateCondition(now, k, 120).values)[0];
    const b = Object.values(evaluateCondition(back, k, 120).values)[0];
    expect(a).not.toBeNull();
    expect(b).not.toBeNull();
    expect(a).not.toBe(b);
  });

  it('never reports a buy or sell word', () => {
    const c = newCondition('1W', { left: indicatorOperand('CLOSE'), cmp: 'crosses_above', right: { ...indicatorOperand('DONCHIAN', 'upper'), offset: 1 } });
    const banned = /\b(buy|sell|long|short|bullish|bearish|target|stop-loss|entry|exit|signal)\b/i;
    expect(conditionText(c, '1D')).not.toMatch(banned);
  });
});
