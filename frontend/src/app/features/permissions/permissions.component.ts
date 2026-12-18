import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';

interface Permission { code: string; module: string; label: string; function: string; adminOnly: boolean; }
interface Role { code: string; label: string; note: string; locked: boolean; users: number; allowed: string[]; }
interface Login { id: number; name: string; email: string; status: string; role: string; institute: string; overrides: number; }
interface Row { module: string; label: string; adminOnly: boolean; codes: Record<string, string>; }

/** Who may open which screen and do what there: by role, with exceptions for single logins. */
@Component({
  selector: 'app-permissions',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .tabs{display:flex;gap:6px;flex-wrap:wrap;margin-bottom:14px}
    .tab{border:1px solid var(--border-strong);border-radius:8px;padding:8px 14px;font-size:13px;font-weight:600;color:var(--text-2);background:var(--surface-raised);white-space:nowrap}
    .tab.on{background:var(--primary-soft);border-color:var(--primary);color:var(--text)}
    .wrap{overflow:auto;max-height:68vh}
    th,td{white-space:nowrap}
    thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:1}
    .c{text-align:center!important}
    input[type=checkbox]{width:17px;height:17px;accent-color:var(--primary);cursor:pointer}
    input[type=checkbox]:disabled{cursor:not-allowed;opacity:.55}
    .off{color:var(--text-faint)}
    select.pick{padding:4px 8px;font-size:12.5px;width:auto;min-width:104px}
    tr.sel{background:var(--primary-soft)}
    tbody tr.click{cursor:pointer}
    .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:center}
  `],
  template: `
<div class="p-4 sm:p-6">
  <p class="text-sm text-slate-400 mb-4">
    Choose what each role can open and do. A change reaches an open browser within a minute.
    @if (cat() && !canEdit()) { <strong>Only the Super Admin and Admins can change permissions.</strong> }
    @else if (cat() && !isSuper()) { Admins give what they hold themselves; the Super Admin and Admin roles stay with the Super Admin. }
    Every screen and function can be given to any role or login; "Admin screen" only marks screens built for staff.
  </p>

  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }
  @if (message()) { <div class="card mb-4 text-sm text-green-400" role="status">{{ message() }}</div> }

  @if (cat(); as c) {
    <div class="card mb-4 bar">
      <span class="badge" [ngClass]="c.mode === 'ENFORCE' ? 'badge-green' : 'badge-yellow'">{{ c.mode === 'ENFORCE' ? 'Enforcing' : 'Watching only' }}</span>
      <span class="text-sm flex-1 min-w-[240px]">
        @if (c.mode === 'ENFORCE') { The server refuses anything a login has no permission for. }
        @else { Menus already follow these permissions, but the server only writes down what it would refuse. Check the list under "Refused requests", then switch on. }
      </span>
      @if (isSuper()) {
        <button class="btn-secondary text-sm" (click)="setMode(c.mode === 'ENFORCE' ? 'LOG' : 'ENFORCE')" [disabled]="busy()">
          {{ c.mode === 'ENFORCE' ? 'Back to watching only' : 'Start enforcing' }}</button>
      }
    </div>

    <div class="tabs" role="tablist">
      @for (t of tabs; track t.key) {
        <button class="tab" role="tab" [class.on]="tab() === t.key" [attr.aria-selected]="tab() === t.key" (click)="open(t.key)">{{ t.label }}</button>
      }
    </div>

    @if (tab() === 'roles') {
      <div class="tabs">
        @for (r of c.roles; track r.code) {
          <button class="tab" [class.on]="r.code === roleCode()" (click)="pickRole(r)">{{ r.label }} <span class="off">({{ r.users }})</span></button>
        }
      </div>
      @if (role(); as r) {
        <div class="card">
          <div class="bar mb-3">
            <span class="text-sm flex-1 min-w-[220px]">{{ r.note }}</span>
            @if (roleEditable(r)) {
              <button class="btn-secondary text-sm" (click)="pickRole(r)" [disabled]="busy() || !changed()">Undo</button>
              <button class="btn-primary text-sm" (click)="saveRole()" [disabled]="busy() || !changed()">Save {{ r.label }}</button>
            }
          </div>
          <div class="wrap"><table class="table-base">
            <thead><tr><th>Screen</th>@for (f of functions; track f) { <th class="c">{{ f | titlecase }}</th> }</tr></thead>
            <tbody>
              @for (m of rows(); track m.module) {
                <tr>
                  <td>{{ m.label }} @if (companyOnly(m.module, r.code)) { <span class="off text-xs" title="Real trading is for company logins only (Super Admin, Admin, Employee). This role uses paper trading.">Company logins only</span> } @else if (m.adminOnly) { <span class="off text-xs" title="A screen built for staff. It can still be given to this role.">Admin screen</span> }</td>
                  @for (f of functions; track f) {
                    <td class="c">
                      @if (m.codes[f]; as code) {
                        <input type="checkbox" [attr.aria-label]="m.label + ': ' + f" [checked]="ticked().has(code)"
                               [disabled]="!roleEditable(r) || !mayTick(code, r.code)" (change)="toggle(m, f)">
                      } @else { <span class="off">-</span> }
                    </td>
                  }
                </tr>
              }
            </tbody>
          </table></div>
        </div>
      }
    }

    @if (tab() === 'users') {
      <div class="card mb-4">
        <input class="input mb-3" style="max-width:340px" [ngModel]="search()" (ngModelChange)="search.set($event)" placeholder="Search name, email, role or institute" aria-label="Search logins">
        <div class="wrap" style="max-height:34vh"><table class="table-base">
          <thead><tr><th>Name</th><th>Email</th><th>Role</th><th>Institute</th><th>Status</th><th>Own exceptions</th></tr></thead>
          <tbody>
            @for (u of found(); track u.id) {
              <tr class="click" tabindex="0" [class.sel]="u.id === login()?.id" (click)="pickUser(u)" (keydown.enter)="pickUser(u)">
                <td>{{ u.name }}</td><td>{{ u.email }}</td><td>{{ roleLabel(u.role) }}</td><td>{{ u.institute || '-' }}</td>
                <td>{{ u.status }}</td><td>{{ u.overrides || '-' }}</td>
              </tr>
            }
            @if (!found().length) { <tr><td colspan="6" class="c off">No login matches.</td></tr> }
          </tbody>
        </table></div>
      </div>
      @if (login(); as u) {
        <div class="card">
          <div class="bar mb-3">
            <span class="text-sm flex-1 min-w-[220px]"><strong>{{ u.name }}</strong>: "From role" follows {{ roleLabel(u.role) }}; Allow or Deny applies to this login only.</span>
            @if (canEdit() && !fixed(u)) { <button class="btn-primary text-sm" (click)="saveUser()" [disabled]="busy()">Save {{ u.name }}</button> }
          </div>
          @if (fixed(u)) { <p class="text-sm off">{{ u.role === 'ADMIN' && !isSuper() ? 'Only the Super Admin can change an Admin login.' : "This login's permissions cannot be changed." }}</p> }
          @else {
            <div class="wrap"><table class="table-base">
              <thead><tr><th>Screen</th>@for (f of functions; track f) { <th>{{ f | titlecase }}</th> }</tr></thead>
              <tbody>
                @for (m of rows(); track m.module) {
                    <tr><td>{{ m.label }} @if (companyOnly(m.module, u.role)) { <span class="off text-xs">Company logins only</span> } @else if (m.adminOnly) { <span class="off text-xs">Admin screen</span> }</td>
                      @for (f of functions; track f) {
                        <td>
                          @if (m.codes[f]; as code) {
                            @if (code === 'permissions.edit' && !mayTick(code, u.role)) { <span class="off">Super Admin and Admin only</span> }
                            @else {
                              <select class="input pick" [attr.aria-label]="m.label + ': ' + f" [(ngModel)]="own[code]" [disabled]="!canEdit() || !mayTick(code, u.role)">
                                <option value="">From role ({{ fromRole.has(code) ? 'yes' : 'no' }})</option>
                                <option value="allow">Allow</option><option value="deny">Deny</option>
                              </select>
                            }
                          } @else { <span class="off">-</span> }
                        </td>
                      }
                    </tr>
                }
              </tbody>
            </table></div>
          }
          @if (isSuper() && insts(); as ia) {
            @if (ia.platformLogin && u.role !== 'SUPER_ADMIN') {
              <div class="mt-4 space-y-2">
                <div class="text-sm"><strong>Institutes</strong> — {{ ia.assigned.length ? 'limited to the ticked institutes.' : (u.role === 'ADMIN' ? 'none ticked: not limited.' : 'none ticked: brand setup opens no institute.') }}
                  <span class="off text-xs">Used by White Label (brand-setup staff work on assigned institutes only).</span></div>
                <div class="flex flex-wrap gap-3">
                  @for (i of ia.institutes; track i.id) {
                    <label class="text-sm"><input type="checkbox" [checked]="ia.assigned.includes(i.id)" (change)="toggleInst(i.id, $any($event.target).checked)"> {{ i.name }}</label>
                  } @empty { <span class="off text-sm">No institutes yet.</span> }
                </div>
                <button class="btn-secondary text-sm" (click)="saveInsts()" [disabled]="busy()">Save institutes for {{ u.name }}</button>
              </div>
            }
          }
        </div>
      }
    }

    @if (tab() === 'refused') {
      <div class="card">
        <div class="bar mb-3">
          <span class="text-sm flex-1 min-w-[220px]">What logins asked for without having the permission. "Would refuse" means it was still let through.</span>
          <button class="btn-secondary text-sm" (click)="open('refused')">Refresh</button>
          @if (isSuper()) { <button class="btn-secondary text-sm" (click)="clear()" [disabled]="busy() || !refusals().length">Clear list</button> }
        </div>
        <div class="wrap"><table class="table-base">
          <thead><tr><th>Last time (IST)</th><th>Role</th><th>Result</th><th>Times</th><th>Request</th><th>Permission needed</th><th>Last login</th></tr></thead>
          <tbody>
            @for (x of refusals(); track x.role + x.method + x.endpoint + x.blocked) {
              <tr><td>{{ x.last_at }}</td><td>{{ x.role }}</td>
                <td><span class="badge" [ngClass]="x.blocked ? 'badge-red' : 'badge-yellow'">{{ x.blocked ? 'Refused' : 'Would refuse' }}</span></td>
                <td>{{ x.hits }}</td><td>{{ x.method }} {{ x.endpoint }}</td><td>{{ x.needed }}</td><td>{{ x.last_user || '-' }}</td></tr>
            }
            @if (!refusals().length) { <tr><td colspan="7" class="c off">Nothing has been refused.</td></tr> }
          </tbody>
        </table></div>
      </div>
    }
  } @else if (!error()) { <div class="card text-sm">Loading...</div> }
</div>`
})
export class PermissionsComponent implements OnInit {
  readonly functions = ['view', 'create', 'edit', 'delete', 'export', 'approve', 'assign'];
  readonly tabs = [{ key: 'roles', label: 'Roles' }, { key: 'users', label: 'Single logins' }, { key: 'refused', label: 'Refused requests' }];

  cat = signal<{ canEdit: boolean; isSuper: boolean; grantable: string[]; mode: string; permissions: Permission[]; roles: Role[] } | null>(null);
  tab = signal('roles');
  roleCode = signal('RETAIL');
  ticked = signal<Set<string>>(new Set());
  users = signal<Login[]>([]);
  search = signal('');
  login = signal<Login | null>(null);
  refusals = signal<any[]>([]);
  busy = signal(false);
  error = signal('');
  message = signal('');
  own: Record<string, string> = {};
  fromRole = new Set<string>();

  canEdit = computed(() => !!this.cat()?.canEdit);
  isSuper = computed(() => !!this.cat()?.isSuper);
  grantable = computed(() => new Set(this.cat()?.grantable || []));
  role = computed(() => this.cat()?.roles.find(r => r.code === this.roleCode()) || null);
  rows = computed<Row[]>(() => {
    const out = new Map<string, Row>();
    for (const p of this.cat()?.permissions || []) {
      if (!out.has(p.module)) out.set(p.module, { module: p.module, label: p.label, adminOnly: p.adminOnly, codes: {} });
      out.get(p.module)!.codes[p.function] = p.code;
    }
    return [...out.values()];
  });
  changed = computed(() => {
    const a = this.role()?.allowed || [], b = this.ticked();
    return a.length !== b.size || a.some(c => !b.has(c));
  });
  found = computed(() => {
    const q = this.search().trim().toLowerCase();
    return this.users().filter(u => !q || [u.name, u.email, this.roleLabel(u.role), u.institute].some(v => (v || '').toLowerCase().includes(q)));
  });

  constructor(private api: ApiService, private access: AccessService) {}

  ngOnInit() { this.call(this.api.get('/access/catalogue'), r => this.apply(r.data)); }

  private apply(d: any) {
    this.cat.set(d);
    const r = this.role();
    if (r) this.pickRole(r);
  }

  private call(request: any, done: (r: any) => void) {
    this.busy.set(true); this.error.set('');
    request.subscribe({
      next: (r: any) => { this.busy.set(false); done(r); },
      error: (e: any) => { this.busy.set(false); this.message.set(''); this.error.set(e.error?.message || 'The server did not answer. Try again.'); }
    });
  }

  open(tab: string) {
    this.tab.set(tab); this.message.set('');
    if (tab === 'users') this.call(this.api.get('/access/users'), r => this.users.set(r.data || []));
    if (tab === 'refused') this.call(this.api.get('/access/refusals'), r => this.refusals.set(r.data || []));
  }

  roleLabel(code: string): string { return this.cat()?.roles.find(r => r.code === code)?.label || code; }
  /** The Super Admin and Admin roles and logins are changed by the Super Admin only (the server says the same). */
  private adminLevel(role: string): boolean { return role === 'SUPER_ADMIN' || role === 'ADMIN'; }
  /** Real orders, broker connections and Auto Buy & Sell: company logins only (the server refuses the rest). */
  companyOnly(module: string, role: string): boolean {
    return ['real_trading', 'broker', 'auto_trade'].includes(module) && !['SUPER_ADMIN', 'ADMIN', 'STAFF'].includes(role);
  }
  roleEditable(r: Role): boolean { return this.canEdit() && !r.locked && (this.isSuper() || !this.adminLevel(r.code)); }
  /** Changing permissions goes only to Admins; anything else to anyone, if the person ticking holds it. */
  mayTick(code: string, role: string): boolean {
    if (code === 'permissions.edit' && role !== 'ADMIN') return false;
    if (this.companyOnly(code.split('.')[0], role)) return false;
    return this.grantable().has(code);
  }
  fixed(u: Login): boolean { return u.role === 'SUPER_ADMIN' || u.role === 'DISTRIBUTOR' || (u.role === 'ADMIN' && !this.isSuper()); }

  pickRole(r: Role) { this.roleCode.set(r.code); this.ticked.set(new Set(r.allowed)); }

  /** Nothing works in a screen that cannot be opened, so View is ticked with the first function and takes the rest with it. */
  toggle(m: Row, fn: string) {
    const next = new Set(this.ticked()), code = m.codes[fn];
    if (next.has(code)) {
      next.delete(code);
      if (fn === 'view') Object.values(m.codes).forEach(c => next.delete(c));
    } else {
      next.add(code);
      if (m.codes['view']) next.add(m.codes['view']);
    }
    this.ticked.set(next);
  }

  saveRole() {
    const r = this.role();
    if (!r) return;
    this.call(this.api.put(`/access/roles/${r.code}`, { allowed: [...this.ticked()] }), x => {
      this.apply(x.data); this.message.set(`${r.label}: permissions saved.`); this.access.load().subscribe();
    });
  }

  readonly insts = signal<{ assigned: number[]; institutes: { id: number; name: string }[]; platformLogin: boolean } | null>(null);

  toggleInst(id: number, on: boolean) {
    const ia = this.insts(); if (!ia) return;
    const assigned = on ? [...new Set([...ia.assigned, id])] : ia.assigned.filter(x => x !== id);
    this.insts.set({ ...ia, assigned });
  }

  saveInsts() {
    const u = this.login(), ia = this.insts();
    if (!u || !ia) return;
    this.call(this.api.put(`/access/users/${u.id}/institutes`, { ids: ia.assigned }), r => { this.insts.set(r.data); this.message.set(`${u.name}: institutes saved.`); });
  }

  pickUser(u: Login) {
    this.message.set('');
    this.insts.set(null);
    if (this.isSuper()) this.api.get<any>(`/access/users/${u.id}/institutes`).subscribe({ next: r => this.insts.set(r.data), error: () => {} });
    this.call(this.api.get(`/access/users/${u.id}`), r => {
      this.fromRole = new Set(r.data.fromRole);
      this.own = {};
      for (const p of this.cat()?.permissions || []) {
        const v = r.data.overrides[p.code];
        this.own[p.code] = v === true ? 'allow' : v === false ? 'deny' : '';
      }
      this.login.set(u);
    });
  }

  saveUser() {
    const u = this.login();
    if (!u) return;
    const overrides: Record<string, boolean> = {};
    for (const [code, v] of Object.entries(this.own)) if (v) overrides[code] = v === 'allow';
    this.call(this.api.put(`/access/users/${u.id}`, { overrides }), () => {
      this.message.set(`${u.name}: permissions saved.`);
      const n = Object.keys(overrides).length;
      this.users.set(this.users().map(x => x.id === u.id ? { ...x, overrides: n } : x));
      this.login.set({ ...u, overrides: n });
    });
  }

  setMode(mode: string) {
    const ask = mode === 'ENFORCE'
      ? 'Start refusing requests a login has no permission for?'
      : 'Stop refusing? Logins could reach screens they have no permission for until you switch it on again.';
    if (!confirm(ask)) return;
    this.call(this.api.put('/access/mode', { mode }), r => {
      this.apply(r.data); this.message.set(mode === 'ENFORCE' ? 'The server now enforces these permissions.' : 'The server is only watching now.');
    });
  }

  clear() { this.call(this.api.delete('/access/refusals'), r => this.refusals.set(r.data || [])); }
}
