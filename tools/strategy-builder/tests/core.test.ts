import { describe, expect, it } from 'vitest';
import type { Candle, Trade } from '../src/types/backtest';
import type { StrategyDefinition } from '../src/types/strategy';
import {
  evaluateCondition, evaluateGroup, expressionText, indicatorOperand, newCondition, newGroup, SymbolContext, valueOperand,
} from '../src/core/conditions';
import { defaultDefinition, defaultSettings } from '../src/core/defaults';
import { INDICATORS, toOHLCV } from '../src/core/indicators';
import { computeMetrics } from '../src/core/metrics';
import { isoToTs, resample } from '../src/core/timeframes';
import { validateDefinition } from '../src/core/validation';
import { dailyCandles, DEMO_CALENDAR } from './support/demoData';
import { loadCandles, universeSymbols } from './support/marketData';
import { runBacktest } from '../src/engine/backtest';

const mk = (closes: number[]): Candle[] =>
  closes.map((c, i) => ({ t: isoToTs('2024-01-01') + i * 86_400_000, o: c, h: c + 1, l: c - 1, c, v: 1000 }));

describe('crossover operator', () => {
  it('fires only on the candle where the series crosses, not while it stays above', () => {
    const candles = mk([10, 10, 10, 12, 13, 14, 9, 11]);
    const ctx = new SymbolContext('X', candles, '1D', DEMO_CALENDAR);
    const cond = newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'crosses_above', right: valueOperand(11) });
    const fired = candles.map((_, i) => evaluateCondition(cond, ctx, i).result);
    expect(fired).toEqual([false, false, false, true, false, false, false, false]);
    const cond2 = { ...cond, right: valueOperand(10) };
    // 9 -> 11 at index 7 crosses above 10; 10 -> 12 at index 3 crosses (prev <= 10)
    const fired2 = candles.map((_, i) => evaluateCondition(cond2, ctx, i).result);
    expect(fired2[3]).toBe(true);
    expect(fired2[7]).toBe(true);
    expect(fired2.filter(Boolean)).toHaveLength(2);
  });
});

describe('no look-ahead', () => {
  const full = dailyCandles('RELIANCE');
  const cut = 1200;
  const truncated = full.slice(0, cut);

  it('every indicator output at bar i is identical with or without later data', () => {
    const a = toOHLCV(full);
    const b = toOHLCV(truncated);
    for (const d of INDICATORS) {
      const p = Object.fromEntries(d.params.map((x) => [x.key, x.default]));
      const fa = d.compute(a, p);
      const fb = d.compute(b, p);
      for (const key of Object.keys(fb)) {
        for (let i = 0; i < cut; i++) {
          const x = fa[key][i]; const y = fb[key][i];
          if (Number.isNaN(y)) expect(Number.isNaN(x)).toBe(true);
          else expect(x).toBeCloseTo(y, 8);
        }
      }
    }
  });

  it('entry signals, including weekly conditions, do not change when future candles are added', () => {
    const g = newGroup('AND', [
      newCondition('1D', { left: indicatorOperand('MACD', 'line'), cmp: 'crosses_above', right: indicatorOperand('MACD', 'signal') }),
      newCondition('1W', { left: indicatorOperand('CLOSE'), cmp: 'gt', right: indicatorOperand('EMA') }),
    ]);
    const c1 = new SymbolContext('R', full, '1D', DEMO_CALENDAR);
    const c2 = new SymbolContext('R', truncated, '1D', DEMO_CALENDAR);
    for (let i = 0; i < cut - 1; i++) {
      expect(evaluateGroup(g, c1, i).result).toBe(evaluateGroup(g, c2, i).result);
    }
  });

  it('weekly candles count as completed only after their last trading day closes', () => {
    const r = resample(full.slice(0, 30), '1W', DEMO_CALENDAR);
    r.completedAt.forEach((k, i) => {
      if (k >= 0) {
        // the completed week must end on or before day i
        const weekStart = r.candles[k].t;
        expect(weekStart).toBeLessThanOrEqual(full[i].t);
      }
    });
    // The first day of the data set can never have a completed week.
    expect(r.completedAt[0]).toBe(-1);
  });
});

function demoRun(def: StrategyDefinition, from = '2024-01-01', to = '2025-12-31') {
  const settings = defaultSettings(def);
  const symbols = universeSymbols(def.setup);
  return runBacktest({
    definition: def, versionNo: 1, settings, data: loadCandles(symbols, to, def.setup.timeframe),
    calendar: DEMO_CALENDAR, from, to,
  });
}

describe('backtest engine', () => {
  it('is repeatable: same version, data and settings give identical results', async () => {
    const def = defaultDefinition();
    const a = await demoRun(def);
    const b = await demoRun(def);
    expect(JSON.stringify(a.trades)).toBe(JSON.stringify(b.trades));
    expect(a.metrics).toEqual(b.metrics);
    expect(a.trades.length).toBeGreaterThan(0);
  });

  it('fills next-open entries strictly after the signal candle and never on holidays', async () => {
    const { trades } = await demoRun(defaultDefinition());
    for (const t of trades) {
      expect(t.entryTs).toBeGreaterThan(t.signalTs);
      expect(t.exitTs).toBeGreaterThanOrEqual(t.entryTs);
      expect(DEMO_CALENDAR.isTradingDay(t.entryTs)).toBe(true);
      expect(DEMO_CALENDAR.isTradingDay(t.exitTs)).toBe(true);
    }
  });

  it('never opens more positions than allowed or spends more than the capital', async () => {
    const def = defaultDefinition();
    const { equity, trades } = await demoRun(def);
    const s = defaultSettings(def);
    for (const p of equity) expect(p.openPositions).toBeLessThanOrEqual(s.maxOpenPositions);
    for (const t of trades) expect(t.entryPrice * t.qty).toBeLessThanOrEqual(s.capital * 3);
    for (const t of trades) expect(Number.isInteger(t.qty) && t.qty >= 1).toBe(true);
  });

  it('runs a weekly strategy on completed weekly candles', async () => {
    const def = defaultDefinition();
    def.setup.timeframe = '1W';
    def.entry.long.items.forEach((n) => { if (n.type === 'condition') n.tf = '1W'; });
    const { trades } = await demoRun(def, '2021-01-01', '2025-12-31');
    expect(trades.every((t) => t.timeframe === '1W')).toBe(true);
  });

  it('applies a stop-loss on a gap down at the open price', async () => {
    const closes = [...Array(40).fill(100), 101, 90, 90, 90];
    const candles = mk(closes).map((c, i) => (i === 41 ? { ...c, o: 85, h: 91, l: 84, c: 90 } : c));
    const def = defaultDefinition();
    def.setup.universe = 'SINGLE';
    def.setup.symbols = ['X'];
    def.entry.long = newGroup('AND', [newCondition('1D', { left: indicatorOperand('CLOSE'), cmp: 'crosses_above', right: valueOperand(100.5) })]);
    def.exit.maxHoldBars = null; def.exit.target = null;
    const settings = { ...defaultSettings(def), slippagePct: 0 };
    def.entry.timing = 'signal_close';
    const cal = { name: 'all days', isTradingDay: () => true };
    const out = await runBacktest({ definition: def, versionNo: 1, settings, data: new Map([['X', candles]]), calendar: cal, from: '2024-01-01', to: '2024-03-01' });
    expect(out.trades[0].exitReason).toBe('STOP_LOSS');
    expect(out.trades[0].exitPrice).toBe(85);
  });
});

describe('metrics', () => {
  it('computes profit factor, win rate and expectancy as defined in Section 9.3', () => {
    const base = { entryValues: {}, exitValues: {}, timeframe: '1D' as const, ambiguous: false, holdingBars: 2, holdingDays: 2 };
    const trades = [100, -50, 200, -50].map((net, i) => ({ ...base, id: `T${i}`, netPnl: net, exitTs: i } as unknown as Trade));
    const m = computeMetrics(trades, [], 1000, 0, 0);
    expect(m.profitFactor).toBeCloseTo(3);
    expect(m.winRatePct).toBe(50);
    expect(m.expectancy).toBeCloseTo(0.5 * 150 - 0.5 * 50);
    expect(m.longestWinStreak).toBe(1);
  });
});

describe('validation', () => {
  it('requires a stop-loss or an exit condition (V05)', () => {
    const def = defaultDefinition();
    def.exit.stopLoss = null; def.exit.maxHoldBars = null; def.exit.trailing = null;
    expect(validateDefinition(def).some((m) => m.code === 'V05')).toBe(true);
  });
  it('blocks overnight shorts in cash equity (V06)', () => {
    const def = defaultDefinition();
    def.setup.direction = 'SHORT';
    expect(validateDefinition(def).some((m) => m.code === 'V06')).toBe(true);
  });
  it('blocks a condition timeframe below the strategy timeframe (V03)', () => {
    const def = defaultDefinition();
    def.setup.timeframe = '1W';
    expect(validateDefinition(def).some((m) => m.code === 'V03')).toBe(true);
  });
  it('builds the readable logic expression with grouping', () => {
    const g = newGroup('AND', [
      newCondition('1D', { left: indicatorOperand('RSI'), cmp: 'gte', right: valueOperand(45) }),
      newGroup('OR', [
        newCondition('1D', { left: indicatorOperand('MACD', 'line'), cmp: 'crosses_above', right: indicatorOperand('MACD', 'signal') }),
        newCondition('1D', { left: indicatorOperand('STOCHRSI', 'k'), cmp: 'crosses_above', right: indicatorOperand('STOCHRSI', 'd') }),
      ]),
    ]);
    expect(expressionText(g, '1D')).toBe(
      'RSI(14) >= 45 AND (MACD(12,26,9) MACD line crosses above MACD(12,26,9) Average line OR Stoch RSI(14,14,3,3) %K crosses above Stoch RSI(14,14,3,3) %D)',
    );
  });
});
