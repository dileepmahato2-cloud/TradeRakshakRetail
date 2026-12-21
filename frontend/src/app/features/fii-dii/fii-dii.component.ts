import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ApiService } from '../../core/services/api.service';

/**
 * FII / DII cash-market flows (design v5, section 9). Bounded by the Data Lag Service cut-off on the server; the
 * figures are what NSE publishes after the close. Information only — no reading of these numbers is a trade idea.
 * Buying and selling are shown with ▲ / ▼ and words as well as colour.
 */
@Component({
  selector: 'app-fii-dii',
  standalone: true,
  imports: [CommonModule],
  styles: [`
    .kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
    @media (max-width: 760px){ .kpis{grid-template-columns:repeat(2,minmax(0,1fr))} }
    .kpi{padding:12px 14px}
    .kpi b{display:block;font-size:18px;margin-top:2px}
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse}
    th,td{white-space:nowrap;font-size:12.5px;padding:6px 10px;border-bottom:1px solid var(--border);text-align:right}
    th:first-child,td:first-child{text-align:left}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken)}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)}
    .bar{display:inline-block;height:8px;border-radius:2px;vertical-align:middle;margin-left:6px}
    .muted{color:var(--text-muted)}
    .seg button{font-size:12px;padding:4px 10px;border:1px solid var(--border);border-radius:999px;background:var(--surface);color:var(--text)}
    .seg button[aria-pressed=true]{border-color:var(--gold, var(--bd-c9a227, #c9a227));font-weight:700}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div class="flex flex-wrap justify-between gap-2 items-end">
    <div>
      <h1 class="text-xl font-bold">FII / DII flows</h1>
      <p class="text-sm text-slate-400 mt-1 max-w-3xl">Cash-market buying and selling by foreign (FII/FPI) and domestic (DII) institutions, in ₹ crore, as published after each session. For information; not a recommendation.</p>
    </div>
    <div class="seg flex gap-1" role="group" aria-label="Sessions">
      @for (n of [20, 60, 120]; track n) { <button [attr.aria-pressed]="days === n" (click)="load(n)">{{ n }} sessions</button> }
    </div>
  </div>
  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }

  @if (v(); as d) {
    @if (d.data && d.data.lag_days > 0) { <p class="mk mk-warn" style="white-space:normal">Showing figures up to {{ d.data.cut_off }} ({{ d.data.lag_days }}-day delay for your login).</p> }
    @if (d.message) { <p class="text-sm muted">{{ d.message }}</p> }
    @if (d.latest; as l) {
      <div class="kpis">
        <div class="tcard kpi"><span class="text-xs muted">FII net · {{ l.trade_date }}</span><b [ngClass]="cls(l.fii_net)">{{ sign(l.fii_net) }}</b></div>
        <div class="tcard kpi"><span class="text-xs muted">DII net · {{ l.trade_date }}</span><b [ngClass]="cls(l.dii_net)">{{ sign(l.dii_net) }}</b></div>
        <div class="tcard kpi"><span class="text-xs muted">FII net · last {{ d.sum_5.sessions }} sessions</span><b [ngClass]="cls(d.sum_5.fii_net)">{{ sign(d.sum_5.fii_net) }}</b></div>
        <div class="tcard kpi"><span class="text-xs muted">DII net · last {{ d.sum_20.sessions }} sessions</span><b [ngClass]="cls(d.sum_20.dii_net)">{{ sign(d.sum_20.dii_net) }}</b></div>
      </div>
      <div class="tcard wrap">
        <table>
          <thead><tr><th>Date</th><th>FII buy</th><th>FII sell</th><th>FII net</th><th>DII buy</th><th>DII sell</th><th>DII net</th></tr></thead>
          <tbody>
            @for (r of d.rows; track r.trade_date) {
              <tr><td>{{ r.trade_date }}</td>
                <td>{{ num(r.fii_buy) }}</td><td>{{ num(r.fii_sell) }}</td>
                <td [ngClass]="cls(r.fii_net)">{{ sign(r.fii_net) }}<span class="bar" [style.width.px]="w(r.fii_net)" [style.background]="r.fii_net >= 0 ? 'var(--mk-up-line)' : 'var(--mk-down-line)'"></span></td>
                <td>{{ num(r.dii_buy) }}</td><td>{{ num(r.dii_sell) }}</td>
                <td [ngClass]="cls(r.dii_net)">{{ sign(r.dii_net) }}<span class="bar" [style.width.px]="w(r.dii_net)" [style.background]="r.dii_net >= 0 ? 'var(--mk-up-line)' : 'var(--mk-down-line)'"></span></td></tr>
            }
          </tbody>
        </table>
      </div>
    }
  } @else if (!error()) { <p class="text-sm muted">Loading…</p> }
</div>
  `,
})
export class FiiDiiComponent implements OnInit {
  readonly v = signal<any>(null);
  readonly error = signal('');
  days = 60;
  private max = 1;

  constructor(private api: ApiService) {}

  ngOnInit(): void { this.load(60); }

  load(n: number): void {
    this.days = n;
    this.api.get<any>('/fii-dii', { days: n }).subscribe({
      next: r => {
        this.max = Math.max(1, ...((r.data.rows || []) as any[]).flatMap(x => [Math.abs(+x.fii_net || 0), Math.abs(+x.dii_net || 0)]));
        this.v.set(r.data);
      },
      error: e => this.error.set(e.error?.message || 'Could not load FII/DII figures.'),
    });
  }

  num(x: any): string { return x == null ? '–' : (+x).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }); }
  sign(x: any): string { return x == null ? 'No data' : (+x >= 0 ? '▲ bought ' : '▼ sold ') + Math.abs(+x).toLocaleString('en-IN', { maximumFractionDigits: 2 }); }
  cls(x: any): string { return x == null ? 'muted' : +x >= 0 ? 'up' : 'down'; }
  w(x: any): number { return x == null ? 0 : Math.round(Math.abs(+x) / this.max * 60); }
}
