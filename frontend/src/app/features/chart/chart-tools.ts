/**
 * Pure helpers of the Chart screen (phase 2): the words a user may not write, drawing shapes and the
 * conversion between a chart position and a time. Indicator values are never computed here: they
 * come from the server's shared formula module.
 */

/** The same list the server checks (ChartWords); the server's answer is the one that counts. */
const FORBIDDEN = /(?<![a-z])(buy|buys|buying|sell|sells|selling|long|short|bull|bulls|bullish|bear|bears|bearish|targets?|stop[\s_-]*loss(es)?|sl|entry|entries|exit|exits|signals?)(?![a-z])/i;
export const WORD_MESSAGE = 'This word is not allowed. This platform is for education only.';
export function wordAllowed(text: string): boolean { return !FORBIDDEN.test(text || ''); }

export type DrawType = 'trend' | 'hline' | 'vline' | 'rect' | 'fib' | 'text'
  | 'ray' | 'eline' | 'hray' | 'arrow' | 'measure' | 'fibext';
export interface DrawPoint { t: number; p: number; }
export interface Drawing { type: DrawType; points: DrawPoint[]; color: string; text?: string; locked?: boolean; }

export const DRAW_TOOLS: { type: DrawType; label: string; icon: string; points: number }[] = [
  { type: 'trend', label: 'Trend line', icon: '╱', points: 2 },
  { type: 'hline', label: 'Horizontal line', icon: '―', points: 1 },
  { type: 'vline', label: 'Vertical line', icon: '│', points: 1 },
  { type: 'rect', label: 'Rectangle', icon: '▭', points: 2 },
  { type: 'fib', label: 'Fibonacci retracement', icon: '≣', points: 2 },
  { type: 'text', label: 'Note', icon: 'T', points: 1 },
  { type: 'ray', label: 'Ray', icon: '↗', points: 2 },
  { type: 'eline', label: 'Extended line', icon: '↔', points: 2 },
  { type: 'hray', label: 'Horizontal ray', icon: '→', points: 1 },
  { type: 'arrow', label: 'Arrow', icon: '➔', points: 2 },
  { type: 'measure', label: 'Price range', icon: '⇕', points: 2 },
  { type: 'fibext', label: 'Fibonacci extension', icon: '⋮', points: 2 },
];

/** The colours a drawing may have (the server accepts only these). */
export const DRAW_COLOURS = [
  { value: '#2563eb', name: 'Blue' }, { value: '#f59e0b', name: 'Amber' }, { value: '#8b5cf6', name: 'Violet' },
  { value: '#14b8a6', name: 'Teal' }, { value: '#ec4899', name: 'Pink' }, { value: '#64748b', name: 'Grey' },
];

/** Fibonacci retracement levels, from the first point (0) to the second (1). */
export const FIB_LEVELS = [0, 0.236, 0.382, 0.5, 0.618, 0.786, 1];

/** Fibonacci extension levels: past the second point, in the direction the two points run. */
export const FIB_EXT_LEVELS = [1, 1.272, 1.414, 1.618, 2, 2.618];

/** Line colours of indicators, in the order they are added. */
export const IND_COLOURS = ['#f59e0b', '#8b5cf6', '#14b8a6', '#ec4899', '#0ea5e9', '#84cc16', '#f97316', '#a855f7', '#06b6d4', '#e11d48'];

/** Reference levels drawn in an oscillator's pane (plain numbers, no labels that read as a call). */
export const PANE_LEVELS: Record<string, number[]> = { rsi: [70, 30], stochrsi: [80, 20], macd: [0] };

/**
 * The bar position (logical index) of a time among the loaded bars, between bars where it falls
 * between them, and extended by the bar spacing before the first or after the last. So a drawing made
 * on one timeframe sits at the same moment on another.
 */
export function logicalOf(ts: number[], t: number): number | null {
  const n = ts.length;
  if (!n) return null;
  if (n === 1) return t === ts[0] ? 0 : null;
  if (t <= ts[0]) return (t - ts[0]) / (ts[1] - ts[0]);
  if (t >= ts[n - 1]) return n - 1 + (t - ts[n - 1]) / (ts[n - 1] - ts[n - 2]);
  let lo = 0, hi = n - 1;
  while (hi - lo > 1) { const m = (lo + hi) >> 1; if (ts[m] <= t) lo = m; else hi = m; }
  return lo + (t - ts[lo]) / (ts[hi] - ts[lo]);
}

/** The time at a bar position: the inverse of {@link logicalOf}. */
export function timeOfLogical(ts: number[], l: number): number | null {
  const n = ts.length;
  if (n < 2) return n ? ts[0] : null;
  if (l <= 0) return Math.round(ts[0] + l * (ts[1] - ts[0]));
  if (l >= n - 1) return Math.round(ts[n - 1] + (l - (n - 1)) * (ts[n - 1] - ts[n - 2]));
  const i = Math.floor(l);
  return Math.round(ts[i] + (l - i) * (ts[i + 1] - ts[i]));
}

/** "ema:20" from a kind and its numbers. */
export function indKey(kind: string, params: number[]): string { return params.length ? kind + ':' + params.join(':') : kind; }
