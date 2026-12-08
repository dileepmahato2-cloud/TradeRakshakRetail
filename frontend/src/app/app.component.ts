import { Component, OnDestroy, HostListener, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink, RouterLinkActive, RouterOutlet, Router, NavigationEnd } from '@angular/router';
import { Subscription, filter } from 'rxjs';
import { AuthService } from './core/services/auth.service';
import { LivePriceService } from './core/services/live-price.service';
import { SyncBannerComponent } from './shared/sync-banner.component';
import { ThemeService, ThemeChoice } from './core/services/theme.service';

/** One sidebar entry. The icon is the d attribute of a 24x24 stroked path. */
interface NavItem { route: string; label: string; icon: string; }
interface NavGroup { label: string; adminOnly?: boolean; items: NavItem[]; }

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, RouterOutlet, RouterLink, RouterLinkActive, SyncBannerComponent],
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
           [class.translate-x-0]="navOpen"
           [class.-translate-x-full]="!navOpen"
           [attr.aria-hidden]="navOpen ? null : 'true'"
           aria-label="Main navigation">
      <div class="h-[var(--topbar-h)] px-4 flex items-center justify-between gap-2 border-b border-[color:var(--border)] flex-shrink-0">
        <a routerLink="/stock-tracker" class="flex items-center gap-2.5 min-w-0" (click)="closeNav()">
          <span class="brand-mark" aria-hidden="true">
            <svg viewBox="0 0 24 24" class="w-[18px] h-[18px]">
              <path d="M12 2.5l7.5 2.8v5.6c0 4.7-3.2 8.8-7.5 10.3-4.3-1.5-7.5-5.6-7.5-10.3V5.3z" fill="rgba(7,11,21,.22)" stroke="#1a1204" stroke-width="1.6" stroke-linejoin="round"/>
              <path d="M8 13.6l2.7-2.7 1.9 1.9 3.5-4" fill="none" stroke="#1a1204" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>
            </svg>
          </span>
          <span class="min-w-0 leading-tight">
            <span class="block text-[15px] font-bold tracking-[-0.02em] text-[color:var(--text)]">TradeRakshak<span class="text-gold">™</span></span>
            <span class="block text-[10.5px] font-medium tracking-wide text-slate-500">v11.5</span>
          </span>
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
      <nav class="flex-1 overflow-y-auto px-3 pb-3 pt-1" (click)="onNavClick($event)">
        @for (group of navGroups; track group.label) {
          @if (!group.adminOnly || auth.isAdmin()) {
            <div class="nav-group">{{ group.label }}</div>
            <div class="space-y-0.5">
              @for (item of group.items; track item.route) {
                <a [routerLink]="item.route" routerLinkActive="active" class="nav-link">
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
                       stroke-linecap="round" stroke-linejoin="round" class="nav-ico" aria-hidden="true">
                    <path [attr.d]="item.icon"/>
                  </svg>
                  <span class="truncate">{{ item.label }}</span>
                </a>
              }
            </div>
          }
        }
      </nav>

      <div class="p-3 border-t border-[color:var(--border)] flex-shrink-0">
        @if (auth.currentUser(); as u) {
          <div class="flex items-center gap-2.5 px-2 pb-2.5">
            <span class="avatar flex-shrink-0">{{ initials() }}</span>
            <span class="min-w-0 leading-tight">
              <span class="block text-[13px] font-medium text-[color:var(--text)] truncate">{{ u.name }}</span>
              <span class="block text-[11px] text-slate-500 truncate">{{ u.role }}@if (u.plan) { · {{ u.plan }} }</span>
            </span>
          </div>
        }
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
        <span class="lg:hidden text-gold font-bold text-[15px]" [ngClass]="pageTitle ? 'hidden sm:inline' : ''">TradeRakshak</span>
        @if (pageTitle) {
          <span class="hidden sm:inline lg:hidden text-slate-600" aria-hidden="true">/</span>
          <h1 class="text-[15px] lg:text-[16px] font-semibold tracking-[-0.01em] text-[color:var(--text)] truncate min-w-0">{{ pageTitle }}</h1>
        }
        <div class="ml-auto flex items-center gap-2 sm:gap-3 pl-2">
          <!-- Theme: Light / Dark / System, remembered in this browser. -->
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
          <!-- Live price feed state, straight from LivePriceService - not a decoration. -->
          <span class="status-pill" [ngClass]="'is-' + livePrices.connectionState()"
                [title]="'Live price feed: ' + feedLabel()">
            <span class="status-dot"></span>
            <span class="hidden sm:inline">{{ feedLabel() }}</span>
          </span>
          <span class="hidden md:inline-flex items-center text-[12px] font-medium text-slate-400 tabular" [title]="'India Standard Time'">{{ istNow() }}</span>
        </div>
        @if (auth.currentUser(); as u) {
          <div class="hidden md:flex items-center gap-2.5 pl-3 ml-1 border-l border-[color:var(--border)]">
            <span class="text-right leading-tight">
              <span class="block text-[12.5px] font-medium text-[color:var(--text-2)]">{{ u.name }}</span>
              <span class="block text-[11px] text-slate-500">{{ u.role }}</span>
            </span>
            <span class="avatar">{{ initials() }}</span>
          </div>
        }
      </header>

      <main class="flex-1 overflow-y-auto">
        <router-outlet />
        <footer class="px-4 py-5 text-center text-[11px] leading-5 text-slate-500 border-t border-[color:var(--border)] bg-[color:rgb(var(--bg-deep-rgb)/.6)]">
          {{ sebiDisclaimer }}
        </footer>
      </main>
    </div>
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
  /**
   * The sidebar, in display order. Same links, labels and admin gating the hand-written
   * list had; kept as data so the top bar can name the page the user is on.
   */
  readonly navGroups: NavGroup[] = [
    { label: 'Market Analytics', items: [
      { route: '/market-breadth', label: 'Stock Tracker Dashboard', icon: 'M3 3h7v9H3zM14 3h7v5h-7zM14 12h7v9h-7zM3 16h7v5H3z' },
      { route: '/stock-tracker',  label: 'Stock Upload',            icon: 'M12 15V4m0 0L8 8m4-4l4 4M4 15v4a1 1 0 001 1h14a1 1 0 001-1v-4' },
      { route: '/trading',        label: 'Trading',                 icon: 'M3 17l6-6 4 4 8-8M15 7h6v6' },
      { route: '/journal',        label: 'Trade Journal',           icon: 'M5 4a1 1 0 011-1h13v18H6a1 1 0 01-1-1zM9 7h6M9 11h6M5 17h14' },
      { route: '/pnl',            label: 'Profit & Loss',           icon: 'M4 20V10M10 20V4M16 20v-7M22 20H2' },
      { route: '/data',           label: 'Data Warehouse',          icon: 'M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3zM4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3' },
      { route: '/events',         label: 'Events Calendar',         icon: 'M4 6h16v14H4zM4 10h16M8 3v4M16 3v4' },
      { route: '/broker',         label: 'Broker',                  icon: 'M3 21h18M5 21V10l7-5 7 5v11M10 21v-5h4v5' },
      { route: '/reports',        label: 'Reports',                 icon: 'M7 3h7l5 5v13H7zM14 3v5h5M10 13h6M10 17h6' },
    ]},
    { label: 'Strategy', items: [
      { route: '/auto-trade',       label: 'Auto Buy & Sell',  icon: 'M13 3L4 14h7l-1 7 9-11h-7z' },
      { route: '/strategy-builder', label: 'Strategy Builder', icon: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM17 14v6M14 17h6' },
      { route: '/strategy-tester',  label: 'Strategy Tester',  icon: 'M9 3h6M10 3v6l-5 9a2 2 0 002 3h10a2 2 0 002-3l-5-9V3' },
    ]},
    { label: 'User Management', items: [
      { route: '/user-hierarchy', label: 'User Hierarchy', icon: 'M12 3v5M5 13v-2.5h14V13M10 3h4v5h-4zM3 13h4v5H3zM17 13h4v5h-4z' },
    ]},
    { label: 'Administration', adminOnly: true, items: [
      { route: '/users',                label: 'Users',          icon: 'M16 19v-1a4 4 0 00-4-4H6a4 4 0 00-4 4v1M9 11a3.5 3.5 0 100-7 3.5 3.5 0 000 7zM22 19v-1a4 4 0 00-3-3.9M16 4.1a3.5 3.5 0 010 6.8' },
      { route: '/admin/unusual-alerts', label: 'Unusual Alerts', icon: 'M6 16v-5a6 6 0 1112 0v5l2 2H4zM10 21h4' },
    ]},
    { label: 'Settings', items: [
      { route: '/indicator-settings', label: 'Indicator Engine', icon: 'M4 7h10M18 7h2M4 17h4M12 17h8M16 5v4M10 15v4' },
      { route: '/profile',            label: 'Profile',          icon: 'M12 12a4 4 0 100-8 4 4 0 000 8zM4 21a8 8 0 0116 0' },
      { route: '/issues',             label: 'Issues',           icon: 'M12 8v5M12 16.5v.5M10.3 3.9L2.6 17a2 2 0 001.7 3h15.4a2 2 0 001.7-3L13.7 3.9a2 2 0 00-3.4 0z' },
      { route: '/feedback',           label: 'Feedback',         icon: 'M4 5h16v11H9l-5 4z' },
    ]},
  ];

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
    { value: 'light',  label: 'Light',  hint: 'Soft white, for daytime' },
    { value: 'dark',   label: 'Dark',   hint: 'The original dark navy' },
    { value: 'system', label: 'System', hint: 'Follow this device' },
  ];
  themeMenuOpen = false;

  themeLabel(c: ThemeChoice): string { return this.themeOptions.find(o => o.value === c)?.label || 'Light'; }

  chooseTheme(c: ThemeChoice): void { this.theme.set(c); this.themeMenuOpen = false; }

  @HostListener('document:click')
  closeThemeMenu(): void { this.themeMenuOpen = false; }

  constructor(public auth: AuthService, private router: Router, public livePrices: LivePriceService,
              public theme: ThemeService) {
    // A drawer left open across a route change would cover the page the user just asked for.
    // Closing on NavigationEnd also covers navigation that did not come from a nav tap -
    // a redirect, a back gesture, or a link inside the page content.
    this.routerSub = this.router.events
      .pipe(filter(e => e instanceof NavigationEnd))
      .subscribe(() => { this.navOpen = false; this.pageTitle = this.titleFor(this.router.url); });
  }

  /** The longest nav route that prefixes the path, so /strategy-builder/classic still names its section. */
  private titleFor(url: string): string {
    const path = url.split(/[?#]/)[0];
    let best: NavItem | null = null;
    for (const g of this.navGroups) for (const i of g.items) {
      if ((path === i.route || path.startsWith(i.route + '/')) && (!best || i.route.length > best.route.length)) best = i;
    }
    return best ? best.label : '';
  }

  /** Wall-clock time in India, refreshed every 15 s; the market runs on IST whatever the viewer's zone. */
  istNow = signal(this.formatIst());
  private clockTimer = setInterval(() => this.istNow.set(this.formatIst()), 15_000);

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
  onEscape(): void { this.closeNav(); this.themeMenuOpen = false; }

  logout(): void {
    this.livePrices.disconnect();
    this.auth.logout();
  }

  isAuthPage(): boolean {
    const url = this.router.url;
    return url.startsWith('/login') || url.startsWith('/register');
  }
}
