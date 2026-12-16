import type { BacktestSettings, ChargeTemplate } from '../types/backtest';
import type { Segment, StrategyDefinition, TradingStyle } from '../types/strategy';
import { indicatorOperand, newCondition, newGroup, valueOperand } from './conditions';

/**
 * Default charge templates. Rates are editable estimates for simulation only;
 * verify current exchange and statutory rates before relying on results.
 */
export function chargeTemplate(segment: Segment, style: TradingStyle): ChargeTemplate {
  const intraday = style === 'INTRADAY';
  const base = { segment, brokeragePct: 0.03, brokerageCap: 20, sebiPct: 0.0001, gstPct: 18 };
  switch (segment) {
    case 'NSE_FO':
      return { ...base, sttBuyPct: 0, sttSellPct: 0.02, exchangePct: 0.00173, stampBuyPct: 0.002 };
    case 'MCX':
      return { ...base, sttBuyPct: 0, sttSellPct: 0.01, exchangePct: 0.0021, stampBuyPct: 0.002 };
    case 'BSE_EQ':
      return intraday
        ? { ...base, sttBuyPct: 0, sttSellPct: 0.025, exchangePct: 0.00375, stampBuyPct: 0.003 }
        : { ...base, sttBuyPct: 0.1, sttSellPct: 0.1, exchangePct: 0.00375, stampBuyPct: 0.015 };
    case 'NSE_EQ':
    default:
      return intraday
        ? { ...base, sttBuyPct: 0, sttSellPct: 0.025, exchangePct: 0.00297, stampBuyPct: 0.003 }
        : { ...base, sttBuyPct: 0.1, sttSellPct: 0.1, exchangePct: 0.00297, stampBuyPct: 0.015 };
  }
}

export function defaultDefinition(): StrategyDefinition {
  const tf = '1D' as const;
  return {
    schemaVersion: 1,
    setup: { segment: 'NSE_EQ', style: 'SWING', direction: 'LONG', universe: 'NIFTY50', symbols: [], timeframe: tf },
    entry: {
      long: newGroup('AND', [
        newCondition(tf, { left: indicatorOperand('RSI'), cmp: 'gte', right: valueOperand(45) }),
        newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gt', right: indicatorOperand('EMA') }),
      ]),
      short: newGroup('AND'),
      timing: 'next_open',
      orderType: 'market',
      orderOffsetPct: 0.5,
      maxSlippagePct: 0.1,
      window: { from: '09:15', to: '15:00' },
      reentry: 'allow',
    },
    exit: {
      stopLoss: { type: 'pct', value: 2 },
      target: { type: 'pct', value: 4 },
      trailing: null,
      indicatorExitLong: newGroup('AND'),
      indicatorExitShort: newGroup('AND'),
      oppositeSignal: false,
      timeExit: null,
      maxHoldBars: 10,
      eodExit: '15:15',
    },
  };
}

export function defaultSettings(def: StrategyDefinition): BacktestSettings {
  return {
    range: '1Y',
    from: '',
    to: '',
    timeframe: def.setup.timeframe,
    capital: 100_000,
    sizing: { method: 'pct_capital', value: 10 },
    maxOpenPositions: 5,
    maxAllocPct: 20,
    compounding: true,
    slippagePct: 0.05,
    sameCandleRule: 'flag',
    adjusted: true,
    charges: chargeTemplate(def.setup.segment, def.setup.style),
  };
}
