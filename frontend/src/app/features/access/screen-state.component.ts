import { Component, Input } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';

/**
 * What a screen shows instead of nothing. Item 1 step 5 asks for a designed state for every way a
 * screen can fail to open, and Item 2 for "This screen is not available" on a quarantined stub.
 *
 * It is one component rather than four because the only differences are the words and whether
 * there is a Retry: a reader meeting any of these wants the same three things, which is to be told
 * what happened, what their role is, and a way out that is not the back button.
 */
@Component({
  selector: 'app-screen-state',
  standalone: true,
  imports: [CommonModule, RouterLink],
  styles: [`
    :host{display:block}
    .wrap{max-width:560px;margin:48px auto;padding:28px;text-align:center;
          background:var(--surface);border:1px solid var(--border);border-radius:10px}
    .mark{font-size:34px;line-height:1;margin-bottom:12px}
    h1{font-size:19px;font-weight:800;margin:0 0 8px;color:var(--text)}
    p{color:var(--text-muted);font-size:13px;margin:0 0 6px}
    .who{color:var(--text-muted);font-size:12px;margin-top:10px}
    .acts{display:flex;gap:8px;justify-content:center;margin-top:18px;flex-wrap:wrap}
  `],
  template: `
    <div class="wrap" role="alert" aria-live="assertive">
      <div class="mark" aria-hidden="true">{{ mark() }}</div>
      <h1>{{ heading() }}</h1>
      <p>{{ detail || fallbackDetail() }}</p>
      @if (role) { <div class="who">You are signed in as <strong>{{ role }}</strong>.</div> }
      <div class="acts">
        @if (kind === 'error' && onRetryFn) {
          <button type="button" class="btn btn-primary" (click)="onRetryFn()">Try again</button>
        }
        <a class="btn btn-secondary" routerLink="/home">Back to the Dashboard</a>
      </div>
    </div>
  `,
})
export class ScreenStateComponent {
  /** denied = 403, missing = 404 or no endpoint, error = 5xx or network, expired = 401. */
  @Input() kind: 'denied' | 'missing' | 'error' | 'expired' = 'denied';
  @Input() detail = '';
  @Input() role = '';
  /** Given only where retrying can actually help: a 5xx or a dropped connection. */
  @Input() onRetryFn: (() => void) | null = null;

  mark(): string {
    return { denied: '\u26D4', missing: '\u2205', error: '\u26A0', expired: '\u23F1' }[this.kind];
  }

  heading(): string {
    return {
      denied: "You don't have access to this screen",
      missing: 'This screen is not available',
      error: 'Something went wrong',
      expired: 'Your session has expired',
    }[this.kind];
  }

  fallbackDetail(): string {
    return {
      denied: 'Your role does not include this screen. If you think it should, ask an administrator.',
      missing: 'It may have been moved, or it may not be built yet.',
      error: 'The server could not be reached, or it answered with an error.',
      expired: 'Sign in again to carry on where you left off.',
    }[this.kind];
  }
}
