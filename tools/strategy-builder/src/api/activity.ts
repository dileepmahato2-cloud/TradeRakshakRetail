// Follows the server's jobs (GET /api/sb/activity) and turns what changed into events.
// Asks every 2 seconds while a backtest or optimisation is open, every 15 while only paper sessions
// are active, and not at all otherwise.

import type { BacktestRun } from '../types/backtest';
import type { RunSummary } from './client';
import { events } from './events';
import { call, id } from './http';
import type { OptimizationJob } from './optimize';
import type { PaperSession } from './paper';

interface Activity {
  /** The server's clock, to be sent back as `since`. */
  now: string;
  runs: RunSummary[];
  jobs: OptimizationJob[];
  sessions: PaperSession[];
  activeSessions: number;
}

export const POLL = { jobsMs: 2000, paperMs: 15000 };

const OPEN = new Set(['QUEUED', 'RUNNING']);
let timer: ReturnType<typeof setTimeout> | null = null;
let since = '';
let watching = false;
let generation = 0;
const reported = new Set<string>();

const full = (r: RunSummary): BacktestRun => ({ ...r, trades: [], equity: [], log: [] });

async function ask(gen: number) {
  timer = null;
  let a: Activity;
  try {
    a = await call<Activity>('GET', `/activity${since ? `?since=${id(since)}` : ''}`);
  } catch {
    if (gen === generation) timer = setTimeout(() => void ask(gen), POLL.paperMs); // the server is away: try again later
    return;
  }
  if (gen !== generation) return;
  since = a.now;
  for (const r of a.runs) {
    if (OPEN.has(r.status)) { events.emit({ type: 'run.updated', run: full(r) }); continue; }
    if (reported.has(r.id)) continue;
    reported.add(r.id);
    events.emit({ type: r.status === 'COMPLETED' ? 'run.completed' : 'run.failed', run: full(r) });
    events.emit({ type: 'strategies.changed' });
  }
  for (const j of a.jobs) {
    if (OPEN.has(j.status)) { events.emit({ type: 'opt.updated', job: j }); continue; }
    if (reported.has(j.id)) continue;
    reported.add(j.id);
    events.emit({ type: j.status === 'COMPLETED' ? 'opt.completed' : 'opt.failed', job: j });
  }
  for (const s of a.sessions) events.emit({ type: 'paper.updated', session: s });

  const jobs = a.runs.some((r) => OPEN.has(r.status)) || a.jobs.some((j) => OPEN.has(j.status));
  if (jobs || a.activeSessions > 0) timer = setTimeout(() => void ask(gen), jobs ? POLL.jobsMs : POLL.paperMs);
}

/** Called when something was started, stopped or cancelled: look now rather than at the next turn. */
export function watchJobs(): void {
  if (!watching) return;
  if (timer) clearTimeout(timer);
  generation++;
  timer = setTimeout(() => void ask(generation), Math.min(300, POLL.jobsMs));
}

export function startWatching(): void { watching = true; since = ''; reported.clear(); watchJobs(); }

export function stopWatching(): void {
  watching = false;
  generation++;
  if (timer) clearTimeout(timer);
  timer = null;
}
