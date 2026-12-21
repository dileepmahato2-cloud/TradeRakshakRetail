import { Component, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

/** Super Admin: distributor applications from the sign-in page, to approve or reject with a reason. */
@Component({
  selector: 'app-registrations-desk',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .kpis{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px}
    @media (max-width:640px){.kpis{grid-template-columns:repeat(1,minmax(0,1fr))}}
    .kpi{padding:10px 12px;text-align:left;cursor:pointer}
    .kpi.on{outline:2px solid var(--primary)}
    .kpi .n{font-size:22px;font-weight:700}
    .tw{overflow-x:auto}
    table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:8px 10px;border-bottom:1px solid var(--border)}
    .err{color:var(--tx-dc2626, #DC2626)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Registrations</h1>
    <p class="text-sm text-slate-400 mt-1">Distributor applications from the sign-in page. Retail accounts are active at once and are not listed here.
      Both the email and the mobile of every applicant were verified with a code.</p>
  </div>
  @if (error()) { <p class="text-sm err" role="alert">⚠ {{ error() }}</p> }
  @if (msg()) { <p class="text-sm" role="status">✔ {{ msg() }}</p> }
  <div class="kpis">
    @for (k of filters; track k.key) {
      <button type="button" class="tcard kpi" [class.on]="decision === k.key" (click)="decision = k.key; page = 1; load()" [attr.aria-pressed]="decision === k.key">
        <div class="text-xs muted">{{ k.label }}</div>
        <div class="n">{{ data()?.counts?.[k.key] ?? '…' }}</div>
      </button>
    }
  </div>
  <div class="tcard tw">
    <table>
      <thead><tr><th>Reference</th><th>Applied</th><th>Name</th><th>Email</th><th>Mobile</th><th>User ID</th><th>Status</th><th>Decided</th><th></th></tr></thead>
      <tbody>
        @for (r of data()?.rows || []; track r.id) {
          <tr>
            <td class="font-semibold">{{ r.ref_no }}</td>
            <td>{{ r.created_at | date:'d MMM y, h:mm a':'+0530' }}</td>
            <td>{{ r.full_name }}</td>
            <td>{{ r.email }}</td>
            <td>{{ r.mobile }}</td>
            <td>{{ r.user_code }}</td>
            <td><span class="mk" [ngClass]="mark(r.decision)">{{ label(r.decision) }}</span></td>
            <td>@if (r.decided_at) { {{ r.decided_at | date:'d MMM y':'+0530' }} by {{ r.decided_by }} }@if (r.reject_reason) { <div class="text-xs muted whitespace-normal max-w-xs">Reason: {{ r.reject_reason }}</div> }</td>
            <td>
              @if (r.decision === 'PENDING') {
                @if (rejecting() === r.id) {
                  <div class="flex gap-2 items-center">
                    <label class="sr-only" [for]="'why-' + r.id">Reason</label>
                    <input [id]="'why-' + r.id" class="input text-sm" [(ngModel)]="reason" placeholder="Reason the applicant will see" maxlength="500">
                    <button type="button" class="btn-secondary" [disabled]="busy() || !reason.trim()" (click)="decide(r, false)">Reject</button>
                    <button type="button" class="btn-secondary" (click)="rejecting.set(0)">Back</button>
                  </div>
                } @else {
                  <button type="button" class="btn-primary mr-2" [disabled]="busy()" (click)="decide(r, true)">✔ Approve</button>
                  <button type="button" class="btn-secondary" [disabled]="busy()" (click)="rejecting.set(r.id); reason = ''">✕ Reject</button>
                }
              }
            </td>
          </tr>
        } @empty {
          <tr><td colspan="9" class="p-4 text-sm muted">No applications here.</td></tr>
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
</div>
  `
})
export class RegistrationsDeskComponent {
  readonly filters = [{ key: 'PENDING', label: 'Waiting for a decision' }, { key: 'APPROVED', label: 'Approved' }, { key: 'REJECTED', label: 'Rejected' }];
  decision = 'PENDING';
  page = 1;
  reason = '';
  data = signal<any>(null);
  error = signal('');
  msg = signal('');
  busy = signal(false);
  rejecting = signal(0);

  constructor(private api: ApiService) { this.load(); }

  pages() { const d = this.data(); return d ? Math.max(1, Math.ceil(d.total / d.pageSize)) : 1; }
  label(d: string) { return ({ PENDING: '◆ Pending', APPROVED: '▲ Approved', REJECTED: '▼ Rejected' } as any)[d] || d; }
  mark(d: string) { return d === 'APPROVED' ? 'mk-up' : d === 'REJECTED' ? 'mk-down' : 'mk-warn'; }

  load() {
    this.api.get<any>('/registration-desk', { decision: this.decision, page: this.page }).subscribe({
      next: r => { this.data.set(r.data); this.error.set(''); },
      error: e => this.error.set(e.error?.message || 'Could not load the applications.'),
    });
  }

  decide(r: any, approve: boolean) {
    this.busy.set(true); this.msg.set(''); this.error.set('');
    const call = approve ? this.api.post<any>(`/registration-desk/${r.id}/approve`, {}) : this.api.post<any>(`/registration-desk/${r.id}/reject`, { reason: this.reason.trim() });
    call.subscribe({
      next: () => {
        this.busy.set(false); this.rejecting.set(0);
        this.msg.set(`${r.ref_no} ${approve ? 'approved' : 'rejected'}. The applicant has been told.`);
        window.dispatchEvent(new Event('tr-registrations-changed'));
        this.load();
      },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'Could not save the decision.'); },
    });
  }
}
