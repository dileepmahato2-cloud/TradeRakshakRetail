// Shared app data: strategy list and run summaries, kept fresh from API events.

import { create } from 'zustand';
import { api, type RunSummary } from '../api/client';
import { loadConfig } from '../api/config';
import { events } from '../api/events';
import { optimize, type OptimizationJob } from '../api/optimize';
import { paper, type PaperSession } from '../api/paper';
import type { BacktestRun } from '../types/backtest';
import type { IndicatorMeta } from '../types/catalog';
import type { Strategy } from '../types/strategy';

interface AppState {
  ready: boolean;
  catalog: IndicatorMeta[];
  strategies: Strategy[];
  runs: RunSummary[];
  /** Live state of runs that are queued / running, for progress bars. */
  live: Record<string, BacktestRun>;
  optJobs: OptimizationJob[];
  paperSessions: PaperSession[];
  /** Why the module could not open, e.g. the server is away. */
  bootError: string | null;
  boot: () => Promise<void>;
  refreshJobs: () => Promise<void>;
  refreshPaper: () => Promise<void>;
  refreshStrategies: () => Promise<void>;
  refreshRuns: () => Promise<void>;
}

export const useApp = create<AppState>((set) => ({
  ready: false,
  bootError: null,
  catalog: [],
  strategies: [],
  runs: [],
  live: {},
  optJobs: [],
  paperSessions: [],

  boot() {
    booting ??= doBoot().catch((e: unknown) => {
      booting = null;
      useApp.setState({ bootError: e instanceof Error ? e.message : String(e) });
    });
    return booting;
  },

  async refreshStrategies() { set({ strategies: await api.strategies.list() }); },
  async refreshRuns() { set({ runs: await api.backtests.list() }); },
  async refreshJobs() { set({ optJobs: await optimize.list() }); },
  async refreshPaper() { set({ paperSessions: await paper.list() }); },
}));

let booting: Promise<void> | null = null;
let listening = false;

/** Forgets everything loaded for the last person. */
export function resetApp(): void {
  booting = null;
  useApp.setState({ ready: false, bootError: null, catalog: [], strategies: [], runs: [], live: {}, optJobs: [], paperSessions: [] });
}

async function doBoot(): Promise<void> {
  const set = useApp.setState;
  const get = useApp.getState;
  {
    set({ bootError: null });
    const [, catalog, strategies, runs, optJobs, paperSessions] = await Promise.all([
      loadConfig(), api.catalog.indicators(), api.strategies.list(), api.backtests.list(), optimize.list(), paper.list(),
    ]);
    set({ catalog, strategies, runs, optJobs, paperSessions, ready: true });
    if (listening) return;
    listening = true;
    let paperPending: ReturnType<typeof setTimeout> | null = null;
    let pending: ReturnType<typeof setTimeout> | null = null;
    events.on((e) => {
      if (e.type === 'strategy.updated' || e.type === 'strategies.changed') {
        if (pending) clearTimeout(pending);
        pending = setTimeout(() => void get().refreshStrategies(), 50);
        return;
      }
      if (e.type === 'opt.updated' || e.type === 'opt.completed' || e.type === 'opt.failed') {
        const jobs = get().optJobs;
        const i = jobs.findIndex((j) => j.id === e.job.id);
        const slim = { ...e.job, result: e.job.result ? { ...e.job.result, combos: [] } : null };
        set({ optJobs: i >= 0 ? jobs.map((j, k) => (k === i ? slim : j)) : [slim, ...jobs] });
        return;
      }
      if (e.type === 'paper.updated') {
        if (paperPending) clearTimeout(paperPending);
        paperPending = setTimeout(() => void get().refreshPaper(), 30);
        return;
      }
      if (!('run' in e)) return;
      const run = e.run;
      const live = { ...get().live };
      if (run.status === 'QUEUED' || run.status === 'RUNNING') live[run.id] = run;
      else delete live[run.id];
      set({ live });
      if (e.type !== 'run.updated' || run.status === 'QUEUED') void get().refreshRuns();
    });
  }
}
