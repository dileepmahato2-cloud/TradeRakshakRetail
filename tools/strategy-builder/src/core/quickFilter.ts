// The Scanner's "Quick filters" box: a short description such as "up 4% + high volume" becomes normal clauses the
// person can see and change in the rule tree. A fixed list of phrases is matched with regular expressions; the
// text is never run as code. A phrase that is not on the list is reported back, never guessed.

import type { ConditionNode, Operand, Timeframe } from '../types/strategy';
import { indicatorOperand, newCondition, valueOperand } from './conditions';
import { FUNCTION_MAX_WINDOW } from './formula';
import { tfMinutes } from './timeframes';

export interface QuickPart { text: string; clauses: ConditionNode[]; problem?: string }
export interface QuickResult { clauses: ConditionNode[]; parts: QuickPart[]; problems: string[] }

/** The suggestion chips and the examples in the help line. */
export const QUICK_EXAMPLES = ['up 4% + high volume', 'RSI above 60 + close above EMA 20', 'close above SMA 200 + ADX above 25', '20 day high + volume 2x'];
export const QUICK_HELP = 'Try: up 4%, down 2%, up 10% in 5 days, high volume, volume 3x, volume above 5 lakh, close above 100, '
  + 'price between 100 and 500, RSI above 60, RSI below 30, close above EMA 20, EMA 9 crosses above EMA 21, MACD above average line, '
  + 'ADX above 25, 52 week high, near 20 day high, gap up, green candle, above Supertrend, above VWAP.';

const MAX_TEXT = 300, MAX_PARTS = 12;

const ma = (id: string, period: number): Operand => ({ ...indicatorOperand(id), params: { period } });
const withPeriod = (id: string, period: number | undefined, output?: string): Operand =>
  period === undefined ? indicatorOperand(id, output) : { ...indicatorOperand(id, output), params: { period } };
const f = (formula: string): Operand => ({ kind: 'formula', formula });
const num = (s: string): number => {
  const m = /^(\d+(?:\.\d+)?)\s*(k|thousand|l|lac|lakh|lakhs|cr|crore|crores|m|mn|million)?$/.exec(s.trim().toLowerCase());
  if (!m) return NaN;
  const mult: Record<string, number> = { k: 1e3, thousand: 1e3, l: 1e5, lac: 1e5, lakh: 1e5, lakhs: 1e5, cr: 1e7, crore: 1e7, crores: 1e7, m: 1e6, mn: 1e6, million: 1e6 };
  return Number(m[1]) * (m[2] ? mult[m[2]] : 1);
};
const NUM = String.raw`(\d+(?:\.\d+)?(?:\s*(?:k|thousand|lakhs?|lac|l|crores?|cr|million|mn|m))?)`;
const ABOVE = String.raw`(?:above|over|more than|greater than|>|>=|at least)`;
const BELOW = String.raw`(?:below|under|less than|<|<=|at most)`;
const MAVG = String.raw`(ema|sma|wma)\s*\(?\s*(\d{1,3})\s*\)?`;

/** How many candles of this timeframe make up n trading days (about 6.25 hourly candles a day, 5 days a week). */
function candlesFor(tf: Timeframe, n: number, unit: string): number {
  const days = /^w/.test(unit) ? n * 5 : /^mo/.test(unit) ? n * 21 : /^y/.test(unit) ? n * 250 : n;
  if (/^(candle|bar)/.test(unit)) return Math.round(n);
  if (tf === '1D') return Math.round(days);
  if (tf === '1W') return Math.max(1, Math.round(days / 5));
  if (tf === '1M') return Math.max(1, Math.round(days / 21));
  const mins = tfMinutes(tf);
  return mins ? Math.round(days * (375 / mins)) : Math.round(days);
}

type Rule = { re: RegExp; build: (m: RegExpExecArray, tf: Timeframe) => ConditionNode[] | string };

const window = (tf: Timeframe, n: number, unit: string): number | string => {
  const c = candlesFor(tf, n, unit);
  if (c < 1) return 'The number of candles must be at least 1.';
  if (c > FUNCTION_MAX_WINDOW) return `${n} ${unit} is ${c} candles on this timeframe; the most is ${FUNCTION_MAX_WINDOW}. Use a longer timeframe.`;
  return c;
};

const RULES: Rule[] = [
  // price change
  { re: new RegExp(String.raw`^(?:up|gain(?:ed|s)?|rise[sn]?|rose|change above)\s+(?:by\s+)?(\d+(?:\.\d+)?)\s*%(?:\s+in\s+(\d{1,3})\s+(days?|candles?|bars?|weeks?|months?))?$`),
    build: (m, tf) => {
      const back = m[2] ? window(tf, Number(m[2]), m[3]) : 1;
      return typeof back === 'string' ? back : [newCondition(tf, { left: f(`PCTCHANGE(Close, ${back})`), cmp: 'gte', right: valueOperand(Number(m[1])) })];
    } },
  { re: new RegExp(String.raw`^(?:down|lose|lost|loses|fall(?:s|en)?|fell|drop(?:ped|s)?|change below)\s+(?:by\s+)?(\d+(?:\.\d+)?)\s*%(?:\s+in\s+(\d{1,3})\s+(days?|candles?|bars?|weeks?|months?))?$`),
    build: (m, tf) => {
      const back = m[2] ? window(tf, Number(m[2]), m[3]) : 1;
      return typeof back === 'string' ? back : [newCondition(tf, { left: f(`PCTCHANGE(Close, ${back})`), cmp: 'lte', right: valueOperand(-Number(m[1])) })];
    } },
  // volume
  { re: /^(?:high|heavy|big|strong) volume$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('VOLUME'), cmp: 'gt', right: f('AVG_VOLUME(20) * 2') })] },
  { re: /^(?:volume\s+(\d+(?:\.\d+)?)\s*(?:x|times)(?:\s+(?:the\s+)?average)?|(\d+(?:\.\d+)?)\s*(?:x|times)\s+(?:the\s+)?(?:average\s+)?volume)$/,
    build: (m, tf) => {
      const n = Number(m[1] ?? m[2]);
      if (!(n > 0 && n <= 100)) return 'The volume multiple must be more than 0 and at most 100.';
      return [newCondition(tf, { left: indicatorOperand('VOLUME'), cmp: 'gt', right: f(`AVG_VOLUME(20) * ${n}`) })];
    } },
  { re: new RegExp(String.raw`^volume\s+${ABOVE}\s+${NUM}$`), build: (m, tf) => { const n = num(m[1]); return isFinite(n) ? [newCondition(tf, { left: indicatorOperand('VOLUME'), cmp: 'gt', right: valueOperand(n) })] : 'The volume is not a number.'; } },
  { re: new RegExp(String.raw`^volume\s+${BELOW}\s+${NUM}$`), build: (m, tf) => { const n = num(m[1]); return isFinite(n) ? [newCondition(tf, { left: indicatorOperand('VOLUME'), cmp: 'lt', right: valueOperand(n) })] : 'The volume is not a number.'; } },
  // price level
  { re: new RegExp(String.raw`^(?:price|close|ltp)\s+between\s+${NUM}\s*~\s*${NUM}$`),
    build: (m, tf) => {
      const a = num(m[1]), b = num(m[2]);
      if (!isFinite(a) || !isFinite(b)) return 'The prices are not numbers.';
      return [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'between', right: valueOperand(Math.min(a, b)), right2: valueOperand(Math.max(a, b)) })];
    } },
  { re: new RegExp(String.raw`^(?:price|close|ltp)\s+${ABOVE}\s+${NUM}$`), build: (m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gt', right: valueOperand(num(m[1])) })] },
  { re: new RegExp(String.raw`^(?:price|close|ltp)\s+${BELOW}\s+${NUM}$`), build: (m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'lt', right: valueOperand(num(m[1])) })] },
  // RSI
  { re: /^rsi\s*(?:\(?\s*(\d{1,3})\s*\)?)?\s+(?:above|over|>|more than|greater than)\s+(\d{1,3}(?:\.\d+)?)$/, build: (m, tf) => [newCondition(tf, { left: withPeriod('RSI', m[1] ? Number(m[1]) : undefined), cmp: 'gt', right: valueOperand(Number(m[2])) })] },
  { re: /^rsi\s*(?:\(?\s*(\d{1,3})\s*\)?)?\s+(?:below|under|<|less than)\s+(\d{1,3}(?:\.\d+)?)$/, build: (m, tf) => [newCondition(tf, { left: withPeriod('RSI', m[1] ? Number(m[1]) : undefined), cmp: 'lt', right: valueOperand(Number(m[2])) })] },
  { re: /^rsi\s*(?:\(?\s*(\d{1,3})\s*\)?)?\s+crosses\s+(above|below)\s+(\d{1,3}(?:\.\d+)?)$/, build: (m, tf) => [newCondition(tf, { left: withPeriod('RSI', m[1] ? Number(m[1]) : undefined), cmp: m[2] === 'above' ? 'crosses_above' : 'crosses_below', right: valueOperand(Number(m[3])) })] },
  { re: /^(?:rsi\s+)?overbought$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('RSI'), cmp: 'gt', right: valueOperand(70) })] },
  { re: /^(?:rsi\s+)?oversold$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('RSI'), cmp: 'lt', right: valueOperand(30) })] },
  // moving averages
  { re: new RegExp(String.raw`^${MAVG}\s+crosses\s+(above|below)\s+${MAVG}$`),
    build: (m, tf) => [newCondition(tf, { left: ma(m[1].toUpperCase(), Number(m[2])), cmp: m[3] === 'above' ? 'crosses_above' : 'crosses_below', right: ma(m[4].toUpperCase(), Number(m[5])) })] },
  { re: new RegExp(String.raw`^${MAVG}\s+(above|over|below|under)\s+${MAVG}$`),
    build: (m, tf) => [newCondition(tf, { left: ma(m[1].toUpperCase(), Number(m[2])), cmp: /above|over/.test(m[3]) ? 'gt' : 'lt', right: ma(m[4].toUpperCase(), Number(m[5])) })] },
  { re: new RegExp(String.raw`^(?:(?:price|close)\s+)?crosses\s+(above|below)\s+${MAVG}$`),
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: m[1] === 'above' ? 'crosses_above' : 'crosses_below', right: ma(m[2].toUpperCase(), Number(m[3])) })] },
  { re: new RegExp(String.raw`^(?:(?:price|close)\s+)?(above|over|below|under)\s+${MAVG}$`),
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: /above|over/.test(m[1]) ? 'gt' : 'lt', right: ma(m[2].toUpperCase(), Number(m[3])) })] },
  { re: /^(?:(?:price|close)\s+)?(above|over|below|under)\s+(?:the\s+)?(\d{1,3})\s*(?:-?\s*(?:day|candle|period))?\s*(ema|sma|wma|moving average|ma)$/,
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: /above|over/.test(m[1]) ? 'gt' : 'lt', right: ma(m[3] === 'ema' || m[3] === 'wma' ? m[3].toUpperCase() : 'SMA', Number(m[2])) })] },
  { re: /^golden cross$/, build: (_m, tf) => [newCondition(tf, { left: ma('SMA', 50), cmp: 'crosses_above', right: ma('SMA', 200) })] },
  { re: /^death cross$/, build: (_m, tf) => [newCondition(tf, { left: ma('SMA', 50), cmp: 'crosses_below', right: ma('SMA', 200) })] },
  // MACD, ADX, Supertrend, VWAP
  { re: /^macd(?:\s+line)?\s+(above|below)\s+(?:its\s+)?(?:the\s+)?(?:average|signal)(?:\s+line)?$/,
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('MACD', 'line'), cmp: m[1] === 'above' ? 'gt' : 'lt', right: indicatorOperand('MACD', 'signal') })] },
  { re: /^macd(?:\s+line)?\s+crosses\s+(above|below)\s+(?:its\s+)?(?:the\s+)?(?:average|signal)(?:\s+line)?$/,
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('MACD', 'line'), cmp: m[1] === 'above' ? 'crosses_above' : 'crosses_below', right: indicatorOperand('MACD', 'signal') })] },
  { re: /^macd(?:\s+line)?\s+(above|below)\s+(?:zero|0)$/,
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('MACD', 'line'), cmp: m[1] === 'above' ? 'gt' : 'lt', right: valueOperand(0) })] },
  { re: /^adx\s*(?:\(?\s*(\d{1,3})\s*\)?)?\s+(above|over|>|below|under|<)\s+(\d{1,3}(?:\.\d+)?)$/,
    build: (m, tf) => [newCondition(tf, { left: withPeriod('ADX', m[1] ? Number(m[1]) : undefined, 'adx'), cmp: /above|over|>/.test(m[2]) ? 'gt' : 'lt', right: valueOperand(Number(m[3])) })] },
  { re: /^(?:(?:price|close)\s+)?(above|below)\s+supertrend$/,
    build: (m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: m[1] === 'above' ? 'gt' : 'lt', right: indicatorOperand('SUPERTREND', 'value') })] },
  { re: /^(?:(?:price|close)\s+)?(above|below)\s+vwap$/,
    build: (m, tf) => tfMinutes(tf) ? [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: m[1] === 'above' ? 'gt' : 'lt', right: indicatorOperand('VWAP') })] : 'VWAP is a session value: choose an intraday timeframe first.' },
  // highs and lows
  { re: /^(?:at\s+(?:a\s+)?|new\s+|made\s+(?:a\s+)?)?(\d{1,3})\s*-?\s*(days?|candles?|bars?|weeks?|months?|years?)\s+(high|low)$/,
    build: (m, tf) => {
      const n = window(tf, Number(m[1]), m[2]);
      if (typeof n === 'string') return n;
      return m[3] === 'high' ? [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gte', right: f(`HIGHEST(High, ${n})`) })]
        : [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'lte', right: f(`LOWEST(Low, ${n})`) })];
    } },
  { re: /^near\s+(?:a\s+|the\s+)?(\d{1,3})\s*-?\s*(days?|candles?|bars?|weeks?|months?|years?)\s+(high|low)$/,
    build: (m, tf) => {
      const n = window(tf, Number(m[1]), m[2]);
      if (typeof n === 'string') return n;
      return m[3] === 'high' ? [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gte', right: f(`HIGHEST(High, ${n}) * 0.95`) })]
        : [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'lte', right: f(`LOWEST(Low, ${n}) * 1.05`) })];
    } },
  // candles
  { re: /^gap\s*up$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('OPEN'), cmp: 'gt', right: f('AGO(High, 1)') })] },
  { re: /^gap\s*down$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('OPEN'), cmp: 'lt', right: f('AGO(Low, 1)') })] },
  { re: /^(?:green|up|rising) candle$|^close above open$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'gt', right: indicatorOperand('OPEN') })] },
  { re: /^(?:red|down|falling) candle$|^close below open$/, build: (_m, tf) => [newCondition(tf, { left: indicatorOperand('CLOSE'), cmp: 'lt', right: indicatorOperand('OPEN') })] },
];

/** Lower case, single spaces, "between 100 and 500" kept together, then split on + , ; & and "and". */
export function splitQuick(text: string): string[] {
  const t = String(text ?? '').slice(0, MAX_TEXT).toLowerCase()
    .replace(/[‐-―]/g, '-').replace(/\s+/g, ' ')
    .replace(/between\s+([\d.]+\s*[a-z]*)\s+(?:and|to|-)\s+([\d.]+)/g, 'between $1~$2');
  return t.split(/\s*(?:\+|,|;|&|\band\b|\bwith\b)\s*/).map((x) => x.trim().replace(/^(?:stocks?|shares?)\s+/, '').replace(/[.!?]+$/, '')).filter(Boolean);
}

/** Turns the text into clauses on {@code tf}; every phrase not understood is named, with the list of phrases that work. */
export function parseQuickFilter(text: string, tf: Timeframe): QuickResult {
  const parts: QuickPart[] = [];
  const raw = splitQuick(text);
  if (!raw.length) return { clauses: [], parts, problems: ['Describe a filter first. ' + QUICK_HELP] };
  if (raw.length > MAX_PARTS) return { clauses: [], parts, problems: [`At most ${MAX_PARTS} phrases at a time.`] };
  for (const p of raw) {
    let done: QuickPart | null = null;
    for (const r of RULES) {
      const m = r.re.exec(p);
      if (!m) continue;
      const out = r.build(m, tf);
      done = typeof out === 'string' ? { text: p.replace('~', ' and '), clauses: [], problem: out } : { text: p.replace('~', ' and '), clauses: out };
      break;
    }
    parts.push(done ?? { text: p.replace('~', ' and '), clauses: [], problem: `"${p.replace('~', ' and ')}" is not a phrase the box knows.` });
  }
  const problems = parts.filter((x) => x.problem).map((x) => x.problem!);
  if (parts.some((x) => x.problem && /not a phrase/.test(x.problem))) problems.push(QUICK_HELP);
  return { clauses: parts.flatMap((x) => x.clauses), parts, problems };
}
