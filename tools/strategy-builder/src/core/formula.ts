// Custom formulas (spec Section 4.8): arithmetic over price fields and indicators.
//   (Close - EMA(20)) / ATR(14)      Volume / AVG_VOLUME(20)      MACD(12,26,9).signal * 2
// Grammar:  expr := term (('+' | '-') term)*     term := unary (('*' | '/') unary)*
//           unary := '-' unary | primary          primary := number | ref | '(' expr ')'
//           ref := NAME ['(' number (',' number)* ')'] ['.' OUTPUT]
// Indicator parameters are positional, in the order the catalog lists them; missing ones use defaults.

import type { Operand } from '../types/strategy';
import { defaultParams, getIndicator, INDICATORS } from './indicators';

export type FormulaNode =
  | { t: 'num'; v: number }
  | { t: 'ref'; op: Operand; text: string }
  | { t: 'neg'; a: FormulaNode }
  | { t: 'bin'; o: '+' | '-' | '*' | '/'; a: FormulaNode; b: FormulaNode };

export interface ParsedFormula { ok: true; ast: FormulaNode; refs: Operand[]; text: string }
export interface FormulaError { ok: false; error: string; at: number }

const NAME_TO_ID = new Map<string, string>();
for (const d of INDICATORS) {
  NAME_TO_ID.set(d.id.toLowerCase().replace(/[^a-z0-9]/g, ''), d.id);
  NAME_TO_ID.set(d.short.toLowerCase().replace(/[^a-z0-9]/g, ''), d.id);
}

export const FORMULA_MAX_LENGTH = 200;

type Tok = { k: 'num' | 'name' | 'op' | 'lp' | 'rp' | 'comma' | 'dot'; v: string; at: number };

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
        if (out?.k !== 'name') return fail(`Expected an output name after "." (${d.outputs.map((o) => o.key).join(', ')})`);
        const match = d.outputs.find((o) => o.key.toLowerCase() === out.v.toLowerCase() || o.label.toLowerCase().replace(/[^a-z0-9%]/g, '') === out.v.toLowerCase());
        if (!match) return fail(`${d.short} has no output "${out.v}". Use one of: ${d.outputs.map((o) => o.key).join(', ')}`, out.at);
        output = match.key;
        p++;
      }
      const params = { ...defaultParams(d.id) };
      d.params.forEach((pd, i) => { if (args[i] !== undefined) params[pd.key] = args[i]; });
      const op: Operand = { kind: 'indicator', id: d.id, output, params };
      refs.push(op);
      const pText = d.params.length ? `(${d.params.map((pd) => params[pd.key]).join(',')})` : '';
      return { t: 'ref', op, text: `${d.short.replace(/\s+/g, '')}${pText}${d.outputs.length > 1 ? `.${output}` : ''}` };
    }
    return fail(`Unexpected "${tk.v}"`);
  };

  const ast = expr();
  if ('ok' in ast) return ast;
  if (p < toks.length) return fail(`Unexpected "${toks[p].v}"`);
  if (!refs.length) return fail('Use at least one price field or indicator', 0);
  return { ok: true, ast, refs, text: formulaText(ast) };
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
  }
}

/** Evaluates with a value getter for indicator references; null on missing data or division by zero. */
export function evalFormula(n: FormulaNode, get: (op: Operand) => number | null): number | null {
  switch (n.t) {
    case 'num': return n.v;
    case 'ref': return get(n.op);
    case 'neg': { const a = evalFormula(n.a, get); return a === null ? null : -a; }
    case 'bin': {
      const a = evalFormula(n.a, get);
      const b = evalFormula(n.b, get);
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
  'MACD(12,26,9).line - MACD(12,26,9).signal',
  'BB(20,2).upper - BB(20,2).lower',
];
