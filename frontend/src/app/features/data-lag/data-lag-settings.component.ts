import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient, HttpParams } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { DataLagService } from '../../core/services/data-lag.service';

interface Now { scope: string; lag_days: number; today: string; cut_off: string; as_of: string | null; mode: 'DELAYED' | 'LIVE' | 'CLOSE'; }
interface Change { setting_key: string; old_value: string | null; new_value: string | null; changed_by_name: string | null; reason: string | null; created_at: string | null; }
interface Settings {
  institute_lag_days: number; platform_lag_days: number; institute_min_days: number; max_days: number;
  institute_now: Now; platform_now: Now; can_edit: boolean; history: Change[]; institute_reads_7d: number;
}

/**
 * Data Lag (design v5, 15.4 and 21.5). The institute lag is fixed at 30 days by the SEBI circular of 8 May 2026;
 * only the Super Admin may change the platform lag, with a reason, and every change is kept in the audit log.
 * The server decides who may edit (can_edit); this screen only shows it.
 */
@Component({
  selector: 'app-data-lag-settings',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .grid2{display:grid;gap:14px;grid-template-columns:repeat(auto-fit,minmax(min(100%,340px),1fr))}
    .big{font-size:2rem;font-weight:700;letter-spacing:-.02em;font-variant-numeric:tabular-nums;color:var(--text)}
    .facts{display:grid;grid-template-columns:auto 1fr;gap:4px 14px;font-size:13px;margin-top:10px}
    .facts dt{color:var(--text-muted)}
    .facts dd{margin:0;color:var(--text);font-variant-numeric:tabular-nums}
    .field{display:block;font-size:12px;color:var(--text-muted);margin-bottom:4px}
    .row{display:flex;flex-wrap:wrap;gap:10px;align-items:flex-end}
    .wrap{overflow-x:auto}
    th,td{white-space:nowrap;font-size:12.5px}
    td.why{white-space:normal;min-width:220px}
    .warnbox{border:1px solid var(--mk-warn);background:var(--mk-warn-soft, transparent);border-radius:8px;padding:10px 12px;font-size:13px;color:var(--text)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Data lag</h1>
    <p class="text-sm text-slate-400 mt-1 max-w-3xl">
      How old the prices are that each kind of login sees. Institute logins (Institute Admin, Facilitator, Student) get prices
      at least 30 days old, as the SEBI circular of 8 May 2026 requires for educational use from 1 July 2026. Platform logins
      (Retail, Super Admin, staff) and background jobs read live prices unless a platform lag is set here.
    </p>
  </div>

  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up" role="status" style="white-space:normal">{{ message() }}</p> }

  @if (s(); as v) {
    <div class="grid2">
      <!-- Institute scope: fixed -->
      <section class="tcard">
        <div class="tcard-head">
          <span class="tcard-title">Institute logins</span>
          <span class="mk mk-warn">Locked by SEBI rule</span>
        </div>
        <div class="tcard-body">
          <div class="big">{{ v.institute_lag_days }} days</div>
          <p class="text-sm text-slate-400">Cannot be lowered below {{ v.institute_min_days }} days, and is not changed from this screen.</p>
          <dl class="facts">
            <dt>Today</dt><dd>{{ v.institute_now.today }}</dd>
            <dt>Cut-off</dt><dd>{{ v.institute_now.cut_off }}</dd>
            <dt>Prices as of</dt><dd>{{ v.institute_now.as_of || 'No trading day found' }}</dd>
            <dt>Reads logged, last 7 days</dt><dd>{{ v.institute_reads_7d | number }}</dd>
          </dl>
        </div>
      </section>

      <!-- Platform scope: Super Admin may change -->
      <section class="tcard">
        <div class="tcard-head">
          <span class="tcard-title">Platform logins</span>
          <span class="mk" [ngClass]="chip(v.platform_now).cls">{{ chip(v.platform_now).word }}</span>
        </div>
        <div class="tcard-body">
          <div class="big">{{ v.platform_lag_days === 0 ? 'Live' : v.platform_lag_days + ' days' }}</div>
          <dl class="facts">
            <dt>Cut-off</dt><dd>{{ v.platform_now.cut_off }}</dd>
            <dt>Prices as of</dt><dd>{{ v.platform_now.as_of || '-' }}</dd>
          </dl>

          @if (v.can_edit) {
            <form class="mt-4 space-y-3" (ngSubmit)="save()">
              <div>
                <label class="field" for="platform-days">New platform lag, in days (0 = live, at most {{ v.max_days }})</label>
                <input id="platform-days" name="platformDays" class="input" type="number" min="0" [max]="v.max_days" step="1"
                       [(ngModel)]="platformDays" style="max-width:10rem" required>
              </div>
              <div>
                <label class="field" for="reason">Reason for the change (kept in the audit log)</label>
                <textarea id="reason" name="reason" class="input" rows="2" [(ngModel)]="reason" minlength="5" maxlength="500" required
                          placeholder="For example: broker contract requires a delay for retail users"></textarea>
              </div>
              @if (changed() && platformDays > 0) {
                <p class="warnbox">&#9670; Retail and staff logins will stop seeing live prices and see prices {{ platformDays }} days old instead.</p>
              }
              <div class="row">
                <button type="submit" class="btn-primary text-sm" [disabled]="!canSave() || saving()">{{ saving() ? 'Saving…' : 'Save platform lag' }}</button>
                @if (changed()) { <button type="button" class="btn-secondary text-sm" (click)="reset()">Undo</button> }
              </div>
            </form>
          } @else {
            <p class="text-sm text-slate-400 mt-4">Only the Super Admin can change the platform lag.</p>
          }
        </div>
      </section>
    </div>

    <!-- Data-use log export -->
    @if (access.can('data_lag.export')) {
      <section class="tcard">
        <div class="tcard-head"><span class="tcard-title">Data-use log</span></div>
        <div class="tcard-body">
          <p class="text-sm text-slate-400 mb-3">Every screen read by an institute login that showed prices: who, which screen, when, and the cut-off used. Download for an exchange or vendor audit (up to 366 days at a time).</p>
          <div class="row">
            <div><label class="field" for="from">From</label><input id="from" class="input" type="date" [(ngModel)]="from" [max]="to"></div>
            <div><label class="field" for="to">To</label><input id="to" class="input" type="date" [(ngModel)]="to" [min]="from"></div>
            <button class="btn-secondary text-sm" (click)="download()" [disabled]="downloading() || !from || !to">{{ downloading() ? 'Preparing…' : 'Download CSV' }}</button>
          </div>
        </div>
      </section>
    }

    <!-- Change history -->
    <section class="tcard">
      <div class="tcard-head"><span class="tcard-title">Change history</span><span class="text-xs text-slate-400">{{ v.history.length }} {{ v.history.length === 1 ? 'change' : 'changes' }}</span></div>
      @if (v.history.length) {
        <div class="wrap">
          <table class="w-full">
            <thead><tr><th>When</th><th>Setting</th><th>From</th><th>To</th><th>By</th><th>Reason</th></tr></thead>
            <tbody>
              @for (h of v.history; track $index) {
                <tr>
                  <td>{{ h.created_at || '-' }}</td>
                  <td>{{ h.setting_key === 'data.lag_days.institute' ? 'Institute lag' : 'Platform lag' }}</td>
                  <td>{{ days(h.old_value) }}</td>
                  <td>{{ days(h.new_value) }}</td>
                  <td>{{ h.changed_by_name || '-' }}</td>
                  <td class="why">{{ h.reason || '-' }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      } @else {
        <div class="tcard-body text-sm text-slate-400">No changes yet. Both values are as installed: institute 30 days, platform live.</div>
      }
    </section>
  } @else if (!error()) {
    <p class="text-sm text-slate-400">Loading…</p>
  }
</div>
  `,
})
export class DataLagSettingsComponent implements OnInit {
  readonly s = signal<Settings | null>(null);
  readonly error = signal('');
  readonly message = signal('');
  readonly saving = signal(false);
  readonly downloading = signal(false);

  platformDays = 0;
  reason = '';
  from = '';
  to = '';

  readonly changed = () => this.s() != null && Number(this.platformDays) !== this.s()!.platform_lag_days;
  readonly canSave = () => {
    const v = this.s(), n = Number(this.platformDays);
    return !!v && this.changed() && Number.isInteger(n) && n >= 0 && n <= v.max_days && this.reason.trim().length >= 5;
  };

  constructor(private api: ApiService, private http: HttpClient, public access: AccessService, private dataLag: DataLagService) {}

  ngOnInit(): void {
    const today = new Date(), back = new Date(today.getTime() - 29 * 86_400_000);
    this.to = this.iso(today);
    this.from = this.iso(back);
    this.load();
  }

  load(): void {
    this.api.get<any>('/settings/data-lag').subscribe({
      next: r => { const v = r.data as Settings; this.s.set(v); this.platformDays = v.platform_lag_days; },
      error: e => this.error.set(e.error?.message || 'The data lag settings could not be loaded.'),
    });
  }

  save(): void {
    const v = this.s();
    if (!v || !this.canSave()) return;
    const n = Number(this.platformDays);
    if (n > 0 && !confirm(`Platform logins will see prices ${n} days old instead of live prices. Save?`)) return;
    this.saving.set(true); this.error.set(''); this.message.set('');
    this.api.put<any>('/settings/data-lag', { platformLagDays: n, reason: this.reason.trim() }).subscribe({
      next: () => {
        this.saving.set(false);
        this.message.set(n === 0 ? 'Saved. Platform logins read live prices.' : `Saved. Platform logins now see prices ${n} days old.`);
        this.reason = '';
        this.dataLag.load(true);   // the top-bar chip follows at once
        this.load();
      },
      error: e => { this.saving.set(false); this.error.set(e.error?.message || 'Not saved. Nothing was changed.'); },
    });
  }

  reset(): void { const v = this.s(); if (v) this.platformDays = v.platform_lag_days; this.reason = ''; }

  download(): void {
    this.downloading.set(true); this.error.set('');
    const params = new HttpParams({ fromObject: { from: this.from, to: this.to } });
    this.http.get(`${environment.apiUrl}/settings/data-lag/use-log`, { params, responseType: 'blob', observe: 'response' }).subscribe({
      next: r => {
        this.downloading.set(false);
        const name = /filename="?([^";]+)/.exec(r.headers.get('Content-Disposition') || '')?.[1] || `data-use-log_${this.from}_${this.to}.csv`;
        const url = URL.createObjectURL(r.body!), a = document.createElement('a');
        a.href = url; a.download = name; a.click();
        setTimeout(() => URL.revokeObjectURL(url), 10_000);
      },
      error: async e => {
        this.downloading.set(false);
        let text = 'The download did not finish. Please try again.';
        try { text = JSON.parse(await e.error.text()).message || text; } catch { /* no answer to read */ }
        this.error.set(text);
      },
    });
  }

  chip(n: Now): { cls: string; word: string } {
    if (n.mode === 'DELAYED') return { cls: 'mk-warn', word: `Delayed ${n.lag_days} D` };
    return n.mode === 'LIVE' ? { cls: 'mk-up mk-live', word: 'Live' } : { cls: 'mk-flat', word: 'Close' };
  }

  days(v: string | null): string {
    if (v == null || v === '') return '-';
    return v === '0' ? 'Live (0)' : `${v} days`;
  }

  private iso(d: Date): string {
    // The calendar date in India, which is how the server reads the range.
    return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' }).format(d);
  }
}
