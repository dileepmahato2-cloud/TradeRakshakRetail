import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { environment } from '../../../environments/environment';
import { AccessService } from '../../core/services/access.service';
import { ApiService } from '../../core/services/api.service';
import { PEOPLE_STYLES, saveText } from './shared';

type Kind = 'facilitators' | 'students' | 'mine';

/** Facilitators and Students of an institute, and My Students of a facilitator (a plain list). */
@Component({
  selector: 'app-people',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [PEOPLE_STYLES],
  template: `
<div class="p-4 sm:p-6">
  <div class="flex flex-wrap items-start gap-3 mb-4">
    <p class="text-sm text-slate-400 flex-1 min-w-[240px]">
      @if (kind === 'mine') { The students your institute assigned to you. }
      @if (limits(); as l) { {{ l.used }} of {{ l.max }} active {{ kind }}.
        @if (!l.can_create) { <strong>Creating logins is switched off for your institute.</strong> } }
    </p>
    @if (canCreate()) {
      <div class="flex gap-2">
        <button class="btn-primary text-sm" (click)="edit(null)">Add {{ one }}</button>
        <button class="btn-secondary text-sm" (click)="uploading.set(!uploading())">Upload a file</button>
      </div>
    }
  </div>

  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }
  @if (message()) { <div class="card mb-4 text-sm text-green-400" role="status">{{ message() }}</div> }

  @if (secret(); as s) {
    <div class="card mb-4" role="status">
      <p class="text-sm mb-2"><strong>{{ s.name }}</strong> can sign in under Training Institute. This password is shown only once; it must be changed at the first sign-in.</p>
      <div class="bar" style="align-items:center">
        <span class="text-sm">Username <code class="secret">{{ s.username }}</code></span>
        <span class="text-sm">Password <code class="secret">{{ s.password }}</code></span>
        <button class="btn-secondary text-sm" (click)="copy(s)">{{ copied() ? 'Copied' : 'Copy both' }}</button>
        <button class="btn-secondary text-sm" (click)="secret.set(null)">Done</button>
      </div>
    </div>
  }

  @if (uploading()) {
    <div class="card mb-4">
      <p class="text-sm text-slate-400 mb-3">CSV or Excel, up to 500 people. Each row is checked on its own: good rows are saved, the others come back with the reason.</p>
      <div class="bar" style="align-items:center">
        <button class="btn-secondary text-sm" (click)="template()">Download template</button>
        <input type="file" accept=".csv,.xlsx,.xls" #f (change)="file = f.files?.[0] || null" aria-label="File with people">
        <button class="btn-primary text-sm" (click)="upload()" [disabled]="busy() || !file">{{ busy() ? 'Working…' : 'Upload' }}</button>
      </div>
      @if (result(); as r) {
        <div class="mt-4">
          <div class="bar mb-2" style="align-items:center">
            <span class="text-sm flex-1"><strong>{{ r.created }}</strong> created, <strong>{{ r.refused }}</strong> refused.
              @if (r.created) { The file below holds the passwords. They cannot be shown again. }</span>
            <button class="btn-primary text-sm" (click)="saveResult(r)">Download result</button>
          </div>
          <div class="wrap" style="max-height:38vh"><table class="table-base">
            <thead><tr><th>Row</th><th>Name</th><th>Email</th><th>Result</th></tr></thead>
            <tbody>@for (x of r.rows; track x.row) { <tr><td>{{ x.row }}</td><td>{{ x.name || '-' }}</td><td>{{ x.email || '-' }}</td>
              <td><span class="badge" [ngClass]="x.ok ? 'badge-green' : 'badge-red'">{{ x.ok ? 'Created' : 'Refused' }}</span> {{ x.ok ? '' : x.error }}</td></tr> }</tbody>
          </table></div>
        </div>
      }
    </div>
  }

  @if (form(); as p) {
    <form class="card mb-4" (ngSubmit)="save()">
      <div class="card-header">{{ p.id ? 'Edit ' + p.name0 : 'Add ' + one }}</div>
      <div class="bar">
        <label>Name<input class="input" name="name" [(ngModel)]="p.name" required></label>
        <label>Email<input class="input" name="email" type="email" [(ngModel)]="p.email" required></label>
        <label>Mobile<input class="input" name="mobile" [(ngModel)]="p.mobile"></label>
        <label>Username<input class="input" name="username" [(ngModel)]="p.username" [placeholder]="p.id ? '' : 'From the email if left empty'" autocapitalize="none"></label>
        @if (kind === 'students' && !p.id) {
          <label>Facilitator<select class="input" name="facilitator" [(ngModel)]="p.facilitatorId"><option [ngValue]="null">Not assigned</option>
            @for (f of facilitators(); track f.id) { @if (f.active) { <option [ngValue]="f.id">{{ f.name }}</option> } }</select></label>
        }
        <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Save</button>
        <button type="button" class="btn-secondary text-sm" (click)="form.set(null)">Cancel</button>
      </div>
    </form>
  }

  <form class="card mb-4 bar" (ngSubmit)="load(0)">
    <label>Search<input class="input" name="search" [(ngModel)]="search" placeholder="Name, email, username or mobile"></label>
    @if (kind !== 'mine') {
      <label>Status<select class="input" name="status" [(ngModel)]="status" (ngModelChange)="load(0)"><option value="">All</option><option value="active">Active</option><option value="inactive">Not active</option></select></label>
    }
    @if (kind === 'students') {
      <label>Facilitator<select class="input" name="fac" [(ngModel)]="facilitator" (ngModelChange)="load(0)"><option value="">All</option><option value="none">Not assigned</option>
        @for (f of facilitators(); track f.id) { <option [value]="f.id">{{ f.name }}</option> }</select></label>
    }
    <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Show</button>
  </form>

  <div class="card">
    <div class="wrap"><table class="table-base">
      <thead><tr><th>Name</th><th>Username</th><th>Email</th><th>Mobile</th><th>Status</th>
        @if (kind === 'facilitators') { <th>Students</th> } @if (kind === 'students') { <th>Facilitator</th> } @if (kind !== 'facilitators') { <th>Assigned on</th> }
        <th>Last active (IST)</th><th>Created</th>@if (canEdit()) { <th></th> }</tr></thead>
      <tbody>
        @for (r of rows(); track r.id) {
          <tr>
            <td>{{ r.name }}</td><td>{{ r.username }}</td><td>{{ r.email }}</td><td>{{ r.mobile || '-' }}</td>
            <td><span class="badge" [ngClass]="r.active ? 'badge-green' : 'badge-red'">{{ r.active ? 'Active' : 'Not active' }}</span>
              @if (r.active && r.password_due) { <span class="off text-xs" title="Has not chosen an own password yet"> first sign-in due</span> }</td>
            @if (kind === 'facilitators') { <td>{{ r.students }}</td> } @if (kind === 'students') { <td>{{ r.facilitator || '-' }}</td> } @if (kind !== 'facilitators') { <td>{{ r.assigned_at || '-' }}</td> }
            <td>{{ r.last_active || 'Never' }}</td><td>{{ r.created_on || '-' }}</td>
            @if (canEdit()) {
              <td><div class="flex gap-2">
                <button class="btn-secondary text-xs" (click)="edit(r)">Edit</button>
                <button class="btn-secondary text-xs" (click)="reset(r)">Reset password</button>
                <button class="btn-secondary text-xs" (click)="toggle(r)">{{ r.active ? 'Deactivate' : 'Activate' }}</button>
              </div></td>
            }
          </tr>
        }
        @if (!rows().length) { <tr><td [attr.colspan]="11"><span class="empty off">{{ busy() ? 'Loading...' : search || status || facilitator ? 'Nobody matches this choice.' : kind === 'mine' ? 'No students are assigned to you yet.' : 'No ' + kind + ' yet.' }}</span></td></tr> }
      </tbody>
    </table></div>
    <div class="bar mt-3" style="align-items:center">
      <span class="text-sm flex-1">{{ total() ? first() + ' to ' + last() + ' of ' + total() : '' }}</span>
      <button class="btn-secondary text-sm" (click)="load(page() - 1)" [disabled]="busy() || page() === 0">Previous</button>
      <button class="btn-secondary text-sm" (click)="load(page() + 1)" [disabled]="busy() || last() >= total()">Next</button>
    </div>
  </div>
</div>`
})
export class PeopleComponent implements OnInit {
  readonly kind: Kind;
  readonly one: string;
  private readonly base: string;

  rows = signal<any[]>([]);
  facilitators = signal<any[]>([]);
  limits = signal<{ max: number; used: number; can_create: boolean } | null>(null);
  total = signal(0);
  page = signal(0);
  size = signal(50);
  busy = signal(false);
  error = signal('');
  message = signal('');
  copied = signal(false);
  uploading = signal(false);
  secret = signal<{ name: string; username: string; password: string } | null>(null);
  result = signal<any>(null);
  form = signal<any>(null);
  file: File | null = null;
  search = ''; status = ''; facilitator = '';

  first = computed(() => this.page() * this.size() + 1);
  last = computed(() => Math.min(this.total(), (this.page() + 1) * this.size()));
  canCreate = computed(() => this.kind !== 'mine' && this.access.can(this.kind + '.create') && !!this.limits()?.can_create);
  canEdit = computed(() => this.kind !== 'mine' && this.access.can(this.kind + '.edit'));

  constructor(private api: ApiService, private http: HttpClient, private access: AccessService, route: ActivatedRoute) {
    this.kind = route.snapshot.data['kind'];
    this.one = this.kind === 'facilitators' ? 'facilitator' : 'student';
    this.base = this.kind === 'mine' ? '/facilitator/students' : '/institute/' + this.kind;
  }

  ngOnInit() { this.load(0); }

  private call(request: any, done: (r: any) => void) {
    this.busy.set(true); this.error.set(''); this.message.set('');
    request.subscribe({
      next: (r: any) => { this.busy.set(false); done(r); },
      error: (e: any) => { this.busy.set(false); this.error.set(e.error?.message || 'The server did not answer. Try again.'); }
    });
  }

  load(page: number, keep = '') {
    const q: Record<string, string | number> = { page };
    for (const [k, v] of Object.entries({ search: this.search.trim(), status: this.status, facilitator: this.facilitator })) if (v) q[k] = v;
    this.call(this.api.get<any>(this.base, q), r => {
      const d = r.data || {};
      this.rows.set(d.rows || []); this.total.set(d.total || 0); this.size.set(d.page_size || 50); this.page.set(page);
      this.limits.set(d.limits || null); this.facilitators.set(d.facilitators || []);
      if (keep) this.message.set(keep);
    });
  }

  edit(r: any) {
    this.form.set(r ? { id: r.id, name0: r.name, name: r.name, email: r.email, mobile: r.mobile, username: r.username }
      : { id: null, name: '', email: '', mobile: '', username: '', facilitatorId: null });
  }

  save() {
    const p = this.form(), body = { name: p.name, email: p.email, mobile: p.mobile, username: p.username, facilitatorId: p.facilitatorId ?? null };
    if (p.id) return this.call(this.api.put(`${this.base}/${p.id}`, body), () => { this.form.set(null); this.load(this.page(), `${p.name}: saved.`); });
    this.call(this.api.post<any>(this.base, body), r => { this.form.set(null); this.show(r.data); this.load(0); });
  }

  reset(r: any) {
    if (!confirm(`Reset the password of ${r.name}? They are signed out everywhere and need the new password.`)) return;
    this.call(this.api.post<any>(`${this.base}/${r.id}/reset-password`, {}), x => { this.show(x.data); this.load(this.page()); });
  }

  toggle(r: any) {
    if (r.active && !confirm(`Deactivate ${r.name}? They are signed out everywhere and cannot sign in until activated again.`)) return;
    this.call(this.api.put(`${this.base}/${r.id}/status`, { active: !r.active }), () => this.load(this.page(), `${r.name} is ${r.active ? 'deactivated' : 'active'}.`));
  }

  private show(s: any) { this.copied.set(false); this.secret.set(s); window.scrollTo({ top: 0, behavior: 'smooth' }); }

  copy(s: any) {
    navigator.clipboard?.writeText(`Username: ${s.username}\nPassword: ${s.password}`).then(() => this.copied.set(true), () => this.error.set('Could not copy. Select the text instead.'));
  }

  template() {
    this.http.get(`${environment.apiUrl}${this.base}/template`, { responseType: 'text' }).subscribe({
      next: t => saveText(`${this.kind}_template.csv`, t), error: () => this.error.set('The template could not be downloaded.') });
  }

  upload() {
    if (!this.file) return;
    const body = new FormData();
    body.append('file', this.file);
    this.result.set(null);
    this.call(this.api.upload<any>(`${this.base}/bulk`, body), r => { this.result.set(r.data); this.load(0); });
  }

  saveResult(r: any) {
    const q = (v: any) => { const s = String(v ?? ''); return '"' + (/^[=+\-@\t]/.test(s) ? "'" : '') + s.replace(/"/g, '""') + '"'; };
    saveText(`${this.kind}_upload_result.csv`, '﻿' + [['row', 'name', 'email', 'result', 'username', 'password', 'reason'].join(','),
      ...r.rows.map((x: any) => [x.row, x.name, x.email, x.ok ? 'created' : 'refused', x.username, x.password, x.error].map(q).join(','))].join('\r\n'));
  }
}
