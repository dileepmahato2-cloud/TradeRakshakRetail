import { Component, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

const ROLE_NAMES: Record<string, string> = {
  STUDENT: 'Student', RETAIL: 'Retail', DISTRIBUTOR: 'Distributor', FACILITATOR: 'Facilitator', INSTITUTE: 'Institute Admin',
  STAFF: 'Employee', ADMIN: 'Admin', SUPER_ADMIN: 'Super Admin',
};

interface LimitRow {
  role: string; max_rules: number; max_clauses: number; max_active_markers: number; max_stocks_per_scan: number; min_seconds_between_scans: number;
  max_scan_alerts: number; allowed_timeframes: string[] | null; allowed_segments: string[] | null; backtest_days_intraday: number; backtest_days_daily: number;
  /** Screen only: the timeframe list as typed, and the two segment boxes. */
  tfText: string; cash: boolean; fut: boolean; saving?: boolean; msg?: string;
}

/**
 * Scanner settings (Super Admin): which timeframes the platform offers, what each role may do in the Scanner,
 * and the Data quality panel for each stored timeframe. Every choice is checked again by the server.
 */
@Component({
  selector: 'app-scanner-settings',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    :host{display:block}
    .bar{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
    .muted{color:var(--text-muted);font-size:12.5px}
    .panel{border:1px solid var(--border);border-radius:12px;padding:12px;background:var(--surface-raised);min-width:0}
    .ib{min-height:36px;border:1px solid var(--border-strong);border-radius:8px;padding:5px 11px;font-size:13px;background:var(--surface-raised);color:var(--text-2);white-space:nowrap}
    .ib:disabled{opacity:.4}
    .ib.primary{background:var(--primary);border-color:var(--primary);color:#fff;font-weight:700}
    .wrap{overflow:auto;border:1px solid var(--border);border-radius:10px}
    .tbl{width:100%;border-collapse:separate;border-spacing:0;font-size:13px;white-space:nowrap}
    .tbl th,.tbl td{padding:7px 9px;border-bottom:1px solid var(--border);text-align:left;background:var(--surface);vertical-align:middle}
    .tbl th{position:sticky;top:0;z-index:2;background:var(--table-head,var(--surface-raised));font-weight:700;color:var(--text-2)}
    .tbl .s1{position:sticky;left:0;z-index:1;box-shadow:1px 0 0 var(--border)}
    .tbl th.s1{z-index:3}
    .tbl .n{text-align:right;font-variant-numeric:tabular-nums}
    .tbl input[type=number]{width:76px}
    .ok{color:var(--success-text,var(--success))}
    .warn{color:var(--warning-text,var(--tx-b45309, #b45309))}
    .err{color:var(--danger-text,var(--danger))}
    .card{border:1px solid var(--border);border-radius:10px;padding:10px;background:var(--surface)}
    .tabs button{min-height:36px;border:1px solid var(--border);border-radius:8px;padding:4px 12px;background:var(--surface);color:var(--text-2);font-size:13px}
    .tabs button.on{background:var(--primary);color:#fff;border-color:var(--primary)}
    h2{font-size:15px;font-weight:700;margin:0}
  `],
  template: `
    <div class="p-3 md:p-5" style="min-width:0">
      <div class="bar mb-3" style="justify-content:space-between">
        <div><h1 class="text-xl font-bold" style="margin:0">Scanner settings</h1>
          <div class="muted">Super Admin only. What the Scanner offers, what each role may do, and the quality of the stored candles. The server checks every one of these on each scan, backtest and alert.</div></div>
        <a routerLink="/scanner" class="ib">← Scanner</a>
      </div>

      <!-- 1. Timeframes -->
      <section class="panel mb-3" aria-labelledby="h-tf">
        <div class="bar" style="justify-content:space-between">
          <h2 id="h-tf">Timeframes</h2>
          <div class="bar">
            <span class="tabs bar" role="tablist">
              @for (s of segments; track s) { <button type="button" role="tab" [class.on]="seg() === s" [attr.aria-selected]="seg() === s" (click)="seg.set(s); loadTf()">{{ s === 'CASH' ? 'Cash' : 'Futures' }}</button> }
            </span>
            <button type="button" class="ib" (click)="refreshTf()" [disabled]="tfBusy()">{{ tfBusy() ? 'Measuring…' : '⟳ Refresh timeframes' }}</button>
          </div>
        </div>
        <div class="muted mt-1">Only timeframes with stored data, or built from stored data, can be switched on. Switching one off hides it from everyone but you.</div>
        @if (tfMsg()) { <div class="text-sm mt-2" [class.err]="tfMsg()!.startsWith('⚠')" [class.ok]="tfMsg()!.startsWith('✓')" role="status">{{ tfMsg() }}</div> }
        <div class="wrap mt-2" style="max-height:420px">
          <table class="tbl">
            <thead><tr><th class="s1">Timeframe</th><th>How it is made</th><th class="n">Stocks</th><th class="n">Candles</th><th>First</th><th>Last</th><th>Offered</th><th>Checked</th></tr></thead>
            <tbody>
              @for (t of tfs(); track t.code) {
                <tr>
                  <td class="s1"><b>{{ t.label }}</b> <span class="muted">{{ t.code }}</span></td>
                  <td>{{ t.kind === 'STORED' ? '● Stored' : '◌ Built from ' + t.source }}</td>
                  <td class="n">{{ t.stocks | number }}</td><td class="n">{{ t.candles ? (t.candles | number) : '–' }}</td>
                  <td>{{ t.first || '–' }}</td><td>{{ t.last || '–' }}</td>
                  <td><label class="text-sm"><input type="checkbox" [checked]="t.enabled" [disabled]="!t.has_data" (change)="setTf(t, $any($event.target).checked)">
                    {{ !t.has_data ? '○ No data' : t.enabled ? '✓ On' : '✕ Off' }}</label></td>
                  <td class="muted">{{ t.checked_at || '–' }}</td>
                </tr>
              } @empty { <tr><td colspan="8" class="muted">No timeframes in this segment yet. Press Refresh timeframes after loading candles.</td></tr> }
            </tbody>
          </table>
        </div>
      </section>

      <!-- 2. Role limits -->
      <section class="panel mb-3" aria-labelledby="h-lim">
        <h2 id="h-lim">Limits per role</h2>
        <div class="muted mt-1">Saved scans, filters per scan, stocks per scan, the wait between one person's scans, scan alerts, chart markers,
          which timeframes and segments the role may use (empty = all), and the longest backtest range. Changes apply to the next scan.</div>
        @if (limMsg()) { <div class="text-sm mt-2 err" role="alert">{{ limMsg() }}</div> }
        <div class="wrap mt-2">
          <table class="tbl">
            <thead><tr>
              <th class="s1">Role</th><th>Saved scans</th><th>Filters per scan</th><th>Stocks per scan</th><th>Seconds between scans</th><th>Scan alerts on</th>
              <th>Chart markers on</th><th>Timeframes (comma list, empty = all)</th><th>Cash</th><th>Futures</th><th>Backtest days, intraday</th><th>Backtest days, daily</th><th></th>
            </tr></thead>
            <tbody>
              @for (r of limits(); track r.role) {
                <tr>
                  <td class="s1"><b>{{ roleName(r.role) }}</b></td>
                  <td><input class="input" type="number" min="0" max="500" [(ngModel)]="r.max_rules" [attr.aria-label]="roleName(r.role) + ': saved scans'"></td>
                  <td><input class="input" type="number" min="1" max="40" [(ngModel)]="r.max_clauses" [attr.aria-label]="roleName(r.role) + ': filters per scan'"></td>
                  <td><input class="input" type="number" min="1" max="2000" [(ngModel)]="r.max_stocks_per_scan" [attr.aria-label]="roleName(r.role) + ': stocks per scan'"></td>
                  <td><input class="input" type="number" min="0" max="3600" [(ngModel)]="r.min_seconds_between_scans" [attr.aria-label]="roleName(r.role) + ': seconds between scans'"></td>
                  <td><input class="input" type="number" min="0" max="50" [(ngModel)]="r.max_scan_alerts" [attr.aria-label]="roleName(r.role) + ': scan alerts'"></td>
                  <td><input class="input" type="number" min="0" max="20" [(ngModel)]="r.max_active_markers" [attr.aria-label]="roleName(r.role) + ': chart markers'"></td>
                  <td><input class="input" style="width:170px" [(ngModel)]="r.tfText" maxlength="200" placeholder="all" [attr.aria-label]="roleName(r.role) + ': timeframes'"></td>
                  <td><input type="checkbox" [(ngModel)]="r.cash" [attr.aria-label]="roleName(r.role) + ': cash segment'"></td>
                  <td><input type="checkbox" [(ngModel)]="r.fut" [attr.aria-label]="roleName(r.role) + ': futures segment'"></td>
                  <td><input class="input" type="number" min="1" max="60" [(ngModel)]="r.backtest_days_intraday" [attr.aria-label]="roleName(r.role) + ': backtest days intraday'"></td>
                  <td><input class="input" type="number" min="1" max="1096" [(ngModel)]="r.backtest_days_daily" [attr.aria-label]="roleName(r.role) + ': backtest days daily'"></td>
                  <td><button type="button" class="ib primary" (click)="saveLimit(r)" [disabled]="r.saving">Save</button>
                    @if (r.msg) { <span class="text-sm" [class.ok]="r.msg.startsWith('✓')" [class.err]="r.msg.startsWith('⚠')"> {{ r.msg }}</span> }</td>
                </tr>
              } @empty { <tr><td colspan="13" class="muted">Loading…</td></tr> }
            </tbody>
          </table>
        </div>
        <div class="muted mt-1">Timeframe codes: {{ allCodes().join(', ') || '–' }}. An unticked segment pair means both are allowed.</div>
      </section>

      <!-- AMFI market-cap list: the Strategy Builder's Market cap column -->
      <section class="panel mb-3" aria-labelledby="h-amfi">
        <h2 id="h-amfi">AMFI market-cap list</h2>
        <div class="muted mt-1">The Strategy Builder's Market cap column (Large, Mid or Small cap) comes from this list. AMFI publishes it every six months
          (as on 30 June and 31 December) on amfiindia.com, under Research &amp; Information, "Average Market Capitalization of listed companies". Download that file and upload it here as it is (xlsx, xls or csv).</div>
        @if (amfi(); as a) {
          @if (a.loaded) {
            <div class="text-sm mt-2 ok">✓ In force: list as on {{ a.as_on_label || a.as_on }} · {{ a.rows | number }} companies ({{ a.counts?.LARGE }} Large, {{ a.counts?.MID }} Mid, {{ a.counts?.SMALL }} Small) · matches {{ a.matched_nse | number }} NSE stocks</div>
            <div class="muted">File {{ a.file_name }}, uploaded {{ a.uploaded_at }}{{ a.category_derived ? ' · the file had no category column, so the groups come from the rank (1-100 Large, 101-250 Mid, the rest Small)' : '' }}</div>
          } @else { <div class="text-sm mt-2 warn">⚠ Not loaded. The Market cap column shows "Not loaded" until a list is uploaded.</div> }
        }
        <div class="bar mt-2">
          <label class="muted">List as on <input type="date" class="input" [(ngModel)]="amfiAsOn" aria-label="Date the AMFI list is as on"></label>
          <input type="file" accept=".xlsx,.xls,.csv" (change)="amfiFile = $any($event.target).files?.[0] || null" aria-label="AMFI file">
          <button type="button" class="ib primary" (click)="uploadAmfi()" [disabled]="amfiBusy() || !amfiFile || !amfiAsOn">{{ amfiBusy() ? 'Reading…' : 'Upload' }}</button>
        </div>
        @if (amfiMsg()) { <div class="text-sm mt-2" [class.err]="amfiMsg()!.startsWith('⚠')" [class.ok]="amfiMsg()!.startsWith('✓')" role="status">{{ amfiMsg() }}</div> }
      </section>

      <!-- 3. Data quality -->
      <section class="panel mb-3" aria-labelledby="h-dq">
        <h2 id="h-dq">Data quality</h2>
        <div class="muted mt-1">Checks the stored candles of one timeframe for missing candles, duplicates, times out of place, zero or negative prices,
          highs under lows, volume spikes and possible splits or bonuses. Read only: nothing is changed.</div>
        <div class="bar mt-2">
          <select class="input" style="width:auto" [(ngModel)]="dqTf" aria-label="Stored timeframe to check">
            @for (t of storedTfs(); track t.code) { <option [value]="t.code">{{ t.label }} ({{ seg() === 'CASH' ? 'cash' : 'futures' }})</option> }
          </select>
          <label class="muted">Last <input class="input" type="number" min="1" [max]="dqTf === '1D' ? 366 : 60" [(ngModel)]="dqDays" style="width:80px"> days</label>
          <button type="button" class="ib primary" (click)="runDq(false)" [disabled]="dqBusy() || !dqTf">{{ dqBusy() ? 'Checking…' : 'Check' }}</button>
          @if (dq()) { <button type="button" class="ib" (click)="runDq(true)" [disabled]="dqBusy()">Check again now</button> }
        </div>
        @if (dqErr()) { <div class="text-sm mt-2 err" role="alert">⚠ {{ dqErr() }}</div> }
        @if (dq(); as d) {
          <div class="text-sm mt-2">{{ d.label }} · {{ d.rows | number }} candles of {{ d.stocks | number }} stocks, {{ d.first }} to {{ d.last }} · checked {{ d.checked_at }}{{ d.cached ? ' (kept from the last check)' : '' }}</div>
          <div class="text-sm mt-1" [class.ok]="d.problems === 0" [class.warn]="d.problems > 0">{{ d.problems === 0 ? '✓ No problems found' : '⚠ ' + (d.problems | number) + ' things to look at' }}</div>
          <div class="muted">{{ d.note }}</div>
          <div class="mt-2" style="display:grid;gap:10px">
            @for (c of d.checks; track c.key) {
              <div class="card">
                <div class="bar" style="justify-content:space-between">
                  <b>{{ c.label }}</b>
                  <span [class.ok]="c.status === 'ok'" [class.warn]="c.status !== 'ok'">{{ c.status === 'ok' ? '✓ None' : '⚠ ' + (c.count | number) + ' found' }}</span>
                </div>
                <div class="muted">{{ c.help }}</div>
                @if (c.examples.length) {
                  <div class="wrap mt-2" style="max-height:260px"><table class="tbl">
                    <thead><tr><th class="s1">Symbol</th><th>When</th><th>What</th></tr></thead>
                    <tbody>@for (x of c.examples; track $index) { <tr><td class="s1">{{ x.symbol }}</td><td>{{ x.when }}</td><td>{{ x.detail }}</td></tr> }</tbody>
                  </table></div>
                  @if (c.count > c.examples.length) { <div class="muted">First {{ c.examples.length }} of {{ c.count | number }} shown.</div> }
                }
              </div>
            }
          </div>
        }
      </section>
    </div>
  `,
})
export class ScannerSettingsComponent implements OnInit {
  private api = inject(ApiService);

  readonly segments = ['CASH', 'FUTURES'];
  seg = signal('CASH');
  tfs = signal<any[]>([]);
  tfBusy = signal(false);
  tfMsg = signal<string | null>(null);
  limits = signal<LimitRow[]>([]);
  limMsg = signal<string | null>(null);
  dq = signal<any>(null);
  dqErr = signal<string | null>(null);
  dqBusy = signal(false);
  dqTf = '';
  dqDays = 365;
  private all: Record<string, any[]> = { CASH: [], FUTURES: [] };
  amfi = signal<any>(null);
  amfiMsg = signal<string | null>(null);
  amfiBusy = signal(false);
  amfiAsOn = '';
  amfiFile: File | null = null;

  ngOnInit(): void {
    this.loadTf();
    this.loadAmfi();
    this.api.get<any>('/rules/timeframes', { segment: 'FUTURES' }).subscribe({ next: r => this.all['FUTURES'] = r.data || [] });
    this.api.get<any>('/rules/limits').subscribe({ next: r => this.limits.set((r.data || []).map((x: any) => this.row(x))), error: e => this.limMsg.set('⚠ ' + (e?.error?.message || 'The limits could not be read.')) });
  }

  roleName(code: string): string { return ROLE_NAMES[code] || code; }
  storedTfs(): any[] { return this.tfs().filter(t => t.kind === 'STORED' && t.has_data); }
  allCodes(): string[] { return [...new Set([...this.all['CASH'], ...this.all['FUTURES']].map(t => t.code))]; }

  private row(x: any): LimitRow {
    const segs: string[] | null = x.allowed_segments;
    return { ...x, tfText: (x.allowed_timeframes || []).join(', '), cash: !segs || segs.includes('CASH'), fut: !segs || segs.includes('FUTURES') };
  }

  loadTf(): void {
    this.api.get<any>('/rules/timeframes', { segment: this.seg() }).subscribe({
      next: r => { this.setTfs(this.seg(), r.data || []); },
      error: e => this.tfMsg.set('⚠ ' + (e?.error?.message || 'The timeframes could not be read.')),
    });
  }

  private setTfs(seg: string, list: any[]): void {
    this.all[seg] = list;
    if (seg === this.seg()) {
      this.tfs.set(list);
      const stored = this.storedTfs();
      if (!stored.some(t => t.code === this.dqTf)) { this.dqTf = stored.find(t => t.code === '1D')?.code || stored[0]?.code || ''; this.dqDays = this.dqTf === '1D' ? 365 : 30; }
    }
  }

  refreshTf(): void {
    this.tfBusy.set(true); this.tfMsg.set(null);
    this.api.post<any>('/rules/timeframes/refresh', {}).subscribe({
      next: r => { this.tfBusy.set(false); this.setTfs('CASH', r.data.CASH || []); this.setTfs('FUTURES', r.data.FUTURES || []); this.tfs.set(this.all[this.seg()]); this.tfMsg.set('✓ Measured the stored candles again.'); },
      error: e => { this.tfBusy.set(false); this.tfMsg.set('⚠ ' + (e?.error?.message || 'The timeframes could not be measured.')); },
    });
  }

  setTf(t: any, on: boolean): void {
    this.api.put<any>(`/rules/timeframes/${this.seg()}/${encodeURIComponent(t.code)}`, { enabled: on }).subscribe({
      next: r => { this.setTfs(this.seg(), r.data || []); this.tfMsg.set(`✓ ${t.label} is ${on ? 'offered' : 'switched off'}.`); },
      error: e => { this.tfMsg.set('⚠ ' + (e?.error?.message || 'The change was not saved.')); this.loadTf(); },
    });
  }

  saveLimit(r: LimitRow): void {
    const segs = r.cash && r.fut ? [] : r.cash ? ['CASH'] : r.fut ? ['FUTURES'] : null;
    if (segs === null) { r.msg = '⚠ Allow at least one segment.'; return; }
    const body = {
      max_rules: r.max_rules, max_clauses: r.max_clauses, max_active_markers: r.max_active_markers, max_stocks_per_scan: r.max_stocks_per_scan,
      min_seconds_between_scans: r.min_seconds_between_scans, max_scan_alerts: r.max_scan_alerts,
      allowed_timeframes: r.tfText.split(/[\s,]+/).map(x => x.trim()).filter(Boolean), allowed_segments: segs,
      backtest_days_intraday: r.backtest_days_intraday, backtest_days_daily: r.backtest_days_daily,
    };
    r.saving = true; r.msg = '';
    this.api.put<any>(`/rules/limits/${r.role}`, body).subscribe({
      next: res => { const fresh = (res.data || []).map((x: any) => this.row(x)); const me = fresh.find((x: LimitRow) => x.role === r.role); if (me) me.msg = '✓ Saved'; this.limits.set(fresh); },
      error: e => { r.saving = false; r.msg = '⚠ ' + (e?.error?.message || 'Not saved.'); },
    });
  }

  loadAmfi(): void {
    this.api.get<any>('/rules/amfi').subscribe({ next: r => this.amfi.set(r.data), error: e => this.amfiMsg.set('⚠ ' + (e?.error?.message || 'The AMFI list could not be read.')) });
  }

  /** Sends AMFI's file as it is; the server reads it, refuses one it cannot read whole, and makes it the list in force. */
  uploadAmfi(): void {
    if (!this.amfiFile || !this.amfiAsOn) return;
    const fd = new FormData();
    fd.append('file', this.amfiFile);
    fd.append('as_on', this.amfiAsOn);
    this.amfiBusy.set(true); this.amfiMsg.set(null);
    this.api.upload<any>('/rules/amfi', fd).subscribe({
      next: r => { this.amfiBusy.set(false); this.amfi.set(r.data); this.amfiMsg.set('✓ Loaded ' + (r.data?.rows ?? '') + ' companies. It is now the list in force.'); },
      error: e => { this.amfiBusy.set(false); this.amfiMsg.set('⚠ ' + (e?.error?.message || 'The file could not be loaded.')); },
    });
  }

  runDq(fresh: boolean): void {
    if (!this.dqTf) return;
    this.dqBusy.set(true); this.dqErr.set(null);
    this.api.get<any>('/rules/data-quality', { segment: this.seg(), timeframe: this.dqTf, days: this.dqDays, fresh: String(fresh) }).subscribe({
      next: r => { this.dqBusy.set(false); this.dq.set(r.data); },
      error: e => { this.dqBusy.set(false); this.dqErr.set(e?.error?.message || 'The check could not be run.'); },
    });
  }
}
