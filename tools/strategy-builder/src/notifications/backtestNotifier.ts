// Turns backtest job events into user notifications (bell inbox, toast, browser).

import { events } from '../api/events';
import type { PaperSession } from '../api/paper';
import type { SignalEvent } from '../types/backtest';
import { fmtDate } from '../ui/format';
import { fmtPct } from '../ui/format';
import { notify } from './store';

let started = false;
const lastToast = new Map<string, number>();
/** Signals already seen per session. The first look at a session is history, not news. */
const seen = new Map<string, Set<string>>();
const staleTold = new Set<string>();
const keyOf = (x: SignalEvent) => `${x.ts}|${x.symbol}|${x.kind}`;

function freshSignals(s: PaperSession): SignalEvent[] {
  const known = seen.get(s.id);
  const fresh = known ? s.signals.filter((x) => !known.has(keyOf(x))) : [];
  seen.set(s.id, new Set([...(known ?? []), ...s.signals.map(keyOf)]));
  return fresh;
}

export function startBacktestNotifier(): void {
  if (started) return;
  started = true;
  events.on((e) => {
    if (e.type === 'opt.completed') {
      const r = e.job.result;
      notify({
        level: 'success', topic: 'backtest', browser: true, link: { label: 'View results', href: `#optimize-${e.job.id}` },
        title: `Optimisation finished: ${e.job.strategyName} v${e.job.versionNo}`,
        body: r ? `${r.summary.combinations} combinations tested · ${r.summary.flaggedOverfit} flagged as possible overfit` : undefined,
      });
    }
    if (e.type === 'opt.failed') {
      notify({ level: e.job.status === 'CANCELLED' ? 'info' : 'error', topic: 'backtest', title: `Optimisation ${e.job.status === 'CANCELLED' ? 'cancelled' : 'failed'}: ${e.job.strategyName}`, body: e.job.error ?? undefined });
    }
    if (e.type === 'run.completed') {
      const m = e.run.metrics;
      const link = { label: 'View results', href: `#results-${e.run.id}` };
      notify({
        level: 'success', topic: 'backtest', browser: true, link,
        title: `Backtest finished: ${e.run.strategyName} v${e.run.versionNo}`,
        body: m ? `Net return ${fmtPct(m.totalReturnPct)} · ${m.trades} trades · max drawdown ${fmtPct(-m.maxDrawdownPct)}` : undefined,
      });
      for (const w of e.run.warnings.filter((x) => ['V08', 'V09', 'V10', 'V22'].includes(x.code))) {
        notify({ level: 'warning', topic: 'backtest', title: `${e.run.strategyName}: ${w.message}`, link, toast: false });
      }
    }
    if (e.type === 'run.failed') {
      const cancelledRun = e.run.status === 'CANCELLED';
      notify({
        level: cancelledRun ? 'info' : 'error', topic: 'backtest', browser: !cancelledRun,
        title: cancelledRun ? `Backtest cancelled: ${e.run.strategyName}` : `Backtest failed: ${e.run.strategyName}`,
        body: e.run.error ?? undefined,
        link: { label: 'Open run', href: `#results-${e.run.id}` },
      });
    }
  });

  // Paper-trading signals: one notice per candle, listing what happened.
  events.on((e) => {
    if (e.type !== 'paper.updated') return;
    const s = e.session;
    const fresh = freshSignals(s);
    const link = { label: 'Open session', href: `#paper-${s.id}` };
    if (s.feed.state !== 'stale') staleTold.delete(s.id);
    else if (!staleTold.has(s.id)) {
      staleTold.add(s.id);
      notify({ level: 'warning', topic: 'data', browser: true, link, title: `Feed stale – paper signals paused: ${s.strategyName}`, body: s.feed.note });
      return;
    }
    const fills = fresh.filter((x) => x.kind === 'ENTRY_FILLED' || x.kind === 'EXIT');
    const queued = fresh.filter((x) => x.kind === 'ENTRY_SIGNAL' || x.kind === 'EXIT_SIGNAL');
    if (!fills.length && !queued.length) return;
    const parts = [...fills, ...queued].slice(0, 4).map((x) =>
      `${x.kind === 'EXIT' ? 'Exit' : x.kind === 'ENTRY_FILLED' ? (x.direction === 'LONG' ? 'Bought' : 'Shorted') : x.kind === 'EXIT_SIGNAL' ? 'Exit signal' : (x.direction === 'LONG' ? 'Buy signal' : 'Short signal')} ${x.symbol}`);
    const now = Date.now();
    const toast = fills.length > 0 && now - (lastToast.get(s.id) ?? 0) > 8000;
    if (toast) lastToast.set(s.id, now);
    notify({
      level: 'info', topic: 'backtest', link, browser: fills.length > 0, toast,
      title: `Paper signals · ${s.strategyName} · ${fmtDate(s.cursor)}`,
      body: parts.join(' · ') + (fills.length + queued.length > 4 ? ` · +${fills.length + queued.length - 4} more` : ''),
    });
  });
}
