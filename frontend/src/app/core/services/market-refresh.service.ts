import { Injectable, OnDestroy } from '@angular/core';
import { Observable, Subject } from 'rxjs';

/**
 * One clock for every screen that shows live market data.
 *
 * <p>Master Command C.5 asks for a centralised 60-second refresh during NSE market hours, and
 * specifically that the FIRST refresh land at the 09:15 open rather than wherever a page happened
 * to be loaded. Those are different requirements and the second is the one that was missing: a
 * `setInterval(60s)` started at 08:47 fires at 09:15:47, so the screen spends the first
 * forty-seven seconds of the session showing yesterday.
 *
 * <p>This emits:
 * <ul>
 *   <li>once, immediately, when the market transitions into OPEN - that is the 09:15 tick;</li>
 *   <li>every 60 seconds thereafter while it stays open, aligned to the wall-clock minute so
 *       every screen refreshes together rather than drifting apart by whatever offset each one
 *       was created at;</li>
 *   <li>once more when the market closes, so a screen settles on the closing figures instead of
 *       holding whatever it had at 15:29.</li>
 * </ul>
 *
 * <p>It does NOT poll on its own. Market status comes from whichever screen already fetches the
 * dashboard - passed in through {@link #setMarketStatus} - because adding another poll to learn
 * whether to poll would be the opposite of centralising. On a 2 GB server where the RSI 45
 * sections already cost 8-13 seconds each, the thing worth economising is requests.
 *
 * <p>Subscribers opt in. A screen that is not being watched should not refresh, and a screen
 * whose data does not change intraday - the Data Warehouse, the Trade Journal's history - has
 * nothing to gain from a tick.
 */
@Injectable({ providedIn: 'root' })
export class MarketRefreshService implements OnDestroy {

  private readonly tick$ = new Subject<'open' | 'interval' | 'close'>();
  private timer: any = null;
  private lastStatus: string | null = null;
  /** A tick that fell while the tab was hidden; delivered when the reader comes back. */
  private missed = false;

  constructor() {
    // A hidden tab does not refresh (nobody is looking, and 2,500 background tabs polling every minute
    // is load for nothing); the moment it is shown again during the session it catches up at once.
    if (typeof document !== 'undefined') {
      document.addEventListener('visibilitychange', () => {
        if (!document.hidden && this.missed && this.isOpen) { this.missed = false; this.tick$.next('interval'); }
      });
    }
  }

  private emitInterval(): void {
    if (typeof document !== 'undefined' && document.hidden) { this.missed = true; return; }
    this.tick$.next('interval');
  }

  /** Fires on the open, every minute while open, and once on the close. */
  get ticks(): Observable<'open' | 'interval' | 'close'> {
    return this.tick$.asObservable();
  }

  /**
   * Tell the clock what the market is doing. Idempotent: only a CHANGE does anything.
   *
   * <p>Called by whichever screen already has the dashboard payload. Repeating the same status
   * must be free, because screens call this on every load and several may be open at once.
   */
  setMarketStatus(status: string | null | undefined): void {
    const now = String(status || '');
    if (now === this.lastStatus) return;

    const wasOpen = this.lastStatus === 'OPEN';
    const isOpen = now === 'OPEN';
    this.lastStatus = now;

    if (isOpen && !wasOpen) {
      // The 09:15 tick. Emitted before the interval starts, so the first refresh of the session
      // is immediate rather than a minute late.
      this.tick$.next('open');
      this.start();
      return;
    }
    if (!isOpen && wasOpen) {
      this.stop();
      // One last pass so the screen settles on the close rather than on 15:29.
      this.tick$.next('close');
    }
  }

  /**
   * Align to the wall-clock minute, then run every 60 seconds.
   *
   * <p>Aligned deliberately. Unaligned timers started at different moments drift apart, so two
   * sections of one screen refresh a few seconds apart and briefly disagree with each other -
   * which on this application has been mistaken for a calculation fault more than once.
   */
  private start(): void {
    this.stop();
    const msToNextMinute = 60000 - (Date.now() % 60000);
    this.timer = setTimeout(() => {
      this.emitInterval();
      this.timer = setInterval(() => this.emitInterval(), 60000);
    }, msToNextMinute);
  }

  private stop(): void {
    if (this.timer) {
      clearTimeout(this.timer);
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  /** Whether the clock currently believes the market is open. */
  get isOpen(): boolean {
    return this.lastStatus === 'OPEN';
  }

  ngOnDestroy(): void {
    this.stop();
    this.tick$.complete();
  }
}
