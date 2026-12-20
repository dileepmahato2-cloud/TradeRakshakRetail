// "Stock passes all / any N of the below filters": the control that sets it, and the wording and
// evaluation that follow. The engine already counted an "any N" group; this covers setting one.

import { describe, expect, it } from 'vitest';
import { anyN, expressionText, joinsOf, newCondition, newGroup, setMatch, trimAtLeast } from '../src/core/conditions';
import type { GroupNode } from '../src/types/strategy';

const TF = '1D' as const;
const three = (): GroupNode => newGroup('AND', [newCondition(TF), newCondition(TF), newCondition(TF)]);

describe('setMatch', () => {
  it('"all" joins every filter with AND and clears any count', () => {
    const g = three();
    const anyTwo = setMatch(g, g.id, 2);
    const back = setMatch(anyTwo, anyTwo.id, 0);
    expect(back.op).toBe('AND');
    expect(joinsOf(back).slice(1).every((j) => j === 'AND')).toBe(true);
    expect(back.atLeast).toBeUndefined();
    expect(anyN(back)).toBe(0);
  });

  it('"any one" is a plain OR with no count', () => {
    const g = three();
    const next = setMatch(g, g.id, 1);
    expect(next.op).toBe('OR');
    expect(next.atLeast).toBeUndefined();
    expect(anyN(next)).toBe(0);                   // anyN reports 0 for a plain OR
  });

  it('"any 2" is OR with the count, and the engine reads it back', () => {
    const g = three();
    const next = setMatch(g, g.id, 2);
    expect(next.op).toBe('OR');
    expect(next.atLeast).toBe(2);
    expect(anyN(next)).toBe(2);
    expect(joinsOf(next).slice(1).every((j) => j === 'OR')).toBe(true);
  });

  it('clamps a count above the number of filters, so the group stays reachable', () => {
    const g = three();
    expect(setMatch(g, g.id, 9).atLeast).toBe(3);
  });

  it('counts only enabled filters when clamping', () => {
    const g = three();
    g.items[2].enabled = false;
    expect(setMatch(g, g.id, 3).atLeast).toBe(2);
  });

  it('switching back to all removes the count rather than leaving it unused', () => {
    const g = three();
    const anyTwo = setMatch(g, g.id, 2);
    expect(setMatch(anyTwo, anyTwo.id, 0)).not.toHaveProperty('atLeast');
  });

  it('sets the mode on a nested bracket, leaving the root alone', () => {
    const inner = newGroup('AND', [newCondition(TF), newCondition(TF)]);
    const root = newGroup('AND', [newCondition(TF), inner]);
    const next = setMatch(root, inner.id, 2);
    expect(next.op).toBe('AND');
    const landed = next.items[1] as GroupNode;
    expect(landed.atLeast).toBe(2);
    expect(landed.op).toBe('OR');
  });
});

describe('trimAtLeast', () => {
  it('leaves a count that the group can still meet', () => {
    const g = setMatch(three(), three().id, 2);
    expect(trimAtLeast({ ...g, atLeast: 2 }).atLeast).toBe(2);
  });

  it('brings a count down when filters are removed', () => {
    const g = three();
    const anyThree = setMatch(g, g.id, 3);
    const smaller: GroupNode = { ...anyThree, items: anyThree.items.slice(0, 2) };
    expect(trimAtLeast(smaller).atLeast).toBe(2);
  });

  it('drops the count entirely when fewer than two filters are left', () => {
    const g = three();
    const anyThree = setMatch(g, g.id, 3);
    const tiny: GroupNode = { ...anyThree, items: anyThree.items.slice(0, 1) };
    expect(trimAtLeast(tiny).atLeast).toBeUndefined();
  });

  it('ignores a group that has no count', () => {
    const g = three();
    expect(trimAtLeast(g)).toBe(g);
  });
});

describe('plain English follows the mode', () => {
  it('reads an any-N group as "at least N of"', () => {
    const g = three();
    const next = setMatch(g, g.id, 2);
    expect(expressionText(next, TF)).toMatch(/^at least 2 of \(/);
  });

  it('reads an all group with AND instead', () => {
    const g = three();
    const next = setMatch(g, g.id, 0);
    expect(expressionText(next, TF)).toContain(' AND ');
    expect(expressionText(next, TF)).not.toMatch(/at least/);
  });
});
