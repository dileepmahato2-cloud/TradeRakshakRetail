import { inject } from '@angular/core';
import { ActivatedRouteSnapshot, CanActivateChildFn, CanActivateFn, Router } from '@angular/router';
import { map } from 'rxjs';
import { AccessService } from '../services/access.service';
import { AuthService } from '../services/auth.service';

/** A login that must choose its own password first sees nothing else. */
const passwordFirst = () => inject(AuthService).passwordDue() ? inject(Router).parseUrl('/change-password') : null;

/** Where a login belongs when an address is not theirs, or none was given. */
export const homeGuard: CanActivateFn = () => {
  const router = inject(Router), first = passwordFirst();
  if (first) return first;
  return inject(AccessService).ready().pipe(map(a => router.parseUrl(a?.home || '/home')));
};

/**
 * Opens a page only for logins that hold its `data.perm`. A page without one belongs to
 * administrators, so a page added later is closed until someone decides otherwise; `perm: ''`
 * is any login.
 */
export const permissionGuard: CanActivateChildFn = (route: ActivatedRouteSnapshot) => {
  const access = inject(AccessService), router = inject(Router), first = passwordFirst();
  if (first) return first;
  const perm: string = route.data['perm'] ?? 'other_tools.view';
  return access.ready().pipe(map(a => {
    // No answer from the server: let the page open and show its own error instead of a loop.
    if (!perm || !a || a.permissions.includes(perm)) return true;
    return router.parseUrl(a.home || '/home');
  }));
};
