import { Component, EventEmitter, Input, OnChanges, Output } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ruleTools } from './rule-module';

/**
 * The Scanner's rule tree: groups that read "Stock passes all / any N of the below filters", clauses that read as
 * a sentence of chips, and an editor that opens under a clause when a chip is tapped. It edits the shared
 * engine's rule format (tools/strategy-builder/src/core/rules.ts), so a scan saved here works unchanged as Chart
 * condition markers and in alerts. Nothing typed here is run as code: numbers are numbers, indicators come
 * from the engine's catalogue, and the server checks every rule again.
 */

export interface Tf { code: string; label: string; usable: boolean; note?: string; first?: string; last?: string; stocks?: number; kind?: string; source?: string; length_minutes?: number }
export interface Catalog { indicators: any[]; comparators: Array<{ id: string; label: string; needsRight2?: boolean }>; functions?: Array<{ id: string; label: string; help: string }> }

/** What every group and clause of one tree shares: the lists, the open editor, and how to report a change. */
export class TreeCtx {
  catalog: Catalog = { indicators: [], comparators: [] };
  tfs: Tf[] = [];
  isAdmin = false;
  maxDepth = 3;
  editing: string | null = null;
  collapsed = new Set<string>();
  problems = new Map<string, string[]>();
  segment: 'CASH' | 'FUTURES' = 'CASH';
  /**
   * How deep each group sits, by group id, filled in by the groups themselves as they render.
   *
   * <p>Dragging needs it: dropping a group into another decides the nesting of everything it
   * carries, and a group only knows its own depth, not the depth of the group it is dropped on.
   * Without this a three-deep tree could be dragged into itself and nest past {@link maxDepth}.
   */
  depths = new Map<string, number>();
  /** What is being dragged and where it came from, while a drag is in progress. */
  drag: { node: any; from: any } | null = null;
  changed: () => void = () => {};
  copied: (text: string) => void = () => {};
  text: (node: any) => string = () => '';
  /** Opens the debug panel: the filter or group tried on one stock. */
  debug: (node: any) => void = () => {};
}

/** An indicator operand written as formula text: EMA(20), MACD(12,26,9).average. */
export function formulaOf(cat: Catalog, op: any): string {
  if (!op) return 'Close';
  if (op.kind === 'value') return String(op.value ?? 0);
  if (op.kind === 'formula') return op.formula || 'Close';
  const d = cat.indicators.find(x => x.id === op.id);
  if (!d) return 'Close';
  const ps = (d.params || []).map((p: any) => op.params?.[p.key] ?? p.default);
  const out = d.outputs?.length > 1 && op.output && op.output !== d.outputs[0].key ? '.' + (op.output === 'signal' ? 'average' : op.output) : '';
  return d.id + (ps.length ? '(' + ps.join(',') + ')' : '') + out;
}

export const newId = (): string => Math.random().toString(36).slice(2, 14);

export function defaultParams(cat: Catalog, id: string): Record<string, number> {
  const d = cat.indicators.find(x => x.id === id);
  return d ? Object.fromEntries((d.params || []).map((p: any) => [p.key, p.default])) : {};
}

export function indicatorOp(cat: Catalog, id: string, output?: string): any {
  const d = cat.indicators.find(x => x.id === id);
  return { kind: 'indicator', id, output: output ?? d?.outputs?.[0]?.key, params: defaultParams(cat, id) };
}

export function newClause(cat: Catalog, tf: string): any {
  return { type: 'condition', id: newId(), left: indicatorOp(cat, 'CLOSE'), cmp: 'gt', right: { kind: 'value', value: 0 }, tf, candle: 'completed', offset: 0, enabled: true };
}

export const newGroupNode = (items: any[] = []): any => ({ type: 'group', id: newId(), op: 'AND', items, enabled: true });

/** A deep copy with fresh ids, for "duplicate". */
export function cloneNode(n: any): any {
  const c = JSON.parse(JSON.stringify(n));
  const fresh = (x: any) => { x.id = newId(); if (x.type === 'group') x.items.forEach(fresh); };
  fresh(c);
  return c;
}

/** "all", "any" or "mixed" (a rule saved with its own AND / OR connectors). */
export function groupMode(g: any): 'all' | 'any' | 'mixed' {
  const joins: string[] = (g.items || []).map((_: any, i: number) => (i === 0 ? g.op : g.joins?.[i] ?? g.op));
  if (joins.slice(1).some(j => j !== g.op)) return 'mixed';
  return g.op === 'OR' ? 'any' : 'all';
}

export function depthOf(g: any): number {
  return 1 + Math.max(0, ...(g.items || []).filter((x: any) => x.type === 'group').map(depthOf));
}

/** Is `target` this node or anything inside it? Dragging a group into its own inside would lose both. */
export function holds(node: any, target: any): boolean {
  if (node === target) return true;
  return node?.type === 'group' && (node.items || []).some((x: any) => holds(x, target));
}

/**
 * "any 3" of a group left with two filters becomes "any 2", and "any 1" is just "all".
 *
 * <p>Exported because a drag changes two groups at once - the one a filter left and the one it
 * joined - and only one of them is the component handling the drop.
 */
export function fixAtLeast(g: any): void {
  const n = (g.items || []).filter((x: any) => x.enabled).length;
  if (g.atLeast && g.atLeast > n) { if (n > 1) g.atLeast = n; else delete g.atLeast; }
}

/** Problems a person can fix in the clause itself, shown beside it. */
export function clauseProblems(c: any, ctx: TreeCtx): string[] {
  const out: string[] = [];
  const cmp = ctx.catalog.comparators.find(x => x.id === c.cmp);
  const sides = [['left', c.left], ['right', c.right], ...(c.cmp === 'between' ? [['second value', c.right2]] : [])] as Array<[string, any]>;
  for (const [name, op] of sides) {
    if (!op) { out.push(`Choose the ${name}.`); continue; }
    if (op.kind === 'formula') { const r = formulaCheck(op.formula); if (!r.ok) out.push(`Maths: ${r.error}`); }
    if (op.kind === 'value' && (op.value === null || op.value === undefined || !Number.isFinite(Number(op.value)))) out.push('Enter a number.');
    if (op.kind === 'indicator') {
      const d = ctx.catalog.indicators.find(x => x.id === op.id);
      if (!d) { out.push(`Choose an indicator for the ${name}.`); continue; }
      for (const p of d.params || []) {
        const v = op.params?.[p.key];
        if (v === null || v === undefined || !Number.isFinite(Number(v)) || v < p.min || v > p.max) out.push(`${d.short} ${p.label} must be between ${p.min} and ${p.max}.`);
      }
    }
  }
  if (c.left?.kind === 'value' && c.right?.kind === 'value') out.push('Both sides are numbers, so the answer never changes. Put an indicator on one side.');
  else if (c.right && JSON.stringify(c.left) === JSON.stringify(c.right) && cmp) {
    const always = ['eq', 'gte', 'lte'].includes(c.cmp) ? 'always met' : 'never met';
    out.push(`Both sides are the same, so this filter is ${always}.`);
  }
  const tf = ctx.tfs.find(t => t.code === c.tf);
  if (!tf) out.push(`The ${c.tf} timeframe is not known on this platform.`);
  else if (!tf.usable) out.push(`This filter needs ${tf.label} data, which is not available. It will not be judged.`);
  if (!Number.isInteger(c.offset) || c.offset < 0 || c.offset > 365) out.push('Candles ago must be between 0 and 365.');
  return out;
}

/** The safe formula parser's verdict; nothing typed is run as code. */
export function formulaCheck(text: string): { ok: boolean; error?: string; text?: string } {
  try { return ruleTools().checkFormula(text || ''); } catch { return { ok: true }; }
}

// ---------------------------------------------------------------------------- one side of a clause

@Component({
  selector: 'app-operand-editor',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    :host{display:block}
    .lbl{font-size:12px;color:var(--text-muted);margin-bottom:2px;display:block}
    .row{display:flex;flex-wrap:wrap;gap:6px;align-items:center}
    .seg{display:inline-flex;border:1px solid var(--border-strong);border-radius:8px;overflow:hidden}
    .seg button{min-height:36px;padding:4px 12px;font-size:13px;background:var(--surface);color:var(--text-2);border:0}
    .seg button.on{background:var(--primary);color:#fff}
    .list{max-height:180px;overflow:auto;border:1px solid var(--border);border-radius:8px;margin-top:4px;background:var(--surface)}
    .list button{display:block;width:100%;text-align:left;padding:7px 10px;font-size:13px;color:var(--text);background:none;border:0;border-bottom:1px solid var(--border)}
    .list button.on{background:var(--primary-soft);font-weight:700}
    .cat{font-size:11px;color:var(--text-muted);padding:4px 10px;text-transform:uppercase;letter-spacing:.04em}
    input.num{width:96px}
  `],
  template: `
    <span class="lbl">{{ label }}</span>
    <div class="seg mb-1" role="group" [attr.aria-label]="label + ': kind'">
      <button type="button" [class.on]="op?.kind === 'indicator'" (click)="toIndicator()" [attr.aria-pressed]="op?.kind === 'indicator'">Indicator</button>
      @if (allowNumber) { <button type="button" [class.on]="op?.kind === 'value'" (click)="toNumber()" [attr.aria-pressed]="op?.kind === 'value'">Number</button> }
      <button type="button" [class.on]="op?.kind === 'formula'" (click)="toMaths()" [attr.aria-pressed]="op?.kind === 'formula'" title="Wrap in maths: + - * /, brackets and functions">Maths</button>
    </div>
    @if (op?.kind === 'value') {
      <input class="input num" type="number" inputmode="decimal" [ngModel]="op.value" (ngModelChange)="op.value = $event === '' || $event === null ? null : +$event; changed.emit()" [attr.aria-label]="label + ' number'">
    } @else if (op?.kind === 'formula') {
      <input class="input" style="width:100%;font-family:ui-monospace,monospace" [ngModel]="op.formula" (ngModelChange)="op.formula = $event; changed.emit()" maxlength="300" [attr.aria-label]="label + ' maths'" placeholder="(Close - EMA(20)) / ATR(14)">
      @if (check(); as r) {
        @if (r.ok) { <div class="lbl mt-1">✓ Reads as {{ r.text }}</div> } @else { <div class="lbl mt-1" style="color:var(--warning-text,var(--tx-b45309, #b45309))">⚠ {{ r.error }}</div> }
      }
      <details class="mt-1"><summary class="lbl" style="cursor:pointer">Functions and how to name indicators</summary>
        <div class="lbl">Indicators by code with their numbers: Close, EMA(20), RSI(14), AVG_VOLUME(20), MACD(12,26,9).average. Use + - * / and brackets.</div>
        @for (fn of catalog.functions || []; track fn.id) { <div class="lbl"><b>{{ fn.label }}</b>: {{ fn.help }}</div> }
      </details>
      <div class="lbl mt-1">Checked by a safe parser on this screen and again on the server; it is never run as code.</div>
    } @else {
      <div class="row">
        <input class="input" style="flex:1;min-width:160px" [(ngModel)]="search" placeholder="Search indicators, e.g. RSI, EMA, Close" [attr.aria-label]="label + ': search indicators'">
        <b class="text-sm">{{ current()?.name || 'Choose one' }}</b>
      </div>
      <div class="list" role="listbox" [attr.aria-label]="label + ': indicators'">
        @for (g of groups(); track g.cat) {
          <div class="cat">{{ g.cat }}</div>
          @for (d of g.items; track d.id) {
            <button type="button" role="option" [class.on]="d.id === op?.id" [attr.aria-selected]="d.id === op?.id" (click)="pick(d)">{{ d.name }}@if (d.short !== d.name) { <span class="lbl" style="display:inline">· {{ d.short }}</span> }</button>
          }
        } @empty { <div class="cat">No indicator matches.</div> }
      </div>
      @if (current(); as d) {
        <div class="row mt-2">
          @for (p of d.params; track p.key) {
            <label class="text-sm">{{ p.label }}
              <input class="input num" type="number" [min]="p.min" [max]="p.max" [step]="p.step || 1" [ngModel]="op.params?.[p.key]" (ngModelChange)="setParam(p.key, $event)">
            </label>
          }
          @if (d.outputs?.length > 1) {
            <label class="text-sm">Line
              <select class="input" style="width:auto" [ngModel]="op.output" (ngModelChange)="op.output = $event; changed.emit()">
                @for (o of d.outputs; track o.key) { <option [value]="o.key">{{ o.label }}</option> }
              </select>
            </label>
          }
        </div>
      }
    }
    @if (allowTimeframe && op?.kind !== 'value') {
      <div class="row mt-2">
        <label class="text-sm">Read on
          <select class="input" style="width:auto" [ngModel]="op?.tf || ''" (ngModelChange)="setTf($event)" [attr.aria-label]="label + ': timeframe'">
            <option value="">Same as the filter{{ clauseTfLabel ? ' (' + clauseTfLabel + ')' : '' }}</option>
            @for (t of tfs; track t.code) { <option [value]="t.code" [disabled]="!t.usable">{{ t.label }}{{ t.usable ? '' : ' — ' + (t.note || 'No data loaded yet') }}</option> }
          </select>
        </label>
        <label class="text-sm">Candle
          <select class="input" style="width:auto" [ngModel]="op?.offset || 0" (ngModelChange)="setOffset($event)" [attr.aria-label]="label + ': candles ago'">
            @for (n of sideOffsets; track n) { <option [value]="n">{{ n === 0 ? 'Same candle as the filter' : n + ' ' + unitWord() + (n > 1 ? 's' : '') + ' ago' }}</option> }
          </select>
        </label>
      </div>
      <div class="lbl mt-1">Leave both alone to read this side on the filter's own candle.</div>
    }
  `,
})
export class OperandEditorComponent {
  @Input() op: any;
  @Input() label = 'Value';
  @Input() catalog: Catalog = { indicators: [], comparators: [] };
  @Input() allowNumber = true;
  /**
   * Whether this side may name its own timeframe. The specification writes a clause as
   * "[timeframe] indicator [operator] [Number | another [timeframe] indicator]", so the RIGHT sides
   * carry their own. The left side's timeframe is the clause's own "When" chip, so it is not offered
   * a second control for the same thing.
   */
  @Input() allowTimeframe = false;
  @Input() tfs: Tf[] = [];
  @Input() clauseTfLabel = '';
  /** The clause's timeframe code, which decides whether "ago" reads as weeks, days or bars. */
  @Input() clauseTf = '';
  @Output() opChange = new EventEmitter<any>();
  @Output() changed = new EventEmitter<void>();
  search = '';
  readonly sideOffsets = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 30, 50, 100, 200];

  /** Empty means "the clause's", and is stored as no field at all rather than as a copy of it. */
  setTf(code: string): void {
    if (!this.op) return;
    if (code) this.op.tf = code; else delete this.op.tf;
    this.changed.emit();
  }

  setOffset(n: any): void {
    if (!this.op) return;
    const v = Math.max(0, Math.min(200, Math.round(+n || 0)));
    if (v) this.op.offset = v; else delete this.op.offset;
    this.changed.emit();
  }

  /** The word for one candle of the timeframe this side is actually read on. */
  unitWord(): string {
    const tf = this.op?.tf || this.clauseTf;
    return tf === '1W' ? 'week' : tf === '1M' ? 'month' : tf === '1D' ? 'day' : 'candle';
  }

  current(): any { return this.op?.kind === 'indicator' ? this.catalog.indicators.find(x => x.id === this.op.id) : null; }

  groups(): Array<{ cat: string; items: any[] }> {
    const q = this.search.trim().toLowerCase();
    const hit = (d: any) => !q || [d.id, d.name, d.short].some((s: string) => String(s || '').toLowerCase().includes(q));
    const by = new Map<string, any[]>();
    for (const d of this.catalog.indicators) if (hit(d)) { const k = d.category || 'Other'; by.set(k, [...(by.get(k) || []), d]); }
    return [...by.entries()].map(([cat, items]) => ({ cat, items }));
  }

  pick(d: any): void { this.replace(indicatorOp(this.catalog, d.id)); }
  toNumber(): void { if (this.op?.kind !== 'value') this.replace({ kind: 'value', value: 0 }); }
  toIndicator(): void { if (this.op?.kind !== 'indicator') this.replace(indicatorOp(this.catalog, 'CLOSE')); }
  toMaths(): void { if (this.op?.kind !== 'formula') this.replace({ kind: 'formula', formula: formulaOf(this.catalog, this.op) }); }
  check(): { ok: boolean; error?: string; text?: string } | null { return this.op?.kind === 'formula' ? formulaCheck(this.op.formula) : null; }

  setParam(key: string, v: any): void {
    this.op.params = { ...(this.op.params || {}), [key]: v === '' || v === null ? null : +v };
    this.changed.emit();
  }

  private replace(next: any): void { this.op = next; this.opChange.emit(next); this.changed.emit(); }
}

// ---------------------------------------------------------------------------- a group and its clauses

@Component({
  selector: 'app-rule-group',
  standalone: true,
  imports: [CommonModule, FormsModule, OperandEditorComponent],
  styles: [`
    :host{display:block}
    .grip{min-width:34px;min-height:34px;border:1px solid transparent;border-radius:8px;background:none;color:var(--text-muted);font-size:15px;line-height:1;cursor:grab;user-select:none}
    .grip:hover,.grip:focus-visible{border-color:var(--border-strong);background:var(--surface-hover)}
    .dragging{opacity:.4}
    .over{box-shadow:inset 0 2px 0 var(--primary)}
    .grp{border-left:2px solid var(--border-strong);padding-left:8px;margin:4px 0}
    .grp.off{opacity:.55}
    .head{display:flex;flex-wrap:wrap;align-items:center;gap:4px 6px;font-size:13.5px;color:var(--text)}
    .head select{width:auto;min-height:34px;padding:2px 6px;font-size:13px}
    .arrow{min-width:32px;min-height:32px;border:0;background:none;color:var(--text-2);font-size:13px}
    .icons{display:inline-flex;flex-wrap:wrap;gap:2px;margin-left:2px}
    .ic{min-width:34px;min-height:34px;border:1px solid transparent;border-radius:8px;background:none;color:var(--text-2);font-size:14px;line-height:1}
    .ic:hover,.ic:focus-visible{border-color:var(--border-strong);background:var(--surface-hover)}
    .ic:disabled{opacity:.35}
    .ic.del{color:var(--danger-text,var(--danger))}
    .sw{display:inline-flex;align-items:center;gap:4px;font-size:12px;color:var(--text-muted);min-height:34px;padding:0 4px}
    .clause{padding:4px 0;border-bottom:1px dashed var(--border)}
    .clause.off .sent{opacity:.5;text-decoration:line-through}
    .sent{display:flex;flex-wrap:wrap;align-items:center;gap:4px}
    .chip{min-height:34px;border-radius:8px;padding:3px 9px;font-size:13.5px;border:1px solid;background:none;cursor:pointer;text-align:left}
    .chip small{font-size:10px;opacity:.75;margin-right:4px;text-transform:uppercase;letter-spacing:.03em}
    .c-tf{border-color:var(--bd-155e75, #155e75);color:var(--tx-67e8f9, #67e8f9);background:rgba(14,116,144,.08)}
    .c-ind{border-color:var(--border-strong);color:var(--text);background:var(--surface-raised);font-weight:600}
    .c-op{border-color:var(--bd-5b21b6, #5b21b6);color:var(--tx-c4b5fd, #c4b5fd);background:rgba(124,58,237,.08);font-weight:600}
    .c-val{border-color:var(--bd-92400e, #92400e);color:var(--tx-fcd34d, #fcd34d);background:rgba(180,83,9,.08);font-weight:700}
    .prob{font-size:12px;color:var(--warning-text,var(--tx-b45309, #b45309));margin:2px 0 0 2px}
    .editor{border:1px solid var(--border-strong);border-radius:10px;padding:10px;margin:6px 0;background:var(--surface)}
    .editor .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(220px,1fr));gap:10px}
    .lbl{font-size:12px;color:var(--text-muted);display:block;margin-bottom:2px}
    .add{display:flex;gap:6px;margin:6px 0 2px}
    .add button{min-height:36px;border:1px dashed var(--border-strong);border-radius:8px;padding:4px 12px;font-size:13px;background:none;color:var(--primary)}
    .add button:disabled{opacity:.4}
    .mixed{font-size:12px;color:var(--text-muted)}
  `],
  template: `
    <div class="grp" [class.off]="!group.enabled" role="group" [attr.aria-label]="'Group of ' + group.items.length + ' filters'">
      <div class="head">
        <button type="button" class="arrow" (click)="toggleCollapse()" [attr.aria-expanded]="!collapsed()" [attr.aria-label]="collapsed() ? 'Show filters' : 'Hide filters'">{{ collapsed() ? '▸' : '▾' }}</button>
        <span>Stock passes</span>
        <select class="input" [ngModel]="mode()" (ngModelChange)="setMode($event)" aria-label="All or any">
          <option value="all">all</option><option value="any">any</option>
          @if (mode() === 'mixed') { <option value="mixed" disabled>as written (and / or)</option> }
        </select>
        @if (mode() === 'any') {
          <select class="input" [ngModel]="group.atLeast || 1" (ngModelChange)="setAtLeast(+$event)" aria-label="How many filters must be met">
            @for (n of counts(); track n) { <option [value]="n">{{ n }}</option> }
          </select>
        }
        <span>of the below filters{{ root ? ' in' : '' }}</span>
        @if (root) {
          <select class="input" [ngModel]="ctx.segment" (ngModelChange)="setSegment($event)" aria-label="Segment">
            <option value="CASH">cash</option><option value="FUTURES">futures</option>
          </select><span>segment:</span>
        } @else { <span>:</span> }
        <span class="icons">
          <button type="button" class="ic" title="Copy as text" aria-label="Copy this group as text" (click)="ctx.copied(ctx.text(group))">⧉</button>
          <button type="button" class="ic" title="Debug: try this group on one stock" aria-label="Debug this group on one stock" (click)="ctx.debug(group)">🐞</button>
          @if (!root) {
            <span class="grip" title="Drag to change the order" aria-hidden="true">⠿</span>
            <button type="button" class="ic" title="Duplicate" aria-label="Duplicate this group" (click)="duplicate.emit()" [disabled]="!canAddGroup()">⊕</button>
            <button type="button" class="ic" title="Move up" aria-label="Move this group up" (click)="move.emit(-1)">↑</button>
            <button type="button" class="ic" title="Move down" aria-label="Move this group down" (click)="move.emit(1)">↓</button>
          }
          <label class="sw" [title]="group.enabled ? 'Switch the group off without deleting it' : 'Switch the group on'">
            <input type="checkbox" [ngModel]="group.enabled" (ngModelChange)="group.enabled = $event; ctx.changed()" [attr.aria-label]="'Group switched ' + (group.enabled ? 'on' : 'off')">{{ group.enabled ? 'On' : 'Off' }}
          </label>
          @if (!root) { <button type="button" class="ic del" title="Delete group" aria-label="Delete this group" (click)="remove.emit()">✕</button> }
        </span>
      </div>
      @if (mode() === 'mixed') { <div class="mixed">This group was saved with its own "and" / "or" between filters: {{ ctx.text(group) }}. Choose all or any to change it.</div> }

      @if (!collapsed()) {
        <!-- Dropping in the space below the rows appends. Same guard as a row, so a move this group
             cannot take shows the browser's "no drop" cursor rather than inviting it and refusing. -->
        <div class="items" (dragover)="allowDrop($event, group.items.length)" (drop)="dropAt(group.items.length)">
        @for (it of group.items; track it.id; let i = $index) {
          @if (it.type === 'group') {
            <app-rule-group draggable="true" [group]="it" [ctx]="ctx" [depth]="depth + 1"
              [class.dragging]="ctx.drag?.node === it" [class.over]="overAt === i"
              (dragstart)="startDrag($event, it)" (dragend)="endDrag()"
              (dragover)="allowDrop($event, i)" (dragleave)="overAt = null" (drop)="dropAt(i)"
              (remove)="removeAt(i)" (duplicate)="duplicateAt(i)" (move)="moveAt(i, $event)"></app-rule-group>
          } @else {
            <div class="clause" draggable="true" [class.off]="!it.enabled" [class.dragging]="ctx.drag?.node === it" [class.over]="overAt === i"
                 (dragstart)="startDrag($event, it)" (dragend)="endDrag()"
                 (dragover)="allowDrop($event, i)" (dragleave)="overAt = null" (drop)="dropAt(i)">
              <div class="sent">
                <button type="button" class="chip c-tf" (click)="edit(it)" [attr.aria-label]="'Timeframe ' + tfLabel(it.tf) + (it.offset ? ', ' + it.offset + ' candles ago' : '') + '. Edit filter'">
                  <small>When</small>{{ it.offset ? it.offset + ' ago · ' : '' }}{{ tfLabel(it.tf) }}</button>
                <button type="button" class="chip c-ind" (click)="edit(it)">{{ opText(it.left) }}</button>
                <button type="button" class="chip c-op" (click)="edit(it)">{{ cmpLabel(it.cmp) }}</button>
                @if (nBars(it.cmp)) {
                  <button type="button" class="chip c-val" (click)="edit(it)">{{ it.n ?? 3 }} candle{{ (it.n ?? 3) === 1 ? '' : 's' }} in a row</button>
                } @else {
                @if (sideWhen(it, it.right); as w) {
                  <button type="button" class="chip c-tf" (click)="edit(it)" [attr.aria-label]="'Right side read on ' + w + '. Edit filter'"><small>When</small>{{ w }}</button>
                }
                <button type="button" class="chip" [class.c-val]="it.right?.kind === 'value'" [class.c-ind]="it.right?.kind !== 'value'" (click)="edit(it)">
                  @if (it.right?.kind === 'value') { <small>Number</small> } {{ opText(it.right) }}</button>
                }
                @if (it.cmp === 'between') {
                  <span class="text-sm">and</span>
                  @if (sideWhen(it, it.right2); as w) {
                    <button type="button" class="chip c-tf" (click)="edit(it)" [attr.aria-label]="'Upper bound read on ' + w + '. Edit filter'"><small>When</small>{{ w }}</button>
                  }
                  <button type="button" class="chip" [class.c-val]="it.right2?.kind === 'value'" [class.c-ind]="it.right2?.kind !== 'value'" (click)="edit(it)">
                    @if (it.right2?.kind === 'value') { <small>Number</small> } {{ opText(it.right2) }}</button>
                }
                <span class="icons">
                  <span class="grip" title="Drag to change the order" aria-hidden="true">⠿</span>
                  <button type="button" class="ic" title="Edit" aria-label="Edit this filter" (click)="edit(it)">✎</button>
                  <button type="button" class="ic" title="Copy as text" aria-label="Copy this filter as text" (click)="ctx.copied(ctx.text(it))">⧉</button>
                  <button type="button" class="ic" title="Debug: try this filter on one stock" aria-label="Debug this filter on one stock" (click)="ctx.debug(it)">🐞</button>
                  <button type="button" class="ic" title="Duplicate" aria-label="Duplicate this filter" (click)="duplicateAt(i)">⊕</button>
                  <button type="button" class="ic" title="Move up" aria-label="Move this filter up" (click)="moveAt(i, -1)" [disabled]="i === 0">↑</button>
                  <button type="button" class="ic" title="Move down" aria-label="Move this filter down" (click)="moveAt(i, 1)" [disabled]="i === group.items.length - 1">↓</button>
                  <label class="sw" [title]="it.enabled ? 'Switch off without deleting' : 'Switch on'">
                    <input type="checkbox" [ngModel]="it.enabled" (ngModelChange)="it.enabled = $event; ctx.changed()" [attr.aria-label]="'Filter switched ' + (it.enabled ? 'on' : 'off')">{{ it.enabled ? 'On' : 'Off' }}
                  </label>
                  <button type="button" class="ic del" title="Delete" aria-label="Delete this filter" (click)="removeAt(i)">✕</button>
                </span>
              </div>
              @for (p of problemsOf(it); track p) { <div class="prob" role="note">⚠ {{ p }}</div> }
              @if (ctx.editing === it.id) {
                <div class="editor" role="region" aria-label="Edit filter">
                  <div class="grid">
                    <div>
                      <label class="lbl" [attr.for]="'tf-' + it.id">Timeframe</label>
                      <select class="input" [id]="'tf-' + it.id" [ngModel]="it.tf" (ngModelChange)="it.tf = $event; ctx.changed()">
                        @for (t of ctx.tfs; track t.code) { <option [value]="t.code" [disabled]="!t.usable">{{ t.label }}{{ t.usable ? '' : ' — ' + (t.note || 'No data loaded yet') }}</option> }
                      </select>
                      @if (tfOf(it.tf); as t) { @if (t.first) { <div class="lbl mt-1">Data {{ t.first }} to {{ t.last }} · {{ t.stocks }} stocks{{ t.kind === 'DERIVED' ? ' · built from ' + t.source : '' }}</div> } }
                      <label class="lbl mt-2" [attr.for]="'off-' + it.id">Candle</label>
                      <select class="input" [id]="'off-' + it.id" [ngModel]="it.offset" (ngModelChange)="it.offset = +$event; ctx.changed()">
                        @for (n of offsets; track n) { <option [value]="n">{{ n === 0 ? 'Latest closed candle' : n + ' candle' + (n > 1 ? 's' : '') + ' ago' }}</option> }
                      </select>
                    </div>
                    <app-operand-editor label="Left side" [op]="it.left" (opChange)="it.left = $event" [catalog]="ctx.catalog" [allowNumber]="false" (changed)="ctx.changed()"></app-operand-editor>
                    <div>
                      <label class="lbl" [attr.for]="'cmp-' + it.id">Operator</label>
                      <select class="input" [id]="'cmp-' + it.id" [ngModel]="it.cmp" (ngModelChange)="setCmp(it, $event)">
                        @for (c of ctx.catalog.comparators; track c.id) { <option [value]="c.id">{{ c.label }}</option> }
                      </select>
                    </div>
                    @if (nBars(it.cmp)) {
                      <div>
                        <label class="lbl" [attr.for]="'n-' + it.id">For how many candles in a row</label>
                        <input class="input" type="number" min="1" max="50" [id]="'n-' + it.id" [ngModel]="it.n ?? 3" (ngModelChange)="it.n = clampN($event); ctx.changed()">
                        <div class="lbl mt-1">1 means: higher (or lower) than one candle earlier.</div>
                      </div>
                    } @else {
                    <app-operand-editor [label]="it.cmp === 'between' ? 'From' : 'Right side'" [op]="it.right" (opChange)="it.right = $event" [catalog]="ctx.catalog"
                      [allowTimeframe]="true" [tfs]="ctx.tfs" [clauseTf]="it.tf" [clauseTfLabel]="tfLabel(it.tf)" (changed)="ctx.changed()"></app-operand-editor>
                    }
                    @if (it.cmp === 'between') {
                      <app-operand-editor label="To" [op]="it.right2" (opChange)="it.right2 = $event" [catalog]="ctx.catalog"
                        [allowTimeframe]="true" [tfs]="ctx.tfs" [clauseTf]="it.tf" [clauseTfLabel]="tfLabel(it.tf)" (changed)="ctx.changed()"></app-operand-editor>
                    }
                  </div>
                  <div class="add"><button type="button" (click)="ctx.editing = null">Done</button></div>
                </div>
              }
            </div>
          }
        } @empty { <div class="mixed" style="padding:6px 0">No filters yet. Add one below.</div> }
        </div>
        <div class="add">
          <button type="button" (click)="addClause()">+ Add filter</button>
          <button type="button" (click)="addGroup()" [disabled]="!canAddGroup()" [title]="canAddGroup() ? '' : 'Groups may be nested at most ' + ctx.maxDepth + ' deep.'">+ Add group</button>
        </div>
      }
    </div>
  `,
})
export class RuleGroupComponent implements OnChanges {
  @Input({ required: true }) group: any;
  @Input({ required: true }) ctx!: TreeCtx;
  @Input() depth = 1;
  @Input() root = false;
  @Output() remove = new EventEmitter<void>();
  @Output() duplicate = new EventEmitter<void>();
  @Output() move = new EventEmitter<number>();

  readonly offsets = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 30, 50, 100, 200, 365];

  /** Publishes this group's depth, so a drop onto it can tell how deep its contents would sit. */
  ngOnChanges(): void { this.ctx.depths.set(this.group.id, this.depth); }

  /**
   * What a side adds on its own, as the chip shows it: its timeframe when it differs from the
   * clause's, and its own candles back. Empty when the side just follows the clause, so the sentence
   * stays short for the ordinary case and only grows where it is really reading something else.
   */
  sideWhen(it: any, op: any): string {
    if (!op || op.kind === 'value') return '';
    const parts: string[] = [];
    if (op.tf && op.tf !== it.tf) parts.push(this.tfLabel(op.tf));
    if (op.offset > 0) {
      const tf = op.tf || it.tf;
      const unit = tf === '1W' ? 'week' : tf === '1M' ? 'month' : tf === '1D' ? 'day' : 'candle';
      parts.push(op.offset + ' ' + unit + (op.offset > 1 ? 's' : '') + ' ago');
    }
    return parts.join(' · ');
  }

  /** The row the pointer is over, so it can show where the drop would land. */
  overAt: number | null = null;

  startDrag(e: DragEvent, node: any): void {
    e.stopPropagation();                       // a nested group starts its own drag, not its parent's
    this.ctx.drag = { node, from: this.group };
    if (e.dataTransfer) e.dataTransfer.effectAllowed = 'move';
  }

  endDrag(): void { this.ctx.drag = null; this.overAt = null; }

  /**
   * Whether the thing being dragged may land here, asked on every dragover.
   *
   * <p>Two refusals, both of which would corrupt the tree rather than merely look wrong: a group
   * dropped inside itself takes its new parent with it and both leave the tree, and a group dropped
   * too deep nests past the limit the Add group button already enforces.
   */
  mayTake(node: any): boolean {
    if (!node) return false;
    if (node.type !== 'group') return true;
    if (holds(node, this.group)) return false;
    return this.depth + depthOf(node) <= this.ctx.maxDepth;
  }

  allowDrop(e: DragEvent, i: number): void {
    if (!this.mayTake(this.ctx.drag?.node)) return;   // no preventDefault: the browser shows "no drop"
    e.preventDefault();
    e.stopPropagation();
    this.overAt = i;
  }

  /**
   * The drop: a filter or group reordered inside this group, or moved in from another one.
   *
   * <p>{@code joins} is a parallel array - one entry per item - kept in step here as it is on every
   * other edit, or a group saved with its own "and" / "or" between filters would re-join them in
   * the wrong order. Both groups get their "any N" corrected, since a move changes how many filters
   * each one holds and only one of them is this component.
   */
  dropAt(to: number): void {
    const drag = this.ctx.drag;
    this.endDrag();
    if (!drag || !this.mayTake(drag.node)) return;

    const from = drag.from;
    const at = from.items.indexOf(drag.node);
    if (at < 0) return;

    if (from === this.group) {
      const target = Math.min(to > at ? to - 1 : to, this.group.items.length - 1);
      if (target === at || target < 0) return;
      const [moved] = this.group.items.splice(at, 1);
      this.group.items.splice(target, 0, moved);
      if (this.group.joins) {
        const [j] = this.group.joins.splice(at, 1);
        this.group.joins.splice(target, 0, j);
      }
      this.ctx.changed();
      return;
    }

    from.items.splice(at, 1);
    if (from.joins) from.joins.splice(at, 1);
    const target = Math.min(to, this.group.items.length);
    this.group.items.splice(target, 0, drag.node);
    if (this.group.joins) this.group.joins.splice(target, 0, this.group.joins[target - 1] ?? this.group.op);
    fixAtLeast(from);
    fixAtLeast(this.group);
    this.ctx.changed();
  }

  mode(): 'all' | 'any' | 'mixed' { return groupMode(this.group); }
  collapsed(): boolean { return this.ctx.collapsed.has(this.group.id); }
  toggleCollapse(): void { this.collapsed() ? this.ctx.collapsed.delete(this.group.id) : this.ctx.collapsed.add(this.group.id); }
  counts(): number[] { const n = Math.max(1, this.group.items.filter((x: any) => x.enabled).length); return Array.from({ length: n }, (_, i) => i + 1); }
  canAddGroup(): boolean { return this.depth < this.ctx.maxDepth; }

  setMode(m: string): void {
    delete this.group.joins;
    if (m === 'all') { this.group.op = 'AND'; delete this.group.atLeast; }
    else { this.group.op = 'OR'; delete this.group.atLeast; }
    this.ctx.changed();
  }

  setAtLeast(n: number): void {
    if (n > 1) this.group.atLeast = n; else delete this.group.atLeast;
    this.ctx.changed();
  }

  setSegment(s: 'CASH' | 'FUTURES'): void { this.ctx.segment = s; this.ctx.changed(); }

  setCmp(c: any, id: string): void {
    c.cmp = id;
    if (id === 'between' && !c.right2) c.right2 = { kind: 'value', value: 0 };
    if (id !== 'between') delete c.right2;
    if (this.nBars(id) && !c.n) c.n = 3;
    if (!this.nBars(id)) delete c.n;
    this.ctx.changed();
  }

  nBars(id: string): boolean { return id === 'increasing' || id === 'decreasing'; }
  clampN(v: any): number { const n = Math.round(Number(v)); return Number.isFinite(n) ? Math.min(50, Math.max(1, n)) : 3; }

  edit(c: any): void { this.ctx.editing = this.ctx.editing === c.id ? null : c.id; }

  /** A new filter on the timeframe of the one above it, or daily, or the shortest timeframe with data. */
  addClause(): void {
    const prev = [...this.group.items].reverse().find((x: any) => x.type === 'condition');
    const tf = prev?.tf ?? (this.ctx.tfs.find(t => t.code === '1D' && t.usable) ?? this.ctx.tfs.find(t => t.usable))?.code ?? '1D';
    const c = newClause(this.ctx.catalog, tf);
    this.insert(this.group.items.length, c);
    this.ctx.editing = c.id;
  }

  addGroup(): void {
    if (!this.canAddGroup()) return;
    const tf = (this.ctx.tfs.find(t => t.code === '1D' && t.usable) ?? this.ctx.tfs.find(t => t.usable))?.code ?? '1D';
    const c = newClause(this.ctx.catalog, tf);
    this.insert(this.group.items.length, newGroupNode([c]));
    this.ctx.editing = c.id;
  }

  removeAt(i: number): void {
    this.group.items.splice(i, 1);
    if (this.group.joins) this.group.joins.splice(i, 1);
    this.fixAtLeast();
    this.ctx.changed();
  }

  duplicateAt(i: number): void { this.insert(i + 1, cloneNode(this.group.items[i])); }

  moveAt(i: number, by: number): void {
    const j = i + by;
    if (j < 0 || j >= this.group.items.length) return;
    const items = this.group.items;
    [items[i], items[j]] = [items[j], items[i]];
    if (this.group.joins && i > 0 && j > 0) [this.group.joins[i], this.group.joins[j]] = [this.group.joins[j], this.group.joins[i]];
    this.ctx.changed();
  }

  private insert(at: number, node: any): void {
    this.group.items.splice(at, 0, node);
    if (this.group.joins) this.group.joins.splice(at, 0, this.group.joins[at - 1] ?? this.group.op);
    this.ctx.changed();
  }

  /** "any 3" of a group that drops to two filters becomes "any 2". */
  private fixAtLeast(): void { fixAtLeast(this.group); }

  tfOf(code: string): Tf | undefined { return this.ctx.tfs.find(t => t.code === code); }
  tfLabel(code: string): string { return this.tfOf(code)?.label ?? code; }
  cmpLabel(id: string): string { return this.ctx.catalog.comparators.find(c => c.id === id)?.label ?? id; }
  problemsOf(c: any): string[] { return [...clauseProblems(c, this.ctx), ...(this.ctx.problems.get(c.id) || [])]; }

  opText(op: any): string {
    if (!op) return '?';
    if (op.kind === 'value') return op.value === null || op.value === undefined ? '?' : String(op.value);
    if (op.kind === 'formula') return '[' + (op.formula || '?') + ']';
    const d = this.ctx.catalog.indicators.find(x => x.id === op.id);
    if (!d) return op.id || '?';
    const ps = (d.params || []).map((p: any) => op.params?.[p.key] ?? p.default);
    const out = d.outputs?.length > 1 ? ' ' + (d.outputs.find((o: any) => o.key === op.output)?.label ?? '') : '';
    return d.short + (ps.length ? `(${ps.join(',')})` : '') + out;
  }
}
