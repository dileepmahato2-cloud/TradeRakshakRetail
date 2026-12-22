import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { SupportDetailComponent } from './support-detail.component';
import { CHIP_CSS, PRIORITY_LABEL, STATUS_LABEL, priorityTone, statusTone, timeLeft } from './support-ui';

/**
 * System Issue desk and Feedback desk (Phase 6), one screen with route data 'type'. Each desk opens only its own
 * queue: the server refuses the other one (403), so a Feedback Executive cannot read the issue queue.
 */
@Component({
  selector: 'app-support-desk',
  standalone: true,
  imports: [CommonModule, FormsModule, SupportDetailComponent],
  styles: [CHIP_CSS + `
    .kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px}
    @media (max-width:640px){.kpis{grid-template-columns:repeat(2,minmax(0,1fr))}}
    .kpi{padding:10px 12px}
    .kpi .n{font-size:22px;font-weight:700}
    .tw{overflow-x:auto}
    table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:8px 10px;border-bottom:1px solid var(--border)}
    tbody tr{cursor:pointer}
    tbody tr:hover,tbody tr.sel{background:rgb(37 99 235 / .07)}
    .layout{display:grid;grid-template-columns:minmax(0,3fr) minmax(0,2fr);gap:16px}
    @media (max-width:1200px){.layout{grid-template-columns:1fr}}
    .err{color:var(--danger-text)}
    .sla input{width:90px}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">{{ type === 'ISSUE' ? 'System Issue Desk' : 'Feedback Desk' }}</h1>
    <p class="text-sm text-slate-400 mt-1">{{ type === 'ISSUE' ? 'Open issues, most urgent first. P1 runs around the clock; the rest count business hours (Mon–Fri 09:00–18:00 IST, exchange holidays off).' : 'Feedback from users, newest first. Declining needs a reason the user will see.' }}</p>
  </div>
  @if (error()) { <p class="text-sm err" role="alert">⚠ {{ error() }}</p> }
  @if (data(); as d) {
    <div class="kpis">
      @if (type === 'ISSUE') {
        <div class="tcard kpi"><div class="text-xs muted">Unassigned</div><div class="n">{{ d.kpi.unassigned }}</div></div>
        <div class="tcard kpi"><div class="text-xs muted">Due within 1 hour</div><div class="n">{{ d.kpi.due_within_hour }}</div></div>
        <div class="tcard kpi"><div class="text-xs muted">Breached</div><div class="n" [class.err]="d.kpi.breached">{{ d.kpi.breached ? '⚠ ' : '' }}{{ d.kpi.breached }}</div></div>
        <div class="tcard kpi"><div class="text-xs muted">Closed today</div><div class="n">{{ d.kpi.closed_today }}</div></div>
      } @else {
        <div class="tcard kpi"><div class="text-xs muted">Submitted</div><div class="n">{{ d.kpi.submitted }}</div></div>
        <div class="tcard kpi"><div class="text-xs muted">Under review</div><div class="n">{{ d.kpi.under_review }}</div></div>
        <div class="tcard kpi"><div class="text-xs muted">Planned</div><div class="n">{{ d.kpi.planned }}</div></div>
        <div class="tcard kpi"><div class="text-xs muted">Average rating</div><div class="n">{{ d.kpi.average_rating ?? '—' }}</div></div>
      }
    </div>
    <div class="flex flex-wrap gap-2 items-center">
      <label class="text-sm">Status <select [(ngModel)]="fStatus" class="ml-1"><option value="">All open</option>@for (s of statuses(); track s) { <option [value]="s">{{ sLabel(s) }}</option> }</select></label>
      <label class="text-sm"><input type="checkbox" [(ngModel)]="mineOnly"> Only mine</label>
      <button class="btn-secondary" (click)="load()">Refresh</button>
      @if (type === 'ISSUE') { <button class="btn-secondary" (click)="toggleIncidents()">Known problems{{ activeIncidents() ? ' (' + activeIncidents() + ' live)' : '' }}</button> }
      <button class="btn-secondary" (click)="toggleReports()">Reports</button>
      @if (type === 'ISSUE' && canSla) { <button class="btn-secondary" (click)="showSla = !showSla">Response targets</button> }
      <button class="btn-secondary" (click)="save('template')">Excel template</button>
      <label class="btn-secondary cursor-pointer">Upload filled template<input type="file" accept=".xlsx" class="sr-only" (change)="pick($event)"></label>
      <button class="btn-secondary" (click)="save('export')">Export to Excel</button>
    </div>
    @if (up(); as u) {
      <div class="tcard p-3 space-y-2">
        <div class="flex flex-wrap gap-2 items-center">
          <b class="text-sm">{{ fileName }}</b>
          <span class="text-sm">{{ u.total }} rows · {{ u.errors }} with errors{{ u.committed ? ' · ' + u.imported + ' imported: ' + u.refs.join(', ') : '' }}</span>
          @if (!u.committed && !u.errors) { <button class="btn-primary" [disabled]="busy" (click)="commit()">Import {{ u.total }} rows</button> }
          <button class="btn-secondary" (click)="up.set(null)">Close</button>
        </div>
        @if (u.errors) { <p class="text-sm err">⚠ Nothing was imported. Fix the rows below in the file and upload it again.</p> }
        <div class="tw"><table><thead><tr><th>Row</th><th>User ID</th><th>Title</th><th>Result</th></tr></thead>
          <tbody>@for (r of u.rows; track r.row) { <tr><td>{{ r.row }}</td><td>{{ r.user_id }}</td><td>{{ r.title }}</td>
            <td [class.err]="!r.ok">{{ r.ok ? '✓ OK' : '⚠ ' + r.errors.join(' ') }}</td></tr> }</tbody></table></div>
      </div>
    }
    @if (showIncidents) {
      <div class="tcard p-3 space-y-3">
        <div class="font-semibold text-sm">Known problems <span class="muted font-normal">— a banner on everyone's My Requests page, so people follow it instead of raising the same issue.</span></div>
        <div class="flex flex-wrap gap-2 items-end">
          <label class="text-sm">Title *<input type="text" [(ngModel)]="inc.title" maxlength="160" class="ml-1"></label>
          <label class="text-sm">Module<select [(ngModel)]="inc.module" class="ml-1"><option value="">—</option>@for (m of modules; track m) { <option [value]="m">{{ m }}</option> }</select></label>
          <label class="text-sm">Issue number<input type="text" [(ngModel)]="inc.ticketRef" maxlength="20" placeholder="SI-…" class="ml-1" style="width:130px"></label>
        </div>
        <label class="block text-sm">What users see *<textarea rows="2" [(ngModel)]="inc.message" maxlength="1000"></textarea></label>
        <button class="btn-primary" [disabled]="inc.title.trim().length < 3 || inc.message.trim().length < 3" (click)="openIncident()">Show the banner</button>
        @if (incMsg) { <p class="text-sm" role="status">{{ incMsg }}</p> }
        <div class="tw"><table><thead><tr><th>State</th><th>Title</th><th>Module</th><th>Issue</th><th>Affected</th><th>Since</th><th>Fixed</th><th></th></tr></thead>
          <tbody>@for (i of incidentList; track i.id) {
            <tr style="cursor:default"><td><span class="chip" [ngClass]="i.status === 'ACTIVE' ? 'amber' : 'green'">{{ i.status === 'ACTIVE' ? '⚠ Live' : '✓ Resolved' }}</span></td>
              <td>{{ i.title }}</td><td>{{ i.module || '—' }}</td><td>{{ i.ticket_ref || '—' }}</td><td>{{ i.followers }}</td>
              <td>{{ i.created_at | date:'d MMM, HH:mm' }}</td><td>{{ i.resolved_at ? (i.resolved_at | date:'d MMM, HH:mm') : '—' }}</td>
              <td>@if (i.status === 'ACTIVE') { <input type="text" [(ngModel)]="i._fix" placeholder="What was fixed" maxlength="1000"> <button class="btn-secondary" [disabled]="!(i._fix || '').trim()" (click)="resolveIncident(i)">Resolve and tell them</button> }</td></tr>
          } @empty { <tr><td colspan="8" class="muted">No known problems yet.</td></tr> }</tbody></table></div>
      </div>
    }
    @if (showReports) {
      <div class="tcard p-3 space-y-3">
        <div class="flex flex-wrap gap-2 items-center">
          <span class="font-semibold text-sm">Reports</span>
          <label class="text-sm">Period <select [(ngModel)]="repDays" (ngModelChange)="loadReports()" class="ml-1"><option [ngValue]="30">30 days</option><option [ngValue]="90">90 days</option><option [ngValue]="180">180 days</option><option [ngValue]="365">1 year</option></select></label>
          <span class="text-xs muted">Sample requests are left out.</span>
        </div>
        @if (rep(); as r) {
          @if (r.sla) {
            <div class="kpis">
              <div class="tcard kpi"><div class="text-xs muted">Issues raised</div><div class="n">{{ sum(r.issue_volume) }}</div></div>
              <div class="tcard kpi"><div class="text-xs muted">Open, older than 7 days</div><div class="n">{{ r.ageing.over_7d }}</div></div>
              <div class="tcard kpi"><div class="text-xs muted">Reopen rate</div><div class="n">{{ pct(r.reopen.reopened, r.reopen.resolved) }}</div></div>
              <div class="tcard kpi"><div class="text-xs muted">Merged as duplicates</div><div class="n">{{ r.reopen.merged }}</div></div>
            </div>
            <div class="tw"><table><thead><tr><th>Priority</th><th>Raised</th><th>Responded in time</th><th>Resolved in time</th></tr></thead>
              <tbody>@for (s of r.sla; track s.priority) { <tr style="cursor:default"><td>{{ pLabel(s.priority) }}</td><td>{{ s.total }}</td>
                <td>{{ s.responded_in_time }} / {{ s.responded }} · {{ pct(s.responded_in_time, s.responded) }}</td>
                <td>{{ s.resolved_in_time }} / {{ s.resolved }} · {{ pct(s.resolved_in_time, s.resolved) }}</td></tr> } @empty { <tr><td colspan="4" class="muted">No issues in this period.</td></tr> }</tbody></table></div>
            <div class="text-sm"><b>Open issues by age:</b> under 1 day {{ r.ageing.under_1d }} · 1–3 days {{ r.ageing.d1_3 }} · 3–7 days {{ r.ageing.d3_7 }} · over 7 days {{ r.ageing.over_7d }}</div>
            <div class="text-sm"><b>Top modules:</b> @for (m of r.issue_modules; track m.module) { <span>{{ m.module }} {{ m.n }}{{ $last ? '' : ' · ' }}</span> } @empty { — }</div>
            <div class="text-sm"><b>Satisfaction by week:</b> @for (w of r.satisfaction; track w.week) { <span>{{ w.week | date:'d MMM' }}: {{ w.average }} / 5 ({{ w.rated }}){{ $last ? '' : ' · ' }}</span> } @empty { not rated yet }</div>
            <div class="text-sm"><b>Issues by week:</b> @for (w of r.issue_volume; track w.week) { <span>{{ w.week | date:'d MMM' }}: {{ w.n }}{{ $last ? '' : ' · ' }}</span> } @empty { — }</div>
          }
          @if (r.feedback_volume) {
            <div class="text-sm"><b>Feedback by week:</b> @for (w of r.feedback_volume; track w.week) { <span>{{ w.week | date:'d MMM' }}: {{ w.n }}{{ $last ? '' : ' · ' }}</span> } @empty { — }</div>
            <div class="text-sm"><b>Feedback by category:</b> @for (c of r.feedback_categories; track c.category) { <span>{{ c.category }} {{ c.n }}{{ $last ? '' : ' · ' }}</span> } @empty { — }</div>
            <div class="text-sm"><b>Feedback by module:</b> @for (m of r.feedback_modules; track m.module) { <span>{{ m.module }} {{ m.n }}{{ $last ? '' : ' · ' }}</span> } @empty { — }</div>
            <div class="text-sm"><b>Rating by week:</b> @for (w of r.rating_trend; track w.week) { <span>{{ w.week | date:'d MMM' }}: {{ w.average }} / 5 ({{ w.rated }}){{ $last ? '' : ' · ' }}</span> } @empty { not rated yet }</div>
          }
        } @else { <p class="text-sm muted">Loading…</p> }
      </div>
    }
    @if (upErr) { <p class="text-sm err" role="alert">⚠ {{ upErr }}</p> }
    @if (showSla) {
      <div class="tcard p-3 tw sla">
        <table><thead><tr><th>Priority</th><th>First response (min)</th><th>Resolution (min)</th><th>Clock</th><th></th></tr></thead>
        <tbody>@for (p of policies; track p.priority) {
          <tr><td>{{ pLabel(p.priority) }}</td><td><input type="number" min="1" [(ngModel)]="p.response_min"></td><td><input type="number" min="1" [(ngModel)]="p.resolution_min"></td>
            <td><select [(ngModel)]="p.calendar"><option value="24x7">24x7</option><option value="BUSINESS">Business hours</option></select></td>
            <td><button class="btn-secondary" (click)="saveSla(p)">Save</button></td></tr>}</tbody></table>
        @if (slaMsg) { <p class="text-sm p-2" role="status">{{ slaMsg }}</p> }
      </div>
    }
    <div class="layout">
      <div class="tcard tw">
        @if (!rows().length) { <p class="p-4 text-sm muted">Nothing in this queue.</p> }
        @else if (type === 'ISSUE') {
          <table><thead><tr><th>Ref</th><th>Priority</th><th>Time</th><th>Status</th><th>Title</th><th>Module</th><th>Owner</th><th>Raised by</th></tr></thead>
          <tbody>@for (r of rows(); track r.id) {
            <tr [class.sel]="sel === r.id" (click)="sel = r.id" tabindex="0" (keydown.enter)="sel = r.id">
              <td><b>{{ r.ref_no }}</b>{{ r.is_sample ? ' · sample' : '' }}</td>
              <td><span class="chip" [ngClass]="pTone(r.priority)">{{ pLabel(r.priority) }}</span></td>
              <td [class.err]="r.breached">{{ r.breached ? '⚠ ' : '' }}{{ left(r) }}</td>
              <td><span class="chip" [ngClass]="sTone(r.status)">{{ sLabel(r.status) }}</span></td>
              <td>{{ r.title }}</td><td>{{ r.module }}</td><td>{{ r.assigned_name || 'Unassigned' }}</td><td>{{ r.raised_by_name }} · {{ r.raised_by_role }}</td>
            </tr>}</tbody></table>
        } @else {
          <table><thead><tr><th>Ref</th><th>Status</th><th>Category</th><th>Title</th><th>Module</th><th>Rating</th><th>Owner</th><th>Raised by</th></tr></thead>
          <tbody>@for (r of rows(); track r.id) {
            <tr [class.sel]="sel === r.id" (click)="sel = r.id" tabindex="0" (keydown.enter)="sel = r.id">
              <td><b>{{ r.ref_no }}</b>{{ r.is_sample ? ' · sample' : '' }}</td>
              <td><span class="chip" [ngClass]="sTone(r.status)">{{ sLabel(r.status) }}</span></td>
              <td>{{ r.category || '—' }}</td><td>{{ r.title || '—' }}</td><td>{{ r.module }}</td><td>{{ r.rating ? r.rating + ' / 5' : '—' }}</td>
              <td>{{ r.assigned_name || 'Unassigned' }}</td><td>{{ r.raised_by_name }} · {{ r.raised_by_role }}</td>
            </tr>}</tbody></table>
        }
      </div>
      <div class="tcard">
        @if (sel) { <app-support-detail [kind]="type" [id]="sel" (changed)="load()" /> }
        @else { <p class="p-4 text-sm muted">Choose a request to work on it.</p> }
      </div>
    </div>
  }
</div>`
})
export class SupportDeskComponent implements OnInit {
  type: 'ISSUE' | 'FEEDBACK' = 'ISSUE';
  data = signal<any>(null); error = signal('');
  sel: number | null = null; fStatus = ''; mineOnly = false;
  showSla = false; canSla = false; policies: any[] = []; slaMsg = '';
  showIncidents = false; incidentList: any[] = []; incMsg = ''; inc = { title: '', message: '', module: '', ticketRef: '' }; modules: string[] = [];
  showReports = false; repDays = 90; rep = signal<any>(null);
  up = signal<any>(null); upErr = ''; busy = false; fileName = ''; private file?: File;
  sLabel = (s: string) => STATUS_LABEL[s] || s; pLabel = (p: string) => PRIORITY_LABEL[p] || p;
  sTone = statusTone; pTone = priorityTone; left = timeLeft;
  constructor(private api: ApiService, route: ActivatedRoute) {
    this.type = route.snapshot.data['type'] === 'FEEDBACK' ? 'FEEDBACK' : 'ISSUE';
    const open = route.snapshot.queryParamMap.get('open'); if (open) this.sel = Number(open) || null;
  }
  ngOnInit() {
    this.load();
    if (this.type === 'ISSUE') this.api.get<any>('/support/sla').subscribe({ next: r => { this.policies = r.data || []; this.canSla = true; }, error: () => {} });
  }
  activeIncidents() { return this.incidentList.filter(i => i.status === 'ACTIVE').length; }
  toggleIncidents() { this.showIncidents = !this.showIncidents; if (this.showIncidents) this.loadIncidents(); }
  loadIncidents() {
    this.api.get<any>('/support/desk/incidents').subscribe({ next: r => this.incidentList = r.data || [], error: e => this.incMsg = '⚠ ' + (e?.error?.message || 'Not loaded.') });
    if (!this.modules.length) this.api.get<any>('/support/options').subscribe({ next: r => this.modules = r.data?.modules || [] });
  }
  openIncident() {
    this.api.post<any>('/support/desk/incidents', this.inc).subscribe({
      next: r => { this.incMsg = r.message; this.inc = { title: '', message: '', module: '', ticketRef: '' }; this.loadIncidents(); },
      error: e => this.incMsg = '⚠ ' + (e?.error?.message || 'Not saved.') });
  }
  resolveIncident(i: any) {
    this.api.post<any>(`/support/desk/incidents/${i.id}/resolve`, { resolution: i._fix }).subscribe({
      next: r => { this.incMsg = r.message; this.loadIncidents(); }, error: e => this.incMsg = '⚠ ' + (e?.error?.message || 'Not saved.') });
  }
  toggleReports() { this.showReports = !this.showReports; if (this.showReports) this.loadReports(); }
  loadReports() { this.rep.set(null); this.api.get<any>(`/support/desk/reports?days=${this.repDays}`).subscribe({ next: r => this.rep.set(r.data), error: e => this.error.set(e?.error?.message || 'Reports could not be loaded.') }); }
  sum(list: any[]) { return (list || []).reduce((a, w) => a + Number(w.n || 0), 0); }
  pct(a: any, b: any) { const n = Number(a), d = Number(b); return d ? Math.round(n * 100 / d) + '%' : '—'; }
  statuses(): string[] { return this.type === 'ISSUE' ? ['NEW', 'ASSIGNED', 'IN_PROGRESS', 'WAITING_ON_USER', 'REOPENED', 'RESOLVED', 'CLOSED'] : ['SUBMITTED', 'UNDER_REVIEW', 'PLANNED', 'RELEASED', 'DECLINED', 'CLOSED']; }
  rows(): any[] {
    let r: any[] = this.data()?.rows || [];
    if (this.fStatus) r = r.filter(x => x.status === this.fStatus);
    if (this.mineOnly) r = r.filter(x => x.assigned_to === this.data()?.me_id);
    return r;
  }
  load() {
    this.api.get<any>(this.type === 'ISSUE' ? '/support/desk/issues' : '/support/desk/feedback').subscribe({
      next: r => { this.data.set(r.data); this.error.set(''); }, error: e => this.error.set(e?.error?.message || 'This desk could not be opened.') });
  }
  private kindPath() { return this.type === 'ISSUE' ? 'issue' : 'feedback'; }
  save(what: 'template' | 'export') {
    this.api.blob(`/support/desk/${this.kindPath()}/${what}`).subscribe({
      next: b => { const a = document.createElement('a'); a.href = URL.createObjectURL(b);
        a.download = what === 'template' ? (this.type === 'ISSUE' ? 'TradeRakshak_SystemIssue_Template.xlsx' : 'TradeRakshak_Feedback_Template.xlsx') : `${this.kindPath()}-queue.xlsx`;
        a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 5000); },
      error: () => this.upErr = 'The file could not be downloaded.' });
  }
  pick(e: Event) {
    const input = e.target as HTMLInputElement; const f = input.files?.[0]; input.value = '';
    if (!f) return; this.file = f; this.fileName = f.name; this.send(false);
  }
  commit() { this.send(true); }
  private send(commit: boolean) {
    if (!this.file) return;
    const fd = new FormData(); fd.append('file', this.file);
    this.busy = true; this.upErr = '';
    this.api.upload<any>(`/support/desk/${this.kindPath()}/upload?commit=${commit}`, fd).subscribe({
      next: r => { this.busy = false; this.up.set(r.data); if (r.data.committed) this.load(); },
      error: e => { this.busy = false; this.up.set(null); this.upErr = e?.error?.message || 'The file could not be read.'; } });
  }
  saveSla(p: any) {
    this.api.put<any>(`/support/sla/${p.priority}`, { response_min: Number(p.response_min), resolution_min: Number(p.resolution_min), calendar: p.calendar }).subscribe({
      next: r => { this.policies = r.data; this.slaMsg = 'Saved. New targets apply to requests raised from now on.'; },
      error: e => this.slaMsg = '⚠ ' + (e?.error?.message || 'Not saved.') });
  }
}
