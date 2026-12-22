import { AfterViewInit, Component, ElementRef, EventEmitter, Input, OnChanges, OnDestroy, Output, ViewChild, effect, inject, signal } from '@angular/core';
import { ThemeService } from '../../core/services/theme.service';

/**
 * The shared Strategy Builder for rules, as the Scanner and the Chart use it. One engine
 * (tools/strategy-builder/src/core/rules.ts) runs in the page's builder, in the chart's Web Worker and
 * on the server, so a rule gives the same answer everywhere. No rule text is ever run as code.
 */

const SCRIPT = 'assets/strategy-builder/strategy-builder.js';
const WORKER = 'assets/strategy-builder/rule-worker.js';

/** Words the platform never uses; the same list as the engine (words.ts) and the server (ChartWords). */
export const WORD_MESSAGE = 'This word is not allowed. This platform is for education only.';

let loading: Promise<void> | null = null;

/** Loads the module script once; a page that never opens the builder does not pay for it. */
export function loadRuleModule(): Promise<void> {
  if ((window as any).TradeRakshakStrategyBuilder?.mountRuleBuilder) return Promise.resolve();
  return loading ??= new Promise<void>((resolve, reject) => {
    const existing = document.querySelector<HTMLScriptElement>(`script[src="${SCRIPT}"]`);
    if (existing && (window as any).TradeRakshakStrategyBuilder) { resolve(); return; }
    const s = existing ?? document.createElement('script');
    s.src = SCRIPT;
    s.addEventListener('load', () => resolve());
    s.addEventListener('error', () => { loading = null; s.remove(); reject(new Error('load')); });
    if (!existing) document.head.appendChild(s);
  });
}

export function ruleTools() { return window.TradeRakshakStrategyBuilder.ruleTools; }

/** A rule's result on one chart, from the worker. Candle indexes count closed candles only. */
export interface RuleResult { key: string; met: number[]; firstMet: number[]; warmup: number; millis?: number; error?: string;
  explained: { i: number; met: boolean; clauses: { id: string; text: string; base: boolean; met: boolean; values: Record<string, number | null> }[] }[]; }
export interface WorkerReply { id: number; closed?: number; results?: RuleResult[]; error?: string; }

/** The rule engine in a Web Worker: 10 rules on 5,000 candles never block the chart. One job at a time per client. */
export class RuleWorker {
  private w: Worker | null = null;
  private seq = 0;
  private waiting = new Map<number, (r: WorkerReply) => void>();

  private worker(): Worker {
    if (!this.w) {
      this.w = new Worker(WORKER);
      this.w.onmessage = (ev: MessageEvent<WorkerReply>) => {
        const done = this.waiting.get(ev.data.id);
        this.waiting.delete(ev.data.id);
        done?.(ev.data);
      };
      this.w.onerror = () => { for (const [id, done] of this.waiting) done({ id, error: 'The marker calculation stopped. Reload the page.' }); this.waiting.clear(); };
    }
    return this.w;
  }

  /**
   * candles: flat [t ms, o, h, l, c, v, ...], IST wall clock written as UTC; lastPartial drops a candle still in progress.
   * explainAt: per rule key, candle indexes whose clauses and values to return (hover, info table).
   */
  run(rules: { key: string; rule: any }[], candles: number[], baseTf: string, lastPartial: boolean, limits?: any, explainAt?: Record<string, number[]>): Promise<WorkerReply> {
    const id = ++this.seq;
    return new Promise(resolve => {
      this.waiting.set(id, resolve);
      this.worker().postMessage({ id, rules, candles, baseTf, lastPartial, limits, explainAt });
    });
  }

  stop(): void { this.w?.terminate(); this.w = null; this.waiting.clear(); }
}

/** The chart's timeframe codes as the engine writes them. */
export function engineTf(tf: string): string { return tf === '1H' ? '1h' : tf; }

/**
 * The builder itself, in a Shadow DOM so its styles and the page's never touch. Emits the rule on every
 * change. [value] replaces what is shown (a saved strategy picked, a rule opened to edit).
 */
@Component({
  selector: 'app-rule-builder',
  standalone: true,
  template: `
    <div #host></div>
    @if (failed()) { <div class="text-sm" style="color:var(--danger,var(--tx-dc2626, #dc2626))">⚠ The builder could not be loaded. <button type="button" class="ib" (click)="open()">Try again</button></div> }
    @else if (!ready()) { <div class="text-sm muted">Loading the builder…</div> }
  `,
})
export class RuleBuilderComponent implements AfterViewInit, OnChanges, OnDestroy {
  @ViewChild('host', { static: true }) host!: ElementRef<HTMLDivElement>;
  @Input() value: any = null;
  @Input() baseTf = '1D';
  @Input() showUniverse = false;
  @Input() limits: any = null;
  /** Widths from the timeframe registry, so the clause dropdown offers only loaded ones. */
  @Input() timeframes: any[] | null = null;
  /** The markets a scan may run in, so the segment picker offers no dead end. */
  @Input() segments: any[] | null = null;
  /** The simplified Strategy Builder page: it owns the segment picker, and shows no plain-English box. */
  @Input() simple = false;
  @Output() changed = new EventEmitter<any>();
  /** A filter or bracket the person asked to try on one stock. */
  @Output() debug = new EventEmitter<any>();
  /** A piece of the scan the person asked to copy as text. */
  @Output() copyText = new EventEmitter<string>();
  ready = signal(false);
  failed = signal(false);
  private mounted: { update(p: any): void; unmount(): void } | null = null;
  private theme = inject(ThemeService);
  private gone = false;

  constructor() {
    effect(() => { const t = this.theme.applied(); this.mounted?.update({ theme: t === 'light' ? 'light' : 'dark' }); });
  }

  ngAfterViewInit(): void { void this.open(); }

  async open(): Promise<void> {
    this.failed.set(false);
    try { await loadRuleModule(); } catch { this.failed.set(true); return; }
    if (this.gone || this.mounted) return;
    this.mounted = window.TradeRakshakStrategyBuilder.mountRuleBuilder(this.host.nativeElement, {
      value: this.value ?? undefined, baseTf: engineTf(this.baseTf), showUniverse: this.showUniverse,
      theme: this.theme.isDark() ? 'dark' : 'light', limits: this.limits ? { maxClauses: this.limits.max_clauses } : undefined,
      onChange: (rule: any) => this.changed.emit(rule),
      onDebug: this.debug.observed ? (node: any) => this.debug.emit(node) : undefined,
      onCopyText: this.copyText.observed ? (text: string) => this.copyText.emit(text) : undefined,
      timeframes: this.timeframes ?? undefined,
      segments: this.segments ?? undefined,
      simple: this.simple,
    });
    this.ready.set(true);
  }

  ngOnChanges(): void {
    this.mounted?.update({ value: this.value ?? undefined, baseTf: engineTf(this.baseTf), showUniverse: this.showUniverse,
      limits: this.limits ? { maxClauses: this.limits.max_clauses } : undefined, timeframes: this.timeframes ?? undefined,
      segments: this.segments ?? undefined });
  }

  ngOnDestroy(): void { this.gone = true; this.mounted?.unmount(); }
}

/** The scan a Scanner symbol link hands to the Chart (this tab's session storage only, never the address bar). */
export const CHART_SCAN_KEY = 'tr.scanner.chartScan';
