import { Injectable } from '@angular/core';

/** One screen's last painted state. */
export interface ScreenCacheEntry {
  /** When the state was saved (epoch ms). */
  at: number;
  /** Whose data it is: a screen is never painted with another user's figures. */
  owner: string;
  /**
   * What the data was built from (e.g. prices-last-refreshed | market status | IST day). A
   * screen compares it with the current value to decide whether anything needs re-reading.
   */
  fingerprint: string;
  data: Record<string, any>;
}

/**
 * Keeps a screen's rendered data across navigation.
 *
 * <p>Every menu in this app is a lazily loaded route, and Angular destroys a routed component
 * when the user leaves it. Coming back creates a new instance and runs ngOnInit again, so
 * without this every return to a screen paid its full first-load cost. A screen saves what it
 * showed when it is destroyed and paints that instantly when it is created again, then decides
 * from the fingerprint whether a background re-read is needed.
 *
 * <p>Memory only: a full page reload or a new tab starts clean. Cleared on login and logout.
 */
@Injectable({ providedIn: 'root' })
export class ScreenCacheService {
  private readonly entries = new Map<string, ScreenCacheEntry>();

  get(key: string, owner: string): ScreenCacheEntry | null {
    const e = this.entries.get(key);
    return e && e.owner === owner ? e : null;
  }

  set(key: string, owner: string, data: Record<string, any>, fingerprint: string): void {
    this.entries.set(key, { at: Date.now(), owner, fingerprint, data });
  }

  clear(): void {
    this.entries.clear();
  }
}
