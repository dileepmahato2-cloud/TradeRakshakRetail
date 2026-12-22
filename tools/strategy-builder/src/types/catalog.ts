import type { Comparator } from './strategy';

export type IndicatorCategory =
  | 'Price & candle' | 'Moving averages' | 'Momentum' | 'Trend'
  | 'Volatility' | 'Volume' | 'Pivots & Ichimoku';

export interface ParamDef {
  key: string;
  label: string;
  default: number;
  min: number;
  max: number;
  step: number;
}

export interface OutputDef {
  key: string;
  label: string;
}

/** Serializable catalog entry as returned by GET /api/sb/catalog/indicators. */
export interface IndicatorMeta {
  id: string;
  name: string;
  short: string;
  category: IndicatorCategory;
  description: string;
  outputs: OutputDef[];
  params: ParamDef[];
  intradayOnly: boolean;
  /**
   * The outputs are the same average read on another price ("EMA of High"). The first output is the
   * close, the reading every rule saved before had, so it is written without its label: "EMA(20)",
   * never "EMA(20) of Close".
   */
  sourceOutputs?: boolean;
}

export interface ComparatorMeta {
  id: Comparator;
  label: string;
  symbol: string;
  needsRight: boolean;
  needsRight2: boolean;
  needsN: boolean;
}

export const COMPARATORS: ComparatorMeta[] = [
  { id: 'gt', label: 'Greater than', symbol: '>', needsRight: true, needsRight2: false, needsN: false },
  { id: 'lt', label: 'Less than', symbol: '<', needsRight: true, needsRight2: false, needsN: false },
  { id: 'gte', label: 'Greater than or equal', symbol: '>=', needsRight: true, needsRight2: false, needsN: false },
  { id: 'lte', label: 'Less than or equal', symbol: '<=', needsRight: true, needsRight2: false, needsN: false },
  { id: 'eq', label: 'Equal to', symbol: '=', needsRight: true, needsRight2: false, needsN: false },
  { id: 'neq', label: 'Not equal to', symbol: '≠', needsRight: true, needsRight2: false, needsN: false },
  { id: 'crosses_above', label: 'Crosses above', symbol: 'crosses above', needsRight: true, needsRight2: false, needsN: false },
  { id: 'crosses_below', label: 'Crosses below', symbol: 'crosses below', needsRight: true, needsRight2: false, needsN: false },
  { id: 'between', label: 'Between', symbol: 'between', needsRight: true, needsRight2: true, needsN: false },
  { id: 'increasing', label: 'Increasing for n bars', symbol: 'increasing', needsRight: false, needsRight2: false, needsN: true },
  { id: 'decreasing', label: 'Decreasing for n bars', symbol: 'decreasing', needsRight: false, needsRight2: false, needsN: true },
];

export const comparatorMeta = (id: Comparator): ComparatorMeta =>
  COMPARATORS.find((c) => c.id === id) ?? COMPARATORS[0];
