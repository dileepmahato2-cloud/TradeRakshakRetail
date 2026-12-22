import { BrandService } from './core/services/brand.service';
import { NotificationBellComponent } from './features/notification-center/notification-bell.component';
import { AttentionAlertsComponent } from './features/attention/attention-alerts.component';
import { AttentionService } from './core/services/attention.service';
import { Component, OnDestroy, HostListener, signal, effect, inject, computed, ViewChild, ElementRef } from '@angular/core';
import { ApiService } from './core/services/api.service';
import { CommonModule } from '@angular/common';
import { RouterLink, RouterLinkActive, RouterOutlet, Router, NavigationEnd } from '@angular/router';
import { Subscription, filter } from 'rxjs';
import { AuthService } from './core/services/auth.service';
import { AccessService, NavGroup, NavItem } from './core/services/access.service';
import { LivePriceService } from './core/services/live-price.service';
import { DataLagService } from './core/services/data-lag.service';
import { SyncBannerComponent } from './shared/sync-banner.component';
import { PopBoxComponent } from './shared/pop-box.component';
import { ThemeService, ThemeChoice } from './core/services/theme.service';
import { MarketRefreshService } from './core/services/market-refresh.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, RouterOutlet, RouterLink, RouterLinkActive, SyncBannerComponent, PopBoxComponent, NotificationBellComponent, AttentionAlertsComponent],
  template: `
<app-sync-banner />
@if (!isAuthPage()) {
  <div class="flex h-screen h-[100dvh] overflow-hidden">

    <!-- Backdrop: only exists while the drawer is open, and only below lg. -->
    @if (navOpen) {
      <div class="fixed inset-0 z-30 bg-black/60 backdrop-blur-[1px] lg:hidden"
           (click)="closeNav()" aria-hidden="true"></div>
    }

    <!--
      One element, two layouts. Below lg it is a fixed off-canvas drawer translated out of
      view; from lg up the translate and fixed positioning are overridden and it is the
      ordinary static column it has always been.
    -->
    <aside class="fixed inset-y-0 left-0 z-40 w-72 max-w-[85vw] transform transition-transform
                  duration-200 ease-out flex flex-col overscroll-contain
                  app-sidebar
                  lg:static lg:z-auto lg:w-[var(--sidebar-w)] lg:max-w-none lg:translate-x-0 lg:flex-shrink-0"
           [attr.data-rail]="rail() ? '' : null"
           [class.translate-x-0]="navOpen"
           [class.-translate-x-full]="!navOpen"
           [attr.aria-hidden]="navOpen ? null : 'true'"
           aria-label="Main navigation">
      <div class="h-[var(--topbar-h)] px-4 flex items-center justify-between gap-2 border-b border-[color:var(--border)] flex-shrink-0">
        <a routerLink="/home" class="flex items-center gap-2.5 min-w-0" (click)="closeNav()">
          @if (instBrand(); as b) {
            @if (brands.logoUrl(b.logoLight)) { <img [src]="brands.logoUrl(b.logoLight)" alt="" class="w-8 h-8 rounded-lg object-contain flex-shrink-0"> }
            @else { <span class="brand-mark" aria-hidden="true">{{ (b.shortName || b.displayName).slice(0, 1) }}</span> }
            <span class="min-w-0 leading-tight">
              <span class="block text-[15px] font-bold tracking-[-0.02em] text-[color:var(--text)] truncate">{{ b.displayName }}</span>
              <span class="block text-[10.5px] font-medium tracking-wide text-slate-500 truncate">{{ b.tagline || (b.poweredBy ? 'Powered by TradeRakshak' : '') }}</span>
            </span>
          } @else {
          <span class="brand-mark" aria-hidden="true">
            <svg viewBox="0 0 24 24" class="w-[18px] h-[18px]">
              <path d="M12 2.5l7.5 2.8v5.6c0 4.7-3.2 8.8-7.5 10.3-4.3-1.5-7.5-5.6-7.5-10.3V5.3z" fill="rgba(255,255,255,.14)" stroke="#ffffff" stroke-width="1.6" stroke-linejoin="round"/>
              <path d="M8 13.6l2.7-2.7 1.9 1.9 3.5-4" fill="none" stroke="#ffffff" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>
            </svg>
          </span>
          <span class="min-w-0 leading-tight">
            <span class="block text-[15px] font-bold tracking-[-0.02em] text-[color:var(--text)]">TradeRakshak<span class="text-gold">™</span></span>
            <span class="block text-[10.5px] font-medium tracking-wide text-slate-500">v11.5</span>
          </span>
          }
        </a>
        <!-- Closing from inside the drawer: the backdrop is easy to miss on a small screen. -->
        <button type="button" (click)="closeNav()" aria-label="Close menu"
                class="lg:hidden -mr-1 w-10 h-10 inline-flex items-center justify-center rounded-lg text-slate-400
                       hover:text-white hover:bg-slate-800 transition-colors">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" class="w-5 h-5" aria-hidden="true">
            <path d="M6 6l12 12M18 6L6 18" stroke-linecap="round"/>
          </svg>
        </button>
      </div>

      <!-- Tapping any link closes the drawer; the click bubbles up to here. -->
      <!-- Quick search. It filters the list the server already sent, so a login can never find
           a screen it may not open, and no extra request is made. Ctrl/Cmd+K puts the cursor here. -->
      <div class="px-3 pt-1 pb-2">
        <input #navFind type="search" [value]="navQuery" (input)="onNavFind($event)"
               class="nav-find" placeholder="Search menu    Ctrl K" aria-label="Search the menu"
               autocomplete="off" spellcheck="false">
      </div>
      <nav class="flex-1 overflow-y-auto px-3 pb-3 pt-1" (click)="onNavClick($event)">
        @if (!navQuery && recent().length > 1) {
          <div class="nav-group">Recently visited</div>
          <div class="space-y-0.5">
            @for (r of recent(); track r.route) {
              <a [routerLink]="r.route" routerLinkActive="active" class="nav-link">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
                     stroke-linecap="round" stroke-linejoin="round" class="nav-ico" aria-hidden="true">
                  <circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>
                </svg>
                <span class="truncate">{{ r.label }}</span>
              </a>
            }
          </div>
        }
        @for (group of visibleGroups(); track group.label) {
            <div class="nav-group">{{ group.label }}</div>
            <div class="space-y-0.5">
              @for (item of group.items; track item.route) {
                @if (item.children; as children) {
                  <button type="button" class="nav-link w-full" [class.nav-parent-on]="inSection(item)"
                          (click)="toggleMenu(item.route)" [attr.aria-expanded]="openMenus.has(item.route)"
                          [attr.aria-controls]="'nav-sub' + item.route">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
                         stroke-linecap="round" stroke-linejoin="round" class="nav-ico" aria-hidden="true">
                      <path [attr.d]="item.icon"/>
                    </svg>
                    <span class="truncate flex-1 text-left">{{ item.label }}</span>
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"
                         stroke-linejoin="round" class="w-3.5 h-3.5 flex-shrink-0 transition-transform"
                         [style.transform]="openMenus.has(item.route) ? 'rotate(90deg)' : 'none'" aria-hidden="true"><path d="M9 6l6 6-6 6"/></svg>
                  </button>
                  @if (openMenus.has(item.route)) {
                    <div class="nav-sub space-y-0.5" [id]="'nav-sub' + item.route">
                      @for (child of children; track child.route) {
                        <a [routerLink]="child.route" routerLinkActive="active" [routerLinkActiveOptions]="{ exact: child.route === item.route }" class="nav-link nav-child">
                          <span class="truncate">{{ child.label }}</span>
                        </a>
                      }
                    </div>
                  }
                } @else {
                  <a [routerLink]="item.route" routerLinkActive="active" class="nav-link">
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
                         stroke-linecap="round" stroke-linejoin="round" class="nav-ico" aria-hidden="true">
                      <path [attr.d]="item.icon"/>
                    </svg>
                    <span class="truncate">{{ item.label }}</span>
                    @if (item.route === '/admin/registrations' && regPending()) {
                      <span class="ml-auto text-[11px] font-semibold rounded-full px-1.5 bg-amber-500/20 text-amber-300" [attr.aria-label]="regPending() + ' waiting for a decision'">◆ {{ regPending() }}</span>
                    }
                  </a>
                }
              }
            </div>
        }
      </nav>

      <div class="p-3 border-t border-[color:var(--border)] flex-shrink-0">
        @if (auth.currentUser(); as u) {
          <div class="flex items-center gap-2.5 px-2 pb-2.5">
            <span class="avatar flex-shrink-0">{{ initials() }}</span>
            <span class="min-w-0 leading-tight">
              <span class="block text-[13px] font-medium text-[color:var(--text)] truncate">{{ u.name }}</span>
              <span class="block text-[11px] text-slate-500 truncate">{{ access.info()?.roleLabel || u.role }}@if (u.plan) { · {{ u.plan }} }</span>
            </span>
          </div>
        }
        <button type="button" (click)="toggleRail()" class="nav-link w-full hidden lg:flex"
                [attr.aria-pressed]="rail()" title="Collapse the menu to icons">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
               stroke-linecap="round" stroke-linejoin="round" class="nav-ico" aria-hidden="true">
            <path d="M4 5h16M4 12h10M4 19h16"/><path [attr.d]="rail() ? 'M17 9l3 3-3 3' : 'M20 9l-3 3 3 3'"/>
          </svg>
          <span class="truncate">{{ rail() ? 'Expand menu' : 'Collapse menu' }}</span>
        </button>
        <button type="button" (click)="logout()" class="nav-link w-full text-red-400 hover:text-red-300">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"
               stroke-linejoin="round" class="nav-ico" aria-hidden="true">
            <path d="M15 17l5-5-5-5M20 12H9M12 21H5a1 1 0 01-1-1V4a1 1 0 011-1h7"/>
          </svg>
          Logout
        </button>
      </div>
    </aside>

    <!--
      min-w-0 is load-bearing: without it this flex child refuses to shrink below the
      intrinsic width of its widest table, which pushes the whole page sideways instead of
      letting each table scroll inside its own container.
    -->
    <div class="flex-1 flex flex-col min-w-0">
      <header class="app-topbar h-[var(--topbar-h)] flex items-center gap-2 px-2 sm:px-5 flex-shrink-0">
        <!-- The only way to reach the nav below lg, where the drawer starts closed. -->
        <button type="button" (click)="toggleNav()" aria-label="Open menu"
                [attr.aria-expanded]="navOpen"
                class="lg:hidden w-10 h-10 inline-flex items-center justify-center rounded-lg text-slate-300
                       hover:text-white hover:bg-slate-800 transition-colors">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" class="w-6 h-6" aria-hidden="true">
            <path d="M4 7h16M4 12h16M4 17h16" stroke-linecap="round"/>
          </svg>
        </button>
        <span class="lg:hidden text-gold font-bold text-[15px]" [ngClass]="pageTitle ? 'hidden sm:inline' : ''">{{ instBrand()?.shortName || instBrand()?.displayName || 'TradeRakshak' }}</span>
        @if (pageTitle) {
          <span class="hidden sm:inline lg:hidden text-slate-500" aria-hidden="true">/</span>
          <h1 class="text-[15px] lg:text-[16px] font-semibold tracking-[-0.01em] text-[color:var(--text)] truncate min-w-0">{{ pageTitle }}</h1>
        }
        <div class="ml-auto flex items-center gap-2 sm:gap-3 pl-2">
          <!-- Theme: Dark / Light / High contrast / System, remembered in this browser (also in Settings > Profile). -->
          <div class="relative" (click)="$event.stopPropagation()">
            <button type="button" class="theme-btn" (click)="themeMenuOpen = !themeMenuOpen"
                    [attr.aria-expanded]="themeMenuOpen" aria-haspopup="menu"
                    [title]="'Theme: ' + themeLabel(theme.choice())">
              @if (theme.applied() === 'light') {
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" class="w-[18px] h-[18px]" aria-hidden="true">
                  <circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/>
                </svg>
              } @else {
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" class="w-[18px] h-[18px]" aria-hidden="true">
                  <path d="M20 14.5A8 8 0 0 1 9.5 4a8 8 0 1 0 10.5 10.5z"/>
                </svg>
              }
              <span class="hidden xl:inline">{{ themeLabel(theme.choice()) }}</span>
            </button>
            @if (themeMenuOpen) {
              <div class="theme-menu" role="menu" aria-label="Theme">
                @for (opt of themeOptions; track opt.value) {
                  <button type="button" role="menuitemradio" class="theme-opt"
                          [class.active]="theme.choice() === opt.value"
                          [attr.aria-checked]="theme.choice() === opt.value"
                          (click)="chooseTheme(opt.value)">
                    <span class="theme-swatch" [ngClass]="'sw-' + opt.value" aria-hidden="true"></span>
                    <span class="flex-1 text-left">{{ opt.label }}<span class="theme-sub">{{ opt.hint }}</span></span>
                    @if (theme.choice() === opt.value) { <span aria-hidden="true">&#10003;</span> }
                  </button>
                }
              </div>
            }
          </div>
          <span class="session-chip hidden sm:inline-flex" [class.is-open]="sessionOpen()"
                title="Based on NSE hours, Monday to Friday 09:15 to 15:30 IST. Exchange holidays are not considered.">
            {{ sessionOpen() ? '● Session hours' : '○ Outside session' }}
          </span>
          <!-- Data scope from the server (SEBI 30-day rule): fixed, never hidden by a brand. -->
          @if (dataLag.info(); as d) {
            <span class="mk data-chip" [ngClass]="dataLag.chipClass(d)" [title]="dataLag.tooltip(d)" [attr.aria-label]="dataLag.label(d) + '. ' + dataLag.tooltip(d)">
              {{ dataLag.label(d) }}
            </span>
          }
          <!-- Live price feed state, straight from LivePriceService - not a decoration. Institute logins get no feed. -->
          @if (!dataLag.isInstitute()) {
          <span class="status-pill" [class.yield]="attention.items().length > 0" [ngClass]="'is-' + livePrices.connectionState()"
                [title]="'Live price feed: ' + feedLabel()">
            <span class="status-dot"></span>
            <span class="hidden sm:inline">{{ feedLabel() }}</span>
          </span>
          }
          <span class="hidden md:inline-flex items-center whitespace-nowrap text-[12px] font-medium text-slate-400 tabular" [title]="'India Standard Time'">{{ istNow() }}</span>
        </div>
        @if (auth.currentUser() && helpLinks().length) {
          <!-- Help and feedback: every role that may raise an issue or give feedback. -->
          <div class="relative flex-shrink-0" (click)="$event.stopPropagation()">
            <button type="button" class="theme-btn" (click)="helpOpen = !helpOpen; themeMenuOpen = false" [attr.aria-expanded]="helpOpen" aria-haspopup="menu" title="Help and feedback">
              <span aria-hidden="true">?</span><span class="hidden xl:inline">Help and feedback</span><span class="sr-only xl:hidden">Help and feedback</span>
            </button>
            @if (helpOpen) {
              <div class="theme-menu" role="menu" aria-label="Help and feedback">
                @for (l of helpLinks(); track l.route) {
                  <a role="menuitem" class="theme-opt" [routerLink]="l.route" (click)="helpOpen = false"><span class="flex-1 text-left">{{ l.label }}<span class="theme-sub">{{ l.hint }}</span></span></a>
                }
              </div>
            }
          </div>
        }
        @if (auth.currentUser() && attention.items().length; as n) {
          <!-- Open Attention findings: the pop-up can be closed, this stays until they are acknowledged. -->
          <button type="button" class="theme-btn flex-shrink-0" (click)="attention.show()" [title]="n + (n === 1 ? ' stock needs' : ' stocks need') + ' a look'"
                  [attr.aria-label]="'Attention: ' + n + (n === 1 ? ' stock needs' : ' stocks need') + ' a look'">
            <span aria-hidden="true" style="color:var(--mk-warn-text)">▲</span><span class="hidden xl:inline">Attention</span><b class="tabular">{{ n }}</b>
          </button>
        }
        @if (auth.currentUser()) { <app-notification-bell class="ml-1 flex-shrink-0" /> }
        @if (auth.currentUser(); as u) {
          <div class="hidden md:flex items-center gap-2.5 pl-3 ml-1 border-l border-[color:var(--border)]">
            <span class="text-right leading-tight whitespace-nowrap">
              <span class="block text-[12.5px] font-medium text-[color:var(--text-2)]">{{ u.name }}</span>
              <span class="block text-[11px] text-slate-500">{{ access.info()?.roleLabel || u.role }}</span>
            </span>
            <span class="avatar">{{ initials() }}</span>
          </div>
        }
      </header>

      <main class="flex-1 overflow-y-auto has-bottomnav">
        <router-outlet />
        <footer class="px-4 py-5 text-center text-[11px] leading-5 text-slate-500 border-t border-[color:var(--border)] bg-[color:rgb(var(--bg-deep-rgb)/.6)]">
          {{ sebiDisclaimer }}
          @if (instBrand(); as b) {
            <span class="block mt-1">{{ b.displayName }} uses TradeRakshak, a technology platform operated by the TradeRakshak team.{{ b.poweredBy ? ' Powered by TradeRakshak.' : '' }}</span>
          }
        </footer>
      </main>
    </div>

    <!-- Long jobs: floating, snaps to a corner; a bottom sheet on phones. Hidden while no job runs. -->
    @defer (on idle) { <app-pop-box /> }

    <!-- What the platform's rules noticed about this reader's stocks: once a day, after signing in.
         Results only - the rules behind them never reach the browser. -->
    @defer (on idle) { <app-attention-alerts /> }

    <!-- Phones and tablets: the four most used pages plus the full menu. -->
    <nav class="bottomnav" aria-label="Quick navigation">
      @for (item of bottomItems(); track item.route) {
        <a [routerLink]="item.route" routerLinkActive="active" [attr.aria-label]="item.label">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path [attr.d]="item.icon"/></svg>
          <span>{{ shortLabel(item) }}</span>
        </a>
      }
      <button type="button" (click)="toggleNav()" aria-label="More: open the full menu" [attr.aria-expanded]="navOpen">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true"><path d="M4 7h16M4 12h16M4 17h16"/></svg>
        <span>More</span>
      </button>
    </nav>
  </div>
} @else {
  <div class="min-h-screen flex flex-col">
    <div class="flex-1"><router-outlet /></div>
    <footer class="px-4 py-5 text-center text-[11px] leading-5 text-slate-400 border-t border-[color:var(--border)] bg-[color:rgb(var(--bg-deep-rgb)/.6)]">
      {{ sebiDisclaimer }}
    </footer>
  </div>
}
  `
})
export class AppComponent implements OnDestroy {
  readonly attention = inject(AttentionService);
  /** The sidebar: the server sends the entries this login may open, in display order. */
  navGroups(): NavGroup[] { return this.access.info()?.menu || []; }

  /** What the user typed in the menu search box. Read straight off the input rather than through
   *  ngModel: FormsModule in the root component puts @angular/forms in the first bundle every
   *  visitor downloads, which cost 44 kB for one text box. */
  navQuery = '';

  onNavFind(e: Event): void {
    this.navQuery = (e.target as HTMLInputElement).value;
    this.navOpenAllForSearch();
  }

  /**
   * The menu as drawn: the server's list, narrowed to what matches the search box. The search
   * never reaches past this list, so it can only ever find screens this login may already open.
   * A group whose items all fall away is dropped, which is also what hides a group a role has
   * no permitted child in.
   */
  visibleGroups(): NavGroup[] {
    const q = this.navQuery.trim().toLowerCase();
    if (!q) return this.navGroups();
    const hit = (i: NavItem): boolean =>
      (i.label || '').toLowerCase().includes(q) || (i.route || '').toLowerCase().includes(q);
    const out: NavGroup[] = [];
    for (const g of this.navGroups()) {
      const items: NavItem[] = [];
      for (const i of g.items) {
        const kids = (i.children || []).filter(hit);
        if (hit(i)) items.push(i);
        else if (kids.length) items.push({ ...i, children: kids });
      }
      if (items.length || g.label.toLowerCase().includes(q)) out.push({ ...g, items: items.length ? items : g.items });
    }
    return out;
  }

  /** While searching, every parent is open - a match hidden inside a closed parent is no match. */
  navOpenAllForSearch(): void {
    if (!this.navQuery.trim()) return;
    for (const g of this.visibleGroups()) for (const i of g.items) if (i.children) this.openMenus.add(i.route);
  }

  @ViewChild('navFind') private navFind?: ElementRef<HTMLInputElement>;

  /** Ctrl+K / Cmd+K jumps to the menu search, the shortcut the brief asks for. */
  @HostListener('document:keydown', ['$event'])
  onKey(e: KeyboardEvent): void {
    if ((e.ctrlKey || e.metaKey) && (e.key === 'k' || e.key === 'K')) {
      // Un-collapse first: the search box is hidden on the rail, so focusing it there would do nothing.
      e.preventDefault(); this.navOpen = true; this.rail.set(false);
      setTimeout(() => this.navFind?.nativeElement.focus(), 0);
    } else if (e.key === 'Escape' && this.navQuery) { this.navQuery = ''; }
  }

  /**
   * The last five screens this login opened, newest first, kept per user in this browser.
   * Only entries still in the server menu are shown, so a screen whose permission was taken
   * away does not linger here as a dead link.
   */
  private recentRoutes = signal<string[]>([]);
  recent = computed(() => {
    const known = new Map<string, string>();
    for (const g of this.navGroups()) for (const i of g.items.flatMap(x => [x, ...(x.children || [])])) known.set(i.route, i.label);
    return this.recentRoutes().filter(r => known.has(r)).slice(0, 5).map(r => ({ route: r, label: known.get(r)! }));
  });
  private recentKey(): string { return 'tr.recent.' + (this.auth.currentUser()?.trUserId ?? 'anon'); }
  private rememberVisit(route: string): void {
    if (!route) return;
    const next = [route, ...this.recentRoutes().filter(r => r !== route)].slice(0, 5);
    this.recentRoutes.set(next);
    try { localStorage.setItem(this.recentKey(), JSON.stringify(next)); } catch { /* private mode */ }
  }

  /** Icons-only sidebar on wide screens, remembered in this browser. */
  rail = signal(false);
  toggleRail(): void {
    const v = !this.rail(); this.rail.set(v);
    try { localStorage.setItem('tr.rail', v ? '1' : '0'); } catch { /* private mode */ }
  }

  /** Distributor applications waiting for a decision, next to Registrations in the menu. */
  regPending = signal(0);
  private api = inject(ApiService);
  private marketClock = inject(MarketRefreshService);

  @HostListener('window:tr-registrations-changed')
  loadRegPending(): void {
    const has = this.navGroups().some(g => g.items.some(i => i.route === '/admin/registrations'));
    if (!has) { this.regPending.set(0); return; }
    this.api.get<any>('/registration-desk/pending-count').subscribe({ next: r => this.regPending.set(Number(r.data) || 0), error: () => {} });
  }

  /** Label of the nav entry the current URL falls under, shown in the top bar; '' off the nav. */
  pageTitle = '';

  sebiDisclaimer = '⚠ DISCLAIMER: TradeRakshak™ is a Technology Tools Platform. It is NOT a SEBI-registered Investment Advisor or Research Analyst. All content is for educational purposes only. Past performance does not guarantee future results. Consult a SEBI-empanelled advisor before trading.';

  /**
   * Whether the nav drawer is showing. Only consulted below lg, where the sidebar is an
   * overlay; from lg up the stylesheet pins it open regardless of this value, so the
   * desktop layout cannot be broken by leaving it false.
   */
  navOpen = false;

  private routerSub: Subscription;

  readonly themeOptions: { value: ThemeChoice; label: string; hint: string }[] = [
    { value: 'dark',     label: 'Dark',          hint: 'Trading terminal, the default' },
    { value: 'light',    label: 'Light',         hint: 'Soft white, for daytime' },
    { value: 'contrast', label: 'High contrast', hint: 'Black, white and bright lines' },
    { value: 'system',   label: 'System',        hint: 'Light or dark, as this device' },
  ];
  themeMenuOpen = false;

  themeLabel(c: ThemeChoice): string { return this.themeOptions.find(o => o.value === c)?.label || 'Dark'; }

  chooseTheme(c: ThemeChoice): void { this.theme.set(c); this.themeMenuOpen = false; }

  @HostListener('document:click')
  closeThemeMenu(): void { this.themeMenuOpen = false; this.helpOpen = false; }

  helpOpen = false;
  /** Help and feedback links this login may open: report an issue, give feedback (with a rating), and follow the replies. */
  helpLinks(): { route: string; label: string; hint: string }[] {
    const all = [
      { route: "/issues", perm: "issues.view", label: "Report an issue", hint: "Something not working? Tell us the screen and what happened." },
      { route: "/feedback", perm: "feedback.view", label: "Give feedback", hint: "An idea or a rating from 1 to 5." },
      { route: "/support/requests", perm: "notifications.view", label: "My requests and replies", hint: "See replies to what you reported." }];
    return all.filter(l => this.access.can(l.perm)).map(({ route, label, hint }) => ({ route, label, hint }));
  }

  constructor(public auth: AuthService, public access: AccessService, private router: Router, public livePrices: LivePriceService,
              public theme: ThemeService, public dataLag: DataLagService, public brands: BrandService) {
    // The brand comes with the access info; signing out returns to the platform's look.
    effect(() => { const info: any = this.access.info(); this.brands.set(this.auth.currentUser() ? info?.brand : null); }, { allowSignalWrites: true });
    effect(() => { this.access.info(); this.loadRegPending(); }, { allowSignalWrites: true });
    // The one market clock every live screen listens to. The server's LIVE mode already knows NSE holidays,
    // and is never LIVE for a delayed login, which has no live prices to refresh to.
    effect(() => {
      const d = this.dataLag.info();
      this.marketClock.setMarketStatus(this.auth.currentUser() && d?.mode === 'LIVE' ? 'OPEN' : 'CLOSED');
    });
    // Ask the server for this login's data scope whenever the login changes.
    effect(() => { if (this.auth.currentUser()) this.dataLag.load(); else this.dataLag.load(true); }, { allowSignalWrites: true });
    // A drawer left open across a route change would cover the page the user just asked for.
    // Closing on NavigationEnd also covers navigation that did not come from a nav tap -
    // a redirect, a back gesture, or a link inside the page content.
    try {
      this.rail.set(localStorage.getItem('tr.rail') === '1');
      const saved = localStorage.getItem(this.recentKey());
      if (saved) this.recentRoutes.set(JSON.parse(saved));
    } catch { /* private mode, or a value from an older build: start empty */ }
    this.routerSub = this.router.events
      .pipe(filter(e => e instanceof NavigationEnd))
      .subscribe(() => {
        this.navOpen = false;
        this.pageTitle = this.titleFor(this.router.url);
        this.navQuery = '';
        this.rememberVisit(this.routeFor(this.router.url));
        // Arriving on a page under a parent entry opens that entry, however the page was reached.
        for (const g of this.navGroups()) for (const i of g.items) if (i.children && this.inSection(i)) this.openMenus.add(i.route);
      });
  }

  /** A published institute brand, or null for the platform's own look. */
  instBrand() { const b = this.brands.brand(); return b && b.institute ? b : null; }

  /** Parent entries whose pages are showing in the sidebar. */
  readonly openMenus = new Set<string>();

  toggleMenu(route: string): void {
    if (!this.openMenus.delete(route)) this.openMenus.add(route);
  }

  inSection(item: NavItem): boolean {
    const path = this.router.url.split(/[?#]/)[0];
    return path === item.route || path.startsWith(item.route + '/');
  }

  /** The longest nav route that prefixes the path, so /strategy-builder/classic still names its section. */
  private titleFor(url: string): string {
    const path = url.split(/[?#]/)[0];
    let best: { route: string; label: string } | null = null;
    for (const g of this.navGroups()) for (const i of g.items.flatMap((x): { route: string; label: string }[] => [x, ...(x.children || [])])) {
      if ((path === i.route || path.startsWith(i.route + '/')) && (!best || i.route.length > best.route.length)) best = i;
    }
    return best ? best.label : '';
  }

  /** The nav route the current URL falls under - the companion of titleFor, for the recent list. */
  private routeFor(url: string): string {
    const path = url.split(/[?#]/)[0];
    let best = '';
    for (const g of this.navGroups()) for (const i of g.items.flatMap((x): { route: string; label: string }[] => [x, ...(x.children || [])])) {
      if ((path === i.route || path.startsWith(i.route + '/')) && i.route.length > best.length) best = i.route;
    }
    return best;
  }

  /** Wall-clock time in India, refreshed every 15 s; the market runs on IST whatever the viewer's zone. */
  istNow = signal(this.formatIst());
  /** True between 09:15 and 15:30 IST on weekdays. A display hint only: holidays are not considered. */
  sessionOpen = signal(this.calcSession());
  private clockTimer = setInterval(() => {
    this.istNow.set(this.formatIst());
    const open = this.calcSession();
    // LIVE and CLOSE change at the session bounds; re-ask the server then, not on a guess here.
    if (open !== this.sessionOpen() && this.auth.currentUser()) this.dataLag.load(true);
    this.sessionOpen.set(open);
  }, 15_000);

  private calcSession(): boolean {
    const p = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Kolkata', weekday: 'short', hour: '2-digit', minute: '2-digit', hour12: false })
      .formatToParts(new Date());
    const get = (t: string) => p.find(x => x.type === t)?.value || '';
    const mins = (+get('hour') % 24) * 60 + +get('minute');
    return !['Sat', 'Sun'].includes(get('weekday')) && mins >= 9 * 60 + 15 && mins <= 15 * 60 + 30;
  }

  /** The first four top-level pages of this login's menu, for the bottom bar. */
  /** The phone bar has room for one word: Sector Strength shows as "Sectors" (Prompt 4); the full name stays in aria-label. */
  shortLabel(item: NavItem): string { return item.route === '/sector-strength' ? 'Sectors' : item.label; }

  bottomItems(): NavItem[] {
    return this.navGroups().flatMap(g => g.items).filter(i => i.icon).slice(0, 4);
  }

  private formatIst(): string {
    return new Intl.DateTimeFormat('en-IN', { timeZone: 'Asia/Kolkata', weekday: 'short', day: 'numeric',
      month: 'short', hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date()) + ' IST';
  }

  feedLabel(): string {
    switch (this.livePrices.connectionState()) {
      case 'connected':  return 'Live feed';
      case 'connecting': return 'Connecting';
      default:           return 'Feed offline';
    }
  }

  /** Up to two initials for the avatar chip. */
  initials(): string {
    const name = (this.auth.currentUser()?.name || '').trim();
    if (!name) return '?';
    const parts = name.split(/\s+/);
    return (parts[0][0] + (parts.length > 1 ? parts[parts.length - 1][0] : '')).toUpperCase();
  }

  ngOnDestroy(): void {
    clearInterval(this.clockTimer);
    this.routerSub.unsubscribe();
    this.livePrices.disconnect();
  }

  toggleNav(): void { this.navOpen = !this.navOpen; }
  closeNav(): void { this.navOpen = false; }

  /**
   * Closes the drawer when a link is tapped, but not when the section headings or the
   * padding around them are, so a stray tap inside the nav does not dismiss it.
   */
  onNavClick(event: Event): void {
    const el = event.target as HTMLElement | null;
    if (el && el.closest('a')) this.closeNav();
  }

  @HostListener('document:keydown.escape')
  onEscape(): void { this.closeNav(); this.themeMenuOpen = false; this.helpOpen = false; }

  logout(): void {
    this.livePrices.disconnect();
    this.auth.logout();
  }

  isAuthPage(): boolean {
    const url = this.router.url;
    return /^\/(login|register|book-demo)([/?#]|$)/.test(url);
  }
}
