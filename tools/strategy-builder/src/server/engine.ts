/// <reference types="node" />
// The engine as a program the server runs, one process per job (built by npm run build:server).
//
//   standard input   one JSON value per line. First the request, then for jobs that need prices one
//                    line per stock: ["TCS", [t, o, h, l, c, v, t, o, h, l, c, v, …]].
//   standard output  {"progress": 40} as often as it changes, then {"ok": …} or {"error": "…"}.
//
// It has no network, no database and no files: everything it knows arrives on its input. The same
// src/core and src/engine run here and in the tests.

import { createInterface } from 'node:readline';
import { segmentAvailable, styleAvailable, timeframeAvailable } from '../core/availability';
import { treeLookback } from '../core/conditions';
import { catalogMeta } from '../core/indicators';
import { computeMetrics } from '../core/metrics';
import { isoToTs, isTimeframe, TIMEFRAME_LABEL, type TradingCalendar } from '../core/timeframes';
import { strategyCandles } from '../core/universe';
import { validateDefinition, validateMeta, validateSettings } from '../core/validation';
import { runBacktest } from '../engine/backtest';
import { catalogForRules } from '../core/ruleCatalog';
import { assertRuleShape, backtestSymbols, checkRule, closedCandles, DEFAULT_LIMITS, RuleError, ruleText, scanSymbols, withoutClauses, type RuleDefinition, type RuleLimits } from '../core/rules';
import type { Timeframe } from '../types/strategy';
import { applyValues, combinationCount, listTunables, runOptimization, validateConfig, type OptimizeConfig } from '../engine/optimize';
import type { BacktestSettings, Candle, ValidationMessage } from '../types/backtest';
import type { StrategyDefinition, StrategyMeta } from '../types/strategy';

interface Request {
  op: 'catalog' | 'check' | 'variant' | 'backtest' | 'optimize' | 'paper' | 'rule_catalog' | 'rule_check' | 'scan';
  definition: StrategyDefinition;
  /** rule_check and scan: the rule, the candles' timeframe, and the limits the login's role allows. */
  rule?: RuleDefinition;
  baseTf?: Timeframe;
  limits?: Partial<RuleLimits>;
  /** scan: symbols whose last candle is still in progress (it is dropped, never judged). */
  partial?: string[];
  /** rule_check and scan: clause ids the person chose to ignore (a column the chart cannot work out). */
  ignore?: string[];
  meta?: StrategyMeta;
  settings?: BacktestSettings;
  config?: OptimizeConfig;
  values?: Record<string, number>;
  versionNo?: number;
  from?: string;
  /** backtest (rule): the range of candle start times judged, epoch ms of the IST wall clock written as UTC. */
  fromMs?: number;
  toMs?: number;
  to?: string;
  /** Trading days, past and near future, as ISO dates. The only calendar the engine has. */
  sessions?: string[];
}

const MAX_SIGNALS = 400;
const MAX_LOG = 500;

/** What this release has no prices for. The wizard shows these as disabled; a request can still ask. */
function availability(def: StrategyDefinition): ValidationMessage[] {
  const out: ValidationMessage[] = [];
  const err = (message: string, path: string) => out.push({ code: 'V27', level: 'error', message, path });
  if (!segmentAvailable(def.setup.segment)) err('Only NSE Equity has price data so far.', 'setup.segment');
  if (!timeframeAvailable(def.setup.timeframe)) err(`There is no ${TIMEFRAME_LABEL[def.setup.timeframe] ?? def.setup.timeframe} price data yet. Choose Daily or Weekly.`, 'setup.timeframe');
  if (!styleAvailable(def.setup.style)) err('Intraday strategies need intraday prices, which are not available yet.', 'setup.style');
  return out;
}

function check(r: Request) {
  const def = r.definition;
  const messages = [...(r.meta ? validateMeta(r.meta) : []), ...validateDefinition(def), ...availability(def)];
  const tunables = listTunables(def);
  return {
    messages,
    settingsMessages: r.settings ? validateSettings(r.settings, def) : [],
    configErrors: r.config ? validateConfig(r.config, tunables) : [],
    combinations: r.config ? combinationCount(r.config.ranges) : 0,
    lookbackBars: Math.max(...[def.entry.long, def.entry.short, def.exit.indicatorExitLong, def.exit.indicatorExitShort].map(treeLookback)),
    tunables,
  };
}

async function job(r: Request, daily: Map<string, Candle[]>, progress: (p: number) => void) {
  const def = r.definition;
  const days = new Set((r.sessions ?? []).map(isoToTs));
  const calendar: TradingCalendar = { name: 'Exchange sessions', isTradingDay: (t) => days.has(t) };
  const data = new Map([...daily].map(([s, c]) => [s, strategyCandles(c, def.setup.timeframe, calendar)]));
  const base = { definition: def, settings: r.settings!, data, calendar, from: r.from!, to: r.to! };

  if (r.op === 'optimize') {
    return runOptimization({ ...base, config: r.config!, tunables: listTunables(def), onProgress: progress });
  }
  const paper = r.op === 'paper';
  const out = await runBacktest({ ...base, versionNo: r.versionNo ?? 1, onProgress: progress, closeAtEnd: !paper, collectSignals: paper });
  if (!paper) return { trades: out.trades, equity: out.equity, metrics: out.metrics, warnings: out.warnings, log: out.log.slice(0, MAX_LOG) };
  return {
    trades: out.trades, equity: out.equity, openPositions: out.openPositions, pendingOrders: out.pendingOrders,
    signals: [...out.signals].reverse().slice(0, MAX_SIGNALS),
    metrics: computeMetrics(out.trades, out.equity, r.settings!.capital, isoToTs(r.from!), isoToTs(r.to!)),
  };
}

const write = (x: unknown) => new Promise<void>((done) => { process.stdout.write(`${JSON.stringify(x)}\n`, () => done()); });

async function main() {
  let request: Request | null = null;
  const daily = new Map<string, Candle[]>();
  for await (const line of createInterface({ input: process.stdin, crlfDelay: Infinity })) {
    if (!line) continue;
    const x = JSON.parse(line);
    if (!request) { request = x as Request; continue; }
    const [symbol, v] = x as [string, number[]];
    const candles: Candle[] = [];
    for (let i = 0; i < v.length; i += 6) candles.push({ t: v[i], o: v[i + 1], h: v[i + 2], l: v[i + 3], c: v[i + 4], v: v[i + 5] });
    daily.set(symbol, candles);
  }
  if (!request) throw new Error('No request.');
  const sessions = new Set((request.sessions ?? []).map(isoToTs));
  const calendar: TradingCalendar = { name: 'Exchange sessions', isTradingDay: (t) => (sessions.size ? sessions.has(t) : ![0, 6].includes(new Date(t).getUTCDay())) };
  const limits: RuleLimits = { ...DEFAULT_LIMITS, ...(request.limits ?? {}) };
  switch (request.op) {
    case 'catalog': return catalogMeta();
    case 'rule_catalog': return catalogForRules();
    case 'rule_check': {
      assertRuleShape(request.rule);
      const tf = request.baseTf ?? request.rule!.timeframe;
      const rule = withoutClauses(request.rule!, request.ignore ?? []);
      return { problems: checkRule(rule, tf, limits), text: ruleText(rule, tf) };
    }
    case 'scan': {
      assertRuleShape(request.rule);
      const tf = request.baseTf ?? request.rule!.timeframe;
      const partial = new Set(request.partial ?? []);
      // A line named "TCS@1D" carries TCS's stored candles of a longer timeframe (real data wins over built).
      const data = new Map<string, Candle[]>();
      const extras = new Map<string, Map<Timeframe, Candle[]>>();
      for (const [name, c] of daily) {
        const at = name.lastIndexOf('@');
        const closed = closedCandles(c, partial.has(name));
        if (at < 0) { data.set(name, closed); continue; }
        const sym = name.slice(0, at), xtf = name.slice(at + 1);
        if (!isTimeframe(xtf)) continue;
        if (!extras.has(sym)) extras.set(sym, new Map());
        extras.get(sym)!.set(xtf, closed);
      }
      const rule = withoutClauses(request.rule!, request.ignore ?? []);
      return { rows: scanSymbols(rule, data, tf, calendar, limits, extras), text: ruleText(rule, tf) };
    }
    case 'backtest': {
      assertRuleShape(request.rule);
      const tf = request.baseTf ?? request.rule!.timeframe;
      const partial = new Set(request.partial ?? []);
      const data = new Map<string, Candle[]>();
      const extras = new Map<string, Map<Timeframe, Candle[]>>();
      for (const [name, c] of daily) {
        const at = name.lastIndexOf('@');
        const closed = closedCandles(c, partial.has(name));
        if (at < 0) { data.set(name, closed); continue; }
        const sym = name.slice(0, at), xtf = name.slice(at + 1);
        if (!isTimeframe(xtf)) continue;
        if (!extras.has(sym)) extras.set(sym, new Map());
        extras.get(sym)!.set(xtf, closed);
      }
      const rule = withoutClauses(request.rule!, request.ignore ?? []);
      const from = Number(request.fromMs), to = Number(request.toMs);
      if (!Number.isFinite(from) || !Number.isFinite(to) || from > to) throw new RuleError('Choose a start date on or before the end date.');
      return { rows: backtestSymbols(rule, data, tf, calendar, from, to, limits, extras), text: ruleText(rule, tf) };
    }
    case 'check': return check(request);
    case 'variant': return applyValues(request.definition, request.values ?? {});
    default: {
      let last = 0;
      return job(request, daily, (p) => { if (p > last) { last = p; void write({ progress: p }); } });
    }
  }
}

main().then((ok) => write({ ok })).catch((e: unknown) => write({ error: e instanceof Error ? e.message : String(e) }));
