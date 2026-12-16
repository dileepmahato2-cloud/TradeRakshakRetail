import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';

/**
 * The personal kill switch (design v5 6.8), shown on the Trading screen: a trader stops their own
 * real orders in one click. Shown only to logins that may place real orders. It also says when a platform-wide switch is stopping them.
 */
@Component({
  selector: 'app-my-kill-switch',
  standalone: true,
  imports: [CommonModule],
  styles: [`
    .bar{display:flex;flex-wrap:wrap;align-items:center;gap:10px;padding:10px 12px;border-radius:10px;border:1px solid var(--border);background:var(--surface);margin-bottom:12px;font-size:.88rem}
    .bar.on{border-color:var(--danger);background:var(--danger-soft)}
    .grow{flex:1;min-width:200px}
  `],
  template: `
@if (access.can('real_trading.create') && s(); as st) {
  <div class="bar" [class.on]="st.mine || st.blocked">
    <span class="grow">
      @if (st.mine) { <b>■ Your real trading is switched off</b> since {{ st.mine.set_at | date:'d MMM, HH:mm' }}. Paper trading carries on. }
      @else if (st.blocked) { <b>■ Real orders are stopped.</b> {{ st.blocked }} }
      @else { <b>● Kill switch</b> — stop all your real orders at once. Paper trading is not affected. }
    </span>
    @if (st.mine) { <button class="btn-outline" type="button" [disabled]="busy()" (click)="off(st.mine.id)">Switch my trading back on</button> }
    @else { <button class="btn-danger" type="button" [disabled]="busy()" (click)="on()">■ Stop my real orders</button> }
    @if (error()) { <span style="color:var(--danger-text)">✕ {{ error() }}</span> }
  </div>
}`
})
export class MyKillSwitchComponent implements OnInit {
  s = signal<any>(null);
  busy = signal(false);
  error = signal('');

  constructor(private api: ApiService, public access: AccessService) {}

  ngOnInit() { this.load(); }   // the bar itself shows only to real traders (template)

  load() { this.api.get<any>('/trading/kill-switch').subscribe({ next: r => this.s.set(r.data), error: () => {} }); }

  on() {
    const reason = prompt('Stop all your real orders now? Give a short reason:', 'Stopped by me');
    if (!reason) return;
    this.run(this.api.post<any>('/trading/kill-switch', { scope: 'USER', reason }));
  }

  off(id: number) {
    if (!confirm('Allow your real orders again?')) return;
    this.run(this.api.post<any>('/trading/kill-switch/' + id + '/off', { note: 'Switched back on by the user' }));
  }

  private run(o: any) {
    this.busy.set(true); this.error.set('');
    o.subscribe({
      next: () => { this.busy.set(false); this.load(); },
      error: (e: any) => { this.busy.set(false); this.error.set(e?.error?.message || 'Not done.'); }
    });
  }
}
