// Paper trading and the signal monitor (spec Section 16): /api/sb/paper.
// A session runs one saved, backtested version on each new daily candle and records simulated entries
// and exits. It runs on the server, so it goes on when this page is closed. It never places orders.

import type { BacktestSettings, EquityPoint, Metrics, OpenPosition, SignalEvent, Trade } from '../types/backtest';
import type { Strategy } from '../types/strategy';
import { watchJobs } from './activity';
import { events } from './events';
import { ApiError, call, id } from './http';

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
  /** First session it trades (ISO date). */
  startDate: string;
  /** Last session it has read (ISO date). */
  cursor: string;
  status: PaperStatus;
  feed: { state: FeedState; lastTickAt: string | null; note: string };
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

async function act(path: string): Promise<PaperSession> {
  const session = await call<PaperSession>('POST', path);
  events.emit({ type: 'paper.updated', session });
  events.emit({ type: 'strategies.changed' });   // its status follows its sessions
  watchJobs();
  return session;
}

export const paper = {
  FEED_SOURCE: 'NSE daily candles, read once each session’s prices are stored',

  /** Whether the current version can start, and why not. Decided by the server with the strategy. */
  eligibility: (strategy: Strategy): { ok: boolean; reason: string } =>
    strategy.paper ?? { ok: false, reason: 'Save a version first.' },

  async start(strategy: Strategy): Promise<PaperSession> {
    if (!strategy.currentVersionId) throw new ApiError('Save a version first.', 409);
    return act(`/paper/${id(strategy.currentVersionId)}/start`);
  },
  stop: (session: PaperSession) => act(`/paper/${id(session.versionId)}/stop`),
  pause: (session: PaperSession) => act(`/paper/sessions/${id(session.id)}/pause`),
  resume: (session: PaperSession) => act(`/paper/sessions/${id(session.id)}/resume`),
  remove: (sessionId: string) => call<void>('DELETE', `/paper/sessions/${id(sessionId)}`),
  list: () => call<PaperSession[]>('GET', '/paper/sessions'),
  get: (sessionId: string) => call<PaperSession>('GET', `/paper/sessions/${id(sessionId)}`),
};
