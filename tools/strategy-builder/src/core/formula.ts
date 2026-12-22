// Custom formulas (spec Section 4.8): arithmetic over price fields and indicators.
//   (Close - EMA(20)) / ATR(14)      Volume / AVG_VOLUME(20)      MACD(12,26,9).signal * 2
//   HIGHEST(High, 20)   COUNT(Close > Open, 5)   ROUND(PCTCHANGE(Close, 5), 1)
// Grammar:  expr := term (('+' | '-') term)*     term := unary (('*' | '/') unary)*
//           unary := '-' unary | primary          primary := number | fn | ref | '(' expr ')'
//           ref := NAME ['(' number (',' number)* ')'] ['.' OUTPUT]
//           fn  := FUNC '(' arg (',' arg)* ')'    arg := expr | expr CMP expr (COUNT only)
// Indicator parameters are positional, in the order the catalog lists them; missing ones use defaults.
// Functions are looked up in FUNCTIONS by name: nothing a user types is ever run as code.

import type { Operand } from '../types/strategy';
import { defaultParams, getIndicator, INDICATORS } from './indicators';

export type FormulaNode =
  | { t: 'num'; v: number }
  | { t: 'ref'; op: Operand; text: string }
  | { t: 'neg'; a: FormulaNode }
  | { t: 'bin'; o: '+' | '-' | '*' | '/'; a: FormulaNode; b: FormulaNode }
  | { t: 'cmp'; o: CmpOp; a: FormulaNode; b: FormulaNode }
  | { t: 'fn'; f: FuncName; args: FormulaNode[]; n: number };

export type CmpOp = '>' | '<' | '>=' | '<=' | '=' | '!=';
export type FuncName = 'HIGHEST' | 'LOWEST' | 'SUM' | 'COUNT' | 'MIN' | 'MAX' | 'ROUND' | 'FLOOR' | 'ABS' | 'PCTCHANGE' | 'AGO';

/**
 * The Chartink-style functions. "window" ones take a value and a whole number of candles n (1 to 500)
 * and look back over the evaluated candle and the n − 1 before it; PCTCHANGE compares with n candles ago.
 */
export const FUNCTIONS: Record<FuncName, { label: string; help: string; args: 'window' | 'count' | 'pair' | 'one' | 'round' | 'back' }> = {
  HIGHEST: { label: 'Highest', help: 'HIGHEST(High, 20) - highest value of the last 20 candles', args: 'window' },
  LOWEST: { label: 'Lowest', help: 'LOWEST(Low, 20) - lowest value of the last 20 candles', args: 'window' },
  SUM: { label: 'Sum', help: 'SUM(Volume, 5) - total of the last 5 candles', args: 'window' },
  COUNT: { label: 'Count of true', help: 'COUNT(Close > Open, 5) - in how many of the last 5 candles the comparison was true', args: 'count' },
  MIN: { label: 'Min', help: 'MIN(Open, Close) - the smaller of two values', args: 'pair' },
  MAX: { label: 'Max', help: 'MAX(Open, Close) - the larger of two values', args: 'pair' },
  ROUND: { label: 'Round', help: 'ROUND(RSI(14)) or ROUND(Close, 1) - rounded to 0 or the given decimals', args: 'round' },
  FLOOR: { label: 'Floor', help: 'FLOOR(Close) - rounded down to a whole number', args: 'one' },
  ABS: { label: 'Absolute', help: 'ABS(Close - Open) - the value without its sign', args: 'one' },
  PCTCHANGE: { label: 'Percent change', help: 'PCTCHANGE(Close, 5) - % change against 5 candles ago', args: 'back' },
  AGO: { label: 'Candles ago', help: 'AGO(Close, 1) - the value 1 candle ago, so Close > AGO(Close, 1) means the close rose', args: 'back' },
};
export const FUNCTION_MAX_WINDOW = 500;

export interface ParsedFormula {
  ok: true; ast: FormulaNode; refs: Operand[]; text: string;
  /** Extra candles the functions look back on top of the indicators' own warm-up. */
  window: number;
}
export interface FormulaError { ok: false; error: string; at: number }

const NAME_TO_ID = new Map<string, string>();
for (const d of INDICATORS) {
  NAME_TO_ID.set(d.id.toLowerCase().replace(/[^a-z0-9]/g, ''), d.id);
  NAME_TO_ID.set(d.short.toLowerCase().replace(/[^a-z0-9]/g, ''), d.id);
}

export const FORMULA_MAX_LENGTH = 200;

type Tok = { k: 'num' | 'name' | 'op' | 'cmp' | 'lp' | 'rp' | 'comma' | 'dot'; v: string; at: number };

function tokenize(src: string): Tok[] | FormulaError {
  const out: Tok[] = [];
  let i = 0;
  while (i < src.length) {
    const ch = src[i];
    if (/\s/.test(ch)) { i++; continue; }
    if (/[0-9]/.test(ch) || (ch === '.' && /[0-9]/.test(src[i + 1] ?? ''))) {
      const m = /^[0-9]*\.?[0-9]+(e[+-]?[0-9]+)?/i.exec(src.slice(i));
      if (!m) return { ok: false, error: 'Invalid number', at: i };
      out.push({ k: 'num', v: m[0], at: i }); i += m[0].length; continue;
    }
    if (/[A-Za-z_%]/.test(ch)) {
      const m = /^[A-Za-z_%][A-Za-z0-9_%]*/.exec(src.slice(i))!;
      out.push({ k: 'name', v: m[0], at: i }); i += m[0].length; continue;
    }
    if ('+-*/'.includes(ch)) { out.push({ k: 'op', v: ch, at: i }); i++; continue; }
    if ('<>=!'.includes(ch)) {
      const two = src.slice(i, i + 2);
      const v = ['>=', '<=', '!=', '=='].includes(two) ? two : ch;
      if (v === '!') return { ok: false, error: 'Use != for "not equal"', at: i };
      out.push({ k: 'cmp', v: v === '==' ? '=' : v, at: i }); i += v.length; continue;
    }
    if (ch === '(') { out.push({ k: 'lp', v: ch, at: i }); i++; continue; }
    if (ch === ')') { out.push({ k: 'rp', v: ch, at: i }); i++; continue; }
    if (ch === ',') { out.push({ k: 'comma', v: ch, at: i }); i++; continue; }
    if (ch === '.') { out.push({ k: 'dot', v: ch, at: i }); i++; continue; }
    return { ok: false, error: `Unexpected character "${ch}"`, at: i };
  }
  return out;
}

const cache = new Map<string, ParsedFormula | FormulaError>();

export function parseFormula(src: string): ParsedFormula | FormulaError {
  const hit = cache.get(src);
  if (hit) return hit;
  const res = parseUncached(src);
  if (cache.size > 500) cache.clear();
  cache.set(src, res);
  return res;
}

function parseUncached(src: string): ParsedFormula | FormulaError {
  if (!src.trim()) return { ok: false, error: 'Type a formula, e.g. (Close - EMA(20)) / ATR(14)', at: 0 };
  if (src.length > FORMULA_MAX_LENGTH) return { ok: false, error: `Formula is longer than ${FORMULA_MAX_LENGTH} characters`, at: FORMULA_MAX_LENGTH };
  const toks = tokenize(src);
  if (!Array.isArray(toks)) return toks;
  let p = 0;
  let depth = 0;
  const refs: Operand[] = [];
  const peek = () => toks[p];
  const fail = (error: string, at = peek()?.at ?? src.length): FormulaError => ({ ok: false, error, at });

  const expr = (): FormulaNode | FormulaError => {
    let a = term();
    if ('ok' in a) return a;
    while (peek()?.k === 'op' && (peek().v === '+' || peek().v === '-')) {
      const o = toks[p++].v as '+' | '-';
      const b = term();
      if ('ok' in b) return b;
      a = { t: 'bin', o, a, b };
    }
    return a;
  };
  const term = (): FormulaNode | FormulaError => {
    let a = unary();
    if ('ok' in a) return a;
    while (peek()?.k === 'op' && (peek().v === '*' || peek().v === '/')) {
      const o = toks[p++].v as '*' | '/';
      const b = unary();
      if ('ok' in b) return b;
      a = { t: 'bin', o, a, b };
    }
    return a;
  };
  const unary = (): FormulaNode | FormulaError => {
    if (peek()?.k === 'op' && peek().v === '-') { p++; const a = unary(); return 'ok' in a ? a : { t: 'neg', a }; }
    if (peek()?.k === 'op' && peek().v === '+') { p++; return unary(); }
    return primary();
  };
  const primary = (): FormulaNode | FormulaError => {
    const tk = peek();
    if (!tk) return fail('Formula ends too early');
    if (tk.k === 'num') { p++; return { t: 'num', v: Number(tk.v) }; }
    if (tk.k === 'lp') {
      p++;
      const e = expr();
      if ('ok' in e) return e;
      if (peek()?.k !== 'rp') return fail('Missing closing bracket ")"');
      p++;
      return e;
    }
    if (tk.k === 'name' && (tk.v.toUpperCase() in FUNCTIONS) && toks[p + 1]?.k === 'lp') {
      const f = tk.v.toUpperCase() as FuncName;
      const kind = FUNCTIONS[f].args;
      p += 2;
      if (++depth > 6) return fail('Too many functions inside each other (at most 6)', tk.at);
      const args: FormulaNode[] = [];
      while (peek() && peek().k !== 'rp') {
        let a = expr();
        if ('ok' in a) return a;
        if (peek()?.k === 'cmp') {
          if (kind !== 'count' || args.length > 0) return fail('A comparison (>, <, =, ...) is allowed only as the first value of COUNT', peek().at);
          const o = toks[p++].v as CmpOp;
          const b = expr();
          if ('ok' in b) return b;
          a = { t: 'cmp', o, a, b };
        }
        args.push(a);
        if (peek()?.k === 'comma') p++;
        else if (peek()?.k !== 'rp') return fail('Expected "," or ")"');
      }
      if (peek()?.k !== 'rp') return fail('Missing closing bracket ")"');
      p++;
      depth--;
      const want = kind === 'one' ? [1, 1] : kind === 'round' ? [1, 2] : [2, 2];
      if (args.length < want[0] || args.length > want[1])
        return fail(`${f} needs ${want[0] === want[1] ? want[0] : want[0] + ' or ' + want[1]} value${want[1] > 1 ? 's' : ''}: ${FUNCTIONS[f].help}`, tk.at);
      if (kind === 'count' && args[0].t !== 'cmp') return fail('COUNT needs a comparison first, e.g. COUNT(Close > Open, 5)', tk.at);
      let n = 0;
      if (kind === 'window' || kind === 'count' || kind === 'back' || (kind === 'round' && args.length === 2)) {
        const last = args[args.length - 1];
        const max = kind === 'round' ? 6 : FUNCTION_MAX_WINDOW;
        const min = kind === 'round' ? 0 : 1;
        if (last.t !== 'num' || !Number.isInteger(last.v) || last.v < min || last.v > max)
          return fail(`The last value of ${f} must be a whole number from ${min} to ${max}`, tk.at);
        n = last.v;
        args.pop();
      }
      return { t: 'fn', f, args, n };
    }
    if (tk.k === 'name') {
      p++;
      const id = NAME_TO_ID.get(tk.v.toLowerCase().replace(/[^a-z0-9]/g, ''));
      const d = getIndicator(id);
      if (!d) return fail(`Unknown field or indicator "${tk.v}"`, tk.at);
      const args: number[] = [];
      if (peek()?.k === 'lp') {
        p++;
        while (peek() && peek().k !== 'rp') {
          let sign = 1;
          if (peek().k === 'op' && peek().v === '-') { sign = -1; p++; }
          if (peek()?.k !== 'num') return fail(`${d.short} takes numbers as parameters`);
          args.push(sign * Number(toks[p++].v));
          if (peek()?.k === 'comma') p++;
          else if (peek()?.k !== 'rp') return fail('Expected "," or ")"');
        }
        if (peek()?.k !== 'rp') return fail('Missing closing bracket ")"');
        p++;
        if (args.length > d.params.length) return fail(`${d.short} takes ${d.params.length} parameter${d.params.length === 1 ? '' : 's'}`, tk.at);
      }
      let output = d.outputs[0].key;
      if (peek()?.k === 'dot') {
        p++;
        const out = peek();
        if (out?.k !== 'name') return fail(`Expected an output name after "." (${d.outputs.map((o) => (o.key === 'signal' ? 'average' : o.key)).join(', ')})`);
        const want = out.v.toLowerCase() === 'average' ? 'signal' : out.v.toLowerCase();
        const match = d.outputs.find((o) => o.key.toLowerCase() === want || o.label.toLowerCase().replace(/[^a-z0-9%]/g, '') === want);
        if (!match) return fail(`${d.short} has no output "${out.v}". Use one of: ${d.outputs.map((o) => (o.key === 'signal' ? 'average' : o.key)).join(', ')}`, out.at);
        output = match.key;
        p++;
      }
      const params = { ...defaultParams(d.id) };
      d.params.forEach((pd, i) => { if (args[i] !== undefined) params[pd.key] = args[i]; });
      const op: Operand = { kind: 'indicator', id: d.id, output, params };
      refs.push(op);
      const pText = d.params.length ? `(${d.params.map((pd) => params[pd.key]).join(',')})` : '';
      // MACD's average line is stored as "signal" but always written as .average (education wording).
      return { t: 'ref', op, text: `${d.short.replace(/\s+/g, '')}${pText}${d.outputs.length > 1 && !(d.sourceOutputs && output === d.outputs[0].key) ? `.${output === 'signal' ? 'average' : output}` : ''}` };
    }
    return fail(`Unexpected "${tk.v}"`);
  };

  const ast = expr();
  if ('ok' in ast) return ast;
  if (p < toks.length) return fail(`Unexpected "${toks[p].v}"`);
  if (ast.t === 'cmp') return fail('A comparison is allowed only inside COUNT', 0);
  if (!refs.length) return fail('Use at least one price field or indicator', 0);
  return { ok: true, ast, refs, text: formulaText(ast), window: windowOf(ast) };
}

/** Candles the functions of a formula look back, nested windows added up. */
export function windowOf(n: FormulaNode): number {
  switch (n.t) {
    case 'num': case 'ref': return 0;
    case 'neg': return windowOf(n.a);
    case 'bin': case 'cmp': return Math.max(windowOf(n.a), windowOf(n.b));
    case 'fn': {
      const inner = Math.max(0, ...n.args.map(windowOf));
      const kind = FUNCTIONS[n.f].args;
      return inner + (kind === 'window' || kind === 'count' ? n.n - 1 : kind === 'back' ? n.n : 0);
    }
  }
}

const PREC: Record<string, number> = { '+': 1, '-': 1, '*': 2, '/': 2 };

/** Normalised text with only the brackets that are needed. */
export function formulaText(n: FormulaNode, parent = 0, right = false): string {
  switch (n.t) {
    case 'num': return String(n.v);
    case 'ref': return n.text;
    case 'neg': return `-${formulaText(n.a, 3)}`;
    case 'bin': {
      const p = PREC[n.o];
      const s = `${formulaText(n.a, p)} ${n.o} ${formulaText(n.b, p, true)}`;
      return p < parent || (right && p === parent) ? `(${s})` : s;
    }
    case 'cmp': return `${formulaText(n.a)} ${n.o} ${formulaText(n.b)}`;
    case 'fn': {
      const kind = FUNCTIONS[n.f].args;
      const extra = kind === 'window' || kind === 'count' || kind === 'back' || (kind === 'round' && n.n > 0) ? [String(n.n)] : [];
      return `${n.f}(${[...n.args.map((a) => formulaText(a)), ...extra].join(', ')})`;
    }
  }
}

const EPS = 1e-4;

/**
 * Evaluates with a value getter for indicator references, {@code back} candles before the evaluated one.
 * Null on missing data (warm-up, gaps) or division by zero: a function over n candles is null when any of
 * them is unknown, so it is never worked out from part of its window.
 */
export function evalFormula(n: FormulaNode, get: (op: Operand, back: number) => number | null, back = 0): number | null {
  switch (n.t) {
    case 'num': return n.v;
    case 'ref': return get(n.op, back);
    case 'neg': { const a = evalFormula(n.a, get, back); return a === null ? null : -a; }
    case 'cmp': {
      const a = evalFormula(n.a, get, back);
      const b = evalFormula(n.b, get, back);
      if (a === null || b === null) return null;
      const tol = EPS * Math.max(1, Math.abs(b));
      const r = n.o === '>' ? a > b : n.o === '<' ? a < b : n.o === '>=' ? a >= b : n.o === '<=' ? a <= b
        : n.o === '=' ? Math.abs(a - b) <= tol : Math.abs(a - b) > tol;
      return r ? 1 : 0;
    }
    case 'fn': {
      const kind = FUNCTIONS[n.f].args;
      if (kind === 'window' || kind === 'count') {
        let acc = n.f === 'HIGHEST' ? -Infinity : n.f === 'LOWEST' ? Infinity : 0;
        for (let k = 0; k < n.n; k++) {
          const v = evalFormula(n.args[0], get, back + k);
          if (v === null) return null;
          acc = n.f === 'HIGHEST' ? Math.max(acc, v) : n.f === 'LOWEST' ? Math.min(acc, v) : acc + v;
        }
        return acc;
      }
      if (kind === 'back') {
        const now = evalFormula(n.args[0], get, back);
        const then = evalFormula(n.args[0], get, back + n.n);
        if (n.f === 'AGO') return then;
        if (now === null || then === null || then === 0) return null;
        return ((now - then) / Math.abs(then)) * 100;
      }
      const a = evalFormula(n.args[0], get, back);
      if (a === null) return null;
      if (kind === 'pair') {
        const b = evalFormula(n.args[1], get, back);
        if (b === null) return null;
        return n.f === 'MIN' ? Math.min(a, b) : Math.max(a, b);
      }
      if (n.f === 'ABS') return Math.abs(a);
      if (n.f === 'FLOOR') return Math.floor(a + 1e-9);
      const m = 10 ** n.n;
      return Math.round(a * m + (a >= 0 ? 1e-9 : -1e-9)) / m;
    }
    case 'bin': {
      const a = evalFormula(n.a, get, back);
      const b = evalFormula(n.b, get, back);
      if (a === null || b === null) return null;
      if (n.o === '+') return a + b;
      if (n.o === '-') return a - b;
      if (n.o === '*') return a * b;
      if (b === 0) return null;
      const r = a / b;
      return Number.isFinite(r) ? r : null;
    }
  }
}

export const FORMULA_EXAMPLES = [
  '(Close - EMA(20)) / ATR(14)',
  'Volume / AVG_VOLUME(20)',
  '(High - Low) / Close * 100',
  'MACD(12,26,9).line - MACD(12,26,9).average',
  'BB(20,2).upper - BB(20,2).lower',
  'HIGHEST(High, 20)',
  'COUNT(Close > Open, 5)',
  'ROUND(PCTCHANGE(Close, 5), 1)',
];
