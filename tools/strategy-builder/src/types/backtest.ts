import type { Segment, Timeframe } from './strategy';

export type RangePreset = '1M' | '3M' | '6M' | '1Y' | '2Y' | '3Y' | '5Y' | 'CUSTOM';
export type SizingMethod = 'fixed_qty' | 'fixed_amount' | 'pct_capital' | 'risk_pct';

export interface BacktestSettings {
  range: RangePreset;
  /** ISO dates (YYYY-MM-DD), used when range is CUSTOM. */
  from: string;
  to: string;
  timeframe: Timeframe;
  capital: number;
  sizing: { method: SizingMethod; value: number };
  maxOpenPositions: number;
  maxAllocPct: number;
  compounding: boolean;
  slippagePct: number;
  /** Both assume the stop-loss was hit first; "flag" also marks those trades as ambiguous in the ledger. */
  sameCandleRule: 'sl_first' | 'flag';
  adjusted: boolean;
  charges: ChargeTemplate;
}

export interface ChargeTemplate {
  segment: Segment;
  /** Brokerage per order as % of turnover, capped at brokerageCap rupees. */
  brokeragePct: number;
  brokerageCap: number;
  sttBuyPct: number;
  sttSellPct: number;
  exchangePct: number;
  sebiPct: number;
  stampBuyPct: number;
  gstPct: number;
}

export interface Candle {
  /** Session date at 00:00 IST, as epoch ms. */
  t: number;
  o: number;
  h: number;
  l: number;
  c: number;
  v: number;
}

export type ExitReason =
  | 'STOP_LOSS' | 'TARGET' | 'TRAILING_STOP' | 'INDICATOR_EXIT' | 'OPPOSITE_SIGNAL'
  | 'MAX_HOLD' | 'TIME_EXIT' | 'END_OF_SESSION' | 'END_OF_TEST';

export interface Trade {
  id: string;
  symbol: string;
  direction: 'LONG' | 'SHORT';
  versionNo: number;
  signalTs: number;
  entryTs: number;
  entryPrice: number;
  exitTs: number;
  exitPrice: number;
  qty: number;
  initialSl: number | null;
  initialTarget: number | null;
  exitReason: ExitReason;
  holdingBars: number;
  holdingDays: number;
  grossPnl: number;
  charges: number;
  slippageCost: number;
  netPnl: number;
  returnPct: number;
  entryValues: Record<string, number | null>;
  exitValues: Record<string, number | null>;
  timeframe: Timeframe;
  ambiguous: boolean;
}

export type SignalKind = 'ENTRY_SIGNAL' | 'ENTRY_FILLED' | 'EXIT_SIGNAL' | 'EXIT' | 'REJECTED' | 'CANCELLED';

/** One event in the signal log (paper trading and live signal monitoring). */
export interface SignalEvent {
  ts: number;
  symbol: string;
  direction: 'LONG' | 'SHORT';
  kind: SignalKind;
  price: number | null;
  qty: number | null;
  note: string;
  values: Record<string, number | null>;
}

export interface OpenPosition {
  symbol: string;
  direction: 'LONG' | 'SHORT';
  qty: number;
  entryPrice: number;
  entryTs: number;
  lastClose: number;
  unrealized: number;
  stop: number | null;
  target: number | null;
}

export interface EquityPoint {
  t: number;
  equity: number;
  drawdownPct: number;
  openPositions: number;
}

export interface Metrics {
  initialCapital: number;
  finalCapital: number;
  grossProfit: number;
  grossLoss: number;
  netPnl: number;
  totalReturnPct: number;
  cagrPct: number | null;
  trades: number;
  wins: number;
  losses: number;
  winRatePct: number;
  avgWin: number;
  avgLoss: number;
  profitFactor: number | null;
  riskReward: number | null;
  expectancy: number;
  maxDrawdown: number;
  maxDrawdownPct: number;
  longestWinStreak: number;
  longestLossStreak: number;
  avgHoldingBars: number;
  avgHoldingDays: number;
  exposurePct: number;
  totalCharges: number;
  totalSlippage: number;
}

export type MessageLevel = 'error' | 'warning';

export interface ValidationMessage {
  code: string;
  level: MessageLevel;
  message: string;
  /** Path to the offending node, e.g. "entry.long.items.0". */
  path?: string;
}

export interface SymbolCoverage {
  symbol: string;
  coveragePct: number;
  firstBar: string | null;
  lastBar: string | null;
  missingIntervals: Array<{ from: string; to: string }>;
  included: boolean;
}

export interface CoverageReport {
  dataSource: string;
  snapshotId: string;
  timeframe: Timeframe;
  from: string;
  to: string;
  expectedBars: number;
  overallCoveragePct: number;
  symbols: SymbolCoverage[];
  messages: ValidationMessage[];
  runnable: boolean;
}

export type RunStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';

export interface BacktestRun {
  id: string;
  strategyId: string;
  strategyName: string;
  versionId: string;
  versionNo: number;
  settings: BacktestSettings;
  snapshotId: string;
  dataSource: string;
  from: string;
  to: string;
  status: RunStatus;
  progress: number;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  metrics: Metrics | null;
  /** Metrics with ambiguous trades excluded are already applied when sameCandleRule = exclude. */
  equity: EquityPoint[];
  trades: Trade[];
  warnings: ValidationMessage[];
  log: string[];
  error: string | null;
  symbolsTested: string[];
}
