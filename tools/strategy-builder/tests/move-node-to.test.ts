// Moving a condition or bracket between groups - what a drag and drop does on the Scanner,
// the Chart's condition markers and the Strategy Builder wizard, which all share this tree.

import { describe, expect, it } from 'vitest';
import {
  canMoveInto, depthOfGroup, findNode, holdsNode, joinsOf, moveNodeTo, newCondition, newGroup, parentOf,
} from '../src/core/conditions';
import type { GroupNode, TreeNode } from '../src/types/strategy';

const TF = '1D' as const;

/** A root of three plain conditions, so positions are easy to read in the assertions. */
function flat(): GroupNode {
  return newGroup('AND', [newCondition(TF), newCondition(TF), newCondition(TF)]);
}

/** Root holding two conditions and a bracket of two, the shape a nested scan really has. */
function nested(): GroupNode {
  return newGroup('AND', [
    newCondition(TF),
    newCondition(TF),
    newGroup('OR', [newCondition(TF), newCondition(TF)]),
  ]);
}

const ids = (g: GroupNode): string[] => g.items.map((x) => x.id);
const bracketOf = (g: GroupNode): GroupNode => g.items.find((x): x is GroupNode => x.type === 'group')!;

describe('tree lookups', () => {
  it('finds a node at any depth, and the group holding it', () => {
    const root = nested();
    const inner = bracketOf(root).items[0];
    expect(findNode(root, inner.id)?.id).toBe(inner.id);
    expect(parentOf(root, inner.id)?.id).toBe(bracketOf(root).id);
    expect(parentOf(root, root.items[0].id)?.id).toBe(root.id);
  });

  it('reports no parent for the root and for an id that is not there', () => {
    const root = nested();
    expect(parentOf(root, root.id)).toBeNull();
    expect(parentOf(root, 'nope')).toBeNull();
    expect(findNode(root, 'nope')).toBeNull();
  });

  it('knows what a bracket contains, and how deep a group sits', () => {
    const root = nested();
    const b = bracketOf(root);
    expect(holdsNode(b, b.items[1].id)).toBe(true);
    expect(holdsNode(b, root.items[0].id)).toBe(false);
    expect(depthOfGroup(root, root.id)).toBe(1);
    expect(depthOfGroup(root, b.id)).toBe(2);
    expect(depthOfGroup(root, 'nope')).toBe(0);
  });
});

describe('moveNodeTo inside one group', () => {
  it('moves an item later, accounting for the gap it leaves behind', () => {
    const root = flat();
    const [a, b, c] = ids(root);
    // Dropping the first item onto index 2 means "after b", not "after c".
    expect(ids(moveNodeTo(root, a, root.id, 2))).toEqual([b, a, c]);
  });

  it('moves an item earlier', () => {
    const root = flat();
    const [a, b, c] = ids(root);
    expect(ids(moveNodeTo(root, c, root.id, 0))).toEqual([c, a, b]);
  });

  it('sends an item to the end when dropped past the last row', () => {
    const root = flat();
    const [a, b, c] = ids(root);
    expect(ids(moveNodeTo(root, a, root.id, root.items.length))).toEqual([b, c, a]);
  });

  it('changes nothing when the item is dropped where it already is', () => {
    const root = flat();
    const a = ids(root)[0];
    expect(moveNodeTo(root, a, root.id, 0)).toBe(root);
    expect(moveNodeTo(root, a, root.id, 1)).toBe(root);
  });

  it('leaves the original tree untouched', () => {
    const root = flat();
    const before = ids(root);
    moveNodeTo(root, before[0], root.id, 2);
    expect(ids(root)).toEqual(before);
  });
});

describe('moveNodeTo between groups', () => {
  it('moves a condition out of a bracket into the root', () => {
    const root = nested();
    const b = bracketOf(root);
    const moved = b.items[0].id;
    const next = moveNodeTo(root, moved, root.id, 0);
    expect(ids(next)[0]).toBe(moved);
    expect(bracketOf(next).items.map((x) => x.id)).not.toContain(moved);
    expect(bracketOf(next).items).toHaveLength(1);
  });

  it('moves a condition from the root into a bracket', () => {
    const root = nested();
    const moved = root.items[0].id;
    const next = moveNodeTo(root, moved, bracketOf(root).id, 0);
    expect(bracketOf(next).items[0].id).toBe(moved);
    expect(ids(next)).not.toContain(moved);
    expect(next.items).toHaveLength(2);
  });

  it('keeps one connector per item in both groups', () => {
    const root = nested();
    const moved = root.items[0].id;
    const next = moveNodeTo(root, moved, bracketOf(root).id, 0);
    expect(joinsOf(next)).toHaveLength(next.items.length);
    expect(joinsOf(bracketOf(next))).toHaveLength(bracketOf(next).items.length);
  });
});

describe('moveNodeTo refuses a move that would break the tree', () => {
  it('will not drop a bracket inside itself', () => {
    const root = nested();
    const b = bracketOf(root);
    expect(moveNodeTo(root, b.id, b.id, 0)).toBe(root);
  });

  it('will not drop a bracket into its own contents', () => {
    const root = newGroup('AND', [
      newCondition(TF),
      newGroup('OR', [newCondition(TF), newGroup('AND', [newCondition(TF)])]),
    ]);
    const outer = bracketOf(root);
    const inner = outer.items.find((x): x is GroupNode => x.type === 'group')!;
    expect(moveNodeTo(root, outer.id, inner.id, 0)).toBe(root);
  });

  it('will not nest a bracket deeper than the limit', () => {
    const root = newGroup('AND', [
      newGroup('OR', [newCondition(TF)]),
      newGroup('OR', [newGroup('AND', [newCondition(TF)])]),
    ]);
    const plain = root.items[0] as GroupNode;              // one level tall
    const deep = root.items[1] as GroupNode;               // already holds a bracket
    const innerOfDeep = deep.items[0] as GroupNode;
    // innerOfDeep sits at depth 3; a bracket inside it would reach 4.
    expect(depthOfGroup(root, innerOfDeep.id)).toBe(3);
    expect(moveNodeTo(root, plain.id, innerOfDeep.id, 0, 3)).toBe(root);
    // The same move is fine when the tree is allowed to be deeper.
    expect(moveNodeTo(root, plain.id, innerOfDeep.id, 0, 4)).not.toBe(root);
  });

  it('allows a plain condition at the deepest level, which adds no depth', () => {
    const root = newGroup('AND', [
      newCondition(TF),
      newGroup('OR', [newGroup('AND', [newCondition(TF)])]),
    ]);
    const deepest = (root.items[1] as GroupNode).items[0] as GroupNode;
    const next = moveNodeTo(root, root.items[0].id, deepest.id, 0, 3);
    expect(next).not.toBe(root);
    expect((next.items[0] as GroupNode).items).toHaveLength(1);
  });

  it('ignores an unknown node, an unknown target and a node dropped on itself', () => {
    const root = nested();
    const a = ids(root)[0];
    expect(moveNodeTo(root, 'nope', root.id, 0)).toBe(root);
    expect(moveNodeTo(root, a, 'nope', 0)).toBe(root);
    expect(moveNodeTo(root, a, a, 0)).toBe(root);
  });

  it('ignores a drop onto a condition, which cannot hold anything', () => {
    const root = nested();
    const [a, b] = ids(root);
    expect(moveNodeTo(root, a, b, 0)).toBe(root);
  });

  it('will not move the root itself', () => {
    const root = nested();
    expect(moveNodeTo(root, root.id, bracketOf(root).id, 0)).toBe(root);
  });
});

describe('canMoveInto, which decides the cursor before the item lands', () => {
  it('accepts an ordinary move between groups, in both directions', () => {
    const root = nested();
    const b = bracketOf(root);
    expect(canMoveInto(root, root.items[0].id, b.id)).toBe(true);
    expect(canMoveInto(root, b.items[0].id, root.id)).toBe(true);
  });

  it('accepts a drop back into the item\'s own group, which moveNodeTo then ignores', () => {
    const root = flat();
    const a = ids(root)[0];
    expect(canMoveInto(root, a, root.id)).toBe(true);
    expect(moveNodeTo(root, a, root.id, 0)).toBe(root);
  });

  it('refuses the same moves moveNodeTo refuses', () => {
    const root = nested();
    const b = bracketOf(root);
    expect(canMoveInto(root, b.id, b.id)).toBe(false);
    expect(canMoveInto(root, b.id, b.items[0].id)).toBe(false);
    expect(canMoveInto(root, root.id, b.id)).toBe(false);
    expect(canMoveInto(root, 'nope', root.id)).toBe(false);
    expect(canMoveInto(root, ids(root)[0], 'nope')).toBe(false);
  });

  it('refuses a bracket that would nest past the limit, and allows it when the limit is higher', () => {
    const root = newGroup('AND', [
      newGroup('OR', [newCondition(TF)]),
      newGroup('OR', [newGroup('AND', [newCondition(TF)])]),
    ]);
    const plain = root.items[0] as GroupNode;
    const innerOfDeep = (root.items[1] as GroupNode).items[0] as GroupNode;
    expect(canMoveInto(root, plain.id, innerOfDeep.id, 3)).toBe(false);
    expect(canMoveInto(root, plain.id, innerOfDeep.id, 4)).toBe(true);
  });
});

describe('the moved node keeps its own contents', () => {
  it('carries a bracket and its conditions across in one piece', () => {
    const root = newGroup('AND', [
      newGroup('OR', [newCondition(TF), newCondition(TF)]),
      newGroup('AND', [newCondition(TF)]),
    ]);
    const first = root.items[0] as GroupNode;
    const second = root.items[1] as GroupNode;
    const inner = first.items.map((x: TreeNode) => x.id);

    const next = moveNodeTo(root, first.id, second.id, 0, 3);
    const landed = (next.items[0] as GroupNode).items[0] as GroupNode;
    expect(landed.id).toBe(first.id);
    expect(landed.items.map((x: TreeNode) => x.id)).toEqual(inner);
    expect(next.items).toHaveLength(1);
  });
});
