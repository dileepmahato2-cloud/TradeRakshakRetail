import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { AuthService } from '../../core/services/auth.service';

/**
 * The first page for every login that is not an administrator. Each part shows only to logins
 * that hold the permission behind it, so one page serves every role.
 */
@Component({
  selector: 'app-home',
  standalone: true,
  imports: [CommonModule, RouterLink],
  styles: [`
    .fig{font-size:1.35rem;font-weight:700;font-variant-numeric:tabular-nums}
    .lbl{font-size:12px;color:var(--text-muted);margin-top:2px}
    .up{color:var(--success-text)}.down{color:var(--danger)}
    th,td{white-space:nowrap}
    .go{display:flex;align-items:center;gap:10px;font-size:14px;font-weight:500}
    .go:hover{background:var(--surface-hover)}
  `],
  template: `
<div class="p-4 sm:p-6">
  <h2 class="text-lg font-semibold mb-1">Welcome, {{ auth.currentUser()?.name }}</h2>
  <p class="text-sm text-slate-400 mb-5">{{ access.info()?.roleLabel }}</p>

  @if (access.can('trading.view')) {
    <div class="grid grid-cols-2 lg:grid-cols-4 gap-4 mb-6">
      <div class="card"><div class="fig">{{ money(demo()?.available_balance) }}</div><div class="lbl">Paper balance available</div></div>
      <div class="card"><div class="fig">{{ money(demo()?.opening_balance) }}</div><div class="lbl">Paper balance at start</div></div>
      <div class="card"><div class="fig">{{ open() ? open()!.length : '-' }}</div><div class="lbl">Open paper trades</div></div>
      <div class="card"><div class="fig" [class.up]="(openPnl() ?? 0) > 0" [class.down]="(openPnl() ?? 0) < 0">{{ money(openPnl()) }}</div><div class="lbl">P&amp;L on open trades, before charges</div></div>
    </div>
  }

  @if (access.can('reports.view') && report(); as r) {
    @if (r.scope === 'institute') {
      <div class="grid grid-cols-2 lg:grid-cols-4 gap-4 mb-6">
        <div class="card"><div class="fig">{{ r.totalUsers }}</div><div class="lbl">People in your institute</div></div>
        <div class="card"><div class="fig">{{ r.activeUsers }}</div><div class="lbl">Active logins</div></div>
        <div class="card"><div class="fig">{{ r.paperTrades }}</div><div class="lbl">Paper trades placed</div></div>
        <div class="card"><div class="fig">{{ r.openTrades }}</div><div class="lbl">Paper trades open</div></div>
      </div>
    }
  }

  @if (access.can('events.view')) {
    <div class="card mb-6">
      <div class="card-header">Events in the next 7 days</div>
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>Date</th><th>Time</th><th>Event</th><th>Country</th><th>Impact</th></tr></thead>
        <tbody>
          @for (e of events() || []; track e.id) {
            <tr><td>{{ e.eventDate }}</td><td>{{ e.eventTime || '-' }}</td><td>{{ e.eventTitle }}</td><td>{{ e.country }}</td><td>{{ e.impactLevel }}</td></tr>
          }
          @if (events() && !events()!.length) { <tr><td colspan="5" class="text-slate-400">No events listed.</td></tr> }
          @if (!events()) { <tr><td colspan="5" class="text-slate-400">{{ eventsFailed() ? 'Events could not be loaded.' : 'Loading...' }}</td></tr> }
        </tbody>
      </table></div>
    </div>
  }

  @if (links().length) {
    <div class="grid sm:grid-cols-2 lg:grid-cols-4 gap-3">
      @for (l of links(); track l.route) {
        <a class="card go" [routerLink]="l.route">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" class="w-5 h-5 flex-shrink-0" aria-hidden="true"><path [attr.d]="l.icon"/></svg>
          {{ l.label }}</a>
      }
    </div>
  } @else if (access.info()) {
    <div class="card text-sm">No screens are open to this login yet. Please ask your administrator.</div>
  } @else {
    <div class="card text-sm">Your menu could not be loaded. Check the connection and reload the page.</div>
  }
</div>`
})
export class HomeComponent implements OnInit {
  demo = signal<any>(null);
  open = signal<any[] | null>(null);
  report = signal<any>(null);
  events = signal<any[] | null>(null);
  eventsFailed = signal(false);

  links = computed(() => (this.access.info()?.menu || []).flatMap(g => g.items).filter(i => i.route !== '/home'));
  /** Empty when any open trade has no price: a total with one missing would be a wrong number. */
  openPnl = computed(() => {
    const rows = this.open();
    return rows && rows.every(r => r.currentPrice > 0) ? rows.reduce((s, r) => s + Number(r.unrealizedPnl || 0), 0) : null;
  });

  constructor(private api: ApiService, public access: AccessService, public auth: AuthService) {}

  ngOnInit() {
    const quiet = () => {};
    if (this.access.can('trading.view')) {
      this.api.get<any>('/trading/demo-account').subscribe({ next: r => this.demo.set(r.data), error: quiet });
      this.api.get<any>('/trading/positions/open').subscribe({ next: r => this.open.set(r.data || []), error: quiet });
    }
    if (this.access.can('reports.view'))
      this.api.get<any>('/enterprise/reports/dashboard').subscribe({ next: r => this.report.set(r.data), error: quiet });
    if (this.access.can('events.view'))
      this.api.get<any>('/events').subscribe({ next: r => this.events.set((r.data?.upcoming7Days || []).slice(0, 8)), error: () => this.eventsFailed.set(true) });
  }

  money(v: number | null | undefined): string {
    return v == null ? '-' : '₹' + Number(v).toLocaleString('en-IN', { maximumFractionDigits: 2 });
  }
}
