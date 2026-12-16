import { ApplicationConfig, provideZoneChangeDetection } from '@angular/core';
import { NavigationError, provideRouter, withComponentInputBinding, withNavigationErrorHandler } from '@angular/router';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';

import { routes } from './app.routes';
import { authInterceptor } from './core/interceptors/auth.interceptor';
import { errorInterceptor } from './core/interceptors/error.interceptor';

/**
 * A tab that was open across a deploy still runs the previous build, whose lazy pages are named
 * by content hash. The new build no longer has those files, so the first visit to a page the tab
 * had not loaded yet fails to import its chunk and the navigation silently does nothing.
 *
 * Loading the target URL afresh fetches the new index.html and with it the new chunk names. The
 * sessionStorage stamp limits this to one attempt a minute, so a chunk that is genuinely broken
 * (or a server that is down) cannot turn into a reload loop.
 */
function reloadOnStaleChunk(e: NavigationError): void {
  const msg = String((e.error as any)?.message ?? e.error ?? '');
  const staleChunk = /dynamically imported module|Importing a module script failed|error loading dynamically imported module|ChunkLoadError/i;
  if (!staleChunk.test(msg)) return;
  const KEY = 'tr_chunk_reload_at';
  const last = Number(sessionStorage.getItem(KEY) || 0);
  if (Date.now() - last < 60_000) return;
  sessionStorage.setItem(KEY, String(Date.now()));
  window.location.assign(e.url);
}

export const appConfig: ApplicationConfig = {
  providers: [
    provideZoneChangeDetection({ eventCoalescing: true }),
    provideRouter(routes, withComponentInputBinding(), withNavigationErrorHandler(reloadOnStaleChunk)),
    provideHttpClient(withInterceptors([authInterceptor, errorInterceptor])),
    // Loaded on first use, not with the first page: no screen animates today, and the eager
    // provider put about 60 kB of @angular/animations into the initial bundle.
    provideAnimationsAsync(),
  ]
};
