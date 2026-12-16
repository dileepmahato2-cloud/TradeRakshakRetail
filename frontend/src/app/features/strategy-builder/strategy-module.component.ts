import { AfterViewInit, Component, ElementRef, OnDestroy, ViewChild, signal } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Subscription, firstValueFrom } from 'rxjs';
import { AuthService } from '../../core/services/auth.service';
import { environment } from '../../../environments/environment';

const SCRIPT = 'assets/strategy-builder/strategy-builder.js';
type Mounted = ReturnType<Window['TradeRakshakStrategyBuilder']['mount']>;

/** The module's script, loaded the first time the page opens so no other page pays for it. */
let loading: Promise<void> | null = null;
function loadModule(): Promise<void> {
  if (window.TradeRakshakStrategyBuilder) return Promise.resolve();
  return loading ??= new Promise<void>((resolve, reject) => {
    const s = document.createElement('script');
    s.src = SCRIPT;
    s.onload = () => resolve();
    // A failed load is forgotten, so Try again really does.
    s.onerror = () => { loading = null; s.remove(); reject(new Error('load')); };
    document.head.appendChild(s);
  });
}

/**
 * The new Strategy Builder: a self-contained module (source in tools/strategy-builder) shown inside
 * the app's own layout. It draws in a Shadow DOM, so its styles and the app's cannot touch each
 * other; its colours and font come from the app's tokens through theme-bridge.css.
 *
 * The address and the module's screen are kept the same, so the sidebar, the Back button and a
 * copied link all work: /strategy-builder/backtest/AB12 is the module's "#backtest-AB12".
 */
@Component({
  selector: 'app-strategy-module',
  standalone: true,
  styles: [`
    .sm-page { padding: 16px 20px 24px; min-width: 0; }
    @media (max-width: 640px) { .sm-page { padding: 10px 10px 20px; } }
  `],
  template: `
<div class="sm-page">
  @if (failed()) {
    <div class="card" role="alert">
      <p>The Strategy Builder could not be loaded. Check your connection and try again.</p>
      <button type="button" class="btn-primary" style="margin-top:12px" (click)="open()">Try again</button>
    </div>
  } @else if (!ready()) {
    <p class="section-sub" role="status">Loading the Strategy Builder…</p>
  }
  <div #host></div>
</div>`,
})
export class StrategyModuleComponent implements AfterViewInit, OnDestroy {
  @ViewChild('host') private host!: ElementRef<HTMLDivElement>;
  readonly ready = signal(false);
  readonly failed = signal(false);

  private mounted?: Mounted;
  private params?: Subscription;
  private destroyed = false;

  constructor(private route: ActivatedRoute, private router: Router, private http: HttpClient, private auth: AuthService) {}

  /** The module's own name for the screen in the address bar. */
  private get hash(): string {
    const p = this.route.snapshot.paramMap, id = p.get('id');
    return '#' + (p.get('screen') || 'strategies') + (id ? '-' + id : '');
  }

  ngAfterViewInit(): void { void this.open(); }

  async open(): Promise<void> {
    this.failed.set(false);
    try { await loadModule(); } catch { this.failed.set(true); return; }
    if (this.destroyed || this.mounted) return;
    this.mounted = window.TradeRakshakStrategyBuilder.mount(this.host.nativeElement, {
      initialRoute: this.hash,
      // A strategy appears in someone's list when they make one, not before.
      examples: false,
      user: this.auth.currentUser()?.trUserId,
      request: (method, path, body) => this.request(method, path, body),
      onRouteChange: (r, replace) => this.follow(r, !!replace),
    });
    this.ready.set(true);
    // A sidebar link, Back or Forward. Asking for the screen already shown does nothing.
    this.params = this.route.paramMap.subscribe(() => this.mounted?.navigate(this.hash));
  }

  /** The module's calls go out through the app's own client, so login, refresh and sign-out work as everywhere. */
  private async request(method: string, path: string, body?: unknown): Promise<unknown> {
    try {
      const r = await firstValueFrom(this.http.request<any>(method, `${environment.apiUrl}/sb${path}`, { body }));
      return r?.data;
    } catch (e) {
      const x = e as HttpErrorResponse;
      throw { status: x.status ?? 0, message: x.error?.message, details: x.error?.details };
    }
  }

  /** The module moved to another screen by itself: the address follows. */
  private follow(route: string, replaceUrl: boolean): void {
    if (this.destroyed || route === this.hash) return;
    const [, screen, id] = /^#([^-]+)-?(.*)$/.exec(route) || ['', 'strategies', ''];
    void this.router.navigate(['/strategy-builder', screen, ...(id ? [id] : [])], { replaceUrl });
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.params?.unsubscribe();
    this.mounted?.unmount();
  }
}
