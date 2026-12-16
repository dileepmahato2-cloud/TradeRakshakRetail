import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { BrandEditorComponent } from './brand-editor.component';

/** Administration > White Label (Phase 7): the platform's brand staff pick any institute, or the platform default. */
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
  @if (inst) { <app-brand-editor [instId]="inst" /> }
</div>`
})
export class WhiteLabelComponent implements OnInit {
  list = signal<any[]>([]); inst = 0;
  constructor(private api: ApiService) {}
  ngOnInit() {
    this.api.get<any>('/brand/institutions').subscribe(r => { this.list.set(r.data || []); const first = (r.data || []).find((i: any) => i.id !== 1) || (r.data || [])[0]; this.inst = first?.id || 0; });
  }
}
