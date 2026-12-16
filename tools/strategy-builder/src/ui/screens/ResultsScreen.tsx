import { Fragment, useEffect, useMemo, useState } from 'react';
import { api } from '../../api/client';
import type { BacktestRun, ExitReason, Metrics, Trade } from '../../types/backtest';
import { TIMEFRAME_LABEL } from '../../core/timeframes';
import { notify } from '../../notifications/store';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDate, fmtDateTime, fmtInr, fmtInt, fmtNum, fmtPct, fmtPctPlain, signClass } from '../format';
import { Alert, Empty, MessageList, Tabs } from '../components/common';
import { EquityChart } from '../components/EquityChart';
import { Icon } from '../components/Icon';
import { isFramed, saveFile } from '../download';

const EXIT_LABEL: Record<ExitReason, string> = {
  STOP_LOSS: 'Stop-loss', TARGET: 'Target', TRAILING_STOP: 'Trailing stop', INDICATOR_EXIT: 'Indicator exit',
  OPPOSITE_SIGNAL: 'Opposite signal', MAX_HOLD: 'Max holding', TIME_EXIT: 'Time exit', END_OF_SESSION: 'End of session', END_OF_TEST: 'End of test',
};

const csvCell = (v: unknown) => {
  const s = v === null || v === undefined ? '' : String(v);
  return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
};
const toCsv = (rows: unknown[][]) => rows.map((r) => r.map(csvCell).join(',')).join('\n');

function metricRows(m: Metrics): Array<[string, string, string?]> {
  return [
    ['Initial capital', fmtInr(m.initialCapital)], ['Final capital', fmtInr(m.finalCapital)],
    ['Net profit / loss after costs', fmtInr(m.netPnl)], ['Total return', fmtPct(m.totalReturnPct)],
    ['CAGR', m.cagrPct === null ? 'n/a (under 1 year)' : fmtPct(m.cagrPct)],
    ['Gross profit (winning trades)', fmtInr(m.grossProfit)], ['Gross loss (losing trades)', fmtInr(m.grossLoss)],
    ['Number of trades', fmtInt(m.trades)], ['Winning trades', fmtInt(m.wins)], ['Losing trades', fmtInt(m.losses)],
    ['Win rate', fmtPctPlain(m.winRatePct)], ['Average win', fmtInr(m.avgWin)], ['Average loss', fmtInr(m.avgLoss)],
    ['Profit factor', m.profitFactor === null ? 'n/a' : fmtNum(m.profitFactor), 'Gross profit ÷ |gross loss|'],
    ['Average risk/reward', m.riskReward === null ? 'n/a' : fmtNum(m.riskReward), 'Avg win ÷ |avg loss|'],
    ['Expectancy per trade', fmtInr(m.expectancy)], ['Max drawdown', `${fmtInr(m.maxDrawdown)} (${fmtPctPlain(m.maxDrawdownPct)})`],
    ['Longest winning streak', fmtInt(m.longestWinStreak)], ['Longest losing streak', fmtInt(m.longestLossStreak)],
    ['Average holding period', `${fmtNum(m.avgHoldingBars)} bars · ${fmtNum(m.avgHoldingDays)} days`], ['Exposure (time in market)', fmtPctPlain(m.exposurePct)],
    ['Total charges', fmtInr(m.totalCharges)], ['Total slippage', fmtInr(m.totalSlippage)],
  ];
}

function Summary({ run }: { run: BacktestRun }) {
  const m = run.metrics!;
  return (
    <div className="stack">
      <div className="grid-4">
        <div className="metric hero"><div className="k">Net P&L after costs</div><div className={`v ${signClass(m.netPnl)}`}>{fmtInr(m.netPnl)}</div><div className="s">{fmtPct(m.totalReturnPct)} total{m.cagrPct !== null ? ` · ${fmtPct(m.cagrPct)} CAGR` : ''}</div></div>
        <div className="metric hero"><div className="k">Max drawdown</div><div className="v neg">{fmtPctPlain(-m.maxDrawdownPct)}</div><div className="s">{fmtInr(-m.maxDrawdown)}</div></div>
        <div className="metric hero"><div className="k">Win rate</div><div className="v">{fmtPctPlain(m.winRatePct)}</div><div className="s">{m.wins} wins / {m.losses} losses</div></div>
        <div className="metric hero"><div className="k">Profit factor</div><div className="v">{m.profitFactor === null ? '–' : fmtNum(m.profitFactor)}</div><div className="s">{m.trades} trades</div></div>
      </div>
      <section className="card">
        <div className="card-head"><h2>Equity and drawdown</h2><span className="small muted">Marked to market at each close</span></div>
        <div className="card-body"><EquityChart points={run.equity} initial={m.initialCapital} /></div>
      </section>
      <section className="card">
        <div className="card-head"><h2>All metrics</h2><span className="small muted">Definitions per spec Section 9.3</span></div>
        <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
          <table className="table">
            <tbody>{metricRows(m).map(([k, v, note]) => <tr key={k}><td>{k}{note && <div className="small muted">{note}</div>}</td><td className="num"><strong>{v}</strong></td></tr>)}</tbody>
          </table>
        </div>
      </section>
    </div>
  );
}

type SortKey = 'entryTs' | 'exitTs' | 'symbol' | 'netPnl' | 'returnPct' | 'holdingBars';

function Ledger({ run }: { run: BacktestRun }) {
  const [sym, setSym] = useState('');
  const [dir, setDir] = useState('');
  const [result, setResult] = useState('');
  const [reason, setReason] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [sort, setSort] = useState<{ key: SortKey; desc: boolean }>({ key: 'entryTs', desc: true });
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<string | null>(null);
  const PAGE = 50;

  const symbols = useMemo(() => [...new Set(run.trades.map((t) => t.symbol))].sort(), [run.trades]);
  const reasons = useMemo(() => [...new Set(run.trades.map((t) => t.exitReason))], [run.trades]);
  const rows = useMemo(() => {
    const f = run.trades.filter((t) => (!sym || t.symbol === sym) && (!dir || t.direction === dir)
      && (!result || (result === 'win' ? t.netPnl > 0 : t.netPnl <= 0)) && (!reason || t.exitReason === reason)
      && (!from || t.entryTs >= Date.parse(`${from}T00:00:00Z`)) && (!to || t.entryTs <= Date.parse(`${to}T00:00:00Z`)));
    const k = sort.key;
    return [...f].sort((a, b) => {
      const av = a[k]; const bv = b[k];
      const c = typeof av === 'string' ? av.localeCompare(bv as string) : (av as number) - (bv as number);
      return sort.desc ? -c : c;
    });
  }, [run.trades, sym, dir, result, reason, from, to, sort]);
  useEffect(() => setPage(0), [sym, dir, result, reason, from, to]);

  const net = rows.reduce((a, t) => a + t.netPnl, 0);
  const pages = Math.max(1, Math.ceil(rows.length / PAGE));
  const view = rows.slice(page * PAGE, page * PAGE + PAGE);
  const th = (key: SortKey, label: string, num = false) => (
    <th className={num ? 'num' : ''} aria-sort={sort.key === key ? (sort.desc ? 'descending' : 'ascending') : 'none'}>
      <button className="btn btn-ghost btn-sm" style={{ height: 22, padding: 0, font: 'inherit', textTransform: 'inherit', color: 'inherit' }}
        onClick={() => setSort({ key, desc: sort.key === key ? !sort.desc : true })}>{label}{sort.key === key ? (sort.desc ? ' ↓' : ' ↑') : ''}</button>
    </th>
  );

  const exportCsv = async () => {
    const header = ['Trade', 'Symbol', 'Direction', 'Strategy version', 'Signal date', 'Entry date', 'Entry price', 'Exit date', 'Exit price', 'Quantity',
      'Initial stop-loss', 'Initial target', 'Exit reason', 'Holding bars', 'Holding days', 'Gross P&L', 'Charges', 'Slippage', 'Net P&L', 'Return %',
      'Entry condition values', 'Exit condition values', 'Timeframe', 'Ambiguous'];
    const body = rows.map((t) => [t.id, t.symbol, t.direction, `v${t.versionNo}`, fmtIso(t.signalTs), fmtIso(t.entryTs), t.entryPrice, fmtIso(t.exitTs), t.exitPrice, t.qty,
      t.initialSl ?? '', t.initialTarget ?? '', EXIT_LABEL[t.exitReason], t.holdingBars, t.holdingDays, t.grossPnl, t.charges, t.slippageCost, t.netPnl, t.returnPct.toFixed(3),
      valuesText(t.entryValues), valuesText(t.exitValues), t.timeframe, t.ambiguous ? 'yes' : 'no']);
    if (!(await saveFile(`${run.strategyName} v${run.versionNo} ${run.id} trades.csv`, toCsv([header, ...body]), 'text/csv;charset=utf-8'))) return;
    notify({ level: 'success', topic: 'backtest', inbox: false, title: `Exported ${rows.length} trades to CSV` });
  };

  if (!run.trades.length) return <div className="card"><Empty title="No trades" body="The entry conditions were never met in this period with these settings." /></div>;

  return (
    <div className="stack">
      <div className="card card-pad stack-sm">
        <div className="row">
          <select className="select select-sm" style={{ width: 'auto' }} value={sym} onChange={(e) => setSym(e.target.value)} aria-label="Filter by symbol">
            <option value="">All symbols</option>{symbols.map((s) => <option key={s}>{s}</option>)}
          </select>
          <select className="select select-sm" style={{ width: 'auto' }} value={dir} onChange={(e) => setDir(e.target.value)} aria-label="Filter by direction">
            <option value="">Long & short</option><option value="LONG">Long</option><option value="SHORT">Short</option>
          </select>
          <select className="select select-sm" style={{ width: 'auto' }} value={result} onChange={(e) => setResult(e.target.value)} aria-label="Filter by result">
            <option value="">Wins & losses</option><option value="win">Winners</option><option value="loss">Losers</option>
          </select>
          <select className="select select-sm" style={{ width: 'auto' }} value={reason} onChange={(e) => setReason(e.target.value)} aria-label="Filter by exit reason">
            <option value="">All exit reasons</option>{reasons.map((r) => <option key={r} value={r}>{EXIT_LABEL[r]}</option>)}
          </select>
          <input type="date" className="input input-sm" style={{ width: 150 }} value={from} onChange={(e) => setFrom(e.target.value)} aria-label="Entry from" />
          <input type="date" className="input input-sm" style={{ width: 150 }} value={to} onChange={(e) => setTo(e.target.value)} aria-label="Entry to" />
          <span style={{ flex: 1 }} />
          <button className="btn btn-sm" onClick={exportCsv}><Icon name="download" size={14} />CSV / Excel</button>
        </div>
        <div className="small muted">{rows.length} of {run.trades.length} trades · net {fmtInr(net)}</div>
      </div>
      <div className="table-wrap">
        <table className="table">
          <thead><tr>
            {th('symbol', 'Symbol')}<th>Dir</th>{th('entryTs', 'Entry')}<th className="num">Entry ₹</th>{th('exitTs', 'Exit')}<th className="num">Exit ₹</th>
            <th className="num">Qty</th><th>Exit reason</th>{th('holdingBars', 'Held', true)}<th className="num">Charges</th>{th('netPnl', 'Net P&L', true)}{th('returnPct', 'Return', true)}<th />
          </tr></thead>
          <tbody>
            {view.map((t) => (
              <TradeRow key={t.id} t={t} open={open === t.id} onToggle={() => setOpen(open === t.id ? null : t.id)} />
            ))}
          </tbody>
        </table>
      </div>
      {pages > 1 && (
        <div className="row" style={{ justifyContent: 'center' }}>
          <button className="btn btn-sm" disabled={page === 0} onClick={() => setPage(page - 1)}><Icon name="back" size={14} />Prev</button>
          <span className="small muted">Page {page + 1} of {pages}</span>
          <button className="btn btn-sm" disabled={page >= pages - 1} onClick={() => setPage(page + 1)}>Next<Icon name="chevron" size={14} /></button>
        </div>
      )}
    </div>
  );
}

const fmtIso = (ts: number) => new Date(ts).toISOString().slice(0, 10);
const valuesText = (v: Record<string, number | null>) => Object.entries(v).map(([k, x]) => `${k}=${x === null ? 'n/a' : Number(x.toFixed(4))}`).join('; ');

function TradeRow({ t, open, onToggle }: { t: Trade; open: boolean; onToggle: () => void }) {
  return (
    <>
      <tr className="clickable" onClick={onToggle} aria-expanded={open}>
        <td><strong>{t.symbol}</strong>{t.ambiguous && <span className="badge warn" style={{ marginLeft: 6 }} title="Stop-loss and target in the same candle">ambiguous</span>}</td>
        <td><span className={`badge ${t.direction === 'LONG' ? 'pos' : 'neg'}`}>{t.direction === 'LONG' ? 'L' : 'S'}</span></td>
        <td>{fmtDate(t.entryTs)}</td><td className="num">{fmtNum(t.entryPrice)}</td>
        <td>{fmtDate(t.exitTs)}</td><td className="num">{fmtNum(t.exitPrice)}</td>
        <td className="num">{fmtInt(t.qty)}</td><td>{EXIT_LABEL[t.exitReason]}</td>
        <td className="num">{t.holdingBars}</td><td className="num">{fmtInr(t.charges + t.slippageCost)}</td>
        <td className={`num ${signClass(t.netPnl)}`}><strong>{fmtInr(t.netPnl)}</strong></td>
        <td className={`num ${signClass(t.returnPct)}`}>{fmtPct(t.returnPct)}</td>
        <td><Icon name={open ? 'chevronDown' : 'chevron'} size={14} /></td>
      </tr>
      {open && (
        <tr><td colSpan={13} style={{ whiteSpace: 'normal', background: 'var(--surface-2)' }}>
          <div className="grid-3" style={{ padding: '4px 0' }}>
            <dl className="kv">
              <dt>Trade</dt><dd className="mono">{t.id} · v{t.versionNo} · {TIMEFRAME_LABEL[t.timeframe]}</dd>
              <dt>Signal date</dt><dd>{fmtDate(t.signalTs)}</dd>
              <dt>Initial stop / target</dt><dd>{t.initialSl ?? '–'} / {t.initialTarget ?? '–'}</dd>
              <dt>Gross P&L</dt><dd>{fmtInr(t.grossPnl, true)}</dd>
              <dt>Charges · slippage</dt><dd>{fmtInr(t.charges, true)} · {fmtInr(t.slippageCost, true)}</dd>
              <dt>Holding</dt><dd>{t.holdingBars} bars · {t.holdingDays} days</dd>
            </dl>
            <div><div className="label">Entry condition values</div><ValuesList v={t.entryValues} /></div>
            <div><div className="label">Exit values</div><ValuesList v={t.exitValues} /></div>
          </div>
        </td></tr>
      )}
    </>
  );
}

const ValuesList = ({ v }: { v: Record<string, number | null> }) => (
  <dl className="kv small" style={{ marginTop: 6 }}>
    {Object.entries(v).map(([k, x]) => <Fragment key={k}><dt>{k}</dt><dd>{x === null ? 'n/a' : fmtNum(x)}</dd></Fragment>)}
  </dl>
);

function SettingsUsed({ run }: { run: BacktestRun }) {
  const s = run.settings;
  return (
    <div className="grid-2">
      <section className="card">
        <div className="card-head"><h2>Traceability</h2></div>
        <div className="card-body">
          <dl className="kv">
            <dt>Run ID</dt><dd className="mono">{run.id}</dd>
            <dt>Strategy</dt><dd><a href={`#create-${run.strategyId}`}>{run.strategyName}</a></dd>
            <dt>Strategy version</dt><dd>v{run.versionNo} <span className="mono muted">({run.versionId})</span></dd>
            <dt>Data source</dt><dd>{run.dataSource}</dd>
            <dt>Data snapshot</dt><dd className="mono">{run.snapshotId}</dd>
            <dt>Period</dt><dd>{fmtDate(run.from)} – {fmtDate(run.to)}</dd>
            <dt>Timeframe</dt><dd>{TIMEFRAME_LABEL[s.timeframe]}</dd>
            <dt>Symbols tested</dt><dd style={{ whiteSpace: 'normal' }}>{run.symbolsTested.join(', ')}</dd>
            <dt>Queued / finished</dt><dd>{fmtDateTime(run.createdAt)} / {fmtDateTime(run.finishedAt)}</dd>
          </dl>
        </div>
      </section>
      <section className="card">
        <div className="card-head"><h2>Execution settings</h2></div>
        <div className="card-body">
          <dl className="kv">
            <dt>Initial capital</dt><dd>{fmtInr(s.capital)}</dd>
            <dt>Position sizing</dt><dd>{s.sizing.method.replace('_', ' ')} · {s.sizing.value}</dd>
            <dt>Compounding</dt><dd>{s.compounding ? 'On' : 'Off'}</dd>
            <dt>Max open positions</dt><dd>{s.maxOpenPositions}</dd>
            <dt>Max allocation / instrument</dt><dd>{s.maxAllocPct}%</dd>
            <dt>Slippage</dt><dd>{s.slippagePct}% per side</dd>
            <dt>Same-candle rule</dt><dd>Stop-loss first{s.sameCandleRule === 'flag' ? ', flagged' : ''}</dd>
            <dt>Prices</dt><dd>{s.adjusted ? 'Adjusted' : 'Unadjusted'}</dd>
            <dt>Charges</dt><dd style={{ whiteSpace: 'normal' }}>Brokerage {s.charges.brokeragePct}% (cap ₹{s.charges.brokerageCap}), STT {s.charges.sttBuyPct}%/{s.charges.sttSellPct}%, exchange {s.charges.exchangePct}%, SEBI {s.charges.sebiPct}%, stamp {s.charges.stampBuyPct}%, GST {s.charges.gstPct}%</dd>
            <dt>Shorts</dt><dd>Block 100% of notional as margin; leverage is not modelled</dd>
          </dl>
        </div>
      </section>
      {run.log.length > 0 && (
        <section className="card" style={{ gridColumn: '1 / -1' }}>
          <div className="card-head"><h2>Engine log</h2><span className="small muted">Rejected and cancelled orders</span></div>
          <div className="card-body"><pre className="mono" style={{ margin: 0, maxHeight: 240, overflow: 'auto', whiteSpace: 'pre-wrap' }}>{run.log.slice(0, 200).join('\n')}</pre></div>
        </section>
      )}
    </div>
  );
}

export function ResultsScreen({ id }: { id: string }) {
  const liveRun = useApp((s) => s.live[id]);
  const [run, setRun] = useState<BacktestRun | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<'summary' | 'ledger' | 'settings'>('summary');

  useEffect(() => {
    setRun(null); setError(null);
    api.backtests.get(id).then(setRun).catch((e) => setError((e as Error).message));
  }, [id, liveRun?.status]);

  if (error) return <div className="card"><Empty title="Run not found" body={error} action={<a className="btn" href="#runs">All runs</a>} /></div>;
  if (!run) return <div className="empty"><span className="spinner" /> Loading results…</div>;

  const current = liveRun ?? run;
  if (current.status === 'QUEUED' || current.status === 'RUNNING') {
    return (
      <div className="card card-pad stack" aria-live="polite">
        <h1>{run.strategyName} v{run.versionNo}</h1>
        <p className="muted">{current.status === 'QUEUED' ? 'Waiting to start…' : `Running backtest… ${current.progress}%`}</p>
        <div className="progress"><div style={{ width: `${Math.max(3, current.progress)}%` }} /></div>
        <div><button className="btn btn-sm" onClick={() => api.backtests.cancel(run.id)}><Icon name="stop" size={14} />Cancel run</button></div>
      </div>
    );
  }
  if (run.status !== 'COMPLETED' || !run.metrics) {
    return (
      <div className="stack">
        <h1>{run.strategyName} v{run.versionNo}</h1>
        <Alert level={run.status === 'CANCELLED' ? 'info' : 'error'} title={run.status === 'CANCELLED' ? 'Run cancelled' : 'Run failed'}>{run.error}</Alert>
        <div className="row"><button className="btn btn-primary" onClick={() => navigate(`#backtest-${run.strategyId}`)}>Set up a new run</button></div>
      </div>
    );
  }

  const exportSummary = async () => {
    const rows: unknown[][] = [['Metric', 'Value'], ['Strategy', run.strategyName], ['Version', `v${run.versionNo}`], ['Run', run.id],
      ['Period', `${run.from} to ${run.to}`], ['Data source', run.dataSource], ['Snapshot', run.snapshotId],
      ...metricRows(run.metrics!).map(([k, v]) => [k, v])];
    if (!(await saveFile(`${run.strategyName} v${run.versionNo} ${run.id} summary.csv`, toCsv(rows), 'text/csv;charset=utf-8'))) return;
    notify({ level: 'success', topic: 'backtest', inbox: false, title: 'Exported summary to CSV' });
  };

  return (
    <div>
      <div className="page-head">
        <div>
          <div className="row"><h1>{run.strategyName}</h1><span className="badge accent">v{run.versionNo}</span><span className="badge">Historical backtest – simulated</span></div>
          <p>{fmtDate(run.from)} – {fmtDate(run.to)} · {TIMEFRAME_LABEL[run.settings.timeframe]} · {run.symbolsTested.length} symbols · run {run.id}</p>
        </div>
        <div className="row no-print">
          <button className="btn btn-sm" onClick={exportSummary}><Icon name="download" size={14} />Summary CSV</button>
          {!isFramed() && <button className="btn btn-sm" onClick={() => window.print()}><Icon name="printer" size={14} />Print / PDF</button>}
          <button className="btn btn-sm btn-primary" onClick={() => navigate(`#backtest-${run.strategyId}`)}><Icon name="play" size={14} />Rerun</button>
        </div>
      </div>
      {run.warnings.length > 0 && <div style={{ marginBottom: 16 }}><MessageList messages={run.warnings} /></div>}
      <div className="no-print">
        <Tabs value={tab} onChange={setTab} tabs={[
          { value: 'summary', label: 'Summary' },
          { value: 'ledger', label: <>Trade ledger <span className="badge">{run.trades.length}</span></> },
          { value: 'settings', label: 'Settings used' },
        ]} />
      </div>
      {tab === 'summary' && <Summary run={run} />}
      {tab === 'ledger' && <Ledger run={run} />}
      {tab === 'settings' && <SettingsUsed run={run} />}
      <p className="small muted" style={{ marginTop: 16 }}>Backtest results are simulations on historical data and do not guarantee future performance.</p>
    </div>
  );
}
