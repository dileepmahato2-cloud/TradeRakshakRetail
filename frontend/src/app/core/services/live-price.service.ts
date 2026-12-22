import { Injectable, NgZone, signal } from '@angular/core';
import { ReplaySubject, Subject } from 'rxjs';
import { environment } from '../../../environments/environment';
import { AuthService } from './auth.service';
import { DataLagService } from './data-lag.service';

@Injectable({ providedIn: 'root' })
export class LivePriceService {
  private source: EventSource | null = null;
  private reconnectTimer: any;
  private reconnectDelayMs = 3000;
  private refCount = 0;

  readonly quote$ = new Subject<any>();
  /**
   * Replays the last status to whoever subscribes next.
   *
   * <p>This was a plain Subject, which only ever emits to subscribers that were already
   * listening. Leaving the Stock Upload screen destroys its subscription; coming back creates a
   * fresh one that receives NOTHING until the server happens to push the next status event - so
   * the Live Price Feed panel sat blank or stale on every return, for as long as that gap
   * happened to be. A ReplaySubject of one hands the newest known status over immediately and
   * the panel paints on the first frame, while still updating from the stream as before.
   */
  readonly status$ = new ReplaySubject<any>(1);
  /** Same reasoning as status$: these back panels that must render on re-entry, not on next push. */
  readonly top10$ = new ReplaySubject<any>(1);
  readonly sync$ = new ReplaySubject<any>(1);
  readonly refresh$ = new Subject<any>();
  readonly connectionState = signal<'connected' | 'connecting' | 'disconnected'>('disconnected');

  constructor(private auth: AuthService, private zone: NgZone, private dataLag: DataLagService) {}

  connect(): void {
    this.refCount++;
    // Institute logins get no live prices (SEBI 30-day rule). The server refuses the stream with 403;
    // not opening it here only saves the retry loop. If the answer cannot be fetched, try as before.
    this.dataLag.load().then(d => {
      if (d?.scope === 'INSTITUTE') { this.connectionState.set('disconnected'); return; }
      if (this.refCount > 0) this.open();
    });
  }

  private open(): void {
    const token = this.auth.getToken();
    if (!token || this.source) return;
    this.connectionState.set('connecting');
    const url = `${environment.apiUrl}/live-prices/stream?token=${encodeURIComponent(token)}`;
    this.source = new EventSource(url);

    this.source.addEventListener('connected', () => {
      this.reconnectDelayMs = 3000;
      this.zone.run(() => this.connectionState.set('connected'));
    });
    this.source.addEventListener('quote', (event: MessageEvent) => {
      this.zone.run(() => this.quote$.next(this.parse(event.data)));
    });
    // Prices arrive as one batch a second (the latest price of each stock that changed), so a server
    // with thousands of viewers writes once a second per browser instead of once per tick.
    this.source.addEventListener('quotes', (event: MessageEvent) => {
      const list = this.parse(event.data);
      if (!Array.isArray(list)) return;
      this.zone.run(() => { for (const q of list) this.quote$.next(q); });
    });
    this.source.addEventListener('status', (event: MessageEvent) => {
      this.zone.run(() => this.status$.next(this.parse(event.data)));
    });
    this.source.addEventListener('top10', (event: MessageEvent) => {
      this.zone.run(() => this.top10$.next(this.parse(event.data)));
    });
    this.source.addEventListener('sync', (event: MessageEvent) => {
      this.zone.run(() => this.sync$.next(this.parse(event.data)));
    });
    this.source.addEventListener('refresh', (event: MessageEvent) => {
      this.zone.run(() => this.refresh$.next(this.parse(event.data)));
    });
    this.source.onerror = () => {
      this.zone.run(() => {
        this.connectionState.set('disconnected');
        this.disconnect(false);
        if (this.refCount > 0) {
          this.reconnectTimer = setTimeout(() => this.connect(), this.reconnectDelayMs);
          // A busy server refuses the stream (503): wait longer each time, up to a minute.
          this.reconnectDelayMs = Math.min(60000, this.reconnectDelayMs * 2);
          this.refCount--;
        }
      });
    };
  }

  release(): void {
    this.refCount = Math.max(0, this.refCount - 1);
    if (this.refCount === 0) this.disconnect();
  }

  disconnect(clearTimer = true): void {
    if (clearTimer && this.reconnectTimer) clearTimeout(this.reconnectTimer);
    if (this.source) this.source.close();
    this.source = null;
    this.connectionState.set('disconnected');
  }

  private parse(value: string): any {
    try { return JSON.parse(value); }
    catch { return {}; }
  }
}
