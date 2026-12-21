import { Component, Input, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { ScreenStateComponent } from './screen-state.component';

/**
 * The one body every stub screen now has. A stub is a screen whose whole content was
 * {{ data | json }} - see docs/enhancement/stub-screens.md for the ten and what each exposes.
 *
 * Two gates, both must pass: the login holds `dev.view` (V139 grants it to SUPER_ADMIN alone) and
 * the `dev_preview_screens` switch is on (V139 inserts it off). Anyone else gets "This screen is
 * not available" and NO request is sent, so a dump of strategy logic or of agents' names, emails
 * and mobile numbers is not fetched, never mind rendered.
 *
 * Where no controller serves the address, nothing is requested at all: the screen says so instead
 * of firing a call that can only 404.
 */
@Component({
  selector: 'app-stub-screen',
  standalone: true,
  imports: [CommonModule, ScreenStateComponent],
  styles: [`
    :host{display:block}
    .banner{display:flex;gap:10px;align-items:center;padding:10px 14px;margin-bottom:14px;
            border:1px solid var(--warning-border,#92400e);background:var(--warning-bg,#78350f22);
            border-radius:8px;color:var(--warning-text,#fde68a);font-size:12px}
    .head{display:flex;gap:10px;align-items:baseline;flex-wrap:wrap;margin-bottom:10px}
    h1{font-size:19px;font-weight:800;margin:0;color:var(--text)}
    .addr{font-family:ui-monospace,monospace;font-size:12px;color:var(--text-muted)}
    pre{font-size:12px;background:var(--surface-2,#0f172a);border:1px solid var(--border);
        border-radius:8px;padding:12px;overflow:auto;max-height:70vh;margin:0}
    details{margin-top:10px}
    summary{cursor:pointer;font-size:13px;font-weight:700;color:var(--text)}
  `],
  template: `
    @if (!allowed()) {
      <app-screen-state kind="missing"
        detail="This screen is a developer preview and is switched off." />
    } @else {
      <div class="p-6">
        <div class="banner" role="status">
          <span aria-hidden="true">&#9888;</span>
          <span><strong>Developer preview.</strong> Unfinished screen, shown because you are a Super Admin
                and developer preview screens are switched on. It renders the server's answer as it comes.</span>
        </div>
        <div class="head"><h1>{{ title }}</h1><span class="addr">{{ endpoint || 'no endpoint' }}</span></div>

        @if (!endpoint) {
          <app-screen-state kind="missing"
            detail="Endpoint not implemented: no controller serves this address, so nothing was requested." />
        } @else if (loading()) {
          <p class="text-sm" style="color:var(--text-muted)">Loading…</p>
        } @else if (failed()) {
          <app-screen-state kind="error" [detail]="failed()!" [onRetryFn]="reload" />
        } @else {
          <details open>
            <summary>Server answer ({{ size() }})</summary>
            <pre>{{ pretty() }}</pre>
          </details>
        }
      </div>
    }
  `,
})
export class StubScreenComponent implements OnInit {
  /** What the screen is called. */
  @Input() title = 'Developer preview';
  /** The address to read, or '' where no controller serves one - then nothing is requested. */
  @Input() endpoint = '';

  loading = signal(false);
  failed = signal<string | null>(null);
  data = signal<unknown>(null);

  constructor(private api: ApiService, private access: AccessService) {}

  allowed(): boolean {
    return this.access.can('dev.view') && !!this.access.info()?.features?.['dev_preview_screens'];
  }

  ngOnInit(): void { this.reload(); }

  /** An arrow property so it can be handed to the Retry button without losing `this`. */
  reload = (): void => {
    if (!this.allowed() || !this.endpoint) return;
    this.loading.set(true);
    this.failed.set(null);
    this.api.get<any>(this.endpoint).subscribe({
      next: r => { this.data.set(r?.data ?? r); this.loading.set(false); },
      error: e => { this.failed.set(e?.error?.message || `The server answered ${e?.status ?? 'with an error'}.`); this.loading.set(false); },
    });
  };

  pretty(): string { return JSON.stringify(this.data(), null, 2); }

  size(): string {
    const d = this.data();
    if (Array.isArray(d)) return `${d.length} row${d.length === 1 ? '' : 's'}`;
    if (d && typeof d === 'object') return `${Object.keys(d).length} field${Object.keys(d).length === 1 ? '' : 's'}`;
    return 'one value';
  }
}
