// Tiny typed event bus. In production these events arrive over a WebSocket / SSE channel
// from the Job orchestrator; the UI subscribes the same way.

import type { BacktestRun } from '../../../src/types/backtest';
import type { Strategy } from '../../../src/types/strategy';
import type { OptimizationJob } from './optimize';
import type { PaperSession } from './paper';

export type ApiEvent =
  | { type: 'run.updated'; run: BacktestRun }
  | { type: 'run.completed'; run: BacktestRun }
  | { type: 'run.failed'; run: BacktestRun }
  | { type: 'strategy.updated'; strategy: Strategy }
  | { type: 'opt.updated' | 'opt.completed' | 'opt.failed'; job: OptimizationJob }
  | { type: 'paper.updated'; session: PaperSession };

type Listener = (e: ApiEvent) => void;
const listeners = new Set<Listener>();

export const events = {
  on(fn: Listener): () => void {
    listeners.add(fn);
    return () => listeners.delete(fn);
  },
  emit(e: ApiEvent): void {
    for (const fn of listeners) {
      try { fn(e); } catch (err) { console.error('[events] listener failed', err); }
    }
  },
};
