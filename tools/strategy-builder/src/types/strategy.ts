// Strategy definition types. Mirrors the "Strategy definition JSON" in the
// functional specification (Section 8) and the LLD interfaces (HLD & LLD tab, Section 5).

export type Segment = 'NSE_EQ' | 'NSE_FO' | 'BSE_EQ' | 'MCX';
export type TradingStyle = 'INTRADAY' | 'BTST' | 'SWING' | 'POSITIONAL' | 'LONG_TERM';
export type Direction = 'LONG' | 'SHORT' | 'BOTH';
export type UniverseId = 'NIFTY50' | 'NIFTY100' | 'NIFTY200' | 'NIFTY500' | 'FNO' | 'WATCHLIST' | 'SINGLE';
/** The fixed list the strategy wizard offers. */
export type KnownTimeframe = '1m' | '3m' | '5m' | '15m' | '30m' | '1h' | '2h' | '4h' | '1D' | '1W' | '1M';
/** Any width of N minutes or N hours is allowed in rules: the Scanner offers whatever candles are stored. */
export type Timeframe = KnownTimeframe | `${number}m` | `${number}h`;
export type StrategyStatus = 'DRAFT' | 'SAVED' | 'BACKTESTED' | 'PAPER' | 'ARCHIVED';

export type Comparator =
  | 'gt' | 'lt' | 'gte' | 'lte' | 'eq' | 'neq'
  | 'crosses_above' | 'crosses_below'
  | 'between' | 'increasing' | 'decreasing';

export type CandleRef = 'completed' | 'current';

/** One side of a comparison: an indicator/price field output, a fixed number, or a custom formula. */
export interface Operand {
  kind: 'indicator' | 'value' | 'formula';
  /** Custom formula text, e.g. "(Close - EMA(20)) / ATR(14)" (kind = formula). */
  formula?: string;
  /** Catalog id, e.g. "RSI", "EMA", "CLOSE". */
  id?: string;
  /** Output key for multi-output indicators, e.g. "signal" for MACD. */
  output?: string;
  params?: Record<string, number>;
  value?: number;
  /**
   * The timeframe this side is read on, when it differs from the clause's. The specification writes
   * a clause as "[timeframe] indicator [operator] [Number | another [timeframe] indicator]", so each
   * side may name its own - "Weekly Close crossed above 1 week ago Max(36, Weekly High)" reads the
   * right side on its own candles. Absent means "the clause's timeframe", so every scan saved before
   * this existed behaves exactly as it did.
   */
  tf?: Timeframe;
  /**
   * Extra candles back for this side alone, in ITS OWN timeframe, added to the clause's offset.
   * Absent or 0 means the clause's candle. This is what "1 week ago" is on a weekly side.
   */
  offset?: number;
  /**
   * This side's value is multiplied by this number before the comparison: Close × 1.05. Absent or 1
   * means no change, so every rule saved before it existed gives exactly the same answer.
   */
  multiplier?: number;
}

export interface ConditionNode {
  type: 'condition';
  id: string;
  left: Operand;
  cmp: Comparator;
  right: Operand;
  /** Upper bound for "between". */
  right2?: Operand;
  /** Bar count for increasing / decreasing. */
  n?: number;
  tf: Timeframe;
  candle: CandleRef;
  /** Bars back from the evaluated candle (0 = evaluated candle). */
  offset: number;
  enabled: boolean;
}

export type Join = 'AND' | 'OR';

/**
 * A list of conditions joined by AND / OR connectors, like a written formula.
 * joins[i] is the connector placed before items[i] (joins[0] is unused). When joins is
 * missing (strategies saved before connectors existed) every connector equals `op`.
 * AND is applied before OR, as in ordinary logic: A AND B OR C means (A AND B) OR C.
 * A nested GroupNode is a bracket: ( ... ).
 */
export interface GroupNode {
  type: 'group';
  id: string;
  op: Join;
  joins?: Join[];
  items: Array<ConditionNode | GroupNode>;
  enabled: boolean;
  /**
   * "Any N of the below": with op OR, at least this many enabled items must be met (2 = any 2). The
   * connectors are then ignored and the items count as one flat list. Missing or 1 = any one (plain OR).
   */
  atLeast?: number;
}

export type TreeNode = ConditionNode | GroupNode;

export type PriceLevelType = 'pct' | 'price' | 'atr';

export interface PriceLevel {
  type: PriceLevelType;
  value: number;
}

export interface StrategySetup {
  segment: Segment;
  style: TradingStyle;
  direction: Direction;
  universe: UniverseId;
  /** Used when universe is WATCHLIST or SINGLE. */
  symbols: string[];
  timeframe: Timeframe;
}

export interface EntryRules {
  long: GroupNode;
  short: GroupNode;
  timing: 'next_open' | 'signal_close';
  orderType: 'market' | 'limit' | 'stop';
  /** Limit/stop distance from signal close, in % (limit below for long, stop above for long). */
  orderOffsetPct: number;
  maxSlippagePct: number;
  window: { from: string; to: string };
  reentry: 'allow' | 'once_per_day';
}

export interface ExitRules {
  stopLoss: PriceLevel | null;
  target: PriceLevel | null;
  trailing: { type: 'pct' | 'atr'; value: number; activateAfterPct: number } | null;
  indicatorExitLong: GroupNode;
  indicatorExitShort: GroupNode;
  oppositeSignal: boolean;
  timeExit: string | null;
  maxHoldBars: number | null;
  eodExit: string;
}

export interface StrategyDefinition {
  schemaVersion: 1;
  setup: StrategySetup;
  entry: EntryRules;
  exit: ExitRules;
}

export interface StrategyMeta {
  name: string;
  description: string;
  tags: string[];
}

export interface Strategy extends StrategyMeta {
  id: string;
  userId: string;
  status: StrategyStatus;
  currentVersionId: string | null;
  currentVersionNo: number;
  /** Unsaved working copy (autosaved). Null when the editor has nothing pending. */
  draft: StrategyDefinition | null;
  lastBacktest: { runId: string; netReturnPct: number; maxDrawdownPct: number; finishedAt: string } | null;
  /** Starred into the user's strategy watchlist. */
  watched?: boolean;
  /** Whether the current version can be paper traded now, and why not. */
  paper?: { ok: boolean; reason: string };
  createdAt: string;
  updatedAt: string;
}

export interface StrategyVersion {
  id: string;
  strategyId: string;
  versionNo: number;
  definition: StrategyDefinition;
  meta: StrategyMeta;
  changeNote: string;
  createdAt: string;
}
