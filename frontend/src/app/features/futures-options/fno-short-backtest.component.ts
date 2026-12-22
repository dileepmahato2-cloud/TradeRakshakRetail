import { Component, OnDestroy, OnInit } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { AuthService } from '../../core/services/auth.service';

/**
 * F&O Volume > Short Selling Strategy Backtesting.
 *
 * The screen is the owner's prototype (assets/fno-short-backtest, built by
 * tools/fno-short-backtest/make-app.js), shown in a frame so its own page code cannot touch the rest of
 * the application. It talks to /api/fno/short-backtest with the signed-in login's token, and asks this
 * page to renew the session when the token has expired.
 */
@Component({
  selector: 'app-fno-short-backtest',
  standalone: true,
  template: `
    <div class="sbt-page">
      <div class="sbt-head">
        <div class="sbt-crumb">Derivatives (F&amp;O) › F&amp;O Volume</div>
        <h1>Short Selling Strategy Backtesting</h1>
      </div>
      <iframe class="sbt-frame" src="assets/fno-short-backtest/index.html" title="Short Selling Strategy Backtesting"></iframe>
    </div>
  `,
  styles: [`
    .sbt-page { display: flex; flex-direction: column; height: calc(100vh - 96px); min-height: 520px; }
    .sbt-head { padding: 4px 2px 10px; }
    .sbt-crumb { font-size: 12px; color: var(--text-muted); }
    .sbt-head h1 { font-size: 19px; margin: 2px 0 0; color: var(--text); font-weight: 650; }
    .sbt-frame { flex: 1; width: 100%; border: 1px solid var(--border); border-radius: var(--radius); background: var(--bg); }
    /* Below 1024px the app shows its 56px bottom menu; keep the screen's own Run bar above it. */
    @media (max-width: 1023.98px) { .sbt-page { height: calc(100dvh - 120px); min-height: 420px; } }
    @media (max-width: 760px) { .sbt-head { padding-bottom: 6px; } .sbt-head h1 { font-size: 17px; } }
  `],
})
export class FnoShortBacktestComponent implements OnInit, OnDestroy {
  constructor(private auth: AuthService) {}

  ngOnInit(): void {
    (window as any).trRefreshSession = () => firstValueFrom(this.auth.refreshSession());
  }

  ngOnDestroy(): void {
    delete (window as any).trRefreshSession;
  }
}
