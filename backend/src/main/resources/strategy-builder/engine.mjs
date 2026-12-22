import { createInterface } from "node:readline";
const AVAILABLE_SEGMENTS = ["NSE_EQ"];
const AVAILABLE_TIMEFRAMES = ["1D", "1W"];
const segmentAvailable = (s) => AVAILABLE_SEGMENTS.includes(s);
const timeframeAvailable = (tf) => AVAILABLE_TIMEFRAMES.includes(tf);
const styleAvailable = (s) => s !== "INTRADAY";
const COMPARATORS = [
  { id: "gt", label: "Greater than", symbol: ">", needsRight: true, needsRight2: false, needsN: false },
  { id: "lt", label: "Less than", symbol: "<", needsRight: true, needsRight2: false, needsN: false },
  { id: "gte", label: "Greater than or equal", symbol: ">=", needsRight: true, needsRight2: false, needsN: false },
  { id: "lte", label: "Less than or equal", symbol: "<=", needsRight: true, needsRight2: false, needsN: false },
  { id: "eq", label: "Equal to", symbol: "=", needsRight: true, needsRight2: false, needsN: false },
  { id: "neq", label: "Not equal to", symbol: "≠", needsRight: true, needsRight2: false, needsN: false },
  { id: "crosses_above", label: "Crosses above", symbol: "crosses above", needsRight: true, needsRight2: false, needsN: false },
  { id: "crosses_below", label: "Crosses below", symbol: "crosses below", needsRight: true, needsRight2: false, needsN: false },
  { id: "between", label: "Between", symbol: "between", needsRight: true, needsRight2: true, needsN: false },
  { id: "increasing", label: "Increasing for n bars", symbol: "increasing", needsRight: false, needsRight2: false, needsN: true },
  { id: "decreasing", label: "Decreasing for n bars", symbol: "decreasing", needsRight: false, needsRight2: false, needsN: true }
];
const comparatorMeta = (id) => COMPARATORS.find((c) => c.id === id) ?? COMPARATORS[0];
const nanSeries = (n) => new Array(n).fill(NaN);
function firstValid(src) {
  for (let i = 0; i < src.length; i++) if (!Number.isNaN(src[i])) return i;
  return -1;
}
function sma(src, n) {
  const out = nanSeries(src.length);
  let sum = 0;
  let valid = 0;
  for (let i = 0; i < src.length; i++) {
    const v = src[i];
    if (!Number.isNaN(v)) {
      sum += v;
      valid++;
    }
    if (i >= n) {
      const old = src[i - n];
      if (!Number.isNaN(old)) {
        sum -= old;
        valid--;
      }
    }
    if (i >= n - 1 && valid === n) out[i] = sum / n;
  }
  return out;
}
function seededRecursive(src, n, alpha) {
  const out = nanSeries(src.length);
  const f = firstValid(src);
  if (f < 0 || f + n - 1 >= src.length) return out;
  let seed = 0;
  for (let i = f; i < f + n; i++) seed += src[i];
  let prev = seed / n;
  out[f + n - 1] = prev;
  for (let i = f + n; i < src.length; i++) {
    const v = src[i];
    if (Number.isNaN(v)) {
      out[i] = prev;
      continue;
    }
    prev = alpha * v + (1 - alpha) * prev;
    out[i] = prev;
  }
  return out;
}
const ema = (src, n) => seededRecursive(src, n, 2 / (n + 1));
const rma = (src, n) => seededRecursive(src, n, 1 / n);
function wma(src, n) {
  const out = nanSeries(src.length);
  const denom = n * (n + 1) / 2;
  for (let i = n - 1; i < src.length; i++) {
    let s = 0;
    let ok = true;
    for (let k = 0; k < n; k++) {
      const v = src[i - k];
      if (Number.isNaN(v)) {
        ok = false;
        break;
      }
      s += v * (n - k);
    }
    if (ok) out[i] = s / denom;
  }
  return out;
}
function rollingSum(src, n) {
  const m = sma(src, n);
  return m.map((v) => v * n);
}
function stdev(src, n) {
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
function highest(src, n) {
  const out = nanSeries(src.length);
  for (let i = n - 1; i < src.length; i++) {
    let m = -Infinity;
    for (let k = 0; k < n; k++) m = Math.max(m, src[i - k]);
    out[i] = Number.isFinite(m) ? m : NaN;
  }
  return out;
}
function lowest(src, n) {
  const out = nanSeries(src.length);
  for (let i = n - 1; i < src.length; i++) {
    let m = Infinity;
    for (let k = 0; k < n; k++) m = Math.min(m, src[i - k]);
    out[i] = Number.isFinite(m) ? m : NaN;
  }
  return out;
}
function lag(src, n) {
  const out = nanSeries(src.length);
  for (let i = n; i < src.length; i++) out[i] = src[i - n];
  return out;
}
const zip = (a, b, f) => a.map((x, i) => f(x, b[i]));
const toOHLCV = (candles) => ({
  t: candles.map((x) => x.t),
  o: candles.map((x) => x.o),
  h: candles.map((x) => x.h),
  l: candles.map((x) => x.l),
  c: candles.map((x) => x.c),
  v: candles.map((x) => x.v)
});
const P = (key, label, def2, min, max, step = 1) => ({ key, label, default: def2, min, max, step });
const O = (key, label) => ({ key, label });
const PERIOD = (def2, min = 1, max = 500) => P("period", "Period", def2, min, max);
const trueRange = (s) => s.c.map((_, i) => i === 0 ? s.h[0] - s.l[0] : Math.max(s.h[i] - s.l[i], Math.abs(s.h[i] - s.c[i - 1]), Math.abs(s.l[i] - s.c[i - 1])));
const atrSeries = (s, n) => rma(trueRange(s), n);
function rsiSeries(src, n) {
  const gains = nanSeries(src.length);
  const losses = nanSeries(src.length);
  for (let i = 1; i < src.length; i++) {
    const d = src[i] - src[i - 1];
    gains[i] = Number.isNaN(d) ? NaN : Math.max(d, 0);
    losses[i] = Number.isNaN(d) ? NaN : Math.max(-d, 0);
  }
  const ag = rma(gains, n);
  const al = rma(losses, n);
  return ag.map((g, i) => {
    const l = al[i];
    if (Number.isNaN(g) || Number.isNaN(l)) return NaN;
    if (l === 0) return g === 0 ? 50 : 100;
    return 100 - 100 / (1 + g / l);
  });
}
function stochOf(src, hi, lo, n) {
  const hh = highest(hi, n);
  const ll = lowest(lo, n);
  return src.map((v, i) => {
    const range = hh[i] - ll[i];
    if (Number.isNaN(range)) return NaN;
    return range === 0 ? 50 : 100 * (v - ll[i]) / range;
  });
}
function def(id, name, short, category, description, outputs, params, lookback, compute, intradayOnly = false) {
  return { id, name, short, category, description, outputs, params, lookback, compute, intradayOnly };
}
const V = [O("value", "Value")];
const SRC = [O("value", "of Close"), O("open", "of Open"), O("high", "of High"), O("low", "of Low"), O("volume", "of Volume")];
const bySource = (f) => (s, p) => ({ value: f(s.c, p.period), open: f(s.o, p.period), high: f(s.h, p.period), low: f(s.l, p.period), volume: f(s.v, p.period) });
const sourced = (d) => ({ ...d, sourceOutputs: true });
const INDICATORS = [
  // ---- Price & candle fields
  def("OPEN", "Open", "Open", "Price & candle", "Candle open price.", V, [], () => 0, (s) => ({ value: s.o })),
  def("HIGH", "High", "High", "Price & candle", "Candle high price.", V, [], () => 0, (s) => ({ value: s.h })),
  def("LOW", "Low", "Low", "Price & candle", "Candle low price.", V, [], () => 0, (s) => ({ value: s.l })),
  def("CLOSE", "Close", "Close", "Price & candle", "Candle close price.", V, [], () => 0, (s) => ({ value: s.c })),
  def("VOLUME", "Volume", "Volume", "Volume", "Traded volume of the candle.", V, [], () => 0, (s) => ({ value: s.v })),
  def(
    "PREV_CLOSE",
    "Previous close",
    "Prev Close",
    "Price & candle",
    "Close of the previous candle.",
    V,
    [],
    () => 1,
    (s) => ({ value: lag(s.c, 1) })
  ),
  def(
    "TYPICAL",
    "Typical price",
    "Typical",
    "Price & candle",
    "(High + Low + Close) / 3.",
    V,
    [],
    () => 0,
    (s) => ({ value: s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3) })
  ),
  def(
    "CHANGE_PCT",
    "Percentage change",
    "% Change",
    "Price & candle",
    "Close vs previous close, in %.",
    V,
    [],
    () => 1,
    (s) => ({ value: s.c.map((c, i) => i === 0 ? NaN : (c - s.c[i - 1]) / s.c[i - 1] * 100) })
  ),
  def(
    "BODY_PCT",
    "Candle body %",
    "Body %",
    "Price & candle",
    "|Close − Open| as % of the candle range.",
    V,
    [],
    () => 0,
    (s) => ({ value: s.c.map((c, i) => {
      const r = s.h[i] - s.l[i];
      return r === 0 ? 0 : Math.abs(c - s.o[i]) / r * 100;
    }) })
  ),
  def(
    "UPPER_WICK_PCT",
    "Upper wick %",
    "Upper wick %",
    "Price & candle",
    "Upper shadow as % of the candle range.",
    V,
    [],
    () => 0,
    (s) => ({ value: s.c.map((c, i) => {
      const r = s.h[i] - s.l[i];
      return r === 0 ? 0 : (s.h[i] - Math.max(c, s.o[i])) / r * 100;
    }) })
  ),
  def(
    "LOWER_WICK_PCT",
    "Lower wick %",
    "Lower wick %",
    "Price & candle",
    "Lower shadow as % of the candle range.",
    V,
    [],
    () => 0,
    (s) => ({ value: s.c.map((c, i) => {
      const r = s.h[i] - s.l[i];
      return r === 0 ? 0 : (Math.min(c, s.o[i]) - s.l[i]) / r * 100;
    }) })
  ),
  def(
    "HA",
    "Heikin-Ashi candle",
    "HA",
    "Price & candle",
    "Smoothed candle: close = (O+H+L+C)/4, open = average of the previous HA open and close.",
    [O("close", "Close"), O("open", "Open"), O("high", "High"), O("low", "Low")],
    [],
    () => 10,
    (s) => {
      const close = s.c.map((c, i) => (s.o[i] + s.h[i] + s.l[i] + c) / 4);
      const open = [];
      for (let i = 0; i < close.length; i++) open.push(i === 0 ? (s.o[0] + s.c[0]) / 2 : (open[i - 1] + close[i - 1]) / 2);
      return { close, open, high: s.h.map((h, i) => Math.max(h, open[i], close[i])), low: s.l.map((l, i) => Math.min(l, open[i], close[i])) };
    }
  ),
  // ---- Moving averages
  sourced(def(
    "SMA",
    "Simple moving average",
    "SMA",
    "Moving averages",
    "Average over the period, of the close unless another price is chosen.",
    SRC,
    [PERIOD(20)],
    (p) => p.period,
    bySource(sma)
  )),
  sourced(def(
    "EMA",
    "Exponential moving average",
    "EMA",
    "Moving averages",
    "Weighted toward recent values; of the close unless another price is chosen.",
    SRC,
    [PERIOD(20)],
    (p) => p.period,
    bySource(ema)
  )),
  sourced(def(
    "WMA",
    "Weighted moving average",
    "WMA",
    "Moving averages",
    "Linearly weighted average; of the close unless another price is chosen.",
    SRC,
    [PERIOD(20)],
    (p) => p.period,
    bySource(wma)
  )),
  def(
    "VWMA",
    "Volume-weighted moving average",
    "VWMA",
    "Moving averages",
    "Average close weighted by volume.",
    V,
    [PERIOD(20)],
    (p) => p.period,
    (s, p) => {
      const pv = rollingSum(zip(s.c, s.v, (c, v) => c * v), p.period);
      const vv = rollingSum(s.v, p.period);
      return { value: zip(pv, vv, (a, b) => b === 0 ? NaN : a / b) };
    }
  ),
  def(
    "HMA",
    "Hull moving average",
    "HMA",
    "Moving averages",
    "Low-lag average: WMA(2·WMA(n/2) − WMA(n), √n).",
    V,
    [PERIOD(20, 2)],
    (p) => p.period + Math.floor(Math.sqrt(p.period)),
    (s, p) => {
      const half = wma(s.c, Math.max(1, Math.floor(p.period / 2)));
      const full = wma(s.c, p.period);
      return { value: wma(zip(half, full, (a, b) => 2 * a - b), Math.max(1, Math.floor(Math.sqrt(p.period)))) };
    }
  ),
  sourced(def(
    "TMA",
    "Triangular moving average",
    "TMA",
    "Moving averages",
    "An average of an average: SMA(SMA(price, ⌈n/2⌉), ⌊n/2⌋+1), of the close unless another price is chosen.",
    SRC,
    [PERIOD(20, 2)],
    (p) => p.period + 1,
    bySource((x, n) => sma(sma(x, Math.ceil(n / 2)), Math.floor(n / 2) + 1))
  )),
  // ---- Momentum
  def(
    "WILLR",
    "Williams %R",
    "Williams %R",
    "Momentum",
    "Close against the highest high and lowest low of the period, from -100 to 0.",
    V,
    [PERIOD(14, 2, 200)],
    (p) => p.period,
    (s, p) => {
      const hh = highest(s.h, p.period), ll = lowest(s.l, p.period);
      return { value: s.c.map((c, i) => {
        const r = hh[i] - ll[i];
        return Number.isNaN(r) ? NaN : r === 0 ? -50 : -100 * (hh[i] - c) / r;
      }) };
    }
  ),
  def(
    "RSI",
    "Relative Strength Index",
    "RSI",
    "Momentum",
    "Wilder RSI, 0–100.",
    V,
    [PERIOD(14, 2, 200)],
    (p) => p.period + 1,
    (s, p) => ({ value: rsiSeries(s.c, p.period) })
  ),
  def(
    "STOCH",
    "Slow stochastic",
    "Stoch",
    "Momentum",
    "Close vs high–low range, smoothed (slow %K = fast %K averaged).",
    [O("k", "%K"), O("d", "%D")],
    [P("k", "%K length", 14, 1, 200), P("smooth", "%K smoothing", 3, 1, 50), P("d", "%D length", 3, 1, 50)],
    (p) => p.k + p.smooth + p.d,
    (s, p) => {
      const k = sma(stochOf(s.c, s.h, s.l, p.k), p.smooth);
      return { k, d: sma(k, p.d) };
    }
  ),
  // Fast stochastic: %K is the raw reading (no smoothing), %D its average. TA-Lib STOCHF(k, d, SMA).
  def(
    "STOCH_FAST",
    "Fast stochastic",
    "Fast Stoch",
    "Momentum",
    "Close vs high–low range, unsmoothed %K and its %D average.",
    [O("k", "%K"), O("d", "%D")],
    [P("k", "%K length", 14, 1, 200), P("d", "%D length", 3, 1, 50)],
    (p) => p.k + p.d,
    (s, p) => {
      const k = stochOf(s.c, s.h, s.l, p.k);
      return { k, d: sma(k, p.d) };
    }
  ),
  def(
    "STOCHRSI",
    "Stochastic RSI",
    "Stoch RSI",
    "Momentum",
    "Stochastic applied to RSI.",
    [O("k", "%K"), O("d", "%D")],
    [P("rsi", "RSI length", 14, 2, 200), P("stoch", "Stoch length", 14, 1, 200), P("k", "%K smoothing", 3, 1, 50), P("d", "%D smoothing", 3, 1, 50)],
    (p) => p.rsi + p.stoch + p.k + p.d,
    (s, p) => {
      const r = rsiSeries(s.c, p.rsi);
      const k = sma(stochOf(r, r, r, p.stoch), p.k);
      return { k, d: sma(k, p.d) };
    }
  ),
  def(
    "CCI",
    "Commodity Channel Index",
    "CCI",
    "Momentum",
    "Deviation of typical price from its average.",
    V,
    [PERIOD(20, 2)],
    (p) => p.period,
    (s, p) => {
      const tp = s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3);
      const m = sma(tp, p.period);
      const out = nanSeries(tp.length);
      for (let i = p.period - 1; i < tp.length; i++) {
        let md = 0;
        for (let k = 0; k < p.period; k++) md += Math.abs(tp[i - k] - m[i]);
        md /= p.period;
        out[i] = md === 0 ? 0 : (tp[i] - m[i]) / (0.015 * md);
      }
      return { value: out };
    }
  ),
  def(
    "ROC",
    "Rate of change",
    "ROC",
    "Momentum",
    "% change of close over n bars.",
    V,
    [PERIOD(12)],
    (p) => p.period,
    (s, p) => ({ value: zip(s.c, lag(s.c, p.period), (c, b) => (c - b) / b * 100) })
  ),
  def(
    "MOM",
    "Momentum",
    "Momentum",
    "Momentum",
    "Close minus close n bars ago.",
    V,
    [PERIOD(10)],
    (p) => p.period,
    (s, p) => ({ value: zip(s.c, lag(s.c, p.period), (c, b) => c - b) })
  ),
  // ---- Trend
  def(
    "MACD",
    "MACD",
    "MACD",
    "Trend",
    "EMA(fast) − EMA(slow), with its average line (an EMA of the MACD line).",
    // The key "signal" is kept so saved strategies load; only the shown name changed (education wording).
    [O("line", "MACD line"), O("signal", "Average line"), O("hist", "Histogram")],
    [P("fast", "Fast", 12, 1, 200), P("slow", "Slow", 26, 2, 400), P("signal", "Average", 9, 1, 100)],
    (p) => p.slow + p.signal,
    (s, p) => {
      const line = zip(ema(s.c, p.fast), ema(s.c, p.slow), (a, b) => a - b);
      const signal = ema(line, p.signal);
      return { line, signal, hist: zip(line, signal, (a, b) => a - b) };
    }
  ),
  def(
    "ADX",
    "Average Directional Index",
    "ADX",
    "Trend",
    "Trend strength with +DI / −DI.",
    [O("adx", "ADX"), O("plusDi", "+DI"), O("minusDi", "−DI")],
    [PERIOD(14, 2, 200)],
    (p) => p.period * 2,
    (s, p) => {
      const n = s.c.length;
      const pdm = nanSeries(n);
      const mdm = nanSeries(n);
      for (let i = 1; i < n; i++) {
        const up = s.h[i] - s.h[i - 1];
        const dn = s.l[i - 1] - s.l[i];
        pdm[i] = up > dn && up > 0 ? up : 0;
        mdm[i] = dn > up && dn > 0 ? dn : 0;
      }
      const tr = trueRange(s);
      tr[0] = NaN;
      const atr = rma(tr, p.period);
      const plusDi = zip(rma(pdm, p.period), atr, (a, b) => b === 0 ? 0 : 100 * a / b);
      const minusDi = zip(rma(mdm, p.period), atr, (a, b) => b === 0 ? 0 : 100 * a / b);
      const dx = zip(plusDi, minusDi, (a, b) => a + b === 0 ? 0 : 100 * Math.abs(a - b) / (a + b));
      return { adx: rma(dx, p.period), plusDi, minusDi };
    }
  ),
  def(
    "SUPERTREND",
    "Supertrend",
    "Supertrend",
    "Trend",
    "ATR trailing band; direction +1 up, −1 down.",
    [O("value", "Line"), O("direction", "Direction")],
    [P("period", "ATR period", 10, 1, 200), P("mult", "Multiplier", 3, 0.5, 10, 0.5)],
    (p) => p.period,
    (s, p) => {
      const n = s.c.length;
      const atr = atrSeries(s, p.period);
      const value = nanSeries(n);
      const direction = nanSeries(n);
      let fu = NaN;
      let fl = NaN;
      let dir = 1;
      for (let i = 0; i < n; i++) {
        if (Number.isNaN(atr[i])) continue;
        const mid = (s.h[i] + s.l[i]) / 2;
        const bu = mid + p.mult * atr[i];
        const bl = mid - p.mult * atr[i];
        const pc = i > 0 ? s.c[i - 1] : s.c[i];
        fu = Number.isNaN(fu) || bu < fu || pc > fu ? bu : fu;
        fl = Number.isNaN(fl) || bl > fl || pc < fl ? bl : fl;
        if (dir === 1 && s.c[i] < fl) dir = -1;
        else if (dir === -1 && s.c[i] > fu) dir = 1;
        value[i] = dir === 1 ? fl : fu;
        direction[i] = dir;
      }
      return { value, direction };
    }
  ),
  def(
    "AROON",
    "Aroon",
    "Aroon",
    "Trend",
    "Bars since the period high / low, 0–100.",
    [O("up", "Aroon up"), O("down", "Aroon down")],
    [PERIOD(25, 2, 200)],
    (p) => p.period + 1,
    (s, p) => {
      const n = s.c.length;
      const up = nanSeries(n);
      const down = nanSeries(n);
      for (let i = p.period; i < n; i++) {
        let hi = -Infinity;
        let lo = Infinity;
        let hiAgo = 0;
        let loAgo = 0;
        for (let k = 0; k <= p.period; k++) {
          if (s.h[i - k] > hi) {
            hi = s.h[i - k];
            hiAgo = k;
          }
          if (s.l[i - k] < lo) {
            lo = s.l[i - k];
            loAgo = k;
          }
        }
        up[i] = 100 * (p.period - hiAgo) / p.period;
        down[i] = 100 * (p.period - loAgo) / p.period;
      }
      return { up, down };
    }
  ),
  def(
    "PSAR",
    "Parabolic SAR",
    "PSAR",
    "Trend",
    "Stop-and-reverse trailing points.",
    V,
    [P("step", "Step", 0.02, 1e-3, 0.2, 1e-3), P("max", "Maximum", 0.2, 0.01, 1, 0.01)],
    () => 2,
    (s, p) => {
      const n = s.c.length;
      const out = nanSeries(n);
      if (n < 2) return { value: out };
      const diffP = s.h[1] - s.h[0];
      const diffM = s.l[0] - s.l[1];
      let up = !(diffM > 0 && diffM > diffP);
      let sar = up ? s.l[0] : s.h[0];
      let ep = up ? s.h[1] : s.l[1];
      let af = p.step;
      let newLow = s.l[1];
      let newHigh = s.h[1];
      for (let i = 1; i < n; i++) {
        const prevLow = newLow;
        const prevHigh = newHigh;
        newLow = s.l[i];
        newHigh = s.h[i];
        if (up) {
          if (newLow <= sar) {
            up = false;
            sar = Math.max(ep, prevHigh, newHigh);
            out[i] = sar;
            af = p.step;
            ep = newLow;
            sar = Math.max(sar + af * (ep - sar), prevHigh, newHigh);
          } else {
            out[i] = sar;
            if (newHigh > ep) {
              ep = newHigh;
              af = Math.min(af + p.step, p.max);
            }
            sar = Math.min(sar + af * (ep - sar), prevLow, newLow);
          }
        } else if (newHigh >= sar) {
          up = true;
          sar = Math.min(ep, prevLow, newLow);
          out[i] = sar;
          af = p.step;
          ep = newHigh;
          sar = Math.min(sar + af * (ep - sar), prevLow, newLow);
        } else {
          out[i] = sar;
          if (newLow < ep) {
            ep = newLow;
            af = Math.min(af + p.step, p.max);
          }
          sar = Math.max(sar + af * (ep - sar), prevHigh, newHigh);
        }
      }
      return { value: out };
    }
  ),
  // ---- Volatility
  def(
    "ATR",
    "Average True Range",
    "ATR",
    "Volatility",
    "Wilder-smoothed true range.",
    V,
    [PERIOD(14)],
    (p) => p.period,
    (s, p) => ({ value: atrSeries(s, p.period) })
  ),
  def(
    "BB",
    "Bollinger Bands",
    "BB",
    "Volatility",
    "SMA ± k standard deviations.",
    [O("upper", "Upper"), O("middle", "Middle"), O("lower", "Lower")],
    [PERIOD(20, 2), P("mult", "Std dev multiplier", 2, 0.5, 5, 0.1)],
    (p) => p.period,
    (s, p) => {
      const middle = sma(s.c, p.period);
      const sd = stdev(s.c, p.period);
      return { upper: zip(middle, sd, (m, d) => m + p.mult * d), middle, lower: zip(middle, sd, (m, d) => m - p.mult * d) };
    }
  ),
  def(
    "STDDEV",
    "Standard deviation",
    "StdDev",
    "Volatility",
    "Population std dev of close.",
    V,
    [PERIOD(20, 2)],
    (p) => p.period,
    (s, p) => ({ value: stdev(s.c, p.period) })
  ),
  def(
    "DONCHIAN",
    "Donchian Channels",
    "Donchian",
    "Volatility",
    "Highest high / lowest low over the period.",
    [O("upper", "Upper"), O("middle", "Middle"), O("lower", "Lower")],
    [PERIOD(20)],
    (p) => p.period,
    (s, p) => {
      const upper = highest(s.h, p.period);
      const lower = lowest(s.l, p.period);
      return { upper, middle: zip(upper, lower, (a, b) => (a + b) / 2), lower };
    }
  ),
  // ---- Volume
  // Max / Min over the last N candles of the clause's timeframe, the current candle included (Chartink's
  // Max(N, High)). The value read is the output: "Max(20) of High". TA-Lib MAX / MIN.
  def(
    "MAX_N",
    "Max over N days",
    "Max",
    "Price & candle",
    "Highest value of the last N candles, this candle included.",
    [O("high", "of High"), O("close", "of Close"), O("low", "of Low"), O("open", "of Open"), O("volume", "of Volume")],
    [PERIOD(20, 1, 500)],
    (p) => p.period - 1,
    (s, p) => ({ high: highest(s.h, p.period), close: highest(s.c, p.period), low: highest(s.l, p.period), open: highest(s.o, p.period), volume: highest(s.v, p.period) })
  ),
  def(
    "MIN_N",
    "Min over N days",
    "Min",
    "Price & candle",
    "Lowest value of the last N candles, this candle included.",
    [O("high", "of High"), O("close", "of Close"), O("low", "of Low"), O("open", "of Open"), O("volume", "of Volume")],
    [PERIOD(20, 1, 500)],
    (p) => p.period - 1,
    (s, p) => ({ high: lowest(s.h, p.period), close: lowest(s.c, p.period), low: lowest(s.l, p.period), open: lowest(s.o, p.period), volume: lowest(s.v, p.period) })
  ),
  def(
    "AVG_VOLUME",
    "Average volume",
    "Avg Volume",
    "Volume",
    "SMA of volume.",
    V,
    [PERIOD(20)],
    (p) => p.period,
    (s, p) => ({ value: sma(s.v, p.period) })
  ),
  def(
    "VWAP",
    "VWAP (session)",
    "VWAP",
    "Volume",
    "Session volume-weighted average price. Intraday timeframes only.",
    V,
    [],
    () => 0,
    (s) => ({ value: s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3) }),
    true
  ),
  def(
    "OBV",
    "On-Balance Volume",
    "OBV",
    "Volume",
    "Cumulative volume signed by close direction.",
    V,
    [],
    () => 1,
    (s) => {
      const out = nanSeries(s.c.length);
      let acc = 0;
      out[0] = 0;
      for (let i = 1; i < s.c.length; i++) {
        acc += s.c[i] > s.c[i - 1] ? s.v[i] : s.c[i] < s.c[i - 1] ? -s.v[i] : 0;
        out[i] = acc;
      }
      return { value: out };
    }
  ),
  def(
    "MFI",
    "Money Flow Index",
    "MFI",
    "Volume",
    "Volume-weighted RSI of typical price.",
    V,
    [PERIOD(14, 2)],
    (p) => p.period + 1,
    (s, p) => {
      const n = s.c.length;
      const tp = s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3);
      const pos = nanSeries(n);
      const neg = nanSeries(n);
      for (let i = 1; i < n; i++) {
        const f = tp[i] * s.v[i];
        pos[i] = tp[i] > tp[i - 1] ? f : 0;
        neg[i] = tp[i] < tp[i - 1] ? f : 0;
      }
      const ps = rollingSum(pos, p.period);
      const ns = rollingSum(neg, p.period);
      return { value: zip(ps, ns, (a, b) => b === 0 ? 100 : 100 - 100 / (1 + a / b)) };
    }
  ),
  def(
    "CMF",
    "Chaikin Money Flow",
    "CMF",
    "Volume",
    "Accumulation/distribution over the period, −1 to 1.",
    V,
    [PERIOD(20, 2)],
    (p) => p.period,
    (s, p) => {
      const mfv = s.c.map((c, i) => {
        const r = s.h[i] - s.l[i];
        return r === 0 ? 0 : (c - s.l[i] - (s.h[i] - c)) / r * s.v[i];
      });
      return { value: zip(rollingSum(mfv, p.period), rollingSum(s.v, p.period), (a, b) => b === 0 ? 0 : a / b) };
    }
  ),
  // ---- Pivots & Ichimoku
  def(
    "PIVOT",
    "Pivot points (classic)",
    "Pivot",
    "Pivots & Ichimoku",
    "From the previous candle’s high, low and close.",
    [O("p", "Pivot"), O("r1", "R1"), O("r2", "R2"), O("r3", "R3"), O("s1", "S1"), O("s2", "S2"), O("s3", "S3")],
    [],
    () => 1,
    (s) => {
      const H = lag(s.h, 1);
      const L = lag(s.l, 1);
      const C = lag(s.c, 1);
      const p = H.map((h, i) => (h + L[i] + C[i]) / 3);
      return {
        p,
        r1: p.map((x, i) => 2 * x - L[i]),
        s1: p.map((x, i) => 2 * x - H[i]),
        r2: p.map((x, i) => x + (H[i] - L[i])),
        s2: p.map((x, i) => x - (H[i] - L[i])),
        r3: p.map((x, i) => H[i] + 2 * (x - L[i])),
        s3: p.map((x, i) => L[i] - 2 * (H[i] - x))
      };
    }
  ),
  def(
    "ICHIMOKU",
    "Ichimoku Cloud",
    "Ichimoku",
    "Pivots & Ichimoku",
    "Conversion, base and leading spans (spans plotted 26 ahead).",
    [
      O("conversion", "Conversion line"),
      O("base", "Base line"),
      O("spanA", "Leading span A"),
      O("spanB", "Leading span B"),
      O("cloudTop", "Cloud top"),
      O("cloudBottom", "Cloud bottom")
    ],
    [P("conversion", "Conversion", 9, 1, 100), P("base", "Base", 26, 1, 200), P("spanB", "Span B", 52, 1, 300)],
    (p) => p.spanB + p.base,
    (s, p) => {
      const mid = (n) => zip(highest(s.h, n), lowest(s.l, n), (a, b) => (a + b) / 2);
      const conversion = mid(p.conversion);
      const base = mid(p.base);
      const spanA = lag(zip(conversion, base, (a, b) => (a + b) / 2), p.base);
      const spanB = lag(mid(p.spanB), p.base);
      const cloudTop = zip(spanA, spanB, (a, b) => Math.max(a, b));
      const cloudBottom = zip(spanA, spanB, (a, b) => Math.min(a, b));
      return { conversion, base, spanA, spanB, cloudTop, cloudBottom };
    }
  )
];
const BY_ID = new Map(INDICATORS.map((d) => [d.id, d]));
const getIndicator = (id) => id ? BY_ID.get(id) : void 0;
const catalogMeta = () => INDICATORS.map(({ id, name, short, category, description, outputs, params, intradayOnly }) => ({ id, name, short, category, description, outputs, params, intradayOnly }));
const defaultParams = (id) => {
  const d = getIndicator(id);
  return d ? Object.fromEntries(d.params.map((p) => [p.key, p.default])) : {};
};
const FUNCTIONS = {
  HIGHEST: { label: "Highest", help: "HIGHEST(High, 20) - highest value of the last 20 candles", args: "window" },
  LOWEST: { label: "Lowest", help: "LOWEST(Low, 20) - lowest value of the last 20 candles", args: "window" },
  SUM: { label: "Sum", help: "SUM(Volume, 5) - total of the last 5 candles", args: "window" },
  COUNT: { label: "Count of true", help: "COUNT(Close > Open, 5) - in how many of the last 5 candles the comparison was true", args: "count" },
  MIN: { label: "Min", help: "MIN(Open, Close) - the smaller of two values", args: "pair" },
  MAX: { label: "Max", help: "MAX(Open, Close) - the larger of two values", args: "pair" },
  ROUND: { label: "Round", help: "ROUND(RSI(14)) or ROUND(Close, 1) - rounded to 0 or the given decimals", args: "round" },
  FLOOR: { label: "Floor", help: "FLOOR(Close) - rounded down to a whole number", args: "one" },
  ABS: { label: "Absolute", help: "ABS(Close - Open) - the value without its sign", args: "one" },
  PCTCHANGE: { label: "Percent change", help: "PCTCHANGE(Close, 5) - % change against 5 candles ago", args: "back" },
  AGO: { label: "Candles ago", help: "AGO(Close, 1) - the value 1 candle ago, so Close > AGO(Close, 1) means the close rose", args: "back" }
};
const FUNCTION_MAX_WINDOW = 500;
const NAME_TO_ID = /* @__PURE__ */ new Map();
for (const d of INDICATORS) {
  NAME_TO_ID.set(d.id.toLowerCase().replace(/[^a-z0-9]/g, ""), d.id);
  NAME_TO_ID.set(d.short.toLowerCase().replace(/[^a-z0-9]/g, ""), d.id);
}
const FORMULA_MAX_LENGTH = 200;
function tokenize(src) {
  const out = [];
  let i = 0;
  while (i < src.length) {
    const ch = src[i];
    if (/\s/.test(ch)) {
      i++;
      continue;
    }
    if (/[0-9]/.test(ch) || ch === "." && /[0-9]/.test(src[i + 1] ?? "")) {
      const m = /^[0-9]*\.?[0-9]+(e[+-]?[0-9]+)?/i.exec(src.slice(i));
      if (!m) return { ok: false, error: "Invalid number", at: i };
      out.push({ k: "num", v: m[0], at: i });
      i += m[0].length;
      continue;
    }
    if (/[A-Za-z_%]/.test(ch)) {
      const m = /^[A-Za-z_%][A-Za-z0-9_%]*/.exec(src.slice(i));
      out.push({ k: "name", v: m[0], at: i });
      i += m[0].length;
      continue;
    }
    if ("+-*/".includes(ch)) {
      out.push({ k: "op", v: ch, at: i });
      i++;
      continue;
    }
    if ("<>=!".includes(ch)) {
      const two = src.slice(i, i + 2);
      const v = [">=", "<=", "!=", "=="].includes(two) ? two : ch;
      if (v === "!") return { ok: false, error: 'Use != for "not equal"', at: i };
      out.push({ k: "cmp", v: v === "==" ? "=" : v, at: i });
      i += v.length;
      continue;
    }
    if (ch === "(") {
      out.push({ k: "lp", v: ch, at: i });
      i++;
      continue;
    }
    if (ch === ")") {
      out.push({ k: "rp", v: ch, at: i });
      i++;
      continue;
    }
    if (ch === ",") {
      out.push({ k: "comma", v: ch, at: i });
      i++;
      continue;
    }
    if (ch === ".") {
      out.push({ k: "dot", v: ch, at: i });
      i++;
      continue;
    }
    return { ok: false, error: `Unexpected character "${ch}"`, at: i };
  }
  return out;
}
const cache = /* @__PURE__ */ new Map();
function parseFormula(src) {
  const hit = cache.get(src);
  if (hit) return hit;
  const res = parseUncached(src);
  if (cache.size > 500) cache.clear();
  cache.set(src, res);
  return res;
}
function parseUncached(src) {
  if (!src.trim()) return { ok: false, error: "Type a formula, e.g. (Close - EMA(20)) / ATR(14)", at: 0 };
  if (src.length > FORMULA_MAX_LENGTH) return { ok: false, error: `Formula is longer than ${FORMULA_MAX_LENGTH} characters`, at: FORMULA_MAX_LENGTH };
  const toks = tokenize(src);
  if (!Array.isArray(toks)) return toks;
  let p = 0;
  let depth = 0;
  const refs = [];
  const peek = () => toks[p];
  const fail = (error, at = peek()?.at ?? src.length) => ({ ok: false, error, at });
  const expr = () => {
    let a = term();
    if ("ok" in a) return a;
    while (peek()?.k === "op" && (peek().v === "+" || peek().v === "-")) {
      const o = toks[p++].v;
      const b = term();
      if ("ok" in b) return b;
      a = { t: "bin", o, a, b };
    }
    return a;
  };
  const term = () => {
    let a = unary();
    if ("ok" in a) return a;
    while (peek()?.k === "op" && (peek().v === "*" || peek().v === "/")) {
      const o = toks[p++].v;
      const b = unary();
      if ("ok" in b) return b;
      a = { t: "bin", o, a, b };
    }
    return a;
  };
  const unary = () => {
    if (peek()?.k === "op" && peek().v === "-") {
      p++;
      const a = unary();
      return "ok" in a ? a : { t: "neg", a };
    }
    if (peek()?.k === "op" && peek().v === "+") {
      p++;
      return unary();
    }
    return primary();
  };
  const primary = () => {
    const tk = peek();
    if (!tk) return fail("Formula ends too early");
    if (tk.k === "num") {
      p++;
      return { t: "num", v: Number(tk.v) };
    }
    if (tk.k === "lp") {
      p++;
      const e = expr();
      if ("ok" in e) return e;
      if (peek()?.k !== "rp") return fail('Missing closing bracket ")"');
      p++;
      return e;
    }
    if (tk.k === "name" && tk.v.toUpperCase() in FUNCTIONS && toks[p + 1]?.k === "lp") {
      const f = tk.v.toUpperCase();
      const kind = FUNCTIONS[f].args;
      p += 2;
      if (++depth > 6) return fail("Too many functions inside each other (at most 6)", tk.at);
      const args = [];
      while (peek() && peek().k !== "rp") {
        let a = expr();
        if ("ok" in a) return a;
        if (peek()?.k === "cmp") {
          if (kind !== "count" || args.length > 0) return fail("A comparison (>, <, =, ...) is allowed only as the first value of COUNT", peek().at);
          const o = toks[p++].v;
          const b = expr();
          if ("ok" in b) return b;
          a = { t: "cmp", o, a, b };
        }
        args.push(a);
        if (peek()?.k === "comma") p++;
        else if (peek()?.k !== "rp") return fail('Expected "," or ")"');
      }
      if (peek()?.k !== "rp") return fail('Missing closing bracket ")"');
      p++;
      depth--;
      const want = kind === "one" ? [1, 1] : kind === "round" ? [1, 2] : [2, 2];
      if (args.length < want[0] || args.length > want[1])
        return fail(`${f} needs ${want[0] === want[1] ? want[0] : want[0] + " or " + want[1]} value${want[1] > 1 ? "s" : ""}: ${FUNCTIONS[f].help}`, tk.at);
      if (kind === "count" && args[0].t !== "cmp") return fail("COUNT needs a comparison first, e.g. COUNT(Close > Open, 5)", tk.at);
      let n = 0;
      if (kind === "window" || kind === "count" || kind === "back" || kind === "round" && args.length === 2) {
        const last = args[args.length - 1];
        const max = kind === "round" ? 6 : FUNCTION_MAX_WINDOW;
        const min = kind === "round" ? 0 : 1;
        if (last.t !== "num" || !Number.isInteger(last.v) || last.v < min || last.v > max)
          return fail(`The last value of ${f} must be a whole number from ${min} to ${max}`, tk.at);
        n = last.v;
        args.pop();
      }
      return { t: "fn", f, args, n };
    }
    if (tk.k === "name") {
      p++;
      const id = NAME_TO_ID.get(tk.v.toLowerCase().replace(/[^a-z0-9]/g, ""));
      const d = getIndicator(id);
      if (!d) return fail(`Unknown field or indicator "${tk.v}"`, tk.at);
      const args = [];
      if (peek()?.k === "lp") {
        p++;
        while (peek() && peek().k !== "rp") {
          let sign = 1;
          if (peek().k === "op" && peek().v === "-") {
            sign = -1;
            p++;
          }
          if (peek()?.k !== "num") return fail(`${d.short} takes numbers as parameters`);
          args.push(sign * Number(toks[p++].v));
          if (peek()?.k === "comma") p++;
          else if (peek()?.k !== "rp") return fail('Expected "," or ")"');
        }
        if (peek()?.k !== "rp") return fail('Missing closing bracket ")"');
        p++;
        if (args.length > d.params.length) return fail(`${d.short} takes ${d.params.length} parameter${d.params.length === 1 ? "" : "s"}`, tk.at);
      }
      let output = d.outputs[0].key;
      if (peek()?.k === "dot") {
        p++;
        const out = peek();
        if (out?.k !== "name") return fail(`Expected an output name after "." (${d.outputs.map((o) => o.key === "signal" ? "average" : o.key).join(", ")})`);
        const want = out.v.toLowerCase() === "average" ? "signal" : out.v.toLowerCase();
        const match = d.outputs.find((o) => o.key.toLowerCase() === want || o.label.toLowerCase().replace(/[^a-z0-9%]/g, "") === want);
        if (!match) return fail(`${d.short} has no output "${out.v}". Use one of: ${d.outputs.map((o) => o.key === "signal" ? "average" : o.key).join(", ")}`, out.at);
        output = match.key;
        p++;
      }
      const params = { ...defaultParams(d.id) };
      d.params.forEach((pd, i) => {
        if (args[i] !== void 0) params[pd.key] = args[i];
      });
      const op = { kind: "indicator", id: d.id, output, params };
      refs.push(op);
      const pText = d.params.length ? `(${d.params.map((pd) => params[pd.key]).join(",")})` : "";
      return { t: "ref", op, text: `${d.short.replace(/\s+/g, "")}${pText}${d.outputs.length > 1 && !(d.sourceOutputs && output === d.outputs[0].key) ? `.${output === "signal" ? "average" : output}` : ""}` };
    }
    return fail(`Unexpected "${tk.v}"`);
  };
  const ast = expr();
  if ("ok" in ast) return ast;
  if (p < toks.length) return fail(`Unexpected "${toks[p].v}"`);
  if (ast.t === "cmp") return fail("A comparison is allowed only inside COUNT", 0);
  if (!refs.length) return fail("Use at least one price field or indicator", 0);
  return { ok: true, ast, refs, text: formulaText(ast), window: windowOf(ast) };
}
function windowOf(n) {
  switch (n.t) {
    case "num":
    case "ref":
      return 0;
    case "neg":
      return windowOf(n.a);
    case "bin":
    case "cmp":
      return Math.max(windowOf(n.a), windowOf(n.b));
    case "fn": {
      const inner = Math.max(0, ...n.args.map(windowOf));
      const kind = FUNCTIONS[n.f].args;
      return inner + (kind === "window" || kind === "count" ? n.n - 1 : kind === "back" ? n.n : 0);
    }
  }
}
const PREC = { "+": 1, "-": 1, "*": 2, "/": 2 };
function formulaText(n, parent = 0, right = false) {
  switch (n.t) {
    case "num":
      return String(n.v);
    case "ref":
      return n.text;
    case "neg":
      return `-${formulaText(n.a, 3)}`;
    case "bin": {
      const p = PREC[n.o];
      const s = `${formulaText(n.a, p)} ${n.o} ${formulaText(n.b, p, true)}`;
      return p < parent || right && p === parent ? `(${s})` : s;
    }
    case "cmp":
      return `${formulaText(n.a)} ${n.o} ${formulaText(n.b)}`;
    case "fn": {
      const kind = FUNCTIONS[n.f].args;
      const extra = kind === "window" || kind === "count" || kind === "back" || kind === "round" && n.n > 0 ? [String(n.n)] : [];
      return `${n.f}(${[...n.args.map((a) => formulaText(a)), ...extra].join(", ")})`;
    }
  }
}
const EPS$1 = 1e-4;
function evalFormula(n, get, back = 0) {
  switch (n.t) {
    case "num":
      return n.v;
    case "ref":
      return get(n.op, back);
    case "neg": {
      const a = evalFormula(n.a, get, back);
      return a === null ? null : -a;
    }
    case "cmp": {
      const a = evalFormula(n.a, get, back);
      const b = evalFormula(n.b, get, back);
      if (a === null || b === null) return null;
      const tol = EPS$1 * Math.max(1, Math.abs(b));
      const r = n.o === ">" ? a > b : n.o === "<" ? a < b : n.o === ">=" ? a >= b : n.o === "<=" ? a <= b : n.o === "=" ? Math.abs(a - b) <= tol : Math.abs(a - b) > tol;
      return r ? 1 : 0;
    }
    case "fn": {
      const kind = FUNCTIONS[n.f].args;
      if (kind === "window" || kind === "count") {
        let acc = n.f === "HIGHEST" ? -Infinity : n.f === "LOWEST" ? Infinity : 0;
        for (let k = 0; k < n.n; k++) {
          const v = evalFormula(n.args[0], get, back + k);
          if (v === null) return null;
          acc = n.f === "HIGHEST" ? Math.max(acc, v) : n.f === "LOWEST" ? Math.min(acc, v) : acc + v;
        }
        return acc;
      }
      if (kind === "back") {
        const now = evalFormula(n.args[0], get, back);
        const then = evalFormula(n.args[0], get, back + n.n);
        if (n.f === "AGO") return then;
        if (now === null || then === null || then === 0) return null;
        return (now - then) / Math.abs(then) * 100;
      }
      const a = evalFormula(n.args[0], get, back);
      if (a === null) return null;
      if (kind === "pair") {
        const b = evalFormula(n.args[1], get, back);
        if (b === null) return null;
        return n.f === "MIN" ? Math.min(a, b) : Math.max(a, b);
      }
      if (n.f === "ABS") return Math.abs(a);
      if (n.f === "FLOOR") return Math.floor(a + 1e-9);
      const m = 10 ** n.n;
      return Math.round(a * m + (a >= 0 ? 1e-9 : -1e-9)) / m;
    }
    case "bin": {
      const a = evalFormula(n.a, get, back);
      const b = evalFormula(n.b, get, back);
      if (a === null || b === null) return null;
      if (n.o === "+") return a + b;
      if (n.o === "-") return a - b;
      if (n.o === "*") return a * b;
      if (b === 0) return null;
      const r = a / b;
      return Number.isFinite(r) ? r : null;
    }
  }
}
const DAY_MS = 864e5;
const isoToTs = (iso) => {
  const [y, m, d] = iso.split("-").map(Number);
  return Date.UTC(y, m - 1, d);
};
const tsToIso = (ts) => new Date(ts).toISOString().slice(0, 10);
function nextTradingDay(cal, ts) {
  let t = ts + DAY_MS;
  for (let guard = 0; guard < 30 && !cal.isTradingDay(t); guard++) t += DAY_MS;
  return t;
}
function tfMinutes(tf) {
  const m = /^([1-9][0-9]{0,3})(m|h)$/.exec(tf ?? "");
  if (!m) return 0;
  const n = Number(m[1]) * (m[2] === "h" ? 60 : 1);
  return n <= 375 ? n : 0;
}
function tfLength(tf) {
  if (tf === "1D") return 1440;
  if (tf === "1W") return 10080;
  if (tf === "1M") return 43200;
  return tfMinutes(tf) || -1;
}
const isTimeframe = (tf) => tfLength(tf) > 0;
const tfRank = (tf) => tfLength(tf);
const isIntraday = (tf) => tfMinutes(tf) > 0;
const KNOWN_LABEL = {
  "1m": "1 minute",
  "3m": "3 minutes",
  "5m": "5 minutes",
  "15m": "15 minutes",
  "30m": "30 minutes",
  "1h": "1 hour",
  "2h": "2 hours",
  "4h": "4 hours",
  "1D": "Daily",
  "1W": "Weekly",
  "1M": "Monthly"
};
function tfLabel(tf) {
  if (tf in KNOWN_LABEL) return KNOWN_LABEL[tf];
  const m = /^([0-9]+)(m|h)$/.exec(tf ?? "");
  if (!m) return tf;
  const n = Number(m[1]);
  return n + (m[2] === "h" ? n === 1 ? " hour" : " hours" : n === 1 ? " minute" : " minutes");
}
const TIMEFRAME_LABEL = new Proxy(KNOWN_LABEL, {
  get: (t, k) => typeof k === "string" ? t[k] ?? tfLabel(k) : void 0
});
function periodKey(ts, tf) {
  const d = new Date(ts);
  if (tf === "1M") return `${d.getUTCFullYear()}-${d.getUTCMonth()}`;
  if (tf === "1W") {
    const dow = (d.getUTCDay() + 6) % 7;
    return tsToIso(ts - dow * DAY_MS);
  }
  return tsToIso(ts);
}
const TF_MINUTES = new Proxy({}, {
  get: (_t, k) => typeof k === "string" ? tfMinutes(k) : void 0
});
const SESSION_OPEN_MIN = 9 * 60 + 15;
const SESSION_CLOSE_MIN = 15 * 60 + 30;
const minuteOfDay = (ts) => Math.floor(ts % DAY_MS / 6e4);
const dayOf = (ts) => ts - ts % DAY_MS;
function resampleIntraday(base, tf, baseMin, cal) {
  const tfMin = TF_MINUTES[tf];
  const keyOf = (ts) => {
    if (tfMin > 0) return `${dayOf(ts)}|${Math.floor((minuteOfDay(ts) - SESSION_OPEN_MIN) / tfMin)}`;
    return periodKey(dayOf(ts), tf);
  };
  const candles = [];
  const endIdx = [];
  let key = "";
  base.forEach((b, i) => {
    const k2 = keyOf(b.t);
    if (k2 !== key) {
      candles.push({ ...b });
      endIdx.push(i);
      key = k2;
    } else {
      const c = candles[candles.length - 1];
      c.h = Math.max(c.h, b.h);
      c.l = Math.min(c.l, b.l);
      c.c = b.c;
      c.v += b.v;
      endIdx[endIdx.length - 1] = i;
    }
  });
  const reachesEnd = (i) => {
    const t = base[i].t;
    const end = Math.min(minuteOfDay(t) + baseMin, SESSION_CLOSE_MIN);
    if (tfMin > 0) {
      const slot = Math.floor((minuteOfDay(t) - SESSION_OPEN_MIN) / tfMin);
      return end >= Math.min(SESSION_OPEN_MIN + (slot + 1) * tfMin, SESSION_CLOSE_MIN);
    }
    if (end < SESSION_CLOSE_MIN) return false;
    if (tf === "1D") return true;
    return periodKey(nextTradingDay(cal, dayOf(t)), tf) !== periodKey(dayOf(t), tf);
  };
  const completedAt = new Array(base.length).fill(-1);
  let k = -1;
  for (let i = 0; i < base.length; i++) {
    while (k + 1 < endIdx.length && (endIdx[k + 1] < i || endIdx[k + 1] === i && reachesEnd(i))) k++;
    completedAt[i] = k;
  }
  return { candles, completedAt };
}
function resample(base, tf, cal, baseTf = "1D") {
  if (TF_MINUTES[baseTf] > 0) return resampleIntraday(base, tf, TF_MINUTES[baseTf], cal);
  const candles = [];
  const endIdx = [];
  let key = "";
  base.forEach((b, i) => {
    const k2 = periodKey(b.t, tf);
    if (k2 !== key) {
      candles.push({ ...b });
      endIdx.push(i);
      key = k2;
    } else {
      const c = candles[candles.length - 1];
      c.h = Math.max(c.h, b.h);
      c.l = Math.min(c.l, b.l);
      c.c = b.c;
      c.v += b.v;
      endIdx[endIdx.length - 1] = i;
    }
  });
  const complete = endIdx.map((e, k2) => k2 < endIdx.length - 1 || periodKey(nextTradingDay(cal, base[e].t), tf) !== periodKey(base[e].t, tf));
  const completedAt = new Array(base.length).fill(-1);
  let k = -1;
  for (let i = 0; i < base.length; i++) {
    while (k + 1 < endIdx.length && endIdx[k + 1] <= i && complete[k + 1]) k++;
    completedAt[i] = k;
  }
  return { candles, completedAt };
}
function candleEnd(t, tf) {
  const day = t - t % DAY_MS;
  const w = tfMinutes(tf);
  if (w > 0) return day + Math.min(Math.floor(t % DAY_MS / 6e4) + w, SESSION_CLOSE_MIN) * 6e4;
  return day + SESSION_CLOSE_MIN * 6e4;
}
function alignClosed(base, baseTf, other, otherTf) {
  const out = new Array(base.length).fill(-1);
  let k = -1;
  for (let i = 0; i < base.length; i++) {
    const end = candleEnd(base[i].t, baseTf);
    while (k + 1 < other.length && candleEnd(other[k + 1].t, otherTf) <= end) k++;
    out[i] = k;
  }
  return out;
}
const makeId = () => {
  try {
    if (typeof crypto !== "undefined" && "randomUUID" in crypto) return crypto.randomUUID().slice(0, 12);
  } catch {
  }
  return Math.random().toString(36).slice(2, 14);
};
const indicatorOperand = (id, output) => {
  const d = getIndicator(id);
  return { kind: "indicator", id, output: output ?? d?.outputs[0]?.key, params: defaultParams(id) };
};
const valueOperand = (value) => ({ kind: "value", value });
const newCondition = (tf, partial = {}) => ({
  type: "condition",
  id: makeId(),
  left: indicatorOperand("RSI"),
  cmp: "gte",
  right: valueOperand(50),
  tf,
  candle: "completed",
  offset: 0,
  enabled: true,
  ...partial
});
const newGroup = (op = "AND", items = []) => ({ type: "group", id: makeId(), op, items, enabled: true });
const joinsOf = (g) => g.items.map((_, i) => i === 0 ? g.op : g.joins?.[i] ?? g.op);
function segmentsOf(g) {
  const joins = joinsOf(g);
  const segs = [];
  g.items.forEach((it, i) => {
    if (!it.enabled) return;
    if (!segs.length || joins[i] === "OR") segs.push([]);
    segs[segs.length - 1].push(it);
  });
  return segs;
}
const anyN = (g) => g.op === "OR" && Number.isInteger(g.atLeast) && g.atLeast > 1 ? g.atLeast : 0;
const countConditions = (g) => g.items.reduce((acc, it) => acc + (it.type === "group" ? countConditions(it) : 1), 0);
const countEnabled = (g) => g.enabled ? g.items.reduce((acc, it) => acc + (it.type === "group" ? countEnabled(it) : it.enabled ? 1 : 0), 0) : 0;
const groupDepth = (g) => 1 + Math.max(0, ...g.items.filter((x) => x.type === "group").map(groupDepth));
const fmtNum = (v) => {
  if (v === void 0 || Number.isNaN(v)) return "?";
  return Number.isInteger(v) ? String(v) : String(Number(v.toFixed(4)));
};
function operandLabel(op) {
  if (!op) return "?";
  if (op.kind === "value") return fmtNum(op.value);
  if (op.kind === "formula") {
    const f = parseFormula(op.formula ?? "");
    return f.ok ? `[${f.text}]` : `[${op.formula ?? ""}]`;
  }
  const d = getIndicator(op.id);
  if (!d) return "?";
  const params = d.params.map((p) => fmtNum(op.params?.[p.key] ?? p.default));
  let s = d.short + (params.length ? `(${params.join(",")})` : "");
  if (d.outputs.length > 1 && !(d.sourceOutputs && (op.output ?? d.outputs[0].key) === d.outputs[0].key)) s += ` ${d.outputs.find((o) => o.key === op.output)?.label ?? ""}`.trimEnd();
  return s;
}
function sideTf(c, op) {
  return op?.tf ?? c.tf;
}
function refSuffix(c, baseTf) {
  const parts = [];
  if (c.tf !== baseTf) parts.push(c.tf);
  if (c.offset > 0) parts.push(`${c.offset} bar${c.offset > 1 ? "s" : ""} ago`);
  if (c.candle === "current") parts.push("live");
  return parts.length ? ` [${parts.join(", ")}]` : "";
}
function sideSuffix(c, op) {
  if (!op) return "";
  const parts = [];
  if (op.tf && op.tf !== c.tf) parts.push(op.tf);
  if (op.offset && op.offset > 0) {
    const unit = unitWord(sideTf(c, op));
    parts.push(`${op.offset} ${unit}${op.offset > 1 ? "s" : ""} ago`);
  }
  return parts.length ? ` [${parts.join(", ")}]` : "";
}
function unitWord(tf) {
  return tf === "1W" ? "week" : tf === "1M" ? "month" : tf === "1D" ? "day" : "bar";
}
const multOf = (op) => op?.multiplier !== void 0 && Number.isFinite(op.multiplier) ? op.multiplier : 1;
const multText = (op) => multOf(op) === 1 ? "" : ` × ${fmtNum(multOf(op))}`;
function conditionText(c, baseTf) {
  const m = comparatorMeta(c.cmp);
  const left = operandLabel(c.left) + sideSuffix(c, c.left) + refSuffix(c, baseTf) + multText(c.left);
  const right = (op) => operandLabel(op) + sideSuffix(c, op) + multText(op);
  if (m.needsN) return `${left} ${m.symbol} ${c.n ?? 3} bars`;
  if (m.needsRight2) return `${left} between ${right(c.right)} and ${right(c.right2)}`;
  return `${left} ${m.symbol} ${right(c.right)}`;
}
function expressionText(g, baseTf, top = true) {
  const segs = segmentsOf(g);
  if (!segs.length) return "";
  const text = (it) => it.type === "group" ? expressionText(it, baseTf, false) : conditionText(it, baseTf);
  const need = anyN(g);
  if (need) {
    const items = g.items.filter((it) => it.enabled).map(text).filter(Boolean);
    return `at least ${need} of (${items.join("; ")})`;
  }
  const parts = segs.map((seg) => {
    const body2 = seg.map(text).filter(Boolean).join(" AND ");
    return seg.length > 1 && segs.length > 1 ? `(${body2})` : body2;
  });
  const body = parts.join(" OR ");
  const count = segs.reduce((a, x) => a + x.length, 0);
  return !top && count > 1 ? `(${body})` : body;
}
class SymbolContext {
  constructor(symbol, candles, baseTf, calendar, extra = /* @__PURE__ */ new Map()) {
    this.symbol = symbol;
    this.candles = candles;
    this.baseTf = baseTf;
    this.calendar = calendar;
    this.extra = extra;
    this.tfData = /* @__PURE__ */ new Map();
    this.cache = /* @__PURE__ */ new Map();
    this.n = candles.length;
    this.tfData.set(baseTf, { ohlcv: toOHLCV(candles), map: (i) => i });
  }
  tf(tf) {
    const hit = this.tfData.get(tf);
    if (hit) return hit;
    const stored = this.extra.get(tf);
    if (stored && tf !== this.baseTf) {
      const at = alignClosed(this.candles, this.baseTf, stored, tf);
      const d2 = { ohlcv: toOHLCV(stored), map: (i) => at[i] ?? -1 };
      this.tfData.set(tf, d2);
      return d2;
    }
    const src = this.buildSource(tf);
    if (src) {
      const [srcTf, list] = src;
      const at = alignClosed(this.candles, this.baseTf, list, srcTf);
      const r22 = resample(list, tf, this.calendar, srcTf);
      const d2 = { ohlcv: toOHLCV(r22.candles), map: (i) => at[i] >= 0 ? r22.completedAt[at[i]] ?? -1 : -1 };
      this.tfData.set(tf, d2);
      return d2;
    }
    const r = resample(this.candles, tf, this.calendar, this.baseTf);
    const d = { ohlcv: toOHLCV(r.candles), map: (i) => r.completedAt[i] ?? -1 };
    this.tfData.set(tf, d);
    return d;
  }
  /** The longest stored series longer than the base that {@code tf} can be built from, if any. */
  buildSource(tf) {
    let best = null;
    const want = tfMinutes(tf);
    for (const [xtf, list] of this.extra) {
      if (xtf === this.baseTf || tfLength(xtf) <= tfLength(this.baseTf) || tfLength(xtf) >= tfLength(tf)) continue;
      const xm = tfMinutes(xtf);
      const ok = want > 0 ? xm > 0 && want % xm === 0 : tf === "1D" ? xm > 0 : xm > 0 || xtf === "1D";
      if (ok && (!best || tfLength(xtf) > tfLength(best[0]))) best = [xtf, list];
    }
    return best;
  }
  series(op, tf) {
    const d = getIndicator(op.id);
    if (!d) return null;
    const params = { ...defaultParams(d.id), ...op.params ?? {} };
    const key = `${tf}|${d.id}|${d.params.map((p) => params[p.key]).join(",")}`;
    let outs = this.cache.get(key);
    if (!outs) {
      outs = d.compute(this.tf(tf).ohlcv, params);
      this.cache.set(key, outs);
    }
    return outs[op.output ?? d.outputs[0].key] ?? null;
  }
  /** Value of an operand at base bar i, `offset` bars back on timeframe tf. Null when unavailable. */
  valueAt(op, tf, offset, i) {
    if (!op) return null;
    if (op.kind === "value") return op.value === void 0 || Number.isNaN(op.value) ? null : op.value;
    if (i < 0 || i >= this.n) return null;
    if (op.kind === "formula") {
      const f = parseFormula(op.formula ?? "");
      if (!f.ok) return null;
      const v2 = evalFormula(f.ast, (ref, back) => this.valueAt(ref, tf, offset + back, i));
      return v2 !== null && Number.isFinite(v2) ? v2 : null;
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
function compare(cmp, a, b) {
  switch (cmp) {
    case "gt":
      return a > b;
    case "lt":
      return a < b;
    case "gte":
      return a >= b;
    case "lte":
      return a <= b;
    case "eq":
      return Math.abs(a - b) <= EPS * Math.max(1, Math.abs(b));
    case "neq":
      return Math.abs(a - b) > EPS * Math.max(1, Math.abs(b));
    default:
      return false;
  }
}
function evaluateCondition(c, ctx, i) {
  const values = {};
  const L = operandLabel(c.left) + (sideTf(c, c.left) !== ctx.baseTf ? ` [${sideTf(c, c.left)}]` : "") + multText(c.left);
  const v = (op, off) => {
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
      if (cur === null || prev === null) {
        ok = false;
        break;
      }
      ok = c.cmp === "increasing" ? cur > prev : cur < prev;
    }
    return { result: ok, values };
  }
  const b0 = v(c.right, 0);
  if (c.right.kind === "indicator") values[operandLabel(c.right) + multText(c.right)] = b0;
  if (a0 === null || b0 === null) return { result: false, values };
  if (c.cmp === "between") {
    const b2 = v(c.right2, 0);
    if (b2 === null) return { result: false, values };
    return { result: a0 >= Math.min(b0, b2) && a0 <= Math.max(b0, b2), values };
  }
  if (c.cmp === "crosses_above" || c.cmp === "crosses_below") {
    const a1 = v(c.left, 1);
    const b1 = v(c.right, 1);
    if (a1 === null || b1 === null) return { result: false, values };
    const result = c.cmp === "crosses_above" ? a0 > b0 && a1 <= b1 : a0 < b0 && a1 >= b1;
    return { result, values };
  }
  return { result: compare(c.cmp, a0, b0), values };
}
function evaluateGroup(g, ctx, i) {
  const values = {};
  const need = anyN(g);
  if (need) {
    let met = 0;
    for (const it of g.items) {
      if (!it.enabled) continue;
      const r = it.type === "group" ? evaluateGroup(it, ctx, i) : evaluateCondition(it, ctx, i);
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
      const r = it.type === "group" ? evaluateGroup(it, ctx, i) : evaluateCondition(it, ctx, i);
      Object.assign(values, r.values);
      all = all && r.result;
    }
    result = result || all;
  }
  return { result, values };
}
function treeLookback(g) {
  const scale = (tf) => tf === "1W" ? 5 : tf === "1M" ? 21 : 1;
  let max = 0;
  const visit = (n) => {
    if (n.type === "group") {
      n.items.forEach(visit);
      return;
    }
    const ops = [];
    let win = 0;
    for (const op of [n.left, n.right, n.right2]) {
      if (op?.kind === "indicator") ops.push(op);
      if (op?.kind === "formula") {
        const f = parseFormula(op.formula ?? "");
        if (f.ok) {
          ops.push(...f.refs);
          win = Math.max(win, f.window);
        }
      }
    }
    for (const op of ops) {
      const d = getIndicator(op.id);
      if (d) max = Math.max(max, (d.lookback({ ...defaultParams(d.id), ...op.params ?? {} }) + win + n.offset + (n.n ?? 1) + 1) * scale(n.tf));
    }
  };
  visit(g);
  return max;
}
function sameOperand(a, b) {
  if (a?.kind === "formula" && b?.kind === "formula") {
    const fa = parseFormula(a.formula ?? "");
    const fb = parseFormula(b.formula ?? "");
    return fa.ok && fb.ok && fa.text === fb.text;
  }
  if (!a || !b || a.kind !== "indicator" || b.kind !== "indicator" || a.id !== b.id) return false;
  const d = getIndicator(a.id);
  if (!d) return false;
  const out = (o) => o.output ?? d.outputs[0]?.key;
  if (out(a) !== out(b)) return false;
  const pa = { ...defaultParams(d.id), ...a.params ?? {} };
  const pb = { ...defaultParams(d.id), ...b.params ?? {} };
  return d.params.every((p) => pa[p.key] === pb[p.key]);
}
function computeMetrics(trades, equity, initialCapital, fromTs, toTs) {
  const wins = trades.filter((t) => t.netPnl > 0);
  const losses = trades.filter((t) => t.netPnl <= 0);
  const grossProfit = wins.reduce((a, t) => a + t.netPnl, 0);
  const grossLoss = losses.reduce((a, t) => a + t.netPnl, 0);
  const netPnl = grossProfit + grossLoss;
  const finalCapital = equity.length ? equity[equity.length - 1].equity : initialCapital;
  const n = trades.length;
  const winRate = n ? wins.length / n : 0;
  const avgWin = wins.length ? grossProfit / wins.length : 0;
  const avgLoss = losses.length ? grossLoss / losses.length : 0;
  let longestWin = 0;
  let longestLoss = 0;
  let cw = 0;
  let cl = 0;
  for (const t of [...trades].sort((a, b) => a.exitTs - b.exitTs || a.id.localeCompare(b.id))) {
    if (t.netPnl > 0) {
      cw++;
      cl = 0;
    } else {
      cl++;
      cw = 0;
    }
    longestWin = Math.max(longestWin, cw);
    longestLoss = Math.max(longestLoss, cl);
  }
  let peak = initialCapital;
  let maxDd = 0;
  let maxDdPct = 0;
  for (const p of equity) {
    peak = Math.max(peak, p.equity);
    const dd = peak - p.equity;
    if (dd > maxDd) maxDd = dd;
    if (peak > 0) maxDdPct = Math.max(maxDdPct, dd / peak * 100);
  }
  const days = (toTs - fromTs) / DAY_MS;
  const cagrPct = days >= 360 && initialCapital > 0 && finalCapital > 0 ? (Math.pow(finalCapital / initialCapital, 365 / days) - 1) * 100 : null;
  return {
    initialCapital,
    finalCapital,
    grossProfit,
    grossLoss,
    netPnl,
    totalReturnPct: initialCapital ? (finalCapital - initialCapital) / initialCapital * 100 : 0,
    cagrPct,
    trades: n,
    wins: wins.length,
    losses: losses.length,
    winRatePct: winRate * 100,
    avgWin,
    avgLoss,
    profitFactor: grossLoss < 0 ? grossProfit / Math.abs(grossLoss) : null,
    riskReward: avgLoss < 0 ? avgWin / Math.abs(avgLoss) : null,
    expectancy: winRate * avgWin - (1 - winRate) * Math.abs(avgLoss),
    maxDrawdown: maxDd,
    maxDrawdownPct: maxDdPct,
    longestWinStreak: longestWin,
    longestLossStreak: longestLoss,
    avgHoldingBars: n ? trades.reduce((a, t) => a + t.holdingBars, 0) / n : 0,
    avgHoldingDays: n ? trades.reduce((a, t) => a + t.holdingDays, 0) / n : 0,
    exposurePct: equity.length ? equity.filter((p) => p.openPositions > 0).length / equity.length * 100 : 0,
    totalCharges: trades.reduce((a, t) => a + t.charges, 0),
    totalSlippage: trades.reduce((a, t) => a + t.slippageCost, 0)
  };
}
function strategyCandles(daily, timeframe, calendar) {
  if (timeframe !== "1W") return daily;
  const r = resample(daily, "1W", calendar);
  const weekly = [];
  let lastEnd = -1;
  r.completedAt.forEach((k, i) => {
    if (k > lastEnd) {
      weekly.push({ ...r.candles[k], t: daily[i].t });
      lastEnd = k;
    }
  });
  return weekly;
}
const LIMITS = { maxConditionsPerGroup: 20, maxConditionsTotal: 50, maxDepth: 3, nameMin: 3, nameMax: 80, descMax: 500 };
const err = (code, message, path) => ({ code, level: "error", message, path });
const warn = (code, message, path) => ({ code, level: "warning", message, path });
function validateOperand(op, path, baseIntraday, out) {
  if (!op) {
    out.push(err("V01", "Select an indicator, operator and value to complete this condition.", path));
    return;
  }
  if (op.kind === "value") {
    if (op.value === void 0 || !Number.isFinite(op.value)) out.push(err("V01", "Enter a number to complete this condition.", path));
    return;
  }
  if (op.kind === "formula") {
    const f = parseFormula(op.formula ?? "");
    if (!f.ok) {
      out.push(err("V26", `Formula: ${f.error}.`, path));
      return;
    }
    f.refs.forEach((r) => validateOperand(r, path, baseIntraday, out));
    return;
  }
  const d = getIndicator(op.id);
  if (!d) {
    out.push(err("V01", "Select an indicator or price field.", path));
    return;
  }
  for (const p of d.params) {
    const v = op.params?.[p.key];
    if (v === void 0 || !Number.isFinite(v) || v < p.min || v > p.max) {
      out.push(err("V02", `${d.short} ${p.label.toLowerCase()} must be between ${p.min} and ${p.max}.`, path));
    }
  }
  if (d.intradayOnly && !baseIntraday) out.push(err("V12", `${d.short} needs an intraday timeframe.`, path));
}
function validateTree(g, def2, path, out, required) {
  const baseTf = def2.setup.timeframe;
  const baseIntraday = isIntraday(baseTf);
  if (required && countEnabled(g) === 0) {
    out.push(err("V04", "Add at least one condition here.", path));
  }
  if (groupDepth(g) > LIMITS.maxDepth) out.push(err("V14", `Groups can be nested at most ${LIMITS.maxDepth} levels deep.`, path));
  const visit = (n, p) => {
    if (n.type === "group") {
      if (n.items.length > LIMITS.maxConditionsPerGroup) out.push(err("V14", `A group can hold at most ${LIMITS.maxConditionsPerGroup} items.`, p));
      if (n.enabled && n.items.length === 0 && p !== path) out.push(err("V04", "This group has no conditions. Add one or delete the group.", p));
      n.items.forEach((it) => visit(it, `${p}/${it.id}`));
      return;
    }
    if (!n.enabled) return;
    const m = comparatorMeta(n.cmp);
    validateOperand(n.left, p, baseIntraday, out);
    if (m.needsRight) validateOperand(n.right, p, baseIntraday, out);
    if (m.needsRight2) validateOperand(n.right2, p, baseIntraday, out);
    if (m.needsN && (!n.n || n.n < 1 || n.n > 50)) out.push(err("V02", "Bar count must be between 1 and 50.", p));
    if (m.needsRight && n.left?.kind === "value" && n.right?.kind === "value") {
      out.push(err("V18", "Compare at least one indicator or price field, not two numbers.", p));
    }
    if (m.needsRight && !m.needsRight2 && sameOperand(n.left, n.right)) {
      out.push(err("V25", `Both sides are ${operandLabel(n.left)}, so this can never be true. Change a period or pick another indicator on one side.`, p));
    }
    if (tfRank(n.tf) < tfRank(baseTf)) {
      out.push(err("V03", `Condition timeframe cannot be lower than the strategy timeframe (${TIMEFRAME_LABEL[baseTf]}).`, p));
    }
    if (n.candle === "current" && n.tf !== baseTf) {
      out.push(err("V11", "Current (live) candle is only available on the strategy timeframe.", p));
    }
    if (n.offset < 0 || n.offset > 50) out.push(err("V02", "Offset must be between 0 and 50 bars.", p));
    if (n.cmp === "between" && n.right.kind === "value" && n.right2?.kind === "value" && (n.right.value ?? 0) > (n.right2.value ?? 0)) {
      out.push(warn("V15", `Lower bound ${operandLabel(n.right)} is above upper bound ${operandLabel(n.right2)}; they will be swapped.`, p));
    }
  };
  g.items.forEach((it) => visit(it, `${path}/${it.id}`));
}
function validateMeta(meta) {
  const out = [];
  const name = meta.name.trim();
  if (name.length < LIMITS.nameMin || name.length > LIMITS.nameMax) {
    out.push(err("V13", `Strategy name must be ${LIMITS.nameMin}–${LIMITS.nameMax} characters.`, "meta.name"));
  }
  if (meta.description.length > LIMITS.descMax) out.push(err("V13", `Description can be at most ${LIMITS.descMax} characters.`, "meta.description"));
  return out;
}
function validateDefinition(def2) {
  const out = [];
  const { setup, entry, exit } = def2;
  const intradayTf = isIntraday(setup.timeframe);
  const wantsLong = setup.direction !== "SHORT";
  const wantsShort = setup.direction !== "LONG";
  if ((setup.universe === "WATCHLIST" || setup.universe === "SINGLE") && setup.symbols.length === 0) {
    out.push(err("V16", "Pick at least one symbol for this universe.", "setup.symbols"));
  }
  if (setup.segment === "NSE_FO" && !["FNO", "WATCHLIST", "SINGLE"].includes(setup.universe)) {
    out.push(err("V24", "For NSE F&O choose the F&O stocks universe, a watchlist or a single symbol.", "setup.universe"));
  }
  if (setup.segment === "MCX") out.push(err("V24", "Commodity (MCX) data is not connected yet.", "setup.segment"));
  if (setup.style === "INTRADAY" && !intradayTf) out.push(err("V17", "Intraday strategies need a timeframe below 1 day.", "setup.timeframe"));
  if (setup.style === "LONG_TERM" && intradayTf) out.push(err("V17", "Long-term strategies need a Daily or higher timeframe.", "setup.timeframe"));
  const cashSegment = setup.segment === "NSE_EQ" || setup.segment === "BSE_EQ";
  if (wantsShort && cashSegment && setup.style !== "INTRADAY") {
    out.push(err("V06", "Short trades are not allowed for overnight cash-equity positions. Use Intraday style or the F&O segment.", "setup.direction"));
  }
  if (wantsLong) validateTree(entry.long, def2, "entry.long", out, true);
  if (wantsShort) validateTree(entry.short, def2, "entry.short", out, true);
  validateTree(exit.indicatorExitLong, def2, "exit.indicatorExitLong", out, false);
  validateTree(exit.indicatorExitShort, def2, "exit.indicatorExitShort", out, false);
  const total = countConditions(entry.long) + countConditions(entry.short) + countConditions(exit.indicatorExitLong) + countConditions(exit.indicatorExitShort);
  if (total > LIMITS.maxConditionsTotal) out.push(err("V14", `A strategy can hold at most ${LIMITS.maxConditionsTotal} conditions (now ${total}).`));
  const hasIndicatorExit = wantsLong && countEnabled(exit.indicatorExitLong) > 0 || wantsShort && countEnabled(exit.indicatorExitShort) > 0;
  const hasExit = !!exit.stopLoss || !!exit.trailing || hasIndicatorExit || exit.oppositeSignal || !!exit.maxHoldBars || !!exit.timeExit;
  if (!hasExit) out.push(err("V05", "Add a stop-loss or an exit condition before saving.", "exit"));
  const positive = (v) => v !== void 0 && Number.isFinite(v) && v > 0;
  if (exit.stopLoss && !positive(exit.stopLoss.value)) out.push(err("V02", "Stop-loss must be greater than 0.", "exit.stopLoss"));
  if (exit.target && !positive(exit.target.value)) out.push(err("V02", "Target must be greater than 0.", "exit.target"));
  if (exit.stopLoss?.type === "pct" && exit.stopLoss.value >= 100) out.push(err("V02", "Stop-loss % must be below 100.", "exit.stopLoss"));
  if (exit.trailing && !positive(exit.trailing.value)) out.push(err("V02", "Trailing distance must be greater than 0.", "exit.trailing"));
  if (exit.maxHoldBars !== null && (exit.maxHoldBars < 1 || exit.maxHoldBars > 5e3)) out.push(err("V02", "Max holding period must be 1–5000 bars.", "exit.maxHoldBars"));
  if (entry.maxSlippagePct < 0 || entry.maxSlippagePct > 2) out.push(err("V02", "Max entry slippage must be 0–2%.", "entry.maxSlippagePct"));
  if (entry.orderType !== "market" && (entry.orderOffsetPct <= 0 || entry.orderOffsetPct > 10)) {
    out.push(err("V02", "Limit/stop distance must be between 0 and 10%.", "entry.orderOffsetPct"));
  }
  if (exit.oppositeSignal && setup.direction !== "BOTH") {
    out.push(warn("V19", "Opposite-signal exit only has an effect when Direction is Both.", "exit.oppositeSignal"));
  }
  return out;
}
function validateSettings(s, def2) {
  const out = [];
  if (!(s.capital >= 1e4 && s.capital <= 1e8)) out.push(err("V20", "Initial capital must be between ₹10,000 and ₹10,00,00,000.", "capital"));
  if (!(s.sizing.value > 0)) out.push(err("V20", "Position size must be greater than 0.", "sizing"));
  if ((s.sizing.method === "pct_capital" || s.sizing.method === "risk_pct") && s.sizing.value > 100) out.push(err("V20", "Percentage sizing must be at most 100%.", "sizing"));
  if (s.sizing.method === "risk_pct" && !def2.exit.stopLoss) out.push(err("V20", "Risk-based sizing needs a stop-loss in the exit rules.", "sizing"));
  if (!(s.maxOpenPositions >= 1 && s.maxOpenPositions <= 50)) out.push(err("V20", "Max open positions must be 1–50.", "maxOpenPositions"));
  if (!(s.maxAllocPct > 0 && s.maxAllocPct <= 100)) out.push(err("V20", "Max allocation per instrument must be 1–100%.", "maxAllocPct"));
  if (!(s.slippagePct >= 0 && s.slippagePct <= 2)) out.push(err("V20", "Slippage must be 0–2% per side.", "slippagePct"));
  if (s.range === "CUSTOM") {
    if (!s.from || !s.to) out.push(err("V20", "Pick a custom start and end date.", "range"));
    else if (s.from >= s.to) out.push(err("V20", "Start date must be before end date.", "range"));
  }
  if (tfRank(s.timeframe) !== tfRank(def2.setup.timeframe)) {
    out.push(warn("V21", "Backtest timeframe differs from the strategy timeframe; the strategy timeframe is used.", "timeframe"));
  }
  return out;
}
function legCharges(side, price, qty, t) {
  const turnover = price * qty;
  const brokerage = Math.min(turnover * t.brokeragePct / 100, t.brokerageCap);
  const stt = turnover * (side === "BUY" ? t.sttBuyPct : t.sttSellPct) / 100;
  const exchange = turnover * t.exchangePct / 100;
  const sebi = turnover * t.sebiPct / 100;
  const stamp = side === "BUY" ? turnover * t.stampBuyPct / 100 : 0;
  const gst = (brokerage + exchange + sebi) * t.gstPct / 100;
  const total = brokerage + stt + exchange + sebi + stamp + gst;
  return { brokerage, stt, exchange, sebi, stamp, gst, total };
}
const applySlippage = (price, side, pct) => side === "BUY" ? price * (1 + pct / 100) : price * (1 - pct / 100);
const entrySide = (dir) => dir === "LONG" ? "BUY" : "SELL";
const exitSide = (dir) => dir === "LONG" ? "SELL" : "BUY";
const r2 = (x) => Math.round(x * 100) / 100;
function levelPrice(level, ref, atr, dir, kind) {
  if (!level) return null;
  const sign = dir === "LONG" === (kind === "target") ? 1 : -1;
  if (level.type === "price") return level.value;
  if (level.type === "pct") return ref * (1 + sign * level.value / 100);
  if (atr === null) return null;
  return ref + sign * level.value * atr;
}
async function runBacktest(input) {
  const { definition: def2, settings: s, calendar } = input;
  const baseTf = def2.setup.timeframe;
  const log = [];
  const warnings = [];
  const wantsLong = def2.setup.direction !== "SHORT" && countEnabled(def2.entry.long) > 0;
  const wantsShort = def2.setup.direction !== "LONG" && countEnabled(def2.entry.short) > 0;
  const entrySlip = Math.min(s.slippagePct, def2.entry.maxSlippagePct);
  const symbols = [...input.data.keys()].sort();
  const ctx = /* @__PURE__ */ new Map();
  const atr14 = /* @__PURE__ */ new Map();
  const barIndex = /* @__PURE__ */ new Map();
  for (const sym of symbols) {
    const candles = input.data.get(sym) ?? [];
    const cacheKey = `${sym}|${baseTf}|${candles.length}`;
    let cx = input.contextCache?.get(cacheKey);
    if (!cx) {
      cx = new SymbolContext(sym, candles, baseTf, calendar);
      input.contextCache?.set(cacheKey, cx);
    }
    ctx.set(sym, cx);
    atr14.set(sym, atrSeries(toOHLCV(candles), 14));
    barIndex.set(sym, new Map(candles.map((c, i) => [c.t, i])));
  }
  const lo = isoToTs(input.from);
  const hi = isoToTs(input.to);
  const daySet = /* @__PURE__ */ new Set();
  for (const candles of input.data.values()) for (const c of candles) if (c.t >= lo && c.t <= hi) daySet.add(c.t);
  const days = [...daySet].sort((a, b) => a - b);
  const fromTs = days[0] ?? 0;
  const toTs = days[days.length - 1] ?? 0;
  let cash = s.capital;
  const positions = /* @__PURE__ */ new Map();
  const pendingEntries = /* @__PURE__ */ new Map();
  const pendingExits = /* @__PURE__ */ new Map();
  const trades = [];
  const equity = [];
  let peak = s.capital;
  let tradeSeq = 0;
  let rejected = 0;
  let cancelled = 0;
  let ambiguous = 0;
  const closeAtEnd = input.closeAtEnd !== false;
  const signals = [];
  const sig = (ts, symbol, direction, kind, price, qty, note, values = {}) => {
    if (input.collectSignals) signals.push({ ts, symbol, direction, kind, price: price === null ? null : r2(price), qty, note, values });
  };
  const positionValue = (p, price) => p.dir === "LONG" ? p.qty * price : p.qty * (2 * p.fillEntry - price);
  const currentEquity = () => {
    let eq = cash;
    for (const p of positions.values()) eq += positionValue(p, p.lastClose);
    for (const pe of pendingEntries.values()) eq += pe.reserved;
    return eq;
  };
  const closePosition = (p, rawExit, slip, ts, bar, reason, values, isAmbiguous = false) => {
    const side = exitSide(p.dir);
    const fill = applySlippage(rawExit, side, slip);
    const exitCharges = legCharges(side, fill, p.qty, s.charges).total;
    cash += positionValue(p, fill) - exitCharges;
    const sign = p.dir === "LONG" ? 1 : -1;
    const gross = (rawExit - p.rawEntry) * p.qty * sign;
    const net = (fill - p.fillEntry) * p.qty * sign - p.entryCharges - exitCharges;
    const slippageCost = (Math.abs(p.fillEntry - p.rawEntry) + Math.abs(fill - rawExit)) * p.qty;
    const flag = isAmbiguous && s.sameCandleRule === "flag";
    if (isAmbiguous) ambiguous++;
    trades.push({
      id: `T${String(++tradeSeq).padStart(5, "0")}`,
      symbol: p.symbol,
      direction: p.dir,
      versionNo: input.versionNo,
      signalTs: p.signalTs,
      entryTs: p.entryTs,
      entryPrice: r2(p.fillEntry),
      exitTs: ts,
      exitPrice: r2(fill),
      qty: p.qty,
      initialSl: p.sl === null ? null : r2(p.sl),
      initialTarget: p.target === null ? null : r2(p.target),
      exitReason: reason,
      holdingBars: bar - p.entryBar,
      holdingDays: Math.round((ts - p.entryTs) / DAY_MS),
      grossPnl: r2(gross),
      charges: r2(p.entryCharges + exitCharges),
      slippageCost: r2(slippageCost),
      netPnl: r2(net),
      returnPct: net / (p.fillEntry * p.qty) * 100,
      entryValues: p.entryValues,
      exitValues: values,
      timeframe: baseTf,
      ambiguous: flag
    });
    positions.delete(p.symbol);
    sig(ts, p.symbol, p.dir, "EXIT", fill, p.qty, `${reason.replace(/_/g, " ").toLowerCase()} · net ${r2(net)}`, values);
  };
  const openPosition = (pe, rawPrice, slip, ts, bar, atr) => {
    const side = entrySide(pe.dir);
    const fill = applySlippage(rawPrice, side, slip);
    let qty = pe.qty;
    const chargesFor = (q) => legCharges(side, fill, q, s.charges).total;
    const available = cash + pe.reserved;
    while (qty > 0 && fill * qty + chargesFor(qty) > available) qty--;
    cash += pe.reserved;
    if (qty < 1) {
      rejected++;
      log.push(`${tsToIso(ts)} ${pe.symbol}: entry rejected, insufficient capital at fill.`);
      sig(ts, pe.symbol, pe.dir, "REJECTED", rawPrice, null, "insufficient capital at fill");
      return false;
    }
    const entryCharges = chargesFor(qty);
    cash -= fill * qty + entryCharges;
    positions.set(pe.symbol, {
      symbol: pe.symbol,
      dir: pe.dir,
      qty,
      rawEntry: rawPrice,
      fillEntry: fill,
      entryTs: ts,
      entryBar: bar,
      signalTs: pe.signalTs,
      sl: levelPrice(def2.exit.stopLoss, fill, atr, pe.dir, "sl"),
      target: levelPrice(def2.exit.target, fill, atr, pe.dir, "target"),
      trailActive: false,
      trailLevel: null,
      entryCharges,
      entryValues: pe.values,
      lastClose: rawPrice
    });
    sig(ts, pe.symbol, pe.dir, "ENTRY_FILLED", fill, qty, `${def2.entry.orderType} fill`, pe.values);
    return true;
  };
  const sizeOrder = (dir, ref, atr) => {
    const base = s.compounding ? currentEquity() : s.capital;
    let qty;
    switch (s.sizing.method) {
      case "fixed_qty":
        qty = Math.floor(s.sizing.value);
        break;
      case "fixed_amount":
        qty = Math.floor(s.sizing.value / ref);
        break;
      case "pct_capital":
        qty = Math.floor(base * s.sizing.value / 100 / ref);
        break;
      case "risk_pct": {
        const sl = levelPrice(def2.exit.stopLoss, ref, atr, dir, "sl");
        const dist = sl === null ? 0 : Math.abs(ref - sl);
        qty = dist > 0 ? Math.floor(base * s.sizing.value / 100 / dist) : 0;
        break;
      }
      default:
        qty = 0;
    }
    const capByAlloc = Math.floor(base * s.maxAllocPct / 100 / ref);
    return Math.max(0, Math.min(qty, capByAlloc));
  };
  const groupFor = (dir) => dir === "LONG" ? def2.entry.long : def2.entry.short;
  const exitGroupFor = (dir) => dir === "LONG" ? def2.exit.indicatorExitLong : def2.exit.indicatorExitShort;
  for (let d = 0; d < days.length; d++) {
    if (input.isCancelled?.()) throw new Error("Backtest cancelled");
    const ts = days[d];
    const isLastDay = d === days.length - 1;
    const finalClose = isLastDay && closeAtEnd;
    const exitedToday = /* @__PURE__ */ new Set();
    for (const sym of symbols) {
      const i = barIndex.get(sym).get(ts);
      if (i === void 0) continue;
      const c = input.data.get(sym)[i];
      const atr = atr14.get(sym)[i - 1] ?? null;
      const atrKnown = Number.isFinite(atr) ? atr : null;
      const px = pendingExits.get(sym);
      const pos0 = positions.get(sym);
      if (px && pos0) {
        closePosition(pos0, c.o, s.slippagePct, ts, i, px.reason, px.values);
        exitedToday.add(sym);
      }
      pendingExits.delete(sym);
      const pe = pendingEntries.get(sym);
      if (pe) {
        pendingEntries.delete(sym);
        const long = pe.dir === "LONG";
        let raw = null;
        let slip = entrySlip;
        if (def2.entry.orderType === "market") raw = c.o;
        else if (def2.entry.orderType === "limit") {
          const lim = pe.signalClose * (1 + (long ? -1 : 1) * def2.entry.orderOffsetPct / 100);
          slip = 0;
          if (long ? c.o <= lim : c.o >= lim) raw = c.o;
          else if (long ? c.l <= lim : c.h >= lim) raw = lim;
        } else {
          const stp = pe.signalClose * (1 + (long ? 1 : -1) * def2.entry.orderOffsetPct / 100);
          if (long ? c.o >= stp : c.o <= stp) raw = c.o;
          else if (long ? c.h >= stp : c.l <= stp) raw = stp;
        }
        if (raw === null) {
          cash += pe.reserved;
          cancelled++;
          log.push(`${tsToIso(ts)} ${sym}: ${def2.entry.orderType} order not triggered, cancelled.`);
          sig(ts, sym, pe.dir, "CANCELLED", null, pe.qty, `${def2.entry.orderType} order not triggered`);
        } else {
          openPosition(pe, raw, slip, ts, i, pe.atr);
        }
      }
      const pos = positions.get(sym);
      if (pos) {
        const long = pos.dir === "LONG";
        const stop = pos.trailLevel !== null ? pos.sl === null ? pos.trailLevel : long ? Math.max(pos.sl, pos.trailLevel) : Math.min(pos.sl, pos.trailLevel) : pos.sl;
        const stopReason = pos.trailLevel !== null && (pos.sl === null || stop === pos.trailLevel) ? "TRAILING_STOP" : "STOP_LOSS";
        const enteredToday = pos.entryTs === ts;
        const vals = { Open: c.o, High: c.h, Low: c.l, Stop: stop, Target: pos.target };
        if (!enteredToday && stop !== null && (long ? c.o <= stop : c.o >= stop)) {
          closePosition(pos, c.o, s.slippagePct, ts, i, stopReason, vals);
        } else if (!enteredToday && pos.target !== null && (long ? c.o >= pos.target : c.o <= pos.target)) {
          closePosition(pos, c.o, 0, ts, i, "TARGET", vals);
        } else {
          const slHit = stop !== null && (long ? c.l <= stop : c.h >= stop);
          const tgHit = pos.target !== null && (long ? c.h >= pos.target : c.l <= pos.target);
          if (slHit) closePosition(pos, stop, s.slippagePct, ts, i, stopReason, vals, tgHit);
          else if (tgHit) closePosition(pos, pos.target, 0, ts, i, "TARGET", vals);
        }
        if (!positions.has(sym)) exitedToday.add(sym);
        const still = positions.get(sym);
        const tr = def2.exit.trailing;
        if (still && tr) {
          const fav = long ? c.h : c.l;
          if (!still.trailActive && (long ? fav >= still.fillEntry * (1 + tr.activateAfterPct / 100) : fav <= still.fillEntry * (1 - tr.activateAfterPct / 100))) {
            still.trailActive = true;
          }
          if (still.trailActive) {
            const curAtr = atr14.get(sym)[i];
            const dist = tr.type === "pct" ? fav * (tr.value / 100) : Number.isFinite(curAtr) ? tr.value * curAtr : null;
            if (dist !== null) {
              const lvl = long ? fav - dist : fav + dist;
              still.trailLevel = still.trailLevel === null ? lvl : long ? Math.max(still.trailLevel, lvl) : Math.min(still.trailLevel, lvl);
            }
          }
        }
      }
      const cx = ctx.get(sym);
      const open = positions.get(sym);
      if (open) open.lastClose = c.c;
      if (open) {
        const held = i - open.entryBar;
        let reason = null;
        let values2 = {};
        const exitGroup = exitGroupFor(open.dir);
        if (countEnabled(exitGroup) > 0) {
          const r = evaluateGroup(exitGroup, cx, i);
          if (r.result) {
            reason = "INDICATOR_EXIT";
            values2 = r.values;
          }
        }
        if (!reason && def2.exit.oppositeSignal && def2.setup.direction === "BOTH") {
          const opp = open.dir === "LONG" ? "SHORT" : "LONG";
          if (countEnabled(groupFor(opp)) > 0) {
            const r = evaluateGroup(groupFor(opp), cx, i);
            if (r.result) {
              reason = "OPPOSITE_SIGNAL";
              values2 = r.values;
            }
          }
        }
        if (reason) {
          if (def2.entry.timing === "next_open" && !finalClose) {
            pendingExits.set(sym, { reason, values: values2 });
            sig(ts, sym, open.dir, "EXIT_SIGNAL", c.c, open.qty, `${reason.replace(/_/g, " ").toLowerCase()} – exit at next open`, values2);
          } else {
            closePosition(open, c.c, s.slippagePct, ts, i, reason, values2);
            exitedToday.add(sym);
          }
        } else if (def2.exit.maxHoldBars && held >= def2.exit.maxHoldBars) {
          closePosition(open, c.c, s.slippagePct, ts, i, "MAX_HOLD", { "Bars held": held, Close: c.c });
          exitedToday.add(sym);
        }
      }
      if (finalClose || positions.has(sym) || pendingEntries.has(sym)) continue;
      if (exitedToday.has(sym) && def2.entry.reentry === "once_per_day") continue;
      if (exitedToday.has(sym)) continue;
      const longSig = wantsLong ? evaluateGroup(def2.entry.long, cx, i) : null;
      const shortSig = wantsShort ? evaluateGroup(def2.entry.short, cx, i) : null;
      const lOk = !!longSig?.result;
      const sOk = !!shortSig?.result;
      if (!lOk && !sOk) continue;
      if (lOk && sOk) {
        log.push(`${tsToIso(ts)} ${sym}: long and short signals together, both skipped.`);
        continue;
      }
      const dir = lOk ? "LONG" : "SHORT";
      const values = (lOk ? longSig : shortSig).values;
      if (positions.size + pendingEntries.size >= s.maxOpenPositions) {
        rejected++;
        log.push(`${tsToIso(ts)} ${sym}: ${dir.toLowerCase()} signal skipped, max open positions (${s.maxOpenPositions}) reached.`);
        sig(ts, sym, dir, "REJECTED", c.c, null, `max open positions (${s.maxOpenPositions}) reached`, values);
        continue;
      }
      const atrNow = atr14.get(sym)[i];
      const atrSignal = Number.isFinite(atrNow) ? atrNow : atrKnown;
      let qty = sizeOrder(dir, c.c, atrSignal);
      const est = (q) => applySlippage(c.c, entrySide(dir), entrySlip) * q * 1.002;
      while (qty > 0 && est(qty) > cash) qty--;
      if (qty < 1) {
        rejected++;
        log.push(`${tsToIso(ts)} ${sym}: ${dir.toLowerCase()} signal rejected, position size below 1 share.`);
        sig(ts, sym, dir, "REJECTED", c.c, null, "position size below 1 share", values);
        continue;
      }
      const order = { symbol: sym, dir, qty, signalTs: ts, signalClose: c.c, atr: atrSignal, reserved: 0, values };
      if (def2.entry.timing === "signal_close") {
        openPosition(order, c.c, entrySlip, ts, i, atrSignal);
        const p = positions.get(sym);
        if (p) p.lastClose = c.c;
      } else {
        order.reserved = est(qty);
        cash -= order.reserved;
        pendingEntries.set(sym, order);
        sig(ts, sym, dir, "ENTRY_SIGNAL", c.c, qty, `${dir === "LONG" ? "buy" : "sell short"} at next open`, values);
      }
    }
    if (finalClose) {
      for (const p of [...positions.values()]) {
        const i = barIndex.get(p.symbol).get(ts) ?? -1;
        closePosition(p, p.lastClose, s.slippagePct, ts, i >= 0 ? i : p.entryBar, "END_OF_TEST", { Close: p.lastClose });
      }
      for (const pe of pendingEntries.values()) cash += pe.reserved;
      pendingEntries.clear();
    }
    const eq = currentEquity();
    peak = Math.max(peak, eq);
    equity.push({ t: ts, equity: eq, drawdownPct: peak > 0 ? (peak - eq) / peak * 100 : 0, openPositions: positions.size });
    if (d % 50 === 0) input.onProgress?.(Math.round(d / days.length * 100));
    if (d % 250 === 249 && input.yieldFn) await input.yieldFn();
  }
  input.onProgress?.(100);
  const metrics = computeMetrics(trades, equity, s.capital, fromTs, toTs);
  if (trades.length > 0 && trades.length < 30) {
    warnings.push({ code: "V08", level: "warning", message: `Only ${trades.length} trades – results may not be statistically reliable.` });
  }
  if (trades.length === 0) {
    warnings.push({ code: "V22", level: "warning", message: "No trades: the entry conditions were never met in this period." });
  }
  if (ambiguous > 0 && s.sameCandleRule === "flag") {
    warnings.push({ code: "V09", level: "warning", message: `${ambiguous} trade${ambiguous > 1 ? "s" : ""} hit stop-loss and target in the same candle; stop-loss was assumed first.` });
  }
  if (rejected > 0) log.unshift(`${rejected} signal(s) rejected by capital or position limits.`);
  if (cancelled > 0) log.unshift(`${cancelled} limit/stop order(s) not triggered and cancelled.`);
  const openPositions = [...positions.values()].map((p) => ({
    symbol: p.symbol,
    direction: p.dir,
    qty: p.qty,
    entryPrice: r2(p.fillEntry),
    entryTs: p.entryTs,
    lastClose: p.lastClose,
    unrealized: r2((p.lastClose - p.fillEntry) * p.qty * (p.dir === "LONG" ? 1 : -1) - p.entryCharges),
    stop: p.trailLevel ?? p.sl,
    target: p.target
  }));
  const pendingOrders = [...pendingEntries.values()].map((o) => ({ symbol: o.symbol, direction: o.dir, qty: o.qty, signalTs: o.signalTs }));
  return { trades, equity, metrics, warnings, log, signals, openPositions, pendingOrders };
}
const DEFAULT_LIMITS = { maxClauses: 40, maxDepth: 3, maxCandles: 3e4, maxMillis: 4e3 };
const emptyRule = (timeframe = "1D") => ({
  schemaVersion: 1,
  kind: "rule",
  timeframe,
  universe: "ALL",
  symbols: [],
  baseFilter: newGroup("AND"),
  condition: newGroup("AND")
});
class RuleError extends Error {
}
function clausesOf(def2) {
  const out = [];
  const visit = (n, base) => n.type === "group" ? n.items.forEach((x) => visit(x, base)) : out.push({ c: n, base });
  visit(def2.baseFilter, true);
  visit(def2.condition, false);
  return out;
}
const operandsOf = (c) => [c.left, c.right, c.right2].filter((x) => !!x);
function uncomputableColumns(c) {
  const out = [];
  for (const op of operandsOf(c)) {
    if (op.kind === "indicator" && !getIndicator(op.id)) out.push(op.id ?? "?");
    if (op.kind === "formula") {
      const f = parseFormula(op.formula ?? "");
      if (!f.ok) out.push(`formula "${op.formula ?? ""}"`);
    }
  }
  return out;
}
const RULE_SHAPE_MESSAGE = "The scan is not in the expected form: it needs a condition group and a base filter group (an empty group is fine).";
const isGroupNode = (g) => !!g && typeof g === "object" && g.type === "group" && Array.isArray(g.items) && g.items.every((x) => !!x && typeof x === "object" && (x.type !== "group" || isGroupNode(x)));
function ruleShapeOk(def2) {
  return !!def2 && isGroupNode(def2.condition) && isGroupNode(def2.baseFilter);
}
function assertRuleShape(def2) {
  if (!ruleShapeOk(def2)) throw new RuleError(RULE_SHAPE_MESSAGE);
}
function checkRule(def2, baseTf, limits = DEFAULT_LIMITS) {
  const out = [];
  if (!ruleShapeOk(def2)) return [{ level: "error", message: RULE_SHAPE_MESSAGE }];
  const all = clausesOf(def2);
  if (!countEnabled(def2.condition)) out.push({ level: "error", message: 'Add at least one clause to "when my condition is met".' });
  if (all.length > limits.maxClauses) out.push({ level: "error", message: `A rule may have at most ${limits.maxClauses} clauses; this one has ${all.length}.` });
  if (groupDepth(def2.condition) > limits.maxDepth || groupDepth(def2.baseFilter) > limits.maxDepth)
    out.push({ level: "error", message: `Groups may be nested at most ${limits.maxDepth} deep.` });
  const groups = (g, out2 = []) => {
    out2.push(g);
    g.items.forEach((x) => x.type === "group" && groups(x, out2));
    return out2;
  };
  for (const g of [...groups(def2.condition), ...groups(def2.baseFilter)]) {
    const need = anyN(g);
    const live = g.items.filter((x) => x.enabled).length;
    if (g.enabled && need > live)
      out.push({ level: "error", message: `A group asks for any ${need} of its filters but has only ${live} switched on, so it can never be met.` });
  }
  for (const { c } of all) {
    if (!c.enabled) continue;
    const cols = uncomputableColumns(c);
    if (cols.length) out.push({ level: "error", clauseId: c.id, message: `"${conditionText(c, baseTf)}" uses ${cols.join(", ")}, which the platform cannot calculate from candles.` });
    if (!isTimeframe(c.tf))
      out.push({ level: "error", clauseId: c.id, message: `"${conditionText(c, baseTf)}" has a timeframe this platform does not know (${c.tf}).` });
    else if (tfMinutes(c.tf) > 0 && tfMinutes(baseTf) > 0 && tfMinutes(c.tf) % tfMinutes(baseTf) !== 0)
      out.push({ level: "error", clauseId: c.id, message: `"${conditionText(c, baseTf)}" is on ${tfLabel(c.tf)} candles, which cannot be built from ${tfLabel(baseTf)} candles. Choose a width that is a whole number of ${tfLabel(baseTf)} candles.` });
    if (isTimeframe(c.tf) && tfRank(c.tf) < tfRank(baseTf))
      out.push({ level: "error", clauseId: c.id, message: `"${conditionText(c, baseTf)}" is on ${c.tf} candles, shorter than the ${baseTf} candles it is judged on. Use a ${c.tf} chart or change the clause's timeframe.` });
    for (const [where, op] of [["left", c.left], ["right", c.right], ["upper bound", c.right2]]) {
      if (!op?.tf) continue;
      const q = `"${conditionText(c, baseTf)}"`;
      if (!isTimeframe(op.tf)) {
        out.push({ level: "error", clauseId: c.id, message: `${q} reads its ${where} side on a timeframe this platform does not know (${op.tf}).` });
        continue;
      }
      if (tfMinutes(op.tf) > 0 && tfMinutes(baseTf) > 0 && tfMinutes(op.tf) % tfMinutes(baseTf) !== 0)
        out.push({ level: "error", clauseId: c.id, message: `${q} reads its ${where} side on ${tfLabel(op.tf)} candles, which cannot be built from ${tfLabel(baseTf)} candles.` });
      if (tfRank(op.tf) < tfRank(baseTf))
        out.push({ level: "error", clauseId: c.id, message: `${q} reads its ${where} side on ${tfLabel(op.tf)} candles, shorter than the ${tfLabel(baseTf)} candles it is judged on.` });
    }
    for (const [where, op] of [["left", c.left], ["right", c.right], ["upper bound", c.right2]]) {
      if (op?.multiplier === void 0) continue;
      if (!Number.isFinite(op.multiplier) || op.multiplier <= 0 || op.multiplier > 1e3)
        out.push({ level: "error", clauseId: c.id, message: `"${conditionText(c, baseTf)}" multiplies its ${where} side by ${op.multiplier}; use a number above 0 and at most 1000.` });
    }
    if (c.candle === "current")
      out.push({ level: "warning", clauseId: c.id, message: `"${conditionText(c, baseTf)}" asks for the live candle; markers and alerts use closed candles only.` });
  }
  return out;
}
function withoutClauses(def2, ids) {
  if (!ids.length) return def2;
  const skip = new Set(ids);
  const strip = (g) => ({
    ...g,
    items: g.items.map((x) => x.type === "group" ? strip(x) : skip.has(x.id) ? { ...x, enabled: false } : x)
  });
  return { ...def2, baseFilter: strip(def2.baseFilter), condition: strip(def2.condition) };
}
function ruleText(def2, baseTf) {
  const cond = expressionText(def2.condition, baseTf) || "(no clause yet)";
  const base = expressionText(def2.baseFilter, baseTf);
  return `When ${cond}${base ? `, among stocks where ${base}` : ""}`;
}
function evaluateGroupFast(g, ctx, i) {
  const need = anyN(g);
  if (need) {
    let met = 0, left = 0;
    for (const it of g.items) if (it.enabled) left++;
    for (const it of g.items) {
      if (!it.enabled) continue;
      if (it.type === "group" ? evaluateGroupFast(it, ctx, i) : evaluateCondition(it, ctx, i).result) met++;
      left--;
      if (met >= need) return true;
      if (met + left < need) return false;
    }
    return false;
  }
  const segs = segmentsOf(g);
  if (!segs.length) return false;
  for (const seg of segs) {
    let all = true;
    for (const it of seg) {
      all = it.type === "group" ? evaluateGroupFast(it, ctx, i) : evaluateCondition(it, ctx, i).result;
      if (!all) break;
    }
    if (all) return true;
  }
  return false;
}
const closedCandles = (candles, lastPartial) => lastPartial && candles.length ? candles.slice(0, -1) : candles;
function ruleContext(symbol, candles, baseTf, calendar, limits = DEFAULT_LIMITS, extra = /* @__PURE__ */ new Map()) {
  if (candles.length > limits.maxCandles) throw new RuleError(`At most ${limits.maxCandles} candles can be judged at once.`);
  for (let i = 0; i < candles.length; i++) {
    const b = candles[i];
    if (![b.t, b.o, b.h, b.l, b.c].every(Number.isFinite) || i > 0 && b.t <= candles[i - 1].t)
      throw new RuleError(`Candle ${i + 1} has a missing price or is out of order; the rule was not judged.`);
  }
  for (const [tf, list] of extra) for (let i = 1; i < list.length; i++)
    if (!Number.isFinite(list[i].c) || list[i].t <= list[i - 1].t) throw new RuleError(`The stored ${tf} candles have a missing price or are out of order; the rule was not judged.`);
  return new SymbolContext(symbol, candles, baseTf, calendar, extra);
}
function evaluateRule(def2, ctx, limits = DEFAULT_LIMITS) {
  const errors = checkRule(def2, ctx.baseTf, limits).filter((p) => p.level === "error");
  if (errors.length) throw new RuleError(errors[0].message);
  const start = Date.now();
  const n = ctx.n;
  const met = new Uint8Array(n);
  const firstMet = [];
  const hasBase = countEnabled(def2.baseFilter) > 0;
  for (let i = 0; i < n; i++) {
    if ((i & 255) === 255 && Date.now() - start > limits.maxMillis)
      throw new RuleError(`The rule took longer than ${limits.maxMillis / 1e3} seconds and was stopped. Use fewer clauses or fewer candles.`);
    const ok = evaluateGroupFast(def2.condition, ctx, i) && (!hasBase || evaluateGroupFast(def2.baseFilter, ctx, i));
    if (ok) {
      met[i] = 1;
      if (i === 0 || !met[i - 1]) firstMet.push(i);
    }
  }
  const look = Math.max(treeLookback(def2.condition), treeLookback(def2.baseFilter));
  return { met, firstMet, warmup: Math.min(n, look), millis: Date.now() - start };
}
function explain(def2, ctx, i) {
  const clauses = [];
  for (const { c, base } of clausesOf(def2)) {
    if (!c.enabled) continue;
    const r = evaluateCondition(c, ctx, i);
    clauses.push({ id: c.id, text: conditionText(c, ctx.baseTf), base, met: r.result, values: r.values });
  }
  const hasBase = countEnabled(def2.baseFilter) > 0;
  const met = evaluateGroupFast(def2.condition, ctx, i) && (!hasBase || evaluateGroupFast(def2.baseFilter, ctx, i));
  return { met, clauses };
}
function qualifySince(def2, ctx, last) {
  const hasBase = countEnabled(def2.baseFilter) > 0;
  const met = (i2) => evaluateGroupFast(def2.condition, ctx, i2) && (!hasBase || evaluateGroupFast(def2.baseFilter, ctx, i2));
  if (last < 0 || last >= ctx.n || !met(last)) return null;
  let i = last;
  while (i > 0 && met(i - 1)) i--;
  const look = Math.max(treeLookback(def2.condition), treeLookback(def2.baseFilter));
  return { index: i, limited: i === 0 || i <= look };
}
function scanSymbols(def2, data, baseTf, calendar, limits = DEFAULT_LIMITS, extras = /* @__PURE__ */ new Map()) {
  const errors = checkRule(def2, baseTf, limits).filter((p) => p.level === "error");
  if (errors.length) throw new RuleError(errors[0].message);
  const rows = [];
  const start = Date.now();
  for (const [symbol, candles] of data) {
    if (Date.now() - start > limits.maxMillis * 10) throw new RuleError("The scan took too long and was stopped. Use a smaller universe.");
    if (!candles.length) {
      rows.push({ symbol, met: false, prevMet: null, t: null, close: null, clauses: [], problem: "No closed candles stored." });
      continue;
    }
    try {
      const ctx = ruleContext(symbol, candles, baseTf, calendar, limits, extras.get(symbol));
      const last = ctx.n - 1;
      const e = explain(def2, ctx, last);
      const q = e.met ? qualifySince(def2, ctx, last) : null;
      rows.push({
        symbol,
        met: e.met,
        prevMet: last > 0 ? explain(def2, ctx, last - 1).met : null,
        t: candles[last].t,
        close: candles[last].c,
        clauses: e.clauses,
        since: q ? candles[q.index].t : null,
        sinceLimited: q ? q.limited : false
      });
    } catch (err2) {
      rows.push({ symbol, met: false, prevMet: null, t: null, close: null, clauses: [], problem: err2 instanceof Error ? err2.message : String(err2) });
    }
  }
  return rows;
}
function backtestSymbols(def2, data, baseTf, calendar, from, to, limits = DEFAULT_LIMITS, extras = /* @__PURE__ */ new Map(), maxHits = 400) {
  const errors = checkRule(def2, baseTf, limits).filter((p) => p.level === "error");
  if (errors.length) throw new RuleError(errors[0].message);
  const rows = [];
  const start = Date.now();
  for (const [symbol, candles] of data) {
    if (Date.now() - start > limits.maxMillis * 10) throw new RuleError("The backtest took too long and was stopped. Use fewer stocks or a shorter range.");
    try {
      const ctx = ruleContext(symbol, candles, baseTf, calendar, limits, extras.get(symbol));
      const run = evaluateRule(def2, ctx, limits);
      const hits = [];
      let inRange = 0;
      let more = false;
      for (let i = 0; i < ctx.n; i++) {
        const t = candles[i].t;
        if (t < from || t > to) continue;
        inRange++;
        if (!run.met[i]) continue;
        if (hits.length < maxHits) hits.push(t);
        else more = true;
      }
      rows.push({ symbol, hits, candles: inRange, more, ...inRange === 0 ? { problem: "No stored candles in this range." } : {} });
    } catch (err2) {
      if (err2 instanceof RuleError && /took longer/.test(err2.message)) throw err2;
      rows.push({ symbol, hits: [], candles: 0, more: false, problem: err2 instanceof Error ? err2.message : String(err2) });
    }
  }
  return rows;
}
const RULE_COMPARATORS = ["gt", "lt", "gte", "lte", "eq", "neq", "between", "crosses_above", "crosses_below"];
const ma = (id, period) => ({ ...indicatorOperand(id), params: { period } });
const formula = (text) => ({ kind: "formula", formula: text });
const one = (key, name, description, clauses) => ({
  key,
  name,
  description,
  build: (tf) => ({ ...emptyRule(tf), condition: newGroup("AND", clauses(tf)) })
});
const LIBRARY = [
  one(
    "lib-weekly-trend",
    "Weekly trend conditions",
    "Weekly close above its 20-week EMA, the 10-week EMA above the 30-week EMA, and the daily close above its 50-day SMA.",
    () => [
      newCondition("1W", { left: indicatorOperand("CLOSE"), cmp: "gt", right: ma("EMA", 20) }),
      newCondition("1W", { left: ma("EMA", 10), cmp: "gt", right: ma("EMA", 30) }),
      newCondition("1D", { left: indicatorOperand("CLOSE"), cmp: "gt", right: ma("SMA", 50) })
    ]
  ),
  one(
    "lib-macd-adx",
    "MACD and ADX conditions",
    "MACD line above its average line, ADX above 20, and +DI above −DI.",
    (tf) => [
      newCondition(tf, { left: indicatorOperand("MACD", "line"), cmp: "gt", right: indicatorOperand("MACD", "signal") }),
      newCondition(tf, { left: indicatorOperand("ADX", "adx"), cmp: "gt", right: valueOperand(20) }),
      newCondition(tf, { left: indicatorOperand("ADX", "plusDi"), cmp: "gt", right: indicatorOperand("ADX", "minusDi") })
    ]
  ),
  one(
    "lib-ma-cross",
    "Moving average cross",
    "The 20-candle EMA moves from at or under the 50-candle EMA to above it.",
    (tf) => [newCondition(tf, { left: ma("EMA", 20), cmp: "crosses_above", right: ma("EMA", 50) })]
  ),
  one(
    "lib-close-ema20",
    "Close crosses above EMA 20",
    "The close moves from at or under its 20-candle EMA to above it.",
    (tf) => [newCondition(tf, { left: indicatorOperand("CLOSE"), cmp: "crosses_above", right: ma("EMA", 20) })]
  ),
  one(
    "lib-ema-9-21",
    "EMA 9 crosses above EMA 21",
    "The fast average moves above the slow one.",
    (tf) => [newCondition(tf, { left: ma("EMA", 9), cmp: "crosses_above", right: ma("EMA", 21) })]
  ),
  one(
    "lib-sma-50-200",
    "SMA 50 crosses above SMA 200",
    "The 50-candle average moves above the 200-candle average.",
    (tf) => [newCondition(tf, { left: ma("SMA", 50), cmp: "crosses_above", right: ma("SMA", 200) })]
  ),
  one(
    "lib-rsi-50",
    "RSI 14 crosses above 50",
    "Momentum moves from at or under 50 to above it.",
    (tf) => [newCondition(tf, { left: indicatorOperand("RSI"), cmp: "crosses_above", right: valueOperand(50) })]
  ),
  one(
    "lib-rsi-30",
    "RSI 14 crosses above 30",
    "RSI leaves the area under 30.",
    (tf) => [newCondition(tf, { left: indicatorOperand("RSI"), cmp: "crosses_above", right: valueOperand(30) })]
  ),
  one(
    "lib-macd",
    "MACD line crosses above its average line",
    "The MACD line moves above its 9-candle average line.",
    (tf) => [newCondition(tf, { left: indicatorOperand("MACD", "line"), cmp: "crosses_above", right: indicatorOperand("MACD", "signal") })]
  ),
  one(
    "lib-stochrsi",
    "Stoch RSI %K crosses above %D under 20",
    "%K moves above %D while %K is under 20.",
    (tf) => [
      newCondition(tf, { left: indicatorOperand("STOCHRSI", "k"), cmp: "crosses_above", right: indicatorOperand("STOCHRSI", "d") }),
      newCondition(tf, { left: indicatorOperand("STOCHRSI", "k"), cmp: "lt", right: valueOperand(20) })
    ]
  ),
  one(
    "lib-supertrend",
    "Close crosses above Supertrend",
    "The close moves above the Supertrend line.",
    (tf) => [newCondition(tf, { left: indicatorOperand("CLOSE"), cmp: "crosses_above", right: indicatorOperand("SUPERTREND", "value") })]
  ),
  one(
    "lib-adx",
    "ADX above 25 with +DI above −DI",
    "A strong direction (ADX over 25) with +DI over −DI.",
    (tf) => [
      newCondition(tf, { left: indicatorOperand("ADX", "adx"), cmp: "gt", right: valueOperand(25) }),
      newCondition(tf, { left: indicatorOperand("ADX", "plusDi"), cmp: "gt", right: indicatorOperand("ADX", "minusDi") })
    ]
  ),
  one(
    "lib-bb-upper",
    "Close above the upper Bollinger band",
    "The close is above the 20-candle upper band (2 standard deviations).",
    (tf) => [newCondition(tf, { left: indicatorOperand("CLOSE"), cmp: "gt", right: indicatorOperand("BB", "upper") })]
  ),
  one(
    "lib-20-high",
    "Close at a 20-candle high",
    "The close is at or above the highest high of the last 20 candles before it.",
    (tf) => [newCondition(tf, { left: indicatorOperand("CLOSE"), cmp: "gte", right: formula("HIGHEST(High, 20)"), offset: 0 })]
  ),
  one(
    "lib-volume-2x",
    "Volume more than twice its 20-candle average",
    "Volume is above 2 × average volume (20).",
    (tf) => [newCondition(tf, { left: indicatorOperand("VOLUME"), cmp: "gt", right: formula("AVG_VOLUME(20) * 2") })]
  ),
  one(
    "lib-3-of-5-up",
    "Close above open in 3 of the last 5 candles",
    "COUNT(Close > Open, 5) is 3 or more.",
    (tf) => [newCondition(tf, { left: formula("COUNT(Close > Open, 5)"), cmp: "gte", right: valueOperand(3) })]
  ),
  one(
    "lib-cmf",
    "Chaikin Money Flow above 0.1",
    "CMF (20) is above 0.1.",
    (tf) => [newCondition(tf, { left: indicatorOperand("CMF"), cmp: "gt", right: valueOperand(0.1) })]
  ),
  one(
    "lib-atr-pct",
    "ATR 14 is more than 3% of the close",
    "ATR(14) / Close × 100 is above 3.",
    (tf) => [newCondition(tf, { left: formula("ATR(14) / Close * 100"), cmp: "gt", right: valueOperand(3) })]
  )
];
function catalogForRules() {
  return {
    indicators: catalogMeta(),
    functions: Object.entries(FUNCTIONS).map(([id, f]) => ({ id, label: f.label, help: f.help })),
    comparators: COMPARATORS.filter((c) => RULE_COMPARATORS.includes(c.id)),
    library: LIBRARY.map((l) => ({ key: l.key, name: l.name, description: l.description }))
  };
}
const MAX_COMBINATIONS = 200;
const MAX_PARAMS = 3;
const MAX_VALUES_PER_PARAM = 25;
const round = (x, step) => {
  const d = Math.max(0, (String(step).split(".")[1] ?? "").length);
  return Number(x.toFixed(d));
};
function niceStep(raw) {
  const steps = [1, 2, 5, 10, 20, 25, 50, 100];
  return steps.reduce((best, s) => Math.abs(s - raw) < Math.abs(best - raw) ? s : best, 1);
}
function walkTree(g, prefix, group, out) {
  const visit = (n) => {
    if (n.type === "group") {
      n.items.forEach(visit);
      return;
    }
    const where = conditionText(n, n.tf);
    const sides = [["left", n.left], ["right", n.right], ["right2", n.right2]];
    for (const [side, op] of sides) {
      if (!op) continue;
      const base = `${prefix}/${n.id}/${side}`;
      if (op.kind === "value" && op.value !== void 0 && Number.isFinite(op.value)) {
        const v = op.value;
        const span = Math.max(Math.abs(v) * 0.5, 5);
        out.push({ key: `${base}/value`, label: `Value ${v} in “${where}”`, group, current: v, min: v - span * 4, max: v + span * 4, step: Math.abs(v) >= 20 ? 5 : 1, integer: false });
      }
      if (op.kind === "indicator") {
        const d = getIndicator(op.id);
        for (const p of d?.params ?? []) {
          const v = op.params?.[p.key] ?? p.default;
          out.push({ key: `${base}/params/${p.key}`, label: `${operandLabel(op)} ${p.label.toLowerCase()} in “${where}”`, group, current: v, min: p.min, max: p.max, step: p.step >= 1 ? niceStep(v / 4) : p.step * 5, integer: p.step >= 1 });
        }
      }
    }
  };
  g.items.forEach(visit);
}
function listTunables(def2) {
  const out = [];
  if (def2.setup.direction !== "SHORT") walkTree(def2.entry.long, "entry.long", "Long entry", out);
  if (def2.setup.direction !== "LONG") walkTree(def2.entry.short, "entry.short", "Short entry", out);
  walkTree(def2.exit.indicatorExitLong, "exit.indicatorExitLong", "Long indicator exit", out);
  walkTree(def2.exit.indicatorExitShort, "exit.indicatorExitShort", "Short indicator exit", out);
  const x = def2.exit;
  const unit = (t) => t === "pct" ? "%" : t === "atr" ? "× ATR" : "₹";
  if (x.stopLoss) out.push({ key: "exit.stopLoss.value", label: `Stop-loss (${unit(x.stopLoss.type)})`, group: "Exits", current: x.stopLoss.value, min: 0.1, max: x.stopLoss.type === "price" ? 1e7 : 50, step: x.stopLoss.type === "pct" ? 0.5 : 0.5, integer: false });
  if (x.target) out.push({ key: "exit.target.value", label: `Target (${unit(x.target.type)})`, group: "Exits", current: x.target.value, min: 0.1, max: x.target.type === "price" ? 1e7 : 100, step: 1, integer: false });
  if (x.trailing) out.push({ key: "exit.trailing.value", label: `Trailing distance (${unit(x.trailing.type)})`, group: "Exits", current: x.trailing.value, min: 0.1, max: 50, step: 0.5, integer: false });
  if (x.maxHoldBars) out.push({ key: "exit.maxHoldBars", label: "Max holding period (bars)", group: "Exits", current: x.maxHoldBars, min: 1, max: 500, step: 5, integer: true });
  return out;
}
function rangeValues(r) {
  if (!(r.step > 0) || !Number.isFinite(r.from) || !Number.isFinite(r.to) || r.to < r.from) return [];
  const out = [];
  for (let v = r.from, k = 0; v <= r.to + 1e-9 && k <= MAX_VALUES_PER_PARAM; v += r.step, k++) out.push(round(v, r.step));
  return out;
}
function combinationCount(ranges) {
  return ranges.reduce((a, r) => a * Math.max(0, rangeValues(r).length), ranges.length ? 1 : 0);
}
function validateConfig(cfg, tunables) {
  const errs = [];
  if (!cfg.ranges.length) errs.push("Pick at least one parameter to vary.");
  if (cfg.ranges.length > MAX_PARAMS) errs.push(`Pick at most ${MAX_PARAMS} parameters.`);
  for (const r of cfg.ranges) {
    const t = tunables.find((x) => x.key === r.key);
    if (!t) {
      errs.push("A selected parameter no longer exists in this version.");
      continue;
    }
    const vals = rangeValues(r);
    if (!vals.length) errs.push(`${t.label}: “to” must be at or above “from”, with a step above 0.`);
    if (vals.length > MAX_VALUES_PER_PARAM) errs.push(`${t.label}: at most ${MAX_VALUES_PER_PARAM} values per parameter.`);
    if (vals.some((v) => v < t.min || v > t.max)) errs.push(`${t.label}: values must stay between ${t.min} and ${t.max}.`);
    if (t.integer && vals.some((v) => !Number.isInteger(v))) errs.push(`${t.label}: use whole numbers.`);
  }
  const n = combinationCount(cfg.ranges);
  if (n > MAX_COMBINATIONS) errs.push(`${n} combinations is above the limit of ${MAX_COMBINATIONS}. Narrow a range or use a larger step.`);
  if (cfg.mode === "split" && (cfg.splitPct < 50 || cfg.splitPct > 90)) errs.push("In-sample share must be 50–90%.");
  if (cfg.mode === "walkforward" && (cfg.windows < 2 || cfg.windows > 6)) errs.push("Walk-forward needs 2–6 windows.");
  if (cfg.mode === "walkforward" && n * cfg.windows > 600) errs.push(`Walk-forward would run ${n * cfg.windows} backtests; keep combinations × windows at 600 or less.`);
  return errs;
}
function applyValues(def2, values) {
  const d = JSON.parse(JSON.stringify(def2));
  for (const [key, v] of Object.entries(values)) {
    if (key === "exit.stopLoss.value" && d.exit.stopLoss) d.exit.stopLoss.value = v;
    else if (key === "exit.target.value" && d.exit.target) d.exit.target.value = v;
    else if (key === "exit.trailing.value" && d.exit.trailing) d.exit.trailing.value = v;
    else if (key === "exit.maxHoldBars") d.exit.maxHoldBars = Math.round(v);
    else {
      const [root, nodeId, side, field, param] = key.split("/");
      const tree = root === "entry.long" ? d.entry.long : root === "entry.short" ? d.entry.short : root === "exit.indicatorExitLong" ? d.exit.indicatorExitLong : d.exit.indicatorExitShort;
      const find = (g) => {
        for (const it of g.items) {
          if (it.id === nodeId) return it;
          if (it.type === "group") {
            const r = find(it);
            if (r) return r;
          }
        }
        return void 0;
      };
      const node = find(tree);
      if (!node || node.type !== "condition") continue;
      const op = node[side];
      if (!op) continue;
      if (field === "value") op.value = v;
      else if (field === "params" && param) op.params = { ...op.params ?? {}, [param]: v };
    }
  }
  return d;
}
const pick = (m) => ({
  trades: m.trades,
  returnPct: m.totalReturnPct,
  profitFactor: m.profitFactor,
  winRatePct: m.winRatePct,
  maxDrawdownPct: m.maxDrawdownPct,
  expectancy: m.expectancy
});
function splitRange(from, to, pct) {
  const a = isoToTs(from);
  const b = isoToTs(to);
  const cut = a + Math.round((b - a) * pct / 100 / DAY_MS) * DAY_MS;
  return { is: { from, to: tsToIso(cut) }, oos: { from: tsToIso(cut + DAY_MS), to } };
}
function anchoredWindows(from, to, k) {
  const a = isoToTs(from);
  const b = isoToTs(to);
  const part = Math.floor((b - a) / DAY_MS / (k + 1));
  const at = (i) => a + i * part * DAY_MS;
  return Array.from({ length: k }, (_, i) => ({
    trainFrom: from,
    trainTo: tsToIso(at(i + 1) - DAY_MS),
    testFrom: tsToIso(at(i + 1)),
    testTo: i === k - 1 ? to : tsToIso(at(i + 2) - DAY_MS)
  }));
}
function cartesian(ranges) {
  let out = [{}];
  for (const r of ranges) {
    const vals = rangeValues(r);
    out = out.flatMap((o) => vals.map((v) => ({ ...o, [r.key]: v })));
  }
  return out;
}
const annualise = (retPct, from, to) => {
  const years = Math.max(1 / 52, (isoToTs(to) - isoToTs(from)) / DAY_MS / 365);
  return (Math.pow(1 + retPct / 100, 1 / years) - 1) * 100;
};
function rankScores(rows, isR, oosR) {
  const rankBy = (val, asc) => {
    const sorted = [...rows].sort((x, y) => asc ? val(x) - val(y) : val(y) - val(x));
    const m = /* @__PURE__ */ new Map();
    sorted.forEach((r, i) => m.set(r.id, i + 1));
    return m;
  };
  const a = rankBy((r) => r.oos.returnPct, false);
  const b = rankBy((r) => r.oos.profitFactor ?? 0, false);
  const c = rankBy((r) => r.oos.maxDrawdownPct, true);
  const d = rankBy((r) => Math.abs(annualise(r.is.returnPct, isR.from, isR.to) - annualise(r.oos.returnPct, oosR.from, oosR.to)), true);
  for (const r of rows) r.score = (a.get(r.id) + b.get(r.id) + c.get(r.id) + d.get(r.id)) / 4;
}
async function runOptimization(input) {
  const { definition, settings, data, calendar, config } = input;
  const cache2 = /* @__PURE__ */ new Map();
  const combos = cartesian(config.ranges);
  const current = Object.fromEntries(config.ranges.map((r) => [r.key, input.tunables.find((t) => t.key === r.key)?.current ?? NaN]));
  const isOriginal = (v) => Object.entries(v).every(([k, x]) => Math.abs(x - current[k]) < 1e-9);
  const run = async (values, from, to) => {
    if (input.isCancelled?.()) throw new Error("Optimisation cancelled");
    const out = await runBacktest({ definition: applyValues(definition, values), versionNo: 0, settings, data, calendar, from, to, contextCache: cache2 });
    return pick(out.metrics);
  };
  const total = config.mode === "split" ? combos.length * 2 : combos.length * config.windows + config.windows;
  let done = 0;
  const tick = async () => {
    done++;
    input.onProgress?.(Math.min(99, Math.round(done / total * 100)));
    if (done % 4 === 0 && input.yieldFn) await input.yieldFn();
  };
  const { is, oos } = splitRange(input.from, input.to, config.mode === "split" ? config.splitPct : 100 * (1 - 1 / (config.windows + 1)));
  const rows = [];
  const windows = [];
  if (config.mode === "split") {
    for (let k = 0; k < combos.length; k++) {
      const v = combos[k];
      const a = await run(v, is.from, is.to);
      await tick();
      const b = await run(v, oos.from, oos.to);
      await tick();
      rows.push({ id: k, values: v, is: a, oos: b, score: 0, flags: [], isOriginal: isOriginal(v) });
    }
  } else {
    const wins = anchoredWindows(input.from, input.to, config.windows);
    const lastTrain = [];
    for (let w = 0; w < wins.length; w++) {
      const win = wins[w];
      const trained = [];
      for (let k = 0; k < combos.length; k++) {
        trained.push({ v: combos[k], m: await run(combos[k], win.trainFrom, win.trainTo), id: k });
        await tick();
      }
      const eligible = trained.filter((t) => t.m.trades >= config.minTrades);
      const pool = eligible.length ? eligible : trained;
      const best = [...pool].sort((x, y) => y.m.returnPct - y.m.maxDrawdownPct * 0.5 - (x.m.returnPct - x.m.maxDrawdownPct * 0.5) || x.id - y.id)[0];
      const test = await run(best.v, win.testFrom, win.testTo);
      await tick();
      windows.push({ index: w + 1, ...win, chosen: best.v, train: best.m, test });
      if (w === wins.length - 1) for (const t of trained) lastTrain.push({ id: t.id, values: t.v, is: t.m, oos: t.m, score: 0, flags: [], isOriginal: isOriginal(t.v) });
    }
    const last = wins[wins.length - 1];
    for (const r of lastTrain) {
      r.oos = await run(r.values, last.testFrom, last.testTo);
      rows.push(r);
    }
  }
  const isR = config.mode === "split" ? is : { from: input.from, to: windows[windows.length - 1]?.trainTo ?? input.to };
  const oosR = config.mode === "split" ? oos : { from: windows[windows.length - 1]?.testFrom ?? input.from, to: input.to };
  for (const r of rows) {
    if (r.is.trades < config.minTrades || r.oos.trades < Math.max(1, Math.floor(config.minTrades / 3))) r.flags.push("small_sample");
    const isAnn = annualise(r.is.returnPct, isR.from, isR.to);
    const oosAnn = annualise(r.oos.returnPct, oosR.from, oosR.to);
    if (isAnn > 0 && oosAnn < isAnn * 0.5) r.flags.push("overfit");
    if (r.oos.returnPct < 0) r.flags.push("losing_oos");
  }
  rankScores(rows, isR, oosR);
  let wfReturn = null;
  let wfEff = null;
  if (windows.length) {
    wfReturn = (windows.reduce((a, w) => a * (1 + (w.test?.returnPct ?? 0) / 100), 1) - 1) * 100;
    const trainAnn = windows.reduce((a, w) => a + annualise(w.train?.returnPct ?? 0, w.trainFrom, w.trainTo), 0) / windows.length;
    const testAnn = windows.reduce((a, w) => a + annualise(w.test?.returnPct ?? 0, w.testFrom, w.testTo), 0) / windows.length;
    wfEff = trainAnn !== 0 ? testAnn / trainAnn : null;
  }
  input.onProgress?.(100);
  return {
    combos: rows,
    windows,
    isRange: isR,
    oosRange: oosR,
    summary: {
      combinations: combos.length,
      flaggedOverfit: rows.filter((r) => r.flags.includes("overfit")).length,
      flaggedSmall: rows.filter((r) => r.flags.includes("small_sample")).length,
      walkForwardReturnPct: wfReturn,
      walkForwardEfficiency: wfEff
    }
  };
}
const MAX_SIGNALS = 400;
const MAX_LOG = 500;
function availability(def2) {
  const out = [];
  const err2 = (message, path) => out.push({ code: "V27", level: "error", message, path });
  if (!segmentAvailable(def2.setup.segment)) err2("Only NSE Equity has price data so far.", "setup.segment");
  if (!timeframeAvailable(def2.setup.timeframe)) err2(`There is no ${TIMEFRAME_LABEL[def2.setup.timeframe] ?? def2.setup.timeframe} price data yet. Choose Daily or Weekly.`, "setup.timeframe");
  if (!styleAvailable(def2.setup.style)) err2("Intraday strategies need intraday prices, which are not available yet.", "setup.style");
  return out;
}
function check(r) {
  const def2 = r.definition;
  const messages = [...r.meta ? validateMeta(r.meta) : [], ...validateDefinition(def2), ...availability(def2)];
  const tunables = listTunables(def2);
  return {
    messages,
    settingsMessages: r.settings ? validateSettings(r.settings, def2) : [],
    configErrors: r.config ? validateConfig(r.config, tunables) : [],
    combinations: r.config ? combinationCount(r.config.ranges) : 0,
    lookbackBars: Math.max(...[def2.entry.long, def2.entry.short, def2.exit.indicatorExitLong, def2.exit.indicatorExitShort].map(treeLookback)),
    tunables
  };
}
async function job(r, daily, progress) {
  const def2 = r.definition;
  const days = new Set((r.sessions ?? []).map(isoToTs));
  const calendar = { name: "Exchange sessions", isTradingDay: (t) => days.has(t) };
  const data = new Map([...daily].map(([s, c]) => [s, strategyCandles(c, def2.setup.timeframe, calendar)]));
  const base = { definition: def2, settings: r.settings, data, calendar, from: r.from, to: r.to };
  if (r.op === "optimize") {
    return runOptimization({ ...base, config: r.config, tunables: listTunables(def2), onProgress: progress });
  }
  const paper = r.op === "paper";
  const out = await runBacktest({ ...base, versionNo: r.versionNo ?? 1, onProgress: progress, closeAtEnd: !paper, collectSignals: paper });
  if (!paper) return { trades: out.trades, equity: out.equity, metrics: out.metrics, warnings: out.warnings, log: out.log.slice(0, MAX_LOG) };
  return {
    trades: out.trades,
    equity: out.equity,
    openPositions: out.openPositions,
    pendingOrders: out.pendingOrders,
    signals: [...out.signals].reverse().slice(0, MAX_SIGNALS),
    metrics: computeMetrics(out.trades, out.equity, r.settings.capital, isoToTs(r.from), isoToTs(r.to))
  };
}
const write = (x) => new Promise((done) => {
  process.stdout.write(`${JSON.stringify(x)}
`, () => done());
});
async function main() {
  let request = null;
  const daily = /* @__PURE__ */ new Map();
  for await (const line of createInterface({ input: process.stdin, crlfDelay: Infinity })) {
    if (!line) continue;
    const x = JSON.parse(line);
    if (!request) {
      request = x;
      continue;
    }
    const [symbol, v] = x;
    const candles = [];
    for (let i = 0; i < v.length; i += 6) candles.push({ t: v[i], o: v[i + 1], h: v[i + 2], l: v[i + 3], c: v[i + 4], v: v[i + 5] });
    daily.set(symbol, candles);
  }
  if (!request) throw new Error("No request.");
  const sessions = new Set((request.sessions ?? []).map(isoToTs));
  const calendar = { name: "Exchange sessions", isTradingDay: (t) => sessions.size ? sessions.has(t) : ![0, 6].includes(new Date(t).getUTCDay()) };
  const limits = { ...DEFAULT_LIMITS, ...request.limits ?? {} };
  switch (request.op) {
    case "catalog":
      return catalogMeta();
    case "rule_catalog":
      return catalogForRules();
    case "rule_check": {
      assertRuleShape(request.rule);
      const tf = request.baseTf ?? request.rule.timeframe;
      const rule = withoutClauses(request.rule, request.ignore ?? []);
      return { problems: checkRule(rule, tf, limits), text: ruleText(rule, tf) };
    }
    case "scan": {
      assertRuleShape(request.rule);
      const tf = request.baseTf ?? request.rule.timeframe;
      const partial = new Set(request.partial ?? []);
      const data = /* @__PURE__ */ new Map();
      const extras = /* @__PURE__ */ new Map();
      for (const [name, c] of daily) {
        const at = name.lastIndexOf("@");
        const closed = closedCandles(c, partial.has(name));
        if (at < 0) {
          data.set(name, closed);
          continue;
        }
        const sym = name.slice(0, at), xtf = name.slice(at + 1);
        if (!isTimeframe(xtf)) continue;
        if (!extras.has(sym)) extras.set(sym, /* @__PURE__ */ new Map());
        extras.get(sym).set(xtf, closed);
      }
      const rule = withoutClauses(request.rule, request.ignore ?? []);
      return { rows: scanSymbols(rule, data, tf, calendar, limits, extras), text: ruleText(rule, tf) };
    }
    case "backtest": {
      assertRuleShape(request.rule);
      const tf = request.baseTf ?? request.rule.timeframe;
      const partial = new Set(request.partial ?? []);
      const data = /* @__PURE__ */ new Map();
      const extras = /* @__PURE__ */ new Map();
      for (const [name, c] of daily) {
        const at = name.lastIndexOf("@");
        const closed = closedCandles(c, partial.has(name));
        if (at < 0) {
          data.set(name, closed);
          continue;
        }
        const sym = name.slice(0, at), xtf = name.slice(at + 1);
        if (!isTimeframe(xtf)) continue;
        if (!extras.has(sym)) extras.set(sym, /* @__PURE__ */ new Map());
        extras.get(sym).set(xtf, closed);
      }
      const rule = withoutClauses(request.rule, request.ignore ?? []);
      const from = Number(request.fromMs), to = Number(request.toMs);
      if (!Number.isFinite(from) || !Number.isFinite(to) || from > to) throw new RuleError("Choose a start date on or before the end date.");
      return { rows: backtestSymbols(rule, data, tf, calendar, from, to, limits, extras), text: ruleText(rule, tf) };
    }
    case "check":
      return check(request);
    case "variant":
      return applyValues(request.definition, request.values ?? {});
    default: {
      let last = 0;
      return job(request, daily, (p) => {
        if (p > last) {
          last = p;
          void write({ progress: p });
        }
      });
    }
  }
}
main().then((ok) => write({ ok })).catch((e) => write({ error: e instanceof Error ? e.message : String(e) }));
