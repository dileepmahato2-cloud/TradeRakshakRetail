// Indicator engine (LLD module core.indicators).
// One definition per indicator; compute() returns every output series for a symbol.
// All computations are causal (see series.ts).

import type { Candle } from '../types/backtest';
import type { IndicatorCategory, IndicatorMeta, OutputDef, ParamDef } from '../types/catalog';
import {
  ema, highest, lag, lowest, nanSeries, rma, rollingSum, sma, stdev, wma, zip, type Series,
} from './series';

export interface OHLCV { t: number[]; o: Series; h: Series; l: Series; c: Series; v: Series }

export const toOHLCV = (candles: Candle[]): OHLCV => ({
  t: candles.map((x) => x.t),
  o: candles.map((x) => x.o),
  h: candles.map((x) => x.h),
  l: candles.map((x) => x.l),
  c: candles.map((x) => x.c),
  v: candles.map((x) => x.v),
});

type Params = Record<string, number>;
type Outputs = Record<string, Series>;

export interface IndicatorDef extends IndicatorMeta {
  /** Bars needed before the first valid value. */
  lookback: (p: Params) => number;
  compute: (s: OHLCV, p: Params) => Outputs;
}

const P = (key: string, label: string, def: number, min: number, max: number, step = 1): ParamDef =>
  ({ key, label, default: def, min, max, step });
const O = (key: string, label: string): OutputDef => ({ key, label });
const PERIOD = (def: number, min = 1, max = 500) => P('period', 'Period', def, min, max);

const trueRange = (s: OHLCV): Series =>
  s.c.map((_, i) => (i === 0 ? s.h[0] - s.l[0]
    : Math.max(s.h[i] - s.l[i], Math.abs(s.h[i] - s.c[i - 1]), Math.abs(s.l[i] - s.c[i - 1]))));

export const atrSeries = (s: OHLCV, n: number): Series => rma(trueRange(s), n);

function rsiSeries(src: Series, n: number): Series {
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

function stochOf(src: Series, hi: Series, lo: Series, n: number): Series {
  const hh = highest(hi, n);
  const ll = lowest(lo, n);
  return src.map((v, i) => {
    const range = hh[i] - ll[i];
    if (Number.isNaN(range)) return NaN;
    return range === 0 ? 50 : (100 * (v - ll[i])) / range;
  });
}

function def(
  id: string, name: string, short: string, category: IndicatorCategory, description: string,
  outputs: OutputDef[], params: ParamDef[], lookback: (p: Params) => number,
  compute: (s: OHLCV, p: Params) => Outputs, intradayOnly = false,
): IndicatorDef {
  return { id, name, short, category, description, outputs, params, lookback, compute, intradayOnly };
}

const V = [O('value', 'Value')];

/** "of Close" first, as every saved rule reads it; then the other prices the same average can be read on. */
const SRC = [O('value', 'of Close'), O('open', 'of Open'), O('high', 'of High'), O('low', 'of Low'), O('volume', 'of Volume')];
const bySource = (f: (x: Series, n: number) => Series) => (s: OHLCV, p: Params): Outputs =>
  ({ value: f(s.c, p.period), open: f(s.o, p.period), high: f(s.h, p.period), low: f(s.l, p.period), volume: f(s.v, p.period) });
const sourced = (d: IndicatorDef): IndicatorDef => ({ ...d, sourceOutputs: true });

export const INDICATORS: IndicatorDef[] = [
  // ---- Price & candle fields
  def('OPEN', 'Open', 'Open', 'Price & candle', 'Candle open price.', V, [], () => 0, (s) => ({ value: s.o })),
  def('HIGH', 'High', 'High', 'Price & candle', 'Candle high price.', V, [], () => 0, (s) => ({ value: s.h })),
  def('LOW', 'Low', 'Low', 'Price & candle', 'Candle low price.', V, [], () => 0, (s) => ({ value: s.l })),
  def('CLOSE', 'Close', 'Close', 'Price & candle', 'Candle close price.', V, [], () => 0, (s) => ({ value: s.c })),
  def('VOLUME', 'Volume', 'Volume', 'Volume', 'Traded volume of the candle.', V, [], () => 0, (s) => ({ value: s.v })),
  def('PREV_CLOSE', 'Previous close', 'Prev Close', 'Price & candle', 'Close of the previous candle.', V, [], () => 1,
    (s) => ({ value: lag(s.c, 1) })),
  def('TYPICAL', 'Typical price', 'Typical', 'Price & candle', '(High + Low + Close) / 3.', V, [], () => 0,
    (s) => ({ value: s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3) })),
  def('CHANGE_PCT', 'Percentage change', '% Change', 'Price & candle', 'Close vs previous close, in %.', V, [], () => 1,
    (s) => ({ value: s.c.map((c, i) => (i === 0 ? NaN : ((c - s.c[i - 1]) / s.c[i - 1]) * 100)) })),
  def('BODY_PCT', 'Candle body %', 'Body %', 'Price & candle', '|Close − Open| as % of the candle range.', V, [], () => 0,
    (s) => ({ value: s.c.map((c, i) => { const r = s.h[i] - s.l[i]; return r === 0 ? 0 : (Math.abs(c - s.o[i]) / r) * 100; }) })),
  def('UPPER_WICK_PCT', 'Upper wick %', 'Upper wick %', 'Price & candle', 'Upper shadow as % of the candle range.', V, [], () => 0,
    (s) => ({ value: s.c.map((c, i) => { const r = s.h[i] - s.l[i]; return r === 0 ? 0 : ((s.h[i] - Math.max(c, s.o[i])) / r) * 100; }) })),
  def('LOWER_WICK_PCT', 'Lower wick %', 'Lower wick %', 'Price & candle', 'Lower shadow as % of the candle range.', V, [], () => 0,
    (s) => ({ value: s.c.map((c, i) => { const r = s.h[i] - s.l[i]; return r === 0 ? 0 : ((Math.min(c, s.o[i]) - s.l[i]) / r) * 100; }) })),

  def('HA', 'Heikin-Ashi candle', 'HA', 'Price & candle', 'Smoothed candle: close = (O+H+L+C)/4, open = average of the previous HA open and close.',
    [O('close', 'Close'), O('open', 'Open'), O('high', 'High'), O('low', 'Low')], [], () => 10, (s) => {
      const close = s.c.map((c, i) => (s.o[i] + s.h[i] + s.l[i] + c) / 4);
      const open: number[] = [];
      for (let i = 0; i < close.length; i++) open.push(i === 0 ? (s.o[0] + s.c[0]) / 2 : (open[i - 1] + close[i - 1]) / 2);
      return { close, open, high: s.h.map((h, i) => Math.max(h, open[i], close[i])), low: s.l.map((l, i) => Math.min(l, open[i], close[i])) };
    }),

  // ---- Moving averages
  sourced(def('SMA', 'Simple moving average', 'SMA', 'Moving averages', 'Average over the period, of the close unless another price is chosen.', SRC, [PERIOD(20)],
    (p) => p.period, bySource(sma))),
  sourced(def('EMA', 'Exponential moving average', 'EMA', 'Moving averages', 'Weighted toward recent values; of the close unless another price is chosen.', SRC, [PERIOD(20)],
    (p) => p.period, bySource(ema))),
  sourced(def('WMA', 'Weighted moving average', 'WMA', 'Moving averages', 'Linearly weighted average; of the close unless another price is chosen.', SRC, [PERIOD(20)],
    (p) => p.period, bySource(wma))),
  def('VWMA', 'Volume-weighted moving average', 'VWMA', 'Moving averages', 'Average close weighted by volume.', V, [PERIOD(20)],
    (p) => p.period, (s, p) => {
      const pv = rollingSum(zip(s.c, s.v, (c, v) => c * v), p.period);
      const vv = rollingSum(s.v, p.period);
      return { value: zip(pv, vv, (a, b) => (b === 0 ? NaN : a / b)) };
    }),
  def('HMA', 'Hull moving average', 'HMA', 'Moving averages', 'Low-lag average: WMA(2·WMA(n/2) − WMA(n), √n).', V, [PERIOD(20, 2)],
    (p) => p.period + Math.floor(Math.sqrt(p.period)), (s, p) => {
      const half = wma(s.c, Math.max(1, Math.floor(p.period / 2)));
      const full = wma(s.c, p.period);
      return { value: wma(zip(half, full, (a, b) => 2 * a - b), Math.max(1, Math.floor(Math.sqrt(p.period)))) };
    }),

  sourced(def('TMA', 'Triangular moving average', 'TMA', 'Moving averages', 'An average of an average: SMA(SMA(price, ⌈n/2⌉), ⌊n/2⌋+1), of the close unless another price is chosen.', SRC, [PERIOD(20, 2)],
    (p) => p.period + 1, bySource((x, n) => sma(sma(x, Math.ceil(n / 2)), Math.floor(n / 2) + 1)))),

  // ---- Momentum
  def('WILLR', 'Williams %R', 'Williams %R', 'Momentum', 'Close against the highest high and lowest low of the period, from -100 to 0.', V, [PERIOD(14, 2, 200)],
    (p) => p.period, (s, p) => {
      const hh = highest(s.h, p.period), ll = lowest(s.l, p.period);
      return { value: s.c.map((c, i) => { const r = hh[i] - ll[i]; return Number.isNaN(r) ? NaN : r === 0 ? -50 : (-100 * (hh[i] - c)) / r; }) };
    }),
  def('RSI', 'Relative Strength Index', 'RSI', 'Momentum', 'Wilder RSI, 0–100.', V, [PERIOD(14, 2, 200)],
    (p) => p.period + 1, (s, p) => ({ value: rsiSeries(s.c, p.period) })),
  def('STOCH', 'Slow stochastic', 'Stoch', 'Momentum', 'Close vs high–low range, smoothed (slow %K = fast %K averaged).',
    [O('k', '%K'), O('d', '%D')], [P('k', '%K length', 14, 1, 200), P('smooth', '%K smoothing', 3, 1, 50), P('d', '%D length', 3, 1, 50)],
    (p) => p.k + p.smooth + p.d, (s, p) => {
      const k = sma(stochOf(s.c, s.h, s.l, p.k), p.smooth);
      return { k, d: sma(k, p.d) };
    }),
  // Fast stochastic: %K is the raw reading (no smoothing), %D its average. TA-Lib STOCHF(k, d, SMA).
  def('STOCH_FAST', 'Fast stochastic', 'Fast Stoch', 'Momentum', 'Close vs high–low range, unsmoothed %K and its %D average.',
    [O('k', '%K'), O('d', '%D')], [P('k', '%K length', 14, 1, 200), P('d', '%D length', 3, 1, 50)],
    (p) => p.k + p.d, (s, p) => {
      const k = stochOf(s.c, s.h, s.l, p.k);
      return { k, d: sma(k, p.d) };
    }),
  def('STOCHRSI', 'Stochastic RSI', 'Stoch RSI', 'Momentum', 'Stochastic applied to RSI.',
    [O('k', '%K'), O('d', '%D')],
    [P('rsi', 'RSI length', 14, 2, 200), P('stoch', 'Stoch length', 14, 1, 200), P('k', '%K smoothing', 3, 1, 50), P('d', '%D smoothing', 3, 1, 50)],
    (p) => p.rsi + p.stoch + p.k + p.d, (s, p) => {
      const r = rsiSeries(s.c, p.rsi);
      const k = sma(stochOf(r, r, r, p.stoch), p.k);
      return { k, d: sma(k, p.d) };
    }),
  def('CCI', 'Commodity Channel Index', 'CCI', 'Momentum', 'Deviation of typical price from its average.', V, [PERIOD(20, 2)],
    (p) => p.period, (s, p) => {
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
    }),
  def('ROC', 'Rate of change', 'ROC', 'Momentum', '% change of close over n bars.', V, [PERIOD(12)],
    (p) => p.period, (s, p) => ({ value: zip(s.c, lag(s.c, p.period), (c, b) => ((c - b) / b) * 100) })),
  def('MOM', 'Momentum', 'Momentum', 'Momentum', 'Close minus close n bars ago.', V, [PERIOD(10)],
    (p) => p.period, (s, p) => ({ value: zip(s.c, lag(s.c, p.period), (c, b) => c - b) })),

  // ---- Trend
  def('MACD', 'MACD', 'MACD', 'Trend', 'EMA(fast) − EMA(slow), with its average line (an EMA of the MACD line).',
    // The key "signal" is kept so saved strategies load; only the shown name changed (education wording).
    [O('line', 'MACD line'), O('signal', 'Average line'), O('hist', 'Histogram')],
    [P('fast', 'Fast', 12, 1, 200), P('slow', 'Slow', 26, 2, 400), P('signal', 'Average', 9, 1, 100)],
    (p) => p.slow + p.signal, (s, p) => {
      const line = zip(ema(s.c, p.fast), ema(s.c, p.slow), (a, b) => a - b);
      const signal = ema(line, p.signal);
      return { line, signal, hist: zip(line, signal, (a, b) => a - b) };
    }),
  def('ADX', 'Average Directional Index', 'ADX', 'Trend', 'Trend strength with +DI / −DI.',
    [O('adx', 'ADX'), O('plusDi', '+DI'), O('minusDi', '−DI')], [PERIOD(14, 2, 200)],
    (p) => p.period * 2, (s, p) => {
      const n = s.c.length;
      const pdm = nanSeries(n); const mdm = nanSeries(n);
      for (let i = 1; i < n; i++) {
        const up = s.h[i] - s.h[i - 1]; const dn = s.l[i - 1] - s.l[i];
        pdm[i] = up > dn && up > 0 ? up : 0;
        mdm[i] = dn > up && dn > 0 ? dn : 0;
      }
      const tr = trueRange(s); tr[0] = NaN;
      const atr = rma(tr, p.period);
      const plusDi = zip(rma(pdm, p.period), atr, (a, b) => (b === 0 ? 0 : (100 * a) / b));
      const minusDi = zip(rma(mdm, p.period), atr, (a, b) => (b === 0 ? 0 : (100 * a) / b));
      const dx = zip(plusDi, minusDi, (a, b) => (a + b === 0 ? 0 : (100 * Math.abs(a - b)) / (a + b)));
      return { adx: rma(dx, p.period), plusDi, minusDi };
    }),
  def('SUPERTREND', 'Supertrend', 'Supertrend', 'Trend', 'ATR trailing band; direction +1 up, −1 down.',
    [O('value', 'Line'), O('direction', 'Direction')], [P('period', 'ATR period', 10, 1, 200), P('mult', 'Multiplier', 3, 0.5, 10, 0.5)],
    (p) => p.period, (s, p) => {
      const n = s.c.length;
      const atr = atrSeries(s, p.period);
      const value = nanSeries(n); const direction = nanSeries(n);
      let fu = NaN; let fl = NaN; let dir = 1;
      for (let i = 0; i < n; i++) {
        if (Number.isNaN(atr[i])) continue;
        const mid = (s.h[i] + s.l[i]) / 2;
        const bu = mid + p.mult * atr[i]; const bl = mid - p.mult * atr[i];
        const pc = i > 0 ? s.c[i - 1] : s.c[i];
        fu = Number.isNaN(fu) || bu < fu || pc > fu ? bu : fu;
        fl = Number.isNaN(fl) || bl > fl || pc < fl ? bl : fl;
        if (dir === 1 && s.c[i] < fl) dir = -1;
        else if (dir === -1 && s.c[i] > fu) dir = 1;
        value[i] = dir === 1 ? fl : fu;
        direction[i] = dir;
      }
      return { value, direction };
    }),
  def('AROON', 'Aroon', 'Aroon', 'Trend', 'Bars since the period high / low, 0–100.',
    [O('up', 'Aroon up'), O('down', 'Aroon down')], [PERIOD(25, 2, 200)],
    (p) => p.period + 1, (s, p) => {
      const n = s.c.length; const up = nanSeries(n); const down = nanSeries(n);
      for (let i = p.period; i < n; i++) {
        let hi = -Infinity; let lo = Infinity; let hiAgo = 0; let loAgo = 0;
        for (let k = 0; k <= p.period; k++) {
          if (s.h[i - k] > hi) { hi = s.h[i - k]; hiAgo = k; }
          if (s.l[i - k] < lo) { lo = s.l[i - k]; loAgo = k; }
        }
        up[i] = (100 * (p.period - hiAgo)) / p.period;
        down[i] = (100 * (p.period - loAgo)) / p.period;
      }
      return { up, down };
    }),
  def('PSAR', 'Parabolic SAR', 'PSAR', 'Trend', 'Stop-and-reverse trailing points.', V,
    [P('step', 'Step', 0.02, 0.001, 0.2, 0.001), P('max', 'Maximum', 0.2, 0.01, 1, 0.01)],
    () => 2, (s, p) => {
      // TA-Lib's SAR, step for step (checked against its values in tests/indicators-reference.test.ts).
      // The start direction comes from the first two candles' directional move, and on a reversal the
      // new SAR is held beyond this and the previous candle's range: without that hold the SAR on a
      // reversal day could sit inside the candle that reversed it.
      const n = s.c.length; const out = nanSeries(n);
      if (n < 2) return { value: out };
      const diffP = s.h[1] - s.h[0]; const diffM = s.l[0] - s.l[1];
      let up = !(diffM > 0 && diffM > diffP);
      let sar = up ? s.l[0] : s.h[0]; let ep = up ? s.h[1] : s.l[1]; let af = p.step;
      let newLow = s.l[1]; let newHigh = s.h[1];
      for (let i = 1; i < n; i++) {
        const prevLow = newLow; const prevHigh = newHigh;
        newLow = s.l[i]; newHigh = s.h[i];
        if (up) {
          if (newLow <= sar) {
            up = false; sar = Math.max(ep, prevHigh, newHigh); out[i] = sar;
            af = p.step; ep = newLow;
            sar = Math.max(sar + af * (ep - sar), prevHigh, newHigh);
          } else {
            out[i] = sar;
            if (newHigh > ep) { ep = newHigh; af = Math.min(af + p.step, p.max); }
            sar = Math.min(sar + af * (ep - sar), prevLow, newLow);
          }
        } else if (newHigh >= sar) {
          up = true; sar = Math.min(ep, prevLow, newLow); out[i] = sar;
          af = p.step; ep = newHigh;
          sar = Math.min(sar + af * (ep - sar), prevLow, newLow);
        } else {
          out[i] = sar;
          if (newLow < ep) { ep = newLow; af = Math.min(af + p.step, p.max); }
          sar = Math.max(sar + af * (ep - sar), prevHigh, newHigh);
        }
      }
      return { value: out };
    }),

  // ---- Volatility
  def('ATR', 'Average True Range', 'ATR', 'Volatility', 'Wilder-smoothed true range.', V, [PERIOD(14)],
    (p) => p.period, (s, p) => ({ value: atrSeries(s, p.period) })),
  def('BB', 'Bollinger Bands', 'BB', 'Volatility', 'SMA ± k standard deviations.',
    [O('upper', 'Upper'), O('middle', 'Middle'), O('lower', 'Lower')],
    [PERIOD(20, 2), P('mult', 'Std dev multiplier', 2, 0.5, 5, 0.1)],
    (p) => p.period, (s, p) => {
      const middle = sma(s.c, p.period); const sd = stdev(s.c, p.period);
      return { upper: zip(middle, sd, (m, d) => m + p.mult * d), middle, lower: zip(middle, sd, (m, d) => m - p.mult * d) };
    }),
  def('STDDEV', 'Standard deviation', 'StdDev', 'Volatility', 'Population std dev of close.', V, [PERIOD(20, 2)],
    (p) => p.period, (s, p) => ({ value: stdev(s.c, p.period) })),
  def('DONCHIAN', 'Donchian Channels', 'Donchian', 'Volatility', 'Highest high / lowest low over the period.',
    [O('upper', 'Upper'), O('middle', 'Middle'), O('lower', 'Lower')], [PERIOD(20)],
    (p) => p.period, (s, p) => {
      const upper = highest(s.h, p.period); const lower = lowest(s.l, p.period);
      return { upper, middle: zip(upper, lower, (a, b) => (a + b) / 2), lower };
    }),

  // ---- Volume
  // Max / Min over the last N candles of the clause's timeframe, the current candle included (Chartink's
  // Max(N, High)). The value read is the output: "Max(20) of High". TA-Lib MAX / MIN.
  def('MAX_N', 'Max over N days', 'Max', 'Price & candle', 'Highest value of the last N candles, this candle included.',
    [O('high', 'of High'), O('close', 'of Close'), O('low', 'of Low'), O('open', 'of Open'), O('volume', 'of Volume')], [PERIOD(20, 1, 500)],
    (p) => p.period - 1, (s, p) => ({ high: highest(s.h, p.period), close: highest(s.c, p.period), low: highest(s.l, p.period), open: highest(s.o, p.period), volume: highest(s.v, p.period) })),
  def('MIN_N', 'Min over N days', 'Min', 'Price & candle', 'Lowest value of the last N candles, this candle included.',
    [O('high', 'of High'), O('close', 'of Close'), O('low', 'of Low'), O('open', 'of Open'), O('volume', 'of Volume')], [PERIOD(20, 1, 500)],
    (p) => p.period - 1, (s, p) => ({ high: lowest(s.h, p.period), close: lowest(s.c, p.period), low: lowest(s.l, p.period), open: lowest(s.o, p.period), volume: lowest(s.v, p.period) })),
  def('AVG_VOLUME', 'Average volume', 'Avg Volume', 'Volume', 'SMA of volume.', V, [PERIOD(20)],
    (p) => p.period, (s, p) => ({ value: sma(s.v, p.period) })),
  def('VWAP', 'VWAP (session)', 'VWAP', 'Volume', 'Session volume-weighted average price. Intraday timeframes only.', V, [],
    () => 0, (s) => ({ value: s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3) }), true),
  def('OBV', 'On-Balance Volume', 'OBV', 'Volume', 'Cumulative volume signed by close direction.', V, [],
    () => 1, (s) => {
      const out = nanSeries(s.c.length); let acc = 0; out[0] = 0;
      for (let i = 1; i < s.c.length; i++) { acc += s.c[i] > s.c[i - 1] ? s.v[i] : s.c[i] < s.c[i - 1] ? -s.v[i] : 0; out[i] = acc; }
      return { value: out };
    }),
  def('MFI', 'Money Flow Index', 'MFI', 'Volume', 'Volume-weighted RSI of typical price.', V, [PERIOD(14, 2)],
    (p) => p.period + 1, (s, p) => {
      const n = s.c.length; const tp = s.c.map((c, i) => (s.h[i] + s.l[i] + c) / 3);
      const pos = nanSeries(n); const neg = nanSeries(n);
      for (let i = 1; i < n; i++) { const f = tp[i] * s.v[i]; pos[i] = tp[i] > tp[i - 1] ? f : 0; neg[i] = tp[i] < tp[i - 1] ? f : 0; }
      const ps = rollingSum(pos, p.period); const ns = rollingSum(neg, p.period);
      return { value: zip(ps, ns, (a, b) => (b === 0 ? 100 : 100 - 100 / (1 + a / b))) };
    }),
  def('CMF', 'Chaikin Money Flow', 'CMF', 'Volume', 'Accumulation/distribution over the period, −1 to 1.', V, [PERIOD(20, 2)],
    (p) => p.period, (s, p) => {
      const mfv = s.c.map((c, i) => { const r = s.h[i] - s.l[i]; return r === 0 ? 0 : (((c - s.l[i]) - (s.h[i] - c)) / r) * s.v[i]; });
      return { value: zip(rollingSum(mfv, p.period), rollingSum(s.v, p.period), (a, b) => (b === 0 ? 0 : a / b)) };
    }),

  // ---- Pivots & Ichimoku
  def('PIVOT', 'Pivot points (classic)', 'Pivot', 'Pivots & Ichimoku', 'From the previous candle’s high, low and close.',
    [O('p', 'Pivot'), O('r1', 'R1'), O('r2', 'R2'), O('r3', 'R3'), O('s1', 'S1'), O('s2', 'S2'), O('s3', 'S3')], [],
    () => 1, (s) => {
      const H = lag(s.h, 1); const L = lag(s.l, 1); const C = lag(s.c, 1);
      const p = H.map((h, i) => (h + L[i] + C[i]) / 3);
      return {
        p,
        r1: p.map((x, i) => 2 * x - L[i]), s1: p.map((x, i) => 2 * x - H[i]),
        r2: p.map((x, i) => x + (H[i] - L[i])), s2: p.map((x, i) => x - (H[i] - L[i])),
        r3: p.map((x, i) => H[i] + 2 * (x - L[i])), s3: p.map((x, i) => L[i] - 2 * (H[i] - x)),
      };
    }),
  def('ICHIMOKU', 'Ichimoku Cloud', 'Ichimoku', 'Pivots & Ichimoku', 'Conversion, base and leading spans (spans plotted 26 ahead).',
    [O('conversion', 'Conversion line'), O('base', 'Base line'), O('spanA', 'Leading span A'), O('spanB', 'Leading span B'),
     O('cloudTop', 'Cloud top'), O('cloudBottom', 'Cloud bottom')],
    [P('conversion', 'Conversion', 9, 1, 100), P('base', 'Base', 26, 1, 200), P('spanB', 'Span B', 52, 1, 300)],
    (p) => p.spanB + p.base, (s, p) => {
      const mid = (n: number) => zip(highest(s.h, n), lowest(s.l, n), (a, b) => (a + b) / 2);
      const conversion = mid(p.conversion); const base = mid(p.base);
      // Leading spans are displaced forward: the value shown at bar t was computed at t − base.
      const spanA = lag(zip(conversion, base, (a, b) => (a + b) / 2), p.base);
      const spanB = lag(mid(p.spanB), p.base);
      // The cloud's edges: whichever span is higher is its top, so a clause can ask about the cloud itself
      // without the person having to know which span leads. NaN carries through while either span is warming up.
      const cloudTop = zip(spanA, spanB, (a, b) => Math.max(a, b));
      const cloudBottom = zip(spanA, spanB, (a, b) => Math.min(a, b));
      return { conversion, base, spanA, spanB, cloudTop, cloudBottom };
    }),
];

const BY_ID = new Map(INDICATORS.map((d) => [d.id, d]));

export const getIndicator = (id: string | undefined): IndicatorDef | undefined => (id ? BY_ID.get(id) : undefined);

export const catalogMeta = (): IndicatorMeta[] =>
  INDICATORS.map(({ id, name, short, category, description, outputs, params, intradayOnly }) =>
    ({ id, name, short, category, description, outputs, params, intradayOnly }));

export const defaultParams = (id: string): Record<string, number> => {
  const d = getIndicator(id);
  return d ? Object.fromEntries(d.params.map((p) => [p.key, p.default])) : {};
};
