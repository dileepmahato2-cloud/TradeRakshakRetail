// The rule engine in a Web Worker, so judging 10 rules on 5,000 candles never blocks the chart.
// Messages in:  { id, rules: [{ key, rule }], candles: [t, o, h, l, c, v, ...], baseTf, lastPartial, sessions?, limits?, explainAt? }
// Messages out: { id, results: [{ key, met: number[] (candle indexes), firstMet, warmup, error? }], explained? }
// Candle times are IST wall-clock written as UTC epoch ms. Only closed candles are judged.
import type { Candle } from '../types/backtest';
import type { Timeframe } from '../types/strategy';
import { closedCandles, DEFAULT_LIMITS, evaluateRule, explain, ruleContext, RuleError, type RuleDefinition, type RuleLimits } from '../core/rules';
import { isoToTs, type TradingCalendar } from '../core/timeframes';

interface Job {
  id: number;
  rules: Array<{ key: string; rule: RuleDefinition }>;
  candles: number[];
  baseTf: Timeframe;
  lastPartial: boolean;
  sessions?: string[];
  limits?: Partial<RuleLimits>;
  /** Candle indexes to explain (hover, info table), per rule key. */
  explainAt?: Record<string, number[]>;
}

self.onmessage = (ev: MessageEvent<Job>) => {
  const job = ev.data;
  const all: Candle[] = [];
  for (let i = 0; i < job.candles.length; i += 6) all.push({ t: job.candles[i], o: job.candles[i + 1], h: job.candles[i + 2], l: job.candles[i + 3], c: job.candles[i + 4], v: job.candles[i + 5] });
  const candles = closedCandles(all, job.lastPartial);
  const days = new Set((job.sessions ?? []).map(isoToTs));
  const calendar: TradingCalendar = { name: 'sessions', isTradingDay: (t) => (days.size ? days.has(t) : ![0, 6].includes(new Date(t).getUTCDay())) };
  const limits: RuleLimits = { ...DEFAULT_LIMITS, ...(job.limits ?? {}) };
  let ctx;
  try { ctx = ruleContext('chart', candles, job.baseTf, calendar, limits); }
  catch (e) { (self as unknown as Worker).postMessage({ id: job.id, error: e instanceof Error ? e.message : String(e) }); return; }
  const results = job.rules.map(({ key, rule }) => {
    try {
      const r = evaluateRule(rule, ctx!, limits);
      const met: number[] = [];
      r.met.forEach((v, i) => { if (v) met.push(i); });
      const ex = (job.explainAt?.[key] ?? []).filter((i) => i >= 0 && i < ctx!.n).map((i) => ({ i, ...explain(rule, ctx!, i) }));
      return { key, met, firstMet: r.firstMet, warmup: r.warmup, millis: r.millis, explained: ex };
    } catch (e) {
      return { key, error: e instanceof RuleError || e instanceof Error ? e.message : String(e), met: [], firstMet: [], warmup: 0, explained: [] };
    }
  });
  (self as unknown as Worker).postMessage({ id: job.id, closed: candles.length, results });
};
