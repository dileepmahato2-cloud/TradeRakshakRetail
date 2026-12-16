import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';
import { BrandEditorComponent } from './brand-editor.component';

/**
 * Administration > White Label: a Super Admin picks any institute or the platform default and decides which institutes
 * have white label; brand staff see only the institutes assigned to them.
 */
@Component({
  selector: 'app-white-label',
  standalone: true,
  imports: [CommonModule, FormsModule, BrandEditorComponent],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div class="flex flex-wrap items-end justify-between gap-3">
    <div>
      <h1 class="text-xl font-bold">White Label</h1>
      <p class="text-sm text-slate-400 mt-1">Institute brands: draft, preview, publish, roll back. Institution 1 is the platform's own default.</p>
    </div>
    <label class="text-sm">Institute
      <select [(ngModel)]="inst" class="input ml-1" style="width:auto">
        @for (i of list(); track i.id) { <option [ngValue]="i.id">{{ i.id === 1 ? 'Platform default' : i.name }}{{ i.short_code ? ' (' + i.short_code + ')' : '' }}</option> }
      </select>
    </label>
  </div>
  @if (current(); as c) {
    @if (c.id !== 1) {
      <div class="tcard p-3 flex flex-wrap items-center gap-3 text-sm">
        <span>{{ c.white_label_allowed ? '✓ White label is included for this institute.' : '✗ White label is not included: the Institute Admin cannot open Brand, and a published brand does not show.' }}</span>
        @if (isSuper) {
          <button class="btn-secondary text-xs" (click)="setAllowed(c, !c.white_label_allowed)">{{ c.white_label_allowed ? 'Switch white label off' : 'Switch white label on' }}</button>
        }
        @if (msg) { <span class="text-xs muted">{{ msg }}</span> }
      </div>
    }
  }
  @if (loaded && !list().length) { <p class="text-sm muted">No institute is assigned to you yet. A Super Admin assigns institutes under Permissions.</p> }
  @if (inst) { <app-brand-editor [instId]="inst" /> }
</div>`
})
export class WhiteLabelComponent implements OnInit {
  list = signal<any[]>([]); inst = 0; loaded = false; msg = '';
  readonly isSuper: boolean;
  constructor(private api: ApiService, auth: AuthService) { this.isSuper = auth.isSuperAdmin(); }
  ngOnInit() {
    this.api.get<any>('/brand/institutions').subscribe(r => {
      this.list.set(r.data || []); this.loaded = true;
      const first = (r.data || []).find((i: any) => i.id !== 1) || (r.data || [])[0]; this.inst = first?.id || 0;
    });
  }
  current(): any { return this.list().find(i => i.id === this.inst) || null; }
  setAllowed(c: any, allowed: boolean) {
    if (!allowed && !confirm(`Switch white label off for ${c.name}? Its published brand stops showing and its Institute Admin can no longer open Brand.`)) return;
    this.api.put<any>(`/brand/institutions/${c.id}/allowed`, { allowed }).subscribe({
      next: r => { this.list.set(this.list().map(i => i.id === c.id ? { ...i, white_label_allowed: allowed } : i)); this.msg = r.message || ''; },
      error: e => this.msg = e.error?.message || 'Refused.' });
  }
}
