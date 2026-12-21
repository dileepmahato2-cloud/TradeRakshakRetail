import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

/**
 * Notification centre: this login's own notices (newest first, 20 a page, filter by category), its email/SMS
 * preferences and quiet hours (design v5 12.2), and for permitted admins the email/SMS delivery log.
 */
@Component({
  selector: 'app-notification-center',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .row{display:flex;gap:12px;align-items:flex-start;padding:12px 14px;border-bottom:1px solid var(--border)}
    .row:last-child{border-bottom:0}
    .row.unread{background:rgb(37 99 235 / .06)}
    .dot{flex:0 0 auto;margin-top:3px;font-size:11px;font-weight:700;padding:1px 7px;border-radius:999px;border:1px solid var(--border);white-space:nowrap}
    .dot.new{background:var(--bg-2563eb, #2563EB);color:#fff;border-color:var(--bd-2563eb, #2563EB)}
    .body{flex:1;min-width:0}
    .subject{font-weight:600;font-size:14px}
    .msg{font-size:13px;margin-top:2px;overflow-wrap:anywhere}
    .when{font-size:12px;white-space:nowrap}
    .tabs{display:flex;gap:6px;flex-wrap:wrap}
    .tabs button[aria-selected=true]{background:var(--accent,var(--bg-2563eb, #2563EB));color:#fff;border-color:transparent}
    .cat{font-size:11px;padding:1px 6px;border-radius:6px;border:1px solid var(--border);margin-left:6px;font-weight:500}
    .scroll{overflow-x:auto}
    .scroll table{min-width:860px;width:100%;font-size:13px}
    .scroll th,.scroll td{padding:8px 10px;text-align:left;white-space:nowrap;border-bottom:1px solid var(--border)}
    .ok{color:var(--success)} .bad{color:var(--danger)} .wait{color:var(--warning)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4 max-w-4xl">
  <div class="flex flex-wrap justify-between gap-2 items-end">
    <div>
      <h1 class="text-xl font-bold">Notifications</h1>
      <p class="text-sm text-slate-400 mt-1">Replies, status changes and alerts. {{ data()?.unread || 0 }} unread.</p>
    </div>
    <div class="tabs" role="tablist">
      <button class="btn-secondary" role="tab" [attr.aria-selected]="tab()==='inbox'" (click)="show('inbox')">Inbox</button>
      <button class="btn-secondary" role="tab" [attr.aria-selected]="tab()==='prefs'" (click)="show('prefs')">Preferences</button>
      @if (prefs()?.canSeeDelivery) { <button class="btn-secondary" role="tab" [attr.aria-selected]="tab()==='log'" (click)="show('log')">Delivery log</button> }
    </div>
  </div>

  @if (tab() === 'prefs') {
    @if (prefs(); as p) {
      <div class="tcard p-4 space-y-3">
        <p class="text-sm muted">The bell always shows every notice. Choose which ones also come by email or SMS.
          Security alerts are always sent and cannot be switched off.</p>
        @if (!p.emailConfigured) { <p class="text-sm wait">⚠ No email server is set up yet, so emails are logged as "not configured" and not sent.</p> }
        @if (!p.smsConfigured) { <p class="text-sm muted">ⓘ No SMS provider is set up yet; SMS choices are kept for when one is.</p> }
        <p class="text-sm">Email goes to <b>{{ p.email || '—' }}</b>; SMS to <b>{{ p.mobile || '—' }}</b>. Change the addresses in Notification Settings.</p>
        <div class="scroll"><table>
          <thead><tr><th>Category</th><th>In-app bell</th><th>Email</th><th>SMS</th></tr></thead>
          <tbody>
            @for (c of p.categories; track c.code) {
              <tr>
                <td>{{ c.label }} @if (c.mandatory) { <span class="cat">🔒 Always on</span> }</td>
                <td>✓ Always</td>
                <td><label><input type="checkbox" [(ngModel)]="c.email" [disabled]="c.mandatory"> {{ c.email ? 'On' : 'Off' }}</label></td>
                <td>@if (c.smsAllowed && !c.mandatory) { <label><input type="checkbox" [(ngModel)]="c.sms"> {{ c.sms ? 'On' : 'Off' }}</label> }
                    @else { <span class="muted">Not offered</span> }</td>
              </tr>
            }
          </tbody>
        </table></div>
        <div class="flex flex-wrap items-center gap-3">
          <label><input type="checkbox" [(ngModel)]="p.quietEnabled"> Quiet hours (India time)</label>
          <input type="time" class="input" style="max-width:130px" [(ngModel)]="p.quietFrom" [disabled]="!p.quietEnabled" aria-label="Quiet from">
          <span>to</span>
          <input type="time" class="input" style="max-width:130px" [(ngModel)]="p.quietTo" [disabled]="!p.quietEnabled" aria-label="Quiet to">
          <span class="text-sm muted">Emails and SMS wait until quiet hours end; security alerts do not wait.</span>
        </div>
        <div class="flex gap-2 items-center">
          <button class="btn-primary" (click)="savePrefs()" [disabled]="busy()">Save preferences</button>
          @if (msg()) { <span class="text-sm ok">✓ {{ msg() }}</span> }
        </div>
      </div>
    } @else { <p class="text-sm muted">Loading…</p> }
  }

  @if (tab() === 'log') {
    <div class="tcard p-4 space-y-3">
      <div class="flex flex-wrap gap-2 items-center">
        <select class="input" style="max-width:170px" [(ngModel)]="logStatus" (change)="logPage=1; loadLog()" aria-label="Status">
          <option value="">All statuses</option><option>QUEUED</option><option>SENT</option><option>FAILED</option><option>SKIPPED</option><option>NOT_CONFIGURED</option>
        </select>
        <select class="input" style="max-width:130px" [(ngModel)]="logChannel" (change)="logPage=1; loadLog()" aria-label="Channel">
          <option value="">Email and SMS</option><option value="EMAIL">Email</option><option value="SMS">SMS</option>
        </select>
        @for (k of countKeys(); track k) { <span class="cat">{{ k }}: {{ log()?.counts[k] }}</span> }
      </div>
      @if (log() && !log().emailConfigured) { <p class="text-sm wait">⚠ No SMTP server is set: emails are marked NOT_CONFIGURED. Set smtp_host, smtp_user and smtp_password in Settings, or SMTP_* on the server.</p> }
      <div class="scroll"><table>
        <thead><tr><th>When</th><th>Channel</th><th>Category</th><th>Person</th><th>Subject</th><th>Status</th><th>Tries</th><th>Next try</th><th>Note</th></tr></thead>
        <tbody>
          @for (r of log()?.rows || []; track r.id) {
            <tr>
              <td>{{ r.created_at }}</td><td>{{ r.channel }}</td><td>{{ r.category || '—' }}</td><td>{{ r.user_name || '—' }}</td>
              <td>{{ r.subject }}</td>
              <td [class.ok]="r.status==='SENT'" [class.bad]="r.status==='FAILED'" [class.wait]="r.status==='QUEUED'">{{ statusIcon(r.status) }} {{ r.status }}</td>
              <td>{{ r.attempts }}</td><td>{{ r.next_attempt_at ? (r.next_attempt_at | date:'d MMM HH:mm') : '—' }}</td><td>{{ r.error_message || '' }}</td>
            </tr>
          } @empty { <tr><td colspan="9" class="muted">No email or SMS has been queued yet.</td></tr> }
        </tbody>
      </table></div>
      @if ((log()?.total || 0) > (log()?.pageSize || 50)) {
        <div class="flex gap-2 justify-end">
          <button class="btn-secondary" [disabled]="logPage <= 1" (click)="logPage = logPage - 1; loadLog()">‹ Previous</button>
          <button class="btn-secondary" [disabled]="logPage * log().pageSize >= log().total" (click)="logPage = logPage + 1; loadLog()">Next ›</button>
        </div>
      }
    </div>
  }

  @if (tab() === 'inbox') {
  <div class="flex flex-wrap gap-2 justify-end">
    <select class="input" style="max-width:200px" [(ngModel)]="category" (change)="page=1; load()" aria-label="Category">
      <option value="">All categories</option>
      @for (c of prefs()?.categories || []; track c.code) { <option [value]="c.code">{{ c.label }}</option> }
    </select>
      <button class="btn-secondary" (click)="toggleUnread()" [attr.aria-pressed]="unreadOnly">{{ unreadOnly ? 'Show all' : 'Unread only' }}</button>
      <button class="btn-secondary" (click)="readAll()" [disabled]="!data()?.unread">Mark all read</button>
  </div>
  <div class="tcard">
    @if (loading()) { <p class="p-4 text-sm muted">Loading…</p> }
    @else if (!data()?.rows?.length) { <p class="p-4 text-sm muted">{{ unreadOnly ? 'Nothing unread.' : 'No notifications yet.' }}</p> }
    @else {
      @for (n of data()!.rows; track n.id) {
        <div class="row" [class.unread]="!n.read_at">
          <span class="dot" [class.new]="!n.read_at">{{ n.read_at ? 'Read' : 'New' }}</span>
          <div class="body">
            <div class="subject">{{ n.subject }} @if (label(n.category); as l) { <span class="cat">{{ l }}</span> }</div>
            @if (n.message) { <div class="msg muted">{{ n.message }}</div> }
            <div class="flex flex-wrap gap-3 mt-2">
              @if (n.link) { <button class="btn-link text-sm underline" (click)="open(n)">Open</button> }
              @if (!n.read_at) { <button class="btn-link text-sm underline" (click)="read(n)">Mark read</button> }
            </div>
          </div>
          <span class="when muted">{{ n.created_at }}</span>
        </div>
      }
    }
  </div>
  @if ((data()?.total || 0) > (data()?.page_size || 20)) {
    <div class="flex items-center gap-2 justify-end">
      <button class="btn-secondary" [disabled]="page <= 1" (click)="go(page - 1)">‹ Previous</button>
      <span class="text-sm muted">Page {{ page }} of {{ pages() }}</span>
      <button class="btn-secondary" [disabled]="page >= pages()" (click)="go(page + 1)">Next ›</button>
    </div>
  }
  }
</div>`
})
export class NotificationCenterComponent implements OnInit {
  data = signal<any>(null); loading = signal(true);
  page = 1; unreadOnly = false; category = '';
  tab = signal<'inbox' | 'prefs' | 'log'>('inbox');
  prefs = signal<any>(null); log = signal<any>(null); busy = signal(false); msg = signal('');
  logPage = 1; logStatus = ''; logChannel = '';
  constructor(private api: ApiService, private router: Router) {}
  ngOnInit() { this.load(); this.loadPrefs(); }
  show(t: 'inbox' | 'prefs' | 'log') { this.tab.set(t); this.msg.set(''); if (t === 'log') this.loadLog(); }
  loadPrefs() { this.api.get<any>('/notification-center/prefs').subscribe({ next: r => this.prefs.set(r.data), error: () => {} }); }
  savePrefs() {
    const p = this.prefs(); if (!p) return;
    this.busy.set(true);
    this.api.put<any>('/notification-center/prefs', { categories: p.categories, quietEnabled: !!p.quietEnabled, quietFrom: p.quietFrom, quietTo: p.quietTo }).subscribe({
      next: r => { this.prefs.set({ ...r.data, canSeeDelivery: p.canSeeDelivery }); this.msg.set('Saved'); this.busy.set(false); },
      error: () => this.busy.set(false) });
  }
  loadLog() {
    const q = `page=${this.logPage}&status=${encodeURIComponent(this.logStatus)}&channel=${encodeURIComponent(this.logChannel)}`;
    this.api.get<any>(`/notification-center/delivery?${q}`).subscribe({ next: r => this.log.set(r.data), error: () => {} });
  }
  countKeys() { return Object.keys(this.log()?.counts || {}); }
  statusIcon(s: string) { return s === 'SENT' ? '✓' : s === 'FAILED' ? '✗' : s === 'QUEUED' ? '⏳' : '–'; }
  label(code: string) { return (this.prefs()?.categories || []).find((c: any) => c.code === code)?.label || ''; }
  pages() { const d = this.data(); return d ? Math.max(1, Math.ceil(d.total / d.page_size)) : 1; }
  load() {
    this.loading.set(true);
    this.api.get<any>(`/notification-center?page=${this.page}&unread=${this.unreadOnly}&category=${encodeURIComponent(this.category)}`).subscribe({
      next: r => { this.data.set(r.data); this.loading.set(false); }, error: () => this.loading.set(false) });
  }
  go(p: number) { this.page = p; this.load(); }
  toggleUnread() { this.unreadOnly = !this.unreadOnly; this.page = 1; this.load(); }
  read(n: any) { this.api.post<any>(`/notification-center/${n.id}/read`, {}).subscribe(() => this.load()); }
  readAll() { this.api.post<any>('/notification-center/read-all', {}).subscribe(() => this.load()); }
  open(n: any) {
    if (!n.read_at) this.api.post<any>(`/notification-center/${n.id}/read`, {}).subscribe();
    // Links are this app's own addresses, stored by the server.
    if (typeof n.link === 'string' && n.link.startsWith('/')) this.router.navigateByUrl(n.link);
  }
}
