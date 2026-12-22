import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

const STAGE: Record<string, string> = { LEADING: 'Leading', WEAKENING: 'Weakening', EMERGING: 'Emerging', LAGGING: 'Lagging' };
const ORDER = ['LEADING', 'WEAKENING', 'EMERGING', 'LAGGING'];

/**
 * Sector Strength (Prompt 4, spec F4): every NSE Industry ranked against the market, from the latest
 * completed run. Read-only. The action wording comes from the server, and only to logins allowed it.
 */
@Component({
  selector: 'app-sector-strength',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    :host{display:block}
    .muted{color:var(--text-muted)} .faint{color:var(--text-faint)}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)} .warn{color:var(--mk-warn-text)} .em{color:var(--primary-text)}
    .scroll{overflow-x:auto;-webkit-overflow-scrolling:touch}
    table{border-collapse:collapse;width:100%;min-width:860px}
    th,td{padding:8px 10px;border-bottom:1px solid var(--border);white-space:nowrap;text-align:left;font-size:13px}
    th{font-size:11px;text-transform:uppercase;letter-spacing:.03em;color:var(--text-muted);cursor:pointer;user-select:none}
    td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}
    tr.clk{cursor:pointer} tr.clk:hover td{background:var(--surface-2, rgba(127,127,127,.08))}
    .chips{display:flex;gap:6px;flex-wrap:wrap}
    .chip{border:1px solid var(--border);border-radius:999px;padding:4px 12px;font-size:12px;background:none;color:var(--text-muted)}
    .chip[aria-pressed="true"]{border-color:var(--primary);color:var(--text)}
    .drawer-bg{position:fixed;inset:0;background:rgba(0,0,0,.45);z-index:40}
    .drawer{position:fixed;top:0;right:0;bottom:0;width:min(560px,100%);background:var(--surface);border-left:1px solid var(--border);z-index:41;overflow:auto;padding:18px}
    @media (max-width:640px){.drawer{top:auto;max-height:85vh;border-left:0;border-top:1px solid var(--border);border-radius:16px 16px 0 0}}
  `],
  template: `
<div class="p-4 sm:p-6 max-w-[1320px] mx-auto">
  <div class="flex flex-wrap items-end justify-between gap-3 mb-3">
    <div>
      <h1 class="text-xl font-bold m-0">Sector Strength</h1>
      <p class="text-sm muted mt-1 mb-0">How each NSE Industry's stocks have moved against the market, this week and this month.</p>
    </div>
    @if (d()?.run_date) { <span class="mk mk-info">Run of {{ d().run_date }}</span> }
  </div>

  @if (error()) {
    <div class="card text-sm" role="alert">◆ Sector Strength could not be loaded: {{ error() }}</div>
  } @else if (!d()) {
    <p class="text-sm muted">Loading…</p>
  } @else if (!d().sectors?.length) {
    <div class="card text-sm">◆ {{ d().message || 'Sector Strength has not run yet.' }}</div>
  } @else {
    <div class="flex flex-wrap items-center gap-3 mb-3">
      <div class="chips" role="group" aria-label="Filter by stage">
        <button type="button" class="chip" [attr.aria-pressed]="!stage()" (click)="stage.set('')">All {{ d().sectors.length }}</button>
        @for (s of order; track s) {
          <button type="button" class="chip" [attr.aria-pressed]="stage() === s" (click)="stage.set(s)">{{ name(s) }} {{ count(s) }}</button>
        }
      </div>
      <input class="input" type="search" placeholder="Search industry" [ngModel]="q()" (ngModelChange)="q.set($event)" aria-label="Search industry" style="max-width:240px">
    </div>
    <div class="card" style="padding:0">
      <div class="scroll">
        <table>
          <thead><tr>
            <th class="n" (click)="sortBy('rank_week')">Rank{{ arrow('rank_week') }}</th>
            <th (click)="sortBy('sector')">Industry{{ arrow('sector') }}</th>
            <th (click)="sortBy('stage')">Stage{{ arrow('stage') }}</th>
            <th class="n" (click)="sortBy('score_week')">Week score{{ arrow('score_week') }}</th>
            <th class="n" (click)="sortBy('score_month')">Month score{{ arrow('score_month') }}</th>
            <th class="n" (click)="sortBy('rank_month')">Month rank{{ arrow('rank_month') }}</th>
            <th class="n" (click)="sortBy('liquid_stocks')">Stocks counted{{ arrow('liquid_stocks') }}</th>
            <th>What it means</th>
            @if (hasActions()) { <th>Action label</th> }
          </tr></thead>
          <tbody>
            @for (r of rows(); track r.sector) {
              <tr class="clk" (click)="open(r)" tabindex="0" (keydown.enter)="open(r)">
                <td class="n">{{ r.rank_week }}</td>
                <td><b>{{ r.sector }}</b></td>
                <td [ngClass]="tone(r.stage)">{{ name(r.stage) }}</td>
                <td class="n">{{ r.score_week_shown }}</td>
                <td class="n">{{ r.score_month_shown }}</td>
                <td class="n">{{ r.rank_month }}</td>
                <td class="n">{{ r.liquid_stocks }}</td>
                <td class="muted">{{ r.neutral }}</td>
                @if (hasActions()) { <td>{{ r.action || '-' }}</td> }
              </tr>
            }
          </tbody>
        </table>
      </div>
      @if (!rows().length) { <p class="text-sm muted" style="padding:12px">No industry matches.</p> }
    </div>
    <p class="text-xs muted mt-3">{{ d().disclaimer }}</p>
  }

  <details class="card mt-4" (toggle)="loadTrack($event)">
    <summary class="font-bold" style="cursor:pointer">Track record</summary>
    @if (trackMsg()) { <p class="text-sm muted mt-2">{{ trackMsg() }}</p> }
    @else if (track()?.length) {
      <div class="scroll mt-2"><table style="min-width:640px">
        <thead><tr><th>Horizon</th><th class="n">Days tested</th><th class="n">Top 3 beat market</th><th class="n">Chance rate</th><th class="n">Top 3 vs market</th><th class="n">Bottom 3 vs market</th></tr></thead>
        <tbody>@for (t of track(); track t.horizon) {
          <tr><td>{{ t.horizon }} days</td><td class="n">{{ t.days_tested }}</td><td class="n">{{ pct(t.top3_hit_rate) }}</td><td class="n">{{ pct(t.chance_rate) }}</td>
            <td class="n">{{ t.top3_avg_vs_mkt | number:'1.2-2' }}%</td><td class="n">{{ t.bottom3_avg_vs_mkt | number:'1.2-2' }}%</td></tr>
        }</tbody>
      </table></div>
      <p class="text-xs muted mt-2">Each past run's top 3 compared with the market over the following days. Past results do not promise future ones.</p>
    } @else if (track()) { <p class="text-sm muted mt-2">No forward results are stored yet.</p> }
    @else { <p class="text-sm muted mt-2">Loading…</p> }
  </details>

  @if (detail(); as s) {
    <div class="drawer-bg" (click)="detail.set(null)"></div>
    <aside class="drawer" role="dialog" aria-modal="true" [attr.aria-label]="s.sector">
      <div class="flex justify-between items-start gap-3">
        <div><h2 class="text-lg font-bold m-0">{{ s.sector }}</h2>
          <p class="text-xs muted m-0">#{{ s.rank_week }} · <span [ngClass]="tone(s.stage)">{{ name(s.stage) }}</span> · {{ s.neutral }}</p></div>
        <button class="btn-secondary text-xs" (click)="detail.set(null)">Close</button>
      </div>
      @if (s.action) { <p class="text-sm mt-2">{{ s.action }}</p> }
      @if (s.stocks) {
        <div class="scroll mt-3"><table style="min-width:420px">
          <thead><tr><th>Symbol</th><th class="n">Close</th><th class="n">Delivery %</th><th>Counted</th></tr></thead>
          <tbody>@for (x of s.stocks; track x.symbol) {
            <tr><td><b>{{ x.symbol }}</b></td><td class="n">{{ x.close | number:'1.2-2' }}</td><td class="n">{{ x.delivery_pct == null ? '-' : (x.delivery_pct | number:'1.2-2') }}</td>
              <td [class.faint]="!x.counted">{{ x.counted ? 'Yes' : 'No (thin trading)' }}</td></tr>
          }</tbody>
        </table></div>
      } @else { <p class="text-sm muted mt-3">Loading…</p> }
      <p class="text-xs muted mt-3">{{ s.disclaimer }}</p>
    </aside>
  }
</div>
  `,
})
export class SectorStrengthComponent implements OnInit {
  readonly order = ORDER;
  readonly d = signal<any>(null);
  readonly error = signal('');
  readonly stage = signal('');
  readonly q = signal('');
  readonly sort = signal<{ key: string; dir: 1 | -1 }>({ key: 'rank_week', dir: 1 });
  readonly detail = signal<any>(null);
  readonly track = signal<any[] | null>(null);
  readonly trackMsg = signal('');

  readonly hasActions = computed(() => (this.d()?.sectors || []).some((r: any) => r.action));
  readonly rows = computed(() => {
    const q = this.q().trim().toLowerCase(), st = this.stage(), { key, dir } = this.sort();
    const v = (r: any) => key === 'stage' ? ORDER.indexOf(r.stage) : r[key];
    return (this.d()?.sectors || [])
      .filter((r: any) => (!st || r.stage === st) && (!q || String(r.sector).toLowerCase().includes(q)))
      .sort((a: any, b: any) => { const x = v(a), y = v(b); return dir * (typeof x === 'string' ? x.localeCompare(y) : (x ?? 0) - (y ?? 0)); });
  });

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    this.api.get<any>('/v1/sectors/outlook').subscribe({
      next: r => this.d.set(r.data), error: e => this.error.set(e?.error?.message || 'the server did not answer.') });
  }

  open(r: any): void {
    this.detail.set({ ...r });
    this.api.get<any>('/v1/sectors/detail', { sector: r.sector, date: this.d()?.run_date }).subscribe({
      next: x => this.detail.set(x.data),
      error: e => this.detail.set({ ...r, stocks: [], disclaimer: e?.error?.message || 'The stocks could not be loaded.' }),
    });
  }

  loadTrack(ev: Event): void {
    if (!(ev.target as HTMLDetailsElement).open || this.track()) return;
    this.api.get<any>('/v1/sectors/track-record').subscribe({
      next: r => { this.track.set(r.data?.rows || []); this.trackMsg.set(r.data?.message || ''); },
      error: e => { this.track.set([]); this.trackMsg.set(e?.error?.message || 'The track record could not be loaded.'); },
    });
  }

  sortBy(key: string): void { const s = this.sort(); this.sort.set({ key, dir: s.key === key ? (s.dir === 1 ? -1 : 1) : (key.startsWith('score') || key === 'liquid_stocks' ? -1 : 1) }); }
  arrow(key: string): string { const s = this.sort(); return s.key !== key ? '' : s.dir === 1 ? ' ▲' : ' ▼'; }
  name(s: string): string { return STAGE[s] || s; }
  count(s: string): number { return (this.d()?.sectors || []).filter((r: any) => r.stage === s).length; }
  tone(s: string): string { return s === 'LEADING' ? 'up' : s === 'LAGGING' ? 'down' : s === 'WEAKENING' ? 'warn' : 'em'; }
  pct(x: number | null): string { return x == null ? '-' : Math.round(x * 100) + '%'; }
}
