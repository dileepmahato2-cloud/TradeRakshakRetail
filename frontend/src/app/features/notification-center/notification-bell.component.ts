import { Component, OnDestroy, OnInit, effect, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink } from '@angular/router';
import { Subscription, filter } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';

/** Header bell (Phase 6): unread count, checked once a minute. Shown only to logins with notifications.view. */
@Component({
  selector: 'app-notification-bell',
  standalone: true,
  imports: [RouterLink],
  styles: [`
    .bell{position:relative;display:inline-flex;align-items:center;justify-content:center;width:34px;height:34px;border-radius:999px;border:1px solid var(--border)}
    .count{position:absolute;top:-4px;right:-6px;min-width:18px;height:18px;padding:0 5px;border-radius:999px;font-size:11px;font-weight:700;line-height:18px;text-align:center;background:var(--bg-dc2626, #DC2626);color:#fff}
  `],
  template: `
    @if (allowed()) {
      <a routerLink="/notification-center" class="bell" [attr.aria-label]="unread() ? unread() + ' unread notifications' : 'Notifications, none unread'"
         [title]="unread() ? unread() + ' unread' : 'No unread notifications'">
        <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M6 16V11a6 6 0 1112 0v5l2 2H4zM10 21h4"/></svg>
        @if (unread()) { <span class="count">{{ unread() > 99 ? '99+' : unread() }}</span> }
      </a>
    }`
})
export class NotificationBellComponent implements OnInit, OnDestroy {
  unread = signal(0);
  private timer?: ReturnType<typeof setInterval>;
  private nav?: Subscription;
  constructor(private api: ApiService, private access: AccessService, router: Router) {
    // The login's permissions arrive after the header is drawn: check as soon as they do, and after each page change.
    effect(() => { if (this.access.info()) this.check(); }, { allowSignalWrites: true });
    this.nav = router.events.pipe(filter(e => e instanceof NavigationEnd)).subscribe(() => this.check());
  }
  allowed(): boolean { return !!this.access.info()?.permissions?.includes('notifications.view'); }
  // A hidden tab does not ask (thousands of open tabs would otherwise ask every minute); it asks again on return.
  private onShow = () => { if (document.visibilityState === 'visible') this.check(); };
  ngOnInit() {
    this.check();
    this.timer = setInterval(() => { if (document.visibilityState === 'visible') this.check(); }, 60_000);
    document.addEventListener('visibilitychange', this.onShow);
  }
  ngOnDestroy() { if (this.timer) clearInterval(this.timer); this.nav?.unsubscribe(); document.removeEventListener('visibilitychange', this.onShow); }
  check() {
    if (!this.allowed()) return;
    this.api.get<any>('/notification-center/unread-count').subscribe({ next: r => this.unread.set(Number(r?.data?.unread || 0)), error: () => {} });
  }
}
