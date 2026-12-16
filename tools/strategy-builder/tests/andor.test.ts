import { describe, expect, it } from 'vitest';
import type { Candle } from '../src/types/backtest';
import type { ConditionNode, GroupNode } from '../src/types/strategy';
import {
  addChild, duplicateNode, evaluateGroup, expressionText, indicatorOperand, isMixed, joinsOf, newCondition, newGroup,
  removeNode, segmentsOf, setAllJoins, setJoin, SymbolContext, valueOperand,
} from '../src/core/conditions';
import { isoToTs } from '../src/core/timeframes';

const cal = { name: 'all', isTradingDay: () => true };
const candles: Candle[] = [{ t: isoToTs('2024-01-01'), o: 10, h: 11, l: 9, c: 10, v: 1 }];
const ctx = new SymbolContext('X', candles, '1D', cal);
/** A condition that is simply true or false: Close (10) > 5 or Close > 50. */
const c = (truth: boolean, label: number): ConditionNode =>
  newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: truth ? 'gt' : 'lt', right: valueOperand(label) });

describe('AND / OR connectors', () => {
  it('applies AND before OR: A AND B OR C = (A AND B) OR C', () => {
    // A=true, B=false, C=false. A OR B AND C = T OR (F AND F) = true (reading left to right would wrongly give false).
    const g = newGroup('AND', [c(true, 1), c(false, 2), c(false, 3)]);
    let r = setJoin(g, g.id, 1, 'OR'); // A OR B AND C
    expect(evaluateGroup(r, ctx, 0).result).toBe(true);
    expect(expressionText(r, '1D')).toBe('Close > 1 OR (Close < 2 AND Close < 3)');
    r = setJoin(g, g.id, 2, 'OR'); // A AND B OR C  with A=T,B=F,C=F -> F
    expect(evaluateGroup(r, ctx, 0).result).toBe(false);
    expect(segmentsOf(r).map((s) => s.length)).toEqual([2, 1]);
  });

  it('keeps connectors in place when items are added, duplicated and removed', () => {
    let g: GroupNode = newGroup('AND', [c(true, 1), c(true, 2), c(true, 3)]);
    g = setJoin(g, g.id, 2, 'OR');
    expect(joinsOf(g).slice(1)).toEqual(['AND', 'OR']);
    expect(isMixed(g)).toBe(true);
    g = addChild(g, g.id, c(true, 4));
    expect(joinsOf(g).slice(1)).toEqual(['AND', 'OR', 'OR']);
    g = removeNode(g, g.items[0].id);
    expect(joinsOf(g).slice(1)).toEqual(['OR', 'OR']);
    g = duplicateNode(g, g.items[1].id);
    expect(g.items).toHaveLength(4);
    g = setAllJoins(g, g.id, 'AND');
    expect(isMixed(g)).toBe(false);
    expect(g.op).toBe('AND');
  });

  it('loads strategies saved before connectors existed (op only)', () => {
    const legacy = { type: 'group', id: 'g', op: 'OR', enabled: true, items: [c(false, 1), c(true, 2)] } as GroupNode;
    expect(joinsOf(legacy)).toEqual(['OR', 'OR']);
    expect(evaluateGroup(legacy, ctx, 0).result).toBe(true); // Close<1 is false OR Close>2 is true
  });

  it('skips a disabled condition together with its connector', () => {
    let g = newGroup('AND', [c(true, 1), c(false, 2), c(true, 3)]);
    g = setJoin(g, g.id, 1, 'OR');
    g = { ...g, items: g.items.map((x, i) => (i === 1 ? { ...x, enabled: false } : x)) };
    expect(expressionText(g, '1D')).toBe('Close > 1 AND Close > 3');
    expect(evaluateGroup(g, ctx, 0).result).toBe(true);
  });
});
