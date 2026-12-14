import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';

/* ── Model (mirrors backend ScanModel) ─────────────────────────────────── */
type Join = 'AND' | 'OR';
type Tf = 'D' | 'W' | 'M';

interface Expr {
  kind: 'price' | 'indicator' | 'number';
  timeframe: Tf;
  offset: number;
  field: string;
  indicator: string;
  params: Record<string, any>;
  value: number | null;
  multiplier: number;
}
interface Cond { type: 'condition'; join: Join; left: Expr; op: string; right: Expr; }
interface Grp { type: 'group'; join: Join; items: Array<Cond | Grp>; }

interface ParamDef { name: string; label: string; type: 'int' | 'source'; defaultValue: any; min: number; max: number; }
interface IndicatorDef { key: string; label: string; params: ParamDef[]; }

const OPS: Array<{ key: string; label: string }> = [
  { key: '>', label: '>' }, { key: '<', label: '<' }, { key: '>=', label: '>=' }, { key: '<=', label: '<=' },
  { key: '=', label: '=' }, { key: 'crosses_above', label: 'Crosses Above' }, { key: 'crosses_below', label: 'Crosses Below' }
];
const FIELDS = ['open', 'high', 'low', 'close', 'volume'];

@Component({
  selector: 'app-scanner-builder',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    :host { display:block; }
    .sb-head { display:flex; align-items:flex-start; justify-content:space-between; gap:12px; flex-wrap:wrap; margin-bottom:14px; }
    .sb-title { font-size:20px; font-weight:800; color:var(--text); }
    .sb-sub { font-size:12px; color:var(--text-muted); margin-top:2px; }
    .sb-link { font-size:12px; color:var(--primary); text-decoration:none; white-space:nowrap; }
    .sb-grid { display:grid; grid-template-columns: 250px minmax(0,1fr); gap:14px; align-items:start; }
    @media (max-width: 1100px) { .sb-grid { grid-template-columns: minmax(0,1fr); } }
    .sb-card { background:var(--card); border:1px solid var(--border); border-radius:var(--radius); padding:14px; }
    .sb-h { font-size:12px; font-weight:800; letter-spacing:.4px; text-transform:uppercase; color:var(--text-2); margin-bottom:8px; display:flex; justify-content:space-between; align-items:center; }
    .sb-saved { display:flex; flex-direction:column; gap:6px; max-height:520px; overflow:auto; }
    .sb-item { border:1px solid var(--border); border-radius:8px; padding:8px; background:var(--surface); cursor:pointer; }
    .sb-item.on { border-color:var(--primary); background:var(--primary-soft); }
    .sb-item-name { font-size:13px; font-weight:700; color:var(--text); }
    .sb-item-meta { font-size:10.5px; color:var(--text-muted); margin-top:2px; }
    .sb-item-txt { font-size:10.5px; color:var(--text-2); margin-top:4px; display:-webkit-box; -webkit-line-clamp:2; -webkit-box-orient:vertical; overflow:hidden; }
    .sb-item-acts { display:flex; gap:10px; margin-top:6px; }
    .sb-mini { font-size:11px; background:none; border:none; padding:0; color:var(--primary); cursor:pointer; }
    .sb-mini.danger { color:var(--danger); }
    .sb-top { display:flex; gap:10px; flex-wrap:wrap; align-items:flex-end; margin-bottom:12px; }
    .sb-fld { display:flex; flex-direction:column; gap:3px; }
    .sb-fld label { font-size:10.5px; color:var(--text-muted); font-weight:600; }
    .sb-in, .sb-sel { background:var(--surface); color:var(--text); border:1px solid var(--border-strong); border-radius:6px; padding:4px 5px; font-size:11.5px; }
    .sb-in:focus, .sb-sel:focus { outline:none; border-color:var(--primary); }
    .sb-num { width:62px; }
    .sb-off { width:46px; }
    .sb-rows { display:flex; flex-direction:column; gap:6px; }
    .sb-row { display:flex; align-items:center; gap:5px; flex-wrap:wrap; padding:5px; border:1px solid var(--border); border-radius:8px; background:var(--surface); }
    .sb-join { width:62px; font-weight:800; }
    .sb-join.or { color:var(--warning); }
    .sb-first { width:62px; font-size:11px; color:var(--text-faint); text-align:center; }
    .sb-expr { display:flex; align-items:center; gap:4px; flex-wrap:wrap; padding:4px 6px; border-radius:6px; background:var(--surface-sunken); border:1px solid var(--border); }
    .sb-x { font-size:11px; color:var(--text-muted); }
    .sb-op { font-weight:700; }
    .sb-del { margin-left:auto; background:none; border:1px solid var(--border); color:var(--danger); border-radius:6px; padding:3px 8px; cursor:pointer; font-size:11px; white-space:nowrap; }
    .sb-bracket { flex:1 1 100%; border:1px dashed var(--primary); border-radius:8px; padding:8px; background:var(--surface-raised); }
    .sb-bracket-h { display:flex; align-items:center; gap:8px; font-size:11px; color:var(--primary); font-weight:700; margin-bottom:6px; }
    .sb-adds { display:flex; gap:8px; margin-top:8px; flex-wrap:wrap; }
    .sb-text { margin-top:12px; padding:10px; border-radius:8px; background:var(--surface-sunken); border:1px solid var(--border); font-size:12.5px; line-height:1.55; color:var(--text); }
    .sb-text b { color:var(--warning); }
    .sb-actions { display:flex; gap:8px; flex-wrap:wrap; margin-top:12px; align-items:center; }
    .sb-err { margin-top:10px; padding:8px 10px; border-radius:8px; background:var(--danger-soft); color:var(--danger); font-size:12px; }
    .sb-ok { margin-top:10px; padding:8px 10px; border-radius:8px; background:var(--success-soft); color:var(--success); font-size:12px; }
    .sb-sum { font-size:11.5px; color:var(--text-muted); margin-bottom:8px; display:flex; gap:14px; flex-wrap:wrap; }
    .sb-sum strong { color:var(--text); }
    .sb-tbl-wrap { overflow-x:auto; border:1px solid var(--border); border-radius:8px; }
    table.sb-tbl { border-collapse:collapse; width:max-content; min-width:100%; font-size:12px; }
    .sb-tbl th { background:var(--table-head); color:var(--text-2); font-weight:700; text-align:right; padding:7px 10px; white-space:nowrap; cursor:pointer; user-select:none; position:sticky; top:0; }
    .sb-tbl th:first-child, .sb-tbl td:first-child { text-align:left; }
    .sb-tbl td { padding:6px 10px; border-top:1px solid var(--border); text-align:right; white-space:nowrap; color:var(--text); font-variant-numeric:tabular-nums; }
    .sb-tbl tr:hover td { background:var(--surface-hover); }
    .up { color:var(--success); } .dn { color:var(--danger); }
    .sb-empty { padding:28px; text-align:center; color:var(--text-muted); font-size:13px; }
    .sb-chk { display:flex; align-items:center; gap:5px; font-size:11.5px; color:var(--text-muted); }
  `],
  template: `
<div class="sb-head">
  <div>
    <div class="sb-title">Strategy Builder</div>
    <div class="sb-sub">Chartink-style scanner: each condition is [left] [operator] [right], on Daily, Weekly or Monthly candles.</div>
  </div>
  @if (access.can('strategy_tester.view')) { <a class="sb-link" routerLink="/strategy-builder/canvas">Backtest / old builder →</a> }
</div>

<div class="sb-grid">
  <!-- ── Saved strategies ─────────────────────────────────────────────── -->
  <div class="sb-card">
    <div class="sb-h"><span>My strategies</span><button class="sb-mini" (click)="newStrategy()">+ New</button></div>
    @if (saved().length === 0) { <div class="sb-item-meta">No saved strategies yet.</div> }
    <div class="sb-saved">
      @for (s of saved(); track s.id) {
        <div class="sb-item" [class.on]="s.id === strategyId" (click)="open(s.id)">
          <div class="sb-item-name">{{ s.name }}</div>
          <div class="sb-item-meta">{{ universeLabel(s.universe) }}
            @if (s.last_run_at) { · last run {{ s.last_run_at | date:'d MMM, HH:mm' }} · {{ s.last_match_count }} stocks }</div>
          <div class="sb-item-txt" [title]="s.readable">{{ s.readable }}</div>
          <label class="sb-chk" style="margin-top:5px" (click)="$event.stopPropagation()" title="Runs on every trading day at 3:15 PM. The stocks appear under Qualified Stocks, for you only. Up to 10 strategies.">
            <input type="checkbox" [checked]="s.track_daily" (change)="track(s, $any($event.target))"> Keep daily at 3:15 PM</label>
          @if (s.tracked_on) { <div class="sb-item-meta">{{ s.tracked_on }}: {{ s.tracked_status === 'FAILED' ? 'not kept. ' + s.tracked_note : s.tracked_count + (s.tracked_count === 1 ? ' stock' : ' stocks') + (s.tracked_status === 'LATE' ? ', after 3:30 PM' : '') }}</div> }
          <div class="sb-item-acts">
            <button class="sb-mini" (click)="open(s.id); $event.stopPropagation()">Edit</button>
            <button class="sb-mini" (click)="duplicate(s.id); $event.stopPropagation()">Duplicate</button>
            <button class="sb-mini danger" (click)="remove(s); $event.stopPropagation()">Delete</button>
          </div>
        </div>
      }
    </div>
    <div class="sb-h" style="margin-top:14px;"><span>Examples</span></div>
    <div class="sb-item-acts" style="flex-direction:column; gap:6px;">
      <button class="sb-mini" style="text-align:left" (click)="loadExample(1)">Bearish: below weekly &amp; daily EMAs, weak RSI/MACD, volume spike</button>
      <button class="sb-mini" style="text-align:left" (click)="loadExample(2)">Slow stochastic bullish crossover below 50</button>
      <button class="sb-mini" style="text-align:left" (click)="loadExample(3)"
              title="During the market the latest daily candle is still forming; run it after the close for a confirmed cross.">High volume fall with a Stoch RSI bearish cross above 80</button>
    </div>
  </div>

  <!-- ── Editor + results ─────────────────────────────────────────────── -->
  <div style="min-width:0;">
    <div class="sb-card">
      <div class="sb-top">
        <div class="sb-fld" style="flex:1 1 220px;">
          <label>Strategy name</label>
          <input class="sb-in" [(ngModel)]="name" placeholder="e.g. Bearish volume breakdown">
        </div>
        <div class="sb-fld">
          <label>Universe</label>
          <select class="sb-sel" [(ngModel)]="universe">
            @for (u of universes(); track u.key) {
              <option [value]="u.key">{{ u.label }}{{ u.stocks !== null && u.stocks !== undefined ? ' (' + u.stocks + ')' : '' }}</option>
            }
            <option value="WATCHLIST">My watchlist</option>
          </select>
        </div>
        @if (universe === 'WATCHLIST') {
          <div class="sb-fld">
            <label>Watchlist</label>
            <select class="sb-sel" [(ngModel)]="watchlistId">
              <option [ngValue]="null">Choose…</option>
              @for (w of watchlists(); track w.id) { <option [ngValue]="w.id">{{ w.name }} ({{ w.stocks }})</option> }
            </select>
          </div>
        }
      </div>

      <div class="sb-h"><span>Conditions</span><span style="font-weight:500; text-transform:none; letter-spacing:0; color:var(--text-faint)">AND binds before OR · use a bracket to group</span></div>
      <ng-container *ngTemplateOutlet="groupTpl; context: { $implicit: root, isRoot: true }"></ng-container>

      <div class="sb-text"><span style="color:var(--text-muted)">Reads as: </span><span [innerHTML]="readableHtml()"></span></div>

      <div class="sb-actions">
        <button class="btn-primary" (click)="runScan()" [disabled]="scanning()">{{ scanning() ? 'Scanning…' : 'Run Scan' }}</button>
        <button class="btn-secondary" (click)="save()" [disabled]="saving()">{{ strategyId ? 'Save changes' : 'Save strategy' }}</button>
        @if (strategyId) { <button class="btn-secondary" (click)="duplicate(strategyId)">Duplicate</button> }
        <label class="sb-chk"><input type="checkbox" [(ngModel)]="includeLive"> Include today's live candle (market hours)</label>
      </div>
      @if (errors().length) { <div class="sb-err">@for (e of errors(); track $index) { <div>{{ e }}</div> }</div> }
      @if (notice()) { <div class="sb-ok">{{ notice() }}</div> }
    </div>

    @if (result(); as r) {
      <div class="sb-card" style="margin-top:14px;">
        <div class="sb-h"><span>Results · {{ r.matched }} stock{{ r.matched === 1 ? '' : 's' }}</span></div>
        <div class="sb-sum">
          <span>As of <strong>{{ r.as_of || '—' }}</strong>@if (r.live_bars) { (live for {{ r.live_bars }}) }</span>
          <span>Universe <strong>{{ universeLabel(r.universe) }}</strong>: {{ r.universe_size }} stocks</span>
          <span>Scanned <strong>{{ r.evaluated }}</strong></span>
          @if (r.not_enough_history) { <span title="Too little history to compute an indicator; not counted as a match">Not enough history: <strong>{{ r.not_enough_history }}</strong></span> }
          @if (r.no_data) { <span>No candles: <strong>{{ r.no_data }}</strong></span> }
          <span>{{ (r.elapsed_ms / 1000) | number:'1.1-1' }} s</span>
        </div>
        @if (r.note) { <div class="sb-err" style="margin:0 0 8px;">{{ r.note }}</div> }
        @if (r.truncated) { <div class="sb-err" style="margin:0 0 8px;">Showing the first 2000 matches.</div> }
        @if (r.rows.length === 0) {
          <div class="sb-empty">No stock met every condition.</div>
        } @else {
          <div class="sb-tbl-wrap">
            <table class="sb-tbl">
              <thead><tr>
                <th (click)="sortBy('symbol')">Stock{{ arrow('symbol') }}</th>
                <th (click)="sortBy('close')">Close{{ arrow('close') }}</th>
                <th (click)="sortBy('change_pct')">% Change{{ arrow('change_pct') }}</th>
                <th (click)="sortBy('volume')">Volume{{ arrow('volume') }}</th>
                @for (c of valueCols(); track c.key) { <th (click)="sortBy(c.key)">{{ c.label }}{{ arrow(c.key) }}</th> }
              </tr></thead>
              <tbody>
                @for (row of sortedRows(); track row.symbol) {
                  <tr>
                    <td><strong>{{ row.symbol }}</strong></td>
                    <td>{{ row.close | number:'1.2-2' }}</td>
                    <td [class.up]="row.change_pct > 0" [class.dn]="row.change_pct < 0">{{ row.change_pct === null ? '—' : (row.change_pct > 0 ? '+' : '') + (row.change_pct | number:'1.2-2') + '%' }}</td>
                    <td>{{ fmtVol(row.volume) }}</td>
                    @for (c of valueCols(); track c.key) { <td>{{ fmtVal(row.values[c.key], c.label) }}</td> }
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      </div>
    }
  </div>
</div>

<!-- ── Recursive group ─────────────────────────────────────────────────── -->
<ng-template #groupTpl let-g let-isRoot="isRoot">
  <div class="sb-rows">
    @for (it of g.items; track it; let i = $index) {
      <div class="sb-row">
        @if (i === 0) { <span class="sb-first">{{ isRoot ? 'WHERE' : '' }}</span> }
        @else {
          <select class="sb-sel sb-join" [class.or]="it.join === 'OR'" [(ngModel)]="it.join">
            <option value="AND">AND</option><option value="OR">OR</option>
          </select>
        }
        @if (it.type === 'group') {
          <div class="sb-bracket">
            <div class="sb-bracket-h">( bracket
              <button class="sb-del" (click)="removeAt(g, i)">Delete bracket</button></div>
            <ng-container *ngTemplateOutlet="groupTpl; context: { $implicit: it, isRoot: false }"></ng-container>
            <div style="font-size:11px; color:var(--primary); font-weight:700; margin-top:4px;">)</div>
          </div>
        } @else {
          <ng-container *ngTemplateOutlet="exprTpl; context: { $implicit: it.left, side: 'left', c: it }"></ng-container>
          <select class="sb-sel sb-op" [(ngModel)]="it.op">
            @for (o of ops; track o.key) { <option [value]="o.key">{{ o.label }}</option> }
          </select>
          <ng-container *ngTemplateOutlet="exprTpl; context: { $implicit: it.right, side: 'right', c: it }"></ng-container>
          <button class="sb-del" title="Delete condition" (click)="removeAt(g, i)">✕</button>
        }
      </div>
    }
  </div>
  <div class="sb-adds">
    <button class="btn-secondary" style="padding:4px 10px; font-size:12px;" (click)="addCondition(g)">+ Add Condition</button>
    <button class="btn-secondary" style="padding:4px 10px; font-size:12px;" (click)="addBracket(g)">+ Add Bracket ( )</button>
  </div>
</ng-template>

<!-- ── One expression ──────────────────────────────────────────────────── -->
<ng-template #exprTpl let-e let-side="side">
  <div class="sb-expr">
    <select class="sb-sel" [ngModel]="e.kind" (ngModelChange)="setKind(e, $event)" title="Type">
      <option value="price">Price</option><option value="indicator">Indicator</option><option value="number">Number</option>
    </select>
    @if (e.kind === 'number') {
      <input class="sb-in sb-num" type="number" [(ngModel)]="e.value" placeholder="0">
    } @else {
      <select class="sb-sel" [(ngModel)]="e.timeframe" title="Timeframe">
        <option value="D">Daily</option><option value="W">Weekly</option><option value="M">Monthly</option>
      </select>
      @if (e.kind === 'price') {
        <select class="sb-sel" [(ngModel)]="e.field">
          @for (f of fields; track f) { <option [value]="f">{{ cap(f) }}</option> }
        </select>
      } @else {
        <select class="sb-sel" [ngModel]="e.indicator" (ngModelChange)="setIndicator(e, $event)">
          @for (d of indicators(); track d.key) { <option [value]="d.key">{{ d.label }}</option> }
        </select>
        @for (p of paramsOf(e.indicator); track p.name) {
          @if (p.type === 'source') {
            <select class="sb-sel" [(ngModel)]="e.params[p.name]" [title]="p.label">
              @for (f of fields; track f) { <option [value]="f">{{ cap(f) }}</option> }
            </select>
          } @else {
            <input class="sb-in sb-off" type="number" [min]="p.min" [max]="p.max" [(ngModel)]="e.params[p.name]" [title]="p.label" [placeholder]="p.label">
          }
        }
      }
      <span class="sb-x" title="Bars ago: 0 = latest">ago</span>
      <input class="sb-in sb-off" type="number" min="0" max="250" [(ngModel)]="e.offset" title="Offset: 0 = latest bar, 1 = one bar ago">
      <span class="sb-x">×</span>
      <input class="sb-in sb-off" type="number" step="0.1" min="0" [(ngModel)]="e.multiplier" title="Multiplier (1 = none)">
    }
  </div>
</ng-template>
  `
})
export class ScannerBuilderComponent implements OnInit {
  readonly ops = OPS;
  readonly fields = FIELDS;

  indicators = signal<IndicatorDef[]>([]);
  universes = signal<Array<{ key: string; label: string; stocks: number | null }>>([]);
  watchlists = signal<Array<{ id: number; name: string; stocks: number }>>([]);
  saved = signal<any[]>([]);

  strategyId: number | null = null;
  name = '';
  universe = 'ALL_CASH';
  watchlistId: number | null = null;
  includeLive = true;
  root: Grp = { type: 'group', join: 'AND', items: [] };

  scanning = signal(false);
  saving = signal(false);
  errors = signal<string[]>([]);
  notice = signal('');
  result = signal<any | null>(null);
  sortKey = signal<string>('change_pct');
  sortDir = signal<1 | -1>(-1);

  valueCols = computed(() => (this.result()?.columns || []) as Array<{ key: string; label: string }>);
  sortedRows = computed(() => {
    const r = this.result();
    if (!r) return [];
    const k = this.sortKey(), dir = this.sortDir();
    const val = (row: any) => k in row ? row[k] : row.values?.[k];
    return [...r.rows].sort((a: any, b: any) => {
      const x = val(a), y = val(b);
      if (x === null || x === undefined) return 1;
      if (y === null || y === undefined) return -1;
      return (typeof x === 'string' ? x.localeCompare(y) : x - y) * dir;
    });
  });

  constructor(public access: AccessService, private api: ApiService) {}

  ngOnInit(): void {
    this.api.get<any>('/scanner/catalogue').subscribe({
      next: r => {
        const d = r.data || r;
        this.indicators.set(d.indicators || []);
        this.universes.set(d.universes || []);
        this.watchlists.set(d.watchlists || []);
        if (this.root.items.length === 0) this.root.items.push(this.blankCondition());
      },
      error: () => this.errors.set(['Could not load the indicator list.'])
    });
    this.loadSaved();
  }

  /* ── tree editing ──────────────────────────────────────────────────── */

  private priceExpr(field = 'close'): Expr {
    return { kind: 'price', timeframe: 'D', offset: 0, field, indicator: 'SMA', params: {}, value: null, multiplier: 1 };
  }
  private numberExpr(v: number | null = null): Expr {
    return { kind: 'number', timeframe: 'D', offset: 0, field: 'close', indicator: 'SMA', params: {}, value: v, multiplier: 1 };
  }
  private indExpr(key: string, params: Record<string, any> = {}, tf: Tf = 'D', offset = 0, mult = 1): Expr {
    return { kind: 'indicator', timeframe: tf, offset, field: 'close', indicator: key,
             params: { ...this.defaults(key), ...params }, value: null, multiplier: mult };
  }
  private blankCondition(join: Join = 'AND'): Cond {
    return { type: 'condition', join, left: this.priceExpr(), op: '>', right: this.numberExpr() };
  }

  defaults(key: string): Record<string, any> {
    const out: Record<string, any> = {};
    for (const p of this.paramsOf(key)) out[p.name] = p.defaultValue;
    return out;
  }
  paramsOf(key: string): ParamDef[] {
    return this.indicators().find(d => d.key === key)?.params || [];
  }

  setKind(e: Expr, kind: Expr['kind']) {
    e.kind = kind;
    if (kind === 'indicator') {
      if (!this.paramsOf(e.indicator).length) e.indicator = this.indicators()[0]?.key || 'SMA';
      e.params = this.defaults(e.indicator);
    }
    if (kind === 'number') { e.offset = 0; e.multiplier = 1; }
  }
  setIndicator(e: Expr, key: string) {
    e.indicator = key;
    e.params = this.defaults(key);
  }

  addCondition(g: Grp) { g.items.push(this.blankCondition('AND')); }
  addBracket(g: Grp) { g.items.push({ type: 'group', join: 'AND', items: [this.blankCondition()] }); }
  removeAt(g: Grp, i: number) { g.items.splice(i, 1); }

  /* ── readable text (same wording as the server) ────────────────────── */

  /** A method, not a signal: ngModel edits the tree in place, so it is re-read on each check. */
  readableHtml(): string {
    const t = this.describeItems(this.root.items);
    return t ? this.esc(t).replace(/ (AND|OR) /g, ' <b>$1</b> ') : '<i>Add a condition.</i>';
  }
  private esc(s: string) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
  private describeItems(items: Array<Cond | Grp>): string {
    return items.map((n, i) => (i > 0 ? ' ' + n.join + ' ' : '')
      + (n.type === 'group' ? '(' + this.describeItems(n.items) + ')'
         : this.label(n.left) + ' ' + (OPS.find(o => o.key === n.op)?.label || n.op) + ' ' + this.label(n.right))).join('');
  }
  label(e: Expr, withMult = true): string {
    if (e.kind === 'number') return e.value === null || e.value === undefined || (e.value as any) === '' ? '?' : String(e.value);
    const tf = e.timeframe === 'W' ? 'Weekly' : e.timeframe === 'M' ? 'Monthly' : 'Daily';
    const unit = e.timeframe === 'W' ? 'week' : e.timeframe === 'M' ? 'month' : 'day';
    const off = Number(e.offset) || 0;
    let s = (off > 0 ? `${off} ${unit}${off === 1 ? '' : 's'} ago ` : '') + tf + ' ';
    if (e.kind === 'price') s += this.cap(e.field);
    else {
      const d = this.indicators().find(x => x.key === e.indicator);
      const p = e.params || {};
      const lbl = d?.label || e.indicator;
      switch (e.indicator) {
        case 'SMA': case 'EMA': s += `${lbl}(${this.cap(p['source'] || 'close')},${p['period']})`; break;
        case 'RSI': s += `RSI(${p['period']})`; break;
        case 'MACD_LINE': case 'MACD_SIGNAL': case 'MACD_HIST': s += `${lbl}(${p['slow']},${p['fast']},${p['signal']})`; break;
        case 'STOCH_RSI_K': case 'STOCH_RSI_D': s += `${lbl}(${p['rsi']},${p['period']},${p['k']},${p['d']})`; break;
        default: s += `${lbl}(${p['period']},${p['smoothing']})`;
      }
    }
    const m = Number(e.multiplier);
    if (withMult && m && m !== 1) s += ` × ${m}`;
    return s;
  }
  cap(s: string) { return s ? s.charAt(0).toUpperCase() + s.slice(1) : ''; }

  /* ── payload ───────────────────────────────────────────────────────── */

  private payloadExpr(e: Expr): any {
    if (e.kind === 'number') return { kind: 'number', value: e.value === null ? null : Number(e.value) };
    const base: any = { kind: e.kind, timeframe: e.timeframe, offset: Math.max(0, Math.floor(Number(e.offset) || 0)),
                        multiplier: Number(e.multiplier) || 1 };
    if (e.kind === 'price') base.field = e.field;
    else { base.indicator = e.indicator; base.params = { ...e.params }; }
    return base;
  }
  private payloadGroup(g: Grp): any {
    return { type: 'group', join: g.join, items: g.items.map(n => n.type === 'group'
      ? { ...this.payloadGroup(n), join: n.join }
      : { type: 'condition', join: n.join, left: this.payloadExpr(n.left), op: n.op, right: this.payloadExpr(n.right) }) };
  }
  private fromPayloadGroup(p: any): Grp {
    return { type: 'group', join: p?.join === 'OR' ? 'OR' : 'AND', items: (p?.items || []).map((n: any) => n.type === 'group'
      ? this.fromPayloadGroup(n)
      : { type: 'condition', join: n.join === 'OR' ? 'OR' : 'AND', left: this.fromPayloadExpr(n.left), op: n.op, right: this.fromPayloadExpr(n.right) }) };
  }
  private fromPayloadExpr(p: any): Expr {
    if (!p || p.kind === 'number') return this.numberExpr(p?.value ?? null);
    if (p.kind === 'price') return { ...this.priceExpr(p.field || 'close'), timeframe: p.timeframe || 'D', offset: p.offset || 0, multiplier: p.multiplier || 1 };
    return this.indExpr(p.indicator, p.params || {}, p.timeframe || 'D', p.offset || 0, p.multiplier || 1);
  }

  /* ── server calls ──────────────────────────────────────────────────── */

  private errorsOf(err: any): string[] {
    const d = err?.error?.data?.errors;
    if (Array.isArray(d) && d.length) return d;
    return [err?.error?.message || 'Request failed.'];
  }

  runScan() {
    this.errors.set([]); this.notice.set('');
    this.scanning.set(true);
    this.api.post<any>('/scanner/scan', {
      definition: this.payloadGroup(this.root), universe: this.universe,
      watchlist_id: this.universe === 'WATCHLIST' ? this.watchlistId : null, include_live: this.includeLive
    }).subscribe({
      next: r => {
        this.scanning.set(false);
        this.result.set(r.data || r);
        if (this.strategyId) this.loadSaved();
      },
      error: e => { this.scanning.set(false); this.errors.set(this.errorsOf(e)); }
    });
  }

  save() {
    this.errors.set([]); this.notice.set('');
    this.saving.set(true);
    const body = { name: this.name, universe: this.universe, watchlist_id: this.universe === 'WATCHLIST' ? this.watchlistId : null,
                   definition: this.payloadGroup(this.root) };
    const req = this.strategyId ? this.api.put<any>('/scanner/strategies/' + this.strategyId, body)
                                : this.api.post<any>('/scanner/strategies', body);
    req.subscribe({
      next: r => {
        this.saving.set(false);
        const s = r.data || r;
        this.strategyId = s.id;
        this.notice.set('Saved "' + s.name + '".');
        this.loadSaved();
      },
      error: e => { this.saving.set(false); this.errors.set(this.errorsOf(e)); }
    });
  }

  loadSaved() {
    this.api.get<any>('/scanner/strategies').subscribe({ next: r => this.saved.set(r.data || r || []) });
  }

  open(id: number) {
    this.errors.set([]); this.notice.set('');
    this.api.get<any>('/scanner/strategies/' + id).subscribe({
      next: r => {
        const s = r.data || r;
        this.strategyId = s.id;
        this.name = s.name;
        this.universe = s.universe || 'ALL_CASH';
        this.watchlistId = s.watchlist_id ?? null;
        this.root = this.fromPayloadGroup(s.definition);
        this.result.set(null);
      },
      error: e => this.errors.set(this.errorsOf(e))
    });
  }

  duplicate(id: number) {
    this.api.post<any>(`/scanner/strategies/${id}/duplicate`, {}).subscribe({
      next: r => { const s = r.data || r; this.loadSaved(); this.open(s.id); this.notice.set('Duplicated as "' + s.name + '".'); },
      error: e => this.errors.set(this.errorsOf(e))
    });
  }

  track(s: any, box: HTMLInputElement) {
    this.errors.set([]); this.notice.set('');
    this.api.put<any>(`/scanner/strategies/${s.id}/track`, { on: box.checked }).subscribe({
      next: () => { this.notice.set(box.checked ? `"${s.name}" will be kept every trading day at 3:15 PM.` : `"${s.name}" is no longer kept daily.`); this.loadSaved(); },
      error: e => { box.checked = s.track_daily; this.errors.set(this.errorsOf(e)); }
    });
  }

  remove(s: any) {
    if (!confirm(`Delete the strategy "${s.name}"? This cannot be undone. Days already kept under Qualified Stocks stay.`)) return;
    this.api.delete<any>('/scanner/strategies/' + s.id).subscribe({
      next: () => { if (this.strategyId === s.id) this.newStrategy(); this.loadSaved(); },
      error: e => this.errors.set(this.errorsOf(e))
    });
  }

  newStrategy() {
    this.strategyId = null;
    this.name = '';
    this.universe = 'ALL_CASH';
    this.watchlistId = null;
    this.root = { type: 'group', join: 'AND', items: [this.blankCondition()] };
    this.result.set(null);
    this.errors.set([]); this.notice.set('');
  }

  loadExample(n: 1 | 2 | 3) {
    this.newStrategy();
    const macd = { slow: 26, fast: 12, signal: 9 }, st = { period: 14, smoothing: 3 };
    const c = (left: Expr, op: string, right: Expr): Cond => ({ type: 'condition', join: 'AND', left, op, right });
    if (n === 1) {
      this.name = 'Bearish: below EMAs with volume';
      this.root.items = [
        c({ ...this.priceExpr(), timeframe: 'W' }, '<', this.indExpr('EMA', { source: 'close', period: 20 }, 'W')),
        c(this.priceExpr(), '<', this.indExpr('EMA', { source: 'close', period: 20 })),
        c(this.priceExpr(), '<', this.indExpr('EMA', { source: 'close', period: 50 })),
        c(this.indExpr('RSI', { period: 14 }), '<', this.numberExpr(40)),
        c(this.indExpr('RSI', { period: 14 }), '>', this.numberExpr(20)),
        c(this.indExpr('MACD_LINE', macd), '<', this.indExpr('MACD_SIGNAL', macd)),
        c(this.indExpr('MACD_HIST', macd), '<', this.numberExpr(0)),
        c(this.priceExpr('volume'), '>', this.indExpr('SMA', { source: 'volume', period: 20 }, 'D', 0, 1.5)),
        c(this.priceExpr(), '>', this.numberExpr(100))
      ];
    } else if (n === 3) {
      const sr = { rsi: 14, period: 28, k: 3, d: 3 };
      this.name = 'F&O volume sell with Stoch RSI';
      this.universe = 'FNO';
      this.root.items = [
        // "1 day ago" leaves the latest day out of its own 20-day average.
        c(this.priceExpr('volume'), '>', this.indExpr('SMA', { source: 'volume', period: 20 }, 'D', 1)),
        c(this.priceExpr('volume'), '>', { ...this.priceExpr('volume'), offset: 1 }),
        c(this.priceExpr(), '<', { ...this.priceExpr(), offset: 1 }),
        c(this.indExpr('STOCH_RSI_K', sr), 'crosses_below', this.indExpr('STOCH_RSI_D', sr)),
        c(this.indExpr('STOCH_RSI_K', sr), '>', this.numberExpr(80)),
        c(this.indExpr('STOCH_RSI_D', sr), '>', this.numberExpr(80))
      ];
    } else {
      this.name = 'Slow stochastic crossover below 50';
      this.root.items = [
        c(this.indExpr('STOCH_K', st), '>', this.indExpr('STOCH_D', st)),
        c(this.indExpr('STOCH_K', st, 'D', 1), '<=', this.indExpr('STOCH_D', st, 'D', 1)),
        c(this.indExpr('STOCH_K', st), '<', this.numberExpr(50)),
        c(this.priceExpr(), '>', this.numberExpr(20)),
        c(this.priceExpr(), '<', this.numberExpr(300))
      ];
    }
  }

  /* ── results ───────────────────────────────────────────────────────── */

  sortBy(k: string) {
    if (this.sortKey() === k) this.sortDir.set(this.sortDir() === 1 ? -1 : 1);
    else { this.sortKey.set(k); this.sortDir.set(k === 'symbol' ? 1 : -1); }
  }
  arrow(k: string) { return this.sortKey() === k ? (this.sortDir() === 1 ? ' ▲' : ' ▼') : ''; }

  universeLabel(k: string): string {
    if (k === 'WATCHLIST') return 'Watchlist';
    return this.universes().find(u => u.key === k)?.label || k;
  }
  fmtVol(v: number | null) {
    return v === null || v === undefined ? '—' : Math.round(v).toLocaleString('en-IN');
  }
  fmtVal(v: number | null, label: string) {
    if (v === null || v === undefined) return '—';
    if (/Volume/.test(label) && !/RSI|Stoch|MACD/.test(label)) return Math.round(v).toLocaleString('en-IN');
    return v.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  }
}
