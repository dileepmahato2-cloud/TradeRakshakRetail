import { describe, expect, it } from 'vitest';
import type { Candle } from '../src/types/backtest';
import type { GroupNode, TreeNode } from '../src/types/strategy';
import { evaluateGroup, expressionText, indicatorOperand, newCondition, newGroup, valueOperand } from '../src/core/conditions';
import { DAY_MS, isoToTs, type TradingCalendar } from '../src/core/timeframes';
import { checkRule, emptyRule, evaluateRule, explain, ruleContext, type RuleDefinition } from '../src/core/rules';

// "Stock passes any N of the below filters": the Scanner's group header. Checked on one candle with
// clauses whose answers are known: close = 100, so "close > x" is met exactly when x < 100.

const WEEKDAYS: TradingCalendar = { name: 'weekdays', isTradingDay: (t) => { const d = new Date(t).getUTCDay(); return d !== 0 && d !== 6; } };
const candles: Candle[] = [{ t: isoToTs('2024-01-02'), o: 100, h: 101, l: 99, c: 100, v: 1000 }];
const ctx = () => ruleContext('TEST', candles, '1D', WEEKDAYS);
const closeAbove = (x: number, enabled = true) =>
  ({ ...newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: valueOperand(x) }), enabled });
/** Three clauses: met, met, not met. */
const three = () => [closeAbove(50), closeAbove(90), closeAbove(150)];
const anyOf = (n: number, items: TreeNode[] = three()): GroupNode => ({ ...newGroup('OR', items), atLeast: n });
const rule = (g: GroupNode): RuleDefinition => ({ ...emptyRule('1D'), condition: g });

describe('any N of a group', () => {
  it('counts met filters: any 1 and any 2 of (met, met, not met) are met, any 3 is not', () => {
    expect(evaluateGroup(anyOf(1), ctx(), 0).result).toBe(true);
    expect(evaluateGroup(anyOf(2), ctx(), 0).result).toBe(true);
    expect(evaluateGroup(anyOf(3), ctx(), 0).result).toBe(false);
  });

  it('gives the same answer in the fast evaluator the scans use', () => {
    for (const n of [1, 2, 3]) {
      const run = evaluateRule(rule(anyOf(n)), ctx());
      expect(run.met[0], `any ${n}`).toBe(evaluateGroup(anyOf(n), ctx(), 0).result ? 1 : 0);
    }
  });

  it('skips switched-off filters: any 2 of (met, met off, not met) is not met', () => {
    const g = anyOf(2, [closeAbove(50), closeAbove(90, false), closeAbove(150)]);
    expect(evaluateGroup(g, ctx(), 0).result).toBe(false);
    expect(evaluateRule(rule(g), ctx()).met[0]).toBe(0);
  });

  it('holds "all" sub-groups: any 1 of (all of met+not met, all of met+met) is met', () => {
    const g = anyOf(1, [newGroup('AND', [closeAbove(50), closeAbove(150)]), newGroup('AND', [closeAbove(50), closeAbove(90)])]);
    expect(evaluateRule(rule(g), ctx()).met[0]).toBe(1);
    const none = anyOf(1, [newGroup('AND', [closeAbove(50), closeAbove(150)]), newGroup('AND', [closeAbove(150)])]);
    expect(evaluateRule(rule(none), ctx()).met[0]).toBe(0);
  });

  it('returns every clause\'s values, not only the first ones met', () => {
    const e = explain(rule(anyOf(1)), ctx(), 0);
    expect(e.met).toBe(true);
    expect(e.clauses.map((c) => c.met)).toEqual([true, true, false]);
  });

  it('refuses a group that asks for more filters than it has switched on', () => {
    const problems = checkRule(rule(anyOf(3, [closeAbove(50), closeAbove(90)])), '1D');
    expect(problems.some((p) => p.level === 'error' && /any 3 .* only 2/.test(p.message))).toBe(true);
    expect(checkRule(rule(anyOf(2, [closeAbove(50), closeAbove(90)])), '1D').filter((p) => p.level === 'error')).toEqual([]);
  });

  it('writes the group in plain English', () => {
    expect(expressionText(anyOf(2), '1D')).toMatch(/^at least 2 of \(.+; .+; .+\)$/);
  });

  it('treats a missing or 1 atLeast as a plain OR, so rules saved before it judge the same', () => {
    const plain = newGroup('OR', three());
    expect(evaluateGroup(plain, ctx(), 0).result).toBe(evaluateGroup(anyOf(1), ctx(), 0).result);
    expect(expressionText(plain, '1D')).toBe(expressionText(anyOf(1), '1D'));
  });
});

// Keep the day constant referenced so the import stays meaningful if candles grow later.
void DAY_MS;
