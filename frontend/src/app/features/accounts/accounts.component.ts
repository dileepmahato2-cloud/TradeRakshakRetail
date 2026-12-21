import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

interface Row {
  id: number; tr_user_id: string; name: string; email: string; login_name: string; role: string; institute: string | null;
  status: string; locked_until: string | null; failed_logins: number; reason: string | null; changed_at: string | null;
  last_login: string | null; restore_days_left?: number; self: boolean;
}

/**
 * Accounts and status (design v5, section 4). Every change needs a reason and lands in the history. Deleted logins
 * can be restored for 30 days. The server refuses switching off your own login, the last Super Admin and an
 * institute's last Institute Admin; the screen only explains.
 */
@Component({
  selector: 'app-accounts',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse}
    th,td{white-space:nowrap;font-size:12.5px;padding:7px 10px;border-bottom:1px solid var(--border);text-align:left;vertical-align:top}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken)}
    .filters{display:flex;flex-wrap:wrap;gap:8px;align-items:end}
    .field{display:block;font-size:12px;color:var(--text-muted);margin-bottom:4px}
    .chips{display:flex;flex-wrap:wrap;gap:6px}
    .chips button{font-size:12px;padding:4px 10px;border-radius:999px;border:1px solid var(--border);background:var(--surface);color:var(--text)}
    .chips button[aria-pressed=true]{border-color:var(--gold, var(--bd-c9a227, #c9a227));font-weight:700}
    .dialog{position:fixed;inset:0;background:rgba(0,0,0,.55);display:flex;align-items:center;justify-content:center;z-index:60;padding:12px}
    .dialog > div{background:var(--surface);border:1px solid var(--border-strong);border-radius:12px;max-width:560px;width:100%;max-height:90vh;overflow:auto}
    .muted{color:var(--text-muted)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Accounts</h1>
    <p class="text-sm text-slate-400 mt-1 max-w-3xl">Every login you manage, with its status. Each change needs a reason and is kept in the login's history. A deleted login can be restored for {{ restoreDays() }} days; its user ID is never reused.</p>
  </div>

  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up" role="status" style="white-space:normal">{{ message() }}</p> }

  <div class="filters">
    <div><label class="field" for="q">Search</label><input id="q" class="input" [(ngModel)]="q" (keyup.enter)="load()" placeholder="Name, email, user ID"></div>
    <button class="btn-secondary text-sm" (click)="load()">Search</button>
  </div>
  <div class="chips" role="group" aria-label="Filter by status">
    <button [attr.aria-pressed]="status === ''" (click)="status=''; load()">All ({{ total() }})</button>
    @for (s of statuses(); track s) {
      <button [attr.aria-pressed]="status === s" (click)="status=s; load()">{{ label(s) }} ({{ count(s) }})</button>
    }
  </div>

  <div class="tcard wrap">
    <table>
      <thead><tr><th>Name</th><th>User ID</th><th>Role</th><th>Institute</th><th>Status</th><th>Reason</th><th>Last sign-in</th><th>Actions</th></tr></thead>
      <tbody>
        @for (r of rows(); track r.id) {
          <tr>
            <td><b>{{ r.name }}</b><div class="text-xs muted">{{ r.email }}</div></td>
            <td class="text-xs">{{ r.tr_user_id || '–' }}</td>
            <td class="text-xs">{{ roleLabel(r.role) }}</td>
            <td class="text-xs">{{ r.institute || '–' }}</td>
            <td>
              <span class="mk" [ngClass]="markClass(r.status)">{{ label(r.status) }}</span>
              @if (r.locked_until) { <div class="text-xs muted mt-1">Locked until {{ r.locked_until | date:'d MMM HH:mm' }}</div> }
              @if (r.status === 'deleted' && r.restore_days_left != null) { <div class="text-xs muted mt-1">{{ r.restore_days_left }} days left to restore</div> }
            </td>
            <td class="text-xs" style="white-space:normal;min-width:12rem">{{ r.reason || '–' }}</td>
            <td class="text-xs">{{ r.last_login ? (r.last_login | date:'d MMM y, HH:mm') : 'Never' }}</td>
            <td>
              <div class="flex gap-1">
                <button class="btn-secondary text-xs" (click)="history(r)">History</button>
                @if (canEdit() && !r.self && r.status !== 'deleted') { <button class="btn-secondary text-xs" (click)="open(r, 'status')">Change status</button> }
                @if (canEdit() && (r.locked_until || r.status === 'locked')) { <button class="btn-secondary text-xs" (click)="open(r, 'unlock')">Unlock</button> }
                @if (canEdit() && !r.self && r.status !== 'deleted') { <button class="btn-secondary text-xs" (click)="open(r, 'mfa')">Clear two-factor</button> }
                @if (canDelete() && !r.self && r.status !== 'deleted') { <button class="btn-secondary text-xs" (click)="open(r, 'delete')">Delete</button> }
                @if (canDelete() && r.status === 'deleted' && (r.restore_days_left ?? 0) > 0) { <button class="btn-secondary text-xs" (click)="open(r, 'restore')">Restore</button> }
              </div>
            </td>
          </tr>
        } @empty {
          <tr><td colspan="8" class="muted">{{ loading() ? 'Loading…' : 'No logins match.' }}</td></tr>
        }
      </tbody>
    </table>
  </div>
</div>

@if (act(); as a) {
  <div class="dialog" role="dialog" aria-modal="true" [attr.aria-label]="title(a.kind)">
    <div>
      <div class="tcard-head"><span class="tcard-title">{{ title(a.kind) }} — {{ a.row.name }}</span></div>
      <form class="tcard-body space-y-3" (ngSubmit)="submit()">
        @if (a.kind === 'status') {
          <div><label class="field" for="ns">New status</label>
            <select id="ns" name="ns" class="input" [(ngModel)]="newStatus">
              @for (s of settable(a.row.status); track s) { <option [value]="s">{{ label(s) }}</option> }
            </select></div>
          <p class="text-xs muted">{{ explain(newStatus) }}</p>
        }
        @if (a.kind === 'delete') { <p class="text-sm">The login stops working at once. It can be restored for {{ restoreDays() }} days, back to the status it had.</p> }
        @if (a.kind === 'mfa') { <p class="text-sm">For a lost phone. The login sets two-factor up again at its next sign-in.</p> }
        <div><label class="field" for="why">Reason (kept in the history)</label>
          <textarea id="why" name="why" class="input w-full" rows="3" [(ngModel)]="reason" required minlength="5"></textarea></div>
        <div class="flex gap-2 justify-end">
          <button type="button" class="btn-secondary text-sm" (click)="act.set(null)">Cancel</button>
          <button class="btn-primary text-sm" [disabled]="busy() || reason.trim().length < 5">{{ title(a.kind) }}</button>
        </div>
      </form>
    </div>
  </div>
}

@if (hist(); as h) {
  <div class="dialog" role="dialog" aria-modal="true" aria-label="Status history">
    <div>
      <div class="tcard-head"><span class="tcard-title">Status history — {{ h.name }}</span>
        <button class="btn-secondary text-xs" (click)="hist.set(null)">Close</button></div>
      <div class="tcard-body wrap">
        <table>
          <thead><tr><th>When</th><th>From</th><th>To</th><th>Reason</th><th>By</th></tr></thead>
          <tbody>
            @for (e of h.rows; track $index) {
              <tr><td class="text-xs">{{ e.changed_at | date:'d MMM y, HH:mm' }}</td><td>{{ label(e.old_status) }}</td><td>{{ label(e.new_status) }}</td>
                  <td class="text-xs" style="white-space:normal">{{ e.reason }}</td><td class="text-xs">{{ e.changed_by || '–' }}</td></tr>
            } @empty { <tr><td colspan="5" class="muted">No changes recorded yet.</td></tr> }
          </tbody>
        </table>
      </div>
    </div>
  </div>
}
  `,
})
export class AccountsComponent implements OnInit {
  readonly rows = signal<Row[]>([]);
  readonly all = signal<Row[]>([]);
  readonly statuses = signal<string[]>(['pending', 'active', 'locked', 'inactive', 'suspended', 'deleted']);
  readonly restoreDays = signal(30);
  readonly canEdit = signal(false);
  readonly canDelete = signal(false);
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly message = signal('');
  readonly act = signal<{ row: Row; kind: 'status' | 'unlock' | 'delete' | 'restore' | 'mfa' } | null>(null);
  readonly hist = signal<{ name: string; rows: any[] } | null>(null);
  readonly total = computed(() => this.all().length);
  q = ''; status = ''; newStatus = 'active'; reason = '';

  constructor(private api: ApiService) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    this.loading.set(true); this.error.set('');
    const params: Record<string, string> = {};
    if (this.q.trim()) params['q'] = this.q.trim();
    this.api.get<any>('/accounts', params).subscribe({
      next: r => {
        const d = r.data;
        this.all.set(d.rows);
        this.rows.set(this.status ? d.rows.filter((x: Row) => x.status === this.status) : d.rows);
        this.statuses.set(d.statuses); this.restoreDays.set(d.restore_days);
        this.canEdit.set(d.can_edit); this.canDelete.set(d.can_delete);
        this.loading.set(false);
      },
      error: e => { this.loading.set(false); this.error.set(e.error?.message || 'Could not load accounts.'); },
    });
  }

  count(s: string): number { return this.all().filter(r => r.status === s).length; }

  open(row: Row, kind: 'status' | 'unlock' | 'delete' | 'restore' | 'mfa'): void {
    this.reason = ''; this.message.set(''); this.error.set('');
    this.newStatus = this.settable(row.status)[0];
    this.act.set({ row, kind });
  }

  settable(current: string): string[] { return ['active', 'pending', 'locked', 'inactive', 'suspended'].filter(s => s !== current); }

  submit(): void {
    const a = this.act(); if (!a) return;
    const path = { status: 'status', unlock: 'unlock', delete: 'delete', restore: 'restore', mfa: 'reset-two-factor' }[a.kind];
    const body: any = { reason: this.reason.trim() };
    if (a.kind === 'status') body.status = this.newStatus;
    this.busy.set(true);
    this.api.post<any>(`/accounts/${a.row.id}/${path}`, body).subscribe({
      next: r => { this.busy.set(false); this.act.set(null); this.message.set(r.message || 'Done.'); this.load(); },
      error: e => { this.busy.set(false); this.act.set(null); this.error.set(e.error?.message || 'That was refused.'); },
    });
  }

  history(r: Row): void {
    this.api.get<any>(`/accounts/${r.id}/history`).subscribe({
      next: res => this.hist.set({ name: r.name, rows: res.data }),
      error: e => this.error.set(e.error?.message || 'Could not load the history.'),
    });
  }

  label(s: string): string { return s ? s.charAt(0).toUpperCase() + s.slice(1) : '–'; }
  roleLabel(r: string): string {
    return ({ SUPER_ADMIN: 'Super Admin', ADMIN: 'Admin', STAFF: 'Employee', RETAIL: 'Retail', INSTITUTE: 'Institute Admin',
      FACILITATOR: 'Facilitator', STUDENT: 'Student', DISTRIBUTOR: 'Distributor' } as Record<string, string>)[r] || r;
  }
  markClass(s: string): string {
    return s === 'active' ? 'mk-up' : s === 'suspended' || s === 'deleted' ? 'mk-down' : s === 'locked' || s === 'pending' ? 'mk-warn' : 'mk-off';
  }
  title(k: string): string {
    return ({ status: 'Change status', unlock: 'Unlock', delete: 'Delete', restore: 'Restore', mfa: 'Clear two-factor' } as Record<string, string>)[k];
  }
  explain(s: string): string {
    return ({
      active: 'Can sign in and use what the role allows.',
      pending: 'Created but not yet approved; cannot sign in.',
      locked: 'Cannot sign in until unlocked (as after too many wrong passwords).',
      inactive: 'Switched off for now (e.g. a plan or course ended); data is kept.',
      suspended: 'Stopped for a reason such as misuse or non-payment; broker connections are paused.',
    } as Record<string, string>)[s] || '';
  }
}
