import { useState } from 'react';
import { api } from '../../api/client';
import { config } from '../../api/config';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDate, fmtDateTime, fmtPct, signClass } from '../format';
import { ConfirmModal, Empty } from '../components/common';
import { Icon } from '../components/Icon';

const STATUS_BADGE: Record<string, string> = { COMPLETED: 'pos', FAILED: 'neg', CANCELLED: 'warn', RUNNING: 'accent', QUEUED: '' };

export function RunsScreen() {
  const runs = useApp((s) => s.runs);
  const live = useApp((s) => s.live);
  const refresh = useApp((s) => s.refreshRuns);
  const [confirm, setConfirm] = useState<string | null>(null);
  return (
    <div>
      <div className="page-head">
        <div><h1>Backtest runs</h1><p>Every run is linked to the exact strategy version, data snapshot and settings used. The newest {config.limits.storedRuns} are kept.</p></div>
        <a className="btn btn-primary" href="#backtest"><Icon name="play" />New backtest</a>
      </div>
      {runs.length === 0 ? (
        <div className="card"><Empty title="No runs yet" body="Run a backtest from a saved strategy." /></div>
      ) : (
        <div className="table-wrap">
          <table className="table">
            <thead><tr><th>Run</th><th>Strategy</th><th>Period</th><th>Status</th><th className="num">Trades</th><th className="num">Net return</th><th className="num">Max DD</th><th>Started</th><th /></tr></thead>
            <tbody>
              {runs.map((r) => {
                const l = live[r.id];
                const status = l?.status ?? r.status;
                return (
                  <tr key={r.id} className="clickable" onClick={() => navigate(`#results-${r.id}`)}>
                    <td className="mono">{r.id}</td>
                    <td><strong>{r.strategyName}</strong> <span className="muted">v{r.versionNo}</span></td>
                    <td>{fmtDate(r.from)} – {fmtDate(r.to)}</td>
                    <td><span className={`badge ${STATUS_BADGE[status]}`}>{status === 'RUNNING' && l ? `running ${l.progress}%` : status.toLowerCase()}</span></td>
                    <td className="num">{r.metrics?.trades ?? '–'}</td>
                    <td className={`num ${signClass(r.metrics?.totalReturnPct)}`}>{r.metrics ? fmtPct(r.metrics.totalReturnPct) : '–'}</td>
                    <td className="num">{r.metrics ? fmtPct(-r.metrics.maxDrawdownPct) : '–'}</td>
                    <td>{fmtDateTime(r.createdAt)}</td>
                    <td onClick={(e) => e.stopPropagation()}>
                      {status === 'QUEUED' || status === 'RUNNING'
                        ? <button className="btn btn-ghost btn-icon btn-sm" aria-label="Cancel run" onClick={() => api.backtests.cancel(r.id)}><Icon name="stop" size={14} /></button>
                        : <button className="btn btn-ghost btn-icon btn-sm" aria-label="Delete run" onClick={() => setConfirm(r.id)}><Icon name="trash" size={14} /></button>}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      {confirm && <ConfirmModal danger title="Delete this run?" confirmLabel="Delete run" body={`Run ${confirm} and its trade ledger will be removed.`}
        onClose={() => setConfirm(null)} onConfirm={async () => { await api.backtests.remove(confirm); void refresh(); }} />}
    </div>
  );
}
