import { Component, ElementRef, OnDestroy, AfterViewInit, ViewChild, effect, inject, signal, computed } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { createChart, CandlestickSeries, LineSeries, ColorType, LineStyle, IChartApi, ISeriesApi, SeriesType, UTCTimestamp } from 'lightweight-charts';
import { ApiService } from '../../core/services/api.service';
import { ThemeService } from '../../core/services/theme.service';
import { AccessService } from '../../core/services/access.service';
import { WORD_MESSAGE, wordAllowed } from './chart-tools';

/** One input of a step: candle data, an earlier step, or a number. */
export interface BArg { src?: string; step?: string; num?: number | null; }
export interface BStep { id: string; name: string; op: string; args: BArg[]; out?: string; plot: boolean; color: string; }
export interface BDef { display: 'overlay' | 'pane'; levels: number[]; steps: BStep[]; }
interface Block { op: string; group: string; label: string; args: string[]; outputs: string[]; condition: boolean; }
interface Template { key: string; name: string; about: string; definition: BDef; }
interface Saved { id: number; key: string; name: string; shared: boolean; mine: boolean; owner_name: string | null; definition: BDef; }

const BASE = '/chart';
const FILE_FORMAT = 'traderakshak-indicator';
const MAX_FILE = 100 * 1024;
const GROUPS: { key: string; label: string }[] = [
  { key: 'function', label: 'Functions' }, { key: 'maths', label: 'Maths' }, { key: 'compare', label: 'Compare' }, { key: 'combine', label: 'Combine' },
];
const SOURCE_LABEL: Record<string, string> = {
  open: 'Open', high: 'High', low: 'Low', close: 'Close', volume: 'Volume',
  hl2: '(High + Low) / 2', hlc3: '(High + Low + Close) / 3', ohlc4: '(Open + High + Low + Close) / 4',
};
const OUT_LABEL: Record<string, string> = {
  k: '%K', d: '%D', macd: 'MACD line', average: 'average line', histogram: 'histogram', upper: 'upper band', middle: 'middle band', lower: 'lower band',
};
const PALETTE = ['#2563eb', '#f59e0b', '#8b5cf6', '#14b8a6', '#ec4899', '#0ea5e9', '#84cc16', '#f97316'];

/**
 * The no-code indicator builder (Chart, phase 3). An indicator is a list of named steps, each a block
 * from the server's fixed list. Nothing typed here is run: the server checks every step and works the
 * values out with the app's shared formula module; this screen only edits the list, explains it in
 * plain English and draws the preview the server sends back.
 */
@Component({
  selector: 'app-chart-builder',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    :host{display:block}
    .bar{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
    .muted{color:var(--text-muted);font-size:12.5px}
    .ib{border:1px solid var(--border-strong);border-radius:6px;padding:4px 9px;font-size:12.5px;background:var(--surface-raised);color:var(--text-2);white-space:nowrap}
    .ib:disabled{opacity:.4}
    .ib.on{background:var(--primary);border-color:var(--primary);color:#fff}
    .grid{display:grid;grid-template-columns:minmax(0,1.15fr) minmax(0,1fr);gap:14px}
    @media (max-width: 1000px){ .grid{grid-template-columns:1fr} }
    .step{border:1px solid var(--border);border-radius:10px;padding:8px 10px;background:var(--surface-raised);margin-bottom:8px}
    .step.bad{border-color:var(--danger)}
    .step .head{display:flex;flex-wrap:wrap;gap:6px;align-items:center}
    .step .no{font-weight:700;font-size:13px;min-width:22px}
    .row{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:6px}
    .lab{font-size:12px;color:var(--text-muted)}
    .num{width:78px}
    .sm{padding:3px 6px;font-size:12.5px}
    .colorin{width:30px;height:26px;padding:0;border:1px solid var(--border-strong);border-radius:6px;background:none}
    .err{color:var(--danger);font-size:12.5px;margin-top:4px}
    .ok{color:var(--success-text,var(--tx-15803d, #15803d));font-size:12.5px}
    .chip{display:inline-flex;align-items:center;gap:4px;border:1px solid var(--border-strong);border-radius:999px;padding:2px 4px 2px 9px;font-size:12.5px}
    .x{border:0;background:none;color:var(--text-muted);font-size:15px;padding:2px 6px;border-radius:5px}
    .x:hover{background:var(--surface-sunken);color:var(--text)}
    .english{font-size:13px;line-height:1.6}
    .english li{margin-left:18px;list-style:decimal}
    .plot{height:340px;border:1px solid var(--border);border-radius:10px;overflow:hidden}
    .tbl{width:100%;border-collapse:collapse;font-size:12.5px}
    .tbl td,.tbl th{padding:4px 6px;border-top:1px solid var(--border);text-align:left;white-space:nowrap}
    .met{color:var(--tx-2563eb, #2563eb);font-weight:600} .notmet{color:var(--text-muted)}
    .tblwrap{overflow-x:auto}
  `],
  template: `
  <div class="card mb-3">
    <div class="bar mb-2">
      <a class="ib" routerLink="/chart">← Chart</a>
      <select class="input" style="width:auto;max-width:220px" [ngModel]="loadedId()" (ngModelChange)="load($event)" aria-label="Open a saved indicator">
        <option [ngValue]="null">Open saved…</option>
        @for (s of saved(); track s.id) { <option [ngValue]="s.id">{{ s.name }}{{ s.mine ? (s.shared ? ' (shared)' : '') : ' · by ' + (s.owner_name || 'institute') }}</option> }
      </select>
      <select class="input" style="width:auto;max-width:220px" [ngModel]="null" (ngModelChange)="useTemplate($event)" aria-label="Start from a template">
        <option [ngValue]="null">Start from a template…</option>
        @for (t of templates(); track t.key) { <option [ngValue]="t.key">{{ t.name }}</option> }
      </select>
      <button type="button" class="ib" (click)="newOne()">+ New</button>
      <span class="flex-1"></span>
      <button type="button" class="ib on" (click)="save()" [disabled]="readOnly() || !loadedId()" title="Save changes to this indicator">Save</button>
      <button type="button" class="ib" (click)="saveAs()">Save as…</button>
      <button type="button" class="ib" (click)="clone()" [disabled]="!loadedId()">Clone</button>
      <button type="button" class="ib" (click)="remove()" [disabled]="readOnly() || !loadedId()">Delete</button>
      <button type="button" class="ib" (click)="exportFile()">⬇ Export</button>
      <label class="ib" style="cursor:pointer">⬆ Import<input type="file" accept=".json,application/json" (change)="importFile($event)" hidden></label>
    </div>
    <div class="bar">
      <label class="lab" for="bname">Name</label>
      <input id="bname" class="input" style="width:240px" [(ngModel)]="name" maxlength="40" [disabled]="readOnly()" (ngModelChange)="changed()">
      <span class="lab">Show</span>
      <label class="text-sm"><input type="radio" name="disp" [checked]="def().display === 'overlay'" (change)="setDisplay('overlay')" [disabled]="readOnly()"> Over the candles</label>
      <label class="text-sm"><input type="radio" name="disp" [checked]="def().display === 'pane'" (change)="setDisplay('pane')" [disabled]="readOnly()"> Own pane</label>
      @if (canShare && loadedId() && !readOnly()) {
        <label class="text-sm"><input type="checkbox" [checked]="isShared()" (change)="share($any($event.target).checked)"> Share with my institute</label>
      }
    </div>
    <div class="bar mt-2">
      <span class="lab">Levels</span>
      @for (l of def().levels; track $index; let i = $index) {
        <span class="chip">{{ l }} @if (!readOnly()) { <button type="button" class="x" (click)="removeLevel(i)" [attr.aria-label]="'Remove level ' + l">✕</button> }</span>
      }
      @if (!readOnly() && def().levels.length < 5) {
        <input class="input num" type="number" [(ngModel)]="newLevel" placeholder="e.g. 70" aria-label="New level" (keydown.enter)="addLevel()">
        <button type="button" class="ib" (click)="addLevel()">+ Level</button>
      }
    </div>
    @if (readOnly()) { <div class="muted mt-2">ⓘ This indicator belongs to {{ ownerName() || 'someone else' }}. You can look at it and use it, or press "Clone" to make your own copy.</div> }
    @if (msg()) { <div class="mt-2" [class.err]="msg()!.startsWith('⚠')" [class.ok]="!msg()!.startsWith('⚠')">{{ msg() }}</div> }
  </div>

  <div class="grid">
    <div>
      @for (st of def().steps; track st.id; let i = $index) {
        <div class="step" [class.bad]="errorsOf(i).length">
          <div class="head">
            <span class="no">{{ i + 1 }}.</span>
            <input class="input sm" style="width:160px" [ngModel]="st.name" (ngModelChange)="patch(i, { name: $event })" maxlength="30" [attr.aria-label]="'Name of step ' + (i + 1)" [disabled]="readOnly()">
            <select class="input sm" style="width:auto;max-width:230px" [ngModel]="st.op" (ngModelChange)="setOp(i, $event)" [attr.aria-label]="'Block of step ' + (i + 1)" [disabled]="readOnly()">
              <option value="">Pick a block…</option>
              @for (g of groups; track g.key) {
                <optgroup [label]="g.label">
                  @for (b of blocksIn(g.key); track b.op) { <option [value]="b.op">{{ b.label }}</option> }
                </optgroup>
              }
            </select>
            @if (block(st.op)?.outputs?.length) {
              <select class="input sm" style="width:auto" [ngModel]="st.out" (ngModelChange)="patch(i, { out: $event })" aria-label="Which line" [disabled]="readOnly()">
                @for (o of block(st.op)!.outputs; track o) { <option [value]="o">{{ outLabel(o) }}</option> }
              </select>
            }
            <span class="flex-1"></span>
            @if (!readOnly()) {
              <button type="button" class="x" (click)="move(i, -1)" [disabled]="i === 0" title="Move up" aria-label="Move up">↑</button>
              <button type="button" class="x" (click)="move(i, 1)" [disabled]="i === def().steps.length - 1" title="Move down" aria-label="Move down">↓</button>
              <button type="button" class="x" (click)="duplicate(i)" title="Duplicate" aria-label="Duplicate">⧉</button>
              <button type="button" class="x" (click)="deleteStep(i)" title="Delete" aria-label="Delete step">✕</button>
            }
          </div>
          @if (block(st.op); as b) {
            <div class="row">
              @for (a of b.args; track $index; let k = $index) {
                <span class="lab">{{ argLabel(b, k) }}</span>
                @if (a === 'period' || a === 'mult') {
                  <input class="input sm num" type="number" [ngModel]="st.args[k]?.num" (ngModelChange)="setArg(i, k, { num: $event === '' || $event === null ? null : +$event })" [step]="a === 'mult' ? 0.1 : 1" [attr.aria-label]="argLabel(b, k)" [disabled]="readOnly()">
                } @else {
                  <select class="input sm" style="width:auto;max-width:200px" [ngModel]="argChoice(st.args[k])" (ngModelChange)="pickArg(i, k, $event)" [attr.aria-label]="argLabel(b, k)" [disabled]="readOnly()">
                    <option value="">Pick…</option>
                    @if (a !== 'condition') {
                      <optgroup label="Candle data">@for (s of sources(); track s) { <option [value]="'src:' + s">{{ srcLabel(s) }}</option> }</optgroup>
                    }
                    <optgroup label="Earlier steps">
                      @for (p of def().steps.slice(0, i); track p.id) {
                        @if ((a === 'condition') === isCondition(p)) { <option [value]="'step:' + p.id">{{ p.name || 'Step' }}</option> }
                      }
                    </optgroup>
                    @if (a === 'value') { <option value="num">A number</option> }
                  </select>
                  @if (st.args[k]?.num !== undefined && a === 'value') {
                    <input class="input sm num" type="number" [ngModel]="st.args[k].num" (ngModelChange)="setArg(i, k, { num: $event === '' || $event === null ? null : +$event })" aria-label="Number" [disabled]="readOnly()">
                  }
                }
              }
            </div>
            <div class="row">
              @if (!b.condition) {
                <label class="text-sm"><input type="checkbox" [ngModel]="st.plot" (ngModelChange)="patch(i, { plot: $event })" [disabled]="readOnly()"> Draw</label>
                <input type="color" class="colorin" [ngModel]="st.color" (ngModelChange)="patch(i, { color: $event })" aria-label="Line colour" [disabled]="readOnly()">
              } @else { <span class="muted">A condition: Condition met or Condition not met on each candle.</span> }
              <span class="muted">Last value: {{ lastText(st) }}</span>
            </div>
          }
          @for (e of errorsOf(i); track e) { <div class="err">⚠ {{ e }}</div> }
        </div>
      }
      @if (!readOnly()) { <button type="button" class="ib" (click)="addStep()" [disabled]="def().steps.length >= 30">+ Add step</button> }
      @for (e of generalErrors(); track e) { <div class="err">⚠ {{ e }}</div> }
    </div>

    <div>
      <div class="card mb-3">
        <b class="text-sm">In plain English</b>
        <div class="muted mb-1">{{ def().display === 'overlay' ? 'Drawn over the candles' : 'Drawn in its own pane' }}{{ def().levels.length ? ', with lines at ' + def().levels.join(', ') : '' }}.</div>
        <ol class="english">
          @for (st of def().steps; track st.id; let i = $index) { <li>{{ english(st) }}</li> } @empty { <span class="muted">No steps yet.</span> }
        </ol>
      </div>
      <div class="card">
        <div class="bar mb-2">
          <b class="text-sm flex-1">Preview</b>
          <select class="input sm" style="width:auto" [(ngModel)]="pSymbol" (ngModelChange)="schedulePreview()" aria-label="Preview stock">
            @for (s of symbols(); track s) { <option [value]="s">{{ s }}</option> }
          </select>
          <select class="input sm" style="width:auto" [(ngModel)]="pTf" (ngModelChange)="schedulePreview()" aria-label="Preview timeframe">
            @for (t of ['15m', '1H', '1D', '1W']; track t) { <option [value]="t">{{ t }}</option> }
          </select>
        </div>
        <div class="plot" #plot></div>
        @if (previewNote()) { <div class="muted mt-1">{{ previewNote() }}</div> }
        <div class="tblwrap mt-2">
          <table class="tbl">
            <thead><tr><th>Step</th><th>Last closed candle</th></tr></thead>
            <tbody>
              @for (st of def().steps; track st.id) { <tr><td>{{ st.name }}</td><td [class.met]="lastCond(st) === 1" [class.notmet]="lastCond(st) === 0">{{ lastText(st) }}</td></tr> }
            </tbody>
          </table>
        </div>
        <div class="muted mt-2">Empty values are candles where the indicator cannot be known yet (warm-up). Only closed candles are used. For education only. Not a buy or sell call.</div>
        <div class="muted mt-1"><a href="https://www.tradingview.com/" target="_blank" rel="noopener noreferrer">Charts by TradingView Lightweight Charts™</a></div>
      </div>
    </div>
  </div>
  `,
})
export class ChartBuilderComponent implements AfterViewInit, OnDestroy {
  private api = inject(ApiService);
  private theme = inject(ThemeService);
  private access = inject(AccessService);
  @ViewChild('plot') plotEl!: ElementRef<HTMLDivElement>;

  readonly canShare = this.access.can('chart_share.assign');
  readonly groups = GROUPS;
  blocks = signal<Block[]>([]);
  sources = signal<string[]>([]);
  templates = signal<Template[]>([]);
  saved = signal<Saved[]>([]);
  symbols = signal<string[]>(['RELIANCE']);
  def = signal<BDef>({ display: 'pane', levels: [], steps: [] });
  name = 'My indicator';
  loadedId = signal<number | null>(null);
  msg = signal<string | null>(null);
  problems = signal<{ steps: Record<string, string[]>; errors: string[] }>({ steps: {}, errors: [] });
  previewNote = signal<string | null>(null);
  last = signal<Record<string, number | null>>({});
  newLevel: number | null = null;
  pSymbol = 'RELIANCE';
  pTf = '1D';

  readOnly = computed(() => { const s = this.saved().find(x => x.id === this.loadedId()); return !!s && !s.mine; });
  ownerName = computed(() => this.saved().find(x => x.id === this.loadedId())?.owner_name || null);
  isShared = computed(() => !!this.saved().find(x => x.id === this.loadedId())?.shared);

  private chart?: IChartApi;
  private series: ISeriesApi<SeriesType>[] = [];
  private timer: any;
  private req = 0;
  private seq = 1;

  constructor() {
    effect(() => { this.theme.applied(); if (this.chart) this.applyTheme(); });
  }

  async ngAfterViewInit(): Promise<void> {
    this.chart = createChart(this.plotEl.nativeElement, {
      // Off only because the notice and the link now sit in this screen's footer.
      autoSize: true, layout: { attributionLogo: false, fontSize: 11 },
      timeScale: { rightOffset: 2 }, rightPriceScale: { scaleMargins: { top: 0.08, bottom: 0.08 } },
    });
    this.applyTheme();
    try {
      const r = await firstValueFrom(this.api.get<any>(BASE + '/builder/blocks'));
      this.blocks.set(r.data.blocks); this.sources.set(r.data.sources); this.templates.set(r.data.templates);
    } catch (e: any) { this.msg.set('⚠ ' + (e?.error?.message || 'The blocks could not be loaded.')); }
    this.api.get<any>(BASE + '/symbols', { q: '' }).subscribe({ next: r => this.symbols.set((r.data || []).map((s: any) => s.symbol)), error: () => {} });
    this.loadSaved();
    this.useTemplate('rsi_levels', false);
  }

  ngOnDestroy(): void { clearTimeout(this.timer); this.chart?.remove(); }

  // ── Blocks ─────────────────────────────────────────────────────────────

  block(op: string): Block | undefined { return this.blocks().find(b => b.op === op); }
  blocksIn(group: string): Block[] { return this.blocks().filter(b => b.group === group); }
  isCondition(st: BStep): boolean { return !!this.block(st.op)?.condition; }
  srcLabel(s: string): string { return SOURCE_LABEL[s] || s; }
  outLabel(o: string): string { return OUT_LABEL[o] || o; }

  argLabel(b: Block, k: number): string {
    const names: Record<string, string[]> = {
      stochrsi: ['Input', 'RSI period', 'Stoch period', '%K smoothing', '%D smoothing'], macd: ['Input', 'Fast', 'Slow', 'Average'], bb: ['Input', 'Period', 'Width'],
    };
    if (names[b.op]) return names[b.op][k];
    const a = b.args[k];
    if (a === 'period') return 'Period';
    if (a === 'mult') return 'Width';
    if (b.args.filter(x => x !== 'period' && x !== 'mult').length === 1) return a === 'condition' ? 'Condition' : 'Input';
    return k === 0 ? (a === 'condition' ? 'First condition' : 'First') : (a === 'condition' ? 'Second condition' : 'Second');
  }

  argChoice(a: BArg | undefined): string {
    if (!a) return '';
    if (a.src) return 'src:' + a.src;
    if (a.step) return 'step:' + a.step;
    if (a.num !== undefined) return 'num';
    return '';
  }

  // ── Editing ────────────────────────────────────────────────────────────

  changed(): void { this.schedulePreview(); }

  private set(d: BDef): void { this.def.set(d); this.schedulePreview(); }

  private steps(): BStep[] { return this.def().steps.map(s => ({ ...s, args: s.args.map(a => ({ ...a })) })); }

  private newId(): string {
    const used = new Set(this.def().steps.map(s => s.id));
    let id = 's' + this.seq++;
    while (used.has(id)) id = 's' + this.seq++;
    return id;
  }

  setDisplay(d: 'overlay' | 'pane'): void { this.set({ ...this.def(), display: d }); }

  addLevel(): void {
    const v = Number(this.newLevel);
    if (this.newLevel === null || !isFinite(v)) { this.msg.set('⚠ A level must be a number.'); return; }
    if (this.def().levels.includes(v)) return;
    this.newLevel = null;
    this.set({ ...this.def(), levels: [...this.def().levels, v] });
  }

  removeLevel(i: number): void { this.set({ ...this.def(), levels: this.def().levels.filter((_, j) => j !== i) }); }

  addStep(): void {
    const n = this.def().steps.length;
    const st: BStep = { id: this.newId(), name: 'Step ' + (n + 1), op: 'sma', args: [{ src: 'close' }, { num: 20 }], plot: true, color: PALETTE[n % PALETTE.length] };
    this.set({ ...this.def(), steps: [...this.steps(), st] });
  }

  patch(i: number, p: Partial<BStep>): void {
    const s = this.steps();
    if (p.name !== undefined && !wordAllowed(p.name)) this.msg.set('⚠ ' + WORD_MESSAGE); else if (p.name !== undefined) this.msg.set(null);
    s[i] = { ...s[i], ...p };
    this.set({ ...this.def(), steps: s });
  }

  /** A new block keeps the inputs that still fit and fills the rest with sensible starting values. */
  setOp(i: number, op: string): void {
    const b = this.block(op);
    const s = this.steps();
    const old = s[i];
    if (!b) { s[i] = { ...old, op: '', args: [] }; this.set({ ...this.def(), steps: s }); return; }
    const defaults: Record<string, number[]> = { stochrsi: [14, 14, 3, 3], macd: [12, 26, 9], bb: [20, 2] };
    let periodNo = 0;
    const args: BArg[] = b.args.map((a, k) => {
      const prev = old.args[k];
      if (a === 'period' || a === 'mult') {
        const d = defaults[op]?.[periodNo++] ?? 14;
        return prev && prev.num !== undefined && prev.num !== null && !prev.src && !prev.step ? { num: prev.num } : { num: d };
      }
      if (prev && (prev.src || prev.step) && a !== 'condition') return prev;
      if (a === 'condition') {
        const c = s.slice(0, i).filter(x => this.isCondition(x));
        return c.length ? { step: c[c.length - 1 - (k === 0 ? Math.min(1, c.length - 1) : 0)].id } : {};
      }
      return k === 0 ? { src: 'close' } : { num: 0 };
    });
    s[i] = { ...old, op, args, out: b.outputs.length ? b.outputs[0] : undefined, plot: b.condition ? false : old.plot };
    this.set({ ...this.def(), steps: s });
  }

  pickArg(i: number, k: number, choice: string): void {
    const a: BArg = choice.startsWith('src:') ? { src: choice.slice(4) } : choice.startsWith('step:') ? { step: choice.slice(5) } : choice === 'num' ? { num: 0 } : {};
    this.setArg(i, k, a, true);
  }

  setArg(i: number, k: number, a: BArg, replace = false): void {
    const s = this.steps();
    const args = [...s[i].args];
    args[k] = replace ? a : { ...a };
    s[i] = { ...s[i], args };
    this.set({ ...this.def(), steps: s });
  }

  move(i: number, by: number): void {
    const s = this.steps();
    const j = i + by;
    if (j < 0 || j >= s.length) return;
    [s[i], s[j]] = [s[j], s[i]];
    this.set({ ...this.def(), steps: s });
  }

  duplicate(i: number): void {
    const s = this.steps();
    if (s.length >= 30) return;
    const names = new Set(s.map(x => x.name.toLowerCase()));
    let name = (s[i].name + ' copy').slice(0, 30);
    for (let n = 2; names.has(name.toLowerCase()); n++) name = (s[i].name.slice(0, 24) + ' copy ' + n);
    s.splice(i + 1, 0, { ...s[i], id: this.newId(), name, args: s[i].args.map(a => ({ ...a })) });
    this.set({ ...this.def(), steps: s });
  }

  /** Deleting a step another one uses is allowed after a warning; those steps then show what to fix. */
  deleteStep(i: number): void {
    const s = this.steps();
    const id = s[i].id;
    const users = s.filter(x => x.args.some(a => a.step === id)).map(x => '"' + x.name + '"');
    if (users.length && !confirm(`"${s[i].name}" is used by ${users.join(', ')}. Delete it anyway? Those steps will need a new input.`)) return;
    s.splice(i, 1);
    this.set({ ...this.def(), steps: s });
  }

  // ── Checking (instant, on this screen) and the server's answer ─────────

  /** Problems found here at once while typing; the server checks everything again. */
  private localErrors(i: number): string[] {
    const st = this.def().steps[i];
    const out: string[] = [];
    if (!st.name.trim()) out.push('Give the step a name.');
    else if (!wordAllowed(st.name)) out.push(WORD_MESSAGE);
    const b = this.block(st.op);
    if (!b) { out.push('Pick a block for this step.'); return out; }
    const pos = new Map(this.def().steps.map((x, j) => [x.id, j]));
    b.args.forEach((a, k) => {
      const v = st.args[k] || {};
      const label = this.argLabel(b, k).toLowerCase();
      if (a === 'period' || a === 'mult') { if (v.num === null || v.num === undefined || !isFinite(+v.num)) out.push(`Fill in the ${label}.`); return; }
      if (v.step) {
        const at = pos.get(v.step);
        if (v.step === st.id) out.push('This step uses itself.');
        else if (at === undefined) out.push('This step uses a step that was deleted. Pick another input.');
        else if (at > i) out.push(`This step uses step ${at + 1}, which comes after it. Move that step up first.`);
      } else if (!v.src && (v.num === undefined || v.num === null)) out.push(`Pick the ${label}.`);
      if (st.op === 'div' && k === 1 && v.num === 0 && !v.src && !v.step) out.push('Divide by zero is not allowed.');
    });
    return out;
  }

  errorsOf(i: number): string[] {
    const all = [...this.localErrors(i), ...(this.problems().steps[String(i)] || [])];
    return all.filter((e, j) => all.indexOf(e) === j);
  }

  generalErrors(): string[] { return this.problems().errors; }

  private hasLocalErrors(): boolean { return this.def().steps.some((_, i) => this.localErrors(i).length > 0); }

  // ── Plain English ──────────────────────────────────────────────────────

  private argText(a: BArg | undefined): string {
    if (!a) return '?';
    if (a.src) return this.srcLabel(a.src);
    if (a.step) { const s = this.def().steps.find(x => x.id === a.step); return s ? `"${s.name}"` : '(a deleted step)'; }
    return a.num === null || a.num === undefined ? '?' : String(a.num);
  }

  english(st: BStep): string {
    const a = (k: number) => this.argText(st.args[k]);
    const n = (k: number) => st.args[k]?.num ?? '?';
    const o = this.outLabel(st.out || '');
    const what: Record<string, () => string> = {
      sma: () => `SMA of ${a(0)} over ${n(1)} candles`, ema: () => `EMA of ${a(0)} over ${n(1)} candles`,
      rma: () => `Wilder's average of ${a(0)} over ${n(1)} candles`, wma: () => `Weighted average of ${a(0)} over ${n(1)} candles`,
      rsi: () => `RSI of ${a(0)} over ${n(1)} candles`,
      stochrsi: () => `Stoch RSI ${o} of ${a(0)} (RSI ${n(1)}, stoch ${n(2)}, smoothing ${n(3)} and ${n(4)})`,
      macd: () => `MACD ${o} of ${a(0)} (${n(1)}, ${n(2)}, ${n(3)})`, atr: () => `ATR over ${n(0)} candles`,
      bb: () => `Bollinger ${o} of ${a(0)} over ${n(1)} candles, width ${n(2)}`,
      highest: () => `Highest ${a(0)} of the last ${n(1)} candles`, lowest: () => `Lowest ${a(0)} of the last ${n(1)} candles`,
      change: () => `${a(0)} minus ${a(0)} ${n(1)} candles before`, roc: () => `Per cent change of ${a(0)} over ${n(1)} candles`,
      avgvol: () => `Average volume over ${n(0)} candles`,
      add: () => `${a(0)} + ${a(1)}`, sub: () => `${a(0)} − ${a(1)}`, mul: () => `${a(0)} × ${a(1)}`, div: () => `${a(0)} ÷ ${a(1)}`,
      abs: () => `Absolute value of ${a(0)}`, min: () => `The smaller of ${a(0)} and ${a(1)}`, max: () => `The larger of ${a(0)} and ${a(1)}`,
      gt: () => `${a(0)} is greater than ${a(1)}`, lt: () => `${a(0)} is less than ${a(1)}`,
      cross_above: () => `${a(0)} crosses above ${a(1)}`, cross_below: () => `${a(0)} crosses below ${a(1)}`,
      and: () => `${a(0)} and ${a(1)} are both met`, or: () => `${a(0)} or ${a(1)} is met`, not: () => `${a(0)} is not met`,
    };
    const body = what[st.op] ? what[st.op]() : 'no block picked yet';
    return `"${st.name || 'Step'}": ${body}.${st.plot && !this.isCondition(st) ? ' Drawn.' : ''}`;
  }

  // ── Preview ────────────────────────────────────────────────────────────

  schedulePreview(): void {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => this.preview(), 350);
  }

  private definition(): BDef {
    const d = this.def();
    return { display: d.display, levels: d.levels, steps: d.steps.map(s => ({ id: s.id, name: s.name.trim(), op: s.op, args: s.args, out: s.out, plot: s.plot, color: s.color })) };
  }

  private async preview(): Promise<void> {
    const id = ++this.req;
    try {
      const r = await firstValueFrom(this.api.post<any>(BASE + '/builder/preview', { definition: this.definition(), symbol: this.pSymbol, tf: this.pTf }));
      if (id !== this.req) return;
      const d = r.data;
      this.problems.set(d.problems || { steps: {}, errors: [] });
      if (!d.ok) { this.previewNote.set('Fix the steps marked ⚠ to see the preview.'); this.last.set({}); this.drawPreview(null); return; }
      // the last closed candle: a forming last candle is left out (its values are blank on purpose)
      const at = d.bars.length - (d.partial ? 2 : 1);
      const lastVals: Record<string, number | null> = {};
      for (const s of d.steps) lastVals[s.id] = at >= 0 && s.values[at] !== undefined ? s.values[at] : null;
      this.last.set(lastVals);
      this.previewNote.set(`${d.symbol} · ${d.timeframe} · last ${d.bars.length} candles${d.data_lag?.lag_days > 0 ? ' · delayed ' + d.data_lag.lag_days + ' days' : ''} · ${d.source}`);
      this.drawPreview(d);
    } catch (e: any) {
      if (id !== this.req) return;
      this.previewNote.set('⚠ ' + (e?.error?.message || 'The preview could not be loaded.'));
    }
  }

  private drawPreview(d: any): void {
    const chart = this.chart;
    if (!chart) return;
    for (const s of this.series) chart.removeSeries(s);
    this.series = [];
    while (chart.panes().length > 1) chart.removePane(chart.panes().length - 1);
    if (!d) return;
    const dark = this.theme.applied() === 'dark';
    const candles = chart.addSeries(CandlestickSeries, {
      upColor: 'rgba(0,0,0,0)', downColor: dark ? '#ef4444' : '#dc2626', borderUpColor: dark ? '#22c55e' : '#16a34a',
      borderDownColor: dark ? '#ef4444' : '#dc2626', wickUpColor: dark ? '#22c55e' : '#16a34a', wickDownColor: dark ? '#ef4444' : '#dc2626',
      priceLineVisible: false,
    }, 0);
    candles.setData(d.bars.map((b: any) => ({ time: b.t as UTCTimestamp, open: b.o, high: b.h, low: b.l, close: b.c })));
    this.series.push(candles);
    const pane = this.def().display === 'overlay' ? 0 : 1;
    let first = true;
    for (const st of d.definition.steps) {
      if (!st.plot) continue;
      const vals = d.steps.find((x: any) => x.id === st.id)?.values || [];
      const line = chart.addSeries(LineSeries, { color: st.color, lineWidth: 2, priceLineVisible: false, lastValueVisible: pane > 0, crosshairMarkerVisible: false }, pane);
      line.setData(d.bars.map((b: any, i: number) => vals[i] === null || vals[i] === undefined ? { time: b.t as UTCTimestamp } : { time: b.t as UTCTimestamp, value: vals[i] }));
      if (first) for (const lv of d.definition.levels) line.createPriceLine({ price: lv, color: '#94a3b8', lineWidth: 1, lineStyle: LineStyle.Dashed, axisLabelVisible: true, title: '' });
      first = false;
      this.series.push(line);
    }
    if (pane > 0 && chart.panes().length > 1) chart.panes().forEach((p, i) => p.setStretchFactor(i === 0 ? 3 : 2));
    chart.timeScale().fitContent();
  }

  private applyTheme(): void {
    const dark = this.theme.applied() === 'dark';
    this.chart?.applyOptions({
      layout: { background: { type: ColorType.Solid, color: dark ? '#0f172a' : '#ffffff' }, textColor: dark ? '#cbd5e1' : '#334155' },
      grid: { vertLines: { color: dark ? 'rgba(148,163,184,.10)' : 'rgba(100,116,139,.12)' }, horzLines: { color: dark ? 'rgba(148,163,184,.10)' : 'rgba(100,116,139,.12)' } },
    });
  }

  lastCond(st: BStep): number | null {
    if (!this.isCondition(st)) return null;
    const v = this.last()[st.id];
    return v === undefined ? null : v;
  }

  lastText(st: BStep): string {
    const v = this.last()[st.id];
    if (v === undefined) return '–';
    if (this.isCondition(st)) return v === 1 ? '✓ Condition met' : v === 0 ? '○ Condition not met' : '– not known yet';
    return v === null ? '– not known yet' : v.toLocaleString('en-IN', { maximumFractionDigits: 4 });
  }

  // ── Saving, loading, templates, files ─────────────────────────────────

  private loadSaved(): void {
    this.api.get<any>(BASE + '/builder').subscribe({ next: r => this.saved.set(r.data.items || []), error: () => this.saved.set([]) });
  }

  private open(name: string, d: BDef, id: number | null): void {
    this.name = name;
    this.loadedId.set(id);
    this.problems.set({ steps: {}, errors: [] });
    this.set(JSON.parse(JSON.stringify({ display: d.display === 'overlay' ? 'overlay' : 'pane', levels: d.levels || [], steps: d.steps || [] })));
  }

  load(id: number | null): void {
    const s = this.saved().find(x => x.id === id);
    if (!s) return;
    this.msg.set(null);
    this.open(s.name, s.definition, s.id);
  }

  useTemplate(key: string | null, tell = true): void {
    const t = this.templates().find(x => x.key === key);
    if (!t) return;
    this.open(t.name, t.definition, null);
    if (tell) this.msg.set(`✓ Template "${t.name}" opened. ${t.about} Press "Save as…" to keep your own copy.`);
  }

  newOne(): void {
    this.open('My indicator', { display: 'pane', levels: [], steps: [] }, null);
    this.addStep();
    this.msg.set(null);
  }

  private checkName(n: string): string | null {
    if (!n.trim()) return 'Give the indicator a name.';
    if (!wordAllowed(n)) return WORD_MESSAGE;
    return null;
  }

  private async send(method: 'post' | 'put', url: string, body: any, done: string): Promise<number | null> {
    try {
      const r: any = await firstValueFrom(method === 'post' ? this.api.post<any>(url, body) : this.api.put<any>(url, body));
      this.saved.set(r.data.list?.items || r.data.list || this.saved());
      this.msg.set('✓ ' + done);
      return r.data.id ?? null;
    } catch (e: any) {
      this.msg.set('⚠ ' + (e?.error?.message || 'Could not save.'));
      return null;
    }
  }

  async save(): Promise<void> {
    const id = this.loadedId();
    const bad = this.checkName(this.name);
    if (bad) { this.msg.set('⚠ ' + bad); return; }
    if (!id || this.hasLocalErrors()) { if (this.hasLocalErrors()) this.msg.set('⚠ Fix the steps marked ⚠ first.'); return; }
    await this.send('put', `${BASE}/builder/${id}`, { name: this.name.trim(), definition: this.definition() }, `"${this.name.trim()}" saved.`);
  }

  async saveAs(): Promise<void> {
    const n = prompt('Name of the new indicator', this.loadedId() ? this.name + ' copy' : this.name);
    if (n === null) return;
    const bad = this.checkName(n);
    if (bad) { this.msg.set('⚠ ' + bad); return; }
    if (this.hasLocalErrors()) { this.msg.set('⚠ Fix the steps marked ⚠ first.'); return; }
    const id = await this.send('post', `${BASE}/builder`, { name: n.trim(), definition: this.definition() }, `"${n.trim()}" saved. It is under "My indicators" in the chart's Indicators menu.`);
    if (id) { this.name = n.trim(); this.loadedId.set(id); }
  }

  /** A copy of what is open, as a new unsaved indicator (also for someone else's). */
  clone(): void {
    this.loadedId.set(null);
    this.name = (this.name + ' copy').slice(0, 40);
    this.msg.set('✓ This is now your own unsaved copy. Press "Save as…" to keep it.');
  }

  async remove(): Promise<void> {
    const id = this.loadedId();
    if (!id || !confirm(`Delete the indicator "${this.name}"? This cannot be undone. Charts that show it will drop it.`)) return;
    try {
      const r = await firstValueFrom(this.api.delete<any>(`${BASE}/builder/${id}`));
      this.saved.set(r.data.list?.items || []);
      this.msg.set(`✓ "${this.name}" deleted.`);
      this.newOne();
    } catch (e: any) { this.msg.set('⚠ ' + (e?.error?.message || 'Could not delete.')); }
  }

  async share(on: boolean): Promise<void> {
    const id = this.loadedId();
    if (!id) return;
    try {
      const r = await firstValueFrom(this.api.put<any>(`${BASE}/builder/${id}/share`, { shared: on }));
      this.saved.set(r.data.list?.items || []);
      this.msg.set(on ? '✓ Shared with everyone in your institute. They can use it and clone it, not change it.' : '✓ No longer shared.');
    } catch (e: any) { this.msg.set('⚠ ' + (e?.error?.message || 'Could not change sharing.')); this.loadSaved(); }
  }

  exportFile(): void {
    const body = JSON.stringify({ format: FILE_FORMAT, version: 1, name: this.name.trim(), definition: this.definition() }, null, 2);
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([body], { type: 'application/json' }));
    a.download = (this.name.trim() || 'indicator').replace(/[^\w.-]+/g, '-') + '.json';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }

  /**
   * Reads an exported file as data only (JSON.parse, never run), checks its shape here, then opens it
   * as a new unsaved indicator; the server checks every step before the preview or a save.
   */
  importFile(e: Event): void {
    const input = e.target as HTMLInputElement;
    const f = input.files?.[0];
    input.value = '';
    if (!f) return;
    if (f.size > MAX_FILE) { this.msg.set('⚠ The file is larger than 100 KB. An indicator file is much smaller: is it the right file?'); return; }
    const reader = new FileReader();
    reader.onload = () => {
      let data: any;
      try { data = JSON.parse(String(reader.result)); } catch { this.msg.set('⚠ The file is not an indicator file (it is not JSON).'); return; }
      if (!data || typeof data !== 'object' || data.format !== FILE_FORMAT) { this.msg.set('⚠ The file is not a TradeRakshak indicator file.'); return; }
      if (data.version !== 1) { this.msg.set(`⚠ The file is version ${data.version}; this app reads version 1.`); return; }
      const d = data.definition;
      if (!d || !Array.isArray(d.steps) || d.steps.length > 30 || (d.levels !== undefined && !Array.isArray(d.levels))) { this.msg.set('⚠ The file\'s steps could not be read.'); return; }
      const clean = (v: any) => typeof v === 'string' ? v.slice(0, 40) : '';
      const steps: BStep[] = d.steps.map((s: any) => ({
        id: clean(s?.id), name: clean(s?.name), op: clean(s?.op), out: s?.out ? clean(s.out) : undefined,
        plot: !!s?.plot, color: typeof s?.color === 'string' && /^#[0-9a-f]{6}$/i.test(s.color) ? s.color : '#2563eb',
        args: Array.isArray(s?.args) ? s.args.slice(0, 5).map((a: any) => a?.src ? { src: clean(a.src) } : a?.step ? { step: clean(a.step) } : { num: typeof a?.num === 'number' ? a.num : null }) : [],
      }));
      const levels = (d.levels || []).filter((x: any) => typeof x === 'number' && isFinite(x)).slice(0, 5);
      this.open(clean(data.name) || 'Imported indicator', { display: d.display === 'overlay' ? 'overlay' : 'pane', levels, steps }, null);
      this.msg.set(`✓ "${this.name}" read from the file and checked below. Press "Save as…" to keep it.`);
    };
    reader.onerror = () => this.msg.set('⚠ The file could not be read.');
    reader.readAsText(f);
  }
}
