// Optimize (spec Section 14): choose parameters and ranges, see the combination count,
// run in-sample / out-of-sample or walk-forward, compare variants on several metrics,
// and save a chosen variant as a new strategy.

import { useEffect, useMemo, useState } from 'react';
import { api, ApiError } from '../../api/client';
import { config, dataEnd } from '../../api/config';
import { events } from '../../api/events';
import { load } from '../../api/storage';
import { optimize, type OptimizationJob } from '../../api/optimize';
import type { BacktestSettings, RangePreset } from '../../types/backtest';
import type { Strategy } from '../../types/strategy';
import { defaultSettings } from '../../core/defaults';
import {
  combinationCount, defaultRange, MAX_COMBINATIONS, MAX_PARAMS, rangeValues, sortCombos, validateConfig,
  type ComboMetrics, type ComboResult, type OptimizeConfig, type RankMetric, type Tunable, type TunableRange,
} from '../../engine/optimize';
import { resolveRange } from '../../core/universe';
import { notify } from '../../notifications/store';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDate, fmtDateTime, fmtNum, fmtPct, fmtPctPlain, signClass } from '../format';
import { Alert, Empty, Field, MessageList, NumberInput, Segmented } from '../components/common';
import { Icon } from '../components/Icon';

const RANK_LABEL: Record<RankMetric, string> = {
  score: 'Robustness (average rank of 4 metrics)', oosReturn: 'Out-of-sample return', oosProfitFactor: 'Out-of-sample profit factor',
  oosDrawdown: 'Out-of-sample drawdown (lowest first)', isReturn: 'In-sample return (not recommended)',
};
const FLAG_LABEL = { small_sample: 'Small sample', overfit: 'Possible overfit', losing_oos: 'Loses out of sample' } as const;
// 5Y is not offered: the server allows at most 3 years on daily and weekly bars (design v5 section 7.4).
const RANGES: Array<{ value: RangePreset; label: string }> = [
  { value: '1Y', label: '1Y' }, { value: '2Y', label: '2Y' }, { value: '3Y', label: '3Y' },
];

function Setup({ strategy }: { strategy: Strategy }) {
  const [tunables, setTunables] = useState<Tunable[] | null>(null);
  const [versionNo, setVersionNo] = useState(0);
  const [selected, setSelected] = useState<TunableRange[]>([]);
  const [mode, setMode] = useState<OptimizeConfig['mode']>('split');
  const [splitPct, setSplitPct] = useState(70);
  const [windows, setWindows] = useState(3);
  const [minTrades, setMinTrades] = useState(10);
  const [settings, setSettings] = useState<BacktestSettings | null>(null);
  const [busy, setBusy] = useState(false);
  const running = useApp((s) => s.optJobs.some((j) => j.status === 'QUEUED' || j.status === 'RUNNING'));

  useEffect(() => {
    setTunables(null); setSelected([]);
    optimize.tunables(strategy.id).then(async (r) => {
      setTunables(r.tunables); setVersionNo(r.versionNo);
      const first = r.tunables.find((t) => t.group !== 'Exits') ?? r.tunables[0];
      const sl = r.tunables.find((t) => t.key === 'exit.stopLoss.value');
      setSelected([first, sl].filter((t): t is Tunable => !!t).filter((t, i, a) => a.indexOf(t) === i).slice(0, 2).map(defaultRange));
      const { version } = await api.strategies.get(strategy.id);
      const saved = load<BacktestSettings | null>(`settings:${strategy.id}`, null);
      const base = defaultSettings(version!.definition);
      setSettings({ ...base, ...(saved ?? {}), range: '3Y', timeframe: version!.definition.setup.timeframe });
    }).catch((e) => notify({ level: 'error', title: 'Cannot optimise this strategy', body: (e as Error).message, inbox: false }));
  }, [strategy.id]);

  const cfg: OptimizeConfig = { ranges: selected, mode, splitPct, windows, rankBy: 'score', minTrades };
  const errors = useMemo(() => (tunables ? validateConfig(cfg, tunables) : []), [tunables, selected, mode, splitPct, windows, minTrades]); // eslint-disable-line react-hooks/exhaustive-deps
  const n = combinationCount(selected);
  const runs = mode === 'split' ? n * 2 : n * windows + windows;

  if (!tunables || !settings) return <div className="card card-pad row"><span className="spinner" /> Loading parameters…</div>;
  if (!tunables.length) return <div className="card"><Empty title="Nothing to optimise" body="This version has no numeric parameters (periods, levels, stop-loss, target)." /></div>;

  const toggle = (t: Tunable) => {
    if (selected.some((r) => r.key === t.key)) setSelected(selected.filter((r) => r.key !== t.key));
    else if (selected.length < MAX_PARAMS) setSelected([...selected, defaultRange(t)]);
  };
  const setRange = (key: string, patch: Partial<TunableRange>) => setSelected(selected.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  const groups = [...new Set(tunables.map((t) => t.group))];
  const { from, to } = resolveRange(settings, dataEnd());

  const start = async () => {
    setBusy(true);
    try {
      const job = await optimize.start(strategy.id, cfg, settings);
      notify({ level: 'info', topic: 'backtest', inbox: false, title: `Optimisation started: ${job.combinations} combinations`, body: `${strategy.name} v${job.versionNo}` });
      navigate(`#optimize-${job.id}`);
    } catch (e) {
      notify({ level: 'error', topic: 'backtest', inbox: false, title: 'Optimisation not started', body: e instanceof ApiError ? e.message : String(e) });
    } finally { setBusy(false); }
  };

  return (
    <div className="stack">
      <section className="card">
        <div className="card-head"><h2>1. Parameters to vary</h2><span className="small muted">{selected.length}/{MAX_PARAMS} selected · v{versionNo}</span></div>
        <div className="card-body stack">
          {groups.map((g) => (
            <div key={g} className="stack-sm">
              <div className="label">{g}</div>
              {tunables.filter((t) => t.group === g).map((t) => {
                const r = selected.find((x) => x.key === t.key);
                const vals = r ? rangeValues(r) : [];
                return (
                  <div key={t.key} className={`tunable${r ? ' on' : ''}`}>
                    <label className="row" style={{ gap: 8, cursor: 'pointer', flex: '1 1 260px', minWidth: 0 }}>
                      <input type="checkbox" checked={!!r} disabled={!r && selected.length >= MAX_PARAMS} onChange={() => toggle(t)} />
                      <span style={{ minWidth: 0 }}><span className="mono" style={{ overflowWrap: 'anywhere' }}>{t.label}</span> <span className="muted small">now {t.current}</span></span>
                    </label>
                    {r && (
                      <span className="row" style={{ gap: 6 }}>
                        <span className="small muted">from</span><NumberInput className="input input-sm" width={80} value={r.from} onChange={(v) => setRange(t.key, { from: v })} ariaLabel="From" />
                        <span className="small muted">to</span><NumberInput className="input input-sm" width={80} value={r.to} onChange={(v) => setRange(t.key, { to: v })} ariaLabel="To" />
                        <span className="small muted">step</span><NumberInput className="input input-sm" width={70} value={r.step} onChange={(v) => setRange(t.key, { step: v })} ariaLabel="Step" />
                        <span className="badge">{vals.length} values</span>
                      </span>
                    )}
                  </div>
                );
              })}
            </div>
          ))}
        </div>
      </section>

      <section className="card">
        <div className="card-head"><h2>2. Validation method</h2></div>
        <div className="card-body stack">
          <Segmented ariaLabel="Validation method" value={mode} onChange={setMode}
            options={[{ value: 'split', label: 'In-sample / out-of-sample' }, { value: 'walkforward', label: 'Walk-forward' }]} />
          {mode === 'split' ? (
            <Field label={`In-sample share: ${splitPct}%`} hint={`Parameters are judged on the first ${splitPct}% of the period and checked on the last ${100 - splitPct}%, which the optimiser never sees while ranking.`}>
              <input type="range" min={50} max={90} step={5} value={splitPct} onChange={(e) => setSplitPct(Number(e.target.value))} aria-label="In-sample share" />
            </Field>
          ) : (
            <Field label="Walk-forward windows" hint="Anchored: each window trains on everything before it, picks the best combination, then tests it on the next unseen slice.">
              <NumberInput value={windows} onChange={(v) => setWindows(Math.round(v))} min={2} max={6} width={90} />
            </Field>
          )}
          <div className="grid-2">
            <Field label="Period">
              <Segmented ariaLabel="Period" value={settings.range} options={RANGES} onChange={(range) => setSettings({ ...settings, range })} />
              <span className="small muted">{fmtDate(from)} – {fmtDate(to)}</span>
            </Field>
            <Field label="Minimum trades" hint="Combinations with fewer in-sample trades are flagged as small samples and ranked last.">
              <NumberInput value={minTrades} onChange={(v) => setMinTrades(Math.max(1, Math.round(v)))} min={1} width={90} />
            </Field>
          </div>
          <p className="small muted">Capital, sizing, charges and slippage come from this strategy&apos;s last backtest settings.</p>
        </div>
      </section>

      <section className="card card-pad stack-sm">
        <div className="row-between">
          <div>
            <div className="metric-inline"><strong className="num" style={{ fontSize: 22 }}>{n}</strong> combinations · {runs} backtests</div>
            <div className="small muted">Limit {Math.min(MAX_COMBINATIONS, config.limits.optimizationCombos)} combinations per job.</div>
          </div>
          <button className="btn btn-primary" disabled={busy || errors.length > 0 || running} onClick={start}>
            {busy ? <span className="spinner" /> : <Icon name="play" />}Run optimisation
          </button>
        </div>
        {running && <span className="small muted">Another optimisation is running. Open it from the history list.</span>}
        <MessageList messages={errors.map((m) => ({ code: 'V30', level: 'error' as const, message: m }))} />
      </section>
    </div>
  );
}

const pctCell = (v: number) => <td className={`num ${signClass(v)}`}>{fmtPct(v)}</td>;
const mCells = (m: ComboMetrics) => (
  <>{pctCell(m.returnPct)}<td className="num">{m.profitFactor === null ? '–' : fmtNum(m.profitFactor)}</td><td className="num">{fmtPctPlain(m.maxDrawdownPct)}</td><td className="num">{m.trades}</td></>
);

function Results({ id }: { id: string }) {
  const [job, setJob] = useState<OptimizationJob | null>(null);
  const [rankBy, setRankBy] = useState<RankMetric>('score');
  const [busyRow, setBusyRow] = useState<number | null>(null);
  const live = useApp((s) => s.optJobs.find((j) => j.id === id));
  useEffect(() => {
    let alive = true;
    optimize.get(id).then((j) => alive && setJob(j)).catch(() => alive && setJob(null));
    const off = events.on((e) => { if ((e.type === 'opt.completed' || e.type === 'opt.failed') && e.job.id === id) optimize.get(id).then(setJob); });
    return () => { alive = false; off(); };
  }, [id]);
  const cur = live ?? job;
  if (!cur) return <div className="empty"><span className="spinner" /></div>;
  if (cur.status === 'QUEUED' || cur.status === 'RUNNING') {
    return (
      <div className="card card-pad stack" aria-live="polite">
        <h2>{cur.strategyName} v{cur.versionNo}: testing {cur.combinations} combinations</h2>
        <div className="progress"><div style={{ width: `${Math.max(3, cur.progress)}%` }} /></div>
        <p className="small muted">{cur.progress}% · you can leave this page; you will be notified when it finishes.</p>
        <div><button className="btn btn-sm" onClick={() => optimize.cancel(cur.id)}><Icon name="stop" size={14} />Cancel</button></div>
      </div>
    );
  }
  if (!job || !job.result) return <Alert level={cur.status === 'CANCELLED' ? 'info' : 'error'} title={`Optimisation ${cur.status.toLowerCase()}`}>{cur.error}</Alert>;
  const r = job.result;
  const rows = sortCombos(r.combos, rankBy, job.config.minTrades);
  const best = rows[0];
  const orig = r.combos.find((c) => c.isOriginal);
  const label = (t: Tunable) => t.label.split(' in “')[0];

  const save = async (c: ComboResult) => {
    setBusyRow(c.id);
    try {
      const s = await optimize.saveVariant(job.id, c.values);
      notify({ level: 'success', topic: 'strategy', title: `Saved variant as “${s.name}”`, body: 'The original strategy is unchanged.', link: { label: 'Open', href: `#create-${s.id}` } });
    } catch (e) {
      notify({ level: 'error', topic: 'strategy', inbox: false, title: 'Could not save the variant', body: (e as Error).message });
    } finally { setBusyRow(null); }
  };

  return (
    <div className="stack">
      <div className="row-between">
        <div>
          <h2>{job.strategyName} v{job.versionNo} · {job.config.mode === 'split' ? `in-sample ${job.config.splitPct}% / out-of-sample ${100 - job.config.splitPct}%` : `walk-forward, ${job.config.windows} windows`}</h2>
          <p className="small muted">In-sample {fmtDate(r.isRange.from)} – {fmtDate(r.isRange.to)} · out-of-sample {fmtDate(r.oosRange.from)} – {fmtDate(r.oosRange.to)} · finished {fmtDateTime(job.finishedAt)}</p>
        </div>
        <span className="badge">Research only – not a guarantee of future performance</span>
      </div>
      <div className="grid-4">
        <div className="metric"><div className="k">Combinations</div><div className="v">{r.summary.combinations}</div></div>
        <div className="metric"><div className="k">Top variant, out of sample</div><div className={`v ${signClass(best?.oos.returnPct)}`}>{best ? fmtPct(best.oos.returnPct) : '–'}</div><div className="s">{orig ? `current settings ${fmtPct(orig.oos.returnPct)}` : ''}</div></div>
        <div className="metric"><div className="k">Possible overfit</div><div className="v">{r.summary.flaggedOverfit}</div><div className="s">out-of-sample under half of in-sample</div></div>
        <div className="metric"><div className="k">Small samples</div><div className="v">{r.summary.flaggedSmall}</div><div className="s">fewer than {job.config.minTrades} trades</div></div>
      </div>
      {(r.summary.flaggedOverfit > r.summary.combinations / 2 || r.summary.flaggedSmall > r.summary.combinations / 2) && (
        <Alert level="warning" title="Treat these results with caution">
          {r.summary.flaggedOverfit > r.summary.combinations / 2 ? 'Most combinations do much worse out of sample than in sample, a sign of overfitting. ' : ''}
          {r.summary.flaggedSmall > r.summary.combinations / 2 ? 'Most combinations traded too rarely for reliable statistics. ' : ''}
          Prefer a variant that stays steady across both periods over the single best number.
        </Alert>
      )}
      {job.warnings.length > 0 && <MessageList messages={job.warnings} />}

      {r.windows.length > 0 && (
        <section className="card">
          <div className="card-head"><h2>Walk-forward windows</h2>
            <span className="small muted">Stitched out-of-sample return <strong className={signClass(r.summary.walkForwardReturnPct)}>{fmtPct(r.summary.walkForwardReturnPct)}</strong>{r.summary.walkForwardEfficiency !== null && <> · efficiency {fmtNum(r.summary.walkForwardEfficiency)}</>}</span></div>
          <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
            <table className="table">
              <thead><tr><th>#</th><th>Train</th><th>Test (unseen)</th><th>Chosen values</th><th className="num">Train return</th><th className="num">Test return</th><th className="num">Test trades</th></tr></thead>
              <tbody>{r.windows.map((w) => (
                <tr key={w.index}><td>{w.index}</td><td>{fmtDate(w.trainFrom)} – {fmtDate(w.trainTo)}</td><td>{fmtDate(w.testFrom)} – {fmtDate(w.testTo)}</td>
                  <td className="small">{w.chosen ? job.tunables.map((t) => `${label(t)} ${w.chosen![t.key]}`).join(' · ') : '–'}</td>
                  <td className={`num ${signClass(w.train?.returnPct)}`}>{fmtPct(w.train?.returnPct)}</td><td className={`num ${signClass(w.test?.returnPct)}`}>{fmtPct(w.test?.returnPct)}</td><td className="num">{w.test?.trades ?? '–'}</td></tr>
              ))}</tbody>
            </table>
          </div>
          <p className="small muted" style={{ padding: '0 16px 14px' }}>Efficiency = average annualised test return ÷ average annualised training return. Near 1 is steady; well below 0.5 suggests the parameters do not carry forward.</p>
        </section>
      )}

      <section className="card">
        <div className="card-head">
          <h2>All combinations</h2>
          <label className="row small" style={{ gap: 6 }}>Rank by
            <select className="select select-sm" style={{ width: 'auto' }} value={rankBy} onChange={(e) => setRankBy(e.target.value as RankMetric)}>
              {(Object.keys(RANK_LABEL) as RankMetric[]).map((k) => <option key={k} value={k}>{RANK_LABEL[k]}</option>)}
            </select>
          </label>
        </div>
        <div className="table-wrap" style={{ border: 0, borderRadius: 0, maxHeight: 520 }}>
          <table className="table">
            <thead>
              <tr><th>#</th>{job.tunables.map((t) => <th key={t.key} title={t.label}>{label(t)}</th>)}
                <th className="num">IS return</th><th className="num">IS PF</th><th className="num">IS DD</th><th className="num">IS trades</th>
                <th className="num">OOS return</th><th className="num">OOS PF</th><th className="num">OOS DD</th><th className="num">OOS trades</th>
                <th className="num">Score</th><th>Flags</th><th /></tr>
            </thead>
            <tbody>
              {rows.map((c, i) => (
                <tr key={c.id} className={c.isOriginal ? 'row-original' : ''}>
                  <td>{i + 1}{c.isOriginal && <span className="badge accent" style={{ marginLeft: 6 }}>current</span>}</td>
                  {job.tunables.map((t) => <td key={t.key} className="num"><strong>{c.values[t.key]}</strong></td>)}
                  {mCells(c.is)}{mCells(c.oos)}
                  <td className="num">{fmtNum(c.score)}</td>
                  <td>{c.flags.map((f) => <span key={f} className={`badge ${f === 'small_sample' ? '' : 'warn'}`} style={{ marginRight: 4 }}>{FLAG_LABEL[f]}</span>)}</td>
                  <td>{!c.isOriginal && <button className="btn btn-sm" disabled={busyRow !== null} onClick={() => save(c)}>{busyRow === c.id ? <span className="spinner" /> : <Icon name="copy" size={14} />}Save as new</button>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p className="small muted" style={{ padding: '10px 16px 14px' }}>
          Score = average of the ranks for out-of-sample return, out-of-sample profit factor, out-of-sample drawdown and the gap between in-sample and out-of-sample annual returns (lower is better). “Save as new” creates a separate strategy; the original is never changed.
        </p>
      </section>
    </div>
  );
}

export function OptimizeScreen({ id }: { id?: string }) {
  const strategies = useApp((s) => s.strategies);
  const jobs = useApp((s) => s.optJobs);
  const isJob = id?.startsWith('O');
  const eligible = strategies.filter((s) => s.currentVersionId && s.status !== 'ARCHIVED');
  const strategyId = !isJob ? id ?? '' : '';
  const strategy = eligible.find((s) => s.id === strategyId);

  return (
    <div>
      <div className="page-head">
        <div><h1>Optimize</h1><p>Test parameter ranges and check them on data the optimiser never saw.</p></div>
        {isJob && <a className="btn" href="#optimize"><Icon name="plus" />New optimisation</a>}
      </div>
      {isJob ? <Results id={id!} /> : (
        <div className="stack">
          <section className="card card-pad">
            <Field label="Strategy" htmlFor="opt-strategy" hint="The current saved version is optimised; drafts are ignored.">
              <select id="opt-strategy" className="select" value={strategyId} onChange={(e) => navigate(e.target.value ? `#optimize-${e.target.value}` : '#optimize')}>
                <option value="">Choose a strategy…</option>
                {eligible.map((s) => <option key={s.id} value={s.id}>{s.name} (v{s.currentVersionNo})</option>)}
              </select>
            </Field>
            {!eligible.length && <p className="small muted" style={{ marginTop: 8 }}>Save a strategy first.</p>}
          </section>
          {strategy && <Setup key={strategy.id} strategy={strategy} />}
        </div>
      )}
      {jobs.length > 0 && (
        <section className="card" style={{ marginTop: 16 }}>
          <div className="card-head"><h2>Optimisation history</h2><span className="small muted">Latest {config.limits.storedOptimizations} kept</span></div>
          <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
            <table className="table">
              <thead><tr><th>Job</th><th>Strategy</th><th>Method</th><th className="num">Combinations</th><th>Status</th><th>Started</th><th /></tr></thead>
              <tbody>{jobs.map((j) => (
                <tr key={j.id} className={`clickable${j.id === id ? ' row-original' : ''}`} onClick={() => navigate(`#optimize-${j.id}`)}>
                  <td className="mono">{j.id}</td><td><strong>{j.strategyName}</strong> <span className="muted">v{j.versionNo}</span></td>
                  <td>{j.config.mode === 'split' ? `IS/OOS ${j.config.splitPct}/${100 - j.config.splitPct}` : `Walk-forward ×${j.config.windows}`}</td>
                  <td className="num">{j.combinations}</td>
                  <td><span className={`badge ${j.status === 'COMPLETED' ? 'pos' : j.status === 'FAILED' ? 'neg' : j.status === 'RUNNING' ? 'accent' : ''}`}>{j.status === 'RUNNING' ? `running ${j.progress}%` : j.status.toLowerCase()}</span></td>
                  <td>{fmtDateTime(j.createdAt)}</td>
                  <td onClick={(e) => e.stopPropagation()}>{j.status !== 'RUNNING' && j.status !== 'QUEUED' && <button className="btn btn-ghost btn-icon btn-sm" aria-label="Delete" onClick={async () => { await optimize.remove(j.id); void useApp.getState().refreshJobs(); if (j.id === id) navigate('#optimize'); }}><Icon name="trash" size={14} /></button>}</td>
                </tr>
              ))}</tbody>
            </table>
          </div>
        </section>
      )}
    </div>
  );
}
