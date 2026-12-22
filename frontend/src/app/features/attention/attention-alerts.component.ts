import { Component, ElementRef, HostListener, OnInit, inject, signal, viewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router, RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

interface Alert {
  id: number;
  symbol: string;
  name: string;
  rule_key: string;
  rule_name: string;
  value_text: string;
  session_date: string;
  severity: 'INFO' | 'WARNING' | 'CRITICAL';
  basis: string;
}

const SHOWN_KEY = 'tr.attention.shown';

/**
 * The Attention pop-up: what the platform's own rules noticed about the stocks this reader holds or
 * watches, shown once after signing in.
 *
 * <p>It reads results and only results. The rules behind them - the thresholds, the look-backs, the
 * basis - are the platform's own logic, and /api/attention/mine does not return them, so there is
 * nothing here to reveal even to someone reading the network tab.
 *
 * <p>Shown once a day per browser. Appearing at every navigation would train the reader to dismiss
 * it unread, which is the same as not showing it. "Remind me later" puts it aside for eight hours
 * without marking anything seen; Acknowledge is the reader saying they have taken it in.
 */
@Component({
  selector: 'app-attention-alerts',
  standalone: true,
  imports: [CommonModule, RouterLink],
  template: `
    @if (open() && items().length) {
      <div class="scrim" (click)="dismiss()"></div>
      <section #box class="box" role="dialog" aria-modal="true" aria-labelledby="att-title" tabindex="-1">
        <header>
          <h2 id="att-title">Attention</h2>
          <button type="button" class="x" (click)="dismiss()" aria-label="Close" title="Close">✕</button>
        </header>

        <p class="edu">This is not a buy or sell call. It is only for education purpose.</p>

        <p class="sum">
          {{ items().length }} {{ items().length === 1 ? 'stock needs' : 'stocks need' }} a look
          @if (sessionDate()) { <span class="muted">· from the {{ sessionDate() }} session</span> }
        </p>

        <ul class="list">
          @for (a of items(); track a.id) {
            <li [class]="'row sev-' + a.severity.toLowerCase()">
              <div class="who">
                <b>{{ a.symbol }}</b>
                <span class="muted nm">{{ a.name }}</span>
              </div>
              <div class="what">
                <span class="sev" [attr.aria-label]="'Severity: ' + word(a.severity)">{{ icon(a.severity) }} {{ word(a.severity) }}</span>
                <span class="rule">{{ a.rule_name }}</span>
                <span class="val">{{ a.value_text }}</span>
                @if (a.basis === 'ACTION_IN_WINDOW') {
                  <span class="note" title="A split, bonus or similar fell inside this period, so the two prices are not directly comparable.">⚠ spans a corporate action</span>
                }
              </div>
              <div class="acts">
                <a class="ib" [routerLink]="['/chart']" [queryParams]="{ symbol: a.symbol }" (click)="open.set(false)">Open chart</a>
                <button type="button" class="ib" (click)="ack(a)" [disabled]="busy()">Acknowledge</button>
              </div>
            </li>
          }
        </ul>

        @if (error()) { <p class="err" role="alert">{{ error() }}</p> }

        <footer>
          <a class="ib" routerLink="/portfolio/returns" (click)="open.set(false)">View details</a>
          <span class="grow"></span>
          <button type="button" class="ib" (click)="dismiss()">Close</button>
          <button type="button" class="ib" (click)="later()">Remind me later</button>
          <button type="button" class="ib primary" (click)="ackAll()" [disabled]="busy()">Acknowledge all</button>
        </footer>
      </section>
    }
  `,
  styles: [`
    .scrim{position:fixed;inset:0;background:rgba(2,6,23,.55);z-index:80}
    .box{position:fixed;z-index:81;left:50%;top:50%;transform:translate(-50%,-50%);width:min(720px,94vw);max-height:86vh;
      overflow:auto;background:var(--surface);border:1px solid var(--border-strong);border-radius:14px;
      box-shadow:0 18px 48px rgba(0,0,0,.35);padding:14px 16px}
    header{display:flex;align-items:center;gap:8px}
    h2{margin:0;font-size:17px;font-weight:800;flex:1}
    .x{background:none;border:0;color:var(--text-muted);font-size:16px;cursor:pointer;padding:4px 8px;min-width:44px;min-height:44px}
    .edu{margin:6px 0 2px;font-size:11.5px;color:var(--text-muted);font-style:italic}
    .sum{margin:6px 0 10px;font-size:13px;font-weight:700}
    .muted{color:var(--text-muted);font-weight:400}
    .list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:8px}
    .row{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:4px 10px;align-items:center;
      border:1px solid var(--border);border-left-width:4px;border-radius:10px;padding:8px 10px;background:var(--surface-raised)}
    .sev-critical{border-left-color:var(--danger-border)}
    .sev-warning{border-left-color:var(--warning-border)}
    .sev-info{border-left-color:var(--border-strong)}
    .who{min-width:0}
    .who .nm{margin-left:6px;font-size:12px}
    .what{grid-column:1;display:flex;flex-wrap:wrap;gap:4px 10px;align-items:center;font-size:12px}
    .sev{font-weight:800;text-transform:uppercase;letter-spacing:.03em;font-size:10.5px}
    .sev-critical .sev{color:var(--danger-text)}
    .sev-warning .sev{color:var(--warning-text)}
    .sev-info .sev{color:var(--text-muted)}
    .rule{color:var(--text-2)}
    .val{font-variant-numeric:tabular-nums;font-weight:700}
    .note{color:var(--warning-text);font-size:11px}
    .acts{grid-row:1 / span 2;grid-column:2;display:flex;flex-direction:column;gap:4px}
    .ib{border:1px solid var(--border-strong);background:var(--surface);color:var(--text);border-radius:8px;
      padding:5px 9px;font-size:12px;cursor:pointer;text-decoration:none;text-align:center;min-height:32px}
    .ib.primary{background:var(--primary);border-color:var(--primary);color:#fff;font-weight:700}
    .err{color:var(--danger-text);font-size:12px;margin:8px 0 0}
    footer{display:flex;gap:8px;align-items:center;margin-top:12px;flex-wrap:wrap}
    .grow{flex:1}
    @media (max-width:640px){
      .box{width:100vw;max-width:100vw;left:0;top:auto;bottom:0;transform:none;border-radius:14px 14px 0 0;max-height:82vh}
      .row{grid-template-columns:minmax(0,1fr)}
      .acts{grid-row:auto;grid-column:1;flex-direction:row}
      .ib{flex:1;min-height:44px}
    }
  `],
})
export class AttentionAlertsComponent implements OnInit {
  private api = inject(ApiService);
  private router = inject(Router);
  private box = viewChild<ElementRef<HTMLElement>>('box');

  items = signal<Alert[]>([]);
  sessionDate = signal('');
  open = signal(false);
  busy = signal(false);
  error = signal<string | null>(null);
  private restoreFocusTo: HTMLElement | null = null;

  ngOnInit(): void {
    // Once a day per browser. A reader who signs in four times in a morning has already read it.
    const today = new Date().toISOString().slice(0, 10);
    let shown = '';
    try { shown = localStorage.getItem(SHOWN_KEY) || ''; } catch { shown = ''; }
    if (shown === today) return;
    this.api.get<any>('/attention/mine').subscribe({
      next: r => {
        const list: Alert[] = (r.data?.items || []).filter((a: any) => a && a.symbol);
        if (!list.length) return;
        this.items.set(list);
        this.sessionDate.set(this.fmt(list[0].session_date));
        this.restoreFocusTo = document.activeElement as HTMLElement;
        this.open.set(true);
        try { localStorage.setItem(SHOWN_KEY, today); } catch { /* storage blocked */ }
        // The dialog takes focus, so a keyboard reader lands inside it rather than behind it.
        setTimeout(() => this.box()?.nativeElement.focus(), 0);
      },
      // A reader who cannot be told has to be able to carry on working: the notification centre
      // carries the same alerts, so nothing is lost by staying quiet here.
      error: () => {},
    });
  }

  /** Esc closes it, as a dialog must, without counting as having read it. */
  @HostListener('document:keydown.escape')
  onEsc(): void { if (this.open()) this.dismiss(); }

  /** Closes it for now. Nothing is marked seen or snoozed; it opens again on the next day's first visit. */
  dismiss(): void { this.close(); }

  /** Keeps the tab ring inside the dialog while it is open. */
  @HostListener('document:keydown.tab', ['$event'])
  onTab(ev: KeyboardEvent): void {
    const el = this.box()?.nativeElement;
    if (!this.open() || !el) return;
    const focusable = el.querySelectorAll<HTMLElement>('a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])');
    if (!focusable.length) return;
    const first = focusable[0], last = focusable[focusable.length - 1];
    if (ev.shiftKey && document.activeElement === first) { ev.preventDefault(); last.focus(); }
    else if (!ev.shiftKey && document.activeElement === last) { ev.preventDefault(); first.focus(); }
  }

  word(s: string): string {
    return s === 'CRITICAL' ? 'Needs attention' : s === 'WARNING' ? 'Worth a look' : 'For information';
  }

  /** Colour is never the only sign: every row carries an icon and the words above. */
  icon(s: string): string { return s === 'CRITICAL' ? '●' : s === 'WARNING' ? '▲' : 'ⓘ'; }

  ack(a: Alert): void {
    this.busy.set(true);
    this.api.post<any>(`/attention/mine/${a.id}/ack`, {}).subscribe({
      next: () => {
        this.busy.set(false);
        this.items.update(list => list.filter(x => x.id !== a.id));
        if (!this.items().length) this.close();
      },
      error: e => { this.busy.set(false); this.error.set(e?.error?.message || 'That could not be saved. Try again.'); },
    });
  }

  ackAll(): void {
    const list = [...this.items()];
    if (!list.length) { this.close(); return; }
    this.busy.set(true);
    let left = list.length;
    for (const a of list) {
      this.api.post<any>(`/attention/mine/${a.id}/ack`, {}).subscribe({
        next: () => { if (--left === 0) { this.busy.set(false); this.items.set([]); this.close(); } },
        error: () => { if (--left === 0) { this.busy.set(false); this.close(); } },
      });
    }
  }

  /** Out of the way for eight hours. Nothing is marked seen, so it comes back. */
  later(): void {
    this.api.post<any>('/attention/mine/snooze', { hours: 8 }).subscribe({ next: () => {}, error: () => {} });
    this.close();
  }

  private close(): void {
    this.open.set(false);
    this.restoreFocusTo?.focus?.();
  }

  private fmt(d: string): string {
    if (!d) return '';
    const dt = new Date(d);
    return isNaN(dt.getTime()) ? d : dt.toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });
  }
}
