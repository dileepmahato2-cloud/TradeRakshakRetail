// Fill, slippage and cost model (LLD module core.execution).

import type { ChargeTemplate } from '../types/backtest';

export type Side = 'BUY' | 'SELL';

export interface ChargeBreakdown {
  brokerage: number;
  stt: number;
  exchange: number;
  sebi: number;
  stamp: number;
  gst: number;
  total: number;
}

/** Charges for one order leg. Percent fields are percentages of turnover. */
export function legCharges(side: Side, price: number, qty: number, t: ChargeTemplate): ChargeBreakdown {
  const turnover = price * qty;
  const brokerage = Math.min((turnover * t.brokeragePct) / 100, t.brokerageCap);
  const stt = (turnover * (side === 'BUY' ? t.sttBuyPct : t.sttSellPct)) / 100;
  const exchange = (turnover * t.exchangePct) / 100;
  const sebi = (turnover * t.sebiPct) / 100;
  const stamp = side === 'BUY' ? (turnover * t.stampBuyPct) / 100 : 0;
  const gst = ((brokerage + exchange + sebi) * t.gstPct) / 100;
  const total = brokerage + stt + exchange + sebi + stamp + gst;
  return { brokerage, stt, exchange, sebi, stamp, gst, total };
}

/** Adverse slippage: buys fill higher, sells fill lower. */
export const applySlippage = (price: number, side: Side, pct: number): number =>
  side === 'BUY' ? price * (1 + pct / 100) : price * (1 - pct / 100);

export const entrySide = (dir: 'LONG' | 'SHORT'): Side => (dir === 'LONG' ? 'BUY' : 'SELL');
export const exitSide = (dir: 'LONG' | 'SHORT'): Side => (dir === 'LONG' ? 'SELL' : 'BUY');
