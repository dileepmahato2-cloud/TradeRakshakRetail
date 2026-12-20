// Calendar and timeframe utilities (LLD module core.timeframes).
// Session dates are stored as epoch ms of UTC midnight of the IST trading date,
// so a date never shifts when rendered in another time zone.

import type { Candle } from '../types/backtest';
import type { KnownTimeframe, Timeframe } from '../types/strategy';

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

export const TIMEFRAME_ORDER: KnownTimeframe[] = ['1m', '3m', '5m', '15m', '30m', '1h', '2h', '4h', '1D', '1W', '1M'];

/** Minutes per candle of an N-minute or N-hour timeframe; 0 for daily and longer, and for anything else. */
export function tfMinutes(tf: string): number {
  const m = /^([1-9][0-9]{0,3})(m|h)$/.exec(tf ?? '');
  if (!m) return 0;
  const n = Number(m[1]) * (m[2] === 'h' ? 60 : 1);
  return n <= 375 ? n : 0;
}

/** A sortable length: minutes for intraday, then daily, weekly, monthly; -1 for a code that is not a timeframe. */
export function tfLength(tf: string): number {
  if (tf === '1D') return 1440;
  if (tf === '1W') return 10080;
  if (tf === '1M') return 43200;
  return tfMinutes(tf) || -1;
}
export const isTimeframe = (tf: string): tf is Timeframe => tfLength(tf) > 0;
/** Longer timeframes rank higher. */
export const tfRank = (tf: Timeframe): number => tfLength(tf);
export const isIntraday = (tf: Timeframe): boolean => tfMinutes(tf) > 0;

const KNOWN_LABEL: Record<KnownTimeframe, string> = {
  '1m': '1 minute', '3m': '3 minutes', '5m': '5 minutes', '15m': '15 minutes', '30m': '30 minutes',
  '1h': '1 hour', '2h': '2 hours', '4h': '4 hours', '1D': 'Daily', '1W': 'Weekly', '1M': 'Monthly',
};

/** "10 minutes", "3 hours", "Daily": any timeframe code in words. */
export function tfLabel(tf: string): string {
  if (tf in KNOWN_LABEL) return KNOWN_LABEL[tf as KnownTimeframe];
  const m = /^([0-9]+)(m|h)$/.exec(tf ?? '');
  if (!m) return tf;
  const n = Number(m[1]);
  return n + (m[2] === 'h' ? (n === 1 ? ' hour' : ' hours') : (n === 1 ? ' minute' : ' minutes'));
}

/** Labels by code; a code outside the known list is worded by tfLabel. */
export const TIMEFRAME_LABEL: Record<string, string> = new Proxy(KNOWN_LABEL as Record<string, string>, {
  get: (t, k) => (typeof k === 'string' ? (t[k] ?? tfLabel(k)) : undefined),
});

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

/** Minutes per candle of an intraday timeframe; 0 for daily and longer. */
export const TF_MINUTES: Record<string, number> = new Proxy({} as Record<string, number>, {
  get: (_t, k) => (typeof k === 'string' ? tfMinutes(k) : undefined),
});

/** NSE session in minutes from midnight: 09:15 to 15:30. */
export const SESSION_OPEN_MIN = 9 * 60 + 15;
export const SESSION_CLOSE_MIN = 15 * 60 + 30;

const minuteOfDay = (ts: number): number => Math.floor((ts % DAY_MS) / 60_000);
const dayOf = (ts: number): number => ts - (ts % DAY_MS);

/**
 * Builds higher-timeframe candles from intraday ones. Intraday candle times are the IST wall-clock start of
 * the candle written as UTC epoch ms (09:15 IST = 09:15Z), so a date never shifts with the viewer's zone.
 * An hour-type candle starts at 09:15 + k·minutes; a day ends at 15:30. A higher candle is completed at the
 * close of the base candle that reaches its end: the last base candle of a day completes the day, but a day
 * whose data stops at 11:15 is not completed (no repainting: it is never used until it has closed).
 */
function resampleIntraday(base: Candle[], tf: Timeframe, baseMin: number, cal: TradingCalendar): Resampled {
  const tfMin = TF_MINUTES[tf];
  const keyOf = (ts: number): string => {
    if (tfMin > 0) return `${dayOf(ts)}|${Math.floor((minuteOfDay(ts) - SESSION_OPEN_MIN) / tfMin)}`;
    return periodKey(dayOf(ts), tf);
  };
  const candles: Candle[] = [];
  const endIdx: number[] = [];
  let key = '';
  base.forEach((b, i) => {
    const k = keyOf(b.t);
    if (k !== key) { candles.push({ ...b }); endIdx.push(i); key = k; }
    else {
      const c = candles[candles.length - 1];
      c.h = Math.max(c.h, b.h); c.l = Math.min(c.l, b.l); c.c = b.c; c.v += b.v;
      endIdx[endIdx.length - 1] = i;
    }
  });
  /** True when base candle i ends at or after the end of the higher candle it belongs to. */
  const reachesEnd = (i: number): boolean => {
    const t = base[i].t;
    const end = Math.min(minuteOfDay(t) + baseMin, SESSION_CLOSE_MIN);
    if (tfMin > 0) {
      const slot = Math.floor((minuteOfDay(t) - SESSION_OPEN_MIN) / tfMin);
      return end >= Math.min(SESSION_OPEN_MIN + (slot + 1) * tfMin, SESSION_CLOSE_MIN);
    }
    if (end < SESSION_CLOSE_MIN) return false;
    if (tf === '1D') return true;
    return periodKey(nextTradingDay(cal, dayOf(t)), tf) !== periodKey(dayOf(t), tf);
  };
  const completedAt = new Array<number>(base.length).fill(-1);
  let k = -1;
  for (let i = 0; i < base.length; i++) {
    // A higher candle is known to be closed at its last base candle only when that one reaches its end
    // (15:30 for a day); otherwise from the next base candle on, which proves it is over.
    while (k + 1 < endIdx.length && (endIdx[k + 1] < i || (endIdx[k + 1] === i && reachesEnd(i)))) k++;
    completedAt[i] = k;
  }
  return { candles, completedAt };
}

/**
 * Builds weekly / monthly candles from daily candles. A period counts as completed
 * at the close of its last trading day; the final period in the data is completed only
 * if the calendar's next trading day falls in a new period.
 */
export function resample(base: Candle[], tf: Timeframe, cal: TradingCalendar, baseTf: Timeframe = '1D'): Resampled {
  if (TF_MINUTES[baseTf] > 0) return resampleIntraday(base, tf, TF_MINUTES[baseTf], cal);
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

/**
 * When a candle has closed, as epoch ms on the same IST-written-as-UTC clock as its start: start + width for
 * an intraday candle (never past 15:30), 15:30 of its day for a daily one. Used to line up a stored series of
 * a longer timeframe with the candles a scan reads, so that only candles closed by then are used.
 */
export function candleEnd(t: number, tf: Timeframe): number {
  const day = t - (t % DAY_MS);
  const w = tfMinutes(tf);
  if (w > 0) return day + Math.min(Math.floor((t % DAY_MS) / 60_000) + w, SESSION_CLOSE_MIN) * 60_000;
  return day + SESSION_CLOSE_MIN * 60_000;
}

/** For each base candle, the index of the last candle of `other` that had closed when it closed (-1 = none). */
export function alignClosed(base: Candle[], baseTf: Timeframe, other: Candle[], otherTf: Timeframe): number[] {
  const out = new Array<number>(base.length).fill(-1);
  let k = -1;
  for (let i = 0; i < base.length; i++) {
    const end = candleEnd(base[i].t, baseTf);
    while (k + 1 < other.length && candleEnd(other[k + 1].t, otherTf) <= end) k++;
    out[i] = k;
  }
  return out;
}
