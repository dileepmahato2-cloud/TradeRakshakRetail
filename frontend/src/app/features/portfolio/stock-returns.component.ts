import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { MarketRefreshService } from '../../core/services/market-refresh.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

type Scope = 'holdings' | 'watchlist' | 'all';
interface Row {
  symbol: string; name: string; sector: string | null;
  qty: number | null; avg_price: number | null; last: number; held: boolean;
  d1: number | null; w1: number | null; m1: number | null; m3: number | null;
  m6: number | null; y1: number | null; ytd: number | null;
  since_buy: number | null; unrealised: number | null; spark: number[];
}

/** The period columns, in the order they are read. Labels say what the period really is. */
const COLS: { key: keyof Row; label: string; help: string }[] = [
  { key: 'd1',  label: '1D',  help: '1 trading day' },
  { key: 'w1',  label: '1W',  help: '5 trading days' },
  { key: 'm1',  label: '1M',  help: '22 trading days' },
  { key: 'm3',  label: '3M',  help: '66 trading days' },
  { key: 'm6',  label: '6M',  help: '132 trading days' },
  { key: 'y1',  label: '1Y',  help: '252 trading days' },
  { key: 'ytd', label: 'YTD', help: 'from the first session of this calendar year' },
];

/**
 * Stock-wise Return: one row a stock, its return over each period, and since it was bought.
 *
 * <p>Every period is counted in TRADING sessions, not calendar days, so a holiday week does not
 * shorten "1W". A period the stored history does not reach is left blank with the reason given
 * once at the foot, rather than measured over a shorter stretch and presented as the same thing.
 *
 * <p>Every column stays in the row: the table scrolls sideways rather than hiding columns behind a
 * chooser or folding them into a detail row.
 */
@Component({
  selector: 'app-stock-returns',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse;min-width:1100px}
    th,td{white-space:nowrap;font-size:12.5px;padding:6px 10px;border-bottom:1px solid var(--border);text-align:right}
    th:first-child,td:first-child,th:nth-child(2),td:nth-child(2){text-align:left}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken);position:sticky;top:0;z-index:1}
    th.s{cursor:pointer;user-select:none}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)}
    .nd{color:var(--text-muted)}
    .seg button{font-size:12px;padding:4px 10px;border:1px solid var(--border);border-radius:999px;background:var(--surface);color:var(--text)}
    .seg button[aria-pressed=true]{border-color:var(--gold);font-weight:700}
    .muted{color:var(--text-muted)}
    .sym{font-weight:700}
    .nm{font-size:11.5px;color:var(--text-muted);display:block}
    .spark{vertical-align:middle}
    .hold{font-size:10px;font-weight:800;text-transform:uppercase;letter-spacing:.03em;color:var(--text-muted);margin-left:6px}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div class="flex flex-wrap justify-between gap-2 items-end">
    <div>
      <h1 class="text-xl font-bold">Stock-wise return</h1>
      <p class="text-sm text-slate-400 mt-1 max-w-3xl">
        What each stock has returned over each period, counted in trading sessions so a holiday week
        does not shorten a window. For education only. Not a buy or sell call.
      </p>
    </div>
    <div class="flex flex-wrap gap-2 items-center">
      <div class="seg flex gap-1" role="group" aria-label="Which stocks">
        <button type="button" [attr.aria-pressed]="scope() === 'holdings'" (click)="setScope('holdings')">My holdings</button>
        <button type="button" [attr.aria-pressed]="scope() === 'watchlist'" (click)="setScope('watchlist')">My watchlist</button>
        <button type="button" [attr.aria-pressed]="scope() === 'all'" (click)="setScope('all')">All NSE stocks</button>
      </div>
      <button type="button" class="btn-ghost" (click)="load()" [disabled]="busy()" aria-label="Refresh">↻ Refresh</button>
      <button type="button" class="btn-ghost" (click)="download()" [disabled]="!rows().length">⬇ CSV</button>
    </div>
  </div>

  <div class="flex flex-wrap gap-2 items-center">
    <input class="input" style="max-width:260px" [(ngModel)]="query" (ngModelChange)="page.set(1)"
           placeholder="Search symbol or name" aria-label="Search symbol or name" maxlength="40">
    <select class="input" style="width:auto" [(ngModel)]="sector" (ngModelChange)="page.set(1)" aria-label="Sector">
      <option value="">Every sector</option>
      @for (s of sectors(); track s) { <option [value]="s">{{ s }}</option> }
    </select>
  </div>

  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (busy()) { <p class="text-sm muted" role="status">Working it out…</p> }

  @if (!busy() && !rows().length) {
    <div class="tcard p-6 text-center">
      <p class="text-sm">{{ emptyReason() || 'Nothing to show for this choice.' }}</p>
      @if (scope() === 'holdings') { <p class="text-sm muted mt-2">Holdings come from the Portfolio and Paper Trading screens.</p> }
    </div>
  }

  @if (shown().length) {
    <div class="tcard wrap">
      <table>
        <caption class="sr-only">Return by stock and period</caption>
        <thead>
          <tr>
            <th class="s" (click)="sortBy('symbol')" scope="col" [attr.aria-sort]="ariaSort('symbol')">Stock {{ caret('symbol') }}</th>
            <th scope="col">Sector</th>
            <th class="s" (click)="sortBy('last')" scope="col" [attr.aria-sort]="ariaSort('last')">Last {{ caret('last') }}</th>
            @for (c of cols; track c.key) {
              <th class="s" (click)="sortBy(c.key)" scope="col" [attr.aria-sort]="ariaSort(c.key)" [title]="c.help">{{ c.label }} {{ caret(c.key) }}</th>
            }
            <th class="s" (click)="sortBy('since_buy')" scope="col" [attr.aria-sort]="ariaSort('since_buy')" title="From the average price of the holding">Since bought {{ caret('since_buy') }}</th>
            <th scope="col">Trend</th>
            <th scope="col">Chart</th>
          </tr>
        </thead>
        <tbody>
          @for (r of shown(); track r.symbol) {
            <tr>
              <td>
                <span class="sym">{{ r.symbol }}</span>@if (r.held) { <span class="hold">held</span> }
                <span class="nm">{{ r.name }}</span>
              </td>
              <td class="muted">{{ r.sector || '—' }}</td>
              <td>{{ money(r.last) }}</td>
              @for (c of cols; track c.key) {
                <td [ngClass]="cls(val(r, c.key))">{{ pct(val(r, c.key)) }}</td>
              }
              <td [ngClass]="cls(r.since_buy)">{{ pct(r.since_buy) }}</td>
              <td>
                @if (r.spark?.length > 1) {
                  <svg class="spark" width="72" height="20" viewBox="0 0 72 20" aria-hidden="true">
                    <polyline fill="none" stroke="currentColor" stroke-width="1.5" [attr.points]="sparkPoints(r.spark)"/>
                  </svg>
                } @else { <span class="nd">—</span> }
              </td>
              <td><a class="btn-ghost" [routerLink]="['/chart']" [queryParams]="{ symbol: r.symbol }" [attr.aria-label]="'Open the chart for ' + r.symbol">Open</a></td>
            </tr>
          }
        </tbody>
      </table>
    </div>

    <div class="flex flex-wrap gap-2 items-center justify-between">
      <span class="text-sm muted">
        {{ filtered().length }} {{ filtered().length === 1 ? 'stock' : 'stocks' }}
        @if (filtered().length > perPage) { · page {{ page() }} of {{ pages() }} }
      </span>
      @if (pages() > 1) {
        <div class="flex gap-2">
          <button type="button" class="btn-ghost" (click)="page.set(page() - 1)" [disabled]="page() <= 1">Previous</button>
          <button type="button" class="btn-ghost" (click)="page.set(page() + 1)" [disabled]="page() >= pages()">Next</button>
        </div>
      }
    </div>

    <p class="text-xs muted">
      A blank cell is a period the stored history does not reach, not a zero return.
      @if (sessionDate()) { Figures are from the {{ sessionDate() }} session. }
    </p>
  }
</div>
  `,
})
export class StockReturnsComponent implements OnInit {
  private api = inject(ApiService);

  readonly cols = COLS;
  readonly perPage = 50;

  rows = signal<Row[]>([]);
  busy = signal(false);
  error = signal<string | null>(null);
  emptyReason = signal<string | null>(null);
  sessionDate = signal('');
  scope = signal<Scope>('holdings');
  page = signal(1);
  query = '';
  sector = '';
  sortKey = signal<string>('symbol');
  sortAsc = signal(true);


  /** During the session: refreshed with the market clock (09:15, every minute, once at 15:30), so live prices show without a reload. */
  private readonly liveTick = inject(MarketRefreshService).ticks.pipe(takeUntilDestroyed()).subscribe(() => this.load(true));
  ngOnInit(): void { this.load(); }

  setScope(s: Scope): void { this.scope.set(s); this.page.set(1); this.load(); }

  /** silent: the market clock's reload, which keeps the table on screen without the working line. */
  load(silent = false): void {
    if (!silent) this.busy.set(true);
    this.error.set(null);
    this.api.get<any>('/portfolio/returns', { scope: this.scope() }).subscribe({
      next: r => {
        const d = r.data || {};
        this.rows.set(d.items || []);
        this.emptyReason.set(d.empty_reason || null);
        this.sessionDate.set(d.session_date || '');
        this.busy.set(false);
      },
      error: e => {
        this.busy.set(false);
        this.rows.set([]);
        this.error.set(e?.error?.message || 'The returns could not be worked out. Check the connection and try again.');
      },
    });
  }

  sectors = computed(() => {
    const s = new Set<string>();
    for (const r of this.rows()) if (r.sector) s.add(r.sector);
    return [...s].sort();
  });

  filtered = computed(() => {
    const q = this.query.trim().toUpperCase();
    const sec = this.sector;
    let list = this.rows();
    if (q) list = list.filter(r => r.symbol.includes(q) || (r.name || '').toUpperCase().includes(q));
    if (sec) list = list.filter(r => r.sector === sec);
    const key = this.sortKey(), asc = this.sortAsc() ? 1 : -1;
    // Sorting on a copy: the array the server sent keeps its own order for the CSV.
    return [...list].sort((a, b) => {
      const x = (a as any)[key], y = (b as any)[key];
      if (typeof x === 'string' || typeof y === 'string') return String(x ?? '').localeCompare(String(y ?? '')) * asc;
      // A period with no history sorts to the end whichever way the column is turned, because it
      // is not a small number - it is no number.
      if (x === null || x === undefined) return 1;
      if (y === null || y === undefined) return -1;
      return (Number(x) - Number(y)) * asc;
    });
  });

  pages = computed(() => Math.max(1, Math.ceil(this.filtered().length / this.perPage)));
  shown = computed(() => {
    const p = Math.min(Math.max(1, this.page()), this.pages());
    return this.filtered().slice((p - 1) * this.perPage, p * this.perPage);
  });

  sortBy(key: string): void {
    if (this.sortKey() === key) this.sortAsc.update(v => !v);
    else { this.sortKey.set(key); this.sortAsc.set(key === 'symbol'); }
    this.page.set(1);
  }
  caret(key: string): string { return this.sortKey() === key ? (this.sortAsc() ? '\u25B2' : '\u25BC') : ''; }
  ariaSort(key: string): string { return this.sortKey() === key ? (this.sortAsc() ? 'ascending' : 'descending') : 'none'; }

  val(r: Row, k: keyof Row): number | null { return r[k] as number | null; }

  /** A number, a sign and a colour - never colour alone. A blank cell means no history. */
  pct(v: number | null | undefined): string {
    if (v === null || v === undefined || !isFinite(v)) return '—';
    return (v >= 0 ? '\u25B2 +' : '\u25BC \u2212') + Math.abs(v).toFixed(2) + '%';
  }
  cls(v: number | null | undefined): string {
    if (v === null || v === undefined || !isFinite(v)) return 'nd';
    return v >= 0 ? 'up' : 'down';
  }
  money(v: number | null | undefined): string {
    return v === null || v === undefined ? '—' : '\u20B9' + Number(v).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  }

  sparkPoints(vals: number[]): string {
    const lo = Math.min(...vals), hi = Math.max(...vals), span = hi - lo || 1;
    return vals.map((v, i) => `${(i / (vals.length - 1)) * 70 + 1},${18 - ((v - lo) / span) * 16}`).join(' ');
  }

  download(): void {
    const head = ['Symbol', 'Name', 'Sector', 'Quantity', 'Average price', 'Last',
      ...COLS.map(c => c.label + ' %'), 'Since bought %', 'Unrealised'];
    const lines = [head.join(',')];
    for (const r of this.filtered()) {
      lines.push([r.symbol, q(r.name), q(r.sector || ''), r.qty ?? '', r.avg_price ?? '', r.last,
        ...COLS.map(c => (r as any)[c.key] ?? ''), r.since_buy ?? '', r.unrealised ?? ''].join(','));
    }
    const blob = new Blob(['\uFEFF' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `stock-wise-return-${this.scope()}-${this.sessionDate() || 'latest'}.csv`;
    a.click();
    URL.revokeObjectURL(a.href);
  }
}

/** Quotes a field for CSV, so a company name with a comma does not become two columns. */
function q(v: string): string {
  return /[",\r\n]/.test(v) ? '"' + v.replace(/"/g, '""') + '"' : v;
}
