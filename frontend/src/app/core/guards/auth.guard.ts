import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { of } from 'rxjs';
import { catchError, map } from 'rxjs/operators';
import { AuthService } from '../services/auth.service';

export const authGuard: CanActivateFn = () => {
  const auth   = inject(AuthService);
  const router = inject(Router);
  if (auth.isLoggedIn()) return true;
  router.navigate(['/login']);
  return false;
};

/**
 * The bare address (/) - what Start opens and what people type on the server.
 * Signed in: carry on to the login's home page. Not signed in: show the public website,
 * whose Sign in button opens /login. A full page load, because /site is not an Angular page.
 */
export const websiteGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const toWebsite = () => { window.location.assign('/site'); return false; };
  // A token merely being stored is not enough: a browser that signed in days ago kept
  // an expired one and never saw the website.
  if (auth.tokenAlive(auth.getToken())) return true;
  if (!auth.tokenAlive(auth.getRefreshToken())) {
    if (auth.isLoggedIn()) auth.forgetSession();
    return toWebsite();
  }
  // Access token expired, refresh token still good: renew quietly; refused = signed out.
  return auth.refreshSession(true).pipe(
    map(() => true),
    catchError(() => { auth.forgetSession(); return of(toWebsite()); }));
};
