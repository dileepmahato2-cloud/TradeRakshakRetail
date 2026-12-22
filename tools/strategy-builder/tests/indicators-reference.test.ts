// The indicators the simplified Strategy Builder offers, checked against independent answers:
//  - TA-Lib, through the reference files the indicator audit made from real NSE daily candles
//    (backend/src/test/resources/indicators/*-ref.csv, written by make_ref.py; see INDICATOR-AUDIT.md);
//  - for the ones those files do not cover (TMA, Aroon, Fast Stochastic, Max/Min over N, Ichimoku), a plain
//    textbook version written out here, loop by loop, sharing no code with the engine.
// Values are compared once every indicator has warmed up (from candle 260 of 416), where an EMA's seed no
// longer shows; the warm-up itself is checked separately as "no value yet", never as a made-up number.

import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { getIndicator, defaultParams, type OHLCV } from '../src/core/indicators';

const DIR = join(__dirname, '..', '..', '..', 'backend', 'src', 'test', 'resources', 'indicators');
const STOCKS = ['TCS', 'RELIANCE', 'YESBANK'];
const FROM = 260;

interface Ref { s: OHLCV; col: Record<string, number[]> }

function load(sym: string): Ref {
  const lines = readFileSync(join(DIR, `${sym}-ref.csv`), 'utf8').trim().split(/\r?\n/);
  const head = lines[0].split(',');
  const rows = lines.slice(1).map((l) => l.split(','));
  const col: Record<string, number[]> = {};
  head.forEach((h, k) => { col[h] = rows.map((r) => (r[k] === '' ? NaN : Number(r[k]))); });
  const s: OHLCV = { t: rows.map((_, i) => i), o: col.open, h: col.high, l: col.low, c: col.close, v: col.volume };
  return { s, col };
}

const calc = (r: Ref, id: string, out: string, params: Record<string, number> = {}): number[] =>
  getIndicator(id)!.compute(r.s, { ...defaultParams(id), ...params })[out];

/** Every candle from FROM on agrees within tol (absolute, or relative to the size of the value). */
function agrees(got: number[], want: number[], tol: number) {
  let checked = 0;
  for (let i = FROM; i < want.length; i++) {
    if (Number.isNaN(want[i])) continue;
    const err = Math.abs(got[i] - want[i]);
    if (!(err <= tol * Math.max(1, Math.abs(want[i])))) throw new Error(`candle ${i}: engine ${got[i]}, reference ${want[i]}`);
    checked++;
  }
  expect(checked).toBeGreaterThan(100);
}

describe.each(STOCKS)('TA-Lib reference values, %s daily candles', (sym) => {
  const r = load(sym);
  const cases: Array<[string, string, string, Record<string, number>, string, number]> = [
    ['SMA 20', 'SMA', 'value', { period: 20 }, 'sma20', 1e-6],
    ['SMA 50', 'SMA', 'value', { period: 50 }, 'sma50', 1e-6],
    ['EMA 20', 'EMA', 'value', { period: 20 }, 'ema20', 1e-4],
    ['EMA 50', 'EMA', 'value', { period: 50 }, 'ema50', 1e-4],
    ['WMA 20', 'WMA', 'value', { period: 20 }, 'wma20', 1e-6],
    ['RSI 14', 'RSI', 'value', { period: 14 }, 'rsi14', 1e-3],
    ['MACD line', 'MACD', 'line', {}, 'macd', 1e-3],
    ['MACD signal', 'MACD', 'signal', {}, 'macd_signal', 1e-3],
    ['MACD histogram', 'MACD', 'hist', {}, 'macd_hist', 1e-3],
    ['ADX 14', 'ADX', 'adx', { period: 14 }, 'adx14', 1e-3],
    ['ADX DI positive', 'ADX', 'plusDi', { period: 14 }, 'plus_di14', 1e-3],
    ['ADX DI negative', 'ADX', 'minusDi', { period: 14 }, 'minus_di14', 1e-3],
    ['Williams %R 14', 'WILLR', 'value', { period: 14 }, 'willr14', 1e-6],
    ['CCI 20', 'CCI', 'value', { period: 20 }, 'cci20', 1e-3],
    ['MFI 14', 'MFI', 'value', { period: 14 }, 'mfi14', 1e-3],
    ['Slow stochastic %K', 'STOCH', 'k', { k: 14, smooth: 3, d: 3 }, 'stoch_k', 1e-4],
    ['Slow stochastic %D', 'STOCH', 'd', { k: 14, smooth: 3, d: 3 }, 'stoch_d', 1e-4],
    ['Stoch RSI %K (14,14,3,3)', 'STOCHRSI', 'k', { rsi: 14, stoch: 14, k: 3, d: 3 }, 'stochrsi_k', 1e-2],
    ['Stoch RSI %D (14,14,3,3)', 'STOCHRSI', 'd', { rsi: 14, stoch: 14, k: 3, d: 3 }, 'stochrsi_d', 1e-2],
    ['Upper Bollinger Band', 'BB', 'upper', { period: 20, mult: 2 }, 'bb_upper', 1e-6],
    ['Lower Bollinger Band', 'BB', 'lower', { period: 20, mult: 2 }, 'bb_lower', 1e-6],
    ['Parabolic SAR', 'PSAR', 'value', { step: 0.02, max: 0.2 }, 'sar', 1e-6],
  ];
  it.each(cases)('%s', (_name, id, out, params, refCol, tol) => {
    agrees(calc(r, id, out, params), r.col[refCol], tol);
  });

  // PSAR has no warm-up to hide behind: it is compared from its very first value, so the start
  // direction and every reversal (where TA-Lib holds the SAR outside the reversing candles) count.
  it('Parabolic SAR from the first candle', () => {
    const got = calc(r, 'PSAR', 'value', { step: 0.02, max: 0.2 });
    const want = r.col.sar;
    for (let i = 1; i < want.length; i++) expect(Math.abs(got[i] - want[i]), `candle ${i}`).toBeLessThanOrEqual(1e-6 * Math.max(1, Math.abs(want[i])));
  });
});

// ---------------------------------------------------------------- textbook versions

const range = (n: number) => Array.from({ length: n }, (_, i) => i);

/** TA-Lib TRIMA: a weighted average with triangular weights 1, 2, ..., peak, ..., 2, 1. */
function trima(c: number[], n: number): number[] {
  const w = range(n).map((k) => Math.min(k + 1, n - k));
  const sw = w.reduce((a, b) => a + b, 0);
  return c.map((_, i) => (i < n - 1 ? NaN : w.reduce((a, wk, k) => a + wk * c[i - n + 1 + k], 0) / sw));
}

/** Aroon over n: the bars since the highest high / lowest low in the last n + 1 candles, the latest one on a tie. */
function aroon(h: number[], l: number[], n: number) {
  const up = h.map(() => NaN); const down = h.map(() => NaN);
  for (let i = n; i < h.length; i++) {
    let hiAt = i; let loAt = i;
    for (let j = i; j >= i - n; j--) { if (h[j] > h[hiAt]) hiAt = j; if (l[j] < l[loAt]) loAt = j; }
    up[i] = (100 * (n - (i - hiAt))) / n;
    down[i] = (100 * (n - (i - loAt))) / n;
  }
  return { up, down };
}

const maxOf = (x: number[], i: number, n: number) => Math.max(...x.slice(i - n + 1, i + 1));
const minOf = (x: number[], i: number, n: number) => Math.min(...x.slice(i - n + 1, i + 1));
const avgOf = (x: number[], i: number, n: number) => x.slice(i - n + 1, i + 1).reduce((a, b) => a + b, 0) / n;

describe.each(STOCKS)('textbook values, %s daily candles', (sym) => {
  const r = load(sym);
  const { h, l, c } = r.s;

  it.each([[20], [9], [10]])('TMA %i equals the triangular-weighted average (TA-Lib TRIMA)', (n) => {
    agrees(calc(r, 'TMA', 'value', { period: n }), trima(c, n), 1e-9);
  });

  it('Aroon Up and Down 25', () => {
    const want = aroon(h, l, 25);
    agrees(calc(r, 'AROON', 'up', { period: 25 }), want.up, 1e-9);
    agrees(calc(r, 'AROON', 'down', { period: 25 }), want.down, 1e-9);
  });

  it('Fast stochastic %K is the raw reading and %D its 3-candle average (TA-Lib STOCHF 14,3)', () => {
    const k = c.map((x, i) => (i < 13 ? NaN : (100 * (x - minOf(l, i, 14))) / (maxOf(h, i, 14) - minOf(l, i, 14))));
    const d = k.map((_, i) => (i < 15 ? NaN : avgOf(k, i, 3)));
    agrees(calc(r, 'STOCH_FAST', 'k', { k: 14, d: 3 }), k, 1e-9);
    agrees(calc(r, 'STOCH_FAST', 'd', { k: 14, d: 3 }), d, 1e-9);
  });

  it('Fast stochastic smoothed by 3 is exactly the slow stochastic', () => {
    const fast = calc(r, 'STOCH_FAST', 'k', { k: 14, d: 3 });
    const slowK = calc(r, 'STOCH', 'k', { k: 14, smooth: 3, d: 3 });
    agrees(fast.map((_, i) => (i < 15 ? NaN : avgOf(fast, i, 3))), slowK, 1e-9);
  });

  it.each([['high', 'h'], ['close', 'c'], ['low', 'l']] as const)('Max and Min over 20 days of %s, this candle included', (out, key) => {
    const x = r.s[key];
    agrees(calc(r, 'MAX_N', out, { period: 20 }), x.map((_, i) => (i < 19 ? NaN : maxOf(x, i, 20))), 0);
    agrees(calc(r, 'MIN_N', out, { period: 20 }), x.map((_, i) => (i < 19 ? NaN : minOf(x, i, 20))), 0);
  });

  it('Ichimoku lines (9, 26, 52): conversion, base, and both leading spans shifted 26 ahead', () => {
    const mid = (i: number, n: number) => (i < n - 1 ? NaN : (maxOf(h, i, n) + minOf(l, i, n)) / 2);
    const conv = c.map((_, i) => mid(i, 9));
    const base = c.map((_, i) => mid(i, 26));
    const spanA = c.map((_, i) => (i < 26 ? NaN : (conv[i - 26] + base[i - 26]) / 2));
    const spanB = c.map((_, i) => (i < 26 ? NaN : mid(i - 26, 52)));
    agrees(calc(r, 'ICHIMOKU', 'conversion'), conv, 1e-9);
    agrees(calc(r, 'ICHIMOKU', 'base'), base, 1e-9);
    agrees(calc(r, 'ICHIMOKU', 'spanA'), spanA, 1e-9);
    agrees(calc(r, 'ICHIMOKU', 'spanB'), spanB, 1e-9);
    agrees(calc(r, 'ICHIMOKU', 'cloudTop'), spanA.map((a, i) => Math.max(a, spanB[i])), 1e-9);
  });
});

describe('warm-up gives no value, never a stand-in', () => {
  const r = load('TCS');
  it.each([
    ['MAX_N', 'high', { period: 20 }, 19], ['MIN_N', 'low', { period: 20 }, 19], ['STOCH_FAST', 'k', { k: 14, d: 3 }, 13],
    ['STOCH_FAST', 'd', { k: 14, d: 3 }, 15], ['TMA', 'value', { period: 20 }, 19],
  ] as const)('%s %s', (id, out, params, firstValue) => {
    const v = calc(r, id, out, params);
    expect(v.slice(0, firstValue).every(Number.isNaN)).toBe(true);
    expect(Number.isFinite(v[firstValue])).toBe(true);
  });
});
