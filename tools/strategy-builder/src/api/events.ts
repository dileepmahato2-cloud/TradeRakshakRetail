// Tiny typed event bus between the API layer and the screens. Job progress comes from activity.ts.

import type { BacktestRun } from '../types/backtest';
import type { Strategy } from '../types/strategy';
import type { OptimizationJob } from './optimize';
import type { PaperSession } from './paper';

export type ApiEvent =
  | { type: 'run.updated'; run: BacktestRun }
  | { type: 'run.completed'; run: BacktestRun }
  | { type: 'run.failed'; run: BacktestRun }
  | { type: 'strategy.updated'; strategy: Strategy }
  | { type: 'strategies.changed' }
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
