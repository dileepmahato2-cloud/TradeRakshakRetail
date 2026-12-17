import { useEffect, useMemo, useRef, useState } from 'react';
import { api, ApiError } from '../../api/client';
import { config, dataEnd } from '../../api/config';
import { events } from '../../api/events';
import { load, save } from '../../api/storage';
import type { BacktestSettings, CoverageReport, RangePreset, SizingMethod } from '../../types/backtest';
import type { Strategy, StrategyVersion } from '../../types/strategy';
import { expressionText } from '../../core/conditions';
import { chargeTemplate, defaultSettings } from '../../core/defaults';
import { TIMEFRAME_LABEL } from '../../core/timeframes';
import { validateSettings } from '../../core/validation';
import { resolveRange } from '../../core/universe';
import { notify } from '../../notifications/store';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDate, fmtPctPlain } from '../format';
import { Alert, Empty, Field, MessageList, NumberInput, Segmented, Switch } from '../components/common';
import { Icon } from '../components/Icon';

// 5Y is not offered: the server allows at most 3 years on daily and weekly bars (design v5 section 7.4).
const RANGES: Array<{ value: RangePreset; label: string }> = [
  { value: '1M', label: '1M' }, { value: '3M', label: '3M' }, { value: '6M', label: '6M' }, { value: '1Y', label: '1Y' },
  { value: '2Y', label: '2Y' }, { value: '3Y', label: '3Y' }, { value: 'CUSTOM', label: 'Custom' },
];

const SIZING: Record<SizingMethod, { label: string; unit: string; hint: string }> = {
  pct_capital: { label: '% of available capital', unit: '%', hint: 'Share of current equity per trade (or of initial capital when compounding is off).' },
  fixed_amount: { label: 'Fixed amount per trade', unit: '₹', hint: 'Rupee value per trade, rounded down to whole shares.' },
  fixed_qty: { label: 'Fixed quantity', unit: 'shares', hint: 'Same number of shares every trade.' },
  risk_pct: { label: 'Risk-based (% at stop-loss)', unit: '%', hint: 'Size so that hitting the stop-loss loses this share of equity.' },
};

function CoveragePanel({ report, loading }: { report: CoverageReport | null; loading: boolean }) {
  const [open, setOpen] = useState(false);
  if (!report) return <div className="card card-pad row"><span className="spinner" /> Checking data coverage…</div>;
  const included = report.symbols.filter((s) => s.included).length;
  const withGaps = report.symbols.filter((s) => s.missingIntervals.length > 0);
  return (
    <section className="card" aria-busy={loading}>
      <div className="card-head">
        <h2>Data coverage</h2>
        {loading ? <span className="spinner" /> : report.runnable ? <span className="badge pos">Ready</span> : <span className="badge neg">Blocked</span>}
      </div>
      <div className="card-body stack">
        <dl className="kv">
          <dt>Source</dt><dd>{report.dataSource}</dd>
          <dt>Snapshot</dt><dd className="mono">{report.snapshotId}</dd>
          <dt>Period</dt><dd>{fmtDate(report.from)} – {fmtDate(report.to)} · {report.expectedBars} trading days</dd>
          <dt>Timeframe</dt><dd>{TIMEFRAME_LABEL[report.timeframe]}</dd>
          <dt>Symbols</dt><dd>{included} of {report.symbols.length} included · average coverage {fmtPctPlain(report.overallCoveragePct)}</dd>
          <dt>Prices</dt><dd>Adjusted for splits and bonuses · timestamps are IST session dates</dd>
        </dl>
        <MessageList messages={report.messages} />
        {report.symbols.length > 0 && (
          <div>
            <button className="btn btn-sm btn-ghost" onClick={() => setOpen(!open)} aria-expanded={open}>
              <Icon name={open ? 'chevronDown' : 'chevron'} size={14} />Per-symbol coverage{withGaps.length ? ` (${withGaps.length} with gaps)` : ''}
            </button>
            {open && (
              <div className="table-wrap" style={{ maxHeight: 280, marginTop: 8 }}>
                <table className="table">
                  <thead><tr><th>Symbol</th><th className="num">Coverage</th><th>First bar</th><th>Missing intervals</th><th>Status</th></tr></thead>
                  <tbody>
                    {report.symbols.map((s) => (
                      <tr key={s.symbol}>
                        <td><strong>{s.symbol}</strong></td>
                        <td className="num">{fmtPctPlain(s.coveragePct)}</td>
                        <td>{fmtDate(s.firstBar)}</td>
                        <td className="small">{s.missingIntervals.length ? s.missingIntervals.slice(0, 2).map((m) => `${fmtDate(m.from)}–${fmtDate(m.to)}`).join('; ') + (s.missingIntervals.length > 2 ? ` +${s.missingIntervals.length - 2}` : '') : '–'}</td>
                        <td>{s.included ? <span className="badge pos">Included</span> : <span className="badge neg">Excluded</span>}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </div>
        )}
      </div>
    </section>
  );
}

export function BacktestScreen({ id }: { id?: string }) {
  const strategies = useApp((s) => s.strategies);
  const live = useApp((s) => s.live);
  const runs = useApp((s) => s.runs);
  const [strategy, setStrategy] = useState<Strategy | null>(null);
  const [version, setVersion] = useState<StrategyVersion | null>(null);
  const [settings, setSettings] = useState<BacktestSettings | null>(null);
  const [coverage, setCoverage] = useState<CoverageReport | null>(null);
  const [covLoading, setCovLoading] = useState(false);
  const [starting, setStarting] = useState(false);
  const [showCharges, setShowCharges] = useState(false);
  const [myRunId, setMyRunId] = useState<string | null>(null);
  const covSeq = useRef(0);

  useEffect(() => {
    setStrategy(null); setVersion(null); setSettings(null); setCoverage(null); setMyRunId(null);
    if (!id) return;
    api.strategies.get(id).then(({ strategy: s, version: v }) => {
      setStrategy(s); setVersion(v);
      if (v) {
        const saved = load<BacktestSettings | null>(`settings:${s.id}`, null);
        const base = defaultSettings(v.definition);
        setSettings(saved ? { ...base, ...saved, timeframe: v.definition.setup.timeframe } : base);
      }
    }).catch((e) => { notify({ level: 'error', title: 'Could not open strategy', body: (e as Error).message, inbox: false }); navigate('#backtest'); });
  }, [id]);

  // Coverage check runs whenever the period or strategy changes.
  useEffect(() => {
    if (!version || !settings) return;
    const seq = ++covSeq.current;
    setCovLoading(true);
    const t = setTimeout(() => {
      api.data.coverage(version.definition.setup, settings, version.definition).then((r) => {
        if (seq === covSeq.current) { setCoverage(r); setCovLoading(false); }
      });
    }, 250);
    return () => clearTimeout(t);
  }, [version, settings?.range, settings?.from, settings?.to, settings?.adjusted]); // eslint-disable-line react-hooks/exhaustive-deps

  // Jump to results when the run started here finishes while the user is still on this page.
  useEffect(() => {
    if (!myRunId) return;
    return events.on((e) => {
      if (e.type === 'run.completed' && e.run.id === myRunId) navigate(`#results-${myRunId}`);
    });
  }, [myRunId]);

  const msgs = useMemo(() => (settings && version ? validateSettings(settings, version.definition) : []), [settings, version]);
  const errors = msgs.filter((m) => m.level === 'error');
  const myRun = myRunId ? live[myRunId] : undefined;
  const activeCount = Object.keys(live).length;

  if (!id) {
    const eligible = strategies.filter((s) => s.currentVersionId && s.status !== 'ARCHIVED');
    return (
      <div>
        <div className="page-head"><div><h1>Backtest</h1><p>Pick a saved strategy to test on historical data.</p></div></div>
        {eligible.length === 0 ? (
          <div className="card"><Empty title="No saved strategies" body="Save a strategy (not just a draft) to backtest it." action={<a className="btn btn-primary" href="#create"><Icon name="plus" />Create strategy</a>} /></div>
        ) : (
          <div className="strat-list">
            {eligible.map((s) => (
              <button key={s.id} className="card strat" style={{ textAlign: 'left', cursor: 'pointer', border: '1px solid var(--line)' }} onClick={() => navigate(`#backtest-${s.id}`)}>
                <div><div className="strat-title">{s.name}<span className="badge">v{s.currentVersionNo}</span></div><div className="strat-meta">{s.tags.join(' · ')}</div></div>
                <span className="btn btn-sm btn-primary"><Icon name="play" size={14} />Set up backtest</span>
              </button>
            ))}
          </div>
        )}
      </div>
    );
  }

  if (!strategy) return <div className="empty"><span className="spinner" /> Loading…</div>;
  if (!version || !settings) {
    return <div className="card"><Empty title="Save a version first" body="This strategy only has a draft. Open it and save from the Review step." action={<a className="btn btn-primary" href={`#create-${strategy.id}`}>Open strategy</a>} /></div>;
  }

  const set = (patch: Partial<BacktestSettings>) => setSettings({ ...settings, ...patch });
  const def = version.definition;
  const { from, to } = resolveRange(settings, dataEnd());
  const recent = runs.filter((r) => r.strategyId === strategy.id).slice(0, 5);

  const start = async () => {
    setStarting(true);
    try {
      save(`settings:${strategy.id}`, settings);
      const run = await api.backtests.start(strategy.id, settings);
      setMyRunId(run.id);
      notify({ level: 'info', topic: 'backtest', title: `Backtest queued: ${strategy.name} v${version.versionNo}`, body: `${fmtDate(run.from)} – ${fmtDate(run.to)} · ${run.symbolsTested.length} symbols`, inbox: false });
    } catch (e) {
      const details = e instanceof ApiError ? e.details : [];
      notify({ level: 'error', topic: 'backtest', title: 'Backtest not started', body: (e as Error).message + (details.length ? ` ${details.filter((d) => d.level === 'error').map((d) => d.message).join(' ')}` : ''), inbox: false });
    } finally {
      setStarting(false);
    }
  };

  return (
    <div>
      <div className="page-head">
        <div>
          <h1>Backtest: {strategy.name}</h1>
          <p>Version v{version.versionNo} · {TIMEFRAME_LABEL[def.setup.timeframe]} · <a href={`#create-${strategy.id}`}>edit strategy</a></p>
        </div>
      </div>

      <div className="stack">
        <section className="card">
          <div className="card-head"><h2>Strategy under test</h2><span className="badge accent">v{version.versionNo}</span></div>
          <div className="card-body stack-sm">
            {def.setup.direction !== 'SHORT' && <div className="expr">{expressionText(def.entry.long, def.setup.timeframe) || '–'}</div>}
            {def.setup.direction !== 'LONG' && <div className="expr">{expressionText(def.entry.short, def.setup.timeframe) || '–'}</div>}
            {strategy.draft && <Alert level="warning">This strategy has unsaved edits. The backtest uses saved version v{version.versionNo}.</Alert>}
          </div>
        </section>

        <section className="card">
          <div className="card-head"><h2>Period</h2></div>
          <div className="card-body stack">
            <Segmented ariaLabel="Date range" value={settings.range} options={RANGES} onChange={(range) => set({ range, from: range === 'CUSTOM' ? settings.from || from : settings.from, to: range === 'CUSTOM' ? settings.to || to : settings.to })} />
            {settings.range === 'CUSTOM' ? (
              <div className="row">
                <input type="date" className="input" style={{ width: 170 }} min={config.data.start ?? undefined} max={config.data.end ?? undefined} value={settings.from} onChange={(e) => set({ from: e.target.value })} aria-label="Start date" />
                <span className="muted">to</span>
                <input type="date" className="input" style={{ width: 170 }} min={config.data.start ?? undefined} max={config.data.end ?? undefined} value={settings.to} onChange={(e) => set({ to: e.target.value })} aria-label="End date" />
              </div>
            ) : <p className="small muted">{fmtDate(from)} – {fmtDate(to)} (ends at the last session with stored prices)</p>}
          </div>
        </section>

        <CoveragePanel report={coverage} loading={covLoading} />

        <div className="grid-2">
          <section className="card">
            <div className="card-head"><h2>Capital & sizing</h2></div>
            <div className="card-body stack">
              <Field label="Initial capital" htmlFor="cap">
                <div className="input-affix"><NumberInput id="cap" value={settings.capital} onChange={(capital) => set({ capital })} min={10000} step={10000} /><span className="affix">₹</span></div>
              </Field>
              <Field label="Position sizing" htmlFor="sz" hint={SIZING[settings.sizing.method].hint}>
                <div className="row" style={{ flexWrap: 'nowrap' }}>
                  <select id="sz" className="select" value={settings.sizing.method}
                    onChange={(e) => { const method = e.target.value as SizingMethod; set({ sizing: { method, value: method === 'fixed_amount' ? 10000 : method === 'fixed_qty' ? 10 : method === 'risk_pct' ? 1 : 10 } }); }}>
                    {(Object.keys(SIZING) as SizingMethod[]).map((m) => <option key={m} value={m} disabled={m === 'risk_pct' && !def.exit.stopLoss}>{SIZING[m].label}</option>)}
                  </select>
                  <div className="input-affix" style={{ width: 150, flex: 'none' }}><NumberInput value={settings.sizing.value} onChange={(value) => set({ sizing: { ...settings.sizing, value } })} min={0} ariaLabel="Sizing value" /><span className="affix">{SIZING[settings.sizing.method].unit}</span></div>
                </div>
              </Field>
              <Switch checked={settings.compounding} onChange={(compounding) => set({ compounding })} label="Compounding (size from current equity)" />
            </div>
          </section>
          <section className="card">
            <div className="card-head"><h2>Risk limits</h2></div>
            <div className="card-body stack">
              <Field label="Max open positions" htmlFor="mop"><NumberInput id="mop" value={settings.maxOpenPositions} onChange={(v) => set({ maxOpenPositions: Math.floor(v) })} min={1} max={50} /></Field>
              <Field label="Max allocation per instrument" htmlFor="mai" hint="Caps any single position as a share of equity.">
                <div className="input-affix"><NumberInput id="mai" value={settings.maxAllocPct} onChange={(maxAllocPct) => set({ maxAllocPct })} min={1} max={100} /><span className="affix">%</span></div>
              </Field>
            </div>
          </section>
        </div>

        <section className="card">
          <div className="card-head"><h2>Costs & simulation rules</h2></div>
          <div className="card-body stack">
            <div className="grid-3">
              <Field label="Slippage per side" htmlFor="slip" hint="Applied against you on market and stop fills.">
                <div className="input-affix"><NumberInput id="slip" value={settings.slippagePct} onChange={(slippagePct) => set({ slippagePct })} min={0} max={2} step={0.01} /><span className="affix">%</span></div>
              </Field>
              <Field label="Same-candle stop-loss & target" htmlFor="scr" hint="Daily candles cannot show which was hit first; the stop-loss is assumed (conservative).">
                <select id="scr" className="select" value={settings.sameCandleRule} onChange={(e) => set({ sameCandleRule: e.target.value as BacktestSettings['sameCandleRule'] })}>
                  <option value="flag">Stop-loss first, flag as ambiguous</option>
                  <option value="sl_first">Stop-loss first</option>
                </select>
              </Field>
              <Field label="Price series" htmlFor="adj" hint="Adjusted: splits and bonuses on record are taken out, and a stock with an unexplained price jump is left out. Unadjusted: prices exactly as traded.">
                <select id="adj" className="select" value={settings.adjusted ? 'adj' : 'raw'} onChange={(e) => set({ adjusted: e.target.value === 'adj' })}>
                  <option value="adj">Adjusted</option>
                  <option value="raw">Unadjusted</option>
                </select>
              </Field>
            </div>
            <button className="btn btn-sm btn-ghost" style={{ justifySelf: 'start' }} onClick={() => setShowCharges(!showCharges)} aria-expanded={showCharges}>
              <Icon name={showCharges ? 'chevronDown' : 'chevron'} size={14} />Brokerage, taxes and statutory charges ({def.setup.segment.replace('_', ' ')} {def.setup.style === 'INTRADAY' ? 'intraday' : 'delivery'})
            </button>
            {showCharges && (
              <div className="stack-sm">
                <Alert level="info">Default rates are editable estimates for simulation. Check current exchange, STT, stamp duty and GST rates with your broker.</Alert>
                <div className="grid-4">
                  {([['brokeragePct', 'Brokerage %'], ['brokerageCap', 'Brokerage cap ₹/order'], ['sttBuyPct', 'STT buy %'], ['sttSellPct', 'STT sell %'],
                    ['exchangePct', 'Exchange txn %'], ['sebiPct', 'SEBI fee %'], ['stampBuyPct', 'Stamp duty (buy) %'], ['gstPct', 'GST % on fees']] as const).map(([k, label]) => (
                    <Field key={k} label={label} htmlFor={k}><NumberInput id={k} value={settings.charges[k]} onChange={(v) => set({ charges: { ...settings.charges, [k]: v } })} min={0} step={0.0001} /></Field>
                  ))}
                </div>
                <button className="btn btn-sm" style={{ justifySelf: 'start' }} onClick={() => set({ charges: chargeTemplate(def.setup.segment, def.setup.style) })}>Reset to defaults</button>
              </div>
            )}
          </div>
        </section>

        <MessageList messages={msgs} />

        {myRun && (
          <section className="card card-pad stack-sm" aria-live="polite">
            <div className="row-between"><strong>{myRun.status === 'QUEUED' ? 'Queued…' : `Running… ${myRun.progress}%`}</strong>
              <button className="btn btn-sm" onClick={() => api.backtests.cancel(myRun.id)}><Icon name="stop" size={14} />Cancel</button></div>
            <div className="progress"><div style={{ width: `${Math.max(3, myRun.progress)}%` }} /></div>
            <p className="small muted">You can leave this page; you will get a notification when it finishes.</p>
          </section>
        )}

        <div className="row">
          <button className="btn btn-primary" onClick={start} disabled={starting || errors.length > 0 || !coverage?.runnable || covLoading || !!myRun || activeCount >= config.limits.concurrentBacktests}>
            {starting ? <span className="spinner" /> : <Icon name="play" />}Run backtest
          </button>
          {activeCount >= config.limits.concurrentBacktests && !myRun && <span className="small muted">{config.limits.concurrentBacktests} backtests are already running (plan limit).</span>}
          {coverage && !coverage.runnable && <span className="small neg">Fix the data coverage errors above to run.</span>}
        </div>

        {recent.length > 0 && (
          <section className="card">
            <div className="card-head"><h2>Recent runs of this strategy</h2><a href="#runs" className="small">All runs</a></div>
            <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
              <table className="table">
                <thead><tr><th>Run</th><th>Version</th><th>Period</th><th>Status</th><th className="num">Net return</th></tr></thead>
                <tbody>
                  {recent.map((r) => (
                    <tr key={r.id} className="clickable" onClick={() => navigate(`#results-${r.id}`)}>
                      <td className="mono">{r.id}</td><td>v{r.versionNo}</td><td>{fmtDate(r.from)} – {fmtDate(r.to)}</td>
                      <td>{r.status.toLowerCase()}</td>
                      <td className={`num ${r.metrics ? (r.metrics.totalReturnPct >= 0 ? 'pos' : 'neg') : ''}`}>{r.metrics ? `${r.metrics.totalReturnPct >= 0 ? '+' : ''}${r.metrics.totalReturnPct.toFixed(2)}%` : '–'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        )}
      </div>
    </div>
  );
}
