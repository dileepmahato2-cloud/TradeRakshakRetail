import { Component, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

/**
 * Enquiries and demos: demo bookings from the sign-in page. Super Admin and Admins see all of them and
 * assign them; an employee sees the ones assigned to them. Every change is written to the audit log.
 */
@Component({
  selector: 'app-demo-desk',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .kpis{display:grid;grid-template-columns:repeat(5,minmax(0,1fr));gap:10px}
    @media (max-width:900px){.kpis{grid-template-columns:repeat(3,minmax(0,1fr))}}
    @media (max-width:520px){.kpis{grid-template-columns:repeat(2,minmax(0,1fr))}}
    .kpi{padding:10px 12px;text-align:left;cursor:pointer}
    .kpi.on{outline:2px solid var(--primary)}
    .kpi .n{font-size:22px;font-weight:700}
    .tw{overflow-x:auto}
    table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:8px 10px;border-bottom:1px solid var(--border)}
    tbody tr{cursor:pointer}
    tbody tr:hover,tbody tr.sel{background:rgb(37 99 235 / .07)}
    .err{color:var(--tx-dc2626, #DC2626)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Enquiries and demos</h1>
    <p class="text-sm text-slate-400 mt-1">Demo bookings made from the sign-in page, times in India time. Each booker verified their email or mobile with a code.</p>
  </div>
  @if (error()) { <p class="text-sm err" role="alert">⚠ {{ error() }}</p> }
  @if (msg()) { <p class="text-sm" role="status">✔ {{ msg() }}</p> }
  <div class="kpis">
    @for (s of statuses; track s) {
      <button type="button" class="tcard kpi" [class.on]="status === s" [attr.aria-pressed]="status === s" (click)="status = status === s ? '' : s; page = 1; load()">
        <div class="text-xs muted">{{ label(s) }}</div><div class="n">{{ data()?.counts?.[s] || 0 }}</div>
      </button>
    }
  </div>
  <div class="flex flex-wrap gap-2 items-center">
    <label class="text-sm" for="dq">Search</label>
    <input id="dq" class="input text-sm" [(ngModel)]="q" (keyup.enter)="page = 1; load()" placeholder="Name or reference">
    <button type="button" class="btn-secondary" (click)="page = 1; load()">Search</button>
    @if (status) { <button type="button" class="btn-secondary" (click)="status = ''; load()">Show all statuses</button> }
  </div>
  <div class="tcard tw">
    <table>
      <thead><tr><th>Reference</th><th>When</th><th>Name</th><th>Email</th><th>Mobile</th><th>Mode</th><th>Status</th><th>Assigned to</th><th>Reminders</th></tr></thead>
      <tbody>
        @for (r of data()?.rows || []; track r.id) {
          <tr [class.sel]="sel()?.id === r.id" (click)="open(r)" tabindex="0" (keyup.enter)="open(r)">
            <td class="font-semibold">{{ r.ref_no }}</td>
            <td>{{ r.slot_label }}</td>
            <td>{{ r.full_name }}</td>
            <td>{{ r.email }}</td>
            <td>{{ r.mobile }}</td>
            <td>{{ r.mode === 'IN_PERSON' ? 'In person' : 'Online' }}</td>
            <td><span class="mk" [ngClass]="mark(r.status)">{{ label(r.status) }}</span></td>
            <td>{{ r.assigned_name || '—' }}</td>
            <td>{{ r.reminder_day_at ? '✔ day' : '○ day' }} · {{ r.reminder_hour_at ? '✔ hour' : '○ hour' }}</td>
          </tr>
        } @empty {
          <tr><td colspan="9" class="p-4 text-sm muted">No demo bookings here.</td></tr>
        }
      </tbody>
    </table>
  </div>
  @if ((data()?.total || 0) > (data()?.pageSize || 20)) {
    <div class="flex gap-2 items-center text-sm">
      <button type="button" class="btn-secondary" [disabled]="page <= 1" (click)="page = page - 1; load()">‹ Previous</button>
      <span>Page {{ page }} of {{ pages() }}</span>
      <button type="button" class="btn-secondary" [disabled]="page >= pages()" (click)="page = page + 1; load()">Next ›</button>
    </div>
  }

  @if (sel(); as s) {
    <div class="tcard p-4 space-y-3" role="region" [attr.aria-label]="'Demo ' + s.ref_no">
      <div class="flex justify-between items-start gap-2">
        <h2 class="font-semibold">{{ s.ref_no }} · {{ s.full_name }}</h2>
        <button type="button" class="btn-secondary" (click)="sel.set(null)" aria-label="Close">✕</button>
      </div>
      <div class="grid sm:grid-cols-3 gap-3">
        <label class="text-sm block">Status
          <select class="input mt-1 w-full" [(ngModel)]="edit.status">@for (x of statuses; track x) { <option [value]="x">{{ label(x) }}</option> }</select>
        </label>
        @if (data()?.mayAssign) {
          <label class="text-sm block">Assigned to
            <select class="input mt-1 w-full" [(ngModel)]="edit.assignedTo">
              <option [ngValue]="null">Nobody</option>
              @for (u of data()?.staff || []; track u.id) { <option [ngValue]="u.id">{{ u.name }}</option> }
            </select>
          </label>
        }
        <label class="text-sm block sm:col-span-3">Outcome note
          <textarea class="input mt-1 w-full" rows="3" maxlength="2000" [(ngModel)]="edit.outcomeNote" placeholder="What happened in the demo, next contact…"></textarea>
        </label>
      </div>
      <button type="button" class="btn-primary" [disabled]="busy()" (click)="save(s)">Save</button>
      <div>
        <h3 class="text-sm font-semibold mt-2 mb-1">History</h3>
        <div class="tw"><table><thead><tr><th>Time</th><th>By</th><th>Change</th><th>Detail</th></tr></thead><tbody>
          @for (h of history(); track $index) {
            <tr><td>{{ h.at | date:'d MMM y, h:mm a':'+0530' }}</td><td>{{ h.actor_name || 'Booker' }}</td><td>{{ h.action }}</td><td class="text-xs">{{ h.detail }}</td></tr>
          } @empty { <tr><td colspan="4" class="p-2 text-sm muted">No changes yet.</td></tr> }
        </tbody></table></div>
      </div>
    </div>
  }
</div>
  `
})
export class DemoDeskComponent {
  readonly statuses = ['REQUESTED', 'CONFIRMED', 'COMPLETED', 'NO_SHOW', 'CANCELLED'];
  status = '';
  q = '';
  page = 1;
  edit: { status: string; assignedTo: number | null; outcomeNote: string } = { status: '', assignedTo: null, outcomeNote: '' };
  data = signal<any>(null);
  sel = signal<any>(null);
  history = signal<any[]>([]);
  error = signal('');
  msg = signal('');
  busy = signal(false);

  constructor(private api: ApiService) { this.load(); }

  pages() { const d = this.data(); return d ? Math.max(1, Math.ceil(d.total / d.pageSize)) : 1; }
  label(s: string) { return ({ REQUESTED: '◆ Requested', CONFIRMED: '▲ Confirmed', COMPLETED: '✔ Completed', NO_SHOW: '○ No-show', CANCELLED: '▼ Cancelled' } as any)[s] || s; }
  mark(s: string) { return s === 'CONFIRMED' || s === 'COMPLETED' ? 'mk-up' : s === 'CANCELLED' ? 'mk-down' : s === 'NO_SHOW' ? 'mk-off' : 'mk-warn'; }

  load() {
    const p: Record<string, string | number> = { page: this.page };
    if (this.status) p['status'] = this.status;
    if (this.q.trim()) p['q'] = this.q.trim();
    this.api.get<any>('/demo-desk', p).subscribe({
      next: r => { this.data.set(r.data); this.error.set(''); },
      error: e => this.error.set(e.error?.message || 'Could not load the demos.'),
    });
  }

  open(r: any) {
    this.sel.set(r); this.msg.set('');
    this.edit = { status: r.status, assignedTo: r.assigned_to ?? null, outcomeNote: r.outcome_note || '' };
    this.api.get<any>(`/demo-desk/${r.id}/history`).subscribe({ next: x => this.history.set(x.data || []), error: () => this.history.set([]) });
  }

  save(s: any) {
    const body: any = {};
    if (this.edit.status !== s.status) body.status = this.edit.status;
    if (this.data()?.mayAssign && (this.edit.assignedTo ?? null) !== (s.assigned_to ?? null)) body.assignedTo = this.edit.assignedTo;
    if ((this.edit.outcomeNote || '') !== (s.outcome_note || '')) body.outcomeNote = this.edit.outcomeNote;
    if (!Object.keys(body).length) { this.msg.set('Nothing changed.'); return; }
    this.busy.set(true); this.error.set('');
    this.api.put<any>(`/demo-desk/${s.id}`, body).subscribe({
      next: () => { this.busy.set(false); this.msg.set(`${s.ref_no} saved.`); this.load(); this.open({ ...s, ...this.toRow(body, s) }); },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'Could not save.'); },
    });
  }

  private toRow(body: any, s: any) {
    return { status: body.status ?? s.status, assigned_to: 'assignedTo' in body ? body.assignedTo : s.assigned_to, outcome_note: 'outcomeNote' in body ? body.outcomeNote : s.outcome_note };
  }
}
