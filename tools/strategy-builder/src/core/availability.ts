// What the first release covers: daily and weekly NSE equity. Everything else stays visible in the
// wizard but disabled, with the reason beside it, until the market data for it exists. Widening
// the release means adding to these lists.

import type { Segment, Timeframe, TradingStyle } from '../types/strategy';

export const AVAILABLE_SEGMENTS: Segment[] = ['NSE_EQ'];
export const AVAILABLE_TIMEFRAMES: Timeframe[] = ['1D', '1W'];
export const NO_DATA_YET = 'No data yet';

export const segmentAvailable = (s: Segment): boolean => AVAILABLE_SEGMENTS.includes(s);
export const timeframeAvailable = (tf: Timeframe): boolean => AVAILABLE_TIMEFRAMES.includes(tf);
/** Intraday style needs candles shorter than a day. */
export const styleAvailable = (s: TradingStyle): boolean => s !== 'INTRADAY';
