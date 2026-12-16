import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

/**
 * Kill Switch (design v5 6.8 and 17): stop REAL orders for the whole platform, one broker or one saved
 * broker connection. Paper trading carries on. Who may switch is decided by the server; this screen
 * only shows what it is told.
 */
@Component({
  selector: 'app-kill-switch',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .state{display:flex;align-items:center;gap:12px;padding:14px;border-radius:10px;border:1px solid var(--border);margin-bottom:14px}
    .state.on{border-color:var(--danger);background:var(--danger-soft)}
    .state.off{border-color:var(--success-border);background:var(--success-soft)}
    .big{font-size:1.1rem;font-weight:700}
    th,td{white-space:nowrap}
  `],
  template: `
<div class="p-4 sm:p-6 max-w-[1320px] mx-auto">
  <h1>Kill Switch</h1>
  <p class="text-sm mb-4" style="color:var(--text-muted)">Stops real orders at once. Paper trading is not affected. Every switch is recorded with who, when and why.</p>

  @if (error()) { <div class="card mb-4" style="border-color:var(--danger)">✕ {{ error() }}</div> }
  @if (msg()) { <div class="card mb-4" style="border-color:var(--success)">✓ {{ msg() }}</div> }

  @if (s(); as st) {
    @if (globalOn(); as g) {
      <div class="state on"><span class="big">■ All real trading is STOPPED</span><span class="text-sm">since {{ g.set_at | date:'d MMM y, HH:mm' }} by {{ g.set_by_name }}: {{ g.reason }}</span></div>
    } @else {
      <div class="state off"><span class="big">● Real trading is not stopped platform-wide</span>
        @if ((st.live || []).length) { <span class="text-sm">{{ st.live.length }} narrower switch(es) on, listed below.</span> }</div>
    }

    @if (st.canEdit) {
      <div class="card mb-4">
        <div class="card-header">Switch on</div>
        <div class="grid gap-3" style="grid-template-columns:repeat(auto-fit,minmax(200px,1fr))">
          <div><label class="label">Stop</label>
            <select class="input" [(ngModel)]="scope" (ngModelChange)="target = ''">
              <option value="ALL">All real trading</option>
              <option value="BROKER">One broker</option>
              <option value="CONNECTION">One saved broker connection</option>
            </select></div>
          @if (scope === 'BROKER') {
            <div><label class="label">Broker</label>
              <select class="input" [(ngModel)]="target"><option value="">Choose…</option>
                @for (b of st.brokers || []; track b.code) { <option [value]="b.code">{{ b.name }}</option> }</select></div>
          }
          @if (scope === 'CONNECTION') {
            <div><label class="label">Connection</label>
              <select class="input" [(ngModel)]="target"><option value="">Choose…</option>
                @for (c of st.connections || []; track c.id) { <option [value]="'' + c.id">#{{ c.id }} {{ c.broker_label || c.broker_name }} · {{ c.user_name }} · {{ c.client_id }}</option> }</select></div>
          }
          <div style="grid-column:1/-1"><label class="label">Reason (shown to everyone it stops)</label>
            <input class="input" [(ngModel)]="reason" maxlength="300" placeholder="e.g. Broker outage, checking orders"></div>
        </div>
        <div class="mt-3"><button class="btn-danger" type="button" [disabled]="busy() || !reason.trim() || (scope !== 'ALL' && !target)" (click)="on()">■ Stop real orders</button></div>
      </div>
    } @else {
      <div class="card mb-4 text-sm">◆ You can see the switches. Only the Super Admin (or a login given Kill Switch edit) can change them.</div>
    }

    <div class="card mb-4" style="padding:0">
      <div class="card-header" style="padding:12px 14px 0">Switches on now</div>
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>Stops</th><th>Which</th><th>Reason</th><th>By</th><th>Since</th><th></th></tr></thead>
        <tbody>
          @for (k of st.live || []; track k.id) {
            <tr><td><span class="mk mk-down">{{ label(k.scope) }}</span></td><td>{{ k.target || 'everything' }}</td><td>{{ k.reason }}</td><td>{{ k.set_by_name }}</td>
              <td>{{ k.set_at | date:'d MMM y, HH:mm' }}</td>
              <td>@if (st.canEdit || k.scope === 'USER') { <button class="btn-outline" type="button" [disabled]="busy()" (click)="off(k.id)">Switch off</button> }</td></tr>
          }
          @if (!(st.live || []).length) { <tr><td colspan="6" style="color:var(--text-muted)">✓ No switch is on.</td></tr> }
        </tbody>
      </table></div>
    </div>

    <div class="card" style="padding:0">
      <div class="card-header" style="padding:12px 14px 0">History</div>
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>Stops</th><th>Which</th><th>Reason</th><th>On by</th><th>On at</th><th>Off by</th><th>Off at</th><th>Note</th></tr></thead>
        <tbody>
          @for (k of st.history || []; track k.id) {
            <tr><td>{{ label(k.scope) }}</td><td>{{ k.target || '-' }}</td><td>{{ k.reason }}</td><td>{{ k.set_by_name }}</td><td>{{ k.set_at | date:'d MMM y, HH:mm' }}</td>
              <td>{{ k.cleared_by_name || (k.cleared_at ? '' : '● still on') }}</td><td>{{ k.cleared_at | date:'d MMM y, HH:mm' }}</td><td>{{ k.clear_note }}</td></tr>
          }
          @if (!(st.history || []).length) { <tr><td colspan="8" style="color:var(--text-muted)">Nothing yet.</td></tr> }
        </tbody>
      </table></div>
    </div>
  } @else if (!error()) {
    <div class="card text-sm" style="color:var(--text-muted)">Loading…</div>
  }
</div>`
})
export class KillSwitchComponent implements OnInit {
  s = signal<any>(null);
  busy = signal(false);
  error = signal('');
  msg = signal('');
  scope = 'ALL';
  target = '';
  reason = '';

  constructor(private api: ApiService) {}

  ngOnInit() { this.load(); }

  load() {
    this.api.get<any>('/trading/kill-switch').subscribe({
      next: r => this.s.set(r.data),
      error: e => this.error.set(e?.error?.message || 'The switches could not be loaded.')
    });
  }

  globalOn() { return (this.s()?.live || []).find((k: any) => k.scope === 'ALL') || null; }

  label(scope: string) {
    return ({ ALL: 'All trading', BROKER: 'Broker', CONNECTION: 'Connection', USER: 'One person (own)' } as any)[scope] || scope;
  }

  on() {
    const what = this.scope === 'ALL' ? 'ALL real orders on the platform' : this.label(this.scope) + ' ' + this.target;
    if (!confirm('Stop ' + what + ' now?')) return;
    this.run(this.api.post<any>('/trading/kill-switch', { scope: this.scope, target: this.target, reason: this.reason }), () => { this.reason = ''; });
  }

  off(id: number) {
    const note = prompt('Switch off. A note for the record (optional):') ;
    if (note === null) return;
    this.run(this.api.post<any>('/trading/kill-switch/' + id + '/off', { note }));
  }

  private run(o: any, after?: () => void) {
    this.busy.set(true); this.error.set(''); this.msg.set('');
    o.subscribe({
      next: (r: any) => { this.busy.set(false); this.msg.set(r.message || 'Done.'); after?.(); this.load(); },
      error: (e: any) => { this.busy.set(false); this.error.set(e?.error?.message || 'Not done.'); }
    });
  }
}
