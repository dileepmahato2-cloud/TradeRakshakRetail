// Names of the stock universes, and the dates a range preset stands for.

import type { BacktestSettings, Candle } from '../types/backtest';
import type { Timeframe, UniverseId } from '../types/strategy';
import { isoToTs, resample, tsToIso, type TradingCalendar } from './timeframes';

export const UNIVERSE_LABEL: Record<UniverseId, string> = {
  NIFTY50: 'Nifty 50', NIFTY100: 'Nifty 100', NIFTY200: 'Nifty 200', NIFTY500: 'Nifty 500',
  FNO: 'F&O stocks', WATCHLIST: 'Custom watchlist', SINGLE: 'Single symbol',
};

const MONTHS: Record<Exclude<BacktestSettings['range'], 'CUSTOM'>, number> =
  { '1M': 1, '3M': 3, '6M': 6, '1Y': 12, '2Y': 24, '3Y': 36, '5Y': 60 };

/** The dates of a range. Presets end on the last session there is data for. */
export function resolveRange(s: Pick<BacktestSettings, 'range' | 'from' | 'to'>, dataEnd: string): { from: string; to: string } {
  if (s.range === 'CUSTOM') return { from: s.from, to: s.to };
  const end = new Date(isoToTs(dataEnd));
  const start = new Date(Date.UTC(end.getUTCFullYear(), end.getUTCMonth() - MONTHS[s.range], end.getUTCDate() + 1));
  return { from: tsToIso(start.getTime()), to: dataEnd };
}

/** Daily candles as the strategy's own: weekly ones are the completed weeks, stamped with their last session. */
export function strategyCandles(daily: Candle[], timeframe: Timeframe, calendar: TradingCalendar): Candle[] {
  if (timeframe !== '1W') return daily;
  const r = resample(daily, '1W', calendar);
  const weekly: Candle[] = [];
  let lastEnd = -1;
  r.completedAt.forEach((k, i) => {
    if (k > lastEnd) { weekly.push({ ...r.candles[k], t: daily[i].t }); lastEnd = k; }
  });
  return weekly;
}
