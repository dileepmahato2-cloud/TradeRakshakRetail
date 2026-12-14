import { Component, ElementRef, OnDestroy, OnInit, ViewChild, effect, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ApiService } from '../../core/services/api.service';
import { ThemeService } from '../../core/services/theme.service';
import { Chart, registerables } from 'chart.js';
Chart.register(...registerables);

type CurveFilter = 'ALL' | 'EQUITY' | 'FUTURES' | 'OPTIONS' | 'PAPER';
type Metric = 'OPEN' | 'REALISED' | 'TOTAL';
type Range = '1M' | '3M' | '6M' | '1Y' | 'ALL';
/** Every trade is in exactly one: paper money is Paper whatever was traded, real money goes by its segment. */
const CATEGORIES = ['EQUITY', 'FUTURES', 'OPTIONS', 'PAPER'] as const;
// v2: the earlier key remembered "Manual", which hid paper trades; this starts again from All.
const STORE_KEY = 'tr_equity_curve_v2';

/**
 * Trade Journal equity curve.
 *
 * Every number comes from the server's getEquityCurve, which reads one stored point per trading
 * day built with the same P&L formula as the trade list - so the line, the cards and the table
 * below cannot disagree. Choices are remembered in this browser.
 */
@Component({
  selector: 'app-equity-curve',
  standalone: true,
  imports: [CommonModule],
  styles: [`
    :host{display:block}
    .ec{background:var(--surface-sunken);border:1px solid var(--border);border-radius:10px;padding:14px 16px;margin-bottom:12px}
    .ec-head{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:8px 12px;margin-bottom:10px}
    .ec-title{font-size:14px;font-weight:800;color:var(--text)}
    .ec-sub{font-size:11px;color:var(--text-muted)}
    .ctrls{display:flex;flex-wrap:wrap;gap:8px 14px;align-items:center;margin-bottom:12px}
    .grp{display:flex;flex-wrap:wrap;gap:4px;align-items:center}
    .grp-l{font-size:9.5px;font-weight:800;color:var(--text-muted);text-transform:uppercase;letter-spacing:.5px;margin-right:2px}
    .pill{border:1px solid var(--border-strong);background:var(--surface);color:var(--text-2);border-radius:999px;padding:4px 11px;font-size:11px;font-weight:700;cursor:pointer;white-space:nowrap}
    .pill.on{background:var(--primary-soft);border-color:var(--primary-soft-border);color:var(--primary-text)}
    .pill:focus-visible,.icon:focus-visible{outline:2px solid var(--primary-soft-border);outline-offset:1px}
    .icon{border:1px solid var(--border-strong);background:var(--surface);color:var(--text-2);border-radius:999px;width:30px;height:28px;display:inline-flex;align-items:center;justify-content:center;cursor:pointer}
    .icon.on{background:var(--primary-soft);border-color:var(--primary-soft-border);color:var(--primary-text)}
    .cards{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:8px;margin-bottom:8px}
    .card{background:var(--surface);border:1px solid var(--border);border-radius:8px;padding:9px 12px;min-width:0}
    .card-l{font-size:9.5px;color:var(--text-muted);text-transform:uppercase;letter-spacing:.5px;font-weight:800}
    .card-v{font-size:18px;font-weight:800;line-height:1.25;color:var(--text);font-variant-numeric:tabular-nums;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .up{color:var(--tx-5ff5cd, #15803d)} .down{color:var(--tx-ff6b6b, #dc2626)}
    .strip{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:12px}
    .seg{display:flex;align-items:center;gap:7px;border:1px solid var(--border);border-radius:7px;padding:5px 10px;font-size:11.5px;background:var(--surface);font-variant-numeric:tabular-nums}
    .seg.dim{opacity:.45}
    .sw{width:10px;height:10px;border-radius:3px;display:inline-block}
    .summary{display:flex;flex-wrap:wrap;gap:4px 18px;align-items:baseline;font-size:11.5px;color:var(--text-muted);margin-bottom:6px}
    .summary b{color:var(--text);font-variant-numeric:tabular-nums}
    .box{position:relative;height:300px}
    .empty{display:flex;align-items:center;justify-content:center;height:100%;color:var(--text-muted);font-size:12px;text-align:center;padding:0 14px}
    .foot{font-size:10.5px;color:var(--text-faint);margin-top:8px;line-height:1.55}
    .warn{color:var(--tx-fbbf24, #b45309)}
    @media (max-width:760px){ .cards{grid-template-columns:repeat(2,minmax(0,1fr))} .box{height:240px} .card-v{font-size:16px} }
  `],
  template: `
<div class="ec">
  <div class="ec-head">
    <div>
      <div class="ec-title">Equity Curve</div>
      <div class="ec-sub">{{ filterLabel() }} &middot; {{ metricLabel() }} &middot; one point per trading day</div>
    </div>
    <div class="grp">
      <button class="icon" type="button" [class.on]="masked" (click)="toggleMask()"
              [attr.aria-pressed]="masked" [title]="masked ? 'Show amounts' : 'Hide amounts'"
              [attr.aria-label]="masked ? 'Show amounts' : 'Hide amounts'">
        @if (masked) {
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 3l18 18"/><path d="M10.6 10.6a2 2 0 0 0 2.8 2.8"/><path d="M9.9 5.1A10 10 0 0 1 12 5c5 0 9 4.5 10 7a12 12 0 0 1-3 4.2M6.6 6.6A12 12 0 0 0 2 12c1 2.5 5 7 10 7a10 10 0 0 0 4.2-.9"/></svg>
        } @else {
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M2 12c1-2.5 5-7 10-7s9 4.5 10 7c-1 2.5-5 7-10 7S3 14.5 2 12z"/><circle cx="12" cy="12" r="3"/></svg>
        }
      </button>
      <button class="pill" type="button" [class.on]="split" (click)="toggleSplit()" [attr.aria-pressed]="split"
              title="A separate line for Equity, Futures, Options and Paper">Split view</button>
    </div>
  </div>

  <div class="ctrls">
    <div class="grp" role="group" aria-label="Trades">
      <span class="grp-l">Trades</span>
      @for (f of filters; track f.v) {
        <button class="pill" type="button" [class.on]="filter === f.v" (click)="setFilter(f.v)" [attr.aria-pressed]="filter === f.v" [title]="f.t">{{ f.l }}</button>
      }
    </div>
    <div class="grp" role="group" aria-label="Show">
      <span class="grp-l">Show</span>
      @for (m of metrics; track m.v) {
        <button class="pill" type="button" [class.on]="metric === m.v" (click)="setMetric(m.v)" [attr.aria-pressed]="metric === m.v">{{ m.l }}</button>
      }
    </div>
    <div class="grp" role="group" aria-label="Range">
      <span class="grp-l">Range</span>
      @for (r of ranges; track r) {
        <button class="pill" type="button" [class.on]="range === r" (click)="setRange(r)" [attr.aria-pressed]="range === r">{{ r === 'ALL' ? 'All' : r }}</button>
      }
    </div>
  </div>

  <div class="cards">
    <div class="card"><div class="card-l">Total P/L</div>
      <div class="card-v" [class.up]="!masked && pos(stats.totalPl)" [class.down]="!masked && neg(stats.totalPl)">{{ money(stats.totalPl) }}</div></div>
    <div class="card"><div class="card-l">Since previous day</div>
      <div class="card-v" [class.up]="!masked && pos(stats.sincePreviousDay)" [class.down]="!masked && neg(stats.sincePreviousDay)">
        @if (!masked && pos(stats.sincePreviousDay)) { <span aria-label="up">&#9650;</span> }
        @if (!masked && neg(stats.sincePreviousDay)) { <span aria-label="down">&#9660;</span> }
        {{ money(stats.sincePreviousDay, true) }}</div></div>
    <div class="card"><div class="card-l">Realised</div>
      <div class="card-v" [class.up]="!masked && pos(stats.realised)" [class.down]="!masked && neg(stats.realised)">{{ money(stats.realised) }}</div></div>
    <div class="card"><div class="card-l">Open trades</div>
      <div class="card-v">{{ stats.openTrades ?? 0 }}</div></div>
  </div>

  <div class="strip" aria-label="Breakdown by trade type">
    @for (s of segList; track s) {
      <div class="seg" [class.dim]="!breakdown[s]?.selected" [title]="breakdown[s]?.selected ? '' : 'Not selected'">
        <span class="sw" [style.background]="segColor(s)"></span>
        <span style="color:var(--text-muted);">{{ segName(s) }}</span>
        <b style="color:var(--text);">{{ money(breakdown[s]?.value) }}</b>
      </div>
    }
  </div>

  <div class="summary">
    <span>Latest <b>{{ money(data?.latest) }}</b></span>
    <span>High <b>{{ money(data?.high) }}</b></span>
    <span>Low <b>{{ money(data?.low) }}</b></span>
    @if (data?.rangeLabel) { <span>{{ data.rangeLabel }}</span> }
    @if (loading()) { <span>Updating&hellip;</span> }
  </div>

  <div class="box">
    <!-- Hidden on a wrapper: Chart.js restores the canvas's own display style when it redraws. -->
    <div style="position:relative;height:100%;" [style.display]="hasPoints() ? 'block' : 'none'">
      <canvas #canvas role="img" [attr.aria-label]="'Equity curve, ' + metricLabel() + ', ' + (data?.rangeLabel || '')"></canvas>
    </div>
    @if (!hasPoints()) {
      <div class="empty">{{ loading() ? 'Loading the curve...' : (error || 'No trades for these filters yet. Record a trade and the curve starts on its entry date.') }}</div>
    }
  </div>

  @if (data?.unpricedLatest > 0) {
    <div class="foot warn">{{ data.unpricedLatest }} open position(s) had no price on the latest day, so that day shows as a gap rather than a guessed value.</div>
  }
  @if (data?.footnote) { <div class="foot">{{ data.footnote }}</div> }
</div>
  `
})
export class EquityCurveComponent implements OnInit, OnDestroy {
  @ViewChild('canvas') canvas?: ElementRef<HTMLCanvasElement>;

  readonly segList = CATEGORIES;
  readonly filters: { v: CurveFilter; l: string; t: string }[] = [
    { v: 'ALL', l: 'All', t: 'Every trade: equity, futures, options and paper' },
    { v: 'EQUITY', l: 'Equity', t: 'Real-money equity trades' },
    { v: 'FUTURES', l: 'Futures', t: 'Real-money futures trades' },
    { v: 'OPTIONS', l: 'Options', t: 'Real-money options trades' },
    { v: 'PAPER', l: 'Paper', t: 'Simulated trades, in any segment' }];
  readonly metrics: { v: Metric; l: string }[] = [{ v: 'OPEN', l: 'Open P/L' }, { v: 'REALISED', l: 'Realised' }, { v: 'TOTAL', l: 'Total P/L' }];
  readonly ranges: Range[] = ['1M', '3M', '6M', '1Y', 'ALL'];

  filter: CurveFilter = 'ALL';
  metric: Metric = 'TOTAL';
  range: Range = 'ALL';
  masked = false;
  split = false;

  data: any = null;
  stats: any = {};
  breakdown: any = {};
  error = '';
  loading = signal(false);
  private chart?: Chart;
  private seq = 0;

  constructor(private api: ApiService, private theme: ThemeService) {
    this.restore();
    let first = true;
    effect(() => {
      this.theme.applied();
      if (first) { first = false; return; }
      queueMicrotask(() => this.draw());
    });
  }

  ngOnInit(): void { this.reload(); }
  ngOnDestroy(): void { this.chart?.destroy(); }

  // ── Controls ─────────────────────────────────────────────────────────────
  setFilter(f: CurveFilter): void { this.filter = f; this.changed(); }
  setMetric(m: Metric): void { this.metric = m; this.changed(); }
  setRange(r: Range): void { this.range = r; this.changed(); }
  toggleMask(): void { this.masked = !this.masked; this.save(); this.draw(); }
  toggleSplit(): void { this.split = !this.split; this.save(); this.draw(); }

  private changed(): void { this.save(); this.reload(); }

  private save(): void {
    try {
      localStorage.setItem(STORE_KEY, JSON.stringify({ filter: this.filter, metric: this.metric,
        range: this.range, masked: this.masked, split: this.split }));
    } catch { /* storage full or blocked: choices just are not remembered */ }
  }

  private restore(): void {
    try {
      const s = JSON.parse(localStorage.getItem(STORE_KEY) || 'null');
      if (!s) return;
      if (this.filters.some(f => f.v === s.filter)) this.filter = s.filter;
      if (['OPEN', 'REALISED', 'TOTAL'].includes(s.metric)) this.metric = s.metric;
      if (['1M', '3M', '6M', '1Y', 'ALL'].includes(s.range)) this.range = s.range;
      this.masked = !!s.masked;
      this.split = !!s.split;
    } catch { /* a corrupt entry falls back to the defaults */ }
  }

  /** Fetch the curve. Public: the journal calls it after any add, edit, close or delete. */
  reload(): void {
    const my = ++this.seq;
    this.loading.set(true);
    this.error = '';
    this.api.get<any>('/journal/v2/equity-curve', {
      types: this.filter === 'ALL' || this.filter === 'PAPER' ? this.filter : 'MANUAL',
      segments: this.filter === 'ALL' || this.filter === 'PAPER' ? 'ALL' : this.filter,
      metric: this.metric, range: this.range
    }).subscribe({
      next: r => {
        if (my !== this.seq) return;                     // a newer request is on its way
        this.data = r?.data || null;
        this.stats = this.data?.stats || {};
        this.breakdown = this.data?.segmentBreakdown || {};
        this.loading.set(false);
        setTimeout(() => this.draw());
      },
      error: e => {
        if (my !== this.seq) return;
        this.loading.set(false);
        this.data = null; this.stats = {}; this.breakdown = {};
        this.error = e?.error?.message || 'The equity curve could not be loaded.';
        this.chart?.destroy(); this.chart = undefined;
      }
    });
  }

  // ── Labels and formatting ────────────────────────────────────────────────
  filterLabel(): string { return this.filter === 'ALL' ? 'All trades' : this.segName(this.filter) + ' trades'; }
  metricLabel(): string { return this.metrics.find(m => m.v === this.metric)?.l || ''; }
  segName(s: string): string { return s === 'EQUITY' ? 'Equity' : s === 'FUTURES' ? 'Futures' : s === 'OPTIONS' ? 'Options' : 'Paper'; }
  hasPoints(): boolean { return (this.data?.points || []).some((p: any) => p.value != null || this.split); }
  pos(v: any): boolean { return v != null && Number(v) > 0; }
  neg(v: any): boolean { return v != null && Number(v) < 0; }

  /** Categorical slots 1-4 in fixed order: the colour follows the trade type, never its rank. */
  segColor(s: string): string {
    const light = this.theme.applied() === 'light';
    const map: Record<string, string> = light
      ? { EQUITY: '#257de0', FUTURES: '#f47230', OPTIONS: '#00b894', PAPER: '#f2a600' }
      : { EQUITY: '#338ced', FUTURES: '#e76624', OPTIONS: '#00a888', PAPER: '#d28e05' };
    return map[s] || '#888';
  }

  money(v: any, signed = false): string {
    if (v == null || isNaN(Number(v))) return '—';
    if (this.masked) return '₹ ••••';
    const n = Number(v);
    const s = '₹' + Math.abs(n).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    return n < 0 ? '-' + s : (signed && n > 0 ? '+' + s : s);
  }

  /** ₹K / ₹L / ₹Cr for the axis. */
  private compact(v: number): string {
    if (this.masked) return '₹ ••';
    const a = Math.abs(v), sign = v < 0 ? '-' : '';
    if (a >= 1e7) return `${sign}₹${+(a / 1e7).toFixed(2)}Cr`;
    if (a >= 1e5) return `${sign}₹${+(a / 1e5).toFixed(2)}L`;
    if (a >= 1e3) return `${sign}₹${+(a / 1e3).toFixed(1)}K`;
    return `${sign}₹${Math.round(a)}`;
  }

  private dayLabel(iso: string): string {
    const M = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
    return `${iso.slice(8, 10)} ${M[Number(iso.slice(5, 7)) - 1]} ${iso.slice(2, 4)}`;
  }

  // ── Chart ────────────────────────────────────────────────────────────────
  private draw(): void {
    const el = this.canvas?.nativeElement;
    const pts: any[] = this.data?.points || [];
    this.chart?.destroy(); this.chart = undefined;
    if (!el || !pts.length || !this.hasPoints()) return;

    const light = this.theme.applied() === 'light';
    const ink = light ? '#56657a' : '#94a3b8';
    const grid = light ? '#e9edf3' : '#1e2a3b';
    const zero = light ? '#94a3b8' : '#64748b';
    const latest = Number(this.data?.latest ?? 0);
    const up = light ? '#15803d' : '#34d399';
    const down = light ? '#dc2626' : '#f87171';
    const line = latest < 0 ? down : up;
    const labels = pts.map(p => this.dayLabel(p.date));
    const segs = CATEGORIES.filter(s => pts.some(p => p.segments && s in p.segments));

    const datasets: any[] = [];
    if (this.split && segs.length) {
      for (const s of segs) {
        datasets.push({
          label: this.segName(s), data: pts.map(p => p.segments?.[s] ?? (p.segments && s in p.segments ? null : 0)),
          borderColor: this.segColor(s), backgroundColor: this.segColor(s), borderWidth: 2, pointRadius: 0,
          pointHoverRadius: 4, tension: 0, spanGaps: false, fill: false
        });
      }
    } else {
      datasets.push({
        label: this.metricLabel(), data: pts.map(p => p.value), borderColor: line, borderWidth: 2,
        pointRadius: 0, pointHoverRadius: 4, pointHoverBackgroundColor: line, tension: 0, spanGaps: false,
        fill: 'origin',
        backgroundColor: (ctx: any) => {
          const area = ctx.chart.chartArea;
          if (!area) return 'transparent';
          const g = ctx.chart.ctx.createLinearGradient(0, area.top, 0, area.bottom);
          const rgb = latest < 0 ? (light ? '220,38,38' : '248,113,113') : (light ? '21,128,61' : '52,211,153');
          g.addColorStop(0, `rgba(${rgb},${light ? 0.22 : 0.30})`);
          g.addColorStop(1, `rgba(${rgb},0)`);
          return g;
        }
      });
    }
    // The zero line: dashed, recessive, never in the tooltip or legend.
    datasets.push({ label: '__zero', data: pts.map(() => 0), borderColor: zero, borderWidth: 1, borderDash: [5, 4],
      pointRadius: 0, pointHoverRadius: 0, fill: false, tension: 0 });

    const self = this;
    this.chart = new Chart(el, {
      type: 'line',
      data: { labels, datasets },
      options: {
        responsive: true, maintainAspectRatio: false, animation: false,
        interaction: { mode: 'index', intersect: false },
        plugins: {
          legend: {
            display: this.split && segs.length > 1, position: 'bottom',
            labels: { color: ink, boxWidth: 12, font: { size: 11 }, filter: (i: any) => i.text !== '__zero' }
          },
          tooltip: {
            filter: (i: any) => i.dataset.label !== '__zero',
            callbacks: {
              title: (items: any[]) => self.dayLabel(pts[items[0].dataIndex].date),
              label: (c: any) => {
                const p = pts[c.dataIndex];
                if (self.split) return ` ${c.dataset.label}: ${self.money(c.parsed.y)}`;
                return ` ${self.metricLabel()}: ${self.money(p.value)}`;
              },
              afterBody: (items: any[]) => {
                const p = pts[items[0].dataIndex];
                const out: string[] = [];
                if (self.split) {
                  out.push(`Total: ${self.money(p.value)}`);
                } else if (p.segments && Object.keys(p.segments).length > 1) {
                  for (const s of CATEGORIES) if (s in p.segments) out.push(`${self.segName(s)}: ${self.money(p.segments[s])}`);
                }
                out.push(`Day change: ${p.change == null ? '—' : self.money(p.change, true)}`);
                if (p.value == null) out.push('No price for an open position this day');
                return out;
              }
            }
          }
        },
        scales: {
          x: { ticks: { color: ink, font: { size: 10 }, maxRotation: 0, autoSkip: true, maxTicksLimit: 7 }, grid: { display: false } },
          y: { ticks: { color: ink, font: { size: 10 }, maxTicksLimit: 6, callback: (v: any) => self.compact(Number(v)) },
               grid: { color: grid }, border: { display: false } }
        }
      }
    });
  }
}
