import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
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
  if (inject(AuthService).isLoggedIn()) return true;
  window.location.assign('/site');
  return false;
};
