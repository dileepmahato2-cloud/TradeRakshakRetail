// What the rule builder offers (the same list in the Scanner, the Chart and the server), and the ready-made
// library. Every name here is checked against the forbidden words by tests/rules.test.ts.

import { COMPARATORS } from '../types/catalog';
import type { Comparator, ConditionNode, Timeframe } from '../types/strategy';
import { indicatorOperand, newCondition, newGroup, valueOperand } from './conditions';
import { FUNCTIONS } from './formula';
import { catalogMeta } from './indicators';
import { emptyRule, type RuleDefinition } from './rules';

/** Operators the rule builder offers (all of Chartink's): increasing / decreasing stay in the backtest wizard. */
export const RULE_COMPARATORS: Comparator[] = ['gt', 'lt', 'gte', 'lte', 'eq', 'neq', 'between', 'crosses_above', 'crosses_below'];

export interface LibraryRule { key: string; name: string; description: string; build: (tf: Timeframe) => RuleDefinition }

const ma = (id: string, period: number) => ({ ...indicatorOperand(id), params: { period } });
const formula = (text: string) => ({ kind: 'formula' as const, formula: text });
const one = (key: string, name: string, description: string, clauses: (tf: Timeframe) => ConditionNode[]): LibraryRule => ({
  key, name, description, build: (tf) => ({ ...emptyRule(tf), condition: newGroup('AND', clauses(tf)) }),
});

/** The ready-made library: plain rules a learner can open, read and change. */
export const LIBRARY: LibraryRule[] = [
  one('lib-weekly-trend', 'Weekly trend conditions', 'Weekly close above its 20-week EMA, the 10-week EMA above the 30-week EMA, and the daily close above its 50-day SMA.',
    () => [
      newCondition('1W', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: ma('EMA', 20) }),
      newCondition('1W', { left: ma('EMA', 10), cmp: 'gt', right: ma('EMA', 30) }),
      newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: ma('SMA', 50) }),
    ]),
  one('lib-macd-adx', 'MACD and ADX conditions', 'MACD line above its average line, ADX above 20, and +DI above −DI.',
    (tf) => [
      newCondition(tf, { left: indicatorOperand('MACD', 'line'), cmp: 'gt', right: indicatorOperand('MACD', 'signal') }),
      newCondition(tf, { left: indicatorOperand('ADX', 'adx'), cmp: 'gt', right: valueOperand(20) }),
      newCondition(tf, { left: indicatorOperand('ADX', 'plusDi'), cmp: 'gt', right: indicatorOperand('ADX', 'minusDi') }),
    ]),
  one('lib-ma-cross', 'Moving average cross', 'The 20-candle EMA moves from at or under the 50-candle EMA to above it.',
    (tf) => [newCondition(tf, { left: ma('EMA', 20), cmp: 'crosses_above', right: ma('EMA', 50) })]),
  one('lib-close-ema20', 'Close crosses above EMA 20', 'The close moves from at or under its 20-candle EMA to above it.',
    (tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'crosses_above', right: ma('EMA', 20) })]),
  one('lib-ema-9-21', 'EMA 9 crosses above EMA 21', 'The fast average moves above the slow one.',
    (tf) => [newCondition(tf, { left: ma('EMA', 9), cmp: 'crosses_above', right: ma('EMA', 21) })]),
  one('lib-sma-50-200', 'SMA 50 crosses above SMA 200', 'The 50-candle average moves above the 200-candle average.',
    (tf) => [newCondition(tf, { left: ma('SMA', 50), cmp: 'crosses_above', right: ma('SMA', 200) })]),
  one('lib-rsi-50', 'RSI 14 crosses above 50', 'Momentum moves from at or under 50 to above it.',
    (tf) => [newCondition(tf, { left: indicatorOperand('RSI'), cmp: 'crosses_above', right: valueOperand(50) })]),
  one('lib-rsi-30', 'RSI 14 crosses above 30', 'RSI leaves the area under 30.',
    (tf) => [newCondition(tf, { left: indicatorOperand('RSI'), cmp: 'crosses_above', right: valueOperand(30) })]),
  one('lib-macd', 'MACD line crosses above its average line', 'The MACD line moves above its 9-candle average line.',
    (tf) => [newCondition(tf, { left: indicatorOperand('MACD', 'line'), cmp: 'crosses_above', right: indicatorOperand('MACD', 'signal') })]),
  one('lib-stochrsi', 'Stoch RSI %K crosses above %D under 20', '%K moves above %D while %K is under 20.',
    (tf) => [
      newCondition(tf, { left: indicatorOperand('STOCHRSI', 'k'), cmp: 'crosses_above', right: indicatorOperand('STOCHRSI', 'd') }),
      newCondition(tf, { left: indicatorOperand('STOCHRSI', 'k'), cmp: 'lt', right: valueOperand(20) }),
    ]),
  one('lib-supertrend', 'Close crosses above Supertrend', 'The close moves above the Supertrend line.',
    (tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'crosses_above', right: indicatorOperand('SUPERTREND', 'value') })]),
  one('lib-adx', 'ADX above 25 with +DI above −DI', 'A strong direction (ADX over 25) with +DI over −DI.',
    (tf) => [
      newCondition(tf, { left: indicatorOperand('ADX', 'adx'), cmp: 'gt', right: valueOperand(25) }),
      newCondition(tf, { left: indicatorOperand('ADX', 'plusDi'), cmp: 'gt', right: indicatorOperand('ADX', 'minusDi') }),
    ]),
  one('lib-bb-upper', 'Close above the upper Bollinger band', 'The close is above the 20-candle upper band (2 standard deviations).',
    (tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gt', right: indicatorOperand('BB', 'upper') })]),
  one('lib-20-high', 'Close at a 20-candle high', 'The close is at or above the highest high of the last 20 candles before it.',
    (tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gte', right: formula('HIGHEST(High, 20)'), offset: 0 })]),
  one('lib-volume-2x', 'Volume more than twice its 20-candle average', 'Volume is above 2 × average volume (20).',
    (tf) => [newCondition(tf, { left: indicatorOperand('VOLUME'), cmp: 'gt', right: formula('AVG_VOLUME(20) * 2') })]),
  one('lib-3-of-5-up', 'Close above open in 3 of the last 5 candles', 'COUNT(Close > Open, 5) is 3 or more.',
    (tf) => [newCondition(tf, { left: formula('COUNT(Close > Open, 5)'), cmp: 'gte', right: valueOperand(3) })]),
  one('lib-cmf', 'Chaikin Money Flow above 0.1', 'CMF (20) is above 0.1.',
    (tf) => [newCondition(tf, { left: indicatorOperand('CMF'), cmp: 'gt', right: valueOperand(0.1) })]),
  one('lib-atr-pct', 'ATR 14 is more than 3% of the close', 'ATR(14) / Close × 100 is above 3.',
    (tf) => [newCondition(tf, { left: formula('ATR(14) / Close * 100'), cmp: 'gt', right: valueOperand(3) })]),
];

/** The builder's lists, served to the screen and the tests. */
export function catalogForRules() {
  return {
    indicators: catalogMeta(),
    functions: Object.entries(FUNCTIONS).map(([id, f]) => ({ id, label: f.label, help: f.help })),
    comparators: COMPARATORS.filter((c) => RULE_COMPARATORS.includes(c.id)),
    library: LIBRARY.map((l) => ({ key: l.key, name: l.name, description: l.description })),
  };
}
