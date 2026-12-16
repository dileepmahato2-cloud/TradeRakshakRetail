// Calendar and timeframe utilities (LLD module core.timeframes).
// Session dates are stored as epoch ms of UTC midnight of the IST trading date,
// so a date never shifts when rendered in another time zone.

import type { Candle } from '../types/backtest';
import type { Timeframe } from '../types/strategy';

export const DAY_MS = 86_400_000;

export const isoToTs = (iso: string): number => {
  const [y, m, d] = iso.split('-').map(Number);
  return Date.UTC(y, m - 1, d);
};
export const tsToIso = (ts: number): string => new Date(ts).toISOString().slice(0, 10);

export interface TradingCalendar {
  name: string;
  isTradingDay(ts: number): boolean;
}

/** Trading days between two ISO dates, inclusive. */
export function tradingDays(cal: TradingCalendar, fromIso: string, toIso: string): number[] {
  const out: number[] = [];
  for (let t = isoToTs(fromIso); t <= isoToTs(toIso); t += DAY_MS) if (cal.isTradingDay(t)) out.push(t);
  return out;
}

export function nextTradingDay(cal: TradingCalendar, ts: number): number {
  let t = ts + DAY_MS;
  for (let guard = 0; guard < 30 && !cal.isTradingDay(t); guard++) t += DAY_MS;
  return t;
}

export const TIMEFRAME_ORDER: Timeframe[] = ['1m', '3m', '5m', '15m', '30m', '1h', '2h', '4h', '1D', '1W', '1M'];
export const tfRank = (tf: Timeframe): number => TIMEFRAME_ORDER.indexOf(tf);
export const isIntraday = (tf: Timeframe): boolean => tfRank(tf) < tfRank('1D');

export const TIMEFRAME_LABEL: Record<Timeframe, string> = {
  '1m': '1 minute', '3m': '3 minutes', '5m': '5 minutes', '15m': '15 minutes', '30m': '30 minutes',
  '1h': '1 hour', '2h': '2 hours', '4h': '4 hours', '1D': 'Daily', '1W': 'Weekly', '1M': 'Monthly',
};

/** Key of the period that contains a session date, for weekly / monthly resampling. */
export function periodKey(ts: number, tf: Timeframe): string {
  const d = new Date(ts);
  if (tf === '1M') return `${d.getUTCFullYear()}-${d.getUTCMonth()}`;
  if (tf === '1W') {
    // ISO week starts Monday: key = date of that Monday.
    const dow = (d.getUTCDay() + 6) % 7;
    return tsToIso(ts - dow * DAY_MS);
  }
  return tsToIso(ts);
}

export interface Resampled {
  candles: Candle[];
  /** For each base index i, index of the last COMPLETED higher-timeframe candle at the close of i (−1 if none). */
  completedAt: number[];
}

/**
 * Builds weekly / monthly candles from daily candles. A period counts as completed
 * at the close of its last trading day; the final period in the data is completed only
 * if the calendar's next trading day falls in a new period.
 */
export function resample(base: Candle[], tf: Timeframe, cal: TradingCalendar): Resampled {
  const candles: Candle[] = [];
  const endIdx: number[] = [];
  let key = '';
  base.forEach((b, i) => {
    const k = periodKey(b.t, tf);
    if (k !== key) {
      candles.push({ ...b });
      endIdx.push(i);
      key = k;
    } else {
      const c = candles[candles.length - 1];
      c.h = Math.max(c.h, b.h);
      c.l = Math.min(c.l, b.l);
      c.c = b.c;
      c.v += b.v;
      endIdx[endIdx.length - 1] = i;
    }
  });
  const complete = endIdx.map((e, k) =>
    k < endIdx.length - 1 || periodKey(nextTradingDay(cal, base[e].t), tf) !== periodKey(base[e].t, tf));
  const completedAt = new Array<number>(base.length).fill(-1);
  let k = -1;
  for (let i = 0; i < base.length; i++) {
    while (k + 1 < endIdx.length && endIdx[k + 1] <= i && complete[k + 1]) k++;
    completedAt[i] = k;
  }
  return { candles, completedAt };
}
