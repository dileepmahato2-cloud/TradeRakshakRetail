import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient, HttpParams } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { environment } from '../../../environments/environment';
import { AccessService } from '../../core/services/access.service';
import { ApiService } from '../../core/services/api.service';
import { DataLagService } from '../../core/services/data-lag.service';
import { QsWorkbenchComponent } from './qs-workbench.component';

interface Column { key: string; label: string; type: string; }
interface Day { date: string; label: string; weekday: string; count: number; state: string; missing: string[]; waiting?: string[]; }
interface Choice { key: string; label: string; }
interface ListSetting { id: number; internal_name: string; public_name: string; non_admin_view: boolean; }

const EMPTY: Record<string, string> = {
  NONE: 'No stocks qualified on this date.', PENDING: 'Scan pending at 3:15 PM.', FAILED: 'The scan did not give a result on this date.',
  HOLIDAY: 'The market is closed on this date.', FUTURE: 'This date has not come yet.', BEFORE: 'Lists were not kept yet on this date.',
};

/** What each list held at 3:15 PM, day by day. The server decides the columns and rows a login may see. */
@Component({
  selector: 'app-qualified-stocks',
  standalone: true,
  imports: [CommonModule, FormsModule, QsWorkbenchComponent],
  styles: [`
    .tabs{display:flex;gap:6px;flex-wrap:wrap}
    .tab{border:1px solid var(--border-strong);border-radius:8px;padding:7px 13px;font-size:13px;font-weight:600;color:var(--text-2);background:var(--surface-raised);white-space:nowrap}
    .tab.on{background:var(--primary-soft);border-color:var(--primary);color:var(--text)}
    .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:flex-end}
    .bar label{font-size:12px;color:var(--text-muted)}
    .bar .input{display:block;margin-top:3px;width:auto;max-width:220px}
    .days{display:flex;gap:8px;overflow-x:auto;padding-bottom:6px}
    .day{flex:0 0 auto;border:1px solid var(--border);border-radius:8px;padding:8px 12px;background:var(--surface-raised);font-size:12.5px;text-align:left;color:var(--text-2)}
    .day b{display:block;font-size:17px;font-variant-numeric:tabular-nums;color:var(--text)}
    .wrap{overflow:auto;max-height:66vh}
    th,td{white-space:nowrap}
    thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:2}
    th.sort{cursor:pointer;user-select:none}
    .r{text-align:right!important;font-variant-numeric:tabular-nums}
    .off{color:var(--text-faint)}
    .up{color:var(--success-text)}.down{color:var(--danger)}
    tr.head td{background:var(--surface-sunken);font-weight:600}
    tr.head button{position:sticky;left:12px;text-align:left}
    .empty{position:sticky;left:12px;display:inline-block}
  `],
  template: `
<div class="p-4 sm:p-6">
  <app-qs-workbench />
  @if (instituteScope()) {
    <div class="card mb-4 text-sm" role="note" style="color:var(--text-2)">
      <b style="color:var(--text)">ⓘ Daily lists at 3:15 PM are not part of institute logins.</b>
      They are made from same-day prices, and institute logins work only with delayed prices. Your own uploaded lists are above.
    </div>
  } @else {
  <h2 class="text-lg font-bold mb-1" style="color:var(--text)">Daily lists at 3:15 PM</h2>
  <div class="flex flex-wrap items-start gap-3 mb-4">
    <p class="text-sm text-slate-400 flex-1 min-w-[240px]">The stocks each list held at 3:15 PM, kept day by day. A stored day never changes. For education only, not a recommendation to buy or sell.</p>
    @if (access.can('qualified_stocks.export')) {
      <div class="flex gap-2">
        <button class="btn-primary text-sm" (click)="download('xlsx')" [disabled]="!!saving() || !total()">{{ saving() === 'xlsx' ? 'Preparing…' : 'Download Excel' }}</button>
        <button class="btn-secondary text-sm" (click)="download('csv')" [disabled]="!!saving() || !total()">{{ saving() === 'csv' ? 'Preparing…' : 'CSV' }}</button>
      </div>
    }
  </div>

  <div class="card mb-4">
    <div class="tabs mb-3">
      @for (r of ranges; track r.key) { <button class="tab" [class.on]="range === r.key" (click)="pick(r.key)">{{ r.label }}</button> }
    </div>
    <form class="bar" (ngSubmit)="load()">
      @if (range === 'custom') {
        <label>From<input type="date" class="input" name="from" [(ngModel)]="from"></label>
        <label>To<input type="date" class="input" name="to" [(ngModel)]="to"></label>
      }
      <label>List<select class="input" name="list" [(ngModel)]="list" (ngModelChange)="load()"><option value="">All lists</option>
        @for (l of lists(); track l.key) { <option [value]="l.key">{{ l.label }}</option> }</select></label>
      @if (admin()) {
        <label>Source<select class="input" name="source" [(ngModel)]="source" (ngModelChange)="load()">
          <option value="">All</option><option value="SYSTEM">Platform</option><option value="USER_LOGIC">User logic</option></select></label>
        @if (owners().length) {
          <label>Owner<select class="input" name="owner" [(ngModel)]="owner" (ngModelChange)="load()"><option value="">All</option>
            @for (o of owners(); track o.id) { <option [value]="o.id">{{ o.name }}</option> }</select></label>
          <label>Owner role<select class="input" name="role" [(ngModel)]="role" (ngModelChange)="load()"><option value="">All</option>
            @for (o of roles(); track o.code) { <option [value]="o.code">{{ o.label }}</option> }</select></label>
          <label>Institute<select class="input" name="institute" [(ngModel)]="institute" (ngModelChange)="load()"><option value="">All</option>
            @for (o of institutes(); track o.id) { <option [value]="o.id">{{ o.name }}</option> }</select></label>
        }
      }
      <label>Search<input class="input" name="search" [(ngModel)]="search" placeholder="Symbol, name or sector"></label>
      <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Show</button>
      @if (access.can('permissions.edit') && settings().length) { <button type="button" class="btn-secondary text-sm" (click)="editing.set(!editing())">What users see</button> }
    </form>
  </div>

  @if (editing()) {
    <div class="card mb-4">
      <p class="text-sm text-slate-400 mb-3">Users see a list under the name you give it here, never the rule behind it.</p>
      <div style="overflow-x:auto"><table class="table-base">
        <thead><tr><th>List</th><th>Name shown to users</th><th>Shown to users</th><th></th></tr></thead>
        <tbody>
          @for (s of settings(); track s.id) {
            <tr><td>{{ s.internal_name }}</td>
              <td><input class="input" style="min-width:200px" maxlength="60" [(ngModel)]="s.public_name" [attr.aria-label]="'Name of ' + s.internal_name"></td>
              <td><input type="checkbox" style="width:17px;height:17px" [(ngModel)]="s.non_admin_view" [attr.aria-label]="'Show ' + s.internal_name"></td>
              <td><button class="btn-secondary text-sm" (click)="saveList(s)" [disabled]="busy()">Save</button></td></tr>
          }
        </tbody>
      </table></div>
    </div>
  }

  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }
  @if (message()) { <div class="card mb-4 text-sm text-green-400" role="status">{{ message() }}</div> }

  @if (days().length) {
    <div class="card mb-4">
      <div class="days">
        <div class="day"><span>Total</span><b>{{ total() }}</b></div>
        @for (d of shown(); track d.date) {
          <button type="button" class="day" (click)="only(d)" [title]="note(d)">
            {{ d.label }} ({{ d.weekday }})<b>{{ d.state === 'OK' ? d.count : d.state === 'NONE' ? 0 : '-' }}</b>
            @if (d.state !== 'OK') { <span class="off">{{ short(d) }}</span> }
            @else if (d.waiting?.length || d.missing.length) { <span class="off">Not all lists</span> }
          </button>
        }
        @if (days().length > shown().length) { <button type="button" class="day" (click)="allDays.set(true)">Show all<b>{{ days().length }}</b>days</button> }
      </div>
      @if (oneDay(); as d) { @if (d.count && note(d)) { <p class="text-sm text-slate-400 mt-2">{{ note(d) }}</p> } }
    </div>
  }

  <div class="card">
    <div class="wrap"><table class="table-base">
      <thead><tr>
        @for (c of columns(); track c.key) {
          <th [class.r]="right(c)" [class.sort]="c.key !== 'date'" [attr.aria-sort]="sort === c.key ? (dir === 'desc' ? 'descending' : 'ascending') : null" (click)="sortBy(c)">
            {{ c.label }}{{ sort === c.key ? (dir === 'desc' ? ' ▼' : ' ▲') : '' }}</th>
        }
      </tr></thead>
      <tbody>
        @for (g of groups(); track g.date) {
          <tr class="head"><td [attr.colspan]="columns().length"><button type="button" (click)="fold(g.date)" [attr.aria-expanded]="!folded().has(g.date)">
            {{ folded().has(g.date) ? '▸' : '▾' }} {{ g.label }}: {{ g.count }} {{ g.count === 1 ? 'stock' : 'stocks' }}</button></td></tr>
          @if (!folded().has(g.date)) {
            @for (r of g.rows; track $index) {
              <tr>@for (c of columns(); track c.key) {
                <td [class.r]="right(c)" [class.up]="c.key === 'change_pct' && r[c.key] > 0" [class.down]="c.key === 'change_pct' && r[c.key] < 0">
                  @if (c.key === 'signal' && r.signal) { <span class="badge" [ngClass]="r.signal === 'SELL' ? 'badge-red' : 'badge-green'">{{ r.signal }}</span> }
                  @else { {{ cell(r, c) }} }
                </td>
              }</tr>
            }
          }
        }
        @if (!rows().length) { <tr><td [attr.colspan]="columns().length || 1"><span class="empty off">{{ emptyText() }}</span></td></tr> }
      </tbody>
    </table></div>
    <div class="bar mt-3" style="align-items:center">
      <span class="text-sm flex-1">{{ total() ? first() + ' to ' + last() + ' of ' + total() : '' }}</span>
      <button class="btn-secondary text-sm" (click)="rowsPage(page() - 1)" [disabled]="busy() || page() === 0">Previous</button>
      <button class="btn-secondary text-sm" (click)="rowsPage(page() + 1)" [disabled]="busy() || last() >= total()">Next</button>
    </div>
  </div>
  }
</div>`
})
export class QualifiedStocksComponent implements OnInit {
  readonly ranges = [
    { key: 'latest', label: 'Latest day' }, { key: 'today', label: 'Today' }, { key: 'yesterday', label: 'Previous trading day' },
    { key: 'week', label: 'Last 7 days' }, { key: 'month', label: 'This month' }, { key: 'all', label: 'All' }, { key: 'custom', label: 'Choose dates' },
  ];
  range = 'latest'; from = ''; to = ''; list = ''; search = ''; sort = ''; dir = '';
  source = ''; owner = ''; role = ''; institute = '';

  columns = signal<Column[]>([]);
  rows = signal<any[]>([]);
  days = signal<Day[]>([]);
  lists = signal<Choice[]>([]);
  settings = signal<ListSetting[]>([]);
  owners = signal<any[]>([]);
  roles = signal<any[]>([]);
  institutes = signal<any[]>([]);
  total = signal(0);
  page = signal(0);
  size = signal(50);
  busy = signal(false);
  saving = signal('');
  editing = signal(false);
  allDays = signal(false);
  error = signal('');
  message = signal('');
  /** Institute scope (decided by the server) gets no 3:15 PM lists; the server refuses them, so the screen does not ask. */
  instituteScope = signal(false);
  folded = signal<Set<string>>(new Set());

  admin = computed(() => this.settings().length > 0);
  shown = computed(() => this.allDays() ? this.days() : this.days().slice(0, 12));
  oneDay = computed(() => this.days().length === 1 ? this.days()[0] : null);
  first = computed(() => this.page() * this.size() + 1);
  last = computed(() => Math.min(this.total(), (this.page() + 1) * this.size()));
  /** The rows of this page by day; the count is the whole day's, also when the day runs over two pages. */
  groups = computed(() => {
    const out: { date: string; label: string; count: number; rows: any[] }[] = [];
    for (const r of this.rows()) {
      let g = out[out.length - 1];
      if (!g || g.date !== r.date) {
        const d = this.days().find(x => x.date === r.date);
        out.push(g = { date: r.date, label: d ? `${d.label} (${d.weekday})` : r.date, count: d?.count ?? 0, rows: [] });
      }
      g.rows.push(r);
    }
    return out;
  });

  /** Answers to an older question are dropped. */
  private asked = 0;

  constructor(public access: AccessService, private api: ApiService, private http: HttpClient, private lag: DataLagService) {}

  async ngOnInit() {
    const info = await this.lag.load();
    if (info?.scope === 'INSTITUTE') { this.instituteScope.set(true); return; }
    this.load();
  }

  private query(): Record<string, string> {
    const q: Record<string, string> = { range: this.range };
    if (this.range === 'custom') { q['from'] = this.from; q['to'] = this.to; }
    const rest: Record<string, string> = { list: this.list, search: this.search.trim(), sort: this.sort, dir: this.dir, source: this.source, owner: this.owner, role: this.role, institute: this.institute };
    for (const [k, v] of Object.entries(rest)) if (v) q[k] = v;
    return q;
  }

  pick(range: string) {
    this.range = range;
    if (range !== 'custom') return this.load();
    const d = this.days();
    if (!this.from && d.length) { this.from = d[d.length - 1].date; this.to = d[0].date; }
  }

  only(d: Day) { this.range = 'custom'; this.from = this.to = d.date; this.load(); }

  load() {
    if (this.range === 'custom' && !this.from) return this.error.set('Please choose a From date.');
    const n = ++this.asked;
    this.error.set(''); this.message.set(''); this.allDays.set(false); this.folded.set(new Set());
    this.api.get<any>('/qualified-stocks/summary', this.query()).subscribe({
      next: r => {
        if (n !== this.asked) return;
        const d = r.data || {};
        this.days.set(d.days || []); this.lists.set(d.lists || []); this.settings.set(d.settings || []);
        this.owners.set(d.owners || []); this.roles.set(d.roles || []); this.institutes.set(d.institutes || []);
      },
      error: e => this.fail(n, e)
    });
    this.rowsPage(0, n);
  }

  rowsPage(page: number, n = ++this.asked) {
    this.busy.set(true);
    this.api.get<any>('/qualified-stocks', { ...this.query(), page }).subscribe({
      next: r => {
        if (n !== this.asked) return;
        const d = r.data || {};
        this.columns.set(d.columns || []); this.rows.set(d.rows || []); this.total.set(d.total || 0); this.size.set(d.page_size || 50);
        this.page.set(page); this.busy.set(false);
      },
      error: e => this.fail(n, e)
    });
  }

  private fail(n: number, e: any) {
    if (n !== this.asked) return;
    this.busy.set(false); this.rows.set([]); this.days.set([]); this.total.set(0);
    this.error.set(e.error?.message || 'The server did not answer. Try again.');
  }

  sortBy(c: Column) {
    if (c.key === 'date') return;
    if (this.sort === c.key) { if (this.dir === 'desc') { this.sort = ''; this.dir = ''; } else this.dir = 'desc'; }
    else { this.sort = c.key; this.dir = ''; }
    this.rowsPage(0);
  }

  fold(date: string) { const s = new Set(this.folded()); if (!s.delete(date)) s.add(date); this.folded.set(s); }

  right(c: Column): boolean { return c.type === 'number' || c.type === 'whole'; }

  cell(r: any, c: Column): string {
    const v = r[c.key];
    if (v === null || v === undefined || v === '') return '-';
    if (c.type === 'date') return this.days().find(d => d.date === v)?.label || v;
    if (c.type === 'whole') return Number(v).toLocaleString('en-IN', { maximumFractionDigits: 0 });
    if (c.type === 'number') return (c.key === 'change_pct' && v > 0 ? '+' : '') + Number(v).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
    return String(v);
  }

  short(d: Day): string { return ({ NONE: 'None qualified', PENDING: 'Pending 3:15 PM', FAILED: 'No result', HOLIDAY: 'Closed', FUTURE: 'Future date', BEFORE: 'Not kept yet' } as Record<string, string>)[d.state] || ''; }

  note(d: Day): string {
    const parts = [EMPTY[d.state] || ''];
    if (d.waiting?.length) parts.push('Still pending: ' + d.waiting.join(', ') + '.');
    if (d.missing.length) parts.push('Not available: ' + d.missing.join('; ') + '.');
    return parts.filter(Boolean).join(' ');
  }

  emptyText(): string {
    if (this.busy()) return 'Loading...';
    const d = this.oneDay();
    if (d && d.state === 'NONE' && (this.search.trim() || this.source || this.owner || this.role || this.institute)) return 'No stock matches this choice.';
    return d ? this.note(d) || 'No stock matches this choice.' : 'No stocks for these dates.';
  }

  saveList(s: ListSetting) {
    this.error.set(''); this.message.set('');
    this.api.put<any>(`/qualified-stocks/lists/${s.id}`, { publicName: s.public_name, visible: s.non_admin_view }).subscribe({
      next: () => this.message.set(`${s.internal_name}: saved. Users ${s.non_admin_view ? 'see it as "' + s.public_name + '"' : 'do not see it'}.`),
      error: e => this.error.set(e.error?.message || 'Not saved. Try again.')
    });
  }

  download(format: string) {
    this.saving.set(format); this.error.set('');
    const params = new HttpParams({ fromObject: { ...this.query(), format } });
    this.http.get(`${environment.apiUrl}/qualified-stocks/export`, { params, responseType: 'blob', observe: 'response' }).subscribe({
      next: r => {
        this.saving.set('');
        const name = /filename="?([^";]+)/.exec(r.headers.get('Content-Disposition') || '')?.[1] || `qualified_stocks.${format}`;
        const url = URL.createObjectURL(r.body!), a = document.createElement('a');
        a.href = url; a.download = name; a.click();
        setTimeout(() => URL.revokeObjectURL(url), 10_000);
      },
      error: async e => {
        this.saving.set('');
        let text = 'The download did not finish. Nothing was saved; please try again.';
        try { text = JSON.parse(await e.error.text()).message || text; } catch { /* no answer to read */ }
        this.error.set(text);
      }
    });
  }
}
