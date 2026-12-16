import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { AuthService } from '../../core/services/auth.service';

/**
 * Home: the first page for every login (revamp, UI prototype "role dashboard"). Each block shows
 * only to logins that hold the permission behind it, so one page serves every role:
 *   - administrators: platform or institute figures from /home/summary (scope decided on the server);
 *   - traders and learners: their paper account;
 *   - anyone with Market Intelligence: the market-condition cards, on the dates the server allows
 *     (institute logins get the delayed view; nothing here picks its own cut-off).
 * A figure the server could not read shows "Not available", never 0.
 */
@Component({
  selector: 'app-home',
  standalone: true,
  imports: [CommonModule, RouterLink],
  styles: [`
    .greet{font-size:1.45rem;font-weight:700;margin:0}
    .h2{font-size:1.1rem;font-weight:700;margin:22px 0 10px}
    .g4{display:grid;gap:14px;grid-template-columns:repeat(auto-fit,minmax(190px,1fr))}
    .kpi.click{cursor:pointer;text-align:left;width:100%;font:inherit;color:inherit;transition:border-color .15s}
    .kpi.click:hover{border-color:var(--primary)}
    .dl{font-size:.8rem;font-weight:700;margin-top:2px}
    .up{color:var(--mk-up-text)}.down{color:var(--mk-down-text)}.amb{color:var(--mk-warn-text)}.flat{color:var(--text-muted)}
    .spark{width:100%;height:42px;display:block;margin-top:6px}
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
    @if (intel()?.as_of) {
      <span class="mk mk-info">Market data as of {{ intel()!.as_of }}</span>
    }
  </div>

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

  <!-- Market conditions, from Market Intelligence (the server applies any data lag). -->
  @if (access.can('tracker.view')) {
    <h2 class="h2">Market conditions</h2>
    @if (overview(); as o) {
      <div class="g4">
        <a class="kpi click" routerLink="/market-breadth" [class.kpi-up]="o.tone === 'up'" [class.kpi-warn]="o.tone === 'warn'" [class.kpi-down]="o.tone === 'down'">
          <div class="kpi-label">Market condition</div>
          <div class="kpi-value">{{ o.condition_label }}</div>
          <div class="dl" [class.up]="o.tone === 'up'" [class.amb]="o.tone === 'warn'" [class.down]="o.tone === 'down'">
            {{ o.tone === 'up' ? '▲' : o.tone === 'down' ? '▼' : '◆' }} score {{ o.score | number:'1.1-1' }}
            @if (o.score_change != null) { ({{ o.score_change > 0 ? '+' : '' }}{{ o.score_change | number:'1.1-1' }}) }</div>
          <svg class="spark" viewBox="0 0 100 42" preserveAspectRatio="none" aria-hidden="true"><path [attr.d]="spark(series()?.market_health_score)" fill="none" stroke="var(--primary-text)" stroke-width="2"/></svg>
        </a>
        <div class="kpi" [class.kpi-up]="adr() >= 1" [class.kpi-down]="adr() < 1">
          <div class="kpi-label">Advance / decline</div>
          <div class="kpi-value">{{ o.breadth?.advance_decline_ratio | number:'1.2-2' }}</div>
          <div class="dl" [class.up]="adr() >= 1" [class.down]="adr() < 1">{{ adr() >= 1 ? '▲' : '▼' }} {{ o.breadth?.advancing }} up · {{ o.breadth?.declining }} down</div>
          <svg class="spark" viewBox="0 0 100 42" preserveAspectRatio="none" aria-hidden="true"><path [attr.d]="spark(series()?.advance_decline_ratio)" fill="none" stroke="var(--mk-up)" stroke-width="2"/></svg>
        </div>
        <div class="kpi kpi-flat">
          <div class="kpi-label">Above 50-day average</div>
          <div class="kpi-value">{{ last(series()?.pct_above_50dma) | number:'1.0-0' }}%</div>
          <div class="dl flat">■ share of {{ intel()?.coverage?.universe || 'the universe' }}</div>
          <svg class="spark" viewBox="0 0 100 42" preserveAspectRatio="none" aria-hidden="true"><path [attr.d]="spark(series()?.pct_above_50dma)" fill="none" stroke="var(--mk-warn)" stroke-width="2"/></svg>
        </div>
        <div class="kpi" [class.kpi-up]="(o.breadth?.new_highs ?? 0) >= (o.breadth?.new_lows ?? 0)" [class.kpi-down]="(o.breadth?.new_highs ?? 0) < (o.breadth?.new_lows ?? 0)">
          <div class="kpi-label">New highs / new lows</div>
          <div class="kpi-value">{{ o.breadth?.new_highs }} / {{ o.breadth?.new_lows }}</div>
          <div class="dl" [class.up]="(o.breadth?.new_highs ?? 0) >= (o.breadth?.new_lows ?? 0)" [class.down]="(o.breadth?.new_highs ?? 0) < (o.breadth?.new_lows ?? 0)">
            {{ (o.breadth?.new_highs ?? 0) >= (o.breadth?.new_lows ?? 0) ? '▲ more highs' : '▼ more lows' }}</div>
          <svg class="spark" viewBox="0 0 100 42" preserveAspectRatio="none" aria-hidden="true"><path [attr.d]="spark(series()?.new_highs)" fill="none" stroke="var(--mk-up)" stroke-width="2"/><path [attr.d]="spark(series()?.new_lows)" fill="none" stroke="var(--mk-down)" stroke-width="2" stroke-dasharray="3 2"/></svg>
        </div>
      </div>
    } @else if (intelFailed()) {
      <div class="card text-sm">◆ Market conditions could not be loaded. Open Market Intelligence for details.</div>
    } @else if (intel() && !intel()!.available) {
      <div class="card text-sm">◆ Market conditions are not available yet for this date.</div>
    } @else {
      <div class="card text-sm" style="color:var(--text-muted)">Loading market conditions…</div>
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
  intel = signal<any>(null);
  intelFailed = signal(false);
  demo = signal<any>(null);
  open = signal<any[] | null>(null);
  report = signal<any>(null);
  events = signal<any[] | null>(null);
  eventsFailed = signal(false);

  overview = computed(() => this.intel()?.available ? this.intel()!.overview : null);
  series = computed(() => this.intel()?.series || null);
  adr = computed(() => Number(this.overview()?.breadth?.advance_decline_ratio ?? 0));
  links = computed(() => (this.access.info()?.menu || []).flatMap(g => g.items).filter(i => i.route !== '/home'));
  firstName = computed(() => (this.auth.currentUser()?.name || '').split(' ')[0]);
  /** Empty when any open trade has no price: a total with one missing would be a wrong number. */
  openPnl = computed(() => {
    const rows = this.open();
    return rows && rows.every(r => r.currentPrice > 0) ? rows.reduce((s, r) => s + Number(r.unrealizedPnl || 0), 0) : null;
  });

  constructor(private api: ApiService, public access: AccessService, public auth: AuthService) {}

  ngOnInit() {
    const quiet = () => {};
    if (this.access.can('dashboard.view'))
      this.api.get<any>('/home/summary').subscribe({ next: r => this.summary.set(r.data), error: quiet });
    if (this.access.can('tracker.view'))
      this.api.get<any>('/tracker/intel').subscribe({ next: r => this.intel.set(r.data), error: () => this.intelFailed.set(true) });
    if (this.access.can('trading.view')) {
      this.api.get<any>('/trading/demo-account').subscribe({ next: r => this.demo.set(r.data), error: quiet });
      this.api.get<any>('/trading/positions/open').subscribe({ next: r => this.open.set(r.data || []), error: quiet });
    }
    if (this.access.can('reports.view'))
      this.api.get<any>('/enterprise/reports/dashboard').subscribe({ next: r => this.report.set(r.data), error: quiet });
    if (this.access.can('events.view'))
      this.api.get<any>('/events').subscribe({ next: r => this.events.set((r.data?.upcoming7Days || []).slice(0, 8)), error: () => this.eventsFailed.set(true) });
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

  last(a: number[] | null | undefined): number | null {
    const v = (a || []).filter(x => x != null);
    return v.length ? v[v.length - 1] : null;
  }

  /** A sparkline path over a 100 x 42 box; empty when there are fewer than two points. */
  spark(a: number[] | null | undefined): string {
    const v = (a || []).filter(x => x != null && isFinite(x));
    if (v.length < 2) return '';
    const lo = Math.min(...v), hi = Math.max(...v), span = hi - lo || 1;
    return v.map((x, i) => (i ? 'L' : 'M') + (i * 100 / (v.length - 1)).toFixed(1) + ' ' + (38 - (x - lo) / span * 34).toFixed(1)).join(' ');
  }
}
