import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

interface Perm { code: string; module: string; label: string; function: string; }
interface Template { code: string; label: string; description: string; permissions: string[]; }

/**
 * Employee templates (design v5, section 2): Support, Sales, Finance, Content, Brand setup, Data operator and Data
 * admin. A template is a starting set; applying it gives an employee (Staff login) exactly those permissions.
 * Nobody grants what they do not hold — the server refuses, the screen explains.
 */
@Component({
  selector: 'app-employee-templates',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse}
    th,td{white-space:nowrap;font-size:12.5px;padding:7px 10px;border-bottom:1px solid var(--border);text-align:left}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken)}
    .grid2{display:grid;grid-template-columns:minmax(0,15rem) minmax(0,1fr);gap:16px}
    @media (max-width: 760px){ .grid2{grid-template-columns:1fr} }
    .tlist button{display:block;width:100%;text-align:left;padding:8px 10px;border-radius:8px;border:1px solid var(--border);margin-bottom:6px;background:var(--surface);color:var(--text)}
    .tlist button[aria-pressed=true]{border-color:var(--gold, var(--bd-c9a227, #c9a227));box-shadow:inset 3px 0 0 var(--gold, #c9a227)}
    .mod{border-bottom:1px solid var(--border);padding:8px 0;display:flex;flex-wrap:wrap;gap:6px 14px;align-items:center}
    .mod b{min-width:9rem;font-size:13px}
    .mod label{font-size:12.5px;display:inline-flex;gap:5px;align-items:center}
    .muted{color:var(--text-muted)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Employee templates</h1>
    <p class="text-sm text-slate-400 mt-1 max-w-3xl">Starting permission sets for employees (Staff logins). Applying a template replaces that employee's own grants with exactly the template's. Changing a template later does not change people it was already applied to until it is applied again.</p>
  </div>
  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up" role="status" style="white-space:normal">{{ message() }}</p> }

  @if (data(); as d) {
    <div class="grid2">
      <div class="tlist" role="group" aria-label="Templates">
        @for (t of d.templates; track t.code) {
          <button [attr.aria-pressed]="sel()?.code === t.code" (click)="pick(t)">
            <b class="text-sm">{{ t.label }}</b>
            <div class="text-xs muted">{{ t.permissions.length }} permissions</div>
          </button>
        }
      </div>

      @if (sel(); as t) {
        <section class="tcard">
          <div class="tcard-head"><span class="tcard-title">{{ t.label }}</span>
            @if (d.can_edit) { <button class="btn-primary text-xs" (click)="save()" [disabled]="busy()">Save template</button> }</div>
          <div class="tcard-body">
            <p class="text-sm muted mb-2">{{ t.description }}</p>
            @if (!t.permissions.length && !picked().size) { <p class="mk mk-warn mb-2" style="white-space:normal">No permissions yet: choose them below{{ d.can_edit ? '' : ' (needs Employee templates — edit)' }}.</p> }
            @for (m of modules(); track m.module) {
              <div class="mod">
                <b>{{ m.label }}</b>
                @for (p of m.perms; track p.code) {
                  <label><input type="checkbox" [checked]="picked().has(p.code)" (change)="toggle(p.code)" [disabled]="!d.can_edit">{{ fn(p.function) }}</label>
                }
              </div>
            }
          </div>
        </section>
      }
    </div>

    <section class="tcard">
      <div class="tcard-head"><span class="tcard-title">Employees</span></div>
      <div class="tcard-body wrap">
        <table>
          <thead><tr><th>Name</th><th>Email</th><th>Status</th><th>Template</th><th>Applied</th><th>Apply</th></tr></thead>
          <tbody>
            @for (e of d.employees; track e.id) {
              <tr>
                <td><b>{{ e.name }}</b></td><td class="text-xs">{{ e.email }}</td><td class="text-xs">{{ e.status }}</td>
                <td>{{ templateLabel(e.template_code) }}</td>
                <td class="text-xs">{{ e.applied_at ? (e.applied_at | date:'d MMM y') : '–' }}</td>
                <td>
                  @if (d.can_assign) {
                    <div class="flex gap-1">
                      <select class="input text-xs" [(ngModel)]="choice[e.id]" [attr.aria-label]="'Template for ' + e.name">
                        <option [ngValue]="undefined" disabled>Choose…</option>
                        @for (t of d.templates; track t.code) { <option [ngValue]="t.code">{{ t.label }}</option> }
                      </select>
                      <button class="btn-secondary text-xs" [disabled]="!choice[e.id] || busy()" (click)="apply(e)">Apply</button>
                    </div>
                  } @else { <span class="text-xs muted">Needs Employee templates — assign</span> }
                </td>
              </tr>
            } @empty { <tr><td colspan="6" class="muted">No employee (Staff) logins yet. Create one in Users with the Staff role.</td></tr> }
          </tbody>
        </table>
      </div>
    </section>
  } @else if (!error()) { <p class="text-sm muted">Loading…</p> }
</div>
  `,
})
export class EmployeeTemplatesComponent implements OnInit {
  readonly data = signal<any>(null);
  readonly sel = signal<Template | null>(null);
  readonly picked = signal<Set<string>>(new Set());
  readonly busy = signal(false);
  readonly error = signal('');
  readonly message = signal('');
  choice: Record<number, string | undefined> = {};

  readonly modules = computed(() => {
    const d = this.data(); if (!d) return [];
    const by = new Map<string, Perm[]>();
    for (const p of d.catalogue as Perm[]) { if (!by.has(p.module)) by.set(p.module, []); by.get(p.module)!.push(p); }
    return [...by.entries()].map(([module, perms]) => ({ module, label: perms[0].label.replace(/\s*[—-].*$/, ''), perms }));
  });

  constructor(private api: ApiService) {}

  ngOnInit(): void { this.load(); }

  load(keep?: string): void {
    this.api.get<any>('/employee-templates').subscribe({
      next: r => {
        this.data.set(r.data);
        const t = (r.data.templates as Template[]).find(x => x.code === (keep || this.sel()?.code)) || r.data.templates[0];
        if (t) this.pick(t);
      },
      error: e => this.error.set(e.error?.message || 'Could not load templates.'),
    });
  }

  pick(t: Template): void { this.sel.set(t); this.picked.set(new Set(t.permissions)); }

  toggle(code: string): void {
    const s = new Set(this.picked());
    if (s.has(code)) s.delete(code); else s.add(code);
    this.picked.set(s);
  }

  save(): void {
    const t = this.sel(); if (!t) return;
    this.run(this.api.put<any>(`/employee-templates/${t.code}`, { permissions: [...this.picked()] }), () => this.load(t.code));
  }

  apply(e: any): void {
    const code = this.choice[e.id]; if (!code) return;
    if (!confirm(`Give ${e.name} exactly the ${this.templateLabel(code)} permissions? Their current own grants are replaced.`)) return;
    this.run(this.api.post<any>(`/employee-templates/${code}/apply/${e.id}`, {}), () => this.load());
  }

  private run(o: any, then: () => void): void {
    this.busy.set(true); this.error.set(''); this.message.set('');
    o.subscribe({
      next: (r: any) => { this.busy.set(false); this.message.set(r.message || 'Saved.'); then(); },
      error: (e: any) => { this.busy.set(false); this.error.set(e.error?.message || 'That was refused.'); },
    });
  }

  templateLabel(code: string | null): string {
    if (!code) return '–';
    return (this.data()?.templates as Template[] | undefined)?.find(t => t.code === code)?.label || code;
  }
  fn(f: string): string { return f ? f.charAt(0).toUpperCase() + f.slice(1) : f; }
}
