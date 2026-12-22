// Condition tree utilities, logic-expression formatting and the evaluator
// (LLD module core.conditions).

import type { Candle } from '../types/backtest';
import { comparatorMeta } from '../types/catalog';
import type {
  Comparator, ConditionNode, GroupNode, Join, Operand, Timeframe, TreeNode,
} from '../types/strategy';
import { defaultParams, getIndicator, toOHLCV, type OHLCV } from './indicators';
import { evalFormula, parseFormula } from './formula';
import { alignClosed, resample, tfLength, tfMinutes, type TradingCalendar } from './timeframes';

// ---------------------------------------------------------------- ids & factories

export const makeId = (): string => {
  try {
    if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) return crypto.randomUUID().slice(0, 12);
  } catch { /* fall through */ }
  return Math.random().toString(36).slice(2, 14);
};

export const indicatorOperand = (id: string, output?: string): Operand => {
  const d = getIndicator(id);
  return { kind: 'indicator', id, output: output ?? d?.outputs[0]?.key, params: defaultParams(id) };
};
export const valueOperand = (value: number): Operand => ({ kind: 'value', value });

export const newCondition = (tf: Timeframe, partial: Partial<ConditionNode> = {}): ConditionNode => ({
  type: 'condition',
  id: makeId(),
  left: indicatorOperand('RSI'),
  cmp: 'gte',
  right: valueOperand(50),
  tf,
  candle: 'completed',
  offset: 0,
  enabled: true,
  ...partial,
});

export const newGroup = (op: 'AND' | 'OR' = 'AND', items: TreeNode[] = []): GroupNode =>
  ({ type: 'group', id: makeId(), op, items, enabled: true });

// ---------------------------------------------------------------- tree editing (immutable)

export function mapTree(node: GroupNode, id: string, fn: (n: TreeNode) => TreeNode | null): GroupNode {
  const items: TreeNode[] = [];
  for (const it of node.items) {
    if (it.id === id) {
      const r = fn(it);
      if (r) items.push(r);
    } else if (it.type === 'group') {
      items.push(mapTree(it, id, fn));
    } else {
      items.push(it);
    }
  }
  return { ...node, items };
}

export const updateNode = (root: GroupNode, id: string, patch: (n: TreeNode) => TreeNode): GroupNode =>
  root.id === id ? (patch(root) as GroupNode) : mapTree(root, id, patch);

/** Connector before each item (index 0 is unused but kept so indexes line up). */
export const joinsOf = (g: GroupNode): Join[] => g.items.map((_, i) => (i === 0 ? g.op : g.joins?.[i] ?? g.op));

/** Rebuilds a group with explicit connectors; `op` follows them when they are all the same. */
function withJoins(g: GroupNode, items: TreeNode[], joins: Join[]): GroupNode {
  const j = joins.slice(0, items.length);
  const rest = j.slice(1);
  const op: Join = rest.length && rest.every((x) => x === rest[0]) ? rest[0] : g.op;
  return { ...g, items, joins: j, op };
}

function walkGroup(root: GroupNode, fn: (g: GroupNode) => GroupNode | null): GroupNode {
  const visit = (g: GroupNode): GroupNode => {
    const r = fn(g);
    if (r) return r;
    return { ...g, items: g.items.map((x) => (x.type === 'group' ? visit(x) : x)) };
  };
  return visit(root);
}

export const removeNode = (root: GroupNode, id: string): GroupNode => walkGroup(root, (g) => {
  const idx = g.items.findIndex((x) => x.id === id);
  if (idx < 0) return null;
  const joins = joinsOf(g);
  joins.splice(idx === 0 ? 1 : idx, 1);
  return withJoins(g, g.items.filter((_, i) => i !== idx), joins);
});

/** Sets one connector: the one placed before item `index` of group `groupId`. */
export const setJoin = (root: GroupNode, groupId: string, index: number, join: Join): GroupNode => walkGroup(root, (g) => {
  if (g.id !== groupId) return null;
  const joins = joinsOf(g);
  joins[index] = join;
  return withJoins(g, g.items, joins);
});

/** Sets every connector of a group at once ("join all with AND / OR"). */
export const setAllJoins = (root: GroupNode, groupId: string, join: Join): GroupNode => walkGroup(root, (g) =>
  (g.id === groupId ? { ...g, op: join, joins: g.items.map(() => join) } : null));

/**
 * Sets how many of a group's filters must be met: 0 for all of them, 1 for any one, N for any N.
 *
 * <p>The one place that keeps `op`, `joins` and `atLeast` agreeing. "All" is AND throughout; anything
 * else is OR throughout, because {@link anyN} only counts for an OR group, and a count left on an AND
 * group would be ignored while still showing in the saved rule.
 *
 * <p>N is clamped to the enabled items: "any 5 of 3" can never be met, and a group that later loses
 * items has its count brought down by {@link trimAtLeast} rather than becoming unsatisfiable.
 */
export function setMatch(root: GroupNode, groupId: string, n: number): GroupNode {
  const joined = setAllJoins(root, groupId, n === 0 ? 'AND' : 'OR');
  return updateNode(joined, groupId, (node) => {
    const g = node as GroupNode;
    const enabled = g.items.filter((x) => x.enabled).length;
    const want = Math.min(Math.max(0, Math.trunc(n)), Math.max(enabled, 0));
    if (want >= 2) return { ...g, atLeast: want };
    const next = { ...g };
    delete next.atLeast;
    return next;
  });
}

/** Brings an "any N" down when the group no longer holds N enabled items, so it stays reachable. */
export function trimAtLeast(g: GroupNode): GroupNode {
  const need = anyN(g);
  if (!need) return g;
  const enabled = g.items.filter((x) => x.enabled).length;
  if (need <= enabled) return g;
  const next = { ...g };
  if (enabled >= 2) next.atLeast = enabled;
  else delete next.atLeast;
  return next;
}

export const isMixed = (g: GroupNode): boolean => {
  const j = joinsOf(g).filter((_, i) => i > 0 && g.items[i].enabled);
  return j.includes('AND') && j.includes('OR');
};

export function cloneWithNewIds<T extends TreeNode>(n: T): T {
  if (n.type === 'group') return { ...n, id: makeId(), items: n.items.map(cloneWithNewIds) } as T;
  return { ...n, id: makeId(), left: { ...n.left }, right: { ...n.right } } as T;
}

export const duplicateNode = (root: GroupNode, id: string): GroupNode => walkGroup(root, (g) => {
  const idx = g.items.findIndex((x) => x.id === id);
  if (idx < 0) return null;
  const joins = joinsOf(g);
  const items = [...g.items];
  items.splice(idx + 1, 0, cloneWithNewIds(g.items[idx]));
  joins.splice(idx + 1, 0, idx > 0 ? joins[idx] : joins[1] ?? g.op);
  return withJoins(g, items, joins);
});

export function moveNode(root: GroupNode, id: string, delta: -1 | 1): GroupNode {
  const walk = (g: GroupNode): GroupNode => {
    const idx = g.items.findIndex((x) => x.id === id);
    if (idx >= 0) {
      const to = idx + delta;
      if (to < 0 || to >= g.items.length) return g;
      const items = [...g.items];
      [items[idx], items[to]] = [items[to], items[idx]];
      return { ...g, items };
    }
    return { ...g, items: g.items.map((x) => (x.type === 'group' ? walk(x) : x)) };
  };
  return walk(root);
}

/** The node with this id, anywhere in the tree, or null. */
export function findNode(root: GroupNode, id: string): TreeNode | null {
  if (root.id === id) return root;
  for (const it of root.items) {
    if (it.id === id) return it;
    if (it.type === 'group') {
      const hit = findNode(it, id);
      if (hit) return hit;
    }
  }
  return null;
}

/** The group holding this id, or null when the id is the root or absent. */
export function parentOf(root: GroupNode, id: string): GroupNode | null {
  if (root.items.some((x) => x.id === id)) return root;
  for (const it of root.items) {
    if (it.type === 'group') {
      const hit = parentOf(it, id);
      if (hit) return hit;
    }
  }
  return null;
}

/** Whether `node` is, or anywhere contains, `id`. */
export function holdsNode(node: TreeNode, id: string): boolean {
  if (node.id === id) return true;
  return node.type === 'group' && node.items.some((x) => holdsNode(x, id));
}

/** How deep a group sits, counting the root as 1; 0 when it is not in the tree. */
export function depthOfGroup(root: GroupNode, id: string, at = 1): number {
  if (root.id === id) return at;
  for (const it of root.items) {
    if (it.type === 'group') {
      const hit = depthOfGroup(it, id, at + 1);
      if (hit) return hit;
    }
  }
  return 0;
}

/** Inserts an item at a position; its connector repeats the group's last connector. */
const insertAt = (root: GroupNode, groupId: string, child: TreeNode, index: number): GroupNode => walkGroup(root, (g) => {
  if (g.id !== groupId) return null;
  const joins = joinsOf(g);
  const items = [...g.items];
  const i = Math.max(0, Math.min(index, items.length));
  items.splice(i, 0, child);
  // Index 0 carries no connector of its own, so an insert at the front takes slot 1, as removeNode does.
  joins.splice(i === 0 ? 1 : i, 0, joins.length > 1 ? joins[joins.length - 1] : g.op);
  return withJoins(g, items, joins);
});

/**
 * Whether a group would take this node, so a drag can show the right cursor before it lands.
 *
 * <p>False for a move that makes no sense or would break the tree: onto itself, into its own contents
 * (which would take the bracket out of the tree with it), or nested deeper than `maxDepth`. The
 * caller passes the limit, as LIMITS lives in validation.ts and that module already imports this one.
 *
 * <p>A no-op move - dropping an item back where it already sits - is still a legal target, and is
 * what {@link moveNodeTo} quietly ignores.
 */
export function canMoveInto(root: GroupNode, id: string, targetGroupId: string, maxDepth = 3): boolean {
  const node = findNode(root, id);
  const target = findNode(root, targetGroupId);
  if (!node || !target || target.type !== 'group' || id === targetGroupId) return false;
  if (id === root.id) return false;
  if (holdsNode(node, targetGroupId)) return false;
  const targetDepth = depthOfGroup(root, targetGroupId);
  if (!targetDepth) return false;
  if (node.type === 'group' && targetDepth + groupDepth(node) > maxDepth) return false;
  return !!parentOf(root, id);
}

/**
 * Moves a condition or bracket to a position in any group - what a drag and drop does.
 *
 * <p>{@link moveNode} only swaps with a neighbour inside one group, so it cannot express "out of this
 * bracket and into that one". Connectors travel with the items, as on every other edit.
 *
 * <p>Returns the tree unchanged for a move {@link canMoveInto} refuses, and for a drop that would
 * put the item back where it already is, so a stray drop is simply ignored.
 */
export function moveNodeTo(root: GroupNode, id: string, targetGroupId: string, index: number, maxDepth = 3): GroupNode {
  if (!canMoveInto(root, id, targetGroupId, maxDepth)) return root;
  const node = findNode(root, id)!;
  const target = findNode(root, targetGroupId) as GroupNode;

  const from = parentOf(root, id);
  if (!from) return root;

  let to = Math.max(0, Math.min(index, target.items.length));
  if (from.id === targetGroupId) {
    const at = from.items.findIndex((x) => x.id === id);
    if (to > at) to -= 1;            // the gap closes behind the item once it is lifted out
    if (to === at) return root;
  }
  return insertAt(removeNode(root, id), targetGroupId, node, to);
}

/** Appends an item; its connector repeats the group's last connector. */
export const addChild = (root: GroupNode, groupId: string, child: TreeNode): GroupNode => walkGroup(root, (g) => {
  if (g.id !== groupId) return null;
  const joins = joinsOf(g);
  return withJoins(g, [...g.items, child], [...joins, joins.length > 1 ? joins[joins.length - 1] : g.op]);
});

/**
 * Splits a group into its OR-alternatives: runs of enabled items joined by AND.
 * A disabled item drops out together with its own connector.
 */
export function segmentsOf(g: GroupNode): TreeNode[][] {
  const joins = joinsOf(g);
  const segs: TreeNode[][] = [];
  g.items.forEach((it, i) => {
    if (!it.enabled) return;
    if (!segs.length || joins[i] === 'OR') segs.push([]);
    segs[segs.length - 1].push(it);
  });
  return segs;
}

/** N for an "any N of" group (N of 2 or more), else 0: such a group counts its met items instead of joining them. */
export const anyN = (g: GroupNode): number =>
  (g.op === 'OR' && Number.isInteger(g.atLeast) && (g.atLeast as number) > 1 ? (g.atLeast as number) : 0);

/**
 * How many of a group's conditions must be true, as the "ALL of / ANY of" picker shows it: 0 for all,
 * 1 for any one, N for any N. "Any one" is stored as OR throughout with no count ({@link setMatch}), so
 * {@link anyN} alone reads it as 0 and the picker used to fall back to "all" while the group was judged
 * as "any". A group with mixed AND / OR connectors reads as 0 here; its connectors say what it does.
 */
export const matchCount = (g: GroupNode): number => {
  const n = anyN(g);
  if (n) return n;
  const live = g.items.map((x, i) => ({ x, i })).filter(({ x }) => x.enabled);
  if (live.length < 2) return 0;
  const joins = joinsOf(g);
  return live.slice(1).every(({ i }) => joins[i] === 'OR') ? 1 : 0;
};

export const countConditions = (g: GroupNode): number =>
  g.items.reduce((acc, it) => acc + (it.type === 'group' ? countConditions(it) : 1), 0);

export const countEnabled = (g: GroupNode): number =>
  g.enabled ? g.items.reduce((acc, it) => acc + (it.type === 'group' ? countEnabled(it) : it.enabled ? 1 : 0), 0) : 0;

export const groupDepth = (g: GroupNode): number =>
  1 + Math.max(0, ...g.items.filter((x): x is GroupNode => x.type === 'group').map(groupDepth));

// ---------------------------------------------------------------- formatting

const fmtNum = (v: number | undefined): string => {
  if (v === undefined || Number.isNaN(v)) return '?';
  return Number.isInteger(v) ? String(v) : String(Number(v.toFixed(4)));
};

export function operandLabel(op: Operand | undefined): string {
  if (!op) return '?';
  if (op.kind === 'value') return fmtNum(op.value);
  if (op.kind === 'formula') {
    const f = parseFormula(op.formula ?? '');
    return f.ok ? `[${f.text}]` : `[${op.formula ?? ''}]`;
  }
  const d = getIndicator(op.id);
  if (!d) return '?';
  const params = d.params.map((p) => fmtNum(op.params?.[p.key] ?? p.default));
  let s = d.short + (params.length ? `(${params.join(',')})` : '');
  if (d.outputs.length > 1 && !(d.sourceOutputs && (op.output ?? d.outputs[0].key) === d.outputs[0].key)) s += ` ${d.outputs.find((o) => o.key === op.output)?.label ?? ''}`.trimEnd();
  return s;
}

/** The timeframe a side is read on: its own when it names one, else the clause's. */
export function sideTf(c: ConditionNode, op: Operand | undefined): Timeframe {
  return op?.tf ?? c.tf;
}

function refSuffix(c: ConditionNode, baseTf: Timeframe): string {
  const parts: string[] = [];
  if (c.tf !== baseTf) parts.push(c.tf);
  if (c.offset > 0) parts.push(`${c.offset} bar${c.offset > 1 ? 's' : ''} ago`);
  if (c.candle === 'current') parts.push('live');
  return parts.length ? ` [${parts.join(', ')}]` : '';
}

/**
 * What a side adds on its own: its timeframe when it differs from the clause's, and its own candles
 * back. Without this a clause would READ as though both sides shared one timeframe while being
 * evaluated on two, which is worse than not supporting it at all.
 */
function sideSuffix(c: ConditionNode, op: Operand | undefined): string {
  if (!op) return '';
  const parts: string[] = [];
  if (op.tf && op.tf !== c.tf) parts.push(op.tf);
  if (op.offset && op.offset > 0) {
    const unit = unitWord(sideTf(c, op));
    parts.push(`${op.offset} ${unit}${op.offset > 1 ? 's' : ''} ago`);
  }
  return parts.length ? ` [${parts.join(', ')}]` : '';
}

/** "week" for 1W, "month" for 1M, else "bar" - so "1 week ago" reads as the specification writes it. */
function unitWord(tf: Timeframe): string {
  return tf === '1W' ? 'week' : tf === '1M' ? 'month' : tf === '1D' ? 'day' : 'bar';
}

/** A side's multiplier: 1 when absent or not a number, so rules saved before it existed read and judge as before. */
export const multOf = (op: Operand | undefined): number =>
  op?.multiplier !== undefined && Number.isFinite(op.multiplier) ? op.multiplier : 1;
/** " × 1.05" when a side has a multiplier; nothing otherwise. */
export const multText = (op: Operand | undefined): string => (multOf(op) === 1 ? '' : ` × ${fmtNum(multOf(op))}`);

export function conditionText(c: ConditionNode, baseTf: Timeframe): string {
  const m = comparatorMeta(c.cmp);
  const left = operandLabel(c.left) + sideSuffix(c, c.left) + refSuffix(c, baseTf) + multText(c.left);
  const right = (op: Operand | undefined) => operandLabel(op) + sideSuffix(c, op) + multText(op);
  if (m.needsN) return `${left} ${m.symbol} ${c.n ?? 3} bars`;
  if (m.needsRight2) return `${left} between ${right(c.right)} and ${right(c.right2)}`;
  return `${left} ${m.symbol} ${right(c.right)}`;
}

export function expressionText(g: GroupNode, baseTf: Timeframe, top = true): string {
  const segs = segmentsOf(g);
  if (!segs.length) return '';
  const text = (it: TreeNode) => (it.type === 'group' ? expressionText(it, baseTf, false) : conditionText(it, baseTf));
  const need = anyN(g);
  if (need) {
    const items = g.items.filter((it) => it.enabled).map(text).filter(Boolean);
    return `at least ${need} of (${items.join('; ')})`;
  }
  const parts = segs.map((seg) => {
    const body = seg.map(text).filter(Boolean).join(' AND ');
    return seg.length > 1 && segs.length > 1 ? `(${body})` : body;
  });
  const body = parts.join(' OR ');
  const count = segs.reduce((a, x) => a + x.length, 0);
  return !top && count > 1 ? `(${body})` : body;
}

// ---------------------------------------------------------------- evaluation

export interface EvalResult {
  result: boolean;
  values: Record<string, number | null>;
}

interface TfData { ohlcv: OHLCV; /** base index -> index in this timeframe's series (−1 = none). */ map: (i: number) => number }

/**
 * Per-symbol evaluation context. Indicator series are computed once per
 * (timeframe, indicator, params) and cached. valueAt() never reads beyond bar i.
 */
export class SymbolContext {
  readonly n: number;
  private readonly tfData = new Map<Timeframe, TfData>();
  private readonly cache = new Map<string, Record<string, number[]>>();

  constructor(
    readonly symbol: string,
    readonly candles: Candle[],
    readonly baseTf: Timeframe,
    private readonly calendar: TradingCalendar,
    /**
     * Stored candles of longer timeframes, closed ones only, oldest first. Real data wins: a timeframe found
     * here is read as stored, not built from the base candles; weekly and monthly are then built from a
     * stored daily series. Each base candle sees only the candles that had closed when it closed.
     */
    private readonly extra: Map<Timeframe, Candle[]> = new Map(),
  ) {
    this.n = candles.length;
    this.tfData.set(baseTf, { ohlcv: toOHLCV(candles), map: (i) => i });
  }

  private tf(tf: Timeframe): TfData {
    const hit = this.tfData.get(tf);
    if (hit) return hit;
    const stored = this.extra.get(tf);
    if (stored && tf !== this.baseTf) {
      const at = alignClosed(this.candles, this.baseTf, stored, tf);
      const d: TfData = { ohlcv: toOHLCV(stored), map: (i) => at[i] ?? -1 };
      this.tfData.set(tf, d);
      return d;
    }
    // Not stored: built from the longest stored series it can be built from (more history than the base
    // candles may have), or from the base candles. Each base candle still sees only closed candles.
    const src = this.buildSource(tf);
    if (src) {
      const [srcTf, list] = src;
      const at = alignClosed(this.candles, this.baseTf, list, srcTf);
      const r = resample(list, tf, this.calendar, srcTf);
      const d: TfData = { ohlcv: toOHLCV(r.candles), map: (i) => (at[i] >= 0 ? r.completedAt[at[i]] ?? -1 : -1) };
      this.tfData.set(tf, d);
      return d;
    }
    const r = resample(this.candles, tf, this.calendar, this.baseTf);
    const d: TfData = { ohlcv: toOHLCV(r.candles), map: (i) => r.completedAt[i] ?? -1 };
    this.tfData.set(tf, d);
    return d;
  }

  /** The longest stored series longer than the base that {@code tf} can be built from, if any. */
  private buildSource(tf: Timeframe): [Timeframe, Candle[]] | null {
    let best: [Timeframe, Candle[]] | null = null;
    const want = tfMinutes(tf);
    for (const [xtf, list] of this.extra) {
      if (xtf === this.baseTf || tfLength(xtf) <= tfLength(this.baseTf) || tfLength(xtf) >= tfLength(tf)) continue;
      const xm = tfMinutes(xtf);
      const ok = want > 0 ? xm > 0 && want % xm === 0 : tf === '1D' ? xm > 0 : xm > 0 || xtf === '1D';
      if (ok && (!best || tfLength(xtf) > tfLength(best[0]))) best = [xtf, list];
    }
    return best;
  }

  series(op: Operand, tf: Timeframe): number[] | null {
    const d = getIndicator(op.id);
    if (!d) return null;
    const params = { ...defaultParams(d.id), ...(op.params ?? {}) };
    const key = `${tf}|${d.id}|${d.params.map((p) => params[p.key]).join(',')}`;
    let outs = this.cache.get(key);
    if (!outs) {
      outs = d.compute(this.tf(tf).ohlcv, params);
      this.cache.set(key, outs);
    }
    return outs[op.output ?? d.outputs[0].key] ?? null;
  }

  /** Value of an operand at base bar i, `offset` bars back on timeframe tf. Null when unavailable. */
  valueAt(op: Operand | undefined, tf: Timeframe, offset: number, i: number): number | null {
    if (!op) return null;
    if (op.kind === 'value') return op.value === undefined || Number.isNaN(op.value) ? null : op.value;
    if (i < 0 || i >= this.n) return null;
    if (op.kind === 'formula') {
      const f = parseFormula(op.formula ?? '');
      if (!f.ok) return null;
      const v = evalFormula(f.ast, (ref, back) => this.valueAt(ref, tf, offset + back, i));
      return v !== null && Number.isFinite(v) ? v : null;
    }
    const s = this.series(op, tf);
    if (!s) return null;
    const k = this.tf(tf).map(i) - offset;
    if (k < 0 || k >= s.length) return null;
    const v = s[k];
    return Number.isFinite(v) ? v : null;
  }
}

const EPS = 1e-4;

export function compare(cmp: Comparator, a: number, b: number): boolean {
  switch (cmp) {
    case 'gt': return a > b;
    case 'lt': return a < b;
    case 'gte': return a >= b;
    case 'lte': return a <= b;
    case 'eq': return Math.abs(a - b) <= EPS * Math.max(1, Math.abs(b));
    case 'neq': return Math.abs(a - b) > EPS * Math.max(1, Math.abs(b));
    default: return false;
  }
}

export function evaluateCondition(c: ConditionNode, ctx: SymbolContext, i: number): EvalResult {
  const values: Record<string, number | null> = {};
  const L = operandLabel(c.left) + (sideTf(c, c.left) !== ctx.baseTf ? ` [${sideTf(c, c.left)}]` : '') + multText(c.left);
  // Each side on its own timeframe and its own extra offset, as the clause shape allows. valueAt
  // already took a timeframe per call, so a side on weekly candles resolves "1 ago" as one week -
  // the only thing that used to force both sides together was this caller passing c.tf twice.
  const v = (op: Operand | undefined, off: number) => {
    const x = ctx.valueAt(op, sideTf(c, op), c.offset + (op?.offset ?? 0) + off, i);
    return x === null ? null : x * multOf(op);
  };
  const a0 = v(c.left, 0);
  values[L] = a0;
  const m = comparatorMeta(c.cmp);
  if (m.needsN) {
    const n = Math.max(1, c.n ?? 3);
    let ok = a0 !== null;
    for (let k = 0; k < n && ok; k++) {
      const cur = v(c.left, k);
      const prev = v(c.left, k + 1);
      if (cur === null || prev === null) { ok = false; break; }
      ok = c.cmp === 'increasing' ? cur > prev : cur < prev;
    }
    return { result: ok, values };
  }
  const b0 = v(c.right, 0);
  if (c.right.kind === 'indicator') values[operandLabel(c.right) + multText(c.right)] = b0;
  if (a0 === null || b0 === null) return { result: false, values };
  if (c.cmp === 'between') {
    const b2 = v(c.right2, 0);
    if (b2 === null) return { result: false, values };
    return { result: a0 >= Math.min(b0, b2) && a0 <= Math.max(b0, b2), values };
  }
  if (c.cmp === 'crosses_above' || c.cmp === 'crosses_below') {
    // A cross needs the previous completed candle on the other side: a state alone is not a cross.
    const a1 = v(c.left, 1);
    const b1 = v(c.right, 1);
    if (a1 === null || b1 === null) return { result: false, values };
    const result = c.cmp === 'crosses_above' ? a0 > b0 && a1 <= b1 : a0 < b0 && a1 >= b1;
    return { result, values };
  }
  return { result: compare(c.cmp, a0, b0), values };
}

/**
 * Evaluates a group with AND before OR: true when every item of at least one AND-run is true.
 * An enabled group with no enabled children evaluates false (no signal).
 */
export function evaluateGroup(g: GroupNode, ctx: SymbolContext, i: number): EvalResult {
  const values: Record<string, number | null> = {};
  const need = anyN(g);
  if (need) {
    // Every item is judged, so the values of all of them can be shown, not only the first N met.
    let met = 0;
    for (const it of g.items) {
      if (!it.enabled) continue;
      const r = it.type === 'group' ? evaluateGroup(it, ctx, i) : evaluateCondition(it, ctx, i);
      Object.assign(values, r.values);
      if (r.result) met++;
    }
    return { result: met >= need, values };
  }
  const segs = segmentsOf(g);
  if (!segs.length) return { result: false, values };
  let result = false;
  for (const seg of segs) {
    let all = true;
    for (const it of seg) {
      const r = it.type === 'group' ? evaluateGroup(it, ctx, i) : evaluateCondition(it, ctx, i);
      Object.assign(values, r.values);
      all = all && r.result;
    }
    result = result || all;
  }
  return { result, values };
}

/** Longest indicator lookback in a tree, scaled to base bars (weekly ≈ 5, monthly ≈ 21). */
export function treeLookback(g: GroupNode): number {
  const scale = (tf: Timeframe) => (tf === '1W' ? 5 : tf === '1M' ? 21 : 1);
  let max = 0;
  const visit = (n: TreeNode) => {
    if (n.type === 'group') { n.items.forEach(visit); return; }
    const ops: Operand[] = [];
    let win = 0;
    for (const op of [n.left, n.right, n.right2]) {
      if (op?.kind === 'indicator') ops.push(op);
      if (op?.kind === 'formula') { const f = parseFormula(op.formula ?? ''); if (f.ok) { ops.push(...f.refs); win = Math.max(win, f.window); } }
    }
    for (const op of ops) {
      const d = getIndicator(op.id);
      if (d) max = Math.max(max, (d.lookback({ ...defaultParams(d.id), ...(op.params ?? {}) }) + win + n.offset + (n.n ?? 1) + 1) * scale(n.tf));
    }
  };
  visit(g);
  return max;
}

// ---------------------------------------------------------------- crossover helpers

const MA_IDS = new Set(['SMA', 'EMA', 'WMA', 'VWMA', 'HMA']);
const PRICE_IDS = new Set(['OPEN', 'HIGH', 'LOW', 'CLOSE', 'PREV_CLOSE', 'TYPICAL', 'VWAP']);
const PRICE_BANDS = new Set(['SUPERTREND', 'PSAR', 'BB', 'DONCHIAN', 'PIVOT']);
const OUTPUT_PAIRS: Record<string, Record<string, string>> = {
  MACD: { line: 'signal', signal: 'line' },
  STOCH: { k: 'd', d: 'k' },
  STOCHRSI: { k: 'd', d: 'k' },
  ADX: { plusDi: 'minusDi', minusDi: 'plusDi' },
  AROON: { up: 'down', down: 'up' },
  ICHIMOKU: { conversion: 'base', base: 'conversion', spanA: 'spanB', spanB: 'spanA' },
};
const LEVELS: Record<string, number> = { RSI: 50, MFI: 50, CCI: 0, ROC: 0, MOM: 0, CMF: 0, CHANGE_PCT: 0, ADX: 25, MACD: 0 };

/** Slow partner period for a moving-average crossover (fast → slow). */
export function slowPeriod(p: number): number {
  if (p <= 5) return 20;
  if (p <= 9) return 21;
  if (p <= 21) return 50;
  if (p <= 50) return 200;
  return Math.min(500, p * 2);
}

/** True when both operands are the same indicator output with the same parameters. */
export function sameOperand(a: Operand | undefined, b: Operand | undefined): boolean {
  if (a?.kind === 'formula' && b?.kind === 'formula') {
    const fa = parseFormula(a.formula ?? ''); const fb = parseFormula(b.formula ?? '');
    return fa.ok && fb.ok && fa.text === fb.text;
  }
  if (!a || !b || a.kind !== 'indicator' || b.kind !== 'indicator' || a.id !== b.id) return false;
  const d = getIndicator(a.id);
  if (!d) return false;
  const out = (o: Operand) => o.output ?? d.outputs[0]?.key;
  if (out(a) !== out(b)) return false;
  const pa = { ...defaultParams(d.id), ...(a.params ?? {}) };
  const pb = { ...defaultParams(d.id), ...(b.params ?? {}) };
  return d.params.every((p) => pa[p.key] === pb[p.key]);
}

/**
 * The natural thing for `left` to cross: MACD line ↔ signal, %K ↔ %D, a fast average ↔ a slow one,
 * price ↔ an average, a band ↔ price, an oscillator ↔ its usual level. Null when there is no obvious partner.
 */
export function crossPartner(left: Operand): Operand | null {
  if (left.kind !== 'indicator' || !left.id) return null;
  const id = left.id;
  const pair = OUTPUT_PAIRS[id]?.[left.output ?? ''];
  if (pair) return { kind: 'indicator', id, output: pair, params: { ...defaultParams(id), ...(left.params ?? {}) } };
  if (MA_IDS.has(id)) {
    const p = left.params?.period ?? defaultParams(id).period;
    return { kind: 'indicator', id, output: 'value', params: { period: slowPeriod(p) } };
  }
  if (PRICE_IDS.has(id)) return { ...indicatorOperand('EMA'), params: { period: 20 } };
  if (PRICE_BANDS.has(id)) return indicatorOperand('CLOSE');
  if (id === 'VOLUME') return indicatorOperand('AVG_VOLUME');
  if (id === 'AVG_VOLUME') return indicatorOperand('VOLUME');
  if (id in LEVELS) return valueOperand(LEVELS[id]);
  return null;
}

/** Right operand to use after the operator or left side changes, or null to keep the current one. */
export function suggestRight(left: Operand, right: Operand, cmp: Comparator): Operand | null {
  const isCross = cmp === 'crosses_above' || cmp === 'crosses_below';
  const partner = crossPartner(left);
  if (!partner) return null;
  if (sameOperand(left, right)) return partner;
  if (!isCross) return null;
  // A price-scale series crossing a fixed number is almost never intended: offer its partner.
  const leftIsPriceScale = left.id !== undefined && (MA_IDS.has(left.id) || PRICE_IDS.has(left.id) || PRICE_BANDS.has(left.id) || !!OUTPUT_PAIRS[left.id]);
  if (right.kind === 'value' && leftIsPriceScale && partner.kind === 'indicator') return partner;
  return null;
}

export interface ConditionTemplate { key: string; label: string; build: (tf: Timeframe) => ConditionNode }

const ma = (id: string, period: number): Operand => ({ kind: 'indicator', id, output: 'value', params: { period } });
const tpl = (key: string, label: string, left: () => Operand, cmp: Comparator, right: () => Operand): ConditionTemplate =>
  ({ key, label, build: (tf) => newCondition(tf, { left: left(), cmp, right: right() }) });

/** One-click crossover conditions for the builder's "Add crossover" menu. */
export const CROSSOVER_TEMPLATES: ConditionTemplate[] = [
  tpl('ema-9-21-up', 'EMA(9) crosses above EMA(21) – fast/slow average', () => ma('EMA', 9), 'crosses_above', () => ma('EMA', 21)),
  tpl('ema-9-21-dn', 'EMA(9) crosses below EMA(21)', () => ma('EMA', 9), 'crosses_below', () => ma('EMA', 21)),
  tpl('sma-50-200-up', 'SMA(50) crosses above SMA(200) – golden cross', () => ma('SMA', 50), 'crosses_above', () => ma('SMA', 200)),
  tpl('sma-50-200-dn', 'SMA(50) crosses below SMA(200) – death cross', () => ma('SMA', 50), 'crosses_below', () => ma('SMA', 200)),
  tpl('close-ema20-up', 'Close crosses above EMA(20) – price over average', () => indicatorOperand('CLOSE'), 'crosses_above', () => ma('EMA', 20)),
  tpl('close-ema20-dn', 'Close crosses below EMA(20)', () => indicatorOperand('CLOSE'), 'crosses_below', () => ma('EMA', 20)),
  tpl('macd-up', 'MACD line crosses above its average line', () => indicatorOperand('MACD', 'line'), 'crosses_above', () => indicatorOperand('MACD', 'signal')),
  tpl('macd-dn', 'MACD line crosses below its average line', () => indicatorOperand('MACD', 'line'), 'crosses_below', () => indicatorOperand('MACD', 'signal')),
  tpl('macd-zero', 'MACD line crosses above 0', () => indicatorOperand('MACD', 'line'), 'crosses_above', () => valueOperand(0)),
  tpl('stochrsi-up', 'Stoch RSI %K crosses above %D', () => indicatorOperand('STOCHRSI', 'k'), 'crosses_above', () => indicatorOperand('STOCHRSI', 'd')),
  tpl('stochrsi-dn', 'Stoch RSI %K crosses below %D', () => indicatorOperand('STOCHRSI', 'k'), 'crosses_below', () => indicatorOperand('STOCHRSI', 'd')),
  tpl('rsi-50-up', 'RSI(14) crosses above 50', () => indicatorOperand('RSI'), 'crosses_above', () => valueOperand(50)),
  tpl('rsi-30-up', 'RSI(14) crosses above 30 – leaving oversold', () => indicatorOperand('RSI'), 'crosses_above', () => valueOperand(30)),
  tpl('rsi-70-dn', 'RSI(14) crosses below 70 – leaving overbought', () => indicatorOperand('RSI'), 'crosses_below', () => valueOperand(70)),
  tpl('st-up', 'Close crosses above Supertrend – trend turns up', () => indicatorOperand('CLOSE'), 'crosses_above', () => indicatorOperand('SUPERTREND', 'value')),
  tpl('di-up', '+DI crosses above −DI', () => indicatorOperand('ADX', 'plusDi'), 'crosses_above', () => indicatorOperand('ADX', 'minusDi')),
  tpl('vol-up', 'Volume crosses above average volume(20)', () => indicatorOperand('VOLUME'), 'crosses_above', () => indicatorOperand('AVG_VOLUME')),
];
