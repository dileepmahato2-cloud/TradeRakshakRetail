// Performance metrics (spec Section 9.3, LLD module core.metrics).

import type { EquityPoint, Metrics, Trade } from '../types/backtest';
import { DAY_MS } from './timeframes';

export function computeMetrics(trades: Trade[], equity: EquityPoint[], initialCapital: number, fromTs: number, toTs: number): Metrics {
  const wins = trades.filter((t) => t.netPnl > 0);
  const losses = trades.filter((t) => t.netPnl <= 0);
  const grossProfit = wins.reduce((a, t) => a + t.netPnl, 0);
  const grossLoss = losses.reduce((a, t) => a + t.netPnl, 0); // <= 0
  const netPnl = grossProfit + grossLoss;
  const finalCapital = equity.length ? equity[equity.length - 1].equity : initialCapital;
  const n = trades.length;
  const winRate = n ? wins.length / n : 0;
  const avgWin = wins.length ? grossProfit / wins.length : 0;
  const avgLoss = losses.length ? grossLoss / losses.length : 0;

  let longestWin = 0; let longestLoss = 0; let cw = 0; let cl = 0;
  for (const t of [...trades].sort((a, b) => a.exitTs - b.exitTs || a.id.localeCompare(b.id))) {
    if (t.netPnl > 0) { cw++; cl = 0; } else { cl++; cw = 0; }
    longestWin = Math.max(longestWin, cw);
    longestLoss = Math.max(longestLoss, cl);
  }

  let peak = initialCapital; let maxDd = 0; let maxDdPct = 0;
  for (const p of equity) {
    peak = Math.max(peak, p.equity);
    const dd = peak - p.equity;
    if (dd > maxDd) maxDd = dd;
    if (peak > 0) maxDdPct = Math.max(maxDdPct, (dd / peak) * 100);
  }

  const days = (toTs - fromTs) / DAY_MS;
  // CAGR is meaningful from about one year (a "1Y" range spans 364 calendar days).
  const cagrPct = days >= 360 && initialCapital > 0 && finalCapital > 0
    ? (Math.pow(finalCapital / initialCapital, 365 / days) - 1) * 100 : null;

  return {
    initialCapital,
    finalCapital,
    grossProfit,
    grossLoss,
    netPnl,
    totalReturnPct: initialCapital ? ((finalCapital - initialCapital) / initialCapital) * 100 : 0,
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
    exposurePct: equity.length ? (equity.filter((p) => p.openPositions > 0).length / equity.length) * 100 : 0,
    totalCharges: trades.reduce((a, t) => a + t.charges, 0),
    totalSlippage: trades.reduce((a, t) => a + t.slippageCost, 0),
  };
}
