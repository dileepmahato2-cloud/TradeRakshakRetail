import { Component, OnInit, computed, signal } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';

type SortKey = 'stock' | 'company' | 'expiry' | 'strike' | 'option_type' | 'premium' | 'oi' | 'volume' | 'lots' | 'lot_size' | 'first_trade' | 'strategy';
interface Col { key: SortKey; label: string; right?: boolean; title?: string; }

/**
 * Future & Option > Option Strike Price (replaced 2026-12-16). Shows the daily store: after each session the
 * server keeps the far-month options (Feb 2027 while December trades) of every F&O stock that traded that day.
 * Pick a date to see that day; filters, search and sorting work on the rows already loaded.
 * For education: it lists what traded and suggests nothing.
 */
@Component({
  selector: 'app-option-strikes',
  standalone: true,
  imports: [FormsModule, DecimalPipe],
  styles: [`
    :host{display:block}
    .bar{display:flex;flex-wrap:wrap;gap:8px;align-items:flex-end}
    .bar label{font-size:11px;color:var(--text-muted);display:flex;flex-direction:column;gap:3px}
    .bar .input{height:32px;padding:4px 8px;font-size:13px;width:auto;min-width:110px}
    .bar .search{min-width:170px}
    .meta{font-size:12px;color:var(--text-muted)}
    .wrap{overflow:auto;max-height:68vh;border:1px solid var(--border);border-radius:8px}
    table{width:100%;border-collapse:collapse;font-size:12.5px;min-width:900px}
    th,td{white-space:nowrap;padding:5px 9px;border-bottom:1px solid var(--border)}
    thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:2;text-align:left;font-size:11.5px;font-weight:700;color:var(--text-2);cursor:pointer;user-select:none}
    thead th:first-child,tbody td:first-child{position:sticky;left:0;background:var(--surface);z-index:1}
    thead th:first-child{z-index:3;background:var(--surface-sunken)}
    .r{text-align:right;font-variant-numeric:tabular-nums}
    .ce{color:var(--tx-22c55e,#16a34a);font-weight:700}
    .pe{color:var(--tx-ef4444,#dc2626);font-weight:700}
    .first{font-weight:700}
    .note{font-size:11.5px;color:var(--text-muted);line-height:1.5}
    .warn{color:var(--tx-fbbf24,#b45309)}
    @media (max-width:640px){ .bar .input{min-width:0;width:100%} .bar label{flex:1 1 45%} .bar .search{min-width:0} }
  `],
  template: `
<div class="p-3 sm:p-5 space-y-3">
  <div class="flex flex-wrap items-end justify-between gap-2">
    <div>
      <h1 class="text-xl font-bold">Option Strike Price</h1>
      <p class="meta mt-1">Far-month options of every F&amp;O stock that traded on the chosen day, saved after the close. For education only; nothing here is advice to trade.</p>
    </div>
    @if (superAdmin) {
      <button class="btn-secondary" [disabled]="busy()" (click)="runNow()" title="Saves today's session now instead of waiting for the next check (from 15:40 IST on a trading day)">⟳ Save today now</button>
    }
  </div>

  <div class="tcard p-3 space-y-3">
    <div class="bar">
      <label>Date
        <input type="date" class="input" [ngModel]="date()" (ngModelChange)="pick($event)" [max]="today" aria-label="Date">
      </label>
      @if (dates().length) {
        <label>Saved days
          <select class="input" [ngModel]="date()" (ngModelChange)="pick($event)" aria-label="Saved days">
            @if (!hasDate(date())) { <option [value]="date()">{{ date() }} (none saved)</option> }
            @for (d of dates(); track d.date) { <option [value]="d.date">{{ d.date }} · {{ d.rows }}</option> }
          </select>
        </label>
      }
      <label>Stock
        <select class="input" [(ngModel)]="fStock" aria-label="Stock">
          <option value="">All ({{ stocks().length }})</option>
          @for (s of stocks(); track s) { <option [value]="s">{{ s }}</option> }
        </select>
      </label>
      <label>Expiry
        <select class="input" [(ngModel)]="fExpiry" aria-label="Expiry">
          <option value="">All</option>
          @for (e of expiries(); track e) { <option [value]="e">{{ e }}</option> }
        </select>
      </label>
      <label>CE / PE
        <select class="input" [(ngModel)]="fType" aria-label="Option type">
          <option value="">Both</option><option value="CE">CE (call)</option><option value="PE">PE (put)</option>
        </select>
      </label>
      <label>Search
        <input type="search" class="input search" [(ngModel)]="q" placeholder="Stock, company, strike or strategy" aria-label="Search">
      </label>
      <label class="flex-row items-center" style="flex-direction:row;align-items:center;gap:6px;padding-bottom:6px">
        <input type="checkbox" [(ngModel)]="firstOnly"> First trades only
      </label>
    </div>

    @if (msg()) { <p class="note" role="status">{{ msg() }}</p> }
    @if (error()) { <p class="note warn" role="alert">⚠ {{ error() }}</p> }

    @if (run(); as r) {
      <p class="note">
        @if (r.status === 'DONE') { ✓ Saved: {{ r.rows_saved }} traded of {{ r.contracts_seen }} listed {{ r.expiry }} options over {{ r.stocks }} F&amp;O stocks. }
        @else if (r.status === 'FAILED') { <span class="warn">⚠ Not saved yet ({{ r.attempts }} attempt{{ r.attempts === 1 ? '' : 's' }}): {{ r.error }}</span> }
        @else { ⟳ Saving now… }
      </p>
    } @else if (loaded() && !rows().length) {
      <p class="note">Nothing is saved for {{ date() }}. Days are saved after the close on trading days only; weekends and holidays have none.</p>
    }

    <div class="meta">{{ shown().length }} of {{ rows().length }} contracts{{ fStock || fExpiry || fType || q || firstOnly ? ' (filtered)' : '' }} · Volume and OI are in shares; Lots = volume ÷ lot size.</div>

    <div class="wrap">
      <table>
        <thead><tr>
          @for (c of cols; track c.key) {
            <th [class.r]="c.right" (click)="sortBy(c.key)" [title]="c.title || ('Sort by ' + c.label)" [attr.aria-sort]="sort().key === c.key ? (sort().dir === 1 ? 'ascending' : 'descending') : null">
              {{ c.label }}@if (sort().key === c.key) { {{ sort().dir === 1 ? '▲' : '▼' }} }
            </th>
          }
        </tr></thead>
        <tbody>
          @for (r of shown(); track r.stock + r.expiry + r.strike + r.option_type) {
            <tr>
              <td><b>{{ r.stock }}</b></td>
              <td style="max-width:200px;overflow:hidden;text-overflow:ellipsis" [title]="r.company || ''">{{ r.company || '—' }}</td>
              <td>{{ r.expiry }}</td>
              <td class="r">{{ r.strike | number:'1.0-2' }}</td>
              <td><span [class.ce]="r.option_type === 'CE'" [class.pe]="r.option_type === 'PE'">{{ r.option_type === 'CE' ? 'CE · Call' : 'PE · Put' }}</span></td>
              <td class="r">{{ r.premium != null ? (r.premium | number:'1.2-2') : '—' }}</td>
              <td class="r">{{ r.oi != null ? (r.oi | number) : '—' }}</td>
              <td class="r">{{ r.volume | number }}</td>
              <td class="r">{{ r.lots != null ? (r.lots | number:'1.0-1') : '—' }}</td>
              <td class="r">{{ r.lot_size ?? '—' }}</td>
              <td>@if (r.first_trade) { <span class="first">★ First</span> } @else { <span class="meta">Earlier</span> }</td>
              <td style="white-space:nowrap" [title]="r.legs + (r.legs === 1 ? ' contract' : ' contracts') + ' of this stock and expiry traded'">{{ r.strategy || '—' }}@if (r.legs > 1) { <span class="meta"> · {{ r.legs }} legs</span> }</td>
            </tr>
          } @empty {
            <tr><td colspan="12" class="note" style="position:static">{{ loaded() ? (rows().length ? 'No contract matches these filters.' : 'No contracts for this day.') : 'Loading…' }}</td></tr>
          }
        </tbody>
      </table>
    </div>
    <p class="note">★ First: no earlier saved day had a trade in this contract. Only contracts that traded are saved, so a strike missing here did not trade that day. For education only; TradeRakshak is not a SEBI-registered adviser.</p>
  </div>
</div>`
})
export class OptionStrikesComponent implements OnInit {
  readonly cols: Col[] = [
    { key: 'stock', label: 'Stock' }, { key: 'company', label: 'Company' }, { key: 'expiry', label: 'Expiry' },
    { key: 'strike', label: 'Strike', right: true }, { key: 'option_type', label: 'Type' },
    { key: 'premium', label: 'Premium', right: true, title: 'Last traded price at the close' },
    { key: 'oi', label: 'OI', right: true, title: 'Open interest, shares' }, { key: 'volume', label: 'Vol', right: true, title: "The day's traded quantity, shares" },
    { key: 'lots', label: 'Lots', right: true, title: 'Volume ÷ lot size' }, { key: 'lot_size', label: 'Lot', right: true, title: 'Lot size' },
    { key: 'first_trade', label: 'First', title: 'First saved trade in this contract' },
    { key: 'strategy', label: 'Option strategy', title: "The shape this stock's traded calls and puts of one expiry form that day. Shows which contracts traded, not whether they were bought or written." },
  ];
  readonly today = new Date(Date.now() + 330 * 60000).toISOString().slice(0, 10);
  readonly superAdmin: boolean;

  date = signal(this.today);
  dates = signal<{ date: string; rows: number }[]>([]);
  rows = signal<any[]>([]);
  run = signal<any>(null);
  loaded = signal(false); busy = signal(false);
  msg = signal(''); error = signal('');
  sort = signal<{ key: SortKey; dir: 1 | -1 }>({ key: 'stock', dir: 1 });
  fStock = ''; fExpiry = ''; fType = ''; q = ''; firstOnly = false;

  stocks = computed(() => [...new Set(this.rows().map(r => r.stock as string))].sort());
  expiries = computed(() => [...new Set(this.rows().map(r => r.expiry as string))].sort());

  constructor(private api: ApiService, auth: AuthService) { this.superAdmin = auth.isSuperAdmin(); }

  ngOnInit() {
    this.api.get<any>('/option-strikes/daily/dates').subscribe({
      next: r => {
        const d = r.data?.dates || [];
        this.dates.set(d);
        // Open on the newest saved day; today if nothing is saved yet.
        this.pick(d.length ? d[0].date : this.today);
      },
      error: e => { this.error.set(e?.error?.message || 'The saved days could not be loaded.'); this.pick(this.today); }
    });
  }

  hasDate(d: string) { return this.dates().some(x => x.date === d); }

  pick(d: string) {
    if (!d) return;
    this.date.set(d); this.loaded.set(false); this.error.set('');
    this.api.get<any>('/option-strikes/daily', { date: d }).subscribe({
      next: r => {
        const rows = (r.data?.rows || []).map((x: any) => ({
          ...x, strike: Number(x.strike), premium: x.premium == null ? null : Number(x.premium),
          lots: x.lot_size ? Number(x.volume) / Number(x.lot_size) : null }));
        this.rows.set(rows); this.run.set(r.data?.run || null); this.loaded.set(true);
        if (this.fStock && !rows.some((x: any) => x.stock === this.fStock)) this.fStock = '';
        if (this.fExpiry && !rows.some((x: any) => x.expiry === this.fExpiry)) this.fExpiry = '';
      },
      error: e => { this.rows.set([]); this.run.set(null); this.loaded.set(true); this.error.set(e?.error?.message || 'This day could not be loaded.'); }
    });
  }

  shown(): any[] {
    const q = this.q.trim().toUpperCase();
    const { key, dir } = this.sort();
    return this.rows()
      .filter(r => (!this.fStock || r.stock === this.fStock) && (!this.fExpiry || r.expiry === this.fExpiry)
        && (!this.fType || r.option_type === this.fType) && (!this.firstOnly || r.first_trade)
        && (!q || String(r.stock).includes(q) || String(r.strategy || '').toUpperCase().includes(q) || String(r.company || '').toUpperCase().includes(q) || String(r.strike).startsWith(q)))
      .sort((a, b) => {
        const x = a[key], y = b[key];
        if (x == null && y == null) return 0;
        if (x == null) return 1;
        if (y == null) return -1;
        return (typeof x === 'number' && typeof y === 'number' ? x - y : String(x).localeCompare(String(y))) * dir;
      });
  }

  sortBy(key: SortKey) {
    const s = this.sort();
    const numeric = !['stock', 'company', 'expiry', 'option_type', 'strategy'].includes(key);
    this.sort.set(s.key === key ? { key, dir: s.dir === 1 ? -1 : 1 } : { key, dir: numeric ? -1 : 1 });
  }

  runNow() {
    this.busy.set(true); this.msg.set(''); this.error.set('');
    this.api.post<any>('/option-strikes/daily/run', {}).subscribe({
      next: r => { this.busy.set(false); this.msg.set(r.message || 'Saving.'); setTimeout(() => this.ngOnInit(), 60000); },
      error: e => { this.busy.set(false); this.error.set(e?.error?.message || 'It could not be started.'); }
    });
  }
}
