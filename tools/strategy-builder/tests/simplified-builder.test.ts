// The simplified Strategy Builder's engine additions: a multiplier on either side, "N days ago" on either side,
// and the Qualify Date (the first candle of the current unbroken run of met candles). Plus the promise that a
// rule saved before any of this gives exactly the same answers and the same text.

import { describe, expect, it } from 'vitest';
import type { Candle } from '../src/types/backtest';
import type { ConditionNode } from '../src/types/strategy';
import { conditionText, evaluateCondition, indicatorOperand, matchCount, newCondition, newGroup, setMatch, SymbolContext, valueOperand } from '../src/core/conditions';
import { checkRule, emptyRule, evaluateRule, qualifySince, ruleContext, scanSymbols, type RuleDefinition } from '../src/core/rules';
import { parseScanText, scanText } from '../src/core/ruleTextParse';
import { isoToTs } from '../src/core/timeframes';
import { DEMO_CALENDAR } from './support/demoData';

const DAY = 86_400_000;
const T0 = isoToTs('2026-11-02');
const mk = (closes: number[]): Candle[] => closes.map((c, i) => ({ t: T0 + i * DAY, o: c, h: c + 1, l: c - 1, c, v: 1000 }));
const close = () => indicatorOperand('CLOSE');
const rule = (...clauses: ConditionNode[]): RuleDefinition => ({ ...emptyRule('1D'), condition: newGroup('AND', clauses) });
const ctxOf = (closes: number[]) => new SymbolContext('X', mk(closes), '1D', DEMO_CALENDAR);
const at = (c: ConditionNode, closes: number[]) => closes.map((_, i) => evaluateCondition(c, ctxOf(closes), i).result);

describe('multiplier on either side', () => {
  const closes = [100, 103, 106, 104];
  it('right side: Close > Close 1 day ago × 1.05 is "up more than 5%"', () => {
    const c = newCondition('1D', { left: close(), cmp: 'gt', right: { ...close(), offset: 1, multiplier: 1.05 } });
    // 103 > 105? no. 106 > 108.15? no. 104 > 111.3? no. Then a 10% jump: 115 > 109.2 yes.
    expect(at(c, [...closes, 115])).toEqual([false, false, false, false, true]);
  });
  it('left side: Close × 0.95 > EMA-free number', () => {
    const c = newCondition('1D', { left: { ...close(), multiplier: 0.95 }, cmp: 'gt', right: valueOperand(99) });
    expect(at(c, closes)).toEqual([false, false, true, false]); // 95, 97.85, 100.7, 98.8
  });
  it('the values shown in "why it matched" are after the multiplier, and named with it', () => {
    const c = newCondition('1D', { left: close(), cmp: 'gt', right: { ...indicatorOperand('SMA'), params: { period: 2 }, multiplier: 1.01 } });
    const r = evaluateCondition(c, ctxOf(closes), 1);
    expect(r.values['SMA(2) × 1.01']).toBeCloseTo(((100 + 103) / 2) * 1.01, 9);
  });
  it('is written into the text, and pastes back the same', () => {
    const c = newCondition('1D', { left: close(), cmp: 'gt', right: { ...close(), offset: 1, multiplier: 1.05 } });
    expect(conditionText(c, '1D')).toBe('Close > Close [1 day ago] × 1.05');
    const def = rule(c, newCondition('1D', { left: { ...indicatorOperand('VOLUME'), multiplier: 2 }, cmp: 'lt', right: indicatorOperand('AVG_VOLUME') }));
    const p = parseScanText(scanText(def));
    expect(p.ok).toBe(true);
    if (!p.ok) return;
    // The reader writes a right side "1 day ago" as the same reading in maths, AGO(Close, 1); after that
    // one step the text is stable, and the meaning never changed (checked on candles below).
    const once = scanText({ ...def, condition: p.condition });
    expect(once).toBe('When Close [1D] > [AGO(Close, 1)] × 1.05 AND Volume [1D] × 2 < Avg Volume(20)');
    const p2 = parseScanText(once);
    expect(p2.ok && scanText({ ...def, condition: p2.condition })).toBe(once);
    const [a, b] = p.condition.items as ConditionNode[];
    expect(b.left.multiplier).toBe(2);
    // The right side "1 day ago" comes back as the same reading (as maths), with its multiplier.
    expect(a.right.multiplier).toBe(1.05);
    const closes2 = [...closes, 115];
    expect(at(a, closes2)).toEqual(at(c, closes2));
  });
  it('refuses zero, a negative or a non-number', () => {
    for (const m of [0, -1, Number.NaN, 5000]) {
      const p = checkRule(rule(newCondition('1D', { left: close(), cmp: 'gt', right: { ...close(), multiplier: m } })), '1D');
      expect(p.some((x) => x.level === 'error' && /multiplies its right side/.test(x.message))).toBe(true);
    }
  });
});

describe('"N days ago" on either side', () => {
  const closes = [10, 11, 12, 13, 9];
  it('left side 2 days ago against the right side today', () => {
    const c = newCondition('1D', { left: { ...close(), offset: 2 }, cmp: 'gt', right: close() });
    expect(at(c, closes)).toEqual([false, false, false, false, true]); // 12 > 9 on the last day only
  });
  it('both sides back by different amounts', () => {
    const c = newCondition('1D', { left: { ...close(), offset: 1 }, cmp: 'gt', right: { ...close(), offset: 3 } });
    expect(at(c, closes)).toEqual([false, false, false, true, true]); // day 3: 12 > 10, day 4: 13 > 11
  });
});

describe('Qualify Date: first day of the current unbroken run', () => {
  const above = (n: number) => newCondition('1D', { left: close(), cmp: 'gt', right: valueOperand(n) });
  //              0   1   2   3   4   5   6   7
  const closes = [ 5, 12, 13,  6, 14, 15, 16, 17];
  it('starts after the last day the rule was not met', () => {
    const def = rule(above(10));
    const ctx = ruleContext('X', mk(closes), '1D', DEMO_CALENDAR);
    expect(qualifySince(def, ctx, 7)).toEqual({ index: 4, limited: false });
  });
  it('a stock met only today qualified today', () => {
    const def = rule(above(16));
    const ctx = ruleContext('X', mk(closes), '1D', DEMO_CALENDAR);
    expect(qualifySince(def, ctx, 7)).toEqual({ index: 7, limited: false });
  });
  it('a stock not met today has no Qualify Date', () => {
    const ctx = ruleContext('X', mk([...closes, 3]), '1D', DEMO_CALENDAR);
    expect(qualifySince(rule(above(10)), ctx, 8)).toBeNull();
  });
  it('says "limited" when the run reaches back to the first candle that could be judged', () => {
    const ctx = ruleContext('X', mk([20, 21, 22, 23]), '1D', DEMO_CALENDAR);
    expect(qualifySince(rule(above(10)), ctx, 3)).toEqual({ index: 0, limited: true });
    // An SMA(3) cannot be judged on the first two candles, so a run starting at candle 2 may be older.
    const sma = newCondition('1D', { left: close(), cmp: 'gt', right: { ...indicatorOperand('SMA'), params: { period: 3 } } });
    const ctx2 = ruleContext('X', mk([1, 2, 3, 4, 5, 6]), '1D', DEMO_CALENDAR);
    expect(qualifySince(rule(sma), ctx2, 5)).toEqual({ index: 2, limited: true });
  });
  it('agrees with the full candle-by-candle run', () => {
    const def = rule(above(10));
    const ctx = ruleContext('X', mk(closes), '1D', DEMO_CALENDAR);
    const run = evaluateRule(def, ctx);
    expect(run.firstMet[run.firstMet.length - 1]).toBe(qualifySince(def, ctx, 7)!.index);
  });
  it('a scan row carries it as the candle time, and nothing for a stock not met', () => {
    const data = new Map([['A', mk(closes)], ['B', mk([...closes.slice(0, 7), 2])]]);
    const rows = scanSymbols(rule(above(10)), data, '1D', DEMO_CALENDAR);
    const a = rows.find((r) => r.symbol === 'A')!;
    const b = rows.find((r) => r.symbol === 'B')!;
    expect(a.since).toBe(T0 + 4 * DAY);
    expect(a.sinceLimited).toBe(false);
    expect(b.met).toBe(false);
    expect(b.since).toBeNull();
  });
});

describe('rules saved before these changes', () => {
  // A rule as it was saved before multiplier existed: no multiplier key at all.
  const saved: RuleDefinition = JSON.parse(JSON.stringify(rule(
    newCondition('1D', { left: close(), cmp: 'gt', right: { ...indicatorOperand('EMA'), params: { period: 3 } } }),
    newCondition('1D', { left: indicatorOperand('RSI'), cmp: 'lt', right: valueOperand(70) }),
  )));
  const closes = [10, 11, 12, 11, 13, 14, 12, 15, 16, 17, 15, 18, 19, 20, 18, 21, 22, 23, 21, 24];
  it('give the same answer on every candle as with a multiplier of 1', () => {
    const withOne: RuleDefinition = JSON.parse(JSON.stringify(saved));
    for (const c of withOne.condition.items as ConditionNode[]) { c.left.multiplier = 1; c.right.multiplier = 1; }
    const ctx = ruleContext('X', mk(closes), '1D', DEMO_CALENDAR);
    expect(Array.from(evaluateRule(saved, ctx).met)).toEqual(Array.from(evaluateRule(withOne, ctx).met));
  });
  it('read exactly as before (no "× 1" anywhere)', () => {
    expect(scanText(saved)).toBe('When Close [1D] > EMA(3) AND RSI(14) [1D] < 70');
  });
});

describe('ALL of / ANY of picker reads what the group does', () => {
  const two = () => newGroup('AND', [newCondition('1D'), newCondition('1D')]);
  it('reads ALL for an AND group and ANY for an OR group', () => {
    const g = two();
    expect(matchCount(g)).toBe(0);
    const any = setMatch(g, g.id, 1);
    expect(any.op).toBe('OR');
    expect(matchCount(any)).toBe(1);
    expect(matchCount(setMatch(any, any.id, 0))).toBe(0);
  });
  it('reads ANY n for a counted group', () => {
    const g = newGroup('AND', [newCondition('1D'), newCondition('1D'), newCondition('1D')]);
    expect(matchCount(setMatch(g, g.id, 2))).toBe(2);
  });
});

describe('moving average "of" another price', () => {
  const candles: Candle[] = [10, 20, 30, 40].map((c, i) => ({ t: T0 + i * DAY, o: c - 5, h: c + 2, l: c - 3, c, v: 100 * (i + 1) }));
  const ctx = new SymbolContext('X', candles, '1D', DEMO_CALENDAR);
  const sma = (output: string) => ({ kind: 'indicator' as const, id: 'SMA', output, params: { period: 2 } });
  it('reads the chosen price; a saved SMA (no output, or "value") is still the close', () => {
    const v = (output: string) => ctx.valueAt(sma(output), '1D', 0, 3);
    expect(v('value')).toBe(35);
    expect(v('high')).toBe(37);
    expect(v('open')).toBe(30);
    expect(v('low')).toBe(32);
    expect(v('volume')).toBe(350);
    const saved = { kind: 'indicator' as const, id: 'SMA', params: { period: 2 } };
    expect(ctx.valueAt(saved, '1D', 0, 3)).toBe(35);
  });
  it('a saved close average reads as before; another price says which', () => {
    expect(conditionText(newCondition('1D', { left: sma('value'), cmp: 'gt', right: valueOperand(1) }), '1D')).toBe('SMA(2) > 1');
    expect(conditionText(newCondition('1D', { left: sma('volume'), cmp: 'gt', right: valueOperand(1) }), '1D')).toBe('SMA(2) of Volume > 1');
  });
  it('the text form reads back to the same choice', () => {
    const r = rule(newCondition('1D', { left: { ...sma('high'), id: 'EMA' }, cmp: 'lt', right: close() }));
    const back = parseScanText(scanText(r));
    if (!back.ok) throw new Error(back.error);
    const c = back.condition.items[0] as ConditionNode;
    expect(c.left).toMatchObject({ id: 'EMA', output: 'high', params: { period: 2 } });
  });
});
