import { Component, OnInit, computed, signal, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { AuthService } from '../../core/services/auth.service';
import { HealthCheckupComponent } from '../market-health/health-checkup.component';
import { MarketRefreshService } from '../../core/services/market-refresh.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

/**
 * Home: the first page for every login (revamp, UI prototype "role dashboard"). Each block shows
 * only to logins that hold the permission behind it, so one page serves every role:
 *   - administrators: platform or institute figures from /home/summary (scope decided on the server);
 *   - traders and learners: their paper account;
 *   - anyone with Market Intelligence: the Market Health Checkup section (Health Score, levels, Sector
 *     Strength, market breadth); institute logins get the delayed breadth view, decided on the server.
 * A figure the server could not read shows "Not available", never 0.
 */
@Component({
  selector: 'app-home',
  standalone: true,
  imports: [CommonModule, RouterLink, HealthCheckupComponent],
  styles: [`
    .greet{font-size:1.45rem;font-weight:700;margin:0}
    .h2{font-size:1.1rem;font-weight:700;margin:22px 0 10px}
    .g4{display:grid;gap:14px;grid-template-columns:repeat(auto-fit,minmax(190px,1fr))}
    .kpi.click{cursor:pointer;text-align:left;width:100%;font:inherit;color:inherit;transition:border-color .15s}
    .kpi.click:hover{border-color:var(--primary)}
    .dl{font-size:.8rem;font-weight:700;margin-top:2px}
    .up{color:var(--mk-up-text)}.down{color:var(--mk-down-text)}.amb{color:var(--mk-warn-text)}.flat{color:var(--text-muted)}
    .go{display:flex;align-items:center;gap:10px;font-size:14px;font-weight:600;padding:12px 14px}
    .go:hover{border-color:var(--primary)}
    th,td{white-space:nowrap}
  `],
  template: `
<div class="p-4 sm:p-6 max-w-[1320px] mx-auto">
  <div class="flex flex-wrap items-end justify-between gap-3 mb-4">
    <div>
      <h1 class="greet">{{ greeting() }}, {{ firstName() }}</h1>
      <p class="text-sm m-0" style="color:var(--text-muted)">{{ access.info()?.roleLabel }}</p>
    </div>
  </div>

  <!-- Market Health Checkup (Prompt 4): moved here from the old Market Health page. Deferred so it is its own
       script file: Market Intelligence is an administrator screen (access/admin-screens.txt), and a file that
       holds it is withheld from other logins. Imported directly, Home itself would stop loading for them. -->
  @if (access.can('tracker.view')) {
    <div class="mb-6">
      @defer (on immediate) { <app-health-checkup></app-health-checkup> }
      @placeholder { <p class="text-sm" style="color:var(--text-muted)">Loading Market Health Checkup…</p> }
      @error { <p class="text-sm" style="color:var(--text-muted)">Market Health Checkup could not be loaded.</p> }
    </div>
  }

  <!-- Administrators: platform or their institute, as the server decided. -->
  @if (summary(); as s) {
    @if (s.scope === 'platform' || s.scope === 'institute') {
      <div class="g4">
        <button type="button" class="kpi click kpi-up" [routerLink]="access.can('users.view') ? '/users' : null">
          <div class="kpi-label">Active users</div>
          <div class="kpi-value">{{ n(s.activeUsers) }}</div>
          <div class="dl up">● {{ s.signedIn7d == null ? 'sign-ins not available' : n(s.signedIn7d) + ' signed in this week' }}</div>
        </button>
        @if (s.scope === 'platform') {
          <button type="button" class="kpi click kpi-flat" [routerLink]="access.can('institutes.view') ? '/institutes' : null">
            <div class="kpi-label">Institutes</div>
            <div class="kpi-value">{{ n(s.institutes) }}</div>
            <div class="dl" [class.amb]="(s.institutesExpiring30d ?? 0) > 0" [class.flat]="!s.institutesExpiring30d">
              ◆ {{ s.institutesExpiring30d == null ? 'expiry not available' : n(s.institutesExpiring30d) + ' plan(s) end within 30 days' }}</div>
          </button>
        } @else {
          <div class="kpi kpi-flat">
            <div class="kpi-label">People in your institute</div>
            <div class="kpi-value">{{ n(s.users) }}</div>
            <div class="dl flat">■ all logins</div>
          </div>
        }
        <div class="kpi" [class.kpi-warn]="(s.plansExpiring30d ?? 0) > 0" [class.kpi-flat]="!s.plansExpiring30d">
          <div class="kpi-label">Plans expiring</div>
          <div class="kpi-value">{{ n(s.plansExpiring30d) }}</div>
          <div class="dl" [class.amb]="(s.plansExpiring30d ?? 0) > 0" [class.flat]="!s.plansExpiring30d">◆ within 30 days</div>
        </div>
        <button type="button" class="kpi click" [class.kpi-down]="(s.failedSignIns24h ?? 0) > 0" [class.kpi-up]="s.failedSignIns24h === 0"
                [routerLink]="access.can('login_activity.view') ? '/login-activity' : null">
          <div class="kpi-label">Security</div>
          <div class="kpi-value">{{ n(s.failedSignIns24h) }}</div>
          <div class="dl" [class.down]="(s.failedSignIns24h ?? 0) > 0" [class.up]="s.failedSignIns24h === 0">
            {{ (s.failedSignIns24h ?? 0) > 0 ? '✕' : '✓' }} failed sign-ins in 24 h@if (s.lockedAccounts) { · {{ s.lockedAccounts }} locked }</div>
        </button>
      </div>
    }
  }

  <!-- Traders and learners: their paper account. -->
  @if (access.can('trading.view')) {
    <h2 class="h2">Your paper account</h2>
    <div class="g4">
      <div class="kpi kpi-flat"><div class="kpi-label">Balance available</div><div class="kpi-value">{{ money(demo()?.available_balance) }}</div><div class="dl flat">■ paper money</div></div>
      <div class="kpi kpi-flat"><div class="kpi-label">Balance at start</div><div class="kpi-value">{{ money(demo()?.opening_balance) }}</div><div class="dl flat">■ opening amount</div></div>
      <a class="kpi click kpi-flat" routerLink="/trading"><div class="kpi-label">Open paper trades</div><div class="kpi-value">{{ open() ? open()!.length : '-' }}</div><div class="dl flat">● see Trading</div></a>
      <div class="kpi" [class.kpi-up]="(openPnl() ?? 0) > 0" [class.kpi-down]="(openPnl() ?? 0) < 0" [class.kpi-flat]="!openPnl()">
        <div class="kpi-label">P&amp;L on open trades</div>
        <div class="kpi-value">{{ money(openPnl()) }}</div>
        <div class="dl" [class.up]="(openPnl() ?? 0) > 0" [class.down]="(openPnl() ?? 0) < 0" [class.flat]="!openPnl()">
          {{ (openPnl() ?? 0) > 0 ? '▲ gain' : (openPnl() ?? 0) < 0 ? '▼ loss' : '■ before charges' }}</div>
      </div>
    </div>
  }

  @if (access.can('reports.view') && report(); as r) {
    @if (r.scope === 'institute' && !summary()) {
      <div class="g4 mt-4">
        <div class="kpi kpi-flat"><div class="kpi-label">People in your institute</div><div class="kpi-value">{{ r.totalUsers }}</div></div>
        <div class="kpi kpi-flat"><div class="kpi-label">Active logins</div><div class="kpi-value">{{ r.activeUsers }}</div></div>
        <div class="kpi kpi-flat"><div class="kpi-label">Paper trades placed</div><div class="kpi-value">{{ r.paperTrades }}</div></div>
        <div class="kpi kpi-flat"><div class="kpi-label">Paper trades open</div><div class="kpi-value">{{ r.openTrades }}</div></div>
      </div>
    }
  }

  @if (access.can('events.view')) {
    <h2 class="h2">Events in the next 7 days</h2>
    <div class="card" style="padding:0">
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>Date</th><th>Time</th><th>Event</th><th>Country</th><th>Impact</th></tr></thead>
        <tbody>
          @for (e of events() || []; track e.id) {
            <tr><td>{{ e.eventDate }}</td><td>{{ e.eventTime || '-' }}</td><td>{{ e.eventTitle }}</td><td>{{ e.country }}</td><td>{{ e.impactLevel }}</td></tr>
          }
          @if (events() && !events()!.length) { <tr><td colspan="5" style="color:var(--text-muted)">No events listed.</td></tr> }
          @if (!events()) { <tr><td colspan="5" style="color:var(--text-muted)">{{ eventsFailed() ? 'Events could not be loaded.' : 'Loading...' }}</td></tr> }
        </tbody>
      </table></div>
    </div>
  }

  <h2 class="h2">Go to</h2>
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
  summary = signal<any>(null);
  demo = signal<any>(null);
  open = signal<any[] | null>(null);
  report = signal<any>(null);
  events = signal<any[] | null>(null);
  eventsFailed = signal(false);

  links = computed(() => (this.access.info()?.menu || []).flatMap(g => g.items).filter(i => i.route !== '/home'));
  firstName = computed(() => (this.auth.currentUser()?.name || '').split(' ')[0]);
  /** Empty when any open trade has no price: a total with one missing would be a wrong number. */
  openPnl = computed(() => {
    const rows = this.open();
    return rows && rows.every(r => r.currentPrice > 0) ? rows.reduce((s, r) => s + Number(r.unrealizedPnl || 0), 0) : null;
  });


  /** During the session: refreshed with the market clock (09:15, every minute, once at 15:30), so live prices show without a reload. */
  private readonly liveTick = inject(MarketRefreshService).ticks.pipe(takeUntilDestroyed()).subscribe(() => this.refreshPrices());
  constructor(private api: ApiService, public access: AccessService, public auth: AuthService) {}

  ngOnInit() {
    const quiet = () => {};
    if (this.access.can('dashboard.view'))
      this.api.get<any>('/home/summary').subscribe({ next: r => this.summary.set(r.data), error: quiet });
    if (this.access.can('trading.view')) {
      this.api.get<any>('/trading/demo-account').subscribe({ next: r => this.demo.set(r.data), error: quiet });
      this.api.get<any>('/trading/positions/open').subscribe({ next: r => this.open.set(r.data || []), error: quiet });
    }
    if (this.access.can('reports.view'))
      this.api.get<any>('/enterprise/reports/dashboard').subscribe({ next: r => this.report.set(r.data), error: quiet });
    if (this.access.can('events.view'))
      this.api.get<any>('/events').subscribe({ next: r => this.events.set((r.data?.upcoming7Days || []).slice(0, 8)), error: () => this.eventsFailed.set(true) });
  }

  /** The figures on this page that move with the market: the open positions, the account and the summary. */
  private refreshPrices(): void {
    const quiet = () => {};
    if (this.access.can('dashboard.view'))
      this.api.get<any>('/home/summary').subscribe({ next: r => this.summary.set(r.data), error: quiet });
    if (this.access.can('trading.view')) {
      this.api.get<any>('/trading/demo-account').subscribe({ next: r => this.demo.set(r.data), error: quiet });
      this.api.get<any>('/trading/positions/open').subscribe({ next: r => this.open.set(r.data || []), error: quiet });
    }
  }

  greeting(): string {
    const h = new Date().getHours();
    return h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening';
  }

  n(v: number | null | undefined): string {
    return v == null ? 'Not available' : Number(v).toLocaleString('en-IN');
  }

  money(v: number | null | undefined): string {
    return v == null ? '-' : '₹' + Number(v).toLocaleString('en-IN', { maximumFractionDigits: 2 });
  }
}
