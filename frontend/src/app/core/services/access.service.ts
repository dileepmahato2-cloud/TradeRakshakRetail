import { Injectable, signal } from '@angular/core';
import { Observable, catchError, finalize, map, of, shareReplay, tap } from 'rxjs';
import { ApiService } from './api.service';
import { AuthService } from './auth.service';

/** One sidebar entry. The icon is the d attribute of a 24x24 stroked path. */
export interface NavItem { route: string; label: string; icon: string; children?: { route: string; label: string }[]; }
export interface NavGroup { label: string; items: NavItem[]; }
export interface Access { role: string; roleLabel: string; permissions: string[]; menu: NavGroup[]; home: string | null;
  /** Switches the server holds for everyone, such as the new Strategy Builder. Missing = off. */
  features?: Record<string, boolean>; }

/**
 * What the signed-in login may open, as the server answered it: the sidebar, the page guards and
 * the buttons all read this. It only decides what is shown. The server checks every request again,
 * so nothing is protected by what happens here.
 */
@Injectable({ providedIn: 'root' })
export class AccessService {

  /** A change on the Permissions screen reaches an open browser within this time, on its next page. */
  private static readonly MAX_AGE_MS = 60_000;

  readonly info = signal<Access | null>(null);
  private user = '';
  private loadedAt = 0;
  private loading$: Observable<Access | null> | null = null;

  constructor(private api: ApiService, private auth: AuthService) {}

  can(permission: string): boolean { return !!this.info()?.permissions.includes(permission); }

  /** The answer for the current login; null when the server could not be asked. */
  ready(): Observable<Access | null> {
    const user = this.auth.currentUser()?.trUserId || '';
    if (user !== this.user) { this.user = user; this.info.set(null); this.loadedAt = 0; this.loading$ = null; }
    if (this.info()) {
      if (Date.now() - this.loadedAt > AccessService.MAX_AGE_MS) this.load().subscribe();
      return of(this.info());
    }
    return this.load();
  }

  load(): Observable<Access | null> {
    if (this.loading$) return this.loading$;
    const user = this.user;
    const call: Observable<Access | null> = this.api.get<any>('/access/me').pipe(
      map(r => (r.data || null) as Access | null),
      // Signed out, or someone else signed in, while the answer was on its way.
      tap(a => { if (a && user === this.user) { this.info.set(a); this.loadedAt = Date.now(); } }),
      catchError(() => of(this.info())),
      finalize(() => { if (this.loading$ === call) this.loading$ = null; }),
      shareReplay({ bufferSize: 1, refCount: false }));
    this.loading$ = call;
    return call;
  }
}
