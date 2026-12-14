import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

interface Column { key: string; label: string; }

const STATES: Record<string, { label: string; badge: string }> = {
  ACTIVE:     { label: 'Signed in now', badge: 'badge-green' },
  SIGNED_OUT: { label: 'Signed out',    badge: 'badge-blue' },
  EXPIRED:    { label: 'Session over',  badge: 'badge-blue' },
  ENDED:      { label: 'Ended by a reset or switch-off', badge: 'badge-yellow' },
  REFUSED:    { label: 'Refused',       badge: 'badge-red' },
};

/** Two lists that work the same way: who signed in (/login-activity) and who changed what (/audit-log). */
@Component({
  selector: 'app-activity',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .wrap{overflow:auto;max-height:70vh}
    th,td{white-space:nowrap}
    thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:1}
    .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:flex-end}
    .bar label{font-size:12px;color:var(--text-muted)}
    .bar .input{display:block;margin-top:3px;width:auto}
    .off{color:var(--text-faint)}
    .long{max-width:420px;overflow:hidden;text-overflow:ellipsis}
  `],
  template: `
<div class="p-4 sm:p-6">
  <p class="text-sm text-slate-400 mb-4">
    @if (logins) { Every attempt to sign in, with the reason when it was refused. Times are Indian time; the last active time is saved about once a minute. }
    @else { What administrators and institutes changed, and who downloaded what. Entries cannot be changed or deleted. }
  </p>
  <form class="card mb-4 bar" (ngSubmit)="load(0)">
    <label>From<input type="date" class="input" name="from" [(ngModel)]="from"></label>
    <label>To<input type="date" class="input" name="to" [(ngModel)]="to"></label>
    <label>{{ logins ? 'Result' : 'Action' }}
      <select class="input" name="pick" [(ngModel)]="pick">
        <option value="">All</option>
        @if (logins) { <option value="active">Signed in now</option><option value="success">Successful</option><option value="refused">Refused</option> }
        @else { @for (a of actions(); track a) { <option [value]="a">{{ words(a) }}</option> } }
      </select></label>
    <label>Search<input class="input" name="search" [(ngModel)]="search" [placeholder]="logins ? 'Name, email or address' : 'Who or what'"></label>
    <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Show</button>
    <button type="button" class="btn-secondary text-sm" (click)="reset()" [disabled]="busy()">Clear</button>
  </form>

  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }

  <div class="card">
    <div class="wrap"><table class="table-base">
      <thead><tr>@for (c of columns(); track c.key) { <th>{{ c.label }}</th> }</tr></thead>
      <tbody>
        @for (r of rows(); track r.id) {
          <tr>
            @for (c of columns(); track c.key) {
              @if (c.key === 'state') { <td><span class="badge" [ngClass]="state(r).badge">{{ state(r).label }}</span></td> }
              @else if (c.key === 'action') { <td>{{ words(r.action) }}</td> }
              @else if (c.key === 'device') { <td [title]="r.device">{{ device(r.device) }}</td> }
              @else if (c.key === 'detail') { <td class="long" [title]="detail(r.detail)">{{ detail(r.detail) }}</td> }
              @else { <td>{{ r[c.key] || '-' }}</td> }
            }
          </tr>
        }
        @if (!rows().length) { <tr><td class="off" [attr.colspan]="columns().length">{{ busy() ? 'Loading...' : 'Nothing to show for this choice.' }}</td></tr> }
      </tbody>
    </table></div>
    <div class="bar mt-3" style="align-items:center">
      <span class="text-sm flex-1">{{ total() ? first() + ' to ' + last() + ' of ' + total() : '' }}</span>
      <button class="btn-secondary text-sm" (click)="load(page() - 1)" [disabled]="busy() || page() === 0">Newer</button>
      <button class="btn-secondary text-sm" (click)="load(page() + 1)" [disabled]="busy() || last() >= total()">Older</button>
    </div>
  </div>
</div>`
})
export class ActivityComponent implements OnInit {
  readonly logins: boolean;
  rows = signal<any[]>([]);
  actions = signal<string[]>([]);
  total = signal(0);
  page = signal(0);
  size = signal(50);
  all = signal(false);
  busy = signal(false);
  error = signal('');
  from = ''; to = ''; pick = ''; search = '';

  first = computed(() => this.page() * this.size() + 1);
  last = computed(() => Math.min(this.total(), (this.page() + 1) * this.size()));
  columns = computed<Column[]>(() => this.logins ? [
    { key: 'login_at', label: 'Signed in (IST)' }, { key: 'state', label: 'Result' }, { key: 'reason', label: 'Reason' },
    { key: 'name', label: 'Name' }, { key: 'role', label: 'Role' }, ...(this.all() ? [{ key: 'institute', label: 'Institute' }] : []),
    { key: 'login_name', label: 'Typed as' }, { key: 'last_active_at', label: 'Last active' }, { key: 'logout_at', label: 'Signed out' },
    { key: 'ip', label: 'Address' }, { key: 'device', label: 'Device' },
  ] : [
    { key: 'at', label: 'When (IST)' }, { key: 'actor', label: 'Who' }, { key: 'role', label: 'Role' }, { key: 'action', label: 'Action' },
    { key: 'target', label: 'On' }, { key: 'institute', label: 'Institute' }, { key: 'detail', label: 'Details' }, { key: 'ip', label: 'Address' },
  ]);

  constructor(private api: ApiService, route: ActivatedRoute) { this.logins = route.snapshot.data['view'] === 'logins'; }

  ngOnInit() { this.load(0); }

  reset() { this.from = this.to = this.pick = this.search = ''; this.load(0); }

  load(page: number) {
    const q = new URLSearchParams({ page: String(page) });
    for (const [k, v] of Object.entries({ from: this.from, to: this.to, search: this.search.trim(), [this.logins ? 'result' : 'action']: this.pick })) if (v) q.set(k, v);
    this.busy.set(true); this.error.set('');
    this.api.get<any>(`/${this.logins ? 'login-activity' : 'audit-log'}?${q}`).subscribe({
      next: r => {
        const d = r.data || {};
        this.rows.set(d.rows || []); this.total.set(d.total || 0); this.size.set(d.page_size || 50); this.page.set(page);
        this.all.set(!!d.all); this.actions.set(d.actions || []); this.busy.set(false);
      },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'The server did not answer. Try again.'); }
    });
  }

  state(r: any) { return STATES[r.state] || { label: r.state, badge: 'badge-blue' }; }

  /** PASSWORD_RESET -> Password reset */
  words(code: string): string { const s = (code || '').toLowerCase().replace(/_/g, ' '); return s.charAt(0).toUpperCase() + s.slice(1); }

  detail(json: string): string {
    try {
      const v = JSON.parse(json);
      if (v === null || typeof v !== 'object') return String(v ?? '');
      return Object.entries(v).filter(([, x]) => x !== null && x !== '').map(([k, x]) => `${k}: ${typeof x === 'object' ? JSON.stringify(x) : x}`).join(', ');
    } catch { return json || ''; }
  }

  /** "Chrome on Windows" from the browser's own description; the whole text is in the tooltip. */
  device(ua: string): string {
    if (!ua) return '-';
    const browser = /Edg\//.test(ua) ? 'Edge' : /OPR\//.test(ua) ? 'Opera' : /Firefox\//.test(ua) ? 'Firefox'
      : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : '';
    const system = /Android/.test(ua) ? 'Android' : /iPhone|iPad/.test(ua) ? 'iPhone or iPad' : /Windows/.test(ua) ? 'Windows'
      : /Mac OS/.test(ua) ? 'Mac' : /Linux/.test(ua) ? 'Linux' : '';
    return browser && system ? `${browser} on ${system}` : browser || system || ua.slice(0, 40);
  }
}
