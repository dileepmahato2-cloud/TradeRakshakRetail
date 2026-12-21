import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { ApiService } from '../../core/services/api.service';
import { PopBoxService } from '../../core/services/pop-box.service';
import { environment } from '../../../environments/environment';

type Tab = 'upload' | 'quarantine' | 'tables' | 'backup' | 'cleanup';

/**
 * Market Data Hub (design v5, section 9): upload with templates (check, preview, commit, roll back), quarantine,
 * a table viewer at 10 rows a page, backup / restore / archive-and-clear, and cleanup that needs a second person's approval. Long work shows in the
 * pop box. Every rule is enforced by the server; this screen explains.
 */
@Component({
  selector: 'app-data-hub',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .tabs{display:flex;gap:6px;overflow-x:auto;border-bottom:1px solid var(--border)}
    .tabs button{padding:8px 12px;font-size:13px;font-weight:600;color:var(--text-muted);border-bottom:2px solid transparent;white-space:nowrap;background:none}
    .tabs button[aria-selected=true]{color:var(--text);border-bottom-color:var(--gold, var(--bd-c9a227, #c9a227))}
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

      @case ('backup') {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Back up a range</span></div>
          <div class="tcard-body space-y-3">
            <p class="text-xs muted">The backup is a file on the server ({{ b()?.folder }}), encrypted with this installation's key, with a manifest of rows, dates and SHA-256.
              It is read back after writing and shows ✓ Verified only when the checksum and row count match.</p>
            <div class="flex flex-wrap gap-2 items-end">
              <div><label class="field" for="bt">Data</label>
                <select id="bt" class="input" [(ngModel)]="bTable" (change)="bp.set(null)">@for (t of b()?.targets || []; track t.table) { <option [value]="t.table">{{ t.label }}</option> }</select></div>
              <div><label class="field" for="bf">From</label><input id="bf" type="date" class="input" [(ngModel)]="bFrom" (change)="bp.set(null)"></div>
              <div><label class="field" for="bto">To</label><input id="bto" type="date" class="input" [(ngModel)]="bTo" (change)="bp.set(null)"></div>
              @if (isCandles()) {
                <div><label class="field" for="bs">Symbol (optional)</label><input id="bs" class="input" style="max-width:9rem" [(ngModel)]="bSymbol" (change)="bp.set(null)"></div>
                <div><label class="field" for="bseg">Segment (optional)</label><input id="bseg" class="input" style="max-width:8rem" placeholder="NSE_EQ" [(ngModel)]="bSegment" (change)="bp.set(null)"></div>
                <div><label class="field" for="btf">Timeframe (optional)</label>
                  <select id="btf" class="input" [(ngModel)]="bTimeframe" (change)="bp.set(null)"><option value="">All</option><option value="DAILY">Daily</option><option value="INTRADAY">Intraday</option></select></div>
              }
              <button class="btn-secondary text-sm" (click)="previewBackup()" [disabled]="busy() || !bFrom || !bTo">Count rows</button>
            </div>
            @if (bp(); as p) {
              <p class="text-sm">{{ p.rows | number }} rows in that range.</p>
              <div class="flex flex-wrap gap-2">
                @if (o.can_create) { <button class="btn-primary text-sm" (click)="startBackup()" [disabled]="busy() || !p.rows">Back up now</button> }
                @if (o.can_delete) {
                  <input class="input" style="min-width:16rem" placeholder="Reason, to archive and clear" [(ngModel)]="aReason" aria-label="Reason to archive and clear">
                  <button class="btn-danger text-sm" (click)="requestArchive()" [disabled]="busy() || !p.rows || aReason.trim().length < 5">Ask to archive and clear</button>
                }
              </div>
              @if (o.can_delete) { <p class="text-xs muted">Archive and clear: after a second person approves, a fresh backup is taken and verified, and only then are these rows deleted from the database. If anything changes meanwhile, nothing is deleted.</p> }
            }
          </div></section>
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">Backups</span>
            <button class="btn-secondary text-xs" (click)="loadB()">↻ Refresh</button></div>
          <div class="tcard-body wrap"><table><thead><tr><th>#</th><th>Data</th><th>Range</th><th class="r">Rows</th><th>Size</th><th>Status</th><th>By</th><th>When</th><th>SHA-256</th><th></th></tr></thead>
            <tbody>@for (x of b()?.backups || []; track x.id) {
              <tr><td>{{ x.id }}</td><td>{{ label(x.target) }}@if (x.reason === 'ARCHIVE') { <div class="text-xs muted">for archive #{{ x.request_id }}</div> }</td>
                <td class="text-xs">{{ x.scope.from }} → {{ x.scope.to }}@if (x.scope.symbol) { · {{ x.scope.symbol }} }@if (x.scope.segment) { · {{ x.scope.segment }} }@if (x.scope.timeframe) { · {{ x.scope.timeframe }} }</td>
                <td class="r">{{ x.rows ?? '–' }}</td><td class="text-xs">{{ size(x.bytes) }}</td>
                <td><span class="mk" [ngClass]="x.status === 'VERIFIED' ? 'mk-up' : x.status === 'FAILED' ? 'mk-down' : 'mk-warn'">{{ x.status === 'VERIFIED' ? '✓ Verified' : x.status === 'FAILED' ? '✗ Failed' : '⏳ Running' }}</span>
                  @if (x.cleared_at) { <div class="text-xs muted">rows cleared from the database</div> }
                  @if (x.error) { <div class="text-xs muted" style="white-space:normal;max-width:16rem">{{ x.error }}</div> }</td>
                <td class="text-xs">{{ x.created_by_name }}</td><td class="text-xs">{{ x.created_at | date:'d MMM y, HH:mm' }}</td>
                <td class="text-xs" [title]="x.sha256 || ''">{{ x.sha256 ? x.sha256.slice(0, 12) + '…' : '–' }}</td>
                <td>@if (x.status !== 'RUNNING') { <div class="flex gap-1">
                  @if (o.can_create) { <button class="btn-secondary text-xs" (click)="verify(x.id)">Verify again</button> }
                  @if (o.can_create && x.status === 'VERIFIED') { <button class="btn-secondary text-xs" (click)="download(x.id)">Download CSV</button> }
                  @if (o.can_delete && x.status === 'VERIFIED') { <button class="btn-secondary text-xs" (click)="restore(x)">Restore…</button> }
                </div> }</td></tr>
            } @empty { <tr><td colspan="10" class="muted">No backups yet.</td></tr> }</tbody></table></div></section>
        @if (rd(); as r) {
          <section class="tcard"><div class="tcard-head"><span class="tcard-title">Restore backup #{{ r.backup_id }} — dry run</span></div>
            <div class="tcard-body space-y-2 text-sm">
              <div class="flex gap-3 items-center"><label><input type="radio" name="rm" value="MERGE" [(ngModel)]="rMode" (change)="restore({ id: r.backup_id })"> Merge</label>
                <label><input type="radio" name="rm" value="REPLACE" [(ngModel)]="rMode" (change)="restore({ id: r.backup_id })"> Replace</label></div>
              <p>{{ r.rows_in_backup | number }} rows in the backup · {{ r.rows_in_database_now | number }} rows in that range now
                @if (r.will_delete_first) { · <b>⚠ {{ r.will_delete_first | number }} will be deleted first</b> }</p>
              <p class="text-xs muted">{{ r.note }}</p>
              <div class="flex flex-wrap gap-2"><input class="input" style="min-width:16rem" placeholder="Reason" [(ngModel)]="rReason" aria-label="Restore reason">
                <button class="btn-primary text-sm" (click)="requestRestore(r.backup_id)" [disabled]="busy() || rReason.trim().length < 5">Ask for approval</button>
                <button class="btn-secondary text-sm" (click)="rd.set(null)">Close</button></div>
            </div></section>
        }
        <p class="text-xs muted">Restore and archive-and-clear requests wait under Cleanup & approvals for a second person.</p>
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
              <tr><td>{{ r.id }}</td><td>{{ r.action }} · {{ r.target }}</td><td class="text-xs">@if (r.action === 'RESTORE') { backup #{{ r.params.backup_id }} · {{ r.params.mode }} } @else { {{ r.params.from }} → {{ r.params.to }} }</td><td class="r">{{ r.preview?.rows ?? r.preview?.rows_in_backup }}</td>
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
    { key: 'upload', label: 'Upload' }, { key: 'quarantine', label: 'Quarantine' }, { key: 'tables', label: 'Tables' }, { key: 'backup', label: 'Backup & restore' }, { key: 'cleanup', label: 'Cleanup & approvals' }];
  readonly tab = signal<Tab>('upload');
  readonly d = signal<any>(null);
  readonly pv = signal<any>(null);
  readonly q = signal<any>(null);
  readonly t = signal<any>(null);
  readonly cp = signal<any>(null);
  readonly b = signal<any>(null);
  readonly bp = signal<any>(null);
  readonly rd = signal<any>(null);
  bTable = 'broker_market_candles'; bFrom = ''; bTo = ''; bSymbol = ''; bSegment = ''; bTimeframe = ''; aReason = ''; rMode = 'MERGE'; rReason = '';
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
    if (t === 'backup') this.loadB();
  }

  loadB(): void { this.api.get<any>('/data-hub/backups').subscribe({ next: r => this.b.set(r.data), error: e => this.error.set(e.error?.message || 'Could not load backups.') }); }
  isCandles(): boolean { return !!(this.b()?.targets || []).find((t: any) => t.table === this.bTable)?.candles; }
  label(table: string): string { return (this.b()?.targets || []).find((t: any) => t.table === table)?.label || table; }
  size(n: number | null): string { return n == null ? '–' : n > 1048576 ? (n / 1048576).toFixed(1) + ' MB' : Math.max(1, Math.round(n / 1024)) + ' KB'; }
  private scope(): any {
    const s: any = { table: this.bTable, from: this.bFrom, to: this.bTo };
    if (this.isCandles()) { s.symbol = this.bSymbol.trim(); s.segment = this.bSegment.trim(); s.timeframe = this.bTimeframe; }
    return s;
  }
  previewBackup(): void {
    this.error.set('');
    this.api.post<any>('/data-hub/backups/preview', this.scope()).subscribe({ next: r => this.bp.set(r.data), error: e => this.error.set(e.error?.message || 'Could not count.') });
  }
  startBackup(): void {
    this.run(this.api.post('/data-hub/backups', this.scope()), 'Starting backup', () => { this.loadB(); this.poll(0); });
  }
  /** Re-reads the list while a backup runs, up to about two minutes; Refresh does it by hand after that. */
  private poll(n: number): void {
    setTimeout(() => this.api.get<any>('/data-hub/backups').subscribe(r => {
      this.b.set(r.data);
      if (n < 24 && (r.data?.backups || []).some((x: any) => x.status === 'RUNNING')) this.poll(n + 1);
    }), 5000);
  }
  requestArchive(): void {
    const p = this.bp();
    if (!p || !confirm(`Ask to archive and clear ${p.rows} rows? A second person must approve; a verified backup is taken before anything is deleted.`)) return;
    this.run(this.api.post('/data-hub/archive-clear', { ...this.scope(), reason: this.aReason.trim() }), 'Archive request', () => { this.aReason = ''; this.bp.set(null); });
  }
  verify(id: number): void { this.run(this.api.post(`/data-hub/backups/${id}/verify`, {}), 'Verifying backup #' + id, () => this.loadB()); }
  download(id: number): void {
    this.http.get(`${environment.apiUrl}/data-hub/backups/${id}/download`, { responseType: 'blob' }).subscribe({
      next: blob => { const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = `backup-${id}.csv.gz`; a.click(); URL.revokeObjectURL(a.href); },
      error: () => this.error.set('Could not download that backup.'),
    });
  }
  restore(x: any): void {
    this.api.post<any>(`/data-hub/backups/${x.id}/restore-preview`, { mode: this.rMode }).subscribe({ next: r => this.rd.set(r.data), error: e => this.error.set(e.error?.message || 'Could not prepare the restore.') });
  }
  requestRestore(id: number): void {
    this.run(this.api.post(`/data-hub/backups/${id}/restore`, { mode: this.rMode, reason: this.rReason.trim() }), 'Restore request #' + id, () => { this.rd.set(null); this.rReason = ''; });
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
    const what = r.action === 'RESTORE' ? `restoring backup #${r.params?.backup_id} (${r.params?.mode})` : r.action === 'ARCHIVE_CLEAR' ? `archiving and clearing ${r.preview?.rows} rows` : `deleting ${r.preview?.rows} rows`;
    const note = prompt(approve ? `Approve ${what}? Optional note:` : 'Why reject?', '');
    if (note === null) return;
    this.run(this.api.post(`/data-hub/requests/${r.id}/decide`, { approve, note }), approve ? 'Running cleanup #' + r.id : 'Rejecting #' + r.id);
  }
  cancel(id: number): void { this.run(this.api.post(`/data-hub/requests/${id}/cancel`, {}), 'Cancelling #' + id); }
}
