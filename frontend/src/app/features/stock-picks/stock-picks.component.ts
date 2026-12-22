import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { HttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { ApiService } from '../../core/services/api.service';

const STAGE: Record<string, string> = { LEADING: 'Leading', WEAKENING: 'Weakening', EMERGING: 'Emerging', LAGGING: 'Lagging', NOT_RANKED: 'Not ranked', UNKNOWN: 'Unknown' };

/**
 * Stock Upload → Eligible Stock → Stock Picks (Prompt 4, spec F5). Only for logins granted Stock Picks; the
 * server refuses the rest, Admins included. Each pick is held for 22 trading days from its run-date close.
 */
@Component({
  selector: 'app-stock-picks',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    :host{display:block}
    .muted{color:var(--text-muted)} .faint{color:var(--text-faint)}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)} .warn{color:var(--mk-warn-text)}
    .scroll{overflow-x:auto;-webkit-overflow-scrolling:touch}
    table{border-collapse:collapse;width:100%}
    th,td{padding:7px 10px;border-bottom:1px solid var(--border);white-space:nowrap;text-align:left;font-size:13px}
    th{font-size:11px;text-transform:uppercase;letter-spacing:.03em;color:var(--text-muted)}
    td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}
    .g3{display:grid;gap:14px;grid-template-columns:repeat(auto-fit,minmax(min(100%,300px),1fr))}
  `],
  template: `
<div class="p-4 sm:p-6 max-w-[1320px] mx-auto">
  <h1 class="text-xl font-bold mb-3">Eligible Stock</h1>
  <nav class="tabbar" role="tablist" aria-label="Eligible Stock">
    <a class="tabbar-tab" role="tab" aria-selected="false" routerLink="/stock-upload/eligible">Eligible Stock 0-5%</a>
    <a class="tabbar-tab is-active" role="tab" aria-selected="true" routerLink="/stock-upload/eligible/picks">Stock Picks</a>
  </nav>

  @if (refused()) {
    <div class="card text-sm" role="alert">◆ {{ refused() }}</div>
  } @else {
    <div class="card mb-4">
      <div class="font-bold mb-1">Upload picks</div>
      <p class="text-xs muted mb-2">A CSV with the columns <b>Symbol</b> and <b>Run date</b>; optional Strategy (default RSI 45), Market cap and Volume prediction.
        Each pick is entered at its run-date close from NSE's delivery file and followed for 22 trading days.</p>
      <div class="flex flex-wrap items-center gap-2">
        <input type="file" accept=".csv,text/csv" (change)="file = $any($event.target).files?.[0] || null" aria-label="Picks file">
        <button class="btn-primary text-sm" (click)="upload()" [disabled]="!file || busy()">{{ busy() ? 'Uploading…' : 'Upload' }}</button>
      </div>
      @if (upMsg()) { <p class="text-sm mt-2" [class.down]="upBad()">{{ upMsg() }}</p> }
      @if (rejected().length) {
        <details class="mt-2"><summary class="text-xs muted" style="cursor:pointer">{{ rejected().length }} row(s) not loaded</summary>
          <div class="scroll"><table><thead><tr><th class="n">Line</th><th>Symbol</th><th>Why</th></tr></thead>
            <tbody>@for (r of rejected(); track r.line) { <tr><td class="n">{{ r.line }}</td><td>{{ r.symbol || '-' }}</td><td>{{ r.reason }}</td></tr> }</tbody></table></div>
        </details>
      }
    </div>

    <div class="flex flex-wrap items-end gap-3 mb-3">
      <label class="text-xs muted">Strategy<br><input class="input" [(ngModel)]="strategy" (change)="load()" style="width:140px"></label>
      <label class="text-xs muted">From<br><input class="input" type="date" [(ngModel)]="from" (change)="load()"></label>
      <label class="text-xs muted">To<br><input class="input" type="date" [(ngModel)]="to" (change)="load()"></label>
      <label class="text-xs muted">Stage<br>
        <select class="input" [(ngModel)]="stage" (change)="load()">
          <option value="">All</option>
          @for (s of stages; track s) { <option [value]="s">{{ name(s) }}</option> }
        </select></label>
    </div>

    @if (error()) { <div class="card text-sm" role="alert">◆ {{ error() }}</div> }
    @else if (!picks()) { <p class="text-sm muted">Loading…</p> }
    @else if (!picks()!.length) { <div class="card text-sm muted">No picks for these filters. Upload a file to add some.</div> }
    @else {
      <div class="card" style="padding:0"><div class="scroll">
        <table style="min-width:1000px">
          <thead><tr><th>Symbol</th><th>Run date</th><th>Strategy</th><th class="n">Entry</th><th class="n">Return</th><th>Status</th>
            <th>Industry</th><th>Stage on run date</th><th class="n">Week rank</th><th class="n">RSI 14</th><th class="n">Delivery %</th><th>Market cap</th></tr></thead>
          <tbody>@for (p of picks(); track p.pick_id) {
            <tr><td><b>{{ p.symbol }}</b></td><td>{{ p.run }}</td><td>{{ p.strategy }}</td><td class="n">{{ p.entry_price | number:'1.2-2' }}</td>
              <td class="n" [ngClass]="p.return_pct == null ? 'faint' : p.return_pct >= 0 ? 'up' : 'down'">{{ p.return_pct == null ? 'No price' : (p.return_pct > 0 ? '+' : '') + (p.return_pct | number:'1.2-2') + '%' }}</td>
              <td>{{ p.status_text }}</td><td>{{ p.sector || 'No NSE Industry' }}</td><td>{{ name(p.stage) }}</td>
              <td class="n">{{ p.rank_week ?? '-' }}</td><td class="n">{{ p.rsi14 == null ? '-' : (p.rsi14 | number:'1.1-1') }}</td>
              <td class="n">{{ p.run_delivery_pct == null ? '-' : (p.run_delivery_pct | number:'1.2-2') }}</td><td>{{ p.market_cap || '-' }}</td></tr>
          }</tbody>
        </table>
      </div></div>

      <div class="g3 mt-4">
        <div class="card">
          <div class="font-bold mb-2">Since run date, by stage</div>
          @for (g of byStage(); track g.stage) {
            <div class="flex justify-between text-sm py-1" style="border-bottom:1px solid var(--border)">
              <span>{{ name(g.stage) }} <span class="faint">({{ g.picks }})</span></span>
              <span class="num" [ngClass]="g.avg_return >= 0 ? 'up' : 'down'">{{ g.avg_return | number:'1.2-2' }}% · {{ g.up }} at 0% or above</span></div>
          }
          <p class="text-xs muted mt-2">Open and closed picks together, from their run-date close.</p>
        </div>
        @if (fit(); as f) {
          @for (sec of fitSections; track sec.key) {
            <div class="card">
              <div class="font-bold mb-2">{{ sec.title }} <span class="text-xs muted">· {{ f.closed_picks }} closed</span></div>
              @for (g of f[sec.key]; track g.name) {
                <div class="flex justify-between text-sm py-1" style="border-bottom:1px solid var(--border)">
                  <span>{{ sec.key === 'by_stage' ? name(g.name) : g.name === 'AHEAD' ? 'Ahead of market' : g.name === 'BEHIND' ? 'Behind market' : 'Week rank ' + g.name }} <span class="faint">({{ g.picks }})</span></span>
                  @if (g.tooFew) { <span class="faint">too few to judge</span> }
                  @else { <span class="num">{{ pct(g.winRate) }} wins · avg {{ g.avgReturn | number:'1.2-2' }}%</span> }
                </div>
              }
            </div>
          }
        }
      </div>
      <p class="text-xs muted mt-3">A win is a return of 0% or more after 22 trading days. Fewer than 10 closed picks in a group are too few to judge. Past results do not promise future ones; not a recommendation to buy or sell.</p>
    }
  }
</div>
  `,
})
export class StockPicksComponent implements OnInit {
  readonly stages = ['LEADING', 'WEAKENING', 'EMERGING', 'LAGGING', 'NOT_RANKED'];
  readonly fitSections = [{ key: 'by_stage', title: 'Strategy fit by stage' }, { key: 'ahead_behind', title: 'Ahead or behind the market' }, { key: 'by_rank', title: 'By week rank' }];
  strategy = 'RSI 45';
  from = '';
  to = '';
  stage = '';
  file: File | null = null;
  readonly picks = signal<any[] | null>(null);
  readonly byStage = signal<any[]>([]);
  readonly fit = signal<any>(null);
  readonly error = signal('');
  readonly refused = signal('');
  readonly busy = signal(false);
  readonly upMsg = signal('');
  readonly upBad = signal(false);
  readonly rejected = signal<any[]>([]);

  constructor(private api: ApiService, private http: HttpClient) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    this.error.set('');
    const q: any = {};
    if (this.strategy.trim()) q.strategy = this.strategy.trim();
    if (this.from) q.from = this.from;
    if (this.to) q.to = this.to;
    if (this.stage) q.stage = this.stage;
    this.api.get<any>('/stock-picks', q).subscribe({
      next: r => { this.picks.set(r.data?.picks || []); this.byStage.set(r.data?.by_stage || []); },
      error: e => {
        if (e?.status === 403) this.refused.set('Stock Picks is not switched on for your login. Ask the Super Admin to grant it.');
        else this.error.set(e?.error?.message || 'Stock Picks could not be loaded.');
      },
    });
    this.api.get<any>('/stock-picks/results', { strategy: this.strategy.trim() || 'RSI 45' }).subscribe({ next: r => this.fit.set(r.data), error: () => this.fit.set(null) });
  }

  upload(): void {
    if (!this.file) return;
    const fd = new FormData();
    fd.append('file', this.file);
    this.busy.set(true); this.upMsg.set(''); this.rejected.set([]);
    this.http.post<any>(`${environment.apiUrl}/stock-picks/upload`, fd).subscribe({
      next: r => {
        this.busy.set(false); this.upBad.set(false);
        this.rejected.set(r.data?.rejected || []);
        this.upMsg.set(`${r.data?.loaded ?? 0} pick(s) loaded.`);
        this.load();
      },
      error: e => { this.busy.set(false); this.upBad.set(true); this.upMsg.set(e?.error?.message || 'The file could not be loaded.'); },
    });
  }

  name(s: string): string { return STAGE[s] || s || '-'; }
  pct(x: number | null): string { return x == null ? '-' : Math.round(x * 100) + '%'; }
}
