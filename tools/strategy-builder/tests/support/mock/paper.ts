// Paper trading and live signal monitoring (spec Section 16).
// A session runs one saved, backtested strategy version on a candle feed and records
// simulated entries and exits. It never places orders.
//
// Feed: this build replays the demo history candle by candle ("replay feed"), as if each
// candle had just closed. In production the same session code is driven by the market-data
// service's live candle-close events instead of the replay timer.

import type {
  BacktestSettings, EquityPoint, Metrics, OpenPosition, SignalEvent, Trade,
} from '../../../src/types/backtest';
import type { Strategy, StrategyDefinition } from '../../../src/types/strategy';
import { SymbolContext, treeLookback } from '../../../src/core/conditions';
import { defaultSettings } from '../../../src/core/defaults';
import { computeMetrics } from '../../../src/core/metrics';
import { DAY_MS, isoToTs, tsToIso } from '../../../src/core/timeframes';
import { DATA_END, DEMO_CALENDAR } from '../demoData';
import { coverageReport, loadCandles } from '../marketData';
import { runBacktest } from '../../../src/engine/backtest';
import { api, ApiError, internal, PLAN_LIMITS } from './client';
import { events } from './events';
import { load, save } from './storage';

export type PaperStatus = 'RUNNING' | 'PAUSED' | 'STOPPED';
export type FeedState = 'live' | 'waiting' | 'stale' | 'paused' | 'stopped';

export interface PaperSession {
  id: string;
  strategyId: string;
  strategyName: string;
  versionId: string;
  versionNo: number;
  settings: BacktestSettings;
  symbols: string[];
  startDate: string;
  /** Last candle the session has processed (ISO date). */
  cursor: string;
  speedMs: number;
  status: PaperStatus;
  feed: { state: FeedState; lastTickAt: string | null; note: string };
  /** Demo control: when true the replay feed stops sending candles, to show stale-feed handling. */
  outage: boolean;
  createdAt: string;
  stoppedAt: string | null;
  candlesProcessed: number;
  equity: EquityPoint[];
  trades: Trade[];
  openPositions: OpenPosition[];
  pendingOrders: Array<{ symbol: string; direction: 'LONG' | 'SHORT'; qty: number; signalTs: number }>;
  signals: SignalEvent[];
  metrics: Metrics | null;
  /** Backtest of the same version the paper results are compared with. */
  expectation: { runId: string; from: string; to: string; metrics: Metrics } | null;
}

export const FEED_SOURCE = 'Replay feed (demo history, one candle per tick)';
const MAX_SIGNALS = 400;

let sessions: PaperSession[] = load<PaperSession[]>('paperSessions', []);
for (const s of sessions) {
  if (s.status === 'RUNNING') {
    s.status = 'PAUSED';
    s.feed = { state: 'paused', lastTickAt: s.feed.lastTickAt, note: 'Paused because the page was closed. Resume to continue.' };
  }
}
const timers = new Map<string, ReturnType<typeof setInterval>>();
const caches = new Map<string, Map<string, SymbolContext>>();
const busy = new Set<string>();

function persist() {
  const slim = sessions.map((s) => ({ ...s, signals: s.signals.slice(0, MAX_SIGNALS) }));
  if (!save('paperSessions', slim)) save('paperSessions', slim.map((s) => ({ ...s, signals: s.signals.slice(0, 100) })));
}

const emit = (s: PaperSession) => events.emit({ type: 'paper.updated', session: internal.clone(s) });

function nextCandle(afterIso: string): string | null {
  let t = isoToTs(afterIso) + DAY_MS;
  const end = isoToTs(DATA_END);
  while (t <= end && !DEMO_CALENDAR.isTradingDay(t)) t += DAY_MS;
  return t <= end ? tsToIso(t) : null;
}

function prevTradingDay(iso: string, n: number): string {
  let t = isoToTs(iso);
  let k = 0;
  while (k < n) { t -= DAY_MS; if (DEMO_CALENDAR.isTradingDay(t)) k++; }
  return tsToIso(t);
}

function syncStrategyStatus(strategyId: string) {
  const s = internal.findStrategy(strategyId);
  const active = sessions.some((x) => x.strategyId === strategyId && x.status !== 'STOPPED');
  if (active && s.status !== 'ARCHIVED') s.status = 'PAPER';
  else if (!active && s.status === 'PAPER') s.status = s.lastBacktest ? 'BACKTESTED' : 'SAVED';
  internal.touch(s);
}

/** Recomputes the session from its start to the cursor (deterministic, so identical to stepping). */
async function recompute(s: PaperSession) {
  const v = sessionsDefinition(s);
  if (!v) return;
  let cache = caches.get(s.id);
  if (!cache) { cache = new Map(); caches.set(s.id, cache); }
  const out = await runBacktest({
    definition: v, versionNo: s.versionNo, settings: s.settings,
    data: loadCandles(s.symbols, s.cursor, v.setup.timeframe), calendar: DEMO_CALENDAR,
    from: s.startDate, to: s.cursor, closeAtEnd: false, collectSignals: true, contextCache: cache,
  });
  s.equity = out.equity;
  s.trades = out.trades;
  s.openPositions = out.openPositions;
  s.pendingOrders = out.pendingOrders;
  s.signals = [...out.signals].reverse().slice(0, MAX_SIGNALS);
  s.metrics = computeMetrics(out.trades, out.equity, s.settings.capital, isoToTs(s.startDate), isoToTs(s.cursor));
}

const definitions = new Map<string, StrategyDefinition>();
function sessionsDefinition(s: PaperSession) {
  return definitions.get(s.versionId) ?? null;
}

type Listener = (s: PaperSession, fresh: SignalEvent[]) => void;
const signalListeners = new Set<Listener>();

async function tick(id: string) {
  const s = sessions.find((x) => x.id === id);
  if (!s || s.status !== 'RUNNING' || busy.has(id)) return;
  const now = Date.now();
  const last = s.feed.lastTickAt ? Date.parse(s.feed.lastTickAt) : now;
  if (s.outage) {
    // No candle arrived. After more than 2 candle intervals the feed is stale and signals pause.
    if (now - last > 2 * s.speedMs + 250) {
      s.status = 'PAUSED';
      s.feed = { state: 'stale', lastTickAt: s.feed.lastTickAt, note: 'No new candle for more than 2 intervals. Signals paused automatically.' };
      stopTimer(id);
      persist(); emit(s);
      for (const fn of signalListeners) fn(s, []);
    }
    return;
  }
  const next = nextCandle(s.cursor);
  if (!next) {
    if (s.feed.state !== 'waiting') {
      s.feed = { state: 'waiting', lastTickAt: new Date(now).toISOString(), note: 'Up to date with the latest candle. Waiting for the next one.' };
      persist(); emit(s);
    }
    return;
  }
  busy.add(id);
  try {
    const before = new Set(s.signals.map((x) => `${x.ts}|${x.symbol}|${x.kind}`));
    s.cursor = next;
    s.candlesProcessed++;
    await recompute(s);
    s.feed = { state: 'live', lastTickAt: new Date().toISOString(), note: `Candle of ${next} closed.` };
    const fresh = s.signals.filter((x) => !before.has(`${x.ts}|${x.symbol}|${x.kind}`));
    persist(); emit(s);
    if (fresh.length) for (const fn of signalListeners) fn(s, fresh);
  } finally {
    busy.delete(id);
  }
}

function startTimer(s: PaperSession) {
  stopTimer(s.id);
  timers.set(s.id, setInterval(() => { void tick(s.id); }, s.speedMs));
}
function stopTimer(id: string) {
  const t = timers.get(id);
  if (t) clearInterval(t);
  timers.delete(id);
}

async function ensureDefinition(s: PaperSession): Promise<boolean> {
  if (definitions.has(s.versionId)) return true;
  const st = internal.findStrategy(s.strategyId);
  const cur = internal.currentVersion(st);
  if (cur?.id === s.versionId) { definitions.set(s.versionId, cur.definition); return true; }
  // Older version: fetch from the version list (versions are immutable).
  const vs = await api.strategies.versions(s.strategyId);
  const v = vs.find((x) => x.id === s.versionId);
  if (v) definitions.set(s.versionId, v.definition);
  return !!v;
}

export const paper = {
  FEED_SOURCE,

  onSignals(fn: Listener): () => void { signalListeners.add(fn); return () => signalListeners.delete(fn); },

  /** Why a strategy can or cannot start paper trading. */
  eligibility(strategy: Strategy): { ok: boolean; reason: string } {
    if (strategy.status === 'ARCHIVED') return { ok: false, reason: 'Archived strategies cannot be paper traded.' };
    const v = internal.currentVersion(strategy);
    if (!v) return { ok: false, reason: 'Save a version first.' };
    if (!internal.completedRunsFor(v.id).length) return { ok: false, reason: `Run a backtest of v${v.versionNo} first.` };
    if (sessions.some((x) => x.strategyId === strategy.id && x.versionId === v.id && x.status !== 'STOPPED')) return { ok: false, reason: `v${v.versionNo} is already being paper traded.` };
    return { ok: true, reason: `v${v.versionNo} has a completed backtest.` };
  },

  async start(strategyId: string, opts: { replayDays: number; speedMs: number }): Promise<PaperSession> {
    await internal.delay(120);
    const st = internal.findStrategy(strategyId);
    const el = paper.eligibility(st);
    if (!el.ok) throw new ApiError(el.reason, 409);
    if (sessions.filter((x) => x.status !== 'STOPPED').length >= PLAN_LIMITS.activePaperSessions) {
      throw new ApiError(`Your plan allows ${PLAN_LIMITS.activePaperSessions} active paper sessions. Stop one first.`, 429);
    }
    const v = internal.currentVersion(st)!;
    const run = internal.completedRunsFor(v.id)[0];
    const settings = run ? internal.clone(run.settings) : defaultSettings(v.definition);
    const startDate = prevTradingDay(DATA_END, opts.replayDays);
    const cov = coverageReport(v.definition.setup, { ...settings, range: 'CUSTOM', from: startDate, to: DATA_END },
      Math.max(treeLookback(v.definition.entry.long), treeLookback(v.definition.entry.short)));
    const symbols = cov.symbols.filter((x) => x.included).map((x) => x.symbol);
    if (!symbols.length) throw new ApiError('No symbols have data for paper trading.', 422);
    definitions.set(v.id, v.definition);
    const s: PaperSession = {
      id: `P${Date.now().toString(36).toUpperCase()}`, strategyId: st.id, strategyName: st.name, versionId: v.id, versionNo: v.versionNo,
      settings, symbols, startDate, cursor: prevTradingDay(startDate, 1), speedMs: opts.speedMs, status: 'RUNNING',
      feed: { state: 'live', lastTickAt: internal.now(), note: 'Session started. Waiting for the first candle.' }, outage: false,
      createdAt: internal.now(), stoppedAt: null, candlesProcessed: 0, equity: [], trades: [], openPositions: [], pendingOrders: [], signals: [], metrics: null,
      expectation: run?.metrics ? { runId: run.id, from: run.from, to: run.to, metrics: run.metrics } : null,
    };
    sessions.unshift(s);
    persist();
    syncStrategyStatus(st.id);
    emit(s);
    startTimer(s);
    return internal.clone(s);
  },

  async pause(id: string) {
    const s = sessions.find((x) => x.id === id);
    if (!s || s.status !== 'RUNNING') return;
    stopTimer(id);
    s.status = 'PAUSED';
    s.feed = { ...s.feed, state: 'paused', note: 'Paused by you.' };
    persist(); emit(s);
  },

  async resume(id: string) {
    const s = sessions.find((x) => x.id === id);
    if (!s || s.status !== 'PAUSED') return;
    if (!(await ensureDefinition(s))) throw new ApiError('The strategy version for this session no longer exists.', 410);
    s.status = 'RUNNING';
    s.outage = false;
    s.feed = { state: 'live', lastTickAt: internal.now(), note: 'Resumed.' };
    persist(); emit(s);
    startTimer(s);
  },

  async stop(id: string) {
    const s = sessions.find((x) => x.id === id);
    if (!s || s.status === 'STOPPED') return;
    stopTimer(id);
    s.status = 'STOPPED';
    s.stoppedAt = internal.now();
    s.feed = { ...s.feed, state: 'stopped', note: 'Session stopped. Open paper positions are left as they were at the last candle.' };
    caches.delete(id);
    persist(); emit(s);
    syncStrategyStatus(s.strategyId);
  },

  async setOutage(id: string, outage: boolean) {
    const s = sessions.find((x) => x.id === id);
    if (!s) return;
    s.outage = outage;
    if (outage) s.feed = { ...s.feed, note: 'Feed outage simulated: no candles are arriving.' };
    persist(); emit(s);
  },

  async setSpeed(id: string, speedMs: number) {
    const s = sessions.find((x) => x.id === id);
    if (!s) return;
    s.speedMs = speedMs;
    persist(); emit(s);
    if (s.status === 'RUNNING') startTimer(s);
  },

  async remove(id: string) {
    const s = sessions.find((x) => x.id === id);
    if (s && s.status !== 'STOPPED') throw new ApiError('Stop the session before deleting it.', 409);
    sessions = sessions.filter((x) => x.id !== id);
    persist();
  },

  async list(): Promise<PaperSession[]> {
    return internal.clone(sessions.map((s) => ({ ...s, equity: s.equity.slice(-1), trades: [], signals: s.signals.slice(0, 30) })));
  },

  async get(id: string): Promise<PaperSession> {
    const s = sessions.find((x) => x.id === id);
    if (!s) throw new ApiError('Paper session not found.', 404);
    return internal.clone(s);
  },
};
