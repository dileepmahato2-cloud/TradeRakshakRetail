import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

interface Perm { code: string; module: string; label: string; function: string; }

/**
 * Institute ceiling (design v5, section 3). What an institute holds is the most its Institute Admin, facilitators
 * and students can ever have. Taking a permission away here takes it from all of them at once, because the server
 * applies the ceiling when it works out access rather than copying it. No ceiling = users follow their roles.
 */
@Component({
  selector: 'app-institute-ceiling',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .field{display:block;font-size:12px;color:var(--text-muted);margin-bottom:4px}
    .mod{border-bottom:1px solid var(--border);padding:8px 0;display:flex;flex-wrap:wrap;gap:6px 14px;align-items:center}
    .mod b{min-width:9rem;font-size:13px}
    .mod label{font-size:12.5px;display:inline-flex;gap:5px;align-items:center}
    .muted{color:var(--text-muted)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Institute ceiling</h1>
    <p class="text-sm text-slate-400 mt-1 max-w-3xl">The most an institute's logins can ever have. An Institute Admin can pass on to facilitators and students only what is inside it. Administrator permissions never reach institutes.</p>
  </div>
  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up" role="status" style="white-space:normal">{{ message() }}</p> }

  @if (data(); as d) {
    <div class="flex flex-wrap gap-2 items-end">
      <div><label class="field" for="inst">Institute</label>
        <select id="inst" class="input" [(ngModel)]="institute" (ngModelChange)="load()">
          <option [ngValue]="null" disabled>Choose an institute…</option>
          @for (i of d.institutes; track i.id) { <option [ngValue]="i.id">{{ i.name }}</option> }
        </select></div>
      @if (institute) {
        <span class="mk" [ngClass]="d.set ? 'mk-warn' : 'mk-off'">{{ d.set ? 'Ceiling set: ' + d.allowed.length + ' permissions' : 'No ceiling: users follow their roles' }}</span>
      }
    </div>

    @if (institute) {
      <section class="tcard">
        <div class="tcard-head"><span class="tcard-title">Allowed for this institute</span>
          @if (d.can_edit) {
            <div class="flex gap-2">
              @if (d.set) { <button class="btn-secondary text-xs" (click)="clear()" [disabled]="busy()">Remove ceiling</button> }
              <button class="btn-primary text-xs" (click)="save()" [disabled]="busy()">Save ceiling</button>
            </div>
          }
        </div>
        <div class="tcard-body">
          <p class="text-xs muted mb-2">An action needs its module's View too; one without View is dropped on save.</p>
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
  } @else if (!error()) { <p class="text-sm muted">Loading…</p> }
</div>
  `,
})
export class InstituteCeilingComponent implements OnInit {
  readonly data = signal<any>(null);
  readonly picked = signal<Set<string>>(new Set());
  readonly busy = signal(false);
  readonly error = signal('');
  readonly message = signal('');
  institute: number | null = null;

  readonly modules = computed(() => {
    const d = this.data(); if (!d) return [];
    const by = new Map<string, Perm[]>();
    for (const p of d.permissions as Perm[]) { if (!by.has(p.module)) by.set(p.module, []); by.get(p.module)!.push(p); }
    return [...by.entries()].map(([module, perms]) => ({ module, label: perms[0].label.replace(/\s*[—-].*$/, ''), perms }));
  });

  constructor(private api: ApiService) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    const params: Record<string, string | number> = {};
    if (this.institute) params['institutionId'] = this.institute;
    this.api.get<any>('/institute-ceiling', params).subscribe({
      next: r => {
        if (!this.institute && r.data.institutes?.length) { this.institute = r.data.institutes[0].id; this.load(); return; }
        this.data.set(r.data);
        // With no ceiling yet, start from everything so saving does not lock an institute out by accident.
        this.picked.set(new Set(r.data.set ? r.data.allowed : (r.data.permissions as Perm[]).map(p => p.code)));
      },
      error: e => this.error.set(e.error?.message || 'Could not load the ceiling.'),
    });
  }

  toggle(code: string): void {
    const s = new Set(this.picked());
    if (s.has(code)) s.delete(code); else s.add(code);
    this.picked.set(s);
  }

  save(): void { this.send({ allowed: [...this.picked()] }); }

  clear(): void {
    if (!confirm('Remove the ceiling? The institute\'s logins then follow their roles again.')) return;
    this.send({ clear: true });
  }

  private send(body: any): void {
    if (!this.institute) return;
    this.busy.set(true); this.error.set(''); this.message.set('');
    this.api.put<any>(`/institute-ceiling/${this.institute}`, body).subscribe({
      next: r => { this.busy.set(false); this.message.set(r.message || 'Saved.'); this.load(); },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'That was refused.'); },
    });
  }

  fn(f: string): string { return f ? f.charAt(0).toUpperCase() + f.slice(1) : f; }
}
