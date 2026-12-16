import { Injectable, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { ApiService } from './api.service';
import { AuthService } from './auth.service';

/** What GET /tracker/data-lag returns. The server decides the scope from the account; nothing here changes it. */
export interface DataLag {
  scope: 'INSTITUTE' | 'PLATFORM';
  lag_days: number;
  today: string;
  cut_off: string;
  as_of: string | null;
  mode: 'DELAYED' | 'LIVE' | 'CLOSE';
}

/**
 * The browser's copy of the server's data-lag answer, for the top-bar chip and for not opening the
 * live feed for institute logins. Display only: the server refuses live prices to institute scope
 * whatever this says.
 */
@Injectable({ providedIn: 'root' })
export class DataLagService {
  readonly info = signal<DataLag | null>(null);
  private pending: Promise<DataLag | null> | null = null;
  private forToken: string | null = null;

  constructor(private api: ApiService, private auth: AuthService) {}

  /** One request per login; force re-asks (the mode moves between LIVE and CLOSE at the session bounds). */
  load(force = false): Promise<DataLag | null> {
    const token = this.auth.getToken();
    if (!token) {
      this.pending = null;
      this.forToken = null;
      this.info.set(null);
      return Promise.resolve(null);
    }
    if (!force && this.pending && this.forToken === token) return this.pending;
    this.forToken = token;
    this.pending = firstValueFrom(this.api.get<{ data?: DataLag }>('/tracker/data-lag'))
      .then(r => { const d = r?.data ?? null; this.info.set(d); return d; })
      .catch(() => { this.info.set(null); return null; });
    return this.pending;
  }

  isInstitute(): boolean { return this.info()?.scope === 'INSTITUTE'; }

  /** Chip word: DELAYED 30 D, LIVE or CLOSE. */
  label(d: DataLag): string {
    return d.mode === 'DELAYED' ? `Delayed ${d.lag_days} D` : d.mode === 'LIVE' ? 'Live' : 'Close';
  }

  /** Chip colour class; the word and the icon carry the same meaning, so colour is never alone. */
  chipClass(d: DataLag): string {
    return d.mode === 'DELAYED' ? 'mk-warn' : d.mode === 'LIVE' ? 'mk-up mk-live' : 'mk-flat';
  }

  tooltip(d: DataLag): string {
    const asOf = d.as_of ? `Prices as of ${d.as_of}.` : '';
    if (d.mode === 'DELAYED') {
      return `${asOf} Prices end ${d.lag_days} days before today (cut-off ${d.cut_off})`
        + (d.scope === 'INSTITUTE' ? ', as the SEBI rule for educational use requires. Live prices are not shown.' : '.');
    }
    return d.mode === 'LIVE' ? `${asOf} Market in session: live prices.` : `${asOf} Market closed: latest closing prices.`;
  }
}
