import { Component, EventEmitter, Input, OnChanges, Output, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { CHIP_CSS, PRIORITY_LABEL, STATUS_LABEL, priorityTone, statusTone, timeLeft } from './support-ui';

/**
 * One request (Phase 6): details, timeline, replies. The raiser can reply, reopen within 7 days and rate;
 * the desk can assign, move, re-prioritise (with a reason) and add staff-only notes. The server decides who
 * sees what; this only shows what came back.
 */
@Component({
  selector: 'app-support-detail',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [CHIP_CSS + `
    .grid2{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:6px 16px}
    @media (max-width:640px){.grid2{grid-template-columns:1fr}}
    .k{font-size:12px}
    .v{font-size:13.5px;overflow-wrap:anywhere}
    .msg{border:1px solid var(--border);border-radius:10px;padding:8px 10px}
    .msg.internal{border-style:dashed}
    textarea,select,input[type=text]{width:100%}
    .err{color:var(--danger-text)}
  `],
  template: `
@if (loading()) { <p class="p-4 text-sm muted">Loading…</p> }
@if (!loading() && error()) { <p class="p-4 text-sm err" role="alert">⚠ {{ error() }}</p> }
@if (!loading() && !error() && d(); as d) {
  <div class="p-4 space-y-4">
    <div class="flex flex-wrap items-center gap-2">
      <b class="text-base">{{ d.ticket.ref_no }}</b>
      @if (d.kind === 'ISSUE') { <span class="chip" [ngClass]="pTone(d.ticket.priority)">{{ pLabel(d.ticket.priority) }}</span> }
      @else { <span class="chip purple">Feedback</span> }
      <span class="chip" [ngClass]="sTone(d.ticket.status)">{{ sLabel(d.ticket.status) }}</span>
      @if (d.kind === 'ISSUE' && d.ticket.minutes_left != null) { <span class="text-sm" [class.err]="d.ticket.breached">{{ d.ticket.breached ? '⚠ ' : '' }}{{ left(d.ticket) }}</span> }
      @if (d.ticket.is_sample) { <span class="chip grey">Sample — not in reports</span> }
    </div>
    <h2 class="text-lg font-semibold">{{ d.ticket.title }}</h2>
    <div class="grid2">
      <div><div class="k muted">Module</div><div class="v">{{ d.ticket.category === 'Suggestion' ? d.ticket.section : (d.ticket.category || d.ticket.section || '—') }}</div></div>
      <div><div class="k muted">Raised by</div><div class="v">{{ d.ticket.raised_by_name || '—' }} · {{ d.ticket.created_at }}</div></div>
      <div><div class="k muted">Owner</div><div class="v">{{ d.ticket.assigned_name || 'Not assigned yet' }}</div></div>
      @if (d.kind === 'ISSUE') {
        <div><div class="k muted">Impact</div><div class="v">{{ impactLabel(d.ticket.impact) }}</div></div>
        <div><div class="k muted">First response due</div><div class="v">{{ d.ticket.first_response_at ? 'Answered ' + d.ticket.first_response_at : (d.ticket.response_due | date:'d MMM, HH:mm') }}</div></div>
        <div><div class="k muted">Resolution due</div><div class="v">{{ d.ticket.sla_paused_at ? 'Paused while waiting on you' : (d.ticket.resolution_due | date:'d MMM, HH:mm') }}</div></div>
      } @else {
        <div><div class="k muted">Category</div><div class="v">{{ d.ticket.category }}</div></div>
        <div><div class="k muted">Rating</div><div class="v">{{ d.ticket.rating ? d.ticket.rating + ' of 5' : 'Not given' }}</div></div>
      }
    </div>
    <div><div class="k muted">What happened</div><div class="v whitespace-pre-wrap">{{ d.ticket.description || d.ticket.message }}</div></div>
    @if (d.ticket.steps) { <div><div class="k muted">Steps</div><div class="v whitespace-pre-wrap">{{ d.ticket.steps }}</div></div> }
    @if (d.ticket.resolution) { <div><div class="k muted">Resolution</div><div class="v whitespace-pre-wrap">{{ d.ticket.resolution }}</div></div> }
    @if (d.ticket.merged_into) { <div><div class="k muted">Merged</div><div class="v">⇢ {{ d.ticket.resolution }}</div></div> }
    @if (d.ticket.decision_reason) { <div><div class="k muted">Reason</div><div class="v">{{ d.ticket.decision_reason }}</div></div> }

    @if (d.desk) {
      <div class="tcard p-3 space-y-3">
        <div class="font-semibold text-sm">Desk actions</div>
        <div class="flex flex-wrap gap-2 items-end">
          @if (!d.ticket.assigned_to || d.ticket.assigned_to !== d.me_id) { <button class="btn-secondary" (click)="save({ assignToMe: true })">Assign to me</button> }
          @if (d.next.length) {
            <label class="text-sm">Move to
              <select [(ngModel)]="nextStatus" class="ml-1">
                <option value="">—</option>
                @for (s of d.next; track s) { <option [value]="s">{{ sLabel(s) }}</option> }
              </select>
            </label>
          }
          @if (d.kind === 'ISSUE') {
            <label class="text-sm">Priority
              <select [(ngModel)]="priority" class="ml-1">
                @for (p of ['P1','P2','P3','P4']; track p) { <option [value]="p">{{ pLabel(p) }}</option> }
              </select>
            </label>
          }
        </div>
        @if (nextStatus === 'RESOLVED') { <label class="block text-sm">What was done *<textarea rows="2" [(ngModel)]="resolution"></textarea></label> }
        @if (needsReason()) { <label class="block text-sm">Reason * <span class="muted">(kept in the timeline)</span><input type="text" [(ngModel)]="reason" maxlength="500"></label> }
        <button class="btn-primary" [disabled]="busy() || (!nextStatus && priority === d.ticket.priority)" (click)="save({ status: nextStatus, priority, reason, resolution })">Save</button>
        @if (d.kind === 'ISSUE' && !d.ticket.merged_into && d.ticket.status !== 'CLOSED' && d.ticket.status !== 'RESOLVED') {
          <div class="flex flex-wrap gap-2 items-end border-t pt-3" style="border-color:var(--border)">
            <label class="text-sm">Duplicate of <input type="text" [(ngModel)]="mergeInto" placeholder="SI-2612-0001" maxlength="20" class="ml-1" style="width:140px"></label>
            <button class="btn-secondary" [disabled]="busy() || mergeInto.trim().length < 6" (click)="merge()">Merge and close</button>
            <span class="text-xs muted">The raiser is told which number to follow.</span>
          </div>
        }
      </div>
    }

    <div>
      <div class="font-semibold text-sm mb-2">Timeline</div>
      <ol class="space-y-1 text-sm">
        @for (h of d.timeline; track $index) {
          <li><span class="muted">{{ h.changed_at | date:'d MMM, HH:mm' }}</span> · {{ h.from_status ? sLabel(h.from_status) + ' → ' : '' }}<b>{{ sLabel(h.to_status) }}</b>
            @if (h.changed_by_name) { <span class="muted"> by {{ h.changed_by_name }}</span> }
            @if (h.reason) { <span class="muted"> — {{ h.reason }}</span> }</li>
        }
      </ol>
    </div>

    <div class="space-y-2">
      <div class="font-semibold text-sm">Replies</div>
      @if (!d.messages.length) { <p class="text-sm muted">No replies yet.</p> }
      @for (m of d.messages; track m.id) {
        <div class="msg" [class.internal]="m.is_internal">
          <div class="text-xs muted">{{ m.sender_name || 'Someone' }} · {{ m.created_at }}{{ m.is_internal ? ' · staff-only note' : '' }}</div>
          <div class="text-sm whitespace-pre-wrap mt-1">{{ m.message }}</div>
        </div>
      }
      @if (d.ticket.status !== 'CLOSED') {
        <label class="block text-sm">Reply<textarea rows="3" [(ngModel)]="reply" maxlength="5000"></textarea></label>
        <div class="flex flex-wrap gap-3 items-center">
          @if (d.desk) { <label class="text-sm"><input type="checkbox" [(ngModel)]="internal"> Staff-only note (the raiser never sees it)</label> }
          <button class="btn-primary" [disabled]="busy() || !reply.trim()" (click)="send()">Send reply</button>
        </div>
      }
    </div>

    @if (d.can_reopen) {
      <div class="tcard p-3 space-y-2">
        <div class="text-sm">Not fixed? You can reopen it within 7 days of it being resolved.</div>
        <input type="text" [(ngModel)]="reopenReason" placeholder="What is still wrong?" maxlength="500">
        <button class="btn-secondary" [disabled]="busy()" (click)="reopen()">Reopen</button>
      </div>
    }
    @if (d.can_rate) {
      <div class="tcard p-3 space-y-2">
        <div class="text-sm">How satisfied are you with the help you got?</div>
        <div class="flex gap-2 flex-wrap" role="group" aria-label="Satisfaction from 1 to 5">
          @for (n of [1,2,3,4,5]; track n) { <button class="btn-secondary" (click)="rate(n)">{{ n }} {{ n === 1 ? '(poor)' : n === 5 ? '(great)' : '' }}</button> }
        </div>
      </div>
    }
    @if (d.ticket.satisfaction_rating) { <p class="text-sm muted">You rated this {{ d.ticket.satisfaction_rating }} of 5.</p> }
    @if (msg()) { <p class="text-sm" role="status">{{ msg() }}</p> }
  </div>
}`
})
export class SupportDetailComponent implements OnChanges {
  @Input() kind: 'ISSUE' | 'FEEDBACK' = 'ISSUE';
  @Input() id = 0;
    @Output() changed = new EventEmitter<void>();
  d = signal<any>(null); loading = signal(true); error = signal(''); busy = signal(false); msg = signal('');
  reply = ''; internal = false; nextStatus = ''; priority = ''; reason = ''; resolution = ''; reopenReason = '';
  sLabel = (s: string) => STATUS_LABEL[s] || s; pLabel = (p: string) => PRIORITY_LABEL[p] || p;
  sTone = statusTone; pTone = priorityTone; left = timeLeft;
  impactLabel = (i: string) => ({ MANY_BLOCKED: 'Many people cannot work', BLOCKED: 'The raiser cannot work', WORKAROUND: 'Partly broken, workaround exists', COSMETIC: 'Cosmetic or minor', SECURITY: 'Data or security risk' } as Record<string, string>)[i] || i || '—';
  constructor(private api: ApiService) {}
  ngOnChanges() { if (this.id) this.load(); }
  private path() { return `/support/${this.kind === 'ISSUE' ? 'issue' : 'feedback'}/${this.id}`; }
  load() {
    this.loading.set(true); this.error.set('');
    this.api.get<any>(this.path()).subscribe({
      next: r => this.show(r.data), error: e => { this.error.set(e?.error?.message || 'This request could not be opened.'); this.loading.set(false); } });
  }
  private show(data: any) {
    this.d.set(data); this.loading.set(false); this.busy.set(false);
    this.priority = data?.ticket?.priority || ''; this.nextStatus = ''; this.reason = ''; this.resolution = '';
  }
  needsReason(): boolean {
    const d = this.d(); if (!d) return false;
    return (d.kind === 'ISSUE' && this.priority !== d.ticket.priority) || this.nextStatus === 'DECLINED';
  }
  private done(r: any, text: string) { this.show(r.data); this.msg.set(text); this.changed.emit(); }
  private fail(e: any) { this.busy.set(false); this.msg.set('⚠ ' + (e?.error?.message || 'That did not work.')); if (e?.status === 409) this.load(); }
  send() {
    this.busy.set(true);
    this.api.post<any>(this.path() + '/comments', { body: this.reply, internal: this.internal }).subscribe({
      next: r => { this.reply = ''; this.internal = false; this.done(r, 'Reply sent.'); }, error: e => this.fail(e) });
  }
  save(body: any) {
    const d = this.d(); this.busy.set(true);
    const payload = { ...body, version: d.ticket.version };
    if (payload.priority === d.ticket.priority) delete payload.priority;
    this.api.patch<any>(`/support/desk/${this.kind === 'ISSUE' ? 'issue' : 'feedback'}/${this.id}`, payload).subscribe({
      next: r => this.done(r, 'Saved.'), error: e => this.fail(e) });
  }
  mergeInto = '';
  merge() {
    const d = this.d(); this.busy.set(true);
    this.api.post<any>(`/support/desk/issue/${this.id}/merge`, { into: this.mergeInto.trim(), version: d.ticket.version }).subscribe({
      next: r => { this.mergeInto = ''; this.msg.set(r.message); this.changed.emit(); this.load(); }, error: e => this.fail(e) });
  }
  reopen() {
    this.busy.set(true);
    this.api.post<any>(`/support/issue/${this.id}/reopen`, { reason: this.reopenReason }).subscribe({ next: r => this.done(r, 'Reopened.'), error: e => this.fail(e) });
  }
  rate(n: number) {
    this.busy.set(true);
    this.api.post<any>(`/support/issue/${this.id}/rating`, { score: n }).subscribe({ next: r => this.done(r, 'Thank you.'), error: e => this.fail(e) });
  }
}
