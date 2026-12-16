import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ApiService } from '../../core/services/api.service';
import { BrandEditorComponent } from './brand-editor.component';

/** Institute > Brand (Phase 7): an Institute Admin brands their own institute only (the server decides which). */
@Component({
  selector: 'app-institute-brand',
  standalone: true,
  imports: [CommonModule, BrandEditorComponent],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Brand</h1>
    <p class="text-sm text-slate-400 mt-1">How your students see the platform: name, logo, colours, login page and modules. No coding needed.</p>
  </div>
  @if (inst() && allowed()) { <app-brand-editor [instId]="inst()" /> }
  @else if (inst() && loaded()) { <p class="text-sm">✗ White label is not included for your institute yet. Ask TradeRakshak to switch it on.</p> }
  @else if (loaded()) { <p class="text-sm muted">This login has no institute to brand.</p> }
</div>`
})
export class InstituteBrandComponent implements OnInit {
  inst = signal(0); loaded = signal(false); allowed = signal(false);
  constructor(private api: ApiService) {}
  ngOnInit() { this.api.get<any>('/brand/institutions').subscribe({ next: r => { this.inst.set(r.data?.[0]?.id || 0); this.allowed.set(!!r.data?.[0]?.white_label_allowed); this.loaded.set(true); }, error: () => this.loaded.set(true) }); }
}
