// Data service (HLD): universe resolution, range resolution, coverage check and data loading.

import type { BacktestSettings, Candle, CoverageReport, SymbolCoverage, ValidationMessage } from '../../src/types/backtest';
import type { StrategySetup, Timeframe } from '../../src/types/strategy';
import { DAY_MS, isoToTs, resample, tradingDays, tsToIso, TIMEFRAME_LABEL } from '../../src/core/timeframes';
import {
  DATA_END, DATA_SOURCE, DATA_START, dailyCandles, DEMO_CALENDAR, UNIVERSES,
} from './demoData';

export const MIN_COVERAGE_PCT = 95;
/** Timeframes the demo data set can serve. Intraday needs the live data feed. */
export const SUPPORTED_TIMEFRAMES: Timeframe[] = ['1D', '1W'];

export function universeSymbols(setup: StrategySetup): string[] {
  if (setup.universe === 'WATCHLIST' || setup.universe === 'SINGLE') return [...setup.symbols];
  return [...UNIVERSES[setup.universe].symbols];
}

export function resolveRange(s: BacktestSettings): { from: string; to: string } {
  if (s.range === 'CUSTOM') return { from: s.from, to: s.to };
  const months: Record<Exclude<BacktestSettings['range'], 'CUSTOM'>, number> =
    { '1M': 1, '3M': 3, '6M': 6, '1Y': 12, '2Y': 24, '3Y': 36, '5Y': 60 };
  const end = new Date(isoToTs(DATA_END));
  const start = new Date(Date.UTC(end.getUTCFullYear(), end.getUTCMonth() - months[s.range], end.getUTCDate() + 1));
  return { from: tsToIso(start.getTime()), to: DATA_END };
}

export const snapshotIdFor = (timeframe: Timeframe) => `demo-${timeframe}-${DATA_START}-${DATA_END}-v1`;

export function coverageReport(setup: StrategySetup, settings: BacktestSettings, lookbackBars: number): CoverageReport {
  const tf = setup.timeframe;
  const { from, to } = resolveRange(settings);
  const messages: ValidationMessage[] = [];
  const syms = universeSymbols(setup);
  const supported = SUPPORTED_TIMEFRAMES.includes(tf);
  const days = from && to && from < to ? tradingDays(DEMO_CALENDAR, from, to) : [];
  const expected = days.length;

  if (to > DATA_END || from < DATA_START) {
    messages.push({ code: 'V07', level: 'error', message: `Demo data covers ${DATA_START} to ${DATA_END}. Choose dates inside that range.` });
  }
  if (!supported) {
    messages.push({ code: 'V07', level: 'error', message: `No historical data for the ${TIMEFRAME_LABEL[tf]} timeframe in this data set. Choose Daily or Weekly.` });
  }

  const symbols: SymbolCoverage[] = syms.map((symbol) => {
    if (!supported || !expected) return { symbol, coveragePct: 0, firstBar: null, lastBar: null, missingIntervals: [], included: false };
    const have = new Set(dailyCandles(symbol).map((c) => c.t));
    const missing: Array<{ from: string; to: string }> = [];
    let present = 0;
    let runStart: number | null = null;
    let prev: number | null = null;
    for (const t of days) {
      if (have.has(t)) {
        present++;
        if (runStart !== null && prev !== null) { missing.push({ from: tsToIso(runStart), to: tsToIso(prev) }); runStart = null; }
      } else if (runStart === null) runStart = t;
      prev = t;
    }
    if (runStart !== null && prev !== null) missing.push({ from: tsToIso(runStart), to: tsToIso(prev) });
    const pct = (present / expected) * 100;
    const inRange = days.filter((t) => have.has(t));
    return {
      symbol,
      coveragePct: pct,
      firstBar: inRange.length ? tsToIso(inRange[0]) : null,
      lastBar: inRange.length ? tsToIso(inRange[inRange.length - 1]) : null,
      missingIntervals: missing,
      included: pct >= MIN_COVERAGE_PCT,
    };
  });

  const included = symbols.filter((x) => x.included);
  const excluded = symbols.filter((x) => !x.included);
  const overall = symbols.length ? symbols.reduce((a, x) => a + x.coveragePct, 0) / symbols.length : 0;
  if (supported && expected && excluded.length && included.length) {
    messages.push({
      code: 'V10', level: 'warning',
      message: `${excluded.length} symbol${excluded.length > 1 ? 's' : ''} excluded for incomplete data (${excluded.map((x) => x.symbol).join(', ')}).`,
    });
  }
  if (supported && expected && !included.length && symbols.length) {
    messages.push({ code: 'V07', level: 'error', message: 'Not enough historical data for this range and timeframe. Choose a shorter range or another universe.' });
  }
  const warmupStart = days.length ? days[0] - Math.ceil(lookbackBars * 3 * 1.5) * DAY_MS : 0;
  if (supported && days.length && warmupStart < isoToTs(DATA_START)) {
    messages.push({ code: 'V23', level: 'warning', message: 'Indicator warm-up starts before the first available bar; the earliest signals may be delayed.' });
  }
  return {
    dataSource: DATA_SOURCE,
    snapshotId: snapshotIdFor(tf),
    timeframe: tf,
    from, to,
    expectedBars: expected,
    overallCoveragePct: overall,
    symbols,
    messages,
    runnable: !messages.some((m) => m.level === 'error'),
  };
}

/**
 * Candles for the run (full history up to `to`, so indicators warm up before `from`).
 * Weekly strategies get completed weekly candles stamped with the week's last trading day.
 */
export function loadCandles(symbols: string[], to: string, timeframe: Timeframe): Map<string, Candle[]> {
  const out = new Map<string, Candle[]>();
  const toTs = isoToTs(to);
  for (const sym of symbols) {
    const daily = dailyCandles(sym).filter((c) => c.t <= toTs);
    if (timeframe !== '1W') { out.set(sym, daily); continue; }
    const r = resample(daily, '1W', DEMO_CALENDAR);
    const weekly: Candle[] = [];
    let lastEnd = -1;
    r.completedAt.forEach((k, i) => {
      if (k > lastEnd) { weekly.push({ ...r.candles[k], t: daily[i].t }); lastEnd = k; }
    });
    out.set(sym, weekly);
  }
  return out;
}

export { DEMO_CALENDAR };
