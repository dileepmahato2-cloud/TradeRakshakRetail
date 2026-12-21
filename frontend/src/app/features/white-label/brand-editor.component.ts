import { Component, Input, OnChanges, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { BrandService } from '../../core/services/brand.service';

/**
 * White-label editor (Phase 7, design section 11). Forms and pickers only: no code, no CSS. Changes stay in the draft
 * until published; every publish is a numbered version and any earlier one can be re-published. The market colours,
 * the data chip and the risk wording are shown in the preview but cannot be changed.
 */
@Component({
  selector: 'app-brand-editor',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .grid-ed{display:grid;grid-template-columns:minmax(0,1.1fr) minmax(0,1fr);gap:16px}
    @media (max-width:1100px){.grid-ed{grid-template-columns:minmax(0,1fr)}}
    .sec{padding:14px 16px}
    .sec h3{font-weight:700;font-size:14px;margin-bottom:10px}
    label.f{display:block;font-size:13px;margin-bottom:10px}
    label.f input[type=text],label.f input[type=email],label.f textarea,label.f select{width:100%;margin-top:4px}
    .row2{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:10px}
    @media (max-width:520px){.row2{grid-template-columns:minmax(0,1fr)}}
    .sw{width:42px;height:34px;padding:0;border:1px solid var(--border);border-radius:8px;background:none}
    .err{color:var(--tx-dc2626, #DC2626)}.ok{color:var(--tx-0f766e, #0F766E)}
    .pv{border:1px solid var(--border);border-radius:14px;overflow:hidden;background:var(--surface)}
    .pv-top{display:flex;align-items:center;gap:10px;padding:10px 12px;font-weight:700}
    .pv-body{display:grid;grid-template-columns:150px 1fr;min-height:260px}
    @media (max-width:520px){.pv-body{grid-template-columns:1fr}}
    .pv-nav{border-right:1px solid var(--border);padding:8px;font-size:12.5px}
    .pv-nav div{padding:6px 8px;border-radius:8px}
    .pv-nav .on{font-weight:700}
    .pv-main{padding:14px;font-size:13px}
    .chip{display:inline-flex;align-items:center;gap:4px;font-size:11.5px;font-weight:700;padding:3px 8px;border-radius:999px}
    .up{background:var(--bg-14b8a6, #14B8A6);color:#04201d}.down{background:var(--bg-dc2626, #DC2626);color:#fff}.warn{background:var(--bg-f59e0b, #F59E0B);color:#1f1300}
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border)}
    code{font-size:12px;word-break:break-all}
    .logo{width:56px;height:56px;object-fit:contain;border:1px dashed var(--border);border-radius:10px}
  `],
  template: `
@if (error()) { <p class="text-sm err p-2" role="alert">⚠ {{ error() }}</p> }
@if (d(); as d) {
<div class="grid-ed">
  <div class="space-y-4">
    <div class="tcard sec">
      <h3>Identity</h3>
      <label class="f">Display name *<input class="input" type="text" [(ngModel)]="b.displayName" maxlength="60" (ngModelChange)="dirty()"></label>
      <div class="row2">
        <label class="f">Short name<input class="input" type="text" [(ngModel)]="b.shortName" maxlength="16" (ngModelChange)="dirty()"></label>
        <label class="f">Tagline<input class="input" type="text" [(ngModel)]="b.tagline" maxlength="120" (ngModelChange)="dirty()"></label>
      </div>
      <div class="flex flex-wrap gap-4">
        @for (k of logoKinds; track k.key) {
          <div class="text-sm">
            <div class="mb-1">{{ k.label }}</div>
            <div class="flex items-center gap-2">
              @if (brands.logoUrl(b[k.key])) { <img class="logo" [src]="brands.logoUrl(b[k.key])" [alt]="k.label"> } @else { <span class="logo inline-flex items-center justify-center muted text-xs">none</span> }
              <label class="btn-secondary cursor-pointer text-xs">Upload<input type="file" accept="image/png,image/jpeg" class="sr-only" (change)="upload($event, k.kind, k.key)"></label>
              @if (b[k.key]) { <button class="btn-secondary text-xs" (click)="b[k.key] = null; dirty()">Remove</button> }
            </div>
          </div>
        }
      </div>
      <p class="text-xs muted mt-2">PNG or JPEG under 200 KB. Each image is checked and re-saved; SVG is not accepted.</p>
    </div>

    <div class="tcard sec">
      <h3>Colours</h3>
      <div class="row2">
        @for (c of colourKeys; track c.key) {
          <label class="f">{{ c.label }}
            <span class="flex gap-2 items-center mt-1">
              <input type="color" class="sw" [(ngModel)]="b[c.key]" (ngModelChange)="dirty()" [attr.aria-label]="c.label + ' picker'">
              <input class="input w-28" type="text" [(ngModel)]="b[c.key]" (ngModelChange)="dirty()" maxlength="7">
            </span>
          </label>
        }
      </div>
      <label class="f">Default look
        <select class="input" [(ngModel)]="b.theme" (ngModelChange)="dirty()"><option value="light">Light</option><option value="dark">Dark</option></select>
      </label>
      <p class="text-xs muted">Up, down and warning colours, the Live / Delayed 30 D chip and the risk wording are fixed for every brand.</p>
    </div>

    <div class="tcard sec">
      <h3>Login page</h3>
      <label class="f">Welcome heading<input class="input" type="text" [(ngModel)]="b.loginHeading" maxlength="80" (ngModelChange)="dirty()"></label>
      <label class="f">Short text<textarea class="input" rows="2" [(ngModel)]="b.loginText" maxlength="400" (ngModelChange)="dirty()"></textarea></label>
      <div class="row2">
        <label class="f">Support email<input class="input" type="email" [(ngModel)]="b.supportEmail" (ngModelChange)="dirty()"></label>
        <label class="f">Support phone<input class="input" type="text" [(ngModel)]="b.supportPhone" (ngModelChange)="dirty()"></label>
        <label class="f">Terms link (https://)<input class="input" type="text" [(ngModel)]="b.termsUrl" (ngModelChange)="dirty()"></label>
        <label class="f">Privacy link (https://)<input class="input" type="text" [(ngModel)]="b.privacyUrl" (ngModelChange)="dirty()"></label>
      </div>
      <p class="text-xs muted">Plain text only: no HTML, no scripts.</p>
    </div>

    <div class="tcard sec">
      <h3>Modules your people see</h3>
      <p class="text-xs muted mb-2">Switching a module off hides it from this institute's menu. It never grants anything the plan or role does not include. Support, notifications and profile always stay.</p>
      <div class="grid sm:grid-cols-2 gap-1">
        @for (m of d.menu; track m.route) {
          <label class="text-sm"><input type="checkbox" [checked]="!hidden(m.route)" (change)="toggle(m.route)"> {{ m.label }} <span class="muted text-xs">· {{ m.section }}</span></label>
        }
      </div>
      @if (d.can_hide_powered_by) {
        <label class="text-sm block mt-3"><input type="checkbox" [(ngModel)]="b.hidePoweredBy" (ngModelChange)="dirty()"> Hide "Powered by TradeRakshak" (paid option; the legal notice naming the operator always stays)</label>
      }
    </div>

    <div class="flex flex-wrap gap-2 items-center">
      <button class="btn-primary" [disabled]="busy()" (click)="save()">Save draft</button>
      <input class="input min-w-[220px]" type="text" [(ngModel)]="note" placeholder="Note for this version (optional)" maxlength="200">
      <button class="btn-secondary" [disabled]="busy() || changed || !d.checks.ok" (click)="publish()">Publish</button>
      @if (changed) { <span class="text-sm muted">Unsaved changes: save the draft to check and publish.</span> }
    </div>
    @if (msg()) { <p class="text-sm" role="status">{{ msg() }}</p> }

    <div class="tcard sec">
      <h3>Checks</h3>
      @for (p of d.checks.problems; track $index) { <p class="text-sm err">⚠ {{ p }}</p> }
      @for (n of d.checks.notes; track $index) { <p class="text-sm ok">✓ {{ n }}</p> }
      @if (d.checks.ok) { <p class="text-sm ok">✓ Ready to publish.</p> }
    </div>
  </div>

  <div class="space-y-4">
    <div class="flex items-center justify-between gap-2">
      <h3 class="font-semibold">Live preview</h3>
      <div class="flex gap-2" role="group" aria-label="Preview as">
        <button [class]="asStudent ? 'btn-secondary' : 'btn-primary'" (click)="asStudent = false" [attr.aria-pressed]="!asStudent">Login page</button>
        <button [class]="asStudent ? 'btn-primary' : 'btn-secondary'" (click)="asStudent = true" [attr.aria-pressed]="asStudent">View as student</button>
      </div>
    </div>
    <div class="pv" [attr.data-theme]="b.theme">
      @if (!asStudent) {
        <div class="p-6 text-center space-y-3">
          @if (brands.logoUrl(b.logoLight)) { <img [src]="brands.logoUrl(b.logoLight)" alt="" class="h-14 mx-auto object-contain"> }
          <div class="text-xl font-bold">{{ b.displayName || 'Display name' }}</div>
          @if (b.tagline) { <div class="text-sm muted">{{ b.tagline }}</div> }
          <div class="text-lg font-semibold">{{ b.loginHeading }}</div>
          @if (b.loginText) { <div class="text-sm muted">{{ b.loginText }}</div> }
          <div><span class="inline-block px-5 py-2 rounded-lg font-semibold" [style.background]="b.primary" [style.color]="ink(b.primary)">Sign in</span></div>
          @if (b.supportEmail || b.supportPhone) { <div class="text-xs muted">Help: {{ b.supportEmail }} {{ b.supportPhone }}</div> }
          @if (!b.hidePoweredBy) { <div class="text-xs muted">Powered by TradeRakshak</div> }
        </div>
      } @else {
        <div class="pv-top" [style.background]="b.primary" [style.color]="ink(b.primary)">
          @if (brands.logoUrl(b.logoLight)) { <img [src]="brands.logoUrl(b.logoLight)" alt="" class="h-6 object-contain"> }
          <span>{{ b.shortName || b.displayName }}</span>
          <span class="ml-auto chip warn">DELAYED 30 D</span>
        </div>
        <div class="pv-body">
          <div class="pv-nav">
            @for (m of studentMenu(); track m.route; let i = $index) { <div [class.on]="i === 0" [style.background]="i === 0 ? b.accent : null" [style.color]="i === 0 ? ink(b.accent) : null">{{ m.label }}</div> }
            <div>My Requests</div><div>Notifications</div>
          </div>
          <div class="pv-main space-y-3">
            <div class="font-semibold">{{ studentMenu()[0]?.label || 'Home' }}</div>
            <div class="flex flex-wrap gap-2"><span class="chip up">▲ RELIANCE +1.2%</span><span class="chip down">▼ INFY −0.8%</span><span class="chip warn">⚠ High volatility</span></div>
            <p class="text-xs muted">These market colours and the data chip are fixed and look the same under every brand. Prices shown to institute students are 30 days old.</p>
            <span class="inline-block px-4 py-1.5 rounded-lg text-sm font-semibold" [style.background]="b.primary" [style.color]="ink(b.primary)">Primary button</span>
          </div>
        </div>
      }
    </div>

    <div class="tcard sec">
      <h3>Versions</h3>
      @if (!d.versions.length) { <p class="text-sm muted">Nothing published yet. Users see the platform's look.</p> }
      @else {
        <div class="tw"><table><thead><tr><th>Version</th><th>Status</th><th>Published</th><th>By</th><th>Note</th><th></th></tr></thead>
        <tbody>@for (v of d.versions; track v.version_no) {
          <tr><td>v{{ v.version_no }}</td><td>{{ v.status === 'PUBLISHED' ? '● Live' : 'Earlier' }}</td><td>{{ v.published_at | date:'d MMM y, HH:mm' }}</td><td>{{ v.published_by }}</td><td>{{ v.note }}</td>
            <td>@if (v.status !== 'PUBLISHED') { <button class="btn-secondary text-xs" (click)="rollback(v.version_no)">Re-publish</button> }</td></tr>
        }</tbody></table></div>
      }
      <div class="flex flex-wrap gap-2 mt-3">
        <button class="btn-secondary" (click)="exportXml()">Export XML</button>
        <label class="btn-secondary cursor-pointer">Import XML<input type="file" accept=".xml,application/xml,text/xml" class="sr-only" (change)="importXml($event)"></label>
      </div>
      <p class="text-xs muted mt-1">An import becomes the draft after the same checks; nothing is published by importing.</p>
    </div>

    @if (instId !== 1) {
    <div class="tcard sec">
      <h3>Address</h3>
      @if (!d.platform_domain) { <p class="text-sm muted">Sub-domains are not available yet: the platform domain is not set (Application Settings, white_label.platform_domain).</p> }
      @else {
        <div class="flex flex-wrap gap-2 items-end">
          <label class="f mb-0">Sub-domain<span class="flex items-center gap-1 mt-1"><input class="input w-40" type="text" [(ngModel)]="sub" maxlength="30"><span class="text-sm muted">.{{ d.platform_domain }}</span></span></label>
          <button class="btn-secondary" (click)="setSub()">Use this</button>
        </div>
        <div class="flex flex-wrap gap-2 items-end mt-3">
          <label class="f mb-0">Custom domain<input class="input mt-1" type="text" [(ngModel)]="custom" placeholder="learn.example.com"></label>
          <button class="btn-secondary" (click)="addCustom()">Add</button>
        </div>
      }
      @if (d.domains.length) {
        <div class="tw mt-3"><table><thead><tr><th>Address</th><th>Status</th><th>DNS records to create</th><th></th></tr></thead>
        <tbody>@for (x of d.domains; track x.id) {
          <tr><td>{{ x.host }}</td>
            <td [class.err]="x.status === 'FAILED' || x.status === 'DANGLING'">{{ x.status === 'ACTIVE' || x.status === 'VERIFIED' ? '✓ ' : x.status === 'PENDING' ? '… ' : '⚠ ' }}{{ x.status }}@if (x.last_result) { <div class="text-xs muted whitespace-normal">{{ x.last_result }}</div> }</td>
            <td class="whitespace-normal">@if (x.kind === 'CUSTOM') { <div class="text-xs">CNAME <code>{{ x.host }}</code> → <code>{{ x.cname_target }}</code></div><div class="text-xs">TXT <code>_traderakshak.{{ x.host }}</code> = <code>{{ x.txt_token }}</code></div> } @else { <span class="text-xs muted">Ready, no DNS needed</span> }</td>
            <td class="whitespace-nowrap">@if (x.kind === 'CUSTOM') { <button class="btn-secondary text-xs" (click)="checkDns(x.id)">Check DNS</button> } <button class="btn-secondary text-xs" (click)="removeDomain(x.id)">Remove</button></td></tr>
        }</tbody></table></div>
        <p class="text-xs muted mt-1">A custom domain goes live after both records are found and the Super Admin switches it on. If its CNAME later points elsewhere it is marked dangling, so the name cannot be taken over.</p>
      }
    </div>
    }
  </div>
</div>
}`
})
export class BrandEditorComponent implements OnChanges {
  @Input() instId = 0;
  d = signal<any>(null); error = signal(''); msg = signal(''); busy = signal(false);
  b: any = {}; changed = false; asStudent = false; note = ''; sub = ''; custom = '';
  readonly logoKinds = [
    { key: 'logoLight', kind: 'LOGO_LIGHT', label: 'Logo (light)' },
    { key: 'logoDark', kind: 'LOGO_DARK', label: 'Logo (dark)' },
    { key: 'favicon', kind: 'FAVICON', label: 'Favicon' }];
  readonly colourKeys = [{ key: 'primary', label: 'Primary' }, { key: 'accent', label: 'Accent' }];
  constructor(private api: ApiService, public brands: BrandService) {}

  ngOnChanges() { if (this.instId) this.load(); }
  private base() { return `/brand/editor/${this.instId}`; }
  load() {
    this.error.set('');
    this.api.get<any>(this.base()).subscribe({ next: r => this.show(r.data), error: e => this.error.set(e?.error?.message || 'The brand could not be opened.') });
  }
  private show(data: any, text = '') {
    this.d.set(data); this.b = JSON.parse(JSON.stringify(data.draft)); this.b.hiddenMenu = this.b.hiddenMenu || [];
    this.changed = false; this.busy.set(false); if (text) this.msg.set(text);
  }
  private fail(e: any) { this.busy.set(false); this.msg.set('⚠ ' + (e?.error?.message || 'That did not work.')); }
  dirty() { this.changed = true; }
  hidden(route: string) { return (this.b.hiddenMenu || []).includes(route); }
  toggle(route: string) {
    const h: string[] = this.b.hiddenMenu || [];
    this.b.hiddenMenu = h.includes(route) ? h.filter(r => r !== route) : [...h, route]; this.dirty();
  }
  studentMenu() { return (this.d()?.menu || []).filter((m: any) => !this.hidden(m.route)).slice(0, 6); }
  /** The same rule as the server's contrast guard, for the preview only. */
  ink(hex: string): string {
    if (!/^#[0-9a-fA-F]{6}$/.test(hex || '')) return 'var(--tx-ffffff, #FFFFFF)';
    const ch = (i: number) => { const c = parseInt(hex.slice(i, i + 2), 16) / 255; return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); };
    const l = 0.2126 * ch(1) + 0.7152 * ch(3) + 0.0722 * ch(5);
    const white = 1.05 / (l + 0.05), dark = (l + 0.05) / (0.0129 + 0.05);
    return white >= dark ? 'var(--tx-ffffff, #FFFFFF)' : 'var(--tx-0f172a, #0F172A)';
  }
  save() {
    this.busy.set(true);
    this.api.put<any>(this.base() + '/draft', this.b).subscribe({ next: r => this.show(r.data, r.message), error: e => this.fail(e) });
  }
  publish() {
    this.busy.set(true);
    this.api.post<any>(this.base() + '/publish', { note: this.note }).subscribe({ next: r => { this.note = ''; this.show(r.data, 'Published. People of this institute see it the next time a page loads.'); }, error: e => this.fail(e) });
  }
  rollback(v: number) {
    this.busy.set(true);
    this.api.post<any>(`${this.base()}/rollback/${v}`, {}).subscribe({ next: r => this.show(r.data, r.message), error: e => this.fail(e) });
  }
  upload(ev: Event, kind: string, key: string) {
    const input = ev.target as HTMLInputElement; const f = input.files?.[0]; input.value = '';
    if (!f) return;
    const fd = new FormData(); fd.append('file', f);
    this.api.upload<any>(`${this.base()}/asset/${kind}`, fd).subscribe({ next: r => { this.b[key] = r.data.id; this.dirty(); this.msg.set('Image checked. Save the draft to keep it.'); }, error: e => this.fail(e) });
  }
  exportXml() {
    this.api.blob(this.base() + '/export').subscribe({ next: blob => { const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = `brand-${this.instId}.xml`; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 5000); } });
  }
  importXml(ev: Event) {
    const input = ev.target as HTMLInputElement; const f = input.files?.[0]; input.value = '';
    if (!f) return;
    const fd = new FormData(); fd.append('file', f);
    this.api.upload<any>(this.base() + '/import', fd).subscribe({ next: r => this.show(r.data, r.message), error: e => this.fail(e) });
  }
  setSub() { this.api.post<any>(this.base() + '/subdomain', { name: this.sub }).subscribe({ next: r => this.show(r.data, r.message), error: e => this.fail(e) }); }
  addCustom() { this.api.post<any>(this.base() + '/domains', { host: this.custom }).subscribe({ next: r => { this.custom = ''; this.show(r.data, r.message); }, error: e => this.fail(e) }); }
  checkDns(id: number) { this.api.post<any>(`${this.base()}/domains/${id}/check`, {}).subscribe({ next: r => this.show(r.data, r.message), error: e => this.fail(e) }); }
  removeDomain(id: number) { this.api.delete<any>(`${this.base()}/domains/${id}`).subscribe({ next: r => this.show(r.data, r.message), error: e => this.fail(e) }); }
}
