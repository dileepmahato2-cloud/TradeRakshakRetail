import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { SupportDetailComponent } from './support-detail.component';
import { CHIP_CSS, PRIORITY_LABEL, STATUS_LABEL, priorityTone, statusTone, timeLeft } from './support-ui';

/**
 * Track My Requests (Phase 6): raise a system issue or feedback and follow both. What appears is decided
 * by the server: own requests; the whole institute for an Institute Admin; own and students' for a Facilitator.
 */
@Component({
  selector: 'app-my-requests',
  standalone: true,
  imports: [CommonModule, FormsModule, SupportDetailComponent],
  styles: [CHIP_CSS + `
    .tw{overflow-x:auto}
    table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:8px 10px;border-bottom:1px solid var(--border)}
    tbody tr{cursor:pointer}
    tbody tr:hover,tbody tr.sel{background:rgb(37 99 235 / .07)}
    .layout{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:16px}
    @media (max-width:1024px){.layout{grid-template-columns:1fr}}
    input[type=text],textarea,select{width:100%}
    .err{color:var(--danger-text)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div class="flex flex-wrap justify-between items-end gap-2">
    <div>
      <h1 class="text-xl font-bold">My Requests</h1>
      <p class="text-sm text-slate-400 mt-1">Report a problem or share feedback, and follow every request to its answer.</p>
    </div>
    <div class="flex gap-2">
      <button class="btn-primary" (click)="form = form === 'ISSUE' ? '' : 'ISSUE'">Report a problem</button>
      <button class="btn-secondary" (click)="form = form === 'FEEDBACK' ? '' : 'FEEDBACK'">Give feedback</button>
    </div>
  </div>

  @for (i of incidents(); track i.id) {
    <div class="tcard p-3 flex flex-wrap gap-2 items-center" role="status" style="border-left:4px solid var(--bd-d97706, #D97706)">
      <span class="font-semibold">⚠ Known problem: {{ i.title }}</span>
      <span class="text-sm">{{ i.message }}</span>
      <span class="text-xs muted">{{ i.module ? i.module + ' · ' : '' }}since {{ i.created_at | date:'d MMM, HH:mm' }}{{ i.ticket_ref ? ' · ' + i.ticket_ref : '' }} · {{ i.followers }} affected</span>
      <button class="btn-secondary ml-auto" (click)="follow(i)">{{ i.following ? '✓ Following · stop' : 'This affects me too' }}</button>
    </div>
  }

  @if (form === 'ISSUE') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Report a problem</h2>
      <div class="grid sm:grid-cols-2 gap-3">
        <label class="text-sm">Module *<select [(ngModel)]="issue.module">@for (m of opts()?.modules || []; track m) { <option>{{ m }}</option> }</select></label>
        <label class="text-sm">How bad is it? *<select [(ngModel)]="issue.impact">
          @for (o of opts()?.impacts || []; track o.value) { <option [value]="o.value">{{ o.label }}</option> }</select></label>
      </div>
      @if (issue.impact) { <p class="text-sm">Suggested priority: <span class="chip" [ngClass]="pTone(suggest(issue.impact))">{{ pLabel(suggest(issue.impact)) }}</span> <span class="muted">— the desk may change it, with a reason.</span></p> }
      <label class="block text-sm">Short title *<input type="text" [(ngModel)]="issue.title" maxlength="160"></label>
      <label class="block text-sm">What happened, and what did you expect? *<textarea rows="4" [(ngModel)]="issue.description" maxlength="5000"></textarea></label>
      <label class="block text-sm">Steps to repeat it<textarea rows="2" [(ngModel)]="issue.steps" maxlength="3000"></textarea></label>
      <label class="text-sm"><input type="checkbox" [(ngModel)]="issue.sample"> This is a sample or test (kept out of reports)</label>
      <div class="flex gap-2 items-center">
        <button class="btn-primary" [disabled]="busy() || !issue.module || !issue.impact || !issue.title.trim() || !issue.description.trim()" (click)="submitIssue()">Submit</button>
        <button class="btn-secondary" (click)="form = ''">Cancel</button>
      </div>
    </div>
  }
  @if (form === 'FEEDBACK') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Give feedback</h2>
      <div class="grid sm:grid-cols-2 gap-3">
        <label class="text-sm">Category *<select [(ngModel)]="fb.category">@for (c of opts()?.categories || []; track c) { <option>{{ c }}</option> }</select></label>
        <label class="text-sm">Module *<select [(ngModel)]="fb.module">@for (m of opts()?.modules || []; track m) { <option>{{ m }}</option> }</select></label>
      </div>
      <label class="block text-sm">Title *<input type="text" [(ngModel)]="fb.title" maxlength="160"></label>
      <label class="block text-sm">Your feedback *<textarea rows="4" [(ngModel)]="fb.description" maxlength="5000"></textarea></label>
      <div class="text-sm">Overall rating *
        <div class="flex gap-2 mt-1 flex-wrap" role="radiogroup" aria-label="Rating from 1 to 5">
          @for (n of [1,2,3,4,5]; track n) { <button type="button" role="radio" [attr.aria-checked]="fb.rating === n" [class]="fb.rating === n ? 'btn-primary' : 'btn-secondary'" (click)="fb.rating = n">{{ fb.rating === n ? '✓ ' : '' }}{{ n }}</button> }
        </div>
      </div>
      <label class="text-sm"><input type="checkbox" [(ngModel)]="fb.sample"> This is a sample or test (kept out of reports)</label>
      <div class="flex gap-2">
        <button class="btn-primary" [disabled]="busy() || !fb.category || !fb.module || !fb.title.trim() || !fb.description.trim() || !fb.rating" (click)="submitFeedback()">Submit</button>
        <button class="btn-secondary" (click)="form = ''">Cancel</button>
      </div>
    </div>
  }
  @if (msg()) { <p class="text-sm" [class.err]="msg().startsWith('⚠')" role="status">{{ msg() }}</p> }

  <div class="flex gap-2" role="tablist">
    <button role="tab" [attr.aria-selected]="tab === 'ISSUE'" [class]="tab === 'ISSUE' ? 'btn-primary' : 'btn-secondary'" (click)="tab = 'ISSUE'; sel = null">System issues ({{ data()?.issues?.length || 0 }})</button>
    <button role="tab" [attr.aria-selected]="tab === 'FEEDBACK'" [class]="tab === 'FEEDBACK' ? 'btn-primary' : 'btn-secondary'" (click)="tab = 'FEEDBACK'; sel = null">Feedback ({{ data()?.feedback?.length || 0 }})</button>
  </div>

  <div class="layout">
    <div class="tcard tw">
      @if (loading()) { <p class="p-4 text-sm muted">Loading…</p> }
      @else if (tab === 'ISSUE') {
        @if (!data()?.issues?.length) { <p class="p-4 text-sm muted">No system issues yet. Use “Report a problem” when something does not work.</p> }
        @else {
          <table><thead><tr><th>Ref</th><th>Title</th><th>Priority</th><th>Status</th><th>Time</th><th>Raised by</th><th>Raised</th></tr></thead>
          <tbody>@for (r of data()!.issues; track r.id) {
            <tr [class.sel]="sel === r.id" (click)="sel = r.id" tabindex="0" (keydown.enter)="sel = r.id">
              <td><b>{{ r.ref_no }}</b></td><td>{{ r.title }}</td>
              <td><span class="chip" [ngClass]="pTone(r.priority)">{{ pLabel(r.priority) }}</span></td>
              <td><span class="chip" [ngClass]="sTone(r.status)">{{ sLabel(r.status) }}</span></td>
              <td [class.err]="r.breached">{{ r.breached ? '⚠ ' : '' }}{{ left(r) }}</td>
              <td>{{ r.raised_by_name }}</td><td>{{ r.created_at }}</td>
            </tr>}</tbody></table>
        }
      } @else {
        @if (!data()?.feedback?.length) { <p class="p-4 text-sm muted">No feedback yet.</p> }
        @else {
          <table><thead><tr><th>Ref</th><th>Title</th><th>Category</th><th>Status</th><th>Rating</th><th>Raised by</th><th>Raised</th></tr></thead>
          <tbody>@for (r of data()!.feedback; track r.id) {
            <tr [class.sel]="sel === r.id" (click)="sel = r.id" tabindex="0" (keydown.enter)="sel = r.id">
              <td><b>{{ r.ref_no }}</b></td><td>{{ r.title || '—' }}</td><td>{{ r.category || '—' }}</td>
              <td><span class="chip" [ngClass]="sTone(r.status)">{{ sLabel(r.status) }}</span></td>
              <td>{{ r.rating ? r.rating + ' / 5' : '—' }}</td><td>{{ r.raised_by_name }}</td><td>{{ r.created_at }}</td>
            </tr>}</tbody></table>
        }
      }
    </div>
    <div class="tcard">
      @if (sel) { <app-support-detail [kind]="tab" [id]="sel" (changed)="load()" /> }
      @else { <p class="p-4 text-sm muted">Choose a request to see its timeline and replies.</p> }
    </div>
  </div>
</div>`
})
export class MyRequestsComponent implements OnInit {
  incidents = signal<any[]>([]);
  data = signal<any>(null); opts = signal<any>(null); loading = signal(true); busy = signal(false); msg = signal('');
  tab: 'ISSUE' | 'FEEDBACK' = 'ISSUE'; sel: number | null = null; form: '' | 'ISSUE' | 'FEEDBACK' = '';
  issue = this.blankIssue(); fb = this.blankFb();
  sLabel = (s: string) => STATUS_LABEL[s] || s; pLabel = (p: string) => PRIORITY_LABEL[p] || p;
  sTone = statusTone; pTone = priorityTone; left = timeLeft;
  constructor(private api: ApiService, private route: ActivatedRoute) {}
  ngOnInit() {
    this.api.get<any>('/support/options').subscribe({ next: r => this.opts.set(r.data) });
    const open = this.route.snapshot.queryParamMap.get('open');
    if (open) { const [k, id] = open.split('-'); if (k === 'FEEDBACK' || k === 'ISSUE') { this.tab = k; this.sel = Number(id) || null; } }
    this.load();
    this.loadIncidents();
  }
  loadIncidents() { this.api.get<any>('/support/incidents').subscribe({ next: r => this.incidents.set(r.data || []), error: () => {} }); }
  follow(i: any) {
    this.api.post<any>(`/support/incidents/${i.id}/follow`, { follow: !i.following }).subscribe({
      next: r => { this.msg.set(r.message); this.loadIncidents(); }, error: e => this.msg.set('⚠ ' + (e?.error?.message || 'That did not work.')) });
  }
  blankIssue() { return { module: '', impact: '', title: '', description: '', steps: '', sample: false, pageUrl: '', clientInfo: '' }; }
  blankFb() { return { category: '', module: '', title: '', description: '', rating: 0, sample: false }; }
  suggest(i: string) { return i === 'MANY_BLOCKED' || i === 'SECURITY' ? 'P1' : i === 'BLOCKED' ? 'P2' : i === 'WORKAROUND' ? 'P3' : 'P4'; }
  load() {
    this.api.get<any>('/support/mine').subscribe({ next: r => { this.data.set(r.data); this.loading.set(false); }, error: () => this.loading.set(false) });
  }
  submitIssue() {
    this.busy.set(true);
    const body = { ...this.issue, pageUrl: location.pathname, clientInfo: navigator.userAgent.slice(0, 250) };
    this.api.post<any>('/support/issues', body).subscribe({
      next: r => { this.busy.set(false); this.msg.set(`Submitted as ${r.data.ref_no} (${r.data.priority}). You can follow it below.`); this.form = ''; this.issue = this.blankIssue(); this.tab = 'ISSUE'; this.sel = r.data.id; this.load(); },
      error: e => { this.busy.set(false); this.msg.set('⚠ ' + (e?.error?.message || 'It could not be submitted.')); } });
  }
  submitFeedback() {
    this.busy.set(true);
    this.api.post<any>('/support/feedback', this.fb).subscribe({
      next: r => { this.busy.set(false); this.msg.set(`Thank you. Saved as ${r.data.ref_no}.`); this.form = ''; this.fb = this.blankFb(); this.tab = 'FEEDBACK'; this.sel = r.data.id; this.load(); },
      error: e => { this.busy.set(false); this.msg.set('⚠ ' + (e?.error?.message || 'It could not be submitted.')); } });
  }
}
