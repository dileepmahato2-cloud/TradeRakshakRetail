import { useEffect, useMemo, useState } from 'react';
import { api } from '../../api/client';
import { paper } from '../../api/paper';
import type { Strategy, StrategyStatus, StrategyVersion } from '../../types/strategy';
import { expressionText } from '../../core/conditions';
import { TIMEFRAME_LABEL } from '../../core/timeframes';
import { UNIVERSE_LABEL } from '../../core/universe';
import { notify } from '../../notifications/store';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDateTime, fmtPct, signClass, timeAgo } from '../format';
import { saveFile } from '../download';
import { ConfirmModal, Empty, Modal, StatusBadge, statusLabel } from '../components/common';
import { Icon } from '../components/Icon';



// ------------------------------------------------------------------ versions & compare

function flatten(obj: unknown, prefix = '', out: Record<string, string> = {}): Record<string, string> {
  if (obj === null || typeof obj !== 'object') { out[prefix] = JSON.stringify(obj); return out; }
  if (Array.isArray(obj)) { obj.forEach((v, i) => flatten(v, `${prefix}[${i}]`, out)); if (!obj.length) out[prefix] = '[]'; return out; }
  for (const [k, v] of Object.entries(obj as Record<string, unknown>)) {
    if (k === 'id') continue;
    flatten(v, prefix ? `${prefix}.${k}` : k, out);
  }
  return out;
}

function readableVersion(v: StrategyVersion): Record<string, string> {
  const d = v.definition;
  const tf = d.setup.timeframe;
  return {
    Name: v.meta.name, Description: v.meta.description || '–', Tags: v.meta.tags.join(', ') || '–',
    Segment: d.setup.segment, Style: d.setup.style, Direction: d.setup.direction,
    Universe: UNIVERSE_LABEL[d.setup.universe] + (d.setup.symbols.length ? ` (${d.setup.symbols.join(', ')})` : ''),
    Timeframe: TIMEFRAME_LABEL[tf],
    'Long entry': expressionText(d.entry.long, tf) || '–', 'Short entry': expressionText(d.entry.short, tf) || '–',
    'Entry timing': d.entry.timing, 'Order type': d.entry.orderType,
    'Stop-loss': d.exit.stopLoss ? `${d.exit.stopLoss.value} ${d.exit.stopLoss.type}` : 'Off',
    Target: d.exit.target ? `${d.exit.target.value} ${d.exit.target.type}` : 'Off',
    Trailing: d.exit.trailing ? `${d.exit.trailing.value} ${d.exit.trailing.type} after ${d.exit.trailing.activateAfterPct}%` : 'Off',
    'Max holding': d.exit.maxHoldBars ? `${d.exit.maxHoldBars} bars` : 'Off',
    'Long indicator exit': expressionText(d.exit.indicatorExitLong, tf) || '–',
    'Short indicator exit': expressionText(d.exit.indicatorExitShort, tf) || '–',
    'Opposite signal exit': d.exit.oppositeSignal ? 'On' : 'Off',
  };
}

function VersionsModal({ strategy, onClose }: { strategy: Strategy; onClose: () => void }) {
  const [versions, setVersions] = useState<StrategyVersion[] | null>(null);
  const [a, setA] = useState<string>('');
  const [b, setB] = useState<string>('');
  const load = () => api.strategies.versions(strategy.id).then((vs) => {
    setVersions(vs);
    setB(vs[0]?.id ?? ''); setA(vs[1]?.id ?? vs[0]?.id ?? '');
  });
  useEffect(() => { void load(); /* eslint-disable-next-line react-hooks/exhaustive-deps */ }, [strategy.id]);
  const va = versions?.find((v) => v.id === a);
  const vb = versions?.find((v) => v.id === b);
  const diff = useMemo(() => {
    if (!va || !vb) return [];
    const ra = readableVersion(va); const rb = readableVersion(vb);
    const fa = flatten(va.definition); const fb = flatten(vb.definition);
    const rows = Object.keys(rb).filter((k) => ra[k] !== rb[k]).map((k) => ({ k, old: ra[k], now: rb[k] }));
    const hidden = Object.keys({ ...fa, ...fb }).filter((k) => fa[k] !== fb[k]).length;
    return rows.length || !hidden ? rows : [{ k: 'Parameters', old: 'changed', now: `${hidden} detailed field${hidden > 1 ? 's' : ''} differ` }];
  }, [va, vb]);

  const restore = async (v: StrategyVersion) => {
    const nv = await api.strategies.restoreVersion(strategy.id, v.id);
    notify({ level: 'success', topic: 'strategy', title: `Restored v${v.versionNo} as v${nv.versionNo}`, body: strategy.name });
    void load();
  };

  return (
    <Modal wide title={`Version history – ${strategy.name}`} onClose={onClose}>
      {!versions ? <div className="empty"><span className="spinner" /></div> : !versions.length ? (
        <Empty title="No saved versions yet" body="Drafts become version 1 when you save them from the Review step." />
      ) : (
        <>
          <div className="table-wrap">
            <table className="table">
              <thead><tr><th>Version</th><th>Saved</th><th>Change note</th><th /></tr></thead>
              <tbody>
                {versions.map((v) => (
                  <tr key={v.id}>
                    <td><strong>v{v.versionNo}</strong>{v.id === strategy.currentVersionId && <span className="badge accent" style={{ marginLeft: 6 }}>current</span>}</td>
                    <td>{fmtDateTime(v.createdAt)}</td>
                    <td style={{ whiteSpace: 'normal' }}>{v.changeNote}</td>
                    <td className="num">{v.id !== strategy.currentVersionId && <button className="btn btn-sm" onClick={() => restore(v)}><Icon name="restore" size={14} />Restore</button>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {versions.length > 1 && (
            <div className="stack-sm">
              <div className="row">
                <h3>Compare</h3>
                <select className="select select-sm" style={{ width: 'auto' }} value={a} onChange={(e) => setA(e.target.value)} aria-label="Older version">
                  {versions.map((v) => <option key={v.id} value={v.id}>v{v.versionNo}</option>)}
                </select>
                <span className="muted">→</span>
                <select className="select select-sm" style={{ width: 'auto' }} value={b} onChange={(e) => setB(e.target.value)} aria-label="Newer version">
                  {versions.map((v) => <option key={v.id} value={v.id}>v{v.versionNo}</option>)}
                </select>
              </div>
              {a === b ? <p className="muted small">Pick two different versions.</p> : diff.length === 0 ? <p className="muted small">No differences.</p> : (
                <div>
                  <div className="diff-row" style={{ fontWeight: 700, color: 'var(--ink-3)' }}><span>Field</span><span>v{va?.versionNo}</span><span>v{vb?.versionNo}</span></div>
                  {diff.map((d) => <div key={d.k} className="diff-row"><span>{d.k}</span><span className="old mono">{d.old}</span><span className="new mono">{d.now}</span></div>)}
                </div>
              )}
            </div>
          )}
        </>
      )}
    </Modal>
  );
}

// ------------------------------------------------------------------ list

type Filter = 'ACTIVE' | 'WATCHLIST' | StrategyStatus;
const FILTERS: Array<{ value: Filter; label: string }> = [
  { value: 'ACTIVE', label: 'Active' }, { value: 'WATCHLIST', label: '★ Watchlist' }, { value: 'DRAFT', label: 'Draft' }, { value: 'SAVED', label: 'Saved' },
  { value: 'BACKTESTED', label: 'Backtested' }, { value: 'PAPER', label: 'Paper' }, { value: 'ARCHIVED', label: 'Archived' },
];

const FILTER_FROM_ROUTE: Record<string, Filter> = {
  watchlist: 'WATCHLIST', draft: 'DRAFT', saved: 'SAVED', backtested: 'BACKTESTED', paper: 'PAPER', archived: 'ARCHIVED',
};

export function StrategiesScreen({ filter: routeFilter }: { filter?: string }) {
  const strategies = useApp((s) => s.strategies);
  const live = useApp((s) => s.live);
  const [q, setQ] = useState('');
  const [filter, setFilterState] = useState<Filter>(FILTER_FROM_ROUTE[routeFilter ?? ''] ?? 'ACTIVE');
  // The menu's sub-items and the filter buttons both drive the URL, so they always agree.
  useEffect(() => { setFilterState(FILTER_FROM_ROUTE[routeFilter ?? ''] ?? 'ACTIVE'); }, [routeFilter]);
  const setFilter = (f: Filter) => {
    setFilterState(f);
    const slug = Object.entries(FILTER_FROM_ROUTE).find(([, v]) => v === f)?.[0];
    navigate(slug ? `#strategies-${slug}` : '#strategies');
  };
  const [versionsFor, setVersionsFor] = useState<Strategy | null>(null);
  const [confirmDelete, setConfirmDelete] = useState<Strategy | null>(null);

  const list = strategies.filter((s) => {
    if (filter === 'ACTIVE' ? s.status === 'ARCHIVED' : filter === 'WATCHLIST' ? !s.watched : s.status !== filter) return false;
    const t = q.trim().toLowerCase();
    return !t || s.name.toLowerCase().includes(t) || s.tags.some((x) => x.toLowerCase().includes(t)) || s.description.toLowerCase().includes(t);
  });

  const act = async (fn: () => Promise<unknown>, ok: string, undo?: () => Promise<unknown>) => {
    try {
      await fn();
      notify({ level: 'success', topic: 'strategy', title: ok, inbox: false, action: undo ? { label: 'Undo', run: () => { void undo(); } } : undefined });
    } catch (e) {
      notify({ level: 'error', topic: 'strategy', title: 'Action failed', body: (e as Error).message, inbox: false });
    }
  };

  const exportJson = async (s: Strategy) => {
    const { version } = await api.strategies.get(s.id);
    const payload = { exportedAt: new Date().toISOString(), strategy: { name: s.name, description: s.description, tags: s.tags, version: version?.versionNo ?? null }, definition: s.draft ?? version?.definition };
    await saveFile(`${s.name.replace(/[^\w\- ]+/g, '').trim() || 'strategy'} v${version?.versionNo ?? 0}.json`, JSON.stringify(payload, null, 2), 'application/json');
  };

  const running = (id: string) => Object.values(live).find((r) => r.strategyId === id);

  return (
    <div>
      <div className="page-head">
        <div>
          <h1>My Strategies</h1>
          <p>{strategies.filter((s) => s.status !== 'ARCHIVED').length} active · {strategies.filter((s) => s.status === 'ARCHIVED').length} archived</p>
        </div>
        <a className="btn btn-primary" href="#create"><Icon name="plus" />Create strategy</a>
      </div>
      <div className="row" style={{ marginBottom: 12 }}>
        <div style={{ position: 'relative', flex: '1 1 240px' }}>
          <input className="input" placeholder="Search by name, tag or description" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search strategies" style={{ paddingLeft: 32 }} />
          <span style={{ position: 'absolute', left: 10, top: 10, color: 'var(--ink-3)' }}><Icon name="search" /></span>
        </div>
        <div className="btn-group" role="group" aria-label="Filter by status">
          {FILTERS.map((f) => <button key={f.value} className="btn btn-sm" aria-pressed={filter === f.value} onClick={() => setFilter(f.value)}>{f.label}</button>)}
        </div>
      </div>

      {strategies.length === 0 ? (
        <div className="card"><Empty title="No strategies yet" body="Create your first rule-based strategy without writing code, then backtest it on historical data."
          action={<a className="btn btn-primary" href="#create"><Icon name="plus" />Create strategy</a>} /></div>
      ) : list.length === 0 ? (
        <div className="card"><Empty title="Nothing matches" body="Try another search or status filter." /></div>
      ) : (
        <div className="strat-list">
          {list.map((s) => {
            const run = running(s.id);
            return (
              <article key={s.id} className="card strat">
                <div style={{ minWidth: 0 }}>
                  <div className="strat-title">
                    <button type="button" className={`star${s.watched ? ' on' : ''}`} aria-pressed={!!s.watched}
                      aria-label={s.watched ? `Remove ${s.name} from watchlist` : `Add ${s.name} to watchlist`}
                      onClick={() => act(() => api.strategies.setWatched(s.id, !s.watched), s.watched ? `Removed from watchlist` : `Added "${s.name}" to watchlist`)}>
                      {s.watched ? '★' : '☆'}
                    </button>
                    <a href={`#create-${s.id}`} style={{ color: 'inherit' }}>{s.name}</a>
                    <StatusBadge status={s.status} />
                    {s.currentVersionNo > 0 && <span className="badge">v{s.currentVersionNo}</span>}
                    {s.draft && s.currentVersionNo > 0 && <span className="badge warn">unsaved edits</span>}
                  </div>
                  <div className="strat-meta">
                    {s.tags.length > 0 && <span>{s.tags.join(' · ')}</span>}
                    <span>Updated {timeAgo(s.updatedAt)}</span>
                  </div>
                  {s.description && <p className="small" style={{ marginTop: 6, color: 'var(--ink-2)' }}>{s.description}</p>}
                  <div className="strat-stats">
                    {run ? (
                      <span className="row"><span className="spinner" />Backtest {run.status === 'QUEUED' ? 'queued' : `running ${run.progress}%`}</span>
                    ) : s.lastBacktest ? (
                      <>
                        <span>Last backtest: <strong className={signClass(s.lastBacktest.netReturnPct)}>{fmtPct(s.lastBacktest.netReturnPct)}</strong></span>
                        <span>Max DD <strong>{fmtPct(-s.lastBacktest.maxDrawdownPct)}</strong></span>
                        <a href={`#results-${s.lastBacktest.runId}`}>View results</a>
                      </>
                    ) : <span className="muted">Not backtested yet</span>}
                  </div>
                </div>
                <div className="strat-actions">
                  {s.status !== 'ARCHIVED' && <a className="btn btn-sm" href={`#create-${s.id}`}><Icon name="edit" size={14} />Edit</a>}
                  {s.status !== 'ARCHIVED' && <button className="btn btn-sm" disabled={!s.currentVersionId} title={!s.currentVersionId ? 'Save a version first' : undefined}
                    onClick={() => navigate(`#backtest-${s.id}`)}><Icon name="play" size={14} />Backtest</button>}
                  {s.status !== 'ARCHIVED' && s.currentVersionId && <button className="btn btn-sm" onClick={() => navigate(`#optimize-${s.id}`)}><Icon name="sliders" size={14} />Optimize</button>}
                  {s.status !== 'ARCHIVED' && (() => {
                    const el = paper.eligibility(s);
                    return s.status === 'PAPER'
                      ? <button className="btn btn-sm" onClick={() => navigate('#paper')}><Icon name="flask" size={14} />Paper sessions</button>
                      : <button className="btn btn-sm" disabled={!el.ok} title={el.ok ? 'Move to paper trading' : el.reason} onClick={() => navigate(`#paper-${s.id}`)}><Icon name="flask" size={14} />Paper trade</button>;
                  })()}
                  <button className="btn btn-sm" onClick={() => act(() => api.strategies.duplicate(s.id), `Duplicated "${s.name}"`)}><Icon name="copy" size={14} />Duplicate</button>
                  <button className="btn btn-sm" onClick={() => setVersionsFor(s)}><Icon name="history" size={14} />Versions</button>
                  <button className="btn btn-sm" onClick={() => exportJson(s)}><Icon name="download" size={14} />JSON</button>
                  {s.status === 'ARCHIVED' ? (
                    <>
                      <button className="btn btn-sm" onClick={() => act(() => api.strategies.setArchived(s.id, false), `Restored "${s.name}"`)}><Icon name="restore" size={14} />Unarchive</button>
                      <button className="btn btn-sm btn-danger" onClick={() => setConfirmDelete(s)}><Icon name="trash" size={14} />Delete</button>
                    </>
                  ) : s.status === 'DRAFT' ? (
                    <button className="btn btn-sm btn-danger" onClick={() => setConfirmDelete(s)}><Icon name="trash" size={14} />Delete</button>
                  ) : (
                    <button className="btn btn-sm" disabled={!!run} onClick={() => act(() => api.strategies.setArchived(s.id, true), `Archived "${s.name}"`, () => api.strategies.setArchived(s.id, false))}>
                      <Icon name="archive" size={14} />Archive</button>
                  )}
                </div>
              </article>
            );
          })}
        </div>
      )}
      {versionsFor && <VersionsModal strategy={versionsFor} onClose={() => setVersionsFor(null)} />}
      {confirmDelete && (
        <ConfirmModal danger title="Delete strategy?" confirmLabel="Delete permanently" onClose={() => setConfirmDelete(null)}
          body={<>“{confirmDelete.name}” ({statusLabel(confirmDelete.status).toLowerCase()}), its versions and its backtest runs will be removed. This cannot be undone.</>}
          onConfirm={() => act(() => api.strategies.remove(confirmDelete.id), `Deleted "${confirmDelete.name}"`)} />
      )}
    </div>
  );
}
