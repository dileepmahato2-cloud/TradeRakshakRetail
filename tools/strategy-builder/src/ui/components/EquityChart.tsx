import { useMemo, useState } from 'react';
import type { EquityPoint } from '../../types/backtest';
import { fmtDate, fmtInr } from '../format';

/** Equity curve with drawdown band underneath. Pure SVG, scales to its container width. */
export function EquityChart({ points, initial }: { points: EquityPoint[]; initial: number }) {
  const [hover, setHover] = useState<number | null>(null);
  const W = 760; const H = 300; const padL = 64; const padR = 16; const top = 16; const eqH = 180; const gap = 24; const ddH = 60;
  const data = useMemo(() => {
    if (!points.length) return null;
    const step = Math.max(1, Math.floor(points.length / 600));
    const pts = points.filter((_, i) => i % step === 0 || i === points.length - 1);
    const minE = Math.min(initial, ...pts.map((p) => p.equity));
    const maxE = Math.max(initial, ...pts.map((p) => p.equity));
    const span = maxE - minE || 1;
    const maxDd = Math.max(1, ...pts.map((p) => p.drawdownPct));
    const x = (i: number) => padL + (i / Math.max(1, pts.length - 1)) * (W - padL - padR);
    const y = (e: number) => top + (1 - (e - minE) / span) * eqH;
    const yd = (d: number) => top + eqH + gap + (d / maxDd) * ddH;
    const line = pts.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)} ${y(p.equity).toFixed(1)}`).join('');
    const dd = `M${x(0)} ${yd(0)}${pts.map((p, i) => `L${x(i).toFixed(1)} ${yd(p.drawdownPct).toFixed(1)}`).join('')}L${x(pts.length - 1)} ${yd(0)}Z`;
    const ticks = [minE, minE + span / 2, maxE];
    return { pts, x, y, yd, line, dd, ticks, maxDd };
  }, [points, initial]);

  if (!data) return <p className="muted small">No equity data.</p>;
  const { pts, x, y, yd, line, dd, ticks, maxDd } = data;
  const last = pts[pts.length - 1];
  const up = last.equity >= initial;
  const h = hover !== null ? pts[hover] : null;

  return (
    <div>
      <svg className="chart" viewBox={`0 0 ${W} ${H}`} role="img"
        aria-label={`Equity from ${fmtInr(initial)} to ${fmtInr(last.equity)}; maximum drawdown ${maxDd.toFixed(1)}%`}
        onMouseLeave={() => setHover(null)}
        onMouseMove={(e) => {
          const r = (e.currentTarget as SVGSVGElement).getBoundingClientRect();
          const px = ((e.clientX - r.left) / r.width) * W;
          const i = Math.round(((px - padL) / (W - padL - padR)) * (pts.length - 1));
          setHover(Math.max(0, Math.min(pts.length - 1, i)));
        }}>
        {ticks.map((t) => (
          <g key={t}>
            <line x1={padL} x2={W - padR} y1={y(t)} y2={y(t)} stroke="var(--line)" />
            <text x={padL - 8} y={y(t) + 4} textAnchor="end">{fmtInr(t)}</text>
          </g>
        ))}
        <line x1={padL} x2={W - padR} y1={y(initial)} y2={y(initial)} stroke="var(--ink-3)" strokeDasharray="4 4" />
        <path d={line} fill="none" stroke={up ? 'var(--pos)' : 'var(--neg)'} strokeWidth={1.75} />
        <text x={padL} y={top + eqH + gap - 6}>Drawdown</text>
        <path d={dd} fill="var(--neg)" fillOpacity={0.18} stroke="var(--neg)" strokeWidth={1} />
        <text x={padL - 8} y={yd(maxDd) + 4} textAnchor="end">-{maxDd.toFixed(1)}%</text>
        <text x={padL} y={H - 2}>{fmtDate(pts[0].t)}</text>
        <text x={W - padR} y={H - 2} textAnchor="end">{fmtDate(last.t)}</text>
        {hover !== null && h && (
          <g>
            <line x1={x(hover)} x2={x(hover)} y1={top} y2={top + eqH + gap + ddH} stroke="var(--ink-3)" strokeWidth={1} />
            <circle cx={x(hover)} cy={y(h.equity)} r={3.5} fill="var(--accent)" />
          </g>
        )}
      </svg>
      <div className="small muted" style={{ minHeight: 18 }} aria-live="off">
        {h ? `${fmtDate(h.t)} · equity ${fmtInr(h.equity)} · drawdown ${h.drawdownPct.toFixed(2)}% · ${h.openPositions} open` : 'Hover the chart for daily values.'}
      </div>
    </div>
  );
}
