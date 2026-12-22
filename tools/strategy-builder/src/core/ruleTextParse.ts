// Reads scan text back into a rule: the inverse of expressionText / ruleText, so "Copy as text" and "Paste scan
// text" give back the same scan. Nothing typed is run as code: indicators are matched against the catalogue by
// name, numbers are read as numbers, and a formula in [brackets] goes through the safe formula parser when it is
// judged. Text the parser cannot read is refused with where it stopped; nothing is guessed.

import { COMPARATORS } from '../types/catalog';
import type { Comparator, ConditionNode, GroupNode, Operand, Timeframe, TreeNode } from '../types/strategy';
import { defaultParams, getIndicator, INDICATORS } from './indicators';
import { conditionText, expressionText } from './conditions';
import { isTimeframe } from './timeframes';

export type ParsedScan =
  | { ok: true; condition: GroupNode; baseFilter: GroupNode; segment: 'CASH' | 'FUTURES' }
  | { ok: false; error: string; at: number };

let seq = 0;
const nid = (): string => `p${Date.now().toString(36)}${(seq++).toString(36)}`;

const group = (items: TreeNode[], op: 'AND' | 'OR' = 'AND'): GroupNode => ({ type: 'group', id: nid(), op, items, enabled: true });

/** Scan text with the timeframe on every clause, so it reads the same pasted into any scan. */
export function scanText(def: { condition: GroupNode; baseFilter: GroupNode; segment?: string }): string {
  const none = '' as Timeframe;
  const cond = expressionText(def.condition, none) || '';
  const base = expressionText(def.baseFilter, none);
  return `When ${cond}${base ? `, among stocks where ${base}` : ''}${def.segment === 'FUTURES' ? ' in futures segment' : ''}`;
}

/** One clause as scan text, its timeframe always written. */
export const clauseScanText = (c: ConditionNode): string => conditionText(c, '' as Timeframe);

class Fail extends Error { constructor(msg: string, readonly at: number) { super(msg); } }

const LABELS = INDICATORS.flatMap((d) => [d.short, d.name].map((label) => ({ label: label.toLowerCase(), d })))
  .sort((a, b) => b.label.length - a.label.length);

const CMP_WORDS: Array<[string, Comparator]> = [
  ['crosses above', 'crosses_above'], ['crosses below', 'crosses_below'], ['between', 'between'],
  ['increasing', 'increasing'], ['decreasing', 'decreasing'],
  ['>=', 'gte'], ['<=', 'lte'], ['≠', 'neq'], ['!=', 'neq'], ['>', 'gt'], ['<', 'lt'], ['=', 'eq'],
];

class Reader {
  i = 0;
  constructor(readonly s: string, readonly tf: Timeframe) {}

  rest(): string { return this.s.slice(this.i); }
  skip(): void { while (this.s[this.i] === ' ') this.i++; }
  peekWord(w: string): boolean {
    const r = this.s.slice(this.i, this.i + w.length).toLowerCase();
    return r === w.toLowerCase();
  }
  take(w: string): boolean { if (this.peekWord(w)) { this.i += w.length; return true; } return false; }
  expect(w: string, what: string): void { if (!this.take(w)) throw new Fail(`Expected ${what}.`, this.i); }

  /** or-expression: AND binds before OR, as the engine judges it. */
  expr(): GroupNode {
    const items: TreeNode[] = [this.term()];
    const joins: Array<'AND' | 'OR'> = [];
    for (;;) {
      const save = this.i;
      this.skip();
      if (this.take('AND ')) joins.push('AND');
      else if (this.take('OR ')) joins.push('OR');
      else { this.i = save; break; }
      this.skip();
      items.push(this.term());
    }
    if (items.length === 1 && items[0].type === 'group') return items[0];
    const g = group(items, joins[0] ?? 'AND');
    if (joins.some((j) => j !== joins[0])) { g.op = 'AND'; g.joins = ['AND', ...joins]; }
    return g;
  }

  term(): TreeNode {
    this.skip();
    if (this.take('at least ')) {
      const m = /^([0-9]+) of \(/.exec(this.rest());
      if (!m) throw new Fail('Expected "at least N of (".', this.i);
      this.i += m[0].length;
      const items: TreeNode[] = [];
      for (;;) {
        const e = this.expr();
        items.push(e.items.length === 1 && e.type === 'group' ? e.items[0] : e);
        this.skip();
        if (this.take(';')) continue;
        this.expect(')', 'a closing bracket');
        break;
      }
      const g = group(items, 'OR');
      const n = Number(m[1]);
      if (n > 1) g.atLeast = n;
      return g;
    }
    if (this.s[this.i] === '(') {
      this.i++;
      const g = this.expr();
      this.skip();
      this.expect(')', 'a closing bracket');
      return g.items.length === 1 ? g.items[0] : g;
    }
    return this.clause();
  }

  clause(): ConditionNode {
    const start = this.i;
    const left = this.operand();
    if (left.kind === 'value') throw new Fail('A filter must start with an indicator, not a number.', start);
    const tag = this.tag() ?? { tf: this.tf, offset: 0, candle: 'completed' as const, at: this.i };
    const { tf, offset, candle } = tag;
    const leftSide = this.mult(left);
    this.skip();
    const hit = CMP_WORDS.find(([w]) => this.peekWord(w));
    if (!hit) throw new Fail('Expected a comparison such as >, <, crosses above or between.', this.i);
    this.i += hit[0].length;
    const cmp = hit[1];
    this.skip();
    const c: ConditionNode = { type: 'condition', id: nid(), left: leftSide, cmp, right: { kind: 'value', value: 0 }, tf, candle, offset, enabled: true };
    if (cmp === 'increasing' || cmp === 'decreasing') {
      const m = /^([0-9]+) bars?/i.exec(this.rest());
      if (!m) throw new Fail('Expected "N bars".', this.i);
      this.i += m[0].length;
      c.n = Number(m[1]);
      return c;
    }
    c.right = this.operand();
    // "Close [1W] > Close [1W, 1 bars ago]": a right side further back becomes maths, AGO(Close, 1).
    const rt = this.s.slice(this.i, this.i + 2) === ' [' ? this.tag() : null;
    if (rt && rt.tf === tf && rt.candle === candle && rt.offset > offset && c.right.kind !== 'value') {
      if (rt.offset - offset > 500) throw new Fail('Candles ago must be between 0 and 500.', rt.at);
      c.right = { kind: 'formula', formula: `AGO(${operandFormula(c.right)}, ${rt.offset - offset})` };
    } else if (rt) this.checkTag(tag, rt);
    c.right = this.mult(c.right);
    if (cmp === 'between') {
      this.skip();
      this.expect('and ', '"and" between the two values');
      this.skip();
      c.right2 = this.operand();
      this.sameTag(tag);
      c.right2 = this.mult(c.right2);
    }
    if (offset > 365) throw new Fail('Candles ago must be between 0 and 365.', start);
    return c;
  }

  /** A " × 1.05" after a side (also " x 1.05" or " * 1.05"): sets the side's multiplier. */
  mult(op: Operand): Operand {
    const m = /^ (?:×|x|\*) ([0-9]+(?:\.[0-9]+)?)(?![0-9a-z])/i.exec(this.rest());
    if (!m) return op;
    const k = Number(m[1]);
    if (!(k > 0 && k <= 1000)) throw new Fail('A multiplier must be above 0 and at most 1000.', this.i);
    this.i += m[0].length;
    return k === 1 ? op : { ...op, multiplier: k };
  }

  /** A " [1D, 2 bars ago, live]" tag after an operand, or null when there is none. */
  tag(): { tf: Timeframe; offset: number; candle: 'completed' | 'current'; at: number } | null {
    if (this.s.slice(this.i, this.i + 2) !== ' [') return null;
    const at = this.i + 2;
    const end = this.s.indexOf(']', this.i);
    if (end < 0) throw new Fail('A [ is not closed.', this.i);
    let tf = this.tf;
    let offset = 0;
    let candle: 'completed' | 'current' = 'completed';
    for (const part of this.s.slice(at, end).split(',').map((x) => x.trim())) {
      // "bar" is what a clause writes; a side writes the unit of its own timeframe ("2 days ago").
      const ago = /^([0-9]+) (?:bars?|days?|weeks?|months?) ago$/i.exec(part);
      if (ago) offset = Number(ago[1]);
      else if (part.toLowerCase() === 'live') candle = 'current';
      else if (isTimeframe(part)) tf = part;
      else throw new Fail(`"${part}" is not a timeframe or "N bars ago".`, at);
    }
    this.i = end + 1;
    return { tf, offset, candle, at };
  }

  /** The right side may repeat the filter's tag ("Close [1D] > EMA(20) [1D]"); it must then say the same. */
  sameTag(left: { tf: Timeframe; offset: number; candle: 'completed' | 'current' }): void {
    const t = this.tag();
    if (t) this.checkTag(left, t);
  }

  checkTag(left: { tf: Timeframe; offset: number; candle: 'completed' | 'current' }, t: { tf: Timeframe; offset: number; candle: 'completed' | 'current'; at: number }): void {
    if (t.tf !== left.tf || t.candle !== left.candle)
      throw new Fail('Both sides of one filter are read on the same timeframe and candle. Split it into two filters, or use "N bars ago" on the left.', t.at);
    if (t.offset !== left.offset)
      throw new Fail('"N bars ago" on the left moves the whole filter back. Put the candles ago on the right side instead, for example Close [1D] > Close [1D, 1 bars ago].', t.at);
  }

  operand(): Operand {
    const num = /^-?[0-9]+(\.[0-9]+)?/.exec(this.rest());
    if (num) { this.i += num[0].length; return { kind: 'value', value: Number(num[0]) }; }
    if (this.s[this.i] === '[') {
      let depth = 0;
      for (let j = this.i; j < this.s.length; j++) {
        if (this.s[j] === '[') depth++;
        else if (this.s[j] === ']' && --depth === 0) {
          const formula = this.s.slice(this.i + 1, j).trim();
          this.i = j + 1;
          if (!formula || formula.length > 300) throw new Fail('A formula must have 1 to 300 characters.', this.i);
          return { kind: 'formula', formula };
        }
      }
      throw new Fail('A [ is not closed.', this.i);
    }
    const low = this.rest().toLowerCase();
    const m = LABELS.find(({ label }) => low.startsWith(label) && !/[a-z0-9]/i.test(low[label.length] ?? ''));
    if (!m) throw new Fail(`"${this.rest().split(/[ (]/)[0]}" is not an indicator this platform knows.`, this.i);
    this.i += m.label.length;
    const d = m.d;
    const params = defaultParams(d.id);
    if (this.s[this.i] === '(' && d.params.length) {
      const end = this.s.indexOf(')', this.i);
      if (end < 0) throw new Fail('A ( is not closed.', this.i);
      const vals = this.s.slice(this.i + 1, end).split(',').map((x) => Number(x.trim()));
      if (vals.length !== d.params.length || vals.some((v) => !Number.isFinite(v)))
        throw new Fail(`${d.short} takes ${d.params.length} number${d.params.length > 1 ? 's' : ''}: ${d.params.map((p) => p.label).join(', ')}.`, this.i);
      d.params.forEach((p, k) => {
        if (vals[k] < p.min || vals[k] > p.max) throw new Fail(`${d.short} ${p.label} must be between ${p.min} and ${p.max}.`, this.i);
        params[p.key] = vals[k];
      });
      this.i = end + 1;
    }
    let output = d.outputs[0].key;
    if (d.outputs.length > 1 && this.s[this.i] === ' ') {
      const after = this.s.slice(this.i + 1).toLowerCase();
      const o = [...d.outputs].sort((a, b) => b.label.length - a.label.length)
        .find((x) => after.startsWith(x.label.toLowerCase()) && !/[a-z0-9]/i.test(after[x.label.length] ?? ''));
      if (o) { output = o.key; this.i += 1 + o.label.length; }
    }
    return { kind: 'indicator', id: d.id, output, params };
  }
}

/**
 * Reads scan text. Clauses without a [timeframe] get {@code defaultTf}. Accepts what scanText and ruleText
 * write: "When …", ", among stocks where …" and " in futures segment" / " in cash segment".
 */
export function parseScanText(text: string, defaultTf: Timeframe = '1D'): ParsedScan {
  let s = (text ?? '').replace(/\s+/g, ' ').trim();
  if (!s) return { ok: false, error: 'Paste the text of a scan first.', at: 0 };
  if (s.length > 20000) return { ok: false, error: 'The text is too long for one scan.', at: 0 };
  let segment: 'CASH' | 'FUTURES' = 'CASH';
  const seg = / in (cash|futures) segment:?$/i.exec(s);
  if (seg) { segment = seg[1].toLowerCase() === 'futures' ? 'FUTURES' : 'CASH'; s = s.slice(0, seg.index); }
  let shift = 0;
  if (/^when /i.test(s)) { s = s.slice(5); shift = 5; }
  let baseText = '';
  const among = s.toLowerCase().lastIndexOf(', among stocks where ');
  if (among >= 0) { baseText = s.slice(among + 21); s = s.slice(0, among); }
  try {
    const read = (t: string): GroupNode => {
      const r = new Reader(t, defaultTf);
      const g = r.expr();
      r.skip();
      if (r.i < t.length) throw new Fail(`Could not read "${t.slice(r.i, r.i + 30)}".`, r.i);
      return g.type === 'group' ? g : group([g]);
    };
    const wrap = (g: GroupNode): GroupNode => (g.items.length && (g.op === 'OR' || g.joins) ? group([g]) : g);
    const condition = read(s);
    const baseFilter = baseText ? read(baseText) : group([]);
    return { ok: true, condition: condition.atLeast ? group([condition]) : wrap(condition), baseFilter, segment };
  } catch (e) {
    if (e instanceof Fail) return { ok: false, error: e.message, at: e.at + shift };
    throw e;
  }
}

export const COMPARATOR_IDS = COMPARATORS.map((c) => c.id);

/** An operand as formula text: EMA(20), MACD(12,26,9).average, a number, or the formula itself. */
export function operandFormula(op: Operand): string {
  if (op.kind === 'value') return String(op.value ?? 0);
  if (op.kind === 'formula') return op.formula ?? '0';
  const d = getIndicator(op.id);
  if (!d) return op.id ?? '?';
  const ps = d.params.map((p) => op.params?.[p.key] ?? p.default);
  const out = d.outputs.length > 1 && op.output && op.output !== d.outputs[0].key ? '.' + (op.output === 'signal' ? 'average' : op.output) : '';
  return d.id + (ps.length ? '(' + ps.join(',') + ')' : '') + out;
}
