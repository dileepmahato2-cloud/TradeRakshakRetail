// Causal series helpers. Every output value at index i depends only on inputs at
// indices <= i, which is what keeps indicator values free of look-ahead.
// Undefined values are NaN.

export type Series = number[];

export const nanSeries = (n: number): Series => new Array<number>(n).fill(NaN);

export function firstValid(src: Series): number {
  for (let i = 0; i < src.length; i++) if (!Number.isNaN(src[i])) return i;
  return -1;
}

/** Rolling simple moving average; NaN until the window holds n valid values. */
export function sma(src: Series, n: number): Series {
  const out = nanSeries(src.length);
  let sum = 0;
  let valid = 0;
  for (let i = 0; i < src.length; i++) {
    const v = src[i];
    if (!Number.isNaN(v)) { sum += v; valid++; }
    if (i >= n) {
      const old = src[i - n];
      if (!Number.isNaN(old)) { sum -= old; valid--; }
    }
    if (i >= n - 1 && valid === n) out[i] = sum / n;
  }
  return out;
}

function seededRecursive(src: Series, n: number, alpha: number): Series {
  const out = nanSeries(src.length);
  const f = firstValid(src);
  if (f < 0 || f + n - 1 >= src.length) return out;
  let seed = 0;
  for (let i = f; i < f + n; i++) seed += src[i];
  let prev = seed / n;
  out[f + n - 1] = prev;
  for (let i = f + n; i < src.length; i++) {
    const v = src[i];
    if (Number.isNaN(v)) { out[i] = prev; continue; }
    prev = alpha * v + (1 - alpha) * prev;
    out[i] = prev;
  }
  return out;
}

/** Exponential moving average seeded with the SMA of the first n valid values. */
export const ema = (src: Series, n: number): Series => seededRecursive(src, n, 2 / (n + 1));

/** Wilder's smoothing (RMA), used by RSI, ATR and ADX. */
export const rma = (src: Series, n: number): Series => seededRecursive(src, n, 1 / n);

export function wma(src: Series, n: number): Series {
  const out = nanSeries(src.length);
  const denom = (n * (n + 1)) / 2;
  for (let i = n - 1; i < src.length; i++) {
    let s = 0;
    let ok = true;
    for (let k = 0; k < n; k++) {
      const v = src[i - k];
      if (Number.isNaN(v)) { ok = false; break; }
      s += v * (n - k);
    }
    if (ok) out[i] = s / denom;
  }
  return out;
}

export function rollingSum(src: Series, n: number): Series {
  const m = sma(src, n);
  return m.map((v) => v * n);
}

/** Population standard deviation over a window of n. */
export function stdev(src: Series, n: number): Series {
  const out = nanSeries(src.length);
  const mean = sma(src, n);
  for (let i = n - 1; i < src.length; i++) {
    if (Number.isNaN(mean[i])) continue;
    let acc = 0;
    for (let k = 0; k < n; k++) acc += (src[i - k] - mean[i]) ** 2;
    out[i] = Math.sqrt(acc / n);
  }
  return out;
}

export function highest(src: Series, n: number): Series {
  const out = nanSeries(src.length);
  for (let i = n - 1; i < src.length; i++) {
    let m = -Infinity;
    for (let k = 0; k < n; k++) m = Math.max(m, src[i - k]);
    out[i] = Number.isFinite(m) ? m : NaN;
  }
  return out;
}

export function lowest(src: Series, n: number): Series {
  const out = nanSeries(src.length);
  for (let i = n - 1; i < src.length; i++) {
    let m = Infinity;
    for (let k = 0; k < n; k++) m = Math.min(m, src[i - k]);
    out[i] = Number.isFinite(m) ? m : NaN;
  }
  return out;
}

/** Value n bars earlier (NaN for the first n bars). */
export function lag(src: Series, n: number): Series {
  const out = nanSeries(src.length);
  for (let i = n; i < src.length; i++) out[i] = src[i - n];
  return out;
}

export const zip = (a: Series, b: Series, f: (x: number, y: number) => number): Series =>
  a.map((x, i) => f(x, b[i]));
