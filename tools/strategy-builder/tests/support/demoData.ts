// Demo market data provider.
// Prices are SYNTHETIC (seeded random walk) and exist only so the UI and engine can be
// exercised end to end. The live build replaces this module with the Data service
// (HLD: Data service + Market data store).

import type { Candle } from '../../src/types/backtest';
import type { UniverseId } from '../../src/types/strategy';
import { DAY_MS, isoToTs, tradingDays, tsToIso, type TradingCalendar } from '../../src/core/timeframes';

export const DATA_SOURCE = 'Demo synthetic OHLCV (not real market data)';
export const DATA_START = '2019-01-01';
export const DATA_END = '2026-12-11';

/** Fixed-date exchange holidays only. Movable holidays come from the live exchange calendar. */
const FIXED_HOLIDAYS = new Set(['01-26', '05-01', '08-15', '10-02', '12-25']);

export const DEMO_CALENDAR: TradingCalendar = {
  name: 'Demo calendar: weekends and fixed-date exchange holidays',
  isTradingDay(ts: number) {
    const d = new Date(ts);
    const dow = d.getUTCDay();
    if (dow === 0 || dow === 6) return false;
    return !FIXED_HOLIDAYS.has(tsToIso(ts).slice(5));
  },
};

interface SymbolInfo {
  symbol: string;
  name: string;
  sector: string;
  base: number;
  drift: number;
  vol: number;
  avgVolume: number;
  listedFrom?: string;
  gap?: { from: string; to: string };
}

export const SYMBOLS: SymbolInfo[] = [
  { symbol: 'RELIANCE', name: 'Reliance Industries', sector: 'Energy', base: 1100, drift: 0.0004, vol: 0.016, avgVolume: 9e6 },
  { symbol: 'TCS', name: 'Tata Consultancy Services', sector: 'IT', base: 1900, drift: 0.0003, vol: 0.014, avgVolume: 2.5e6 },
  { symbol: 'HDFCBANK', name: 'HDFC Bank', sector: 'Financials', base: 1050, drift: 0.0003, vol: 0.015, avgVolume: 1.2e7 },
  { symbol: 'INFY', name: 'Infosys', sector: 'IT', base: 700, drift: 0.0004, vol: 0.017, avgVolume: 7e6 },
  { symbol: 'ICICIBANK', name: 'ICICI Bank', sector: 'Financials', base: 360, drift: 0.0006, vol: 0.018, avgVolume: 1.5e7 },
  { symbol: 'HINDUNILVR', name: 'Hindustan Unilever', sector: 'FMCG', base: 1750, drift: 0.0002, vol: 0.012, avgVolume: 1.8e6 },
  { symbol: 'ITC', name: 'ITC', sector: 'FMCG', base: 280, drift: 0.0003, vol: 0.014, avgVolume: 1.4e7 },
  { symbol: 'SBIN', name: 'State Bank of India', sector: 'Financials', base: 290, drift: 0.0006, vol: 0.02, avgVolume: 2e7 },
  { symbol: 'BHARTIARTL', name: 'Bharti Airtel', sector: 'Telecom', base: 320, drift: 0.0007, vol: 0.017, avgVolume: 8e6 },
  { symbol: 'KOTAKBANK', name: 'Kotak Mahindra Bank', sector: 'Financials', base: 1250, drift: 0.0002, vol: 0.016, avgVolume: 4e6 },
  { symbol: 'LT', name: 'Larsen & Toubro', sector: 'Industrials', base: 1300, drift: 0.0005, vol: 0.016, avgVolume: 2.6e6 },
  { symbol: 'AXISBANK', name: 'Axis Bank', sector: 'Financials', base: 680, drift: 0.0004, vol: 0.019, avgVolume: 1e7 },
  { symbol: 'ASIANPAINT', name: 'Asian Paints', sector: 'Materials', base: 1350, drift: 0.0002, vol: 0.015, avgVolume: 1.5e6 },
  { symbol: 'MARUTI', name: 'Maruti Suzuki', sector: 'Auto', base: 7400, drift: 0.0003, vol: 0.016, avgVolume: 8e5 },
  { symbol: 'SUNPHARMA', name: 'Sun Pharmaceutical', sector: 'Healthcare', base: 430, drift: 0.0006, vol: 0.017, avgVolume: 5e6 },
  { symbol: 'TITAN', name: 'Titan Company', sector: 'Consumer', base: 1000, drift: 0.0006, vol: 0.018, avgVolume: 2e6 },
  { symbol: 'NESTLEIND', name: 'Nestle India', sector: 'FMCG', base: 11000, drift: 0.0002, vol: 0.012, avgVolume: 4e5 },
  { symbol: 'WIPRO', name: 'Wipro', sector: 'IT', base: 330, drift: 0.0002, vol: 0.018, avgVolume: 9e6 },
  { symbol: 'TATAMOTORS', name: 'Tata Motors', sector: 'Auto', base: 180, drift: 0.0007, vol: 0.025, avgVolume: 2.5e7 },
  { symbol: 'ONGC', name: 'Oil & Natural Gas Corp', sector: 'Energy', base: 150, drift: 0.0003, vol: 0.02, avgVolume: 1.8e7 },
  { symbol: 'LICI', name: 'Life Insurance Corp', sector: 'Financials', base: 870, drift: 0.0001, vol: 0.017, avgVolume: 3e6, listedFrom: '2022-05-17' },
  { symbol: 'YESBANK', name: 'Yes Bank', sector: 'Financials', base: 60, drift: -0.0004, vol: 0.03, avgVolume: 1e8, gap: { from: '2024-03-04', to: '2024-03-15' } },
  { symbol: 'IRCTC', name: 'Indian Railway Catering', sector: 'Consumer', base: 600, drift: 0.0005, vol: 0.022, avgVolume: 4e6 },
  { symbol: 'TRENT', name: 'Trent', sector: 'Consumer', base: 350, drift: 0.0012, vol: 0.022, avgVolume: 1.5e6 },
];

export const SYMBOL_INFO = new Map(SYMBOLS.map((s) => [s.symbol, s]));

const ids = (...names: string[]) => names;
const NIFTY50_DEMO = ids('RELIANCE', 'TCS', 'HDFCBANK', 'INFY', 'ICICIBANK', 'HINDUNILVR', 'ITC', 'SBIN', 'BHARTIARTL',
  'KOTAKBANK', 'LT', 'AXISBANK', 'ASIANPAINT', 'MARUTI', 'SUNPHARMA', 'TITAN');

export const UNIVERSES: Record<Exclude<UniverseId, 'WATCHLIST' | 'SINGLE'>, { label: string; symbols: string[] }> = {
  NIFTY50: { label: 'Nifty 50', symbols: NIFTY50_DEMO },
  NIFTY100: { label: 'Nifty 100', symbols: [...NIFTY50_DEMO, 'NESTLEIND', 'WIPRO', 'TATAMOTORS', 'ONGC'] },
  NIFTY200: { label: 'Nifty 200', symbols: SYMBOLS.map((s) => s.symbol).filter((s) => s !== 'YESBANK') },
  NIFTY500: { label: 'Nifty 500', symbols: SYMBOLS.map((s) => s.symbol) },
  FNO: { label: 'F&O stocks', symbols: [...NIFTY50_DEMO, 'WIPRO', 'TATAMOTORS', 'ONGC', 'IRCTC', 'TRENT'] },
};

export const UNIVERSE_LABEL: Record<UniverseId, string> = {
  NIFTY50: 'Nifty 50', NIFTY100: 'Nifty 100', NIFTY200: 'Nifty 200', NIFTY500: 'Nifty 500',
  FNO: 'F&O stocks', WATCHLIST: 'Custom watchlist', SINGLE: 'Single symbol',
};

/** Deterministic PRNG so the same symbol always produces the same series. */
function mulberry32(seed: number) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const hash = (s: string) => [...s].reduce((h, ch) => (Math.imul(h, 31) + ch.charCodeAt(0)) >>> 0, 2166136261);

function gaussian(rnd: () => number): number {
  const u = Math.max(rnd(), 1e-12);
  return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * rnd());
}

const round2 = (x: number) => Math.round(x * 20) / 20; // NSE tick size 0.05

const cache = new Map<string, Candle[]>();

/** Daily candles for a symbol over the full demo history. */
export function dailyCandles(symbol: string): Candle[] {
  const hit = cache.get(symbol);
  if (hit) return hit;
  const info = SYMBOL_INFO.get(symbol);
  if (!info) return [];
  const rnd = mulberry32(hash(symbol));
  const days = tradingDays(DEMO_CALENDAR, DATA_START, DATA_END);
  const listed = info.listedFrom ? isoToTs(info.listedFrom) : -Infinity;
  const gapFrom = info.gap ? isoToTs(info.gap.from) : Infinity;
  const gapTo = info.gap ? isoToTs(info.gap.to) : -Infinity;
  const out: Candle[] = [];
  let close = info.base;
  let regime = 0;
  for (const t of days) {
    // Slow-moving regime adds trends that indicators can actually detect.
    if (rnd() < 0.02) regime = (rnd() - 0.5) * 0.004;
    const ret = info.drift + regime + info.vol * gaussian(rnd);
    const open = close * (1 + 0.3 * info.vol * gaussian(rnd));
    const next = Math.max(1, close * Math.exp(ret));
    const spread = Math.abs(gaussian(rnd)) * info.vol * 0.6;
    const high = Math.max(open, next) * (1 + spread * rnd());
    const low = Math.min(open, next) * (1 - spread * rnd());
    const volume = Math.round(info.avgVolume * Math.exp(0.35 * gaussian(rnd)) * (1 + 8 * Math.abs(ret)));
    close = next;
    if (t < listed || (t >= gapFrom && t <= gapTo)) continue;
    out.push({ t, o: round2(open), h: round2(high), l: round2(low), c: round2(next), v: volume });
  }
  cache.set(symbol, out);
  return out;
}

/** Last completed trading day in the demo data set. */
export const dataEndTs = (): number => isoToTs(DATA_END);
export const dataStartTs = (): number => isoToTs(DATA_START);
export const addDays = (iso: string, days: number): string => tsToIso(isoToTs(iso) + days * DAY_MS);
