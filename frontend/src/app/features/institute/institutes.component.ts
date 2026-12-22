import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AccessService } from '../../core/services/access.service';
import { ApiService } from '../../core/services/api.service';
import { PEOPLE_STYLES } from './shared';

/** The institutes themselves, their limits and the logins that manage them. For administrators. */
@Component({
  selector: 'app-institutes',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [PEOPLE_STYLES, `
    td.stack{white-space:normal;min-width:150px;line-height:1.45}
    td.off{white-space:normal;max-width:200px}
    .mgr .btn-secondary{white-space:nowrap}
    td.name{white-space:normal;min-width:140px;max-width:200px}
    th.wrap-h{white-space:normal;min-width:70px;max-width:90px;line-height:1.25}
    .acts{display:flex;flex-direction:column;align-items:stretch;gap:6px}
    .mgr .btn-secondary{padding:3px 8px}
    td.stack .line{display:block;white-space:nowrap}
    .mgr{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:2px 0}
  `],
  template: `
<div class="p-4 sm:p-6">
  <div class="flex flex-wrap items-start gap-3 mb-4">
    <p class="text-sm text-slate-400 flex-1 min-w-[240px]">An institute adds its own facilitators and students, up to the limits you set here. Switching one off signs its people out and keeps them out.</p>
    @if (access.can('users.edit')) { <button class="btn-primary text-sm" (click)="edit(null)">Add institute</button> }
  </div>
  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }
  @if (message()) { <div class="card mb-4 text-sm text-green-400" role="status">{{ message() }}</div> }

  @if (secret(); as s) {
    <div class="card mb-4" role="status">
      <p class="text-sm mb-2"><strong>{{ s.name }}</strong> can sign in under Training Institute.
        {{ s.chosen ? 'This is the password you set.' : 'This password is shown only once.' }} They will be asked to change it at the first sign-in.</p>
      <div class="bar" style="align-items:center">
        <span class="text-sm">Username <code class="secret">{{ s.username }}</code></span>
        <span class="text-sm">Password <code class="secret">{{ s.password }}</code></span>
        <button class="btn-secondary text-sm" (click)="secret.set(null)">Done</button>
      </div>
    </div>
  }

  @if (form(); as p) {
    <form class="card mb-4" (ngSubmit)="save()">
      <div class="card-header">{{ p.id ? 'Edit ' + p.name0 : 'Add institute' }}</div>
      <div class="bar">
        <label>Name<input class="input" name="name" [(ngModel)]="p.name" required></label>
        <label>Contact person<input class="input" name="person" [(ngModel)]="p.contactPerson"></label>
        <label>Contact email<input class="input" name="email" type="email" [(ngModel)]="p.contactEmail"></label>
        <label>Contact mobile<input class="input" name="mobile" [(ngModel)]="p.contactMobile"></label>
        <label>City<input class="input" name="city" [(ngModel)]="p.city"></label>
        <label>Most facilitators<input class="input" name="mf" type="number" min="0" [(ngModel)]="p.maxFacilitators"></label>
        <label>Most students<input class="input" name="ms" type="number" min="0" [(ngModel)]="p.maxStudents"></label>
        <label>May create logins<select class="input" name="cc" [(ngModel)]="p.canCreateUsers"><option [ngValue]="true">Yes</option><option [ngValue]="false">No</option></select></label>
        <label>Status<select class="input" name="st" [(ngModel)]="p.active" [disabled]="p.platform"><option [ngValue]="true">Active</option><option [ngValue]="false">Switched off</option></select></label>
        <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Save</button>
        <button type="button" class="btn-secondary text-sm" (click)="form.set(null)">Cancel</button>
      </div>
    </form>
  }
  @if (manager(); as m) {
    <form class="card mb-4" (ngSubmit)="saveManager()">
      <div class="card-header">New manager login for {{ m.institute }}</div>
      <div class="bar">
        <label>Name<input class="input" name="mname" [(ngModel)]="m.name" required></label>
        <label>Email<input class="input" name="memail" type="email" [(ngModel)]="m.email" required></label>
        <label>Mobile<input class="input" name="mmobile" [(ngModel)]="m.mobile"></label>
        <label>Password<input class="input" name="mpassword" type="password" autocomplete="new-password" [(ngModel)]="m.password"
          placeholder="Blank: make one" title="At least 15 characters (8 with two-factor). Leave blank and a strong one is made and shown once."></label>
        <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Create</button>
        <button type="button" class="btn-secondary text-sm" (click)="manager.set(null)">Cancel</button>
      </div>
    </form>
  }

  @if (reset(); as p) {
    <form class="card mb-4" (ngSubmit)="saveReset()">
      <div class="card-header">Set password for {{ p.name }} ({{ p.email }}), {{ p.institute }}</div>
      <div class="bar">
        <label>New password<input class="input" name="rpassword" type="password" autocomplete="new-password" [(ngModel)]="p.password"
          placeholder="Blank: make one" title="At least 15 characters (8 with two-factor). Leave blank and a strong one is made and shown once."></label>
        <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Set password</button>
        <button type="button" class="btn-secondary text-sm" (click)="reset.set(null)">Cancel</button>
      </div>
      <p class="text-xs text-slate-400 mt-2">They will be asked to change it at the next sign-in. A lock-out from wrong passwords is lifted.</p>
    </form>
  }

  <div class="card"><div class="wrap"><table class="table-base">
    <thead><tr><th>Institute</th><th>Status</th><th>Facilitators</th><th>Students</th><th class="wrap-h">May create logins</th><th>Managers</th><th>Contact</th><th>City</th>@if (access.can('users.edit')) { <th></th> }</tr></thead>
    <tbody>
      @for (r of rows(); track r.id) {
        <tr><td class="name">{{ r.name }}</td><td><span class="badge" [ngClass]="r.active ? 'badge-green' : 'badge-red'">{{ r.active ? 'Active' : 'Switched off' }}</span></td>
          @if (r.platform) { <td class="off" colspan="3">The platform itself: its users are Retail</td> }
          @else { <td>{{ r.facilitators }} of {{ r.max_facilitators }}</td><td>{{ r.students }} of {{ r.max_students }}</td><td>{{ r.can_create_users ? 'Yes' : 'No' }}</td> }
          <td class="stack">
            @for (m of managers(r); track m.id) {
              <div class="mgr"><span><span class="line">{{ m.name }}</span><span class="line off text-xs">{{ m.email }}</span></span>
                @if (access.can('users.edit')) { <button class="btn-secondary text-xs" (click)="reset.set({ id: r.id, institute: r.name, userId: m.id, name: m.name, email: m.email, password: '' })">Set password</button> }</div>
            } @empty { - }
          </td>
          <td class="stack">
            @for (c of contactLines(r); track $index) { <span class="line">{{ c }}</span> } @empty { - }
          </td><td>{{ r.city || '-' }}</td>
          @if (access.can('users.edit')) { <td><div class="acts"><button class="btn-secondary text-xs" (click)="edit(r)">Edit</button>
            @if (!r.platform) { <button class="btn-secondary text-xs" (click)="manager.set({ id: r.id, institute: r.name, name: '', email: '', mobile: '', password: '' })">Add manager</button> }</div></td> }
        </tr>
      }
      @if (!rows().length) { <tr><td colspan="9" class="off">{{ busy() ? 'Loading...' : 'No institutes yet.' }}</td></tr> }
    </tbody>
  </table></div></div>
</div>`
})
export class InstitutesComponent implements OnInit {
  rows = signal<any[]>([]);
  form = signal<any>(null);
  manager = signal<any>(null);
  secret = signal<any>(null);
  reset = signal<any>(null);
  busy = signal(false);
  error = signal('');
  message = signal('');

  constructor(private api: ApiService, public access: AccessService) {}

  ngOnInit() { this.load(); }

  private call(request: any, done: (r: any) => void) {
    this.busy.set(true); this.error.set(''); this.message.set('');
    request.subscribe({
      next: (r: any) => { this.busy.set(false); done(r); },
      error: (e: any) => { this.busy.set(false); this.error.set(e.error?.message || 'The server did not answer. Try again.'); }
    });
  }

  load(message = '') { this.call(this.api.get('/institutes'), r => { this.rows.set(r.data || []); this.message.set(message); }); }

  contact(r: any): string { return this.contactLines(r).join(', ') || '-'; }
  contactLines(r: any): string[] { return [r.contact_person, r.contact_email, r.contact_mobile].filter(Boolean); }

  /** The institute's manager logins, one per line, each with its own Set password. */
  managers(r: any): { id: number; name: string; email: string }[] {
    try { return JSON.parse(r.manager_list || '[]'); } catch { return []; }
  }

  edit(r: any) {
    this.form.set(r ? { id: r.id, name0: r.name, platform: r.platform, name: r.name, contactPerson: r.contact_person, contactEmail: r.contact_email, contactMobile: r.contact_mobile, city: r.city,
        maxFacilitators: r.max_facilitators, maxStudents: r.max_students, canCreateUsers: r.can_create_users, active: r.active }
      : { id: null, name: '', contactPerson: '', contactEmail: '', contactMobile: '', city: '', maxFacilitators: 20, maxStudents: 500, canCreateUsers: true, active: true });
  }

  save() {
    const { id, name0, platform, ...body } = this.form();
    const before = this.rows().find(r => r.id === id);
    if (before?.active && !body.active && !confirm(`Switch off ${before.name}? Everyone in it is signed out now and cannot sign in until you switch it on again.`)) return;
    this.call(id ? this.api.put(`/institutes/${id}`, body) : this.api.post('/institutes', body), () => { this.form.set(null); this.load(`${body.name}: saved.`); });
  }

  saveManager() {
    const { id, name, email, mobile, password } = this.manager();
    this.call(this.api.post<any>(`/institutes/${id}/managers`, { name, email, mobile, password: password || null }), r => { this.manager.set(null); this.secret.set(r.data); this.load(); });
  }

  saveReset() {
    const { id, userId, password } = this.reset();
    this.call(this.api.post<any>(`/institutes/${id}/managers/${userId}/password`, { password: password || null }), r => { this.reset.set(null); this.secret.set(r.data); this.load(); });
  }
}
