import { Injectable, signal } from '@angular/core';
import { HttpClient, HttpContext, HttpContextToken } from '@angular/common/http';
import { Router } from '@angular/router';
import { map, tap } from 'rxjs/operators';
import { Observable, of, shareReplay, throwError } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { environment } from '../../../environments/environment';
import { ScreenCacheService } from './screen-cache.service';

/** Set on a request whose 401 the caller handles itself: the error interceptor then neither signs out nor opens /login. */
export const QUIET_AUTH = new HttpContextToken<boolean>(() => false);

export interface AuthUser {
  token: string; refreshToken: string;
  trUserId: string; name: string; email: string; username?: string;
  /** Set while somebody else knows the password: the server refuses everything but changing it. */
  mustChangePassword?: boolean;
  role: string; userType: string;
  plan: string; planExpiry: string; planStatus: string;
  sebiDisclaimer: string;
  /** Two-factor (design v5, section 3): the password was right, a code from the app is still needed. */
  mfaRequired?: boolean; mfaTicket?: string;
  /** An admin or employee without two-factor yet; ENFORCE mode blocks other screens until it is set up. */
  mfaSetupRequired?: boolean; mfaMode?: string;
}

export interface ApiResponse<T> {
  success: boolean; message: string; data: T; errorCode: string; disclaimer: string;
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly TOKEN_KEY   = 'tr_token';
  private readonly REFRESH_KEY = 'tr_refresh';
  private readonly USER_KEY  = 'tr_user';
  private readonly API       = environment.apiUrl;

  currentUser = signal<AuthUser | null>(this.loadUser());

  constructor(private http: HttpClient, private router: Router,
              private screenCache: ScreenCacheService) {}

  login(email: string, password: string, consent: boolean, loginType: string) {
    return this.http.post<ApiResponse<AuthUser>>(`${this.API}/auth/login`,
      { email, password, consent, loginType }).pipe(
      tap(res => { if (res.success && res.data && !res.data.mfaRequired) { this.screenCache.clear(); this.storeUser(res.data); } }));
  }

  /** Second step of sign-in: the ticket from the first step and a code from the app (or a backup code). */
  verifyMfa(ticket: string, code: string) {
    return this.http.post<ApiResponse<AuthUser>>(`${this.API}/auth/mfa/verify`, { ticket, code }).pipe(
      tap(res => { if (res.success && res.data) { this.screenCache.clear(); this.storeUser(res.data); } }));
  }

  /** Every other session of this login ends; this one goes on with the new tokens. */
  changePassword(currentPassword: string, newPassword: string) {
    return this.http.post<ApiResponse<AuthUser>>(`${this.API}/auth/change-password`, { currentPassword, newPassword }).pipe(
      tap(res => { if (res.success && res.data) { this.screenCache.clear(); this.storeUser(res.data); } }));
  }

  /** Whether the site lets people create their own login. Closed when the answer is unknown. */
  registrationOpen(): Observable<boolean> {
    return this.http.get<ApiResponse<{ selfRegistration: boolean }>>(`${this.API}/auth/options`).pipe(
      map(res => !!res.data?.selfRegistration), catchError(() => of(false)));
  }

  register(payload: any) {
    return this.http.post<ApiResponse<AuthUser>>(`${this.API}/auth/register`, payload).pipe(
      tap(res => { if (res.success && res.data) { this.screenCache.clear(); this.storeUser(res.data); } }));
  }

  logout() {
    // Sent with the token still in place: the server ends this session. Nothing to end without one.
    if (this.getToken()) this.http.post(`${this.API}/auth/logout`, {}).pipe(catchError(() => of(null))).subscribe();
    this.forgetSession();
    this.router.navigate(['/login']);
  }

  /** Drops the stored sign-in on this browser only, without telling the server or changing page. */
  forgetSession() {
    localStorage.removeItem(this.TOKEN_KEY);
    localStorage.removeItem(this.REFRESH_KEY);
    localStorage.removeItem(this.USER_KEY);
    this.refresh$ = null;
    // Screens painted from memory must not survive into the next user's session.
    this.screenCache.clear();
    this.currentUser.set(null);
  }

  /** True while a stored token (access or refresh) has not reached its expiry. Unreadable = expired. */
  tokenAlive(token: string | null): boolean {
    if (!token) return false;
    try {
      const part = token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/');
      const exp = JSON.parse(atob(part + '='.repeat((4 - part.length % 4) % 4))).exp;
      return typeof exp === 'number' && exp * 1000 > Date.now() + 5000;
    } catch { return false; }
  }

  getRefreshToken(): string | null { return localStorage.getItem(this.REFRESH_KEY); }

  /** In-flight refresh, shared so parallel 401s trigger only one /auth/refresh call. */
  private refresh$: Observable<string> | null = null;

  /**
   * Exchanges the stored refresh token for a new access token. Emits the new token, or
   * errors if there is nothing to refresh with (caller then logs out).
   */
  refreshSession(quiet = false): Observable<string> {
    if (this.refresh$) return this.refresh$;
    const refreshToken = this.getRefreshToken();
    if (!refreshToken) return throwError(() => new Error('No refresh token'));

    this.refresh$ = this.http
      .post<ApiResponse<AuthUser>>(`${this.API}/auth/refresh`, { refreshToken },
        { context: new HttpContext().set(QUIET_AUTH, quiet) })
      .pipe(
        map(res => {
          if (!res.success || !res.data?.token) throw new Error('Refresh rejected');
          this.storeUser(res.data);
          return res.data.token;
        }),
        catchError(err => { this.refresh$ = null; return throwError(() => err); }),
        tap({ complete: () => { this.refresh$ = null; } }),
        shareReplay({ bufferSize: 1, refCount: false })
      );
    return this.refresh$;
  }

  getToken(): string | null { return localStorage.getItem(this.TOKEN_KEY); }
  isLoggedIn(): boolean     { return !!this.getToken(); }

  // Hierarchy helpers
  getUserType(): string { return this.currentUser()?.userType || this.currentUser()?.role || ''; }

  isAdmin(): boolean {
    const t = this.getUserType().toLowerCase();
    return ['super_admin','platform_admin','institution_admin','admin'].includes(t);
  }
  /** Runs the whole platform. An institute admin does not: the server refuses them these screens. */
  isOperator(): boolean {
    return ['super_admin','platform_admin','admin'].includes(this.getUserType().toLowerCase());
  }
  isSuperAdmin(): boolean {
    const t = this.getUserType();
    return ['super_admin','platform_admin'].includes(t);
  }
  isComplianceOfficer(): boolean { return this.getUserType() === 'compliance_officer'; }
  isResearchAnalyst(): boolean   { return this.getUserType() === 'research_analyst'; }
  isTrainer(): boolean           { return this.getUserType() === 'trainer'; }
  isSalesManager(): boolean      { return this.getUserType() === 'sales_manager'; }
  isSupportExecutive(): boolean  { return this.getUserType() === 'support_executive'; }
  isAgent(): boolean             { return this.getUserType().startsWith('agent_'); }
  isLevel1(): boolean            { return this.getUserType() === 'level_1'; }
  isLevel2(): boolean            { return this.getUserType() === 'level_2'; }
  isLevel3(): boolean            { return this.getUserType() === 'level_3'; }

  canManageUsers(): boolean {
    const t = this.getUserType();
    return ['super_admin','platform_admin','admin','institution_admin',
            'sales_manager','level_1','level_2'].includes(t);
  }

  getInstitutionRole(): 'admin' | 'facilitator' | 'teacher' | 'student' {
    const t = this.getUserType().toLowerCase();
    if (['super_admin','platform_admin','admin','institution_admin'].includes(t)) return 'admin';
    if (['trainer','sales_manager'].includes(t)) return 'facilitator';
    if (['level_1','level_2','research_analyst','compliance_officer','support_executive'].includes(t)) return 'teacher';
    return 'student';
  }

  isFacilitator(): boolean { return this.getInstitutionRole() === 'facilitator'; }
  isStudentRole(): boolean { return this.getInstitutionRole() === 'student'; }
  isTeacherRole(): boolean { return this.getInstitutionRole() === 'teacher'; }

  private storeUser(u: AuthUser) {
    localStorage.setItem(this.TOKEN_KEY, u.token);
    // The refresh token used to be dropped on the floor, which is why every session died
    // at the 30-minute access-token expiry.
    if (u.refreshToken) localStorage.setItem(this.REFRESH_KEY, u.refreshToken);
    localStorage.setItem(this.USER_KEY, JSON.stringify(u));
    this.currentUser.set(u);
  }

  private loadUser(): AuthUser | null {
    try { const s = localStorage.getItem(this.USER_KEY); return s ? JSON.parse(s) : null; }
    catch { return null; }
  }
}
