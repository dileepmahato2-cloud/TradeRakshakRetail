import { HttpInterceptorFn, HttpRequest } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { AuthService, QUIET_AUTH } from '../services/auth.service';

export const errorInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const router = inject(Router);

  return next(req).pipe(
    catchError(err => {
      // A login that must use two-factor but has not set it up (money logins, ENFORCE mode): the server
      // refuses every screen with MFA-SETUP, so open the set-up page instead of leaving "Access denied" everywhere.
      if (err.status === 403 && err.error?.error === 'MFA-SETUP' && !router.url.startsWith('/two-factor')) {
        router.navigateByUrl('/two-factor');
        return throwError(() => err);
      }
      if (err.status !== 401 || !shouldAutoLogout(req.url) || req.context.get(QUIET_AUTH)) {
        return throwError(() => err);
      }
      // Nobody is signed in (public pages: certificate check, sign-up from a referral link):
      // there is no session to end, so a 401 must not send the visitor to the login page.
      if (!auth.getToken()) {
        return throwError(() => err);
      }
      // A 401 now means "access token expired", not "session over": spend the refresh
      // token on a new access token and replay the request once. Only a failed refresh
      // (or no refresh token at all) ends the session.
      if (isAuthCall(req.url) || !auth.getRefreshToken()) {
        auth.logout();
        return throwError(() => err);
      }
      return auth.refreshSession().pipe(
        switchMap(token => next(withToken(req, token))),
        catchError(refreshErr => { auth.logout(); return throwError(() => refreshErr); })
      );
    })
  );
};

function withToken(req: HttpRequest<unknown>, token: string): HttpRequest<unknown> {
  return req.clone({ setHeaders: { Authorization: `Bearer ${token}` } });
}

function localPath(url: string): string {
  return url.replace(/^https?:\/\/[^/]+/i, '');
}

/** /auth/* must never trigger a refresh-retry loop. */
function isAuthCall(url: string): boolean {
  return localPath(url).startsWith('/api/auth/');
}

function shouldAutoLogout(url: string): boolean {
  return !localPath(url).startsWith('/api/broker/');
}
