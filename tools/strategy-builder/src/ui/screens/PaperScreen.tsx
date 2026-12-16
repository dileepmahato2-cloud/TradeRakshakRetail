// Paper trading and live signal monitoring (spec Section 16).

import { Fragment, useEffect, useMemo, useState } from 'react';
import { ApiError } from '../../api/client';
import { config } from '../../api/config';
import { events } from '../../api/events';
import { paper, type FeedState, type PaperSession } from '../../api/paper';
import type { Metrics, SignalEvent, SignalKind } from '../../types/backtest';
import { DAY_MS } from '../../core/timeframes';
import { notify } from '../../notifications/store';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDate, fmtDateTime, fmtInr, fmtNum, fmtPct, fmtPctPlain, signClass, timeAgo } from '../format';
import { Alert, ConfirmModal, Empty, Field } from '../components/common';
import { EquityChart } from '../components/EquityChart';
import { Icon } from '../components/Icon';

const FEED: Record<FeedState, { label: string; cls: string }> = {
  live: { label: 'Feed live', cls: 'pos' }, waiting: { label: 'Up to date', cls: 'accent' }, stale: { label: 'Feed stale', cls: 'neg' },
  paused: { label: 'Paused', cls: 'warn' }, stopped: { label: 'Stopped', cls: '' },
};
const KIND: Record<SignalKind, { label: string; cls: string }> = {
  ENTRY_SIGNAL: { label: 'Entry signal', cls: 'accent' }, ENTRY_FILLED: { label: 'Entry filled', cls: 'pos' },
  EXIT_SIGNAL: { label: 'Exit signal', cls: 'or' }, EXIT: { label: 'Exit filled', cls: 'warn' },
  REJECTED: { label: 'Rejected', cls: 'neg' }, CANCELLED: { label: 'Cancelled', cls: '' },
};

export const FeedChip = ({ s }: { s: Pick<PaperSession, 'feed'> }) => (
  <span className={`badge ${FEED[s.feed.state].cls}`} title={s.feed.note}>
    {s.feed.state === 'live' && <span className="pulse" aria-hidden />}{FEED[s.feed.state].label}
  </span>
);

const pnl = (s: PaperSession) => {
  const eq = s.equity[s.equity.length - 1]?.equity ?? s.settings.capital;
  return { eq, pct: (eq / s.settings.capital - 1) * 100 };
};

function SignalTable({ rows, showStrategy }: { rows: Array<SignalEvent & { strategy?: string; sessionId?: string }>; showStrategy?: boolean }) {
  const [open, setOpen] = useState<string | null>(null);
  if (!rows.length) return <div className="empty"><p>No signals yet. They appear here as each candle closes.</p></div>;
  return (
    <div className="table-wrap" style={{ border: 0, borderRadius: 0, maxHeight: 420 }}>
      <table className="table">
        <thead><tr><th>Candle</th>{showStrategy && <th>Strategy</th>}<th>Symbol</th><th>Event</th><th className="num">Price</th><th className="num">Qty</th><th>Detail</th></tr></thead>
        <tbody>{rows.map((x, i) => {
          const key = `${x.sessionId ?? ''}${x.ts}${x.symbol}${x.kind}${i}`;
          const hasVals = Object.keys(x.values).length > 0;
          return (
            <Fragment key={key}>
              <tr className={hasVals ? 'clickable' : ''} onClick={() => hasVals && setOpen(open === key ? null : key)}>
                <td>{fmtDate(x.ts)}</td>
                {showStrategy && <td><a href={`#paper-${x.sessionId}`} onClick={(e) => e.stopPropagation()}>{x.strategy}</a></td>}
                <td><strong>{x.symbol}</strong> <span className={`badge ${x.direction === 'LONG' ? 'pos' : 'neg'}`}>{x.direction === 'LONG' ? 'L' : 'S'}</span></td>
                <td><span className={`badge ${KIND[x.kind].cls}`}>{KIND[x.kind].label}</span></td>
                <td className="num">{x.price === null ? '–' : fmtNum(x.price)}</td>
                <td className="num">{x.qty ?? '–'}</td>
                <td className="small" style={{ whiteSpace: 'normal' }}>{x.note}{hasVals && <span className="muted"> · values {open === key ? '▾' : '▸'}</span>}</td>
              </tr>
              {open === key && (
                <tr><td colSpan={showStrategy ? 7 : 6} style={{ background: 'var(--surface-2)', whiteSpace: 'normal' }}>
                  <dl className="kv small">{Object.entries(x.values).map(([k, v]) => <Fragment key={k}><dt>{k}</dt><dd>{v === null ? 'n/a' : fmtNum(v)}</dd></Fragment>)}</dl>
                </td></tr>
              )}
            </Fragment>
          );
        })}</tbody>
      </table>
    </div>
  );
}

function SessionControls({ s }: { s: PaperSession }) {
  const [confirmStop, setConfirmStop] = useState(false);
  const act = async (fn: () => Promise<unknown>) => {
    try { await fn(); } catch (e) { notify({ level: 'error', inbox: false, title: 'Action failed', body: e instanceof ApiError ? e.message : String(e) }); }
  };
  return (
    <span className="row" style={{ gap: 6 }}>
      {s.status === 'RUNNING' && <button className="btn btn-sm" onClick={() => act(() => paper.pause(s))}><Icon name="stop" size={14} />Pause</button>}
      {s.status === 'PAUSED' && <button className="btn btn-sm btn-primary" onClick={() => act(() => paper.resume(s))}><Icon name="play" size={14} />Resume</button>}
      {s.status !== 'STOPPED' && <button className="btn btn-sm btn-danger" onClick={() => setConfirmStop(true)}>Stop</button>}
      {confirmStop && <ConfirmModal danger title="Stop this paper session?" confirmLabel="Stop session" onClose={() => setConfirmStop(false)}
        body="The session stops processing candles. Its signals, trades and results stay available here." onConfirm={() => act(() => paper.stop(s))} />}
    </span>
  );
}

// ------------------------------------------------------------------ overview

function StartCard({ preselect }: { preselect?: string }) {
  const strategies = useApp((s) => s.strategies);
  const active = useApp((s) => s.paperSessions.filter((x) => x.status !== 'STOPPED').length);
  const candidates = strategies.filter((s) => s.currentVersionId && s.status !== 'ARCHIVED');
  const [sid, setSid] = useState(preselect && candidates.some((c) => c.id === preselect) ? preselect : '');
  const [busy, setBusy] = useState(false);
  const el = sid ? paper.eligibility(candidates.find((c) => c.id === sid)!) : null;
  const start = async () => {
    setBusy(true);
    try {
      const s = await paper.start(candidates.find((c) => c.id === sid)!);
      notify({ level: 'success', topic: 'backtest', title: `Paper trading started: ${s.strategyName} v${s.versionNo}`, body: `${s.symbols.length} symbols · first session ${fmtDate(s.startDate)}`, link: { label: 'Open session', href: `#paper-${s.id}` } });
      navigate(`#paper-${s.id}`);
    } catch (e) {
      notify({ level: 'error', inbox: false, title: 'Paper trading not started', body: e instanceof ApiError ? e.message : String(e) });
    } finally { setBusy(false); }
  };
  return (
    <section className="card">
      <div className="card-head"><h2>Start paper trading</h2><span className="small muted">{active}/{config.limits.activePaperSessions} active sessions</span></div>
      <div className="card-body stack">
        <Field label="Strategy" htmlFor="pt-strategy" hint={el ? el.reason : 'Only a saved version with a completed backtest can be paper traded.'}>
          <select id="pt-strategy" className="select" value={sid} onChange={(e) => setSid(e.target.value)}>
            <option value="">Choose a strategy…</option>
            {candidates.map((s) => { const e = paper.eligibility(s); return <option key={s.id} value={s.id} disabled={!e.ok}>{s.name} (v{s.currentVersionNo}){e.ok ? '' : ` – ${e.reason}`}</option>; })}
          </select>
        </Field>
        <Alert level="info">Trading starts with the next market session and goes on when this page is closed. Each session’s candle is read once its closing prices are stored, usually by the next morning. Entries and exits are simulated; no order is ever placed.</Alert>
        <div><button className="btn btn-primary" disabled={!el?.ok || busy || active >= config.limits.activePaperSessions} onClick={start}>{busy ? <span className="spinner" /> : <Icon name="play" />}Start session</button></div>
      </div>
    </section>
  );
}

function Overview({ preselect }: { preselect?: string }) {
  const sessions = useApp((s) => s.paperSessions);
  const [confirmDel, setConfirmDel] = useState<PaperSession | null>(null);
  const live = sessions.filter((s) => s.status !== 'STOPPED');
  const monitor = useMemo(() => live.flatMap((s) => s.signals.map((x) => ({ ...x, strategy: `${s.strategyName} v${s.versionNo}`, sessionId: s.id })))
    .sort((a, b) => b.ts - a.ts).slice(0, 30), [live]);
  return (
    <div className="stack">
      <section className="card">
        <div className="card-head"><h2>Live signal monitor</h2>
          <div className="row">{live.length ? live.map((s) => <span key={s.id} className="row" style={{ gap: 4 }}><span className="small">{s.strategyName}</span><FeedChip s={s} /></span>) : <span className="small muted">No active sessions</span>}</div>
        </div>
        <SignalTable rows={monitor} showStrategy />
      </section>
      <StartCard preselect={preselect} />
      <section className="card">
        <div className="card-head"><h2>Sessions</h2></div>
        {sessions.length === 0 ? <Empty title="No paper sessions yet" body="Start one above after backtesting a strategy." /> : (
          <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
            <table className="table">
              <thead><tr><th>Strategy</th><th>Feed</th><th>Last candle</th><th className="num">Candles</th><th className="num">Equity</th><th className="num">P&L</th><th className="num">Open</th><th /></tr></thead>
              <tbody>{sessions.map((s) => {
                const p = pnl(s);
                return (
                  <tr key={s.id} className="clickable" onClick={() => navigate(`#paper-${s.id}`)}>
                    <td><strong>{s.strategyName}</strong> <span className="muted">v{s.versionNo}</span><div className="small muted mono">{s.id}</div></td>
                    <td><FeedChip s={s} /></td>
                    <td>{fmtDate(s.cursor)}</td>
                    <td className="num">{s.candlesProcessed}</td>
                    <td className="num">{fmtInr(p.eq)}</td>
                    <td className={`num ${signClass(p.pct)}`}>{fmtPct(p.pct)}</td>
                    <td className="num">{s.openPositions.length}</td>
                    <td onClick={(e) => e.stopPropagation()}>
                      {s.status === 'STOPPED'
                        ? <button className="btn btn-ghost btn-icon btn-sm" aria-label="Delete session" onClick={() => setConfirmDel(s)}><Icon name="trash" size={14} /></button>
                        : <SessionControls s={s} />}
                    </td>
                  </tr>
                );
              })}</tbody>
            </table>
          </div>
        )}
      </section>
      <section className="card card-pad stack-sm">
        <div className="row"><h2>Live broker orders</h2><span className="badge">Not enabled</span></div>
        <p className="small muted">Sending real orders needs separate permission, a connected broker, pre-trade risk limits and an audit log. It is never switched on by running a backtest or paper trading.</p>
      </section>
      {confirmDel && <ConfirmModal danger title="Delete this paper session?" confirmLabel="Delete" body={`Session ${confirmDel.id} and its signal log will be removed.`}
        onClose={() => setConfirmDel(null)} onConfirm={async () => { await paper.remove(confirmDel.id); void useApp.getState().refreshPaper(); }} />}
    </div>
  );
}

// ------------------------------------------------------------------ session detail

function CompareTable({ s }: { s: PaperSession }) {
  const exp = s.expectation;
  const m = s.metrics;
  if (!exp) return <p className="small muted">No backtest to compare with.</p>;
  const btDays = Math.max(1, (Date.parse(exp.to) - Date.parse(exp.from)) / DAY_MS);
  const btBars = exp.metrics.trades ? btDays * (5 / 7) : 1;
  const rows: Array<{ label: string; bt: number | null; pt: number | null; fmt: (v: number | null) => string; tol: number; higherBetter: boolean }> = [
    { label: 'Win rate', bt: exp.metrics.winRatePct, pt: m?.trades ? m.winRatePct : null, fmt: fmtPctPlain, tol: 10, higherBetter: true },
    { label: 'Profit factor', bt: exp.metrics.profitFactor, pt: m?.trades ? m.profitFactor : null, fmt: (v) => (v === null ? 'n/a' : fmtNum(v)), tol: 0.3, higherBetter: true },
    { label: 'Expectancy per trade', bt: exp.metrics.expectancy, pt: m?.trades ? m.expectancy : null, fmt: (v) => fmtInr(v), tol: Math.abs(exp.metrics.expectancy) * 0.5 + 1, higherBetter: true },
    { label: 'Average holding (days)', bt: exp.metrics.avgHoldingDays, pt: m?.trades ? m.avgHoldingDays : null, fmt: fmtNum, tol: Math.max(2, exp.metrics.avgHoldingDays * 0.5), higherBetter: false },
    { label: 'Trades per 20 candles', bt: (exp.metrics.trades / btBars) * 20, pt: s.candlesProcessed ? ((m?.trades ?? 0) / s.candlesProcessed) * 20 : null, fmt: fmtNum, tol: 2, higherBetter: false },
    { label: 'Max drawdown', bt: exp.metrics.maxDrawdownPct, pt: m ? m.maxDrawdownPct : null, fmt: (v) => fmtPctPlain(v === null ? null : -v), tol: 3, higherBetter: false },
  ];
  const verdict = (r: typeof rows[number]) => {
    if (r.pt === null || r.bt === null) return <span className="muted small">–</span>;
    const d = r.pt - r.bt;
    if (Math.abs(d) <= r.tol) return <span className="badge pos">In line</span>;
    const good = r.label === 'Max drawdown' ? d < 0 : r.higherBetter ? d > 0 : null;
    return <span className={`badge ${good === null ? 'accent' : good ? 'pos' : 'warn'}`}>{d > 0 ? 'Higher' : 'Lower'}</span>;
  };
  return (
    <>
      {(m?.trades ?? 0) < 10 && <div style={{ padding: '10px 16px 0' }}><Alert level="info">Only {m?.trades ?? 0} closed paper trades so far – too few to judge. Let the session run longer.</Alert></div>}
      <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
        <table className="table">
          <thead><tr><th>Metric</th><th className="num">Backtest <span className="mono muted">{exp.runId}</span></th><th className="num">Paper so far</th><th>Versus backtest</th></tr></thead>
          <tbody>{rows.map((r) => <tr key={r.label}><td>{r.label}</td><td className="num">{r.fmt(r.bt)}</td><td className="num"><strong>{r.fmt(r.pt)}</strong></td><td>{verdict(r)}</td></tr>)}</tbody>
        </table>
      </div>
      <p className="small muted" style={{ padding: '8px 16px 14px' }}>Backtest period {fmtDate(exp.from)} – {fmtDate(exp.to)}. Differences beyond normal tolerance are marked so you can check fills, costs or changing market conditions.</p>
    </>
  );
}

function Detail({ id }: { id: string }) {
  const [s, setS] = useState<PaperSession | null>(null);
  const [kind, setKind] = useState<'all' | SignalKind>('all');
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    paper.get(id).then(setS).catch((e) => setError((e as Error).message));
    return events.on((e) => { if (e.type === 'paper.updated' && e.session.id === id) void paper.get(id).then(setS).catch(() => { /* keep what is shown */ }); });
  }, [id]);
  if (error) return <div className="card"><Empty title="Session not found" body={error} action={<a className="btn" href="#paper">All sessions</a>} /></div>;
  if (!s) return <div className="empty"><span className="spinner" /></div>;
  const p = pnl(s);
  const m: Metrics | null = s.metrics;
  const signals = kind === 'all' ? s.signals : s.signals.filter((x) => x.kind === kind);
  const unreal = s.openPositions.reduce((a, x) => a + x.unrealized, 0);

  return (
    <div className="stack">
      <div className="page-head" style={{ marginBottom: 0 }}>
        <div>
          <div className="row"><h1>{s.strategyName}</h1><span className="badge accent">v{s.versionNo}</span><span className="badge or">Paper trading – simulated</span><FeedChip s={s} /></div>
          <p>Session {s.id} · started {fmtDateTime(s.createdAt)} · {s.symbols.length} symbols · last candle {fmtDate(s.cursor)} · {s.feed.lastTickAt ? `updated ${timeAgo(s.feed.lastTickAt)}` : ''}</p>
        </div>
        <SessionControls s={s} />
      </div>
      <Alert level={s.feed.state === 'stale' ? 'warning' : 'info'} title={`Feed: ${FEED[s.feed.state].label}`}>
        {s.feed.note} <span className="muted">Source: {paper.FEED_SOURCE}.</span>
      </Alert>
      <div className="grid-4">
        <div className="metric hero"><div className="k">Paper equity</div><div className="v">{fmtInr(p.eq)}</div><div className={`s ${signClass(p.pct)}`}>{fmtPct(p.pct)} since {fmtDate(s.startDate)}</div></div>
        <div className="metric hero"><div className="k">Open positions</div><div className="v">{s.openPositions.length}</div><div className={`s ${signClass(unreal)}`}>unrealised {fmtInr(unreal)}</div></div>
        <div className="metric hero"><div className="k">Closed trades</div><div className="v">{m?.trades ?? 0}</div><div className="s">win rate {fmtPctPlain(m?.winRatePct ?? null)}</div></div>
        <div className="metric hero"><div className="k">Max drawdown</div><div className="v neg">{fmtPctPlain(m ? -m.maxDrawdownPct : null)}</div><div className="s">{s.candlesProcessed} candles processed</div></div>
      </div>
      {s.equity.length > 1 && (
        <section className="card"><div className="card-head"><h2>Paper equity</h2></div><div className="card-body"><EquityChart points={s.equity} initial={s.settings.capital} /></div></section>
      )}
      <section className="card"><div className="card-head"><h2>Paper vs backtest expectation</h2></div><CompareTable s={s} /></section>
      <div className="grid-2">
        <section className="card">
          <div className="card-head"><h2>Open positions</h2></div>
          {s.openPositions.length === 0 ? <div className="empty"><p>No open positions.</p></div> : (
            <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
              <table className="table"><thead><tr><th>Symbol</th><th className="num">Qty</th><th className="num">Entry</th><th className="num">Last</th><th className="num">Unrealised</th><th className="num">Stop</th></tr></thead>
                <tbody>{s.openPositions.map((x) => <tr key={x.symbol}><td><strong>{x.symbol}</strong> <span className={`badge ${x.direction === 'LONG' ? 'pos' : 'neg'}`}>{x.direction === 'LONG' ? 'L' : 'S'}</span><div className="small muted">since {fmtDate(x.entryTs)}</div></td>
                  <td className="num">{x.qty}</td><td className="num">{fmtNum(x.entryPrice)}</td><td className="num">{fmtNum(x.lastClose)}</td><td className={`num ${signClass(x.unrealized)}`}>{fmtInr(x.unrealized)}</td><td className="num">{x.stop === null ? '–' : fmtNum(x.stop)}</td></tr>)}</tbody></table>
            </div>
          )}
        </section>
        <section className="card">
          <div className="card-head"><h2>Orders waiting for the next open</h2></div>
          {s.pendingOrders.length === 0 ? <div className="empty"><p>None.</p></div> : (
            <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
              <table className="table"><thead><tr><th>Symbol</th><th>Side</th><th className="num">Qty</th><th>Signal candle</th></tr></thead>
                <tbody>{s.pendingOrders.map((o) => <tr key={o.symbol}><td><strong>{o.symbol}</strong></td><td>{o.direction === 'LONG' ? 'Buy' : 'Sell short'}</td><td className="num">{o.qty}</td><td>{fmtDate(o.signalTs)}</td></tr>)}</tbody></table>
            </div>
          )}
        </section>
      </div>
      <section className="card">
        <div className="card-head"><h2>Signal log</h2>
          <select className="select select-sm" style={{ width: 'auto' }} value={kind} onChange={(e) => setKind(e.target.value as typeof kind)} aria-label="Filter signals">
            <option value="all">All events</option>{(Object.keys(KIND) as SignalKind[]).map((k) => <option key={k} value={k}>{KIND[k].label}</option>)}
          </select></div>
        <SignalTable rows={signals.slice(0, 200)} />
      </section>
      {s.trades.length > 0 && (
        <section className="card">
          <div className="card-head"><h2>Closed paper trades</h2><span className="small muted">{s.trades.length}</span></div>
          <div className="table-wrap" style={{ border: 0, borderRadius: 0, maxHeight: 360 }}>
            <table className="table"><thead><tr><th>Symbol</th><th>Entry</th><th className="num">Entry ₹</th><th>Exit</th><th className="num">Exit ₹</th><th>Reason</th><th className="num">Net P&L</th></tr></thead>
              <tbody>{[...s.trades].reverse().map((t) => <tr key={t.id}><td><strong>{t.symbol}</strong></td><td>{fmtDate(t.entryTs)}</td><td className="num">{fmtNum(t.entryPrice)}</td><td>{fmtDate(t.exitTs)}</td><td className="num">{fmtNum(t.exitPrice)}</td><td>{t.exitReason.replace(/_/g, ' ').toLowerCase()}</td><td className={`num ${signClass(t.netPnl)}`}>{fmtInr(t.netPnl)}</td></tr>)}</tbody></table>
          </div>
        </section>
      )}
    </div>
  );
}

export function PaperScreen({ id }: { id?: string }) {
  const isSession = !!id && id.startsWith('P');
  return (
    <div>
      {!isSession && <div className="page-head"><div><h1>Paper Trading</h1><p>Run a backtested strategy candle by candle with simulated fills, and watch its signals live.</p></div></div>}
      {isSession ? <><a href="#paper" className="small"><Icon name="back" size={12} /> All sessions</a><div style={{ height: 8 }} /><Detail id={id!} /></> : <Overview preselect={id} />}
    </div>
  );
}
