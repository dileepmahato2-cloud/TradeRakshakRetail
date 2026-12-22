import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { MarketRefreshService } from '../../core/services/market-refresh.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

interface Slice { name: string; invested: number; current: number; weight_pct: number; pnl: number; }
interface Item extends Slice {
  symbol: string; sector: string | null; segment: string | null;
  qty: number; avg_price: number; last: number; pnl_pct: number;
}
type By = 'sector' | 'size' | 'segment' | 'exchange';

/** Enough distinct hues for a donut, from the palette the rest of the application draws with. */
const HUES = ['var(--chart-1, #3b82f6)', 'var(--chart-2, #f59e0b)', 'var(--chart-3, #14b8a6)',
  'var(--chart-4, #a855f7)', 'var(--chart-5, #ec4899)', 'var(--chart-6, #0ea5e9)',
  'var(--chart-7, #84cc16)', 'var(--chart-8, #f97316)', 'var(--chart-9, #6366f1)', 'var(--chart-10, #64748b)'];

/**
 * Portfolio Allocation: where a reader's money actually sits.
 *
 * <p>Weights are worked out from CURRENT value, which is what the reader is exposed to now, and
 * always add to 100% because they come from one total. The donut is drawn from the same figures the
 * table lists, so nothing on this screen can disagree with anything else on it.
 *
 * <p>No holdings means an empty state that says where holdings come from. There is no sample
 * portfolio and no placeholder figure anywhere on this screen.
 */
@Component({
  selector: 'app-portfolio-allocation',
  standalone: true,
  imports: [CommonModule, RouterLink],
  styles: [`
    .kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
    @media (max-width:760px){ .kpis{grid-template-columns:repeat(2,minmax(0,1fr))} }
    .kpi{padding:12px 14px}
    .kpi b{display:block;font-size:18px;margin-top:2px;font-variant-numeric:tabular-nums}
    .split{display:grid;grid-template-columns:minmax(260px,320px) minmax(0,1fr);gap:16px;align-items:start}
    @media (max-width:860px){ .split{grid-template-columns:minmax(0,1fr)} }
    .legend{list-style:none;margin:10px 0 0;padding:0;display:flex;flex-direction:column;gap:5px}
    .legend li{display:flex;align-items:center;gap:7px;font-size:12.5px}
    .dot{width:10px;height:10px;border-radius:3px;flex:none}
    .legend .w{margin-left:auto;font-variant-numeric:tabular-nums;color:var(--text-muted)}
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse;min-width:820px}
    th,td{white-space:nowrap;font-size:12.5px;padding:6px 10px;border-bottom:1px solid var(--border);text-align:right}
    th:first-child,td:first-child{text-align:left}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken)}
    th.s{cursor:pointer;user-select:none}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)}
    .muted{color:var(--text-muted)}
    .seg button{font-size:12px;padding:4px 10px;border:1px solid var(--border);border-radius:999px;background:var(--surface);color:var(--text)}
    .seg button[aria-pressed=true]{border-color:var(--gold);font-weight:700}
    .tiles{display:flex;flex-wrap:wrap;gap:6px;margin-top:4px}
    .tile{border-radius:6px;padding:6px 8px;font-size:11.5px;color:#fff;min-width:64px}
    .bar{height:8px;border-radius:999px;background:var(--surface-sunken);overflow:hidden;margin-top:3px}
    .bar span{display:block;height:100%}
    .warnbox{border:1px solid var(--warning-border);background:var(--warning-soft);color:var(--warning-text);
      border-radius:10px;padding:8px 12px;font-size:12.5px}
    .sym{font-weight:700}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div class="flex flex-wrap justify-between gap-2 items-end">
    <div>
      <h1 class="text-xl font-bold">Portfolio allocation</h1>
      <p class="text-sm text-slate-400 mt-1 max-w-3xl">
        How this portfolio is spread, by current value. For education only. Not a buy or sell call.
      </p>
    </div>
    <div class="flex gap-2">
      <a class="btn-ghost" routerLink="/portfolio/returns">Stock-wise return</a>
      <button type="button" class="btn-ghost" (click)="load()" [disabled]="busy()" aria-label="Refresh">↻ Refresh</button>
    </div>
  </div>

  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (busy()) { <p class="text-sm muted" role="status">Reading the holdings…</p> }

  @if (!busy() && !items().length) {
    <div class="tcard p-6 text-center">
      <p class="text-sm">{{ emptyReason() || 'No holdings are recorded for this login yet.' }}</p>
    </div>
  }

  @if (items().length) {
    <div class="kpis">
      <div class="tcard kpi"><span class="text-xs muted">Invested</span><b>{{ money(totals().invested) }}</b></div>
      <div class="tcard kpi"><span class="text-xs muted">Current value</span><b>{{ money(totals().current) }}</b></div>
      <div class="tcard kpi"><span class="text-xs muted">Unrealised</span>
        <b [ngClass]="cls(totals().pnl)">{{ arrow(totals().pnl) }} {{ money(abs(totals().pnl)) }}</b></div>
      <div class="tcard kpi"><span class="text-xs muted">Holdings</span><b>{{ totals().count }}</b></div>
    </div>

    @if (concentration().length) {
      <div class="warnbox" role="note">
        @for (c of concentration(); track c.name) { <div>⚠ {{ c.text }}</div> }
      </div>
    }

    <div class="split">
      <div class="tcard p-4">
        <div class="seg flex gap-1 flex-wrap" role="group" aria-label="Group the allocation by">
          @for (g of groups; track g.key) {
            <button type="button" [attr.aria-pressed]="by() === g.key" (click)="by.set(g.key)">{{ g.label }}</button>
          }
        </div>

        <svg viewBox="0 0 120 120" width="100%" height="190" style="margin-top:10px"
             [attr.aria-label]="'Allocation by ' + label() + ', largest first: ' + spoken()" role="img">
          @for (a of arcs(); track a.name) {
            <circle cx="60" cy="60" r="44" fill="none" [attr.stroke]="a.colour" stroke-width="22"
                    [attr.stroke-dasharray]="a.dash" [attr.stroke-dashoffset]="a.offset" transform="rotate(-90 60 60)"/>
          }
          <text x="60" y="58" text-anchor="middle" font-size="9" fill="currentColor" opacity=".7">{{ label() }}</text>
          <text x="60" y="70" text-anchor="middle" font-size="11" font-weight="700" fill="currentColor">{{ slices().length }}</text>
        </svg>

        <ul class="legend">
          @for (a of arcs(); track a.name) {
            <li><span class="dot" [style.background]="a.colour"></span>{{ a.name }}<span class="w">{{ a.weight.toFixed(1) }}%</span></li>
          }
        </ul>

        <div class="tiles" [attr.aria-hidden]="true">
          @for (a of arcs(); track a.name) {
            <div class="tile" [style.background]="a.colour" [style.flex]="a.weight + ' 1 auto'" [title]="a.name + ' ' + a.weight.toFixed(1) + '%'">
              {{ a.name }}
            </div>
          }
        </div>
      </div>

      <div class="tcard wrap">
        <table>
          <caption class="sr-only">Every holding by current value</caption>
          <thead>
            <tr>
              <th class="s" (click)="sortBy('symbol')" scope="col" [attr.aria-sort]="ariaSort('symbol')">Stock {{ caret('symbol') }}</th>
              <th scope="col">Quantity</th>
              <th scope="col">Average price</th>
              <th scope="col">Last</th>
              <th class="s" (click)="sortBy('invested')" scope="col" [attr.aria-sort]="ariaSort('invested')">Invested {{ caret('invested') }}</th>
              <th class="s" (click)="sortBy('current')" scope="col" [attr.aria-sort]="ariaSort('current')">Current {{ caret('current') }}</th>
              <th class="s" (click)="sortBy('weight_pct')" scope="col" [attr.aria-sort]="ariaSort('weight_pct')">Weight {{ caret('weight_pct') }}</th>
              <th class="s" (click)="sortBy('pnl')" scope="col" [attr.aria-sort]="ariaSort('pnl')">Unrealised {{ caret('pnl') }}</th>
              <th scope="col">Chart</th>
            </tr>
          </thead>
          <tbody>
            @for (r of sorted(); track r.symbol) {
              <tr>
                <td><span class="sym">{{ r.symbol }}</span> <span class="muted">{{ r.name }}</span></td>
                <td>{{ r.qty }}</td>
                <td>{{ money(r.avg_price) }}</td>
                <td>{{ money(r.last) }}</td>
                <td>{{ money(r.invested) }}</td>
                <td>{{ money(r.current) }}</td>
                <td>
                  {{ r.weight_pct.toFixed(1) }}%
                  <span class="bar"><span [style.width.%]="r.weight_pct" [style.background]="'var(--primary)'"></span></span>
                </td>
                <td [ngClass]="cls(r.pnl)">{{ arrow(r.pnl) }} {{ money(abs(r.pnl)) }} <span class="muted">({{ r.pnl_pct.toFixed(2) }}%)</span></td>
                <td><a class="btn-ghost" [routerLink]="['/chart']" [queryParams]="{ symbol: r.symbol }" [attr.aria-label]="'Open the chart for ' + r.symbol">Open</a></td>
              </tr>
            }
          </tbody>
          <tfoot>
            <tr>
              <th scope="row">Total</th><td></td><td></td><td></td>
              <td>{{ money(totals().invested) }}</td>
              <td>{{ money(totals().current) }}</td>
              <td>{{ weightTotal().toFixed(1) }}%</td>
              <td [ngClass]="cls(totals().pnl)">{{ arrow(totals().pnl) }} {{ money(abs(totals().pnl)) }}</td>
              <td></td>
            </tr>
          </tfoot>
        </table>
      </div>
    </div>

    <p class="text-xs muted">
      Weights are each holding's share of the current value of the whole portfolio, so they add to 100%
      apart from rounding. Figures come from the holdings already recorded on the Portfolio and Paper
      Trading screens; nothing on this screen is estimated.
    </p>
  }
</div>
  `,
})
export class PortfolioAllocationComponent implements OnInit {
  private api = inject(ApiService);

  readonly groups: { key: By; label: string }[] = [
    { key: 'sector', label: 'Sector' },
    { key: 'size', label: 'Size' },
    { key: 'segment', label: 'Segment' },
    { key: 'exchange', label: 'Exchange' },
  ];

  items = signal<Item[]>([]);
  bySector = signal<Slice[]>([]);
  bySize = signal<Slice[]>([]);
  bySegment = signal<Slice[]>([]);
  byExchange = signal<Slice[]>([]);
  concentration = signal<{ name: string; text: string }[]>([]);
  totals = signal({ invested: 0, current: 0, pnl: 0, pnl_pct: 0, count: 0 });
  emptyReason = signal<string | null>(null);
  busy = signal(false);
  error = signal<string | null>(null);
  by = signal<By>('sector');
  sortKey = signal('current');
  sortAsc = signal(false);


  /** During the session: refreshed with the market clock (09:15, every minute, once at 15:30), so live prices show without a reload. */
  private readonly liveTick = inject(MarketRefreshService).ticks.pipe(takeUntilDestroyed()).subscribe(() => this.load(true));
  ngOnInit(): void { this.load(); }

  /** silent: the market clock's reload, which keeps the table on screen without the working line. */
  load(silent = false): void {
    if (!silent) this.busy.set(true);
    this.error.set(null);
    this.api.get<any>('/portfolio/allocation').subscribe({
      next: r => {
        const d = r.data || {};
        this.items.set(d.items || []);
        this.bySector.set(d.by_sector || []);
        this.bySize.set(d.by_size || []);
        this.bySegment.set(d.by_segment || []);
        this.byExchange.set(d.by_exchange || []);
        this.concentration.set(d.concentration || []);
        this.totals.set(d.totals || { invested: 0, current: 0, pnl: 0, pnl_pct: 0, count: 0 });
        this.emptyReason.set(d.empty_reason || null);
        this.busy.set(false);
      },
      error: e => {
        this.busy.set(false);
        this.items.set([]);
        this.error.set(e?.error?.message || 'The allocation could not be read. Check the connection and try again.');
      },
    });
  }

  slices = computed<Slice[]>(() => ({
    sector: this.bySector(), size: this.bySize(), segment: this.bySegment(), exchange: this.byExchange(),
  }[this.by()]));

  label = computed(() => this.groups.find(g => g.key === this.by())?.label || '');

  /** The donut, as stroke-dash lengths round one circle. Radius 44 gives a circumference of 276.46. */
  arcs = computed(() => {
    const C = 2 * Math.PI * 44;
    let at = 0;
    return this.slices().map((s, i) => {
      const len = (s.weight_pct / 100) * C;
      const arc = { name: s.name, weight: s.weight_pct, colour: HUES[i % HUES.length],
        dash: `${len.toFixed(2)} ${(C - len).toFixed(2)}`, offset: (-at).toFixed(2) };
      at += len;
      return arc;
    });
  });

  /** What a screen reader is told instead of being handed a picture. */
  spoken = computed(() => this.slices().map(s => `${s.name} ${s.weight_pct.toFixed(1)}%`).join(', '));

  weightTotal = computed(() => this.items().reduce((t, r) => t + (r.weight_pct || 0), 0));

  sorted = computed(() => {
    const key = this.sortKey(), asc = this.sortAsc() ? 1 : -1;
    return [...this.items()].sort((a, b) => {
      const x = (a as any)[key], y = (b as any)[key];
      if (typeof x === 'string' || typeof y === 'string') return String(x ?? '').localeCompare(String(y ?? '')) * asc;
      return ((Number(x) || 0) - (Number(y) || 0)) * asc;
    });
  });

  sortBy(key: string): void {
    if (this.sortKey() === key) this.sortAsc.update(v => !v);
    else { this.sortKey.set(key); this.sortAsc.set(key === 'symbol'); }
  }
  caret(key: string): string { return this.sortKey() === key ? (this.sortAsc() ? '\u25B2' : '\u25BC') : ''; }
  ariaSort(key: string): string { return this.sortKey() === key ? (this.sortAsc() ? 'ascending' : 'descending') : 'none'; }

  abs(v: number): number { return Math.abs(Number(v) || 0); }
  arrow(v: number): string { return (Number(v) || 0) >= 0 ? '\u25B2' : '\u25BC'; }
  cls(v: number): string { return (Number(v) || 0) >= 0 ? 'up' : 'down'; }
  money(v: number | null | undefined): string {
    return v === null || v === undefined ? '—'
      : '\u20B9' + Number(v).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  }
}
