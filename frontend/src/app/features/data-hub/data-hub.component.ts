import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { ApiService } from '../../core/services/api.service';
import { PopBoxService } from '../../core/services/pop-box.service';
import { environment } from '../../../environments/environment';

type Tab = 'upload' | 'quarantine' | 'tables' | 'cleanup';

/**
 * Market Data Hub (design v5, section 9): upload with templates (check, preview, commit, roll back), quarantine,
 * a table viewer at 10 rows a page, and cleanup that needs a second person's approval. Long work shows in the
 * pop box. Every rule is enforced by the server; this screen explains.
 */
@Component({
  selector: 'app-data-hub',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .tabs{display:flex;gap:6px;overflow-x:auto;border-bottom:1px solid var(--border)}
    .tabs button{padding:8px 12px;font-size:13px;font-weight:600;color:var(--text-muted);border-bottom:2px solid transparent;white-space:nowrap;background:none}
    .tabs button[aria-selected=true]{color:var(--text);border-bottom-color:var(--gold, #c9a227)}
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse}
    th,td{white-space:nowrap;font-size:12.5px;padding:6px 10px;border-bottom:1px solid var(--border);text-align:left}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken)}
    td.r,th.r{text-align:right}
    .field{display:block;font-size:12px;color:var(--text-muted);margin-bottom:4px}
    .muted{color:var(--text-muted)}
    .pager{display:flex;gap:8px;align-items:center;justify-content:flex-end;padding:8px 0;font-size:12px}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Market Data Hub</h1>
    <p class="text-sm text-slate-400 mt-1 max-w-3xl">Load data from files with a checked template, see what each row will do before it is written, and undo a whole upload. Rows that fail a check wait in quarantine. Deleting stored data needs a second person.</p>
  </div>
  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up" role="status" style="white-space:normal">{{ message() }}</p> }

  <div class="tabs" role="tablist">
    @for (t of tabs; track t.key) { <button role="tab" [attr.aria-selected]="tab() === t.key" (click)="go(t.key)">{{ t.label }}</button> }
  </div>

  @if (d(); as o) {
    @switch (tab()) {
      @case ('upload') {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Upload</span></div>
          <div class="tcard-body space-y-3">
            @for (t of o.templates; track t.code) {
              <div class="text-sm"><b>{{ t.label }}</b> — columns {{ t.columns.join(', ') }}. <span class="muted">{{ t.note }}</span>
                <a class="underline ml-1" [href]="templateUrl(t.code)" (click)="downloadTemplate($event, t.code)">Download template</a></div>
            }
            @if (o.can_create) {
              <div class="flex flex-wrap gap-2 items-end">
                <div><label class="field" for="tpl">Template</label>
                  <select id="tpl" class="input" [(ngModel)]="templateCode">@for (t of o.templates; track t.code) { <option [value]="t.code">{{ t.label }}</option> }</select></div>
                <div><label class="field" for="file">CSV file</label><input id="file" type="file" accept=".csv,text/csv" class="input" (change)="file = $any($event.target).files?.[0] || null"></div>
                <button class="btn-primary text-sm" (click)="upload()" [disabled]="busy() || !file">Check file</button>
              </div>
            } @else { <p class="text-xs muted">Uploading needs Market Data Hub — create.</p> }
          </div></section>

        @if (pv(); as p) {
          <section class="tcard"><div class="tcard-head"><span class="tcard-title">Preview — upload #{{ p.id }} ({{ p.file_name }})</span>
            <span class="mk" [ngClass]="p.status === 'STAGED' ? 'mk-warn' : p.status === 'COMMITTED' ? 'mk-up' : 'mk-off'">{{ p.status }}</span></div>
            <div class="tcard-body space-y-3">
              <p class="text-sm">{{ p.rows_ok }} rows pass, {{ p.rows_bad }} need fixing (moved to quarantine). {{ p.header_note }}</p>
              <div class="wrap"><table><thead><tr><th>Row</th><th>Date</th><th>Category</th><th class="r">Purchase</th><th class="r">Sales</th><th class="r">Net</th><th>Result</th></tr></thead>
                <tbody>@for (r of p.rows; track r.row) {
                  <tr><td>{{ r.row }}</td><td>{{ r.data.trade_date }}</td><td>{{ r.data.category }}</td><td class="r">{{ r.data.gross_purchase | number:'1.2-2' }}</td>
                      <td class="r">{{ r.data.gross_sales | number:'1.2-2' }}</td><td class="r">{{ r.data.net != null ? (r.data.net | number:'1.2-2') : '–' }}</td><td class="text-xs">{{ r.action === 'null' ? 'will be written' : r.action }}</td></tr>
                } @empty { <tr><td colspan="7" class="muted">No row passed.</td></tr> }</tbody></table></div>
              @if (p.problems.length) {
                <div class="wrap"><table><thead><tr><th>Row</th><th>Problem</th><th>As uploaded</th></tr></thead>
                  <tbody>@for (q of p.problems; track q.row) { <tr><td>{{ q.row }}</td><td style="white-space:normal">⚠ {{ q.problem }}</td><td class="text-xs">{{ raw(q.raw) }}</td></tr> }</tbody></table></div>
              }
              @if (p.status === 'STAGED' && o.can_create) {
                <div class="flex gap-2"><button class="btn-primary text-sm" (click)="commit(p.id)" [disabled]="busy() || !p.rows_ok">Commit {{ p.rows_ok }} rows</button>
                  <button class="btn-secondary text-sm" (click)="discard(p.id)" [disabled]="busy()">Discard</button></div>
              }
            </div></section>
        }

        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Uploads</span></div>
          <div class="tcard-body wrap"><table><thead><tr><th>#</th><th>File</th><th>Status</th><th class="r">Rows</th><th class="r">Pass</th><th class="r">Quarantine</th><th>By</th><th>When</th><th></th></tr></thead>
            <tbody>@for (b of o.batches; track b.id) {
              <tr><td>{{ b.id }}</td><td>{{ b.file_name }}</td><td><span class="mk" [ngClass]="statusCls(b.status)">{{ b.status }}</span></td><td class="r">{{ b.rows_total }}</td><td class="r">{{ b.rows_ok }}</td><td class="r">{{ b.rows_bad }}</td>
                <td class="text-xs">{{ b.created_by }}</td><td class="text-xs">{{ b.created_at | date:'d MMM, HH:mm' }}</td>
                <td><div class="flex gap-1"><button class="btn-secondary text-xs" (click)="open(b.id)">Open</button>
                  @if (b.status === 'COMMITTED' && o.can_delete) { <button class="btn-secondary text-xs" (click)="rollback(b.id)" [disabled]="busy()">Roll back</button> }</div></td></tr>
            } @empty { <tr><td colspan="9" class="muted">No uploads yet.</td></tr> }</tbody></table></div></section>
      }

      @case ('quarantine') {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Quarantine — {{ q()?.total ?? 0 }} open</span></div>
          <div class="tcard-body wrap">
            <table><thead><tr><th>#</th><th>Upload</th><th>Row</th><th>Problem</th><th>As uploaded</th><th></th></tr></thead>
              <tbody>@for (r of q()?.rows || []; track r.id) {
                <tr><td>{{ r.id }}</td><td>#{{ r.batch_id }}</td><td>{{ r.row_number }}</td><td style="white-space:normal;min-width:14rem">⚠ {{ r.problem }}</td><td class="text-xs">{{ raw(r.raw) }}</td>
                  <td>@if (o.can_create) { <div class="flex gap-1"><button class="btn-secondary text-xs" (click)="fix(r)">Fix</button><button class="btn-secondary text-xs" (click)="drop(r)">Discard</button></div> }</td></tr>
              } @empty { <tr><td colspan="6" class="muted">Nothing waiting.</td></tr> }</tbody></table>
            <div class="pager"><button class="btn-secondary text-xs" [disabled]="qPage <= 1" (click)="loadQ(qPage - 1)">‹ Previous</button>
              <span>Page {{ qPage }} of {{ pages(q()?.total) }}</span>
              <button class="btn-secondary text-xs" [disabled]="qPage >= pages(q()?.total)" (click)="loadQ(qPage + 1)">Next ›</button></div>
          </div></section>
      }

      @case ('tables') {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Table viewer</span></div>
          <div class="tcard-body space-y-3">
            <div class="flex flex-wrap gap-2 items-end"><div><label class="field" for="tb">Table</label>
              <select id="tb" class="input" [(ngModel)]="table" (ngModelChange)="loadT(1)">
                @for (t of o.tables; track t.table) { <option [value]="t.table">{{ t.table }}{{ t.approx_rows != null ? ' (~' + t.approx_rows + ')' : '' }}</option> }
              </select></div>
              <span class="text-xs muted">10 rows a page. Columns holding secrets are never shown.</span></div>
            @if (t(); as tv) {
              @if (!tv.exists) { <p class="text-sm muted">This table does not exist on this installation.</p> }
              @else {
                <div class="wrap"><table><thead><tr>@for (c of tv.columns; track c) { <th>{{ c }}</th> }</tr></thead>
                  <tbody>@for (r of tv.rows; track $index) { <tr>@for (c of tv.columns; track c) { <td>{{ cell(r[c]) }}</td> }</tr> }
                    @empty { <tr><td [attr.colspan]="tv.columns.length" class="muted">No rows.</td></tr> }</tbody></table></div>
                <div class="pager"><button class="btn-secondary text-xs" [disabled]="tv.page <= 1" (click)="loadT(tv.page - 1)">‹ Previous</button>
                  <span>Page {{ tv.page }} of {{ pages(tv.total) }} · {{ tv.total }} rows</span>
                  <button class="btn-secondary text-xs" [disabled]="tv.page >= pages(tv.total)" (click)="loadT(tv.page + 1)">Next ›</button></div>
              }
            }
          </div></section>
      }

      @case ('cleanup') {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Cleanup with preview</span></div>
          <div class="tcard-body space-y-3">
            @if (o.can_delete) {
              <div class="flex flex-wrap gap-2 items-end">
                <div><label class="field" for="ct">Data</label><select id="ct" class="input" [(ngModel)]="cTarget"><option value="institutional_activity">FII / DII figures</option></select></div>
                <div><label class="field" for="cf">From</label><input id="cf" type="date" class="input" [(ngModel)]="cFrom"></div>
                <div><label class="field" for="cto">To</label><input id="cto" type="date" class="input" [(ngModel)]="cTo"></div>
                <button class="btn-secondary text-sm" (click)="previewCleanup()" [disabled]="busy() || !cFrom || !cTo">Preview</button>
              </div>
              @if (cp(); as c) {
                <p class="text-sm">{{ c.rows }} rows from {{ c.from }} to {{ c.to }} would be deleted.</p>
                <div><label class="field" for="cr">Reason (kept with the request)</label><textarea id="cr" class="input w-full" rows="2" [(ngModel)]="cReason"></textarea></div>
                <button class="btn-primary text-sm" (click)="requestCleanup()" [disabled]="busy() || !c.rows || cReason.trim().length < 5">Ask for approval</button>
              }
            } @else { <p class="text-xs muted">Asking for a cleanup needs Market Data Hub — delete.</p> }
          </div></section>
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Requests</span></div>
          <div class="tcard-body wrap"><table><thead><tr><th>#</th><th>What</th><th>Range</th><th class="r">Rows</th><th>Reason</th><th>Asked by</th><th>Status</th><th></th></tr></thead>
            <tbody>@for (r of o.requests; track r.id) {
              <tr><td>{{ r.id }}</td><td>{{ r.action }} · {{ r.target }}</td><td class="text-xs">{{ r.params.from }} → {{ r.params.to }}</td><td class="r">{{ r.preview?.rows }}</td>
                <td class="text-xs" style="white-space:normal;min-width:10rem">{{ r.reason }}</td><td class="text-xs">{{ r.requested_by }}</td>
                <td><span class="mk" [ngClass]="statusCls(r.status)">{{ r.status }}</span>@if (r.result) { <div class="text-xs muted">{{ r.result }}</div> }</td>
                <td>@if (r.status === 'PENDING') {
                  @if (r.requested_by_id === o.me) { <button class="btn-secondary text-xs" (click)="cancel(r.id)">Cancel</button> }
                  @else if (o.can_approve) { <div class="flex gap-1"><button class="btn-primary text-xs" (click)="decide(r, true)">Approve</button><button class="btn-secondary text-xs" (click)="decide(r, false)">Reject</button></div> }
                  @else { <span class="text-xs muted">Waiting for a second person</span> }
                }</td></tr>
            } @empty { <tr><td colspan="8" class="muted">No requests.</td></tr> }</tbody></table></div></section>
      }
    }
  } @else if (!error()) { <p class="text-sm muted">Loading…</p> }
</div>
  `,
})
export class DataHubComponent implements OnInit {
  readonly tabs: { key: Tab; label: string }[] = [
    { key: 'upload', label: 'Upload' }, { key: 'quarantine', label: 'Quarantine' }, { key: 'tables', label: 'Tables' }, { key: 'cleanup', label: 'Cleanup & approvals' }];
  readonly tab = signal<Tab>('upload');
  readonly d = signal<any>(null);
  readonly pv = signal<any>(null);
  readonly q = signal<any>(null);
  readonly t = signal<any>(null);
  readonly cp = signal<any>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly message = signal('');
  templateCode = 'FII_DII_CASH'; file: File | null = null; qPage = 1; table = 'institutional_activity';
  cTarget = 'institutional_activity'; cFrom = ''; cTo = ''; cReason = '';

  constructor(private api: ApiService, private pop: PopBoxService, private http: HttpClient) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    this.api.get<any>('/data-hub').subscribe({ next: r => this.d.set(r.data), error: e => this.error.set(e.error?.message || 'Could not load the Data Hub.') });
  }

  go(t: Tab): void {
    this.tab.set(t); this.error.set(''); this.message.set('');
    if (t === 'quarantine') this.loadQ(1);
    if (t === 'tables' && !this.t()) this.loadT(1);
  }

  pages(total: number | undefined): number { return Math.max(1, Math.ceil((total || 0) / 10)); }
  raw(r: any): string { return r ? Object.entries(r).map(([k, v]) => `${k}=${v}`).join(' · ') : ''; }
  cell(v: any): string { return v == null ? '–' : typeof v === 'object' ? JSON.stringify(v) : String(v); }
  statusCls(s: string): string { return ['COMMITTED', 'DONE', 'APPROVED'].includes(s) ? 'mk-up' : ['STAGED', 'PENDING'].includes(s) ? 'mk-warn' : ['FAILED', 'REJECTED'].includes(s) ? 'mk-down' : 'mk-off'; }
  templateUrl(code: string): string { return `${environment.apiUrl}/data-hub/templates/${code}`; }

  /** The template needs the sign-in header, so it is fetched and saved rather than opened as a plain link. */
  downloadTemplate(ev: Event, code: string): void {
    ev.preventDefault();
    this.http.get(this.templateUrl(code), { responseType: 'text' }).subscribe({
      next: text => {
        const a = document.createElement('a');
        a.href = URL.createObjectURL(new Blob([text], { type: 'text/csv' }));
        a.download = `${code}-template.csv`; a.click(); URL.revokeObjectURL(a.href);
      },
      error: () => this.error.set('Could not download the template.'),
    });
  }

  private job(id: string, name: string, status: 'RUNNING' | 'DONE' | 'FAILED', percent: number | null): void {
    this.pop.upsert({ id, name, status, percent });
  }

  private run(o: any, name: string, done?: (r: any) => void): void {
    const id = 'hub-' + Date.now();
    this.busy.set(true); this.error.set(''); this.message.set('');
    this.job(id, name, 'RUNNING', null);
    o.subscribe({
      next: (r: any) => { this.busy.set(false); this.job(id, name, 'DONE', 100); this.message.set(r.message || 'Done.'); done?.(r); this.load(); },
      error: (e: any) => { this.busy.set(false); this.job(id, name, 'FAILED', null); this.error.set(e.error?.message || 'That was refused.'); },
    });
  }

  upload(): void {
    if (!this.file) return;
    const fd = new FormData(); fd.append('template', this.templateCode); fd.append('file', this.file);
    this.run(this.api.upload('/data-hub/uploads', fd), 'Checking ' + this.file.name, r => this.pv.set(r.data));
  }
  open(id: number): void { this.api.get<any>(`/data-hub/uploads/${id}`).subscribe({ next: r => this.pv.set(r.data), error: e => this.error.set(e.error?.message || 'Could not open it.') }); }
  commit(id: number): void { this.run(this.api.post(`/data-hub/uploads/${id}/commit`, {}), 'Writing upload #' + id, () => this.open(id)); }
  discard(id: number): void { this.run(this.api.post(`/data-hub/uploads/${id}/discard`, {}), 'Discarding upload #' + id, () => this.open(id)); }
  rollback(id: number): void {
    if (!confirm(`Roll back upload #${id}? Rows it added are removed and rows it changed get their earlier figures back.`)) return;
    this.run(this.api.post(`/data-hub/uploads/${id}/rollback`, {}), 'Rolling back upload #' + id, () => this.open(id));
  }

  loadQ(p: number): void {
    this.qPage = p;
    this.api.get<any>('/data-hub/quarantine', { page: p }).subscribe({ next: r => this.q.set(r.data), error: e => this.error.set(e.error?.message || 'Could not load quarantine.') });
  }
  drop(r: any): void { this.run(this.api.post(`/data-hub/quarantine/${r.id}`, { action: 'DISCARD' }), 'Discarding row', () => this.loadQ(this.qPage)); }
  fix(r: any): void {
    const raw = r.raw || {};
    const fixed: Record<string, string> = {};
    for (const k of ['trade_date', 'category', 'gross_purchase', 'gross_sales', 'net']) {
      const v = prompt(`${k} (row ${r.row_number})`, raw[k] ?? '');
      if (v === null) return;
      fixed[k] = v;
    }
    this.run(this.api.post(`/data-hub/quarantine/${r.id}`, { action: 'FIX', fixed }), 'Fixing row', res => { this.loadQ(this.qPage); if (res.data?.batch_id) { this.tab.set('upload'); this.open(res.data.batch_id); } });
  }

  loadT(p: number): void {
    this.api.get<any>(`/data-hub/tables/${this.table}`, { page: p }).subscribe({ next: r => this.t.set(r.data), error: e => this.error.set(e.error?.message || 'Could not load the table.') });
  }

  previewCleanup(): void {
    this.api.get<any>('/data-hub/cleanup/preview', { target: this.cTarget, from: this.cFrom, to: this.cTo }).subscribe({
      next: r => this.cp.set(r.data), error: e => this.error.set(e.error?.message || 'Could not preview.') });
  }
  requestCleanup(): void {
    this.run(this.api.post('/data-hub/requests', { target: this.cTarget, from: this.cFrom, to: this.cTo, reason: this.cReason.trim() }), 'Cleanup request', () => { this.cp.set(null); this.cReason = ''; });
  }
  decide(r: any, approve: boolean): void {
    const note = prompt(approve ? `Approve deleting ${r.preview?.rows} rows? Optional note:` : 'Why reject?', '');
    if (note === null) return;
    this.run(this.api.post(`/data-hub/requests/${r.id}/decide`, { approve, note }), approve ? 'Running cleanup #' + r.id : 'Rejecting #' + r.id);
  }
  cancel(id: number): void { this.run(this.api.post(`/data-hub/requests/${id}/cancel`, {}), 'Cancelling #' + id); }
}
