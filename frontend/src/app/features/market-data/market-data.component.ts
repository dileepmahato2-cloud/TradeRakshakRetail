import { Component, OnDestroy, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { ApiService } from '../../core/services/api.service';

/**
 * Data Warehouse → Market Data Upload & Backfill (Prompt 4). Administrators load NSE's public daily files
 * (index closes, the delivery file, participant open interest, F&O bhavcopy) for a date range, one file at
 * a time, or upload them by hand; and upload the NSE industry classification Sector Strength needs.
 * Every load runs on the server; this page only starts, watches and stops it.
 */
@Component({
  selector: 'app-market-data',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    :host{display:block}
    .muted{color:var(--text-muted)} .faint{color:var(--text-faint)}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)} .warn{color:var(--mk-warn-text)}
    .scroll{overflow-x:auto;-webkit-overflow-scrolling:touch}
    table{border-collapse:collapse;width:100%}
    th,td{padding:7px 10px;border-bottom:1px solid var(--border);white-space:nowrap;text-align:left;font-size:13px}
    th{font-size:11px;text-transform:uppercase;letter-spacing:.03em;color:var(--text-muted)}
    td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}
    .g2{display:grid;gap:14px;grid-template-columns:repeat(auto-fit,minmax(min(100%,420px),1fr))}
    .bar{height:8px;border-radius:4px;background:var(--border);overflow:hidden}
    .bar i{display:block;height:100%;background:var(--primary)}
    label.f{font-size:12px;color:var(--text-muted);display:flex;flex-direction:column;gap:3px}
  `],
  template: `
<div class="p-4 sm:p-6 max-w-[1320px] mx-auto">
  <h1 class="text-xl font-bold m-0">Market Data Upload &amp; Backfill</h1>
  <p class="text-sm muted mt-1">NSE's public daily files for the Health Score, index support and resistance, Sector Strength and Stock Picks. Downloads go one file at a time, about 1.2 seconds apart. A file NSE refuses is reported, never fetched another way.</p>

  @if (error()) { <div class="card text-sm mt-3" role="alert">◆ {{ error() }}</div> }

  <div class="card mt-4" style="padding:0">
    <div class="font-bold" style="padding:12px 14px 4px">What is stored</div>
    <div class="scroll"><table style="min-width:640px">
      <thead><tr><th>File</th><th>First day</th><th>Last day</th><th class="n">Days</th></tr></thead>
      <tbody>
        @for (c of files(); track c.dataset) {
          <tr><td>{{ c.label }}</td><td>{{ c.first || '-' }}</td><td>{{ c.last || '-' }}</td><td class="n" [class.down]="!c.days">{{ c.days || 'None' }}</td></tr>
        }
        @if (reference(); as r) {
          <tr><td>Nifty 500 member list</td><td colspan="2" class="muted">Needed for market breadth</td><td class="n" [class.down]="!r.nifty500_members">{{ r.nifty500_members || 'None' }}</td></tr>
          <tr><td>NSE industry classification</td><td colspan="2" class="muted">Needed for Sector Strength and Stock Outlook</td><td class="n" [class.down]="!r.classified_symbols">{{ r.classified_symbols ? r.classified_symbols + ' stocks' : 'None' }}</td></tr>
        }
      </tbody>
    </table></div>
  </div>

  <div class="g2 mt-4">
    <div class="card">
      <div class="font-bold mb-2">Backfill from NSE</div>
      <div class="flex flex-wrap gap-3 items-end">
        <label class="f">From<input class="input" type="date" [(ngModel)]="from" [max]="to || today"></label>
        <label class="f">To<input class="input" type="date" [(ngModel)]="to" [max]="today"></label>
      </div>
      <div class="flex flex-wrap gap-3 mt-3">
        @for (d of datasets; track d.key) {
          <label class="text-sm" style="display:inline-flex;gap:6px;align-items:center"><input type="checkbox" [(ngModel)]="d.on"> {{ d.label }}</label>
        }
      </div>
      <label class="text-sm mt-2" style="display:inline-flex;gap:6px;align-items:center"><input type="checkbox" [(ngModel)]="force"> Load again even where a day is already stored</label>
      <div class="flex flex-wrap gap-2 mt-3">
        <button class="btn-primary text-sm" (click)="start()" [disabled]="busy() || !!running() || !from || !to">{{ running() ? 'A backfill is running' : 'Start backfill' }}</button>
        <button class="btn-secondary text-sm" (click)="recalc()" [disabled]="busy() || !!running()">Recalculate now</button>
      </div>
      <p class="text-xs muted mt-2">Weekends and NSE holidays are skipped. A year is about 250 days per file. Up to 10 years in one run. The calculations run again when it finishes.</p>
      @if (msg()) { <p class="text-sm mt-2">{{ msg() }}</p> }
    </div>

    <div class="card">
      <div class="font-bold mb-2">Upload by hand</div>
      <label class="f">NSE delivery files (sec_bhavdata_full CSV or ZIP, one or more)
        <input type="file" multiple accept=".csv,.zip" (change)="deliveryFiles = $any($event.target).files"></label>
      <button class="btn-secondary text-sm mt-2" (click)="uploadDelivery()" [disabled]="busy() || !deliveryFiles?.length">Upload delivery files</button>
      <hr style="border-color:var(--border);margin:14px 0">
      <div class="font-bold mb-1" id="industry" style="scroll-margin-top:80px">Industry data</div>
      <p class="text-xs muted">1. Download the format: it lists the companies with no industry yet. 2. Pick an industry for each one you know. 3. Upload the file here.</p>
      <button class="btn-secondary text-sm mt-2 mb-2" (click)="downloadFormat()" [disabled]="busy()">Download Excel format</button>
      <label class="f">Industry file (Excel or CSV with Symbol and Industry; ISIN and company name optional)
        <input type="file" accept=".xlsx,.csv,.zip" (change)="classFile = $any($event.target).files?.[0] || null"></label>
      <label class="f mt-2" style="max-width:200px">Effective from<input class="input" type="date" [ngModel]="effectiveFrom" (ngModelChange)="effectiveFrom = $event; effectiveTouched = true"></label>
      <p class="text-xs muted mt-1">Adds and updates the stocks in the file. Stocks not in the file keep their industry; rows with no industry are ignored.</p>
      <button class="btn-secondary text-sm mt-2" (click)="uploadClassification()" [disabled]="busy() || !classFile || !effectiveFrom">Upload industry data</button>
      <div class="mt-3 text-sm">
        <div class="font-bold">Or fetch it from NSE</div>
        <p class="muted">Takes NSE's public Nifty Total Market list: about 750 larger companies in NSE's broad industry groups. It applies from the
          "Effective from" date above; days before that date are not ranked. Smaller stocks are not in the list; upload a fuller file for those.</p>
        <label class="inline-flex items-center gap-2 mt-1"><input type="checkbox" [(ngModel)]="onlyMissing"> Only stocks with no industry yet</label>
        <div class="flex flex-wrap gap-2 mt-2">
          <button class="btn-secondary text-sm" (click)="fetchIndustries()" [disabled]="busy() || !effectiveFrom || ind()?.running">Fetch from NSE</button>
        </div>
        @if (ind(); as f) {
          @if (f.running) {
            <p class="mt-2">{{ f.step === 'CALCULATING' ? f.saved + ' stocks saved. Recalculating Sector Strength...' : 'Downloading the list from NSE...' }}</p>
          } @else if (f.outcome === 'FAILED') {
            <p class="mt-2 down">Failed: {{ f.message }}. You can upload the file by hand instead.</p>
          } @else if (f.outcome) {
            <p class="mt-2">Finished: {{ f.saved }} stocks saved in {{ f.industries }} industries, effective {{ f.effective_from }}.@if (f.skipped_already_classified) { {{ f.skipped_already_classified }} already had an industry.}@if (f.traded_without_industry) { {{ f.traded_without_industry }} traded stocks are not in NSE's list and have no industry.}</p>
            @if (f.warning) { <p class="down">{{ f.warning }}</p> }
          }
        }
      </div>
      @if (upMsg()) { <p class="text-sm mt-2" [class.down]="upBad()">{{ upMsg() }}</p> }
    </div>
  </div>

  @if (run(); as r) {
    <div class="card mt-4">
      <div class="flex flex-wrap justify-between gap-2 items-center">
        <div class="font-bold">Run {{ r.run_id }} <span class="text-xs muted">· {{ r.scope }} · {{ r.state }}{{ r.running ? ' (running)' : '' }}</span></div>
        <div class="flex gap-2">
          @if (r.running) { <button class="btn-secondary text-sm" (click)="stop(r.run_id)">Stop</button> }
          @else if (r.done < r.total || r.failures?.length) {
            <button class="btn-secondary text-sm" (click)="resume(r.run_id, false)" [disabled]="!!running()">Resume</button>
            @if (r.failures?.length) { <button class="btn-secondary text-sm" (click)="resume(r.run_id, true)" [disabled]="!!running()">Retry failed days</button> }
          }
        </div>
      </div>
      <div class="bar mt-2" role="progressbar" [attr.aria-valuenow]="r.done" [attr.aria-valuemax]="r.total"><i [style.width.%]="r.total ? r.done * 100 / r.total : 0"></i></div>
      <div class="text-xs muted mt-1">{{ r.done }} of {{ r.total }} files · started {{ r.started_at }}{{ r.finished_at ? ' · finished ' + r.finished_at : '' }}</div>
      @if (r.error) { <p class="text-sm down mt-2">{{ r.error }}</p> }
      <div class="scroll mt-2"><table style="min-width:480px">
        <thead><tr><th>File</th><th>Result</th><th class="n">Days</th><th class="n">Rows</th></tr></thead>
        <tbody>@for (c of r.counts; track $index) { <tr><td>{{ c.dataset }}</td><td [ngClass]="statusTone(c.status)">{{ c.status }}</td><td class="n">{{ c.days }}</td><td class="n">{{ c.rows ?? 0 }}</td></tr> }</tbody>
      </table></div>
      @if (r.failures?.length) {
        <details class="mt-2"><summary class="text-sm down" style="cursor:pointer">{{ r.failures.length }} failed day(s)</summary>
          <div class="scroll"><table><tbody>@for (f of r.failures; track $index) { <tr><td>{{ f.dataset }}</td><td>{{ f.trade_date }}</td><td style="white-space:normal">{{ f.message }}</td></tr> }</tbody></table></div>
        </details>
      }
    </div>
  }

  <div class="g2 mt-4">
    <div class="card" style="padding:0">
      <div class="font-bold" style="padding:12px 14px 4px">Recent runs</div>
      <div class="scroll"><table style="min-width:460px">
        <thead><tr><th>Run</th><th>Job</th><th>State</th><th>Started (IST)</th></tr></thead>
        <tbody>@for (x of runs(); track x.run_id) {
          <tr><td>@if (x.job === 'BACKFILL') { <button class="underline" (click)="watch(x.run_id)">{{ x.run_id }}</button> } @else { {{ x.run_id }} }</td>
            <td>{{ x.job }}</td><td [ngClass]="statusTone(x.state)">{{ x.state }}</td><td>{{ x.started_at }}</td></tr>
        }</tbody>
      </table></div>
      @if (!runs().length) { <p class="text-sm muted" style="padding:0 14px 12px">No runs yet.</p> }
    </div>
    <div class="card" style="padding:0">
      <div class="font-bold" style="padding:12px 14px 4px">Recent uploads</div>
      <div class="scroll"><table style="min-width:520px">
        <thead><tr><th>File</th><th>Type</th><th>Status</th><th class="n">Loaded</th><th class="n">Rejected</th></tr></thead>
        <tbody>@for (u of uploads(); track u.id) {
          <tr><td [title]="u.error_message || ''">{{ u.file_name }}</td><td>{{ u.data_type }}</td><td [ngClass]="statusTone(u.status)">{{ u.status }}</td>
            <td class="n">{{ u.imported_records }}</td><td class="n">{{ u.failed_records }}</td></tr>
        }</tbody>
      </table></div>
      @if (!uploads().length) { <p class="text-sm muted" style="padding:0 14px 12px">No uploads yet.</p> }
    </div>
  </div>
</div>
  `,
})
export class MarketDataComponent implements OnInit, OnDestroy {
  readonly today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' }).format(new Date());
  from = '';
  to = this.today;
  force = false;
  effectiveFrom = this.today;
  /** Until the admin picks a date, Effective from follows the first stored delivery day, so stored history can be ranked. */
  effectiveTouched = false;
  deliveryFiles: FileList | null = null;
  classFile: File | null = null;
  onlyMissing = true;
  readonly ind = signal<any>(null);
  private indTimer: any;
  readonly datasets = [
    { key: 'INDEX_CLOSE', label: 'Index closes', on: true }, { key: 'DELIVERY', label: 'Delivery file', on: true },
    { key: 'PARTICIPANT_OI', label: 'Participant OI', on: true }, { key: 'FO_BHAVCOPY', label: 'F&O bhavcopy', on: true },
  ];
  readonly files = signal<any[]>([]);
  readonly reference = signal<any>(null);
  readonly runs = signal<any[]>([]);
  readonly uploads = signal<any[]>([]);
  readonly running = signal<string | null>(null);
  readonly run = signal<any>(null);
  readonly error = signal('');
  readonly msg = signal('');
  readonly busy = signal(false);
  readonly upMsg = signal('');
  readonly upBad = signal(false);
  private timer: any;

  constructor(private api: ApiService, private http: HttpClient) {}

  ngOnInit(): void {
    this.showIndustry(); this.refresh(); this.watchIndustries(); }
  ngOnDestroy(): void { clearTimeout(this.timer); clearTimeout(this.indTimer); }

  fetchIndustries(): void {
    this.upMsg.set(''); this.upBad.set(false);
    this.http.post<any>(`${environment.apiUrl}/admin/uploads/industry-classification/fetch?onlyMissing=${this.onlyMissing}&effectiveFrom=${this.effectiveFrom}`, {}).subscribe({
      next: r => { this.ind.set(r.data); this.watchIndustries(); },
      error: e => { this.upBad.set(true); this.upMsg.set(e?.error?.message || 'The fetch could not start.'); },
    });
  }

  private watchIndustries(): void {
    clearTimeout(this.indTimer);
    this.api.get<any>('/admin/uploads/industry-classification/fetch').subscribe({
      next: r => {
        const was = this.ind()?.running;
        this.ind.set(r.data);
        if (r.data?.running) this.indTimer = setTimeout(() => this.watchIndustries(), 3000);
        else if (was) this.refresh();
      },
      error: () => {},
    });
  }

  refresh(): void {
    this.api.get<any>('/admin/market-data/coverage').subscribe({
      next: r => {
        const all = r.data?.datasets || [];
        this.files.set(all.filter((x: any) => x.dataset !== 'REFERENCE'));
        this.reference.set(all.find((x: any) => x.dataset === 'REFERENCE') || null);
        const firstDelivery = all.find((x: any) => x.dataset === 'DELIVERY')?.first;
        if (firstDelivery && !this.effectiveTouched) this.effectiveFrom = firstDelivery;
        this.runs.set(r.data?.runs || []);
        this.uploads.set(r.data?.uploads || []);
        this.running.set(r.data?.running || null);
        if (r.data?.running && !this.run()) this.watch(r.data.running);
      },
      error: e => this.error.set(e?.error?.message || 'The stored data could not be read.'),
    });
  }

  start(): void {
    const ds = this.datasets.filter(d => d.on).map(d => d.key);
    if (!ds.length) { this.msg.set('Tick at least one file.'); return; }
    this.busy.set(true); this.msg.set('');
    this.http.post<any>(`${environment.apiUrl}/admin/market-data/backfill`, { from: this.from, to: this.to, datasets: ds, force: this.force }).subscribe({
      next: r => { this.busy.set(false); this.watch(r.data.run_id); this.refresh(); },
      error: e => { this.busy.set(false); this.msg.set(e?.error?.message || 'The backfill could not start.'); },
    });
  }

  watch(id: string): void {
    clearTimeout(this.timer);
    this.api.get<any>('/admin/market-data/backfill/' + encodeURIComponent(id)).subscribe({
      next: r => {
        this.run.set(r.data);
        if (r.data?.running) this.timer = setTimeout(() => this.watch(id), 3000);
        else this.refresh();
      },
      error: e => this.msg.set(e?.error?.message || 'The run could not be read.'),
    });
  }

  stop(id: string): void {
    this.http.post<any>(`${environment.apiUrl}/admin/market-data/backfill/${encodeURIComponent(id)}/stop`, {}).subscribe({
      next: () => this.msg.set('Stopping after the current file…'), error: e => this.msg.set(e?.error?.message || 'Could not stop.') });
  }

  resume(id: string, failedOnly: boolean): void {
    this.http.post<any>(`${environment.apiUrl}/admin/market-data/backfill/${encodeURIComponent(id)}/resume?failedOnly=${failedOnly}`, {}).subscribe({
      next: () => { this.watch(id); this.refresh(); }, error: e => this.msg.set(e?.error?.message || 'Could not resume.') });
  }

  recalc(): void {
    this.busy.set(true); this.msg.set('Recalculating…');
    this.http.post<any>(`${environment.apiUrl}/admin/sectors/recalculate`, {}).subscribe({
      next: () => { this.busy.set(false); this.msg.set('Recalculated.'); this.refresh(); },
      error: e => { this.busy.set(false); this.msg.set(e?.error?.message || 'The recalculation failed.'); },
    });
  }

  uploadDelivery(): void {
    if (!this.deliveryFiles?.length) return;
    const fd = new FormData();
    for (const f of Array.from(this.deliveryFiles)) fd.append('files', f);
    this.post('/admin/uploads/delivery', fd, r => {
      const files = r.data?.files || [];
      const bad = files.filter((f: any) => f.status !== 'LOADED');
      return `${files.length - bad.length} of ${files.length} file(s) loaded.` + (bad.length ? ' Not loaded: ' + bad.map((f: any) => f.file + ' (' + f.message + ')').join('; ') : '');
    });
  }

  /** Opened from the Data Warehouse link: go straight to the industry upload once the page has drawn. */
  private showIndustry(): void {
    if (location.hash === '#industry') setTimeout(() => document.getElementById('industry')?.scrollIntoView({ block: 'start' }), 600);
  }

  downloadFormat(): void {
    this.busy.set(true); this.upMsg.set(''); this.upBad.set(false);
    this.api.blob('/admin/uploads/industry-classification/format').subscribe({
      next: b => {
        this.busy.set(false);
        const a = document.createElement('a');
        a.href = URL.createObjectURL(b); a.download = 'industry-format.xlsx'; a.click();
        setTimeout(() => URL.revokeObjectURL(a.href), 1000);
      },
      error: () => { this.busy.set(false); this.upBad.set(true); this.upMsg.set('The format could not be downloaded.'); },
    });
  }

  uploadClassification(): void {
    if (!this.classFile) return;
    const fd = new FormData();
    fd.append('file', this.classFile);
    fd.append('effectiveFrom', this.effectiveFrom);
    this.post('/admin/uploads/industry-classification', fd, r => {
      const d = r.data || {};
      const un = d.unclassified_traded?.length;
      return `${d.rows_loaded ?? 0} stocks in ${d.industries ?? 0} industries loaded, effective ${d.effective_from}.` +
        (d.rows_rejected ? ` ${d.rows_rejected} row(s) rejected.` : '') + (un ? ` ${un} traded stock(s) have no industry in this file.` : '');
    });
  }

  private post(path: string, fd: FormData, ok: (r: any) => string): void {
    this.busy.set(true); this.upMsg.set(''); this.upBad.set(false);
    this.http.post<any>(`${environment.apiUrl}${path}`, fd).subscribe({
      next: r => { this.busy.set(false); this.upMsg.set(ok(r)); this.refresh(); },
      error: e => { this.busy.set(false); this.upBad.set(true); this.upMsg.set(e?.error?.message || 'The upload failed.'); },
    });
  }

  statusTone(s: string): string {
    return /DONE|SUCCESS|COMPLETED|ALREADY|LOADED/i.test(s) ? 'up' : /FAIL|ERROR|REJECT/i.test(s) ? 'down' : /WAIT|PROVISIONAL|NO_FILE|NO_DATA|STOPPED|PARTIAL/i.test(s) ? 'warn' : '';
  }
}
