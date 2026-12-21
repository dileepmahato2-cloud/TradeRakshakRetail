import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

interface BField { key: string; label: string; kind: 'TEXT' | 'SECRET' | 'URL'; required: boolean; entered: string; help: string;
  value?: string; stored?: boolean; changed_at?: string; store?: string; }
interface Broker { code: string; name: string; status: string; login_flow: string; token_lifetime: string; static_ip_rule: string; docs_url: string; fields: BField[]; }
interface Conn { id: number; broker: string; broker_name: string; adapter: boolean; label: string; fields: BField[]; health: string;
  last_test_at: string | null; last_test_message: string | null; token_expires_at: string | null; static_ip: string | null; static_ip_rule: string; legacy: boolean; }

/**
 * Broker connections, generic (design v5, section 8). The connect form is drawn from the broker's fields as the
 * server lists them, so a new broker needs no screen change. Secret fields can be written or replaced, never read
 * back: the screen only ever shows "stored". Trade functions stay off; nothing here places or suggests an order.
 */
@Component({
  selector: 'app-broker-connections',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    .grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(320px,1fr));gap:14px}
    .field{display:block;font-size:12px;color:var(--text-muted);margin-bottom:4px}
    .row{display:flex;justify-content:space-between;gap:10px;align-items:center;padding:6px 0;border-bottom:1px solid var(--border);font-size:13px}
    .row:last-child{border-bottom:0}
    .muted{color:var(--text-muted)}
    .pick{display:flex;flex-wrap:wrap;gap:8px}
    .pick button{padding:8px 14px;border-radius:10px;border:1px solid var(--border);background:var(--surface);color:var(--text);font-weight:600;font-size:13px}
    .pick button[aria-pressed=true]{border-color:var(--gold, var(--bd-c9a227, #c9a227));box-shadow:inset 0 -3px 0 var(--gold, #c9a227)}
    .dialog{position:fixed;inset:0;background:rgba(0,0,0,.55);display:flex;align-items:center;justify-content:center;z-index:60;padding:12px}
    .dialog > div{background:var(--surface);border:1px solid var(--border-strong);border-radius:12px;max-width:520px;width:100%;max-height:90vh;overflow:auto}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Broker connections</h1>
    <p class="text-sm text-slate-400 mt-1 max-w-3xl">Connect a broker account for prices and portfolio reads. Secrets (PINs, TOTP keys, API secrets) can be entered or replaced but are never shown again — not here, not in any download, not in logs. Ordering stays switched off.</p>
    <p class="text-xs text-slate-400 mt-1">Dhan's daily token is made on the <a routerLink="/broker" class="underline">Broker</a> screen; Dhan connections then show here too.</p>
  </div>
  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up" role="status" style="white-space:normal">{{ message() }}</p> }

  <section class="grid">
    @for (c of conns(); track c.id) {
      <article class="tcard">
        <div class="tcard-head">
          <span class="tcard-title">{{ c.label || c.broker_name }} <span class="text-xs muted">· {{ c.broker_name }}</span></span>
          <span class="mk" [ngClass]="chip(c.health).cls" [attr.aria-label]="'Health: ' + chip(c.health).text">{{ chip(c.health).text }}</span>
        </div>
        <div class="tcard-body">
          @for (f of c.fields; track f.key) {
            <div class="row">
              <span>{{ f.label }}</span>
              @if (f.kind === 'SECRET') {
                <span class="flex items-center gap-2">
                  <span class="text-xs" [ngClass]="f.stored ? '' : 'muted'">{{ f.stored ? '●●●● stored' : 'not stored' }}</span>
                  @if (!c.legacy) { <button class="btn-secondary text-xs" (click)="openSecret(c, f)">{{ f.stored ? 'Replace' : 'Add' }}</button> }
                </span>
              } @else { <span class="text-xs">{{ f.value || '–' }}</span> }
            </div>
          }
          <div class="row"><span>Static IP</span>
            <span class="flex items-center gap-2"><span class="text-xs">{{ c.static_ip || 'not set' }}</span>
              <button class="btn-secondary text-xs" (click)="openIp(c)">{{ c.static_ip ? 'Change' : 'Set' }}</button></span></div>
          <p class="text-xs muted mt-2">{{ c.last_test_at ? ('Last test ' + (c.last_test_at | date:'d MMM, HH:mm') + ': ' + (c.last_test_message || '')) : 'Not tested yet.' }}</p>
          @if (c.token_expires_at) { <p class="text-xs muted">Token valid until {{ c.token_expires_at | date:'d MMM, HH:mm' }}.</p> }
          @if (!c.adapter) { <p class="text-xs muted">Prices and orders from {{ c.broker_name }} need its adapter, which is not built yet. Test checks the details are complete.</p> }
          <div class="flex gap-2 mt-3">
            <button class="btn-primary text-xs" (click)="test(c)" [disabled]="busy()">Test</button>
            @if (!c.legacy) { <button class="btn-secondary text-xs" (click)="remove(c)" [disabled]="busy()">Remove</button> }
          </div>
        </div>
      </article>
    } @empty {
      @if (!loading()) { <p class="text-sm muted">No connections yet. Add one below.</p> }
    }
  </section>

  <section class="tcard">
    <div class="tcard-head"><span class="tcard-title">Add a connection</span></div>
    <div class="tcard-body space-y-3">
      <div class="pick" role="group" aria-label="Broker">
        @for (b of addable(); track b.code) { <button [attr.aria-pressed]="sel()?.code === b.code" (click)="pick(b)">{{ b.name }}</button> }
      </div>
      @if (sel(); as b) {
        <div class="text-xs muted space-y-1">
          <p><b>How it logs in:</b> {{ b.login_flow }}</p>
          <p><b>Token lasts:</b> {{ b.token_lifetime || 'not stated' }}</p>
          <p><b>Static IP:</b> {{ b.static_ip_rule }}</p>
          <p><a [href]="b.docs_url" target="_blank" rel="noopener" class="underline">{{ b.name }} developer documentation</a></p>
        </div>
        <form class="space-y-3" (ngSubmit)="add()" autocomplete="off">
          <div><label class="field" for="lbl">Name for this connection (optional)</label><input id="lbl" name="lbl" class="input w-full" [(ngModel)]="label" maxlength="60"></div>
          @for (f of b.fields; track f.key) {
            <div>
              <label class="field" [for]="'f-' + f.key">{{ f.label }}{{ f.required ? '' : ' (optional)' }}{{ f.entered === 'DAILY' ? ' · changes daily' : '' }}</label>
              <input class="input w-full" [id]="'f-' + f.key" [name]="f.key" [(ngModel)]="values[f.key]"
                     [type]="f.kind === 'SECRET' ? 'password' : (f.kind === 'URL' ? 'url' : 'text')"
                     [attr.autocomplete]="f.kind === 'SECRET' ? 'new-password' : 'off'" spellcheck="false" maxlength="500">
              @if (f.help) { <p class="text-xs muted mt-1">{{ f.help }}</p> }
            </div>
          }
          <button class="btn-primary text-sm" [disabled]="busy()">Save connection</button>
        </form>
      }
    </div>
  </section>
</div>

@if (secret(); as s) {
  <div class="dialog" role="dialog" aria-modal="true" aria-label="Replace secret">
    <div><div class="tcard-head"><span class="tcard-title">{{ s.f.stored ? 'Replace' : 'Add' }} {{ s.f.label }}</span></div>
      <form class="tcard-body space-y-3" (ngSubmit)="saveSecret()" autocomplete="off">
        <p class="text-xs muted">The new value replaces the old one, which is deleted. It cannot be shown afterwards.</p>
        <input class="input w-full" type="password" name="sv" [(ngModel)]="secretValue" autocomplete="new-password" aria-label="New value" maxlength="500">
        <div class="flex justify-end gap-2"><button type="button" class="btn-secondary text-sm" (click)="secret.set(null); secretValue=''">Cancel</button>
          <button class="btn-primary text-sm" [disabled]="busy() || !secretValue.trim()">Save</button></div>
      </form></div>
  </div>
}
@if (ip(); as c) {
  <div class="dialog" role="dialog" aria-modal="true" aria-label="Static IP">
    <div><div class="tcard-head"><span class="tcard-title">Static IP for {{ c.label || c.broker_name }}</span></div>
      <form class="tcard-body space-y-3" (ngSubmit)="saveIp()">
        <p class="text-xs muted">{{ c.static_ip_rule }} Enter the public address the broker has on record. Leave empty to clear.</p>
        <input class="input w-full" name="ipv" [(ngModel)]="ipValue" placeholder="203.0.113.10" aria-label="Static IP address" maxlength="45">
        <div class="flex justify-end gap-2"><button type="button" class="btn-secondary text-sm" (click)="ip.set(null)">Cancel</button>
          <button class="btn-primary text-sm" [disabled]="busy()">Save</button></div>
      </form></div>
  </div>
}
  `,
})
export class BrokerConnectionsComponent implements OnInit {
  readonly brokers = signal<Broker[]>([]);
  readonly conns = signal<Conn[]>([]);
  readonly sel = signal<Broker | null>(null);
  readonly secret = signal<{ c: Conn; f: BField } | null>(null);
  readonly ip = signal<Conn | null>(null);
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly message = signal('');
  readonly addable = computed(() => this.brokers().filter(b => b.code !== 'DHAN'));
  values: Record<string, string> = {};
  label = ''; secretValue = ''; ipValue = '';

  constructor(private api: ApiService) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    this.api.get<any>('/broker-hub').subscribe({
      next: r => { this.brokers.set(r.data.brokers); this.conns.set(r.data.connections); this.loading.set(false); },
      error: e => { this.loading.set(false); this.error.set(e.error?.message || 'Could not load broker connections.'); },
    });
  }

  pick(b: Broker): void { this.sel.set(b); this.values = {}; this.label = ''; }

  chip(h: string): { text: string; cls: string } {
    return ({
      OK: { text: 'Connected', cls: 'mk-up' }, READY: { text: 'Details complete', cls: 'mk-up' },
      NOT_TESTED: { text: 'Not tested', cls: 'mk-off' }, INCOMPLETE: { text: 'Details missing', cls: 'mk-warn' },
      FAILED: { text: 'Test failed', cls: 'mk-down' }, EXPIRED: { text: 'Token expired', cls: 'mk-down' }, PAUSED: { text: 'Paused', cls: 'mk-off' },
    } as Record<string, { text: string; cls: string }>)[h] || { text: h, cls: 'mk-off' };
  }

  private run(o: any, done?: (r: any) => void): void {
    this.busy.set(true); this.error.set(''); this.message.set('');
    o.subscribe({
      next: (r: any) => { this.busy.set(false); this.message.set(r.data?.message || r.message || 'Done.'); done?.(r); this.load(); },
      error: (e: any) => { this.busy.set(false); this.error.set(e.error?.message || 'That was refused.'); },
    });
  }

  add(): void {
    const b = this.sel(); if (!b) return;
    this.run(this.api.post('/broker-hub/connections', { broker: b.code, label: this.label, values: this.values }), () => { this.values = {}; this.sel.set(null); });
  }

  test(c: Conn): void { this.run(this.api.post(`/broker-hub/connections/${c.id}/test`, {})); }

  remove(c: Conn): void {
    if (!confirm(`Remove ${c.label || c.broker_name}? Its stored secrets are deleted.`)) return;
    this.run(this.api.delete(`/broker-hub/connections/${c.id}`));
  }

  openSecret(c: Conn, f: BField): void { this.secretValue = ''; this.secret.set({ c, f }); }
  saveSecret(): void {
    const s = this.secret(); if (!s) return;
    const value = this.secretValue; this.secretValue = '';
    this.run(this.api.put(`/broker-hub/connections/${s.c.id}/secrets/${s.f.key}`, { value }), () => this.secret.set(null));
  }

  openIp(c: Conn): void { this.ipValue = c.static_ip || ''; this.ip.set(c); }
  saveIp(): void {
    const c = this.ip(); if (!c) return;
    this.run(this.api.put(`/broker-hub/connections/${c.id}/static-ip`, { static_ip: this.ipValue.trim() }), () => this.ip.set(null));
  }
}
