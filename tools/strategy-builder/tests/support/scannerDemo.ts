// Demo candles for Scanner tests only: one provider function, seeded, so every run gives the same prices.
// Never used by the app; the Scanner reads stored candles.

import type { Candle } from '../../src/types/backtest';
import type { Timeframe } from '../../src/types/strategy';
import { DAY_MS, isoToTs, SESSION_CLOSE_MIN, SESSION_OPEN_MIN, tfMinutes, type TradingCalendar } from '../../src/core/timeframes';

export const WEEKDAYS: TradingCalendar = { name: 'weekdays', isTradingDay: (t) => { const d = new Date(t).getUTCDay(); return d !== 0 && d !== 6; } };

export const demoSymbols = (n: number): string[] => Array.from({ length: n }, (_, i) => `DEMO${String(i + 1).padStart(3, '0')}`);

function rng(seed: number): () => number {
  let s = seed >>> 0 || 1;
  return () => { s ^= s << 13; s ^= s >>> 17; s ^= s << 5; return ((s >>> 0) % 1_000_000) / 1_000_000; };
}
const seedOf = (sym: string): number => [...sym].reduce((a, ch) => (a * 31 + ch.charCodeAt(0)) >>> 0, 7);

/**
 * The one provider: {@code count} closed candles of {@code tf} ending on {@code endIso}, for a demo symbol.
 * Intraday candles start at 09:15 + k·width and stop at 15:30 (a short last candle when the width does not
 * divide the session), written on the IST-as-UTC clock the engine uses.
 */
export function demoCandles(symbol: string, tf: Timeframe, count: number, endIso = '2026-12-04'): Candle[] {
  const r = rng(seedOf(symbol) ^ (tfMinutes(tf) * 7919));
  const w = tfMinutes(tf);
  const times: number[] = [];
  for (let day = isoToTs(endIso); times.length < count; day -= DAY_MS) {
    if (!WEEKDAYS.isTradingDay(day)) continue;
    if (w === 0) { times.push(day); continue; }
    const slots: number[] = [];
    for (let m = SESSION_OPEN_MIN; m < SESSION_CLOSE_MIN; m += w) slots.push(day + m * 60_000);
    times.push(...slots.reverse());
  }
  times.length = count;
  times.reverse();
  let price = 100 + r() * 900;
  return times.map((t) => {
    const o = price;
    const c = Math.max(1, o * (1 + (r() - 0.48) * (w ? 0.006 : 0.03)));
    const h = Math.max(o, c) * (1 + r() * 0.004);
    const l = Math.min(o, c) * (1 - r() * 0.004);
    price = c;
    return { t, o: +o.toFixed(2), h: +h.toFixed(2), l: +l.toFixed(2), c: +c.toFixed(2), v: Math.round(1000 + r() * 100000) };
  });
}
