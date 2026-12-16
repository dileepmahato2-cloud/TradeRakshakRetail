// Strategy / run comparison (Phase 3): 2–4 completed backtest runs side by side.

import { useEffect, useMemo, useState } from 'react';
import { api } from '../../api/client';
import type { BacktestRun, Metrics } from '../../types/backtest';
import { useApp } from '../../store/app';
import { navigate } from '../../store/router';
import { fmtDate, fmtInr, fmtInt, fmtNum, fmtPct, fmtPctPlain } from '../format';
import { Empty } from '../components/common';

const COLORS = ['var(--accent)', 'var(--pos)', 'var(--or)', 'var(--warn)'];
const MAX = 4;

type Row = { label: string; get: (m: Metrics) => number | null; fmt: (v: number | null) => string; better: 'high' | 'low' | null };
const ROWS: Row[] = [
  { label: 'Total return', get: (m) => m.totalReturnPct, fmt: (v) => fmtPct(v), better: 'high' },
  { label: 'CAGR', get: (m) => m.cagrPct, fmt: (v) => (v === null ? 'n/a' : fmtPct(v)), better: 'high' },
  { label: 'Net P&L after costs', get: (m) => m.netPnl, fmt: (v) => fmtInr(v), better: 'high' },
  { label: 'Max drawdown', get: (m) => m.maxDrawdownPct, fmt: (v) => fmtPctPlain(v === null ? null : -v), better: 'low' },
  { label: 'Profit factor', get: (m) => m.profitFactor, fmt: (v) => (v === null ? 'n/a' : fmtNum(v)), better: 'high' },
  { label: 'Win rate', get: (m) => m.winRatePct, fmt: (v) => fmtPctPlain(v), better: 'high' },
  { label: 'Expectancy per trade', get: (m) => m.expectancy, fmt: (v) => fmtInr(v), better: 'high' },
  { label: 'Average risk/reward', get: (m) => m.riskReward, fmt: (v) => (v === null ? 'n/a' : fmtNum(v)), better: 'high' },
  { label: 'Trades', get: (m) => m.trades, fmt: (v) => fmtInt(v), better: null },
  { label: 'Average holding (days)', get: (m) => m.avgHoldingDays, fmt: (v) => fmtNum(v), better: null },
  { label: 'Exposure', get: (m) => m.exposurePct, fmt: (v) => fmtPctPlain(v), better: null },
  { label: 'Longest losing streak', get: (m) => m.longestLossStreak, fmt: (v) => fmtInt(v), better: 'low' },
  { label: 'Charges + slippage', get: (m) => m.totalCharges + m.totalSlippage, fmt: (v) => fmtInr(v), better: 'low' },
];

function ReturnChart({ runs }: { runs: BacktestRun[] }) {
  const W = 760; const H = 260; const padL = 52; const padR = 12; const top = 12; const h = 210;
  const data = useMemo(() => {
    const lo = Math.min(...runs.map((r) => r.equity[0]?.t ?? Infinity));
    const hi = Math.max(...runs.map((r) => r.equity[r.equity.length - 1]?.t ?? -Infinity));
    const series = runs.map((r) => {
      const step = Math.max(1, Math.floor(r.equity.length / 400));
      return r.equity.filter((_, i) => i % step === 0 || i === r.equity.length - 1).map((p) => ({ t: p.t, v: (p.equity / r.settings.capital - 1) * 100 }));
    });
    const all = series.flat().map((p) => p.v);
    const min = Math.min(0, ...all); const max = Math.max(0, ...all);
    return { lo, hi, series, min, max: max === min ? min + 1 : max };
  }, [runs]);
  const x = (t: number) => padL + ((t - data.lo) / Math.max(1, data.hi - data.lo)) * (W - padL - padR);
  const y = (v: number) => top + (1 - (v - data.min) / (data.max - data.min)) * h;
  const ticks = [data.min, (data.min + data.max) / 2, data.max];
  return (
    <svg className="chart" viewBox={`0 0 ${W} ${H}`} role="img" aria-label="Cumulative return of the compared runs">
      {ticks.map((t) => <g key={t}><line x1={padL} x2={W - padR} y1={y(t)} y2={y(t)} stroke="var(--line)" /><text x={padL - 6} y={y(t) + 4} textAnchor="end">{t.toFixed(1)}%</text></g>)}
      <line x1={padL} x2={W - padR} y1={y(0)} y2={y(0)} stroke="var(--ink-3)" strokeDasharray="4 4" />
      {data.series.map((s, i) => (
        <path key={i} d={s.map((p, k) => `${k ? 'L' : 'M'}${x(p.t).toFixed(1)} ${y(p.v).toFixed(1)}`).join('')} fill="none" stroke={COLORS[i]} strokeWidth={1.75} />
      ))}
      <text x={padL} y={H - 4}>{fmtDate(data.lo)}</text>
      <text x={W - padR} y={H - 4} textAnchor="end">{fmtDate(data.hi)}</text>
    </svg>
  );
}

export function CompareScreen({ id }: { id?: string }) {
  const runs = useApp((s) => s.runs).filter((r) => r.status === 'COMPLETED');
  const selected = (id ?? '').split('-').filter(Boolean).slice(0, MAX);
  const [full, setFull] = useState<BacktestRun[]>([]);
  useEffect(() => {
    let alive = true;
    Promise.all(selected.map((r) => api.backtests.get(r).catch(() => null))).then((xs) => alive && setFull(xs.filter((x): x is BacktestRun => !!x && !!x.metrics)));
    return () => { alive = false; };
  }, [id]); // eslint-disable-line react-hooks/exhaustive-deps

  const toggle = (rid: string) => {
    const next = selected.includes(rid) ? selected.filter((x) => x !== rid) : [...selected, rid].slice(-MAX);
    navigate(next.length ? `#compare-${next.join('-')}` : '#compare');
  };

  return (
    <div>
      <div className="page-head"><div><h1>Compare runs</h1><p>Pick 2 to {MAX} completed backtests to compare strategies or versions side by side.</p></div></div>
      {runs.length < 2 ? (
        <div className="card"><Empty title="Not enough runs" body="Run at least two backtests to compare them." action={<a className="btn btn-primary" href="#backtest">New backtest</a>} /></div>
      ) : (
        <div className="stack">
          <section className="card">
            <div className="card-head"><h2>Runs</h2><span className="small muted">{selected.length}/{MAX} selected</span></div>
            <div className="table-wrap" style={{ border: 0, borderRadius: 0, maxHeight: 280 }}>
              <table className="table">
                <thead><tr><th /><th>Strategy</th><th>Period</th><th className="num">Return</th><th className="num">Max DD</th><th>Run</th></tr></thead>
                <tbody>{runs.map((r) => {
                  const k = selected.indexOf(r.id);
                  return (
                    <tr key={r.id} className="clickable" onClick={() => toggle(r.id)}>
                      <td><input type="checkbox" checked={k >= 0} readOnly aria-label={`Compare ${r.strategyName} ${r.id}`} />{k >= 0 && <span className="swatch" style={{ background: COLORS[k] }} />}</td>
                      <td><strong>{r.strategyName}</strong> <span className="muted">v{r.versionNo}</span></td>
                      <td>{fmtDate(r.from)} – {fmtDate(r.to)}</td>
                      <td className="num">{fmtPct(r.metrics?.totalReturnPct)}</td>
                      <td className="num">{fmtPct(r.metrics ? -r.metrics.maxDrawdownPct : null)}</td>
                      <td className="mono">{r.id}</td>
                    </tr>
                  );
                })}</tbody>
              </table>
            </div>
          </section>
          {full.length >= 2 ? (
            <>
              <section className="card">
                <div className="card-head"><h2>Cumulative return</h2>
                  <div className="row small">{full.map((r, i) => <span key={r.id} className="row" style={{ gap: 4 }}><span className="swatch" style={{ background: COLORS[i] }} />{r.strategyName} v{r.versionNo}</span>)}</div></div>
                <div className="card-body"><ReturnChart runs={full} /></div>
              </section>
              {new Set(full.map((r) => `${r.from}|${r.to}`)).size > 1 && <p className="small" style={{ color: 'var(--warn)' }}>These runs cover different periods, so returns are not directly comparable.</p>}
              <section className="card">
                <div className="card-head"><h2>Metrics</h2><span className="small muted">Best value in each row is highlighted</span></div>
                <div className="table-wrap" style={{ border: 0, borderRadius: 0 }}>
                  <table className="table">
                    <thead><tr><th>Metric</th>{full.map((r, i) => <th key={r.id} className="num"><span className="swatch" style={{ background: COLORS[i] }} />{r.strategyName} v{r.versionNo}<div className="small muted" style={{ textTransform: 'none' }}>{r.id}</div></th>)}</tr></thead>
                    <tbody>
                      {ROWS.map((row) => {
                        const vals = full.map((r) => row.get(r.metrics!));
                        const nums = vals.filter((v): v is number => v !== null && Number.isFinite(v));
                        const best = row.better && nums.length ? (row.better === 'high' ? Math.max(...nums) : Math.min(...nums)) : null;
                        return <tr key={row.label}><td>{row.label}</td>{vals.map((v, i) => <td key={i} className={`num${best !== null && v === best ? ' best-cell' : ''}`}>{row.fmt(v)}</td>)}</tr>;
                      })}
                      <tr><td>Symbols tested</td>{full.map((r) => <td key={r.id} className="num">{r.symbolsTested.length}</td>)}</tr>
                      <tr><td>Initial capital · sizing</td>{full.map((r) => <td key={r.id} className="num small">{fmtInr(r.settings.capital)} · {r.settings.sizing.method.replace('_', ' ')} {r.settings.sizing.value}</td>)}</tr>
                    </tbody>
                  </table>
                </div>
              </section>
            </>
          ) : <p className="muted small">Select at least two runs above.</p>}
        </div>
      )}
    </div>
  );
}
