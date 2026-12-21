import { Component, ElementRef, OnDestroy, AfterViewInit, ViewChild, effect, inject, signal, computed, HostListener } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { firstValueFrom, Subscription } from 'rxjs';
import {
  createChart, CandlestickSeries, BarSeries, LineSeries, AreaSeries, HistogramSeries, ColorType, CrosshairMode, PriceScaleMode,
  IChartApi, ISeriesApi, SeriesType, UTCTimestamp, MouseEventParams, LogicalRange, LineStyle,
} from 'lightweight-charts';
import { ApiService } from '../../core/services/api.service';
import { ThemeService } from '../../core/services/theme.service';
import { AccessService } from '../../core/services/access.service';
import { LivePriceService } from '../../core/services/live-price.service';
import { CHART_SCAN_KEY, RuleBuilderComponent, RuleResult, RuleWorker, engineTf, loadRuleModule, ruleTools } from '../rules/rule-module';
import { DRAW_COLOURS, DRAW_TOOLS, DrawType, Drawing, DrawPoint, FIB_EXT_LEVELS, FIB_LEVELS, IND_COLOURS, PANE_LEVELS, WORD_MESSAGE, indKey, logicalOf, timeOfLogical, wordAllowed } from './chart-tools';

/** One bar as the server sends it: t = IST wall-clock seconds, shown on the chart as they are. */
interface Bar { t: number; o: number; h: number; l: number; c: number; v: number; }
type ChartType = 'candles' | 'bar' | 'line' | 'area' | 'heikin';
interface Sym { symbol: string; name: string; exchange?: string; }
/** One watchlist row: last price and change against the previous close, null when not stored (never filled in). */
interface WatchItem {
  symbol: string; name: string | null; exchange?: string | null; available: boolean;
  last?: number | null; change?: number | null; change_pct?: number | null; volume?: number | null;
  as_of?: string | null; in_progress?: boolean; quote_status?: string;
}
/** An indicator the server offers: kind, label, the pane it is drawn in and its default numbers. */
interface IndKind { kind: string; label: string; pane: string; defaults: number[]; lines: string[]; }
/** One indicator's values from the server, aligned with the times in {@code t}. */
interface IndSeries { key: string; kind: string; label: string; pane: string; lines: Record<string, (number | null)[]>; }
/** A marker rule (phase 4) and how its marks look. */
interface MarkStyle { shape: string; position: string; color: string; size: string; label: string; }
interface MarkRule { id: number; name: string; step: string; style: MarkStyle; definition: any; conditions: { id: string; name: string }[]; }
interface MarkForm { id: number | null; name: string; source: string; definition: any; step: string; style: MarkStyle; }
/** A condition marker (V126): its rule, how it looks, and whether it is on the chart. */
interface CmStyle { shape: string; position: string; colour: string; size: string; label: string; mark: string; }
interface Cm { id: number; owner_id: number; owner_name?: string; name: string; definition: any; strategy_id: number | null; ignored_clauses: string[]; style: CmStyle; order: number; active: boolean; shared: string; read_only: boolean; alert: any; }
interface CmForm { id: number | null; name: string; source: 'own' | 'saved'; definition: any; pick: string; ignored: string[]; style: CmStyle; active: boolean; }
/** One mark on the chart, ready to draw. */
interface Mark { key: string; t: number; d: string; fill: string; stroke: string; x: number; y: number; label: string; lx: number; ly: number; tip: string[]; line?: boolean; }
/** An indicator on the chart with the user's own colour, line width and whether it is hidden. */
interface IndItem { key: string; color?: string; width: number; hidden: boolean; }
/** A saved builder indicator ("My indicators"). */
interface MyInd { id: number; key: string; name: string; mine: boolean; shared: boolean; owner_name: string | null; }
interface Layout { id: number; name: string; settings: { symbol?: string; tf: string; type: ChartType; log: boolean; indicators: (IndItem | string)[]; drawings?: Drawing[] }; }
/** A drawing as placed on screen: pixel positions inside the price pane. */
interface Shape { kind: 'line' | 'rect' | 'text' | 'label'; x1: number; y1: number; x2: number; y2: number; color: string; text?: string; preview?: boolean; di: number; dashed?: boolean; }
const PANE_PX = 120;

const BASE = '/chart';
const LAST_KEY = 'tr_chart_last';
const PAGE = 2000;
/** Seconds in one bar of each intraday timeframe: the server counts these buckets from 09:15. */
const STEP_SECONDS: Record<string, number> = { '1m': 60, '5m': 300, '15m': 900, '1H': 3600 };
/** The most candles kept in the browser while jumping back with the range buttons or the date picker. */
const KEEP_MAX = 30000;
const DAY = 86400;

/**
 * The Chart screen. Phase 1: symbol search, watchlist, timeframes, chart types, volume, crosshair
 * read-out, log scale, ranges, a date picker, full screen, theme and image download. Phase 2:
 * indicators (values from the server's shared formula module, never computed here), drawing tools
 * and saved layouts. Prices come only from the server's chart data provider, which also applies the
 * data lag; this screen computes no cut-off of its own. Older candles are fetched as the chart is
 * scrolled back.
 */
@Component({
  selector: 'app-chart',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink, RuleBuilderComponent],
  styles: [`
    :host{display:block}
    .bar{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
    .muted{color:var(--text-muted);font-size:12.5px}
    .ib{border:1px solid var(--border-strong);border-radius:6px;padding:4px 9px;font-size:12.5px;background:var(--surface-raised);color:var(--text-2);white-space:nowrap}
    .ib:disabled{opacity:.4}
    .ib.on{background:var(--primary);border-color:var(--primary);color:#fff}
    .seg{display:inline-flex;border:1px solid var(--border-strong);border-radius:7px;overflow:hidden;flex-wrap:wrap}
    .seg button{padding:4px 9px;font-size:12.5px;font-weight:700;background:var(--surface-raised);color:var(--text-2)}
    .seg button+button{border-left:1px solid var(--border)}
    .seg button.on{background:var(--primary);color:#fff}
    .layout{display:grid;grid-template-columns:minmax(0,1fr) 230px;gap:14px}
    @media (max-width: 900px){ .layout{grid-template-columns:1fr} }
    .search{position:relative;min-width:200px;flex:1 1 220px;max-width:340px}
    .search .input{width:100%}
    .sugg{position:absolute;z-index:30;left:0;right:0;top:100%;margin-top:3px;background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:8px;
          max-height:300px;overflow:auto;box-shadow:0 6px 18px rgba(0,0,0,.25)}
    .sugg button{display:flex;width:100%;gap:8px;justify-content:space-between;padding:7px 10px;text-align:left;font-size:13px;color:var(--text)}
    .sugg button:hover,.sugg button.act{background:var(--primary-soft)}
    .sugg .sb{min-width:92px;font-weight:700} .sugg .sn{flex:1;min-width:0;color:var(--text-2);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .sugg .sx{font-size:11px;color:var(--text-muted);border:1px solid var(--border);border-radius:5px;padding:0 5px;white-space:nowrap}
    .sugg .none{padding:8px 10px;font-size:12.5px;color:var(--text-muted)}
    .wrapc{position:relative;border:1px solid var(--border);border-radius:10px;overflow:hidden;background:var(--surface-raised)}
    .wrapc.fs{border-radius:0;border:0}
    .plotbox{position:relative}
    .plot{height:calc(62vh + var(--extra, 0px));min-height:360px}
    .wrapc.fs .plot{height:calc(100vh - 92px)}
    @media (max-width: 640px){ .plot{height:calc(52vh + var(--extra, 0px));min-height:300px} }
    .draw{position:absolute;left:0;top:0;z-index:4;pointer-events:none;overflow:hidden}
    .draw.active{pointer-events:auto;cursor:crosshair;touch-action:none}
    .draw text{font:600 12.5px system-ui,sans-serif;paint-order:stroke;stroke:var(--surface-raised);stroke-width:3px}
    .legend .ind{display:block;font-size:12px}
    .legend .sw{display:inline-block;width:10px;height:3px;border-radius:2px;vertical-align:middle;margin-right:4px}
    .panel{border:1px solid var(--border);border-radius:10px;padding:10px;margin-top:8px;background:var(--surface-raised)}
    .panel h4{font-size:13px;font-weight:700;margin:0 0 6px}
    .irow{display:flex;flex-wrap:wrap;align-items:center;gap:6px;padding:4px 0;border-top:1px solid var(--border)}
    .irow:first-of-type{border-top:0}
    .irow .lbl{min-width:84px;font-size:13px;font-weight:600}
    .num{width:62px;padding:3px 6px}
    .chip{display:inline-flex;align-items:center;gap:4px;border:1px solid var(--border-strong);border-radius:999px;padding:2px 4px 2px 9px;font-size:12.5px;background:var(--surface-raised)}
    .swatch{width:20px;height:20px;border-radius:50%;border:2px solid transparent}
    .swatch.on{border-color:var(--text)}
    .dl{display:flex;flex-direction:column;gap:3px;max-height:220px;overflow:auto}
    .dli{display:flex;align-items:center;gap:6px;font-size:12.5px}
    .dli .t{flex:1;min-width:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .msg{font-size:12.5px;margin-top:4px}
    .draw .hit{pointer-events:stroke;cursor:pointer}
    .draw .mk{pointer-events:all;cursor:default}
    .draw .mkl{font:600 10.5px system-ui,sans-serif;pointer-events:none}
    .infot{position:absolute;z-index:6;background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:8px;font-size:12px;min-width:180px;max-width:280px;box-shadow:0 4px 14px rgba(0,0,0,.12)}
    .infot .hd{cursor:move;padding:4px 8px;border-bottom:1px solid var(--border);font-weight:700;display:flex;gap:6px;align-items:center;touch-action:none}
    .infot .rw{padding:3px 8px;display:flex;gap:6px;justify-content:space-between}
    .infot .rv{padding:0 8px 3px;font-size:11px;color:var(--text-muted)}
    .sheetx{display:none}
    @media (max-width: 640px){ .panel.sheet{position:fixed;left:0;right:0;bottom:0;max-height:78vh;overflow:auto;z-index:60;margin:0;border-radius:14px 14px 0 0;box-shadow:0 -8px 24px rgba(0,0,0,.3)} .sheetx{display:inline-flex} }
    .met{color:var(--tx-2563eb, #2563eb);font-weight:600} .notmet{color:var(--text-muted)}
    .mtip{position:absolute;z-index:5;pointer-events:none;background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:6px;padding:5px 8px;font-size:12px;white-space:nowrap;box-shadow:0 4px 14px rgba(0,0,0,.15)}
    .tgb{white-space:pre-wrap;background:var(--surface-sunken);border:1px solid var(--border);border-radius:10px;padding:8px 10px;font-size:12.5px;margin-top:6px;max-width:460px}
    .need{border:1px solid var(--warning,var(--bd-f59e0b, #f59e0b));border-radius:8px;padding:6px 8px;margin-top:6px}
    .cmp td,.cmp th{padding:3px 8px;border-top:1px solid var(--border);text-align:left;white-space:nowrap;font-size:12.5px}
    .draw rect.hit{pointer-events:all}
    .draw .label{font:600 11px system-ui,sans-serif}
    .arow{display:flex;flex-wrap:wrap;align-items:center;gap:6px;padding:5px 0;border-top:1px solid var(--border)}
    .arow:first-of-type{border-top:0}
    .arow .lbl{flex:1 1 140px;min-width:0;font-size:13px;font-weight:600}
    .arow .lbl.off{opacity:.5;text-decoration:line-through}
    .colorin{width:30px;height:26px;padding:0;border:1px solid var(--border-strong);border-radius:6px;background:none}
    .sel{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:8px;padding:6px 8px;border:1px dashed var(--primary);border-radius:8px}
    .legend{position:absolute;left:10px;top:8px;z-index:5;font-size:12.5px;line-height:1.5;pointer-events:none;color:var(--text);
            background:color-mix(in srgb, var(--surface-raised) 82%, transparent);padding:3px 7px;border-radius:6px;max-width:calc(100% - 90px)}
    .legend b{font-size:13.5px}
    .legend .k{color:var(--text-muted);margin-left:8px;margin-right:3px}
    .legend .nm{margin-left:6px}
    /* The feed chip. Colour is never the only sign: the state is written out in words. */
    .feed{margin-left:8px;font-size:10.5px;font-weight:800;text-transform:uppercase;letter-spacing:.04em;
      border:1px solid var(--border);border-radius:999px;padding:1px 7px;white-space:nowrap}
    .f-live{color:var(--success-text);border-color:var(--success-border);background:var(--success-soft)}
    .f-wait{color:var(--warning-text);border-color:var(--warning-border);background:var(--warning-soft)}
    .f-warn{color:var(--warning-text);border-color:var(--warning-border);background:var(--warning-soft)}
    .f-off{color:var(--text-muted)}
    .legend .v{font-variant-numeric:tabular-nums}
    .up{color:var(--success-text,var(--tx-15803d, #15803d))} .down{color:var(--danger,var(--tx-dc2626, #dc2626))}
    .overlay{position:absolute;inset:0;z-index:6;display:flex;align-items:center;justify-content:center;text-align:center;padding:20px;font-size:14px;color:var(--text-2);
             background:color-mix(in srgb, var(--surface-raised) 88%, transparent)}
    .loading{position:absolute;right:10px;top:8px;z-index:7;font-size:12px;color:var(--text-muted)}
    .fsbar{display:none}
    .wrapc.fs .fsbar{display:flex;gap:8px;align-items:center;padding:6px 10px;border-bottom:1px solid var(--border);flex-wrap:wrap}
    .src{display:flex;flex-wrap:wrap;gap:6px 14px;align-items:center;font-size:12.5px;color:var(--text-2);margin-top:8px}
    .tag{border:1px solid var(--border-strong);border-radius:6px;padding:1px 7px;font-size:12px;font-weight:700}
    .tag.demo{border-color:var(--warning-text,var(--bd-b7791f, #b7791f));color:var(--warning-text,var(--tx-b7791f, #b7791f))}
    .edu{margin-top:6px;font-size:13px;font-weight:600;color:var(--text)}
    .wl{display:flex;flex-direction:column;gap:4px;max-height:62vh;overflow:auto}
    .wli{display:flex;align-items:center;gap:6px;border:1px solid var(--border);border-radius:8px;padding:6px 8px;background:var(--surface-raised)}
    .wli.on{border-color:var(--primary)}
    .wli .open{flex:1;text-align:left;min-width:0}
    .wli .open b{display:block;font-size:13px;color:var(--text);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .wli .open span{display:block;font-size:11.5px;color:var(--text-muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .wlh{display:grid;grid-template-columns:minmax(0,1fr) auto auto 26px;gap:6px;font-size:11px;color:var(--text-muted);padding:0 8px 2px}
    .wli .open{display:grid;grid-template-columns:minmax(0,1fr) auto auto;gap:6px;align-items:center}
    .wli .q{text-align:right;font-variant-numeric:tabular-nums;font-size:12.5px;white-space:nowrap}
    .wli .q small{display:block;font-size:11px}
    .x{border:0;background:none;color:var(--text-muted);font-size:15px;padding:2px 6px;border-radius:5px}
    .x:hover{background:var(--surface-sunken);color:var(--text)}
    .date{width:150px}
    .note{font-size:12.5px;color:var(--text-2);margin-top:6px}
    .err{color:var(--danger)}
  `],
  template: `
  <div class="card mb-3">
    <div class="bar mb-2">
      <div class="search">
        <input class="input" [(ngModel)]="query" (input)="suggest()" (keydown)="searchKey($event)" (focus)="suggest()" (blur)="closeSoon()"
               placeholder="Symbol or company, e.g. Pidilite" aria-label="Search stock" autocomplete="off" maxlength="40">
        @if (showSugg() && (suggestions().length || query.trim())) {
          <div class="sugg" role="listbox">
            @for (s of suggestions(); track s.symbol; let i = $index) {
              <button type="button" role="option" [class.act]="i === active()" (mousedown)="pick(s)">
                <span class="sb">{{ s.symbol }}</span><span class="sn">{{ s.name }}</span><span class="sx">{{ s.exchange || 'NSE' }} · Stock</span>
              </button>
            } @empty { <div class="none">No stock with stored prices matches "{{ query.trim() }}".</div> }
          </div>
        }
      </div>
      <div class="seg" role="group" aria-label="Timeframe">
        @for (t of timeframes; track t) { <button type="button" [class.on]="tf() === t" (click)="setTf(t)">{{ t }}</button> }
      </div>
      <select class="input" style="width:auto" [ngModel]="type()" (ngModelChange)="setType($event)" aria-label="Chart type">
        <option value="candles">Candlestick</option><option value="bar">Bar</option><option value="line">Line</option>
        <option value="area">Area</option><option value="heikin">Heikin Ashi</option>
      </select>
    </div>
    <div class="bar">
      <div class="seg" role="group" aria-label="Date range">
        @for (r of ranges; track r.code) { <button type="button" (click)="range(r.code)" [disabled]="busy()">{{ r.code }}</button> }
      </div>
      <input class="input date" type="date" [(ngModel)]="goDate" (change)="jump()" aria-label="Go to date" title="View a past date">
      @if (viewingPast()) { <button type="button" class="ib" (click)="backToLatest()">↦ Back to latest</button> }
      <button type="button" class="ib" [class.on]="logScale()" (click)="toggleLog()" title="Log scale">{{ logScale() ? '✓ ' : '' }}Log</button>
      <button type="button" class="ib" (click)="fit()" title="Fit all loaded candles">⤢ Auto-fit</button>
      <button type="button" class="ib" (click)="fullscreen()" title="Full screen">⛶ Full screen</button>
      <button type="button" class="ib" (click)="download()" [disabled]="!bars().length" title="Download image">⬇ Image</button>
    </div>
    <div class="bar mt-2">
      @if (canInd) {
        <button type="button" class="ib" [class.on]="showInd()" (click)="showInd.set(!showInd())" [attr.aria-expanded]="showInd()">ƒ Indicators{{ inds().length ? ' (' + inds().length + ')' : '' }}</button>
      }
      @if (canBuild) { <a class="ib" routerLink="/chart/builder" title="Make your own indicator from blocks">⚙ Indicator builder</a> }
      @if (canMarker) { <button type="button" class="ib" [class.on]="panel() === 'markers'" (click)="togglePanel('markers')" [attr.aria-expanded]="panel() === 'markers'">◆ Markers{{ markOn().length + cmActive() ? ' (' + (markOn().length + cmActive()) + ')' : '' }}</button> }
      @if (canStrategy) { <button type="button" class="ib" [class.on]="panel() === 'strategy'" (click)="togglePanel('strategy')" [attr.aria-expanded]="panel() === 'strategy'">▤ Strategy{{ stratRes()?.name ? ': ' + stratRes().name : '' }}</button> }
      @if (canAlert) { <button type="button" class="ib" [class.on]="panel() === 'alerts'" (click)="togglePanel('alerts')" [attr.aria-expanded]="panel() === 'alerts'">✈ Telegram alerts</button> }
      @if (canDraw) {
        <div class="seg" role="group" aria-label="Drawing tools">
          @for (d of drawTools; track d.type) {
            <button type="button" [class.on]="tool() === d.type" (click)="pickTool(d.type)" [title]="d.label" [attr.aria-label]="d.label" [attr.aria-pressed]="tool() === d.type">{{ d.icon }}</button>
          }
        </div>
        @if (tool()) {
          <span class="flex items-center gap-1" role="radiogroup" aria-label="Drawing colour">
            @for (c of colours; track c.value) {
              <button type="button" class="swatch" [class.on]="colour() === c.value" [style.background]="c.value" (click)="colour.set(c.value)"
                      role="radio" [attr.aria-checked]="colour() === c.value" [attr.aria-label]="c.name" [title]="c.name"></button>
            }
          </span>
          @if (tool() === 'text') { <input class="input" style="width:170px" [(ngModel)]="noteText" maxlength="40" placeholder="Note text, then tap the chart" aria-label="Note text"> }
          <span class="muted">{{ toolHint() }}</span>
          <button type="button" class="ib" (click)="pickTool(null)">✕ Stop drawing</button>
        }
        <button type="button" class="ib" (click)="undo()" [disabled]="!undoStack.length" title="Undo (Ctrl+Z)" aria-label="Undo">↶</button>
        <button type="button" class="ib" (click)="redo()" [disabled]="!redoStack.length" title="Redo (Ctrl+Y)" aria-label="Redo">↷</button>
      }
      <span class="flex-1"></span>
      <select class="input" style="width:auto;max-width:180px" [ngModel]="layoutId()" (ngModelChange)="applyLayout($event)" aria-label="Saved layout">
        <option [ngValue]="null">Layout…</option>
        @for (l of layouts(); track l.id) { <option [ngValue]="l.id">{{ l.name }}</option> }
      </select>
      @if (canLayout) {
        <button type="button" class="ib" (click)="saveLayout()" [disabled]="!layoutId()" title="Save the open settings into this layout">Save</button>
        <button type="button" class="ib" (click)="savingAs.set(true); layoutName = ''">Save as…</button>
        <button type="button" class="ib" (click)="deleteLayout()" [disabled]="!layoutId()">Delete</button>
      }
    </div>
    @if (savingAs()) {
      <div class="bar mt-2">
        <input class="input" style="width:220px" [(ngModel)]="layoutName" maxlength="40" placeholder="Layout name" aria-label="Layout name" (keydown.enter)="saveLayoutAs()">
        <button type="button" class="ib on" (click)="saveLayoutAs()">Save layout</button>
        <button type="button" class="ib" (click)="savingAs.set(false)">Cancel</button>
      </div>
    }
    @if (selected() !== null && drawings()[selected()!]; as d) {
      <div class="sel" role="group" aria-label="Selected drawing">
        <b class="text-sm">{{ drawLabel(d) }}</b>
        @if (d.locked) { <span class="muted">🔒 Locked: it cannot be moved, changed or removed.</span> }
        @else if (canDraw) {
          @for (c of colours; track c.value) {
            <button type="button" class="swatch" [class.on]="d.color === c.value" [style.background]="c.value" (click)="changeSelected({ color: c.value })"
                    [attr.aria-label]="c.name" [title]="c.name"></button>
          }
          @if (d.type === 'text') { <input class="input" style="width:160px" [ngModel]="d.text" (change)="changeSelectedText($any($event.target).value)" maxlength="40" aria-label="Note text"> }
          <span class="muted">Drag it on the chart to move it.</span>
        }
        @if (canDraw) {
          <button type="button" class="ib" (click)="changeSelected({ locked: !d.locked })">{{ d.locked ? '🔓 Unlock' : '🔒 Lock' }}</button>
          <button type="button" class="ib" (click)="removeDrawing(selected()!)" [disabled]="d.locked">Delete</button>
        }
        <button type="button" class="ib" (click)="selected.set(null); redraw()">Done</button>
      </div>
    }
    @if (toolMsg()) { <div class="msg err">⚠ {{ toolMsg() }}</div> }
    @if (layoutMsg()) { <div class="msg" [class.err]="layoutMsg()!.startsWith('⚠')">{{ layoutMsg() }}</div> }
    @if (showInd() && canInd) {
      <div class="panel">
        <input class="input mb-2" style="max-width:320px" [(ngModel)]="indSearch" placeholder="Search indicators, e.g. RSI" aria-label="Search indicators">
        <h4>On the chart</h4>
        @for (it of inds(); track it.key; let i = $index) {
          <div class="arow">
            <input type="color" class="colorin" [ngModel]="indColour(i)" (ngModelChange)="patchInd(i, { color: $event })" [attr.aria-label]="'Colour of ' + indLabel(it.key)" [disabled]="it.key.startsWith('my:')" [title]="it.key.startsWith('my:') ? 'Colours are set in the builder' : 'Colour'">
            <span class="lbl" [class.off]="it.hidden">{{ indLabel(it.key) }}{{ it.hidden ? ' (hidden)' : '' }}</span>
            @if (editing()?.key === it.key) {
              @for (p of editing()!.nums; track $index; let j = $index) {
                <input class="input num" type="number" [(ngModel)]="editing()!.nums[j]" [attr.aria-label]="'Number ' + (j + 1)">
              }
              <button type="button" class="ib on" (click)="applyEdit(i)">Apply</button>
              <button type="button" class="ib" (click)="editing.set(null)">Cancel</button>
            } @else {
              <select class="input" style="width:auto" [ngModel]="it.width" (ngModelChange)="patchInd(i, { width: +$event })" [attr.aria-label]="'Line width of ' + indLabel(it.key)">
                @for (w of [1, 2, 3, 4]; track w) { <option [ngValue]="w">{{ w }} px</option> }
              </select>
              <button type="button" class="ib" (click)="patchInd(i, { hidden: !it.hidden })" [attr.aria-pressed]="it.hidden">{{ it.hidden ? '👁 Show' : '⊘ Hide' }}</button>
              @if (!it.key.startsWith('my:') && it.key.includes(':')) { <button type="button" class="ib" (click)="startEdit(it.key)">Edit</button> }
              <button type="button" class="x" (click)="removeInd(it.key)" [attr.aria-label]="'Remove ' + indLabel(it.key)" title="Remove">✕</button>
            }
          </div>
        } @empty { <div class="muted">No indicators yet. Add one below.</div> }
        <h4 class="mt-2">Add</h4>
        @for (k of shownCatalogue(); track k.kind) {
          <div class="irow">
            <span class="lbl">{{ k.label }}</span>
            @for (p of draft[k.kind]; track $index; let j = $index) {
              <input class="input num" type="number" [(ngModel)]="draft[k.kind][j]" [attr.aria-label]="k.label + ' number ' + (j + 1)" [step]="k.kind === 'bb' && j === 1 ? 0.1 : 1">
            }
            <button type="button" class="ib" (click)="addInd(k)" [disabled]="k.kind === 'vwap' && !intraday()">+ Add</button>
            @if (k.kind === 'vwap' && !intraday()) { <span class="muted">Needs 1m to 1H</span> }
          </div>
        } @empty { <div class="muted">No built-in indicator matches "{{ indSearch }}".</div> }
        <h4 class="mt-2">My indicators</h4>
        @for (m of shownMine(); track m.id) {
          <div class="irow">
            <span class="lbl" style="flex:1">{{ m.name }} @if (!m.mine) { <span class="muted">· shared by {{ m.owner_name || 'your institute' }}</span> }</span>
            <button type="button" class="ib" (click)="addMine(m)" [disabled]="hasKey(m.key)">{{ hasKey(m.key) ? '✓ On the chart' : '+ Add' }}</button>
          </div>
        } @empty { <div class="muted">None{{ indSearch ? ' match' : ' yet' }}.@if (canBuild) { <a routerLink="/chart/builder"> Make one in the indicator builder.</a> }</div> }
        @if (indMsg()) { <div class="msg err">⚠ {{ indMsg() }}</div> }
        <div class="muted mt-1">Values come from the same formulas as the rest of the app, checked against TA-Lib. They are worked out on real candles, also when Heikin Ashi is shown.</div>
      </div>
    }
    @if (panel() === 'markers' && canMarker) {
      <div class="panel sheet" role="region" aria-label="Condition markers">
        <div class="bar"><h4 class="flex-1" style="margin:0">Condition markers</h4>
          @if (cm(); as c) { <span class="muted">{{ cmActive() }} of {{ c.limits?.max_active_markers }} on the chart · {{ cmItems().length }} of {{ c.limits?.max_rules }} rules</span> }
          <button type="button" class="x sheetx" (click)="panel.set(null)" aria-label="Close the markers panel">✕</button></div>
        <div class="muted">A condition marker shows where your own rule was true, on closed candles only, so it never moves later. Same rule engine as the Scanner and alerts.</div>
        @for (m of cmItems(); track m.id; let i = $index; let last = $last) {
          <div class="arow">
            <label class="text-sm flex items-center gap-1"><input type="checkbox" [checked]="m.active" (change)="cmToggle(m)" [attr.aria-label]="'Show ' + m.name + ' on the chart'"> On</label>
            <span class="lbl" [class.off]="!m.active"><span [style.color]="m.style.colour" aria-hidden="true">{{ shapeIcon(m.style.shape) }}</span> {{ m.name }}
              @if (m.active) { <span class="muted">· {{ cmCount(m) }}</span> }
              @if (cmErr(m.id); as e) { <span class="err"> · ⚠ {{ e }}</span> }
              @if (m.alert) { <span class="muted"> · {{ m.alert.telegram ? '✈ Telegram ' : '' }}{{ m.alert.notify ? '🔔 Notify ' : '' }}({{ m.alert.timeframe }})</span> }
              @if (m.shared !== 'none') { <span class="muted"> · shared with {{ m.shared === 'students' ? 'your students' : 'your institute' }}</span> }</span>
            <button type="button" class="ib" (click)="cmMove(i, -1)" [disabled]="i === 0" [attr.aria-label]="'Move ' + m.name + ' up'" title="Move up">↑</button>
            <button type="button" class="ib" (click)="cmMove(i, 1)" [disabled]="last" [attr.aria-label]="'Move ' + m.name + ' down'" title="Move down">↓</button>
            <button type="button" class="ib" (click)="cmEdit(m)">Edit</button>
            <button type="button" class="ib" (click)="cmCopy(m)">Copy</button>
            @if (cm()?.can_alert) { <button type="button" class="ib" [class.on]="cmAlertFor() === m.id" (click)="cmAlertOpen(m)" [attr.aria-expanded]="cmAlertFor() === m.id">✈ Alert</button> }
            @if (cm()?.can_share) {
              <select class="input" style="width:auto" [ngModel]="m.shared" (ngModelChange)="cmShare(m, $event)" [attr.aria-label]="'Share ' + m.name">
                <option value="none">Not shared</option><option value="students">My students</option><option value="institute">My institute</option>
              </select>
            }
            <button type="button" class="x" (click)="cmDelete(m)" [attr.aria-label]="'Delete ' + m.name" title="Delete">✕</button>
          </div>
          @if (cmAlertFor() === m.id) {
            <div class="card" style="padding:8px;margin:2px 0 6px">
              <div class="bar">
                <label class="text-sm flex items-center gap-1"><input type="checkbox" [(ngModel)]="cmAlert.telegram"> ✈ Send to Telegram</label>
                <label class="text-sm flex items-center gap-1"><input type="checkbox" [(ngModel)]="cmAlert.notify"> 🔔 Notify me</label>
                <select class="input" style="width:auto" [(ngModel)]="cmAlert.timeframe" aria-label="Alert candles">
                  @for (t of ['15m', '1H', '1D', '1W']; track t) { <option [value]="t">{{ t }} candles</option> }
                </select>
                <button type="button" class="ib on" (click)="cmAlertSave(m)">Save alert</button>
                @if (m.alert) {
                  <button type="button" class="ib" (click)="cmAlertPreview(m)">Preview</button>
                  <button type="button" class="ib" (click)="cmAlertCheck(m)">Check now</button>
                }
                <button type="button" class="ib" (click)="cmAlertHistory(m)">History</button>
              </div>
              <div class="muted mt-1">Checked every 5 minutes for the stocks on your watchlist. A stock is reported once per candle, when your condition becomes met on a newly closed candle. In demo mode messages stay in the Outbox.</div>
            </div>
          }
        } @empty { <div class="muted mt-1">No condition markers yet. Make one from your own rule or a saved strategy.</div> }
        @if (cm()?.shared?.length) {
          <h4 class="mt-2" style="margin-bottom:0">Shared with you (read-only)</h4>
          @for (m of cm()!.shared; track m.id) {
            <div class="arow">
              <span class="lbl"><span [style.color]="m.style.colour" aria-hidden="true">{{ shapeIcon(m.style.shape) }}</span> {{ m.name }} <span class="muted">· by {{ m.owner_name || 'your institute' }}</span></span>
              <button type="button" class="ib" (click)="cmCopy(m)">Copy to my list</button>
            </div>
          }
        }
        @if (!cmForm()) { <button type="button" class="ib mt-2" (click)="cmNew()" [disabled]="cmItems().length >= (cm()?.limits?.max_rules ?? 0)">+ New marker rule</button> }
        @if (cmForm(); as f) {
          <div class="card mt-2" style="padding:10px">
            <b class="text-sm">{{ f.id ? 'Edit marker rule' : 'New marker rule' }}</b>
            <div class="bar mt-2">
              <input class="input" style="width:220px" [(ngModel)]="f.name" maxlength="40" placeholder="Rule name" aria-label="Rule name">
              <div class="seg" role="group" aria-label="Where the rule comes from">
                <button type="button" [class.on]="f.source === 'own'" (click)="cmSource('own')" [disabled]="!cm()?.can_build" [attr.aria-pressed]="f.source === 'own'">Build my own</button>
                <button type="button" [class.on]="f.source === 'saved'" (click)="cmSource('saved')" [attr.aria-pressed]="f.source === 'saved'">Use a saved strategy</button>
              </div>
            </div>
            @if (f.source === 'saved') {
              <select class="input mt-2" style="max-width:360px" [ngModel]="f.pick" (ngModelChange)="cmPick($event)" aria-label="Saved strategy">
                <option value="">Pick a strategy…</option>
                @if (cmSaved()?.mine?.length) { <optgroup label="My scans">@for (s of cmSaved()!.mine; track s.id) { <option [value]="'s:' + s.id">{{ s.name }}</option> }</optgroup> }
                @if (cmSaved()?.shared?.length) { <optgroup label="Shared scans">@for (s of cmSaved()!.shared; track s.id) { <option [value]="'s:' + s.id">{{ s.name }} · {{ s.owner_name }}</option> }</optgroup> }
                <optgroup label="Ready-made library">@for (l of cmLibrary(); track l.key) { <option [value]="'l:' + l.key">{{ l.name }}</option> }</optgroup>
              </select>
              @if (f.definition) { <div class="text-sm mt-1"><b>Rule:</b> {{ cmText(f.definition) }}</div> }
            } @else {
              <div class="mt-2"><app-rule-builder [value]="cmValue()" [baseTf]="tf()" [limits]="cm()?.limits" (changed)="cmRuleChanged($event)"></app-rule-builder></div>
            }
            @if (cmNeeds().length) {
              <div class="need">
                @for (n of cmNeeds(); track n.id) { <div class="text-sm">⚠ {{ n.message }}</div> }
                <div class="bar mt-1">
                  <button type="button" class="ib on" (click)="cmIgnore()">Ignore {{ cmNeeds().length === 1 ? 'that clause' : 'those clauses' }}</button>
                  <button type="button" class="ib" (click)="cmCancel()">Cancel</button>
                </div>
              </div>
            }
            @if (f.ignored.length) { <div class="muted mt-1">Ignored on the chart: {{ f.ignored.length }} clause{{ f.ignored.length === 1 ? '' : 's' }} it cannot calculate.</div> }
            @if (cmPreview()) { <div class="text-sm mt-1" aria-live="polite">Preview on {{ symbol() }} {{ tf() }}: {{ cmPreview() }}</div> }
            <div class="bar mt-2">
              <span class="muted">Condition marker</span>
              <select class="input" style="width:auto" [(ngModel)]="f.style.shape" aria-label="Shape">
                @for (sh of cmShapes; track sh) { <option [value]="sh">{{ shapeIcon(sh) }} {{ shapeName(sh) }}</option> }
              </select>
              <select class="input" style="width:auto" [(ngModel)]="f.style.position" aria-label="Position">
                <option value="above">Above the candle</option><option value="below">Below the candle</option><option value="on">On the price</option>
              </select>
              <select class="input" style="width:auto" [(ngModel)]="f.style.size" aria-label="Size">
                <option value="small">Small</option><option value="medium">Medium</option><option value="large">Large</option>
              </select>
              <select class="input" style="width:auto" [(ngModel)]="f.style.mark" aria-label="Which candles">
                <option value="start">Where it becomes met</option><option value="every">Every candle where met</option>
              </select>
            </div>
            <div class="bar mt-2">
              @for (c of cmColours; track c) {
                <button type="button" class="swatch" [class.on]="f.style.colour === c" [style.background]="c" (click)="f.style.colour = c" [attr.aria-label]="'Colour ' + c" [title]="c"></button>
              }
              <input type="color" [(ngModel)]="f.style.colour" aria-label="Any colour" title="Any colour" style="width:34px;height:26px;padding:0;border:0;background:none">
              <input class="input" style="width:130px" [(ngModel)]="f.style.label" maxlength="12" placeholder="Label (12 max)" aria-label="Marker label">
            </div>
            <div class="bar mt-2">
              <button type="button" class="ib on" (click)="cmSave()">Save rule</button>
              @if (cm()?.can_save && f.definition) { <button type="button" class="ib" (click)="cmSaveStrategy()">Save this marker rule as a strategy</button> }
              <button type="button" class="ib" (click)="cmForm.set(null); cmPreview.set(null); cmNeeds.set([])">Cancel</button>
            </div>
          </div>
        }
        @if (cmMsg()) { <div class="msg" [class.err]="cmMsg()!.startsWith('⚠')">{{ cmMsg() }}</div> }
        @for (t of cmTexts(); track $index) { <div class="tgb">{{ t }}</div> }
        @if (cmHistory(); as h) {
          <div class="mt-2 text-sm"><b>Alert history: {{ h.name }}</b></div>
          <div style="overflow-x:auto"><table class="cmp">
            <thead><tr><th>Time (IST)</th><th>Stock</th><th>Candle</th><th>Price</th><th>Status</th></tr></thead>
            <tbody>
              @for (r of h.items; track $index) { <tr><td>{{ r.time }}</td><td>{{ r.symbol }}</td><td>{{ r.candle }}</td><td>{{ r.price == null ? '–' : 'Rs. ' + r.price }}</td><td>{{ r.status }}</td></tr> }
              @empty { <tr><td colspan="5" class="muted">No alerts sent yet.</td></tr> }
            </tbody>
          </table></div>
        }
        @if (markRules().length) {
          <h4 class="mt-2" style="margin-bottom:0">Earlier marker rules</h4>
          @for (r of markRules(); track r.id) {
            <div class="arow">
              <label class="text-sm flex items-center gap-1"><input type="checkbox" [checked]="markOn().includes(r.id)" (change)="toggleMark(r.id)" [attr.aria-label]="'Show ' + r.name"> On</label>
              <span class="lbl"><span [style.color]="r.style.color" aria-hidden="true">{{ shapeIcon(r.style.shape) }}</span> {{ r.name }} <span class="muted">· {{ condName(r) }}</span></span>
              <button type="button" class="x" (click)="deleteMark(r)" [attr.aria-label]="'Delete ' + r.name" title="Delete">✕</button>
            </div>
          }
          @if (markMsg()) { <div class="msg" [class.err]="markMsg()!.startsWith('⚠')">{{ markMsg() }}</div> }
        }
        <div class="muted mt-1">No profit, loss, return or win rate is shown. Markers are not a buy or sell call.</div>
      </div>
    }
    @if (panel() === 'strategy' && canStrategy) {
      <div class="panel">
        <div class="bar">
          <select class="input" style="width:auto;max-width:280px" [ngModel]="stratId()" (ngModelChange)="pickStrategy($event)" aria-label="Strategy">
            <option [ngValue]="null">Pick a saved strategy…</option>
            @for (st of strategies(); track st.id) { <option [ngValue]="st.id">{{ st.name }}{{ st.mine ? '' : ' · ' + st.owner }}</option> }
          </select>
          @if (stratId()) {
            <button type="button" class="ib" (click)="clearStrategy()">✕ Take off the chart</button>
            @if (canAlert) { <button type="button" class="ib" (click)="addAlert('strategy', stratId()!)">✈ Send to Telegram</button> }
          }
          <a class="ib" routerLink="/qualified-stocks" title="Make or change strategies in Qualified Stocks">Qualified Stocks →</a>
        </div>
        @if (stratPicked(); as st) {
          <div class="text-sm mt-2"><b>Rules:</b> {{ st.base_text ? st.base_text + ', then ' : '' }}{{ st.rules_text || 'none' }}</div>
        }
        @if (stratNeeds().length) {
          <div class="need">
            @for (n of stratNeeds(); track n.column) { <div class="text-sm">⚠ The chart cannot work out <b>{{ n.column }}</b>: {{ n.reason }}</div> }
            <div class="bar mt-1">
              <button type="button" class="ib on" (click)="ignoreNeeds()">Ignore {{ stratNeeds().length === 1 ? 'that rule' : 'those rules' }}</button>
              <button type="button" class="ib" (click)="clearStrategy()">Cancel</button>
            </div>
          </div>
        }
        @if (stratRes(); as r) {
          @if (r.ignored?.length) { <div class="muted mt-1">Left out: rules using {{ r.ignored.join(', ') }}.</div> }
          @if (r.last) {
            <div class="mt-2 text-sm">Latest closed candle ({{ fmtTime(r.last.time) }}):
              <span [class.met]="r.last.met" [class.notmet]="!r.last.met">{{ r.last.met ? '✓ Condition met' : '○ Condition not met' }}</span>
              @if (r.last.matched?.length) { <span class="muted"> · {{ r.last.matched.join('; ') }}</span> }</div>
          }
          @if (r.table; as tb) {
            <div class="mt-2 text-sm"><b>Qualified Stocks table</b> (run {{ tb.run_at }}{{ tb.file ? ', file ' + tb.file : '' }}):
              <span [class.met]="tb.qualified" [class.notmet]="!tb.qualified">{{ tb.qualified ? '✓ In the qualified list' : '○ Not in the qualified list' }}</span></div>
            @if (r.last && tb.qualified !== r.last.met) {
              <div class="muted">ⓘ They differ because the table judged the values in your uploaded file, and the chart judged values it worked out from the candles of its data source. Compare them below.</div>
            }
            <div class="tblwrap mt-1" style="overflow-x:auto"><table class="cmp">
              <thead><tr><th>Column</th><th>File value</th><th>Chart value (latest closed candle)</th></tr></thead>
              <tbody>@for (c of compareCols(); track c) { <tr><td>{{ c }}</td><td>{{ fmtVal(tb.values?.[c]) }}</td><td>{{ fmtVal(r.last?.values?.[c]) }}</td></tr> }</tbody>
            </table></div>
          }
          <div class="muted mt-1">{{ r.times.length }} candle{{ r.times.length === 1 ? '' : 's' }} met every rule in the loaded data. Same rule engine as the Qualified Stocks table; "crosses" compares a candle with the one before it.</div>
        }
        @if (stratMsg()) { <div class="msg" [class.err]="stratMsg()!.startsWith('⚠')">{{ stratMsg() }}</div> }
      </div>
    }
    @if (panel() === 'alerts' && canAlert) {
      <div class="panel">
        @if (alerts(); as a) {
          <div class="text-sm">Posts go to <b>{{ a.channel }}</b>{{ a.demo ? ' (demo mode: messages are kept in the Outbox, not sent)' : '' }}. {{ a.access?.message }}</div>
          <div class="muted">Checked every 5 minutes for the {{ a.stocks }} stock{{ a.stocks === 1 ? '' : 's' }} on your watchlist. A stock is sent once per candle, when the rule becomes true on a newly closed candle.</div>
          @for (it of a.items; track it.id) {
            <div class="arow">
              <span class="lbl">{{ it.kind === 'rule' ? '◆' : '▤' }} {{ it.name }} <span class="muted">· {{ it.timeframe }} candles · sent {{ it.sent }}</span></span>
              <button type="button" class="ib" (click)="previewAlert(it.id)">Preview</button>
              <button type="button" class="ib" (click)="checkAlert(it.id)">Check now</button>
              <button type="button" class="x" (click)="deleteAlert(it.id)" [attr.aria-label]="'Remove alert ' + it.name" title="Remove">✕</button>
            </div>
          } @empty { <div class="muted mt-1">No alerts yet. Use "Send to Telegram" on a marker rule or a strategy.</div> }
        }
        @if (alertMsg()) { <div class="msg" [class.err]="alertMsg()!.startsWith('⚠')">{{ alertMsg() }}</div> }
        @for (t of alertTexts(); track $index) { <div class="tgb">{{ t }}</div> }
      </div>
    }
  </div>

  <div class="layout">
    <div>
      <div class="wrapc" #wrap [class.fs]="isFs()">
        <div class="fsbar"><b>{{ symbol() }}</b><span class="muted">{{ tf() }}</span><span class="muted">{{ sourceLabel() }}</span>
          <span class="flex-1"></span><button type="button" class="ib" (click)="fullscreen()">✕ Close full screen</button></div>
        <div class="legend" aria-live="polite">
          <b>{{ symbol() }}</b><span class="muted nm">{{ name() }} · {{ tf() }}</span>
          <span class="feed" [class]="'feed f-' + liveState().k" role="status" [attr.aria-label]="'Price feed: ' + liveState().t">{{ liveState().t }}</span>
          @if (hover(); as h) {
            <br><span class="v">{{ h.when }}</span>
            <span class="k">O</span> <span class="v">{{ h.o }}</span><span class="k">H</span> <span class="v">{{ h.h }}</span>
            <span class="k">L</span> <span class="v">{{ h.l }}</span><span class="k">C</span> <span class="v">{{ h.c }}</span>
            <span class="k">V</span> <span class="v">{{ h.v }}</span>
            @if (h.chg !== null) { <span class="v" [class.up]="h.chg >= 0" [class.down]="h.chg < 0" style="margin-left:7px">{{ h.chg >= 0 ? '▲' : '▼' }} {{ h.chgText }}</span> }
          }
          @for (r of indRead(); track r.key) { <span class="ind"><span class="sw" [style.background]="r.colour"></span>{{ r.label }} <span class="v">{{ r.text }}</span></span> }
          @for (c of cmLegendItems(); track c.id) { <span class="ind"><span [style.color]="c.colour" aria-hidden="true">{{ c.icon }}</span> Condition marker: {{ c.name }}</span> }
          @if (scanOverlay(); as so) { <span class="ind" role="status"><span style="color:var(--tx-f59e0b, #f59e0b)" aria-hidden="true">◆</span> Scanner: {{ so.name }} · {{ scanOverlayError() ? '⚠ ' + scanOverlayError() : scanOverlayCount() + ' candle' + (scanOverlayCount() === 1 ? '' : 's') + ' where the condition was first met' }} <button type="button" (click)="dropScanOverlay()" aria-label="Take the Scanner markers off the chart" style="background:none;border:0;color:inherit;min-width:28px;min-height:28px">✕</button></span> }
        </div>
        @if (loadingOlder()) { <div class="loading">Loading older candles…</div> }
        <div class="plotbox">
          <div class="plot" #plot [style.--extra]="extraPx() + 'px'"></div>
          <svg class="draw" #svg [class.active]="!!tool()" [attr.width]="svgW()" [attr.height]="svgH()" [attr.aria-hidden]="!tool()"
               (pointerdown)="drawDown($event)" (pointermove)="drawMove($event)">
            @for (s of shapes(); track $index) {
              @if (canDraw && !tool() && !s.preview && s.kind !== 'label') {
                @if (s.kind === 'rect') { <rect class="hit" [attr.x]="min(s.x1, s.x2)" [attr.y]="min(s.y1, s.y2)" [attr.width]="abs(s.x2 - s.x1)" [attr.height]="abs(s.y2 - s.y1)" fill="transparent" stroke="transparent" stroke-width="10" (pointerdown)="grab($event, s.di)"/> }
                @else if (s.kind === 'text') { <rect class="hit" [attr.x]="s.x1 - 4" [attr.y]="s.y1 - 18" [attr.width]="(s.text || '').length * 7.5 + 14" height="22" fill="transparent" (pointerdown)="grab($event, s.di)"/> }
                @else { <line class="hit" [attr.x1]="s.x1" [attr.y1]="s.y1" [attr.x2]="s.x2" [attr.y2]="s.y2" stroke="transparent" stroke-width="12" (pointerdown)="grab($event, s.di)"/> }
              }
              @switch (s.kind) {
                @case ('line') { <line [attr.x1]="s.x1" [attr.y1]="s.y1" [attr.x2]="s.x2" [attr.y2]="s.y2" [attr.stroke]="s.color" [attr.stroke-width]="s.di === selected() ? 3.5 : (s.dashed ? 1 : 2)" [attr.stroke-dasharray]="s.preview || s.dashed ? '4 3' : null" style="pointer-events:none"/> }
                @case ('label') { <text class="label" [attr.x]="s.x1 + 4" [attr.y]="s.y1 - 3" [attr.fill]="s.color" style="pointer-events:none">{{ s.text }}</text> }
                @case ('rect') { <rect [attr.x]="min(s.x1, s.x2)" [attr.y]="min(s.y1, s.y2)" [attr.width]="abs(s.x2 - s.x1)" [attr.height]="abs(s.y2 - s.y1)"
                                    [attr.stroke]="s.color" [attr.fill]="s.color" fill-opacity="0.12" [attr.stroke-width]="s.di === selected() ? 3 : 1.5" [attr.stroke-dasharray]="s.preview ? '4 3' : null" style="pointer-events:none"/> }
                @case ('text') { <text [attr.x]="s.x1 + 4" [attr.y]="s.y1 - 4" [attr.fill]="s.color" [attr.text-decoration]="s.di === selected() ? 'underline' : null" style="pointer-events:none">{{ s.text }}</text>
                                    <circle [attr.cx]="s.x1" [attr.cy]="s.y1" r="2.5" [attr.fill]="s.color" style="pointer-events:none"/> }
              }
            }
            @for (m of marks(); track m.key) {
              @if (m.line) {
                <line [attr.x1]="m.x" y1="0" [attr.x2]="m.x" [attr.y2]="svgH()" [attr.stroke]="m.stroke" stroke-width="1" stroke-dasharray="3 3" style="pointer-events:none"/>
                <text class="mkl" [attr.x]="m.lx" [attr.y]="m.ly" [attr.fill]="m.stroke">{{ m.label }}</text>
              } @else {
                <path class="mk" [attr.d]="m.d" [attr.fill]="m.fill" [attr.stroke]="m.stroke" stroke-width="1.6"
                      (pointerenter)="showTip(m)" (pointerdown)="showTip(m)" (pointerleave)="tip.set(null)"/>
                @if (m.label) { <text class="mkl" [attr.x]="m.lx" [attr.y]="m.ly" [attr.fill]="m.stroke" text-anchor="middle">{{ m.label }}</text> }
              }
            }
          </svg>
          @if (tip(); as tp) { <div class="mtip" [style.left.px]="tp.x" [style.top.px]="tp.y">@for (l of tp.lines; track $index) { <div [class.font-bold]="$index === 0">{{ l }}</div> }</div> }
          @if (infoRows().length) {
            <div class="infot" [style.left.px]="infoX()" [style.top.px]="infoPos().y < 0 ? null : infoPos().y" [style.bottom.px]="infoPos().y < 0 ? 34 : null" role="region" aria-label="Rules on the latest closed candle">
              <div class="hd" (pointerdown)="infoGrab($event)"><span class="flex-1">⠿ Latest closed candle</span></div>
              @for (r of infoRows(); track r.name) {
                <div class="rw"><span>{{ r.name }}</span><span [class.met]="r.met === 1" [class.notmet]="r.met !== 1">{{ r.met === 1 ? '✓ Condition met' : r.met === 0 ? '○ Condition not met' : '– not known yet' }}</span></div>
                @if (r.vals) { <div class="rv">{{ r.vals }}</div> }
              }
            </div>
          }
        </div>
        @if (error()) { <div class="overlay"><div><b class="err">⚠ {{ error() }}</b><br><button type="button" class="ib mt-2" (click)="load()">Try again</button></div></div> }
        @else if (busy() && !bars().length) { <div class="overlay">Loading {{ symbol() }}…</div> }
        @else if (!busy() && !bars().length) { <div class="overlay">ⓘ No candles for {{ symbol() }} in {{ tf() }} up to {{ cutOffText() }}.@if (['1m', '5m', '15m'].includes(tf())) {<br>1-, 5- and 15-minute charts need 1-minute prices, which are stored for only a few stocks. Try 1H or 1D.}</div> }
      </div>
      <div class="src">
        <span>Source: <span class="tag" [class.demo]="demo()">{{ sourceLabel() }}</span></span>
        @if (asOf()) { <span>Data as of {{ asOf() }}</span> }
        @if (lagDays() > 0) { <span>⏱ Delayed {{ lagDays() }} days: nothing after {{ cutOffText() }} is shown</span> }
        @if (keepNote()) { <span class="muted">{{ keepNote() }}</span> }
      </div>
      <div class="edu">For education only. Not a buy or sell call.</div>
      @if (marks().length || markOn().length || cmActive() || stratRes()) { <div class="muted mt-1">Markers show where your own rule was true in past data. They are not a buy or sell call. For education only.</div> }
      <div class="muted mt-1"><a href="https://www.tradingview.com/" target="_blank" rel="noopener noreferrer">Charts by TradingView Lightweight Charts™</a>
        · Up candles are hollow, down candles are filled.</div>
    </div>

    <div class="card">
      <div class="flex items-center gap-2 mb-2"><b class="text-sm flex-1">Watchlist</b>
        <button type="button" class="ib" (click)="addCurrent()" [disabled]="inWatchlist()" title="Add the open stock">+ {{ symbol() }}</button></div>
      @if (watchError()) { <div class="muted err mb-2">⚠ {{ watchError() }}</div> }
      @if (watchlist().length) { <div class="wlh"><span>Symbol</span><span>Last</span><span>Change</span><span></span></div> }
      <div class="wl">
        @for (w of watchlist(); track w.symbol) {
          <div class="wli" [class.on]="w.symbol === symbol()">
            <button type="button" class="open" (click)="open(w.symbol)" [disabled]="!w.available" [title]="watchTitle(w)">
              <div style="min-width:0"><b>{{ w.symbol }}</b><span>{{ w.available ? w.name : 'No data for this stock' }}</span></div>
              <div class="q">{{ w.last == null ? '—' : fmtPrice(w.last) }}<small class="muted">{{ w.as_of ? fmtDay(w.as_of) + (w.in_progress ? ' · open' : '') : '' }}</small></div>
              <div class="q" [class.up]="(w.change ?? 0) > 0" [class.down]="(w.change ?? 0) < 0">
                @if (w.change == null) { <span class="muted">—</span> }
                @else { {{ w.change > 0 ? '▲' : w.change < 0 ? '▼' : '■' }} {{ fmtSigned(w.change) }}<small>{{ fmtSigned(w.change_pct) }}%</small> }
              </div></button>
            <button type="button" class="x" (click)="removeWatch(w.symbol)" [attr.aria-label]="'Remove ' + w.symbol" title="Remove">✕</button>
          </div>
        } @empty { <div class="muted">No stocks yet. Open one and press "+".</div> }
      </div>
      @if (markEvents().length) {
        <div class="flex items-center gap-2 mt-3 mb-1"><b class="text-sm flex-1">Markers ({{ visibleMarks() }} in view, {{ markEvents().length }} loaded)</b></div>
        <div class="dl">
          @for (e of markEvents(); track e.key) {
            <div class="dli"><span [style.color]="e.color">{{ e.icon }}</span>
              <button type="button" class="t" style="text-align:left;background:none;border:0;color:inherit" (click)="jumpTo(e.t)" [title]="'Show ' + fmtTime(e.t)">{{ fmtTime(e.t) }} · {{ e.name }}</button></div>
          }
        </div>
      }
      @if (canDraw || drawings().length) {
        <div class="flex items-center gap-2 mt-3 mb-1"><b class="text-sm flex-1">Drawings on {{ symbol() }} ({{ drawings().length }})</b>
          @if (canDraw && drawings().length) { <button type="button" class="ib" (click)="clearDrawings()">Clear all</button> }</div>
        @if (drawMsg()) { <div class="muted err mb-1">⚠ {{ drawMsg() }}</div> }
        <div class="dl">
          @for (d of drawings(); track $index; let i = $index) {
            <div class="dli"><span class="sw" [style.background]="d.color" style="width:10px;height:10px;border-radius:2px"></span>
              <button type="button" class="t" style="text-align:left;background:none;border:0;color:inherit" [class.font-bold]="selected() === i" (click)="selected.set(i); redraw()" [title]="drawLabel(d)">{{ d.locked ? '🔒 ' : '' }}{{ drawLabel(d) }}</button>
              @if (canDraw) { <button type="button" class="x" (click)="removeDrawing(i)" [disabled]="d.locked" [attr.aria-label]="'Remove ' + drawLabel(d)" [title]="d.locked ? 'Unlock it first' : 'Remove'">✕</button> }</div>
          } @empty { <div class="muted">None yet. Pick a tool above the chart.</div> }
        </div>
      }
    </div>
  </div>
  `,
})
export class ChartComponent implements AfterViewInit, OnDestroy {
  private api = inject(ApiService);
  private theme = inject(ThemeService);
  private route = inject(ActivatedRoute);

  @ViewChild('plot') plotEl!: ElementRef<HTMLDivElement>;
  @ViewChild('wrap') wrapEl!: ElementRef<HTMLDivElement>;
  @ViewChild('svg') svgEl!: ElementRef<SVGSVGElement>;

  readonly timeframes = ['1m', '5m', '15m', '1H', '1D', '1W', '1M'];
  readonly ranges = [{ code: '1M', days: 31 }, { code: '3M', days: 92 }, { code: '6M', days: 183 }, { code: '1Y', days: 366 }, { code: '5Y', days: 1827 }, { code: 'All', days: 0 }];

  symbol = signal('RELIANCE');
  name = signal('');
  tf = signal('1D');
  type = signal<ChartType>('candles');
  logScale = signal(false);
  bars = signal<Bar[]>([]);
  hasMore = signal(false);
  busy = signal(false);
  loadingOlder = signal(false);
  error = signal<string | null>(null);
  asOf = signal<string | null>(null);
  sourceLabel = signal('…');
  demo = signal(false);
  lagDays = signal(0);
  cutOff = signal<string | null>(null);
  viewingPast = signal(false);
  keepNote = signal<string | null>(null);
  isFs = signal(false);
  hover = signal<{ when: string; o: string; h: string; l: string; c: string; v: string; chg: number | null; chgText: string } | null>(null);
  watchlist = signal<WatchItem[]>([]);
  private watchTimer: any;
  watchError = signal<string | null>(null);
  suggestions = signal<Sym[]>([]);
  showSugg = signal(false);
  active = signal(0);
  query = '';
  goDate = '';

  // ── Phase 2: indicators, drawings, layouts ──
  private access = inject(AccessService);
  /** The one live feed the rest of the application already uses: no second data system. */
  private livePrices = inject(LivePriceService);
  readonly canInd = this.access.can('chart_indicator.view');
  readonly canDraw = this.access.can('chart_drawing.edit');
  readonly canLayout = this.access.can('chart_layout.edit');
  readonly canBuild = this.access.can('chart_builder.edit');
  readonly canMarker = this.access.can('chart_marker.edit');
  readonly canStrategy = this.access.can('chart_strategy.view');
  readonly canAlert = this.access.can('chart_alert.create');
  // ── Phases 4 to 6: markers, strategy, alerts ──
  panel = signal<'markers' | 'strategy' | 'alerts' | null>(null);
  markRules = signal<MarkRule[]>([]);
  markTemplates = signal<any[]>([]);
  markOpts = signal<{ shapes: string[]; colours: string[] }>({ shapes: [], colours: [] });
  markOn = signal<number[]>([]);
  markForm = signal<MarkForm | null>(null);
  markMsg = signal<string | null>(null);
  markData = signal<any[]>([]);
  marks = signal<Mark[]>([]);
  tip = signal<{ x: number; y: number; lines: string[] } | null>(null);
  infoPos = signal({ x: -1, y: -1 });   // x -1: right side; y -1: bottom, clear of the price read-out
  infoX(): number { const p = this.infoPos(); return p.x < 0 ? Math.max(0, this.svgW() - 260) : p.x; }
  visibleMarks = signal(0);
  strategies = signal<any[]>([]);
  stratId = signal<number | null>(null);
  stratRun: number | null = null;
  stratIgnore: string[] = [];
  stratNeeds = signal<{ column: string; reason: string }[]>([]);
  stratRes = signal<any>(null);
  stratMsg = signal<string | null>(null);
  alerts = signal<any>(null);
  alertMsg = signal<string | null>(null);
  alertTexts = signal<string[]>([]);
  private markReq = 0;
  stratPicked = computed(() => this.strategies().find(x => x.id === this.stratId()) || null);
  myWithConditions = computed(() => this.myIndsFull().filter(m => this.conditionsOf(m.definition).length));
  private myIndsFull = signal<any[]>([]);
  infoRows = computed(() => {
    const rows: { name: string; met: number | null; vals?: string }[] = this.markData().map(r => ({ name: r.name, met: r.last }));
    const closed = this.cmClosed();
    for (const m of this.cmDrawn()) {
      if (!m.active) continue;
      const e = this.cmRes()[m.id]?.explained?.find(x => x.i === closed - 1);
      rows.push({ name: m.name, met: e ? (e.met ? 1 : 0) : null,
        vals: e ? e.clauses.flatMap(c => Object.entries(c.values).map(([k, v]) => k + ' ' + (v === null ? '–' : this.num(v as number)))).slice(0, 6).join(' · ') : undefined });
    }
    const sr = this.stratRes();
    if (sr?.last) rows.push({ name: sr.name, met: sr.last.met ? 1 : 0 });
    return rows;
  });
  markEvents = computed(() => {
    const out: { key: string; t: number; name: string; color: string; icon: string }[] = [];
    for (const r of this.markData()) for (const t of r.times) out.push({ key: r.id + ':' + t, t, name: r.name, color: r.style.color, icon: this.shapeIcon(r.style.shape) });
    const bars = this.bars();
    for (const m of this.cmDrawn()) {
      const r = m.active ? this.cmRes()[m.id] : undefined;
      if (!r || r.error) continue;
      for (const i of (m.style.mark === 'every' ? r.met : r.firstMet)) { const b = bars[i]; if (b) out.push({ key: 'c' + m.id + ':' + b.t, t: b.t, name: m.name, color: m.style.colour, icon: this.shapeIcon(m.style.shape) }); }
    }
    const sr = this.stratRes();
    if (sr?.times) for (const t of sr.times) out.push({ key: 's:' + t, t, name: sr.name, color: '#64748b', icon: '⚑' });
    return out.sort((a, b) => b.t - a.t).slice(0, 300);
  });
  readonly drawTools = DRAW_TOOLS;
  readonly colours = DRAW_COLOURS;
  catalogue = signal<IndKind[]>([]);
  /** The numbers typed in the Add rows, per kind. */
  draft: Record<string, number[]> = {};
  inds = signal<IndItem[]>([]);
  myInds = signal<MyInd[]>([]);
  indSearch = '';
  editing = signal<{ key: string; nums: number[] } | null>(null);
  selected = signal<number | null>(null);
  undoStack: Drawing[][] = [];
  redoStack: Drawing[][] = [];
  showInd = signal(false);
  indMsg = signal<string | null>(null);
  indRead = signal<{ key: string; label: string; colour: string; text: string }[]>([]);
  extraPx = signal(0);
  tool = signal<DrawType | null>(null);
  colour = signal(DRAW_COLOURS[0].value);
  noteText = '';
  toolMsg = signal<string | null>(null);
  drawings = signal<Drawing[]>([]);
  drawMsg = signal<string | null>(null);
  shapes = signal<Shape[]>([]);
  svgW = signal(0);
  svgH = signal(0);
  layouts = signal<Layout[]>([]);
  layoutId = signal<number | null>(null);
  layoutMsg = signal<string | null>(null);
  savingAs = signal(false);
  layoutName = '';
  toolHint = computed(() => {
    const t = DRAW_TOOLS.find(d => d.type === this.tool());
    if (!t) return '';
    return t.points === 2 ? (this.pendingOn() ? 'Tap the second point.' : 'Tap the first point.') : 'Tap where it goes.';
  });
  private indData: { t: number[]; at: Map<number, number>; series: IndSeries[] } | null = null;
  private indSeries: ISeriesApi<SeriesType>[] = [];
  private indReq = 0;
  private indTimer: any;
  private pending: DrawPoint | null = null;
  private pendingOn = signal(false);
  private hoverPt: DrawPoint | null = null;
  private lastHover = -1;
  private drag: { di: number; l: number; p: number; orig: Drawing; moved: boolean } | null = null;
  private layoutDrawings: { symbol: string; items: Drawing[] } | null = null;

  inWatchlist = computed(() => this.watchlist().some(w => w.symbol === this.symbol()));
  cutOffText = computed(() => this.cutOff() ? this.fmtDate(this.cutOff()!) : 'today');

  private chart?: IChartApi;
  private main?: ISeriesApi<SeriesType>;
  private volume?: ISeriesApi<'Histogram'>;
  private index = new Map<number, number>();
  private req = 0;
  private suggTimer: any;
  private before: string | null = null;      // set while viewing a past date

  // ── Live prices ─────────────────────────────────────────────────────────
  private liveSub?: Subscription;
  private statusSub?: Subscription;
  /** Wall-clock ms of the newest tick anywhere on the feed: tells a closed market from a quiet stock. */
  private feedTickAt = 0;
  /** Wall-clock ms of the newest tick for the open symbol. A signal, because the chip reads it. */
  symTickAt = signal(0);
  /**
   * The feed reports the day's total traded volume, not the volume of a tick, so an intraday bar
   * grows by the DIFFERENCE between readings. The first reading after the screen opens only sets
   * this baseline and adds nothing - the alternative is a bar carrying the whole day's volume.
   */
  private prevCumVol: number | null = null;
  private liveClock: any;
  private refetchAt = 0;
  /** Ticks every few seconds so the chip can age its own reading. */
  private clock = signal(0);

  constructor() {
    effect(() => { const t = this.theme.applied(); if (this.chart) this.applyTheme(t); });
  }

  ngAfterViewInit(): void {
    const q = this.route.snapshot.queryParamMap;
    let last: any = {};
    try { last = JSON.parse(localStorage.getItem(LAST_KEY) || '{}'); } catch { last = {}; }
    this.symbol.set((q.get('symbol') || last.symbol || 'RELIANCE').toUpperCase());
    if (this.timeframes.includes(q.get('tf') || last.tf)) this.tf.set(q.get('tf') || last.tf);
    if (['candles', 'bar', 'line', 'area', 'heikin'].includes(last.type)) this.type.set(last.type);
    this.logScale.set(!!last.log);
    if (this.canInd && Array.isArray(last.ind)) this.inds.set(this.toItems(last.ind));
    if (this.canMarker && Array.isArray(last.marks)) this.markOn.set(last.marks.filter((x: any) => Number.isInteger(x)).slice(0, 10));
    // {x:-1, y:8} was the old default (top right, under the read-out): treat it as the new default
    if (last.info && isFinite(last.info.x) && isFinite(last.info.y) && !(last.info.x === -1 && last.info.y === 8)) this.infoPos.set({ x: last.info.x, y: last.info.y });
    if (q.get('scan') === '1') this.readScanOverlay();
    if (this.canStrategy && /^\d{1,12}$/.test(q.get('strategy') || '')) {
      this.stratId.set(Number(q.get('strategy')));
      this.stratRun = /^\d{1,12}$/.test(q.get('run') || '') ? Number(q.get('run')) : null;
      this.panel.set('strategy');
      this.loadStrategies();
    }
    this.query = this.symbol();
    this.chart = createChart(this.plotEl.nativeElement, {
      autoSize: true,
      crosshair: { mode: CrosshairMode.Normal },
      // The licence lets the on-chart mark go only while the notice and the link to
      // tradingview.com sit elsewhere on a page the reader can reach: they are in this
      // screen's footer, and the PNG export stamps them on too.
      layout: { attributionLogo: false, fontSize: 12 },
      localization: { locale: 'en-IN', priceFormatter: (p: number) => this.price(p) },
      rightPriceScale: { mode: this.logScale() ? PriceScaleMode.Logarithmic : PriceScaleMode.Normal, scaleMargins: { top: 0.08, bottom: 0.24 } },
      timeScale: { rightOffset: 4, timeVisible: this.intraday(), secondsVisible: false },
      handleScale: { pinch: true, mouseWheel: true, axisPressedMouseMove: true },
      handleScroll: { horzTouchDrag: true, vertTouchDrag: false, mouseWheel: true, pressedMouseMove: true },
    });
    this.applyTheme(this.theme.applied());
    this.makeSeries();
    this.chart.subscribeCrosshairMove(p => this.onCrosshair(p));
    this.chart.timeScale().subscribeVisibleLogicalRangeChange(r => { this.onRange(r); requestAnimationFrame(() => this.redraw()); });
    this.chart.timeScale().subscribeSizeChange(() => requestAnimationFrame(() => this.redraw()));
    document.addEventListener('fullscreenchange', this.fsChange);
    this.api.get<any>(BASE + '/meta').subscribe({
      next: r => {
        const m = r.data; this.sourceLabel.set(m.source.label); this.demo.set(!!m.source.demo); this.setLag(m.data_lag);
        const cat: IndKind[] = m.indicators || [];
        cat.forEach(k => this.draft[k.kind] = [...k.defaults]);
        this.catalogue.set(cat);
      },
      error: () => {},
    });
    this.loadWatchlist();
    // Prices move during the session: refresh the quotes every minute while the screen is visible.
    this.watchTimer = setInterval(() => { if (document.visibilityState === 'visible') this.loadWatchlist(); }, 60000);
    this.loadLayouts();
    this.loadMine();
    this.loadMarkRules();
    this.loadCm();
    this.load();
    this.startLive();
  }

  /**
   * Joins the chart to the feed the application already runs. Until this existed the chart read
   * /chart/bars once and never again, which is why prices on it never moved.
   */
  private startLive(): void {
    this.livePrices.connect();
    this.liveSub = this.livePrices.quote$.subscribe(q => this.onQuote(q));
    this.statusSub = this.livePrices.status$.subscribe(st => {
      const t = Date.parse(st?.lastTickTime || '');
      if (isFinite(t)) this.feedTickAt = t;
    });
    // The chip says how old the last tick is, so it has to repaint while nothing arrives.
    this.liveClock = setInterval(() => { if (document.visibilityState === 'visible') this.clock.update(v => v + 1); }, 5000);
  }

  ngOnDestroy(): void {
    document.removeEventListener('fullscreenchange', this.fsChange);
    clearTimeout(this.indTimer);
    clearInterval(this.watchTimer);
    window.removeEventListener('pointermove', this.dragMove);
    this.chart?.remove();
    this.ruleWorker.stop();
    clearTimeout(this.cmDraftTimer);
    this.liveSub?.unsubscribe();
    this.statusSub?.unsubscribe();
    clearInterval(this.liveClock);
    this.livePrices.release();
  }

  // ── Loading ────────────────────────────────────────────────────────────

  intraday(): boolean { return ['1m', '5m', '15m', '1H'].includes(this.tf()); }

  /** Loads the newest page (or the page ending at the chosen past date) for the open symbol and timeframe. */
  async load(): Promise<void> {
    const id = ++this.req;
    this.busy.set(true);
    this.error.set(null);
    this.keepNote.set(null);
    this.hover.set(null);
    this.remember();
    try {
      const r = await this.fetch(this.before, PAGE);
      if (id !== this.req) return;
      const d = r.data;
      this.name.set(d.name);
      this.sourceLabel.set(d.source);
      this.demo.set(!!d.demo);
      this.setLag(d.data_lag);
      this.asOf.set(d.as_of);
      this.hasMore.set(!!d.has_more);
      this.lastPartial = !!d.last_partial;
      this.prevCumVol = null;      // the server's volume is the baseline the next tick counts from
      this.symTickAt.set(0);
      this.setBars(d.bars, false);
      this.chart?.timeScale().applyOptions({ timeVisible: this.intraday() });
      this.showLast(this.intraday() ? 150 : 180);
      this.lastHover = -1;
      this.showBar(this.bars().length - 1);
      this.loadIndicators(null);
      this.loadDrawings();
    } catch (e: any) {
      if (id !== this.req) return;
      this.bars.set([]);
      this.setSeriesData();
      this.indData = null;
      this.drawIndicators();
      this.error.set(e?.error?.message || 'The chart could not be loaded. Check the connection and try again.');
    } finally {
      if (id === this.req) this.busy.set(false);
    }
  }

  private fetch(before: string | number | null, limit: number): Promise<any> {
    const params: Record<string, string | number> = { symbol: this.symbol(), tf: this.tf(), limit };
    if (before !== null && before !== undefined && before !== '') params['before'] = before;
    return firstValueFrom(this.api.get<any>(BASE + '/bars', params));
  }

  /** Fetches one page of older candles and puts it in front, keeping the view where it was. */
  async loadOlder(): Promise<boolean> {
    if (this.loadingOlder() || !this.hasMore() || !this.bars().length) return false;
    const id = this.req;
    this.loadingOlder.set(true);
    try {
      const r = await this.fetch(this.bars()[0].t, PAGE);
      if (id !== this.req) return false;
      const older: Bar[] = r.data.bars.filter((b: Bar) => b.t < this.bars()[0].t);
      this.hasMore.set(!!r.data.has_more && older.length > 0);
      if (!older.length) return false;
      const ts = this.chart!.timeScale();
      const vis = ts.getVisibleLogicalRange();
      this.setBars([...older, ...this.bars()], true);
      if (vis) ts.setVisibleLogicalRange({ from: vis.from + older.length, to: vis.to + older.length });
      this.scheduleIndicators();
      return true;
    } catch (e: any) {
      this.keepNote.set('⚠ Older candles could not be loaded: ' + (e?.error?.message || 'connection problem') + '.');
      return false;
    } finally {
      this.loadingOlder.set(false);
    }
  }

  private onRange(r: LogicalRange | null): void {
    if (r && r.from < 40 && this.hasMore() && !this.loadingOlder() && !this.busy()) this.loadOlder();
  }

  private setBars(list: Bar[], keepView: boolean): void {
    this.bars.set(list);
    this.index.clear();
    list.forEach((b, i) => this.index.set(b.t, i));
    this.setSeriesData();
    if (!keepView && !list.length) this.chart?.timeScale().fitContent();
  }

  private setSeriesData(): void {
    if (!this.main || !this.volume) return;
    const list = this.bars();
    const t = this.type();
    const css = this.colors();
    if (t === 'line' || t === 'area') this.main.setData(list.map(b => ({ time: b.t as UTCTimestamp, value: b.c })));
    else {
      const src = t === 'heikin' ? heikinAshi(list) : list;
      this.main.setData(src.map(b => ({ time: b.t as UTCTimestamp, open: b.o, high: b.h, low: b.l, close: b.c })));
    }
    this.volume.setData(list.map(b => ({ time: b.t as UTCTimestamp, value: b.v, color: b.c >= b.o ? css.volUp : css.volDown })));
  }

  // ── Series and theme ───────────────────────────────────────────────────

  private makeSeries(): void {
    if (!this.chart) return;
    if (this.main) this.chart.removeSeries(this.main);
    if (!this.volume) {
      this.volume = this.chart.addSeries(HistogramSeries, { priceScaleId: 'vol', priceFormat: { type: 'volume' }, lastValueVisible: false, priceLineVisible: false });
      this.chart.priceScale('vol').applyOptions({ scaleMargins: { top: 0.8, bottom: 0 } });
    }
    const c = this.colors();
    const common = { lastValueVisible: true, priceLineVisible: true };
    switch (this.type()) {
      case 'bar': this.main = this.chart.addSeries(BarSeries, { ...common, upColor: c.up, downColor: c.down, thinBars: false }); break;
      case 'line': this.main = this.chart.addSeries(LineSeries, { ...common, color: c.line, lineWidth: 2 }); break;
      case 'area': this.main = this.chart.addSeries(AreaSeries, { ...common, lineColor: c.line, topColor: c.areaTop, bottomColor: c.areaBottom, lineWidth: 2 }); break;
      default:     // candles and Heikin Ashi: up candles hollow, down candles filled, so colour is not the only sign
        this.main = this.chart.addSeries(CandlestickSeries, { ...common, upColor: 'rgba(0,0,0,0)', downColor: c.down, borderUpColor: c.up, borderDownColor: c.down, wickUpColor: c.up, wickDownColor: c.down });
    }
    this.setSeriesData();
    requestAnimationFrame(() => this.redraw());
  }

  private colors() {
    const dark = this.theme.applied() === 'dark';
    return dark
      ? { bg: '#0f172a', text: '#cbd5e1', grid: 'rgba(148,163,184,.10)', border: 'rgba(148,163,184,.25)', up: '#22c55e', down: '#ef4444', line: '#60a5fa',
          areaTop: 'rgba(96,165,250,.35)', areaBottom: 'rgba(96,165,250,0)', volUp: 'rgba(34,197,94,.35)', volDown: 'rgba(239,68,68,.35)', cross: '#94a3b8' }
      : { bg: '#ffffff', text: '#334155', grid: 'rgba(100,116,139,.12)', border: 'rgba(100,116,139,.3)', up: '#16a34a', down: '#dc2626', line: '#2563eb',
          areaTop: 'rgba(37,99,235,.28)', areaBottom: 'rgba(37,99,235,0)', volUp: 'rgba(22,163,74,.35)', volDown: 'rgba(220,38,38,.35)', cross: '#64748b' };
  }

  private applyTheme(_: string): void {
    const c = this.colors();
    this.chart?.applyOptions({
      layout: { background: { type: ColorType.Solid, color: c.bg }, textColor: c.text },
      grid: { vertLines: { color: c.grid }, horzLines: { color: c.grid } },
      rightPriceScale: { borderColor: c.border },
      timeScale: { borderColor: c.border },
      crosshair: { vertLine: { color: c.cross, labelBackgroundColor: c.cross }, horzLine: { color: c.cross, labelBackgroundColor: c.cross } },
    });
    if (this.main) this.makeSeries();
  }

  // ── Crosshair read-out ─────────────────────────────────────────────────

  private onCrosshair(p: MouseEventParams): void {
    const list = this.bars();
    if (!list.length) { this.hover.set(null); return; }
    const i = p.time !== undefined ? this.index.get(p.time as number) : list.length - 1;
    if (i !== undefined) { this.lastHover = p.time !== undefined ? i : -1; this.showBar(i); }
  }

  /** The read-out above the chart: the hovered candle, or the last one. */
  private showBar(i: number): void {
    const list = this.bars();
    if (i < 0 || i >= list.length) { this.hover.set(null); this.indRead.set([]); return; }
    this.readIndicators(i);
    const b = list[i];
    const prev = i > 0 ? list[i - 1].c : null;
    const chg = prev ? (b.c - prev) / prev * 100 : null;
    this.hover.set({
      when: this.fmtTime(b.t), o: this.price(b.o), h: this.price(b.h), l: this.price(b.l), c: this.price(b.c), v: this.vol(b.v),
      chg, chgText: chg === null ? '' : `${Math.abs(chg).toFixed(2)}% (${this.price(Math.abs(b.c - prev!))})`,
    });
  }

  // ── Toolbar ────────────────────────────────────────────────────────────

  setTf(t: string): void {
    if (t === this.tf()) return;
    this.tf.set(t);
    if (!this.intraday() && this.hasKey('vwap')) {
      this.inds.set(this.inds().filter(k => k.key !== 'vwap'));
      this.indMsg.set('VWAP was taken off: it starts again each day, so it needs 1m to 1H.');
    }
    this.before = null; this.viewingPast.set(false); this.load();
  }

  setType(t: ChartType): void { this.type.set(t); this.makeSeries(); this.remember(); }

  toggleLog(): void {
    this.logScale.set(!this.logScale());
    this.chart?.priceScale('right').applyOptions({ mode: this.logScale() ? PriceScaleMode.Logarithmic : PriceScaleMode.Normal });
    this.remember();
    requestAnimationFrame(() => this.redraw());
  }

  fit(): void {
    this.chart?.timeScale().fitContent();
    this.chart?.priceScale('right').applyOptions({ autoScale: true });
  }

  private showLast(n: number): void {
    const len = this.bars().length;
    if (!len) return;
    this.chart?.timeScale().setVisibleLogicalRange({ from: Math.max(0, len - n), to: len + 3 });
    this.chart?.priceScale('right').applyOptions({ autoScale: true });
  }

  /** 1M … 5Y: shows that span back from the last candle, loading older candles first when needed. */
  async range(code: string): Promise<void> {
    const r = this.ranges.find(x => x.code === code)!;
    const list = this.bars();
    if (!list.length) return;
    const lastT = list[list.length - 1].t;
    const from = r.days ? lastT - r.days * DAY : -Infinity;
    await this.loadBackTo(from);
    if (!r.days) { this.fit(); return; }
    this.chart?.timeScale().setVisibleRange({ from: Math.max(from, this.bars()[0].t) as UTCTimestamp, to: lastT as UTCTimestamp });
    this.chart?.priceScale('right').applyOptions({ autoScale: true });
  }

  /** Loads older pages until the first candle is at or before {@code t}, or nothing older exists, or the cap is reached. */
  private async loadBackTo(t: number): Promise<void> {
    this.busy.set(true);
    try {
      while (this.bars().length && this.bars()[0].t > t && this.hasMore() && this.bars().length < KEEP_MAX) {
        if (!(await this.loadOlder())) break;
      }
      if (this.bars().length && this.bars()[0].t > t && this.hasMore())
        this.keepNote.set(`ⓘ Showing the newest ${this.bars().length.toLocaleString('en-IN')} candles. Pick a date to see an earlier period.`);
    } finally { this.busy.set(false); }
  }

  /** The date picker: scrolls to the date, loading older candles; for a far past date the chart is reloaded to end there. */
  async jump(): Promise<void> {
    if (!this.goDate || !this.bars().length) return;
    const t = Date.parse(this.goDate + 'T00:00:00Z') / 1000;
    const list = this.bars();
    const lastT = list[list.length - 1].t;
    if (t > lastT + DAY) { this.keepNote.set(`ⓘ There are no candles after ${this.fmtTime(lastT)}.`); return; }
    await this.loadBackTo(t);
    if (this.bars()[0].t > t && this.hasMore()) {
      this.before = new Date((t + DAY) * 1000).toISOString().slice(0, 10);
      this.viewingPast.set(true);
      await this.load();
      return;
    }
    const span = (this.intraday() ? 2 : 120) * DAY;
    this.chart?.timeScale().setVisibleRange({ from: Math.max(t - span / 2, this.bars()[0].t) as UTCTimestamp, to: Math.min(t + span / 2, lastT) as UTCTimestamp });
  }

  backToLatest(): void { this.before = null; this.viewingPast.set(false); this.goDate = ''; this.load(); }

  fullscreen(): void {
    const el = this.wrapEl.nativeElement;
    if (document.fullscreenElement) document.exitFullscreen();
    else if (el.requestFullscreen) el.requestFullscreen().catch(() => this.isFs.set(!this.isFs()));
    else this.isFs.set(!this.isFs());
  }

  private fsChange = () => this.isFs.set(document.fullscreenElement === this.wrapEl?.nativeElement);

  @HostListener('document:keydown.escape') esc(): void {
    if (this.pending) { this.pending = null; this.pendingOn.set(false); this.redraw(); return; }
    if (this.isFs() && !document.fullscreenElement) this.isFs.set(false);
  }

  /** The chart as a PNG, with the stock, timeframe, data source and the education line under it. */
  download(): void {
    if (!this.chart) return;
    const shot = this.chart.takeScreenshot();
    const pad = 46;
    const out = document.createElement('canvas');
    out.width = shot.width;
    out.height = shot.height + pad;
    const g = out.getContext('2d')!;
    const c = this.colors();
    g.fillStyle = c.bg; g.fillRect(0, 0, out.width, out.height);
    g.drawImage(shot, 0, 0);
    const k = shot.width / Math.max(1, this.chart.timeScale().width() + this.chart.priceScale('right').width());
    g.save(); g.scale(k, k); g.lineWidth = 2;
    for (const s of this.shapes()) {
      g.strokeStyle = s.color; g.fillStyle = s.color;
      if (s.kind === 'line') { g.beginPath(); g.moveTo(s.x1, s.y1); g.lineTo(s.x2, s.y2); g.stroke(); }
      else if (s.kind === 'rect') { g.globalAlpha = 0.12; g.fillRect(Math.min(s.x1, s.x2), Math.min(s.y1, s.y2), Math.abs(s.x2 - s.x1), Math.abs(s.y2 - s.y1)); g.globalAlpha = 1; g.strokeRect(Math.min(s.x1, s.x2), Math.min(s.y1, s.y2), Math.abs(s.x2 - s.x1), Math.abs(s.y2 - s.y1)); }
      else { g.font = '600 12.5px system-ui, sans-serif'; g.fillText(s.text || '', s.x1 + 4, s.y1 - 4); }
    }
    g.restore();
    g.fillStyle = c.text; g.font = '600 13px system-ui, sans-serif';
    g.fillText(`${this.symbol()} · ${this.tf()} · ${this.sourceLabel()}${this.asOf() ? ' · as of ' + this.asOf() : ''}`, 10, shot.height + 18);
    g.font = '12px system-ui, sans-serif';
    g.fillText('For education only. Not a buy or sell call. Charts by TradingView Lightweight Charts™.', 10, shot.height + 36);
    const a = document.createElement('a');
    a.href = out.toDataURL('image/png');
    a.download = `${this.symbol()}-${this.tf()}-${new Date().toISOString().slice(0, 10)}.png`;
    a.click();
  }

  // ── Symbol search ──────────────────────────────────────────────────────

  suggest(): void {
    clearTimeout(this.suggTimer);
    this.suggTimer = setTimeout(() => {
      this.api.get<any>(BASE + '/symbols', { q: this.query.trim() }).subscribe({
        next: r => { this.suggestions.set(r.data || []); this.active.set(0); this.showSugg.set(true); },
        error: () => this.suggestions.set([]),
      });
    }, 150);
  }

  searchKey(e: KeyboardEvent): void {
    const list = this.suggestions();
    if (e.key === 'ArrowDown') { this.active.set(Math.min(list.length - 1, this.active() + 1)); e.preventDefault(); }
    else if (e.key === 'ArrowUp') { this.active.set(Math.max(0, this.active() - 1)); e.preventDefault(); }
    else if (e.key === 'Enter' && list.length) { this.pick(list[this.active()] || list[0]); e.preventDefault(); }
    else if (e.key === 'Escape') this.showSugg.set(false);
  }

  closeSoon(): void { setTimeout(() => this.showSugg.set(false), 150); }

  pick(s: Sym): void { this.showSugg.set(false); this.open(s.symbol); }

  open(symbol: string): void {
    this.query = symbol;
    if (symbol === this.symbol() && this.bars().length) return;
    this.symbol.set(symbol);
    this.pending = null;
    this.pendingOn.set(false);
    this.selected.set(null);
    this.drawings.set([]);
    this.before = null;
    this.viewingPast.set(false);
    this.load();
  }

  // ── Watchlist ──────────────────────────────────────────────────────────

  fmtPrice(v: number): string { return v.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }); }

  fmtSigned(v: number | null | undefined): string { return v == null ? '' : (v > 0 ? '+' : '') + this.fmtPrice(v); }

  fmtDay(d: string): string { return new Date(d + 'T00:00:00').toLocaleDateString('en-IN', { day: 'numeric', month: 'short' }); }

  watchTitle(w: WatchItem): string {
    if (!w.available) return 'No stored prices for this stock';
    if (w.quote_status === 'NO_DATA') return 'No stored price yet';
    const vol = w.volume != null ? ' · volume ' + w.volume.toLocaleString('en-IN') : '';
    return `${w.symbol}: last ${this.fmtPrice(w.last!)} on ${w.as_of}${w.in_progress ? ' (session still open)' : ''}${vol}${w.change == null ? ' · no previous close stored' : ''}`;
  }

  private loadWatchlist(): void {
    this.api.get<any>(BASE + '/watchlist').subscribe({
      next: r => { this.watchlist.set(r.data.items || []); this.watchError.set(null); },
      error: e => this.watchError.set(e?.error?.message || 'The watchlist could not be loaded.'),
    });
  }

  addCurrent(): void {
    this.api.post<any>(BASE + '/watchlist', { symbol: this.symbol() }).subscribe({
      next: r => { this.watchlist.set(r.data.items || []); this.watchError.set(null); },
      error: e => this.watchError.set(e?.error?.message || 'Could not add the stock.'),
    });
  }

  removeWatch(symbol: string): void {
    this.api.delete<any>(BASE + '/watchlist/' + encodeURIComponent(symbol)).subscribe({
      next: r => { this.watchlist.set(r.data.items || []); this.watchError.set(null); },
      error: e => this.watchError.set(e?.error?.message || 'Could not remove the stock.'),
    });
  }

  // ── Indicators (values from the server's shared formula module) ───────

  indColour(i: number): string { return this.inds()[i]?.color || IND_COLOURS[i % IND_COLOURS.length]; }

  hasKey(key: string): boolean { return this.inds().some(i => i.key === key); }

  /** Indicators from storage or a layout: bare keys or items, checked. */
  private toItems(list: any[]): IndItem[] {
    const out: IndItem[] = [];
    for (const x of list || []) {
      const key = typeof x === 'string' ? x : (x && typeof x.key === 'string' ? x.key : null);
      if (!key || out.some(o => o.key === key)) continue;
      const color = x && typeof x.color === 'string' && /^#[0-9a-f]{6}$/i.test(x.color) ? x.color.toLowerCase() : undefined;
      const width = x && [1, 2, 3, 4].includes(x.width) ? x.width : 2;
      out.push({ key, color, width, hidden: !!(x && x.hidden) });
    }
    return out.slice(0, 10);
  }

  shownCatalogue(): IndKind[] {
    const q = this.indSearch.trim().toLowerCase();
    return this.catalogue().filter(k => !q || k.label.toLowerCase().includes(q) || k.kind.includes(q));
  }

  shownMine(): MyInd[] {
    const q = this.indSearch.trim().toLowerCase();
    return this.myInds().filter(m => !q || m.name.toLowerCase().includes(q));
  }

  indLabel(key: string): string {
    if (key.startsWith('my:')) return this.myInds().find(m => m.key === key)?.name || 'My indicator';
    const [kind, ...p] = key.split(':');
    const k = this.catalogue().find(c => c.kind === kind);
    return (k ? k.label : kind.toUpperCase()) + (p.length ? ' ' + p.join(', ') : '');
  }

  addInd(k: IndKind): void {
    this.indMsg.set(null);
    const nums = (this.draft[k.kind] || []).map(v => Number(v));
    if (nums.some(v => !isFinite(v))) { this.indMsg.set('Fill in every number.'); return; }
    this.addKey(indKey(k.kind, nums));
  }

  addMine(m: MyInd): void { this.indMsg.set(null); this.addKey(m.key); }

  private addKey(key: string): void {
    if (this.hasKey(key)) { this.indMsg.set(this.indLabel(key) + ' is already on the chart.'); return; }
    if (this.inds().length >= 10) { this.indMsg.set('A chart shows at most 10 indicators.'); return; }
    this.setInds([...this.inds(), { key, width: 2, hidden: false }], true);
  }

  removeInd(key: string): void { this.indMsg.set(null); this.setInds(this.inds().filter(k => k.key !== key), false); }

  /** Colour, width or hidden: drawn again from the values already here. */
  patchInd(i: number, patch: Partial<IndItem>): void {
    this.inds.set(this.inds().map((x, j) => j === i ? { ...x, ...patch } : x));
    this.remember();
    this.drawIndicators();
  }

  startEdit(key: string): void {
    const [, ...p] = key.split(':');
    this.editing.set({ key, nums: p.map(Number) });
  }

  /** New numbers make a new indicator in the same place, with the same colour and width. */
  applyEdit(i: number): void {
    const e = this.editing();
    if (!e) return;
    if (e.nums.some(v => !isFinite(Number(v)))) { this.indMsg.set('Fill in every number.'); return; }
    const key = indKey(e.key.split(':')[0], e.nums.map(Number));
    if (key !== e.key && this.hasKey(key)) { this.indMsg.set(this.indLabel(key) + ' is already on the chart.'); return; }
    this.editing.set(null);
    this.setInds(this.inds().map((x, j) => j === i ? { ...x, key } : x), true);
  }

  /** Changes the list; a list the server refuses is put back as it was, with the server's message. */
  private setInds(list: IndItem[], adding: boolean): void {
    const before = this.inds();
    this.inds.set(list);
    this.remember();
    this.loadIndicators(adding ? before : null);
  }

  private loadMine(): void {
    if (!this.canInd) return;
    this.api.get<any>(BASE + '/builder').subscribe({
      next: r => { this.myInds.set(r.data.items || []); this.myIndsFull.set(r.data.items || []); },
      error: () => this.myInds.set([]),
    });
  }

  private scheduleIndicators(): void {
    clearTimeout(this.indTimer);
    this.indTimer = setTimeout(() => this.loadIndicators(null), 200);
  }

  private async loadIndicators(undo: IndItem[] | null): Promise<void> {
    if (!undo) this.loadMarks();
    const id = ++this.indReq;
    const list = this.canInd ? this.inds().map(i => i.key) : [];
    const bars = this.bars();
    if (!list.length || !bars.length) { this.indData = null; this.drawIndicators(); return; }
    try {
      const r = await firstValueFrom(this.api.get<any>(BASE + '/indicators', {
        symbol: this.symbol(), tf: this.tf(), before: bars[bars.length - 1].t + 1, count: Math.min(bars.length, KEEP_MAX), list: list.join(','),
      }));
      if (id !== this.indReq) return;
      const t: number[] = r.data.t;
      const at = new Map<number, number>();
      t.forEach((x, i) => at.set(x, i));
      this.indData = { t, at, series: r.data.series };
      this.drawIndicators();
    } catch (e: any) {
      if (id !== this.indReq) return;
      this.indMsg.set(e?.error?.message || 'The indicators could not be loaded.');
      this.showInd.set(true);
      if (undo) { this.inds.set(undo); this.remember(); this.loadIndicators(null); }
    }
  }

  /** Puts every shown indicator on the chart: price-pane lines over the candles, others in panes of their own. */
  private drawIndicators(): void {
    const chart = this.chart;
    if (!chart) return;
    for (const s of this.indSeries) chart.removeSeries(s);
    this.indSeries = [];
    while (chart.panes().length > 1) chart.removePane(chart.panes().length - 1);
    const data = this.indData;
    const items = this.inds();
    const shown = (key: string) => { const it = items.find(i => i.key === key); return !!it && !it.hidden; };
    const panes: string[] = [];
    if (data) {
      for (const s of data.series) if (shown(s.key) && s.pane !== 'price' && !panes.includes(s.pane)) panes.push(s.pane);
      for (const s of data.series) {
        if (!shown(s.key)) continue;
        const idx = Math.max(0, items.findIndex(i => i.key === s.key));
        const colour = this.indColour(idx);
        const width = Math.max(1, Math.min(4, items[idx]?.width || 2)) as 1 | 2 | 3 | 4;
        const pane = s.pane === 'price' ? 0 : 1 + panes.indexOf(s.pane);
        const names = Object.keys(s.lines);
        const levels: number[] = s.kind === 'custom' ? ((s as any).levels || []) : (PANE_LEVELS[s.kind] || []);
        names.forEach((line, li) => {
          const vals = s.lines[line];
          const points = data.t.map((t, i) => vals[i] === null ? { time: t as UTCTimestamp } : { time: t as UTCTimestamp, value: vals[i] as number });
          let series: ISeriesApi<SeriesType>;
          if (line === 'histogram') {
            series = chart.addSeries(HistogramSeries, { color: colour, priceLineVisible: false, lastValueVisible: false, priceFormat: { type: 'price', precision: 2, minMove: 0.01 } }, pane);
            series.setData(points.map(p => 'value' in p && p.value !== undefined ? { ...p, color: p.value >= 0 ? 'rgba(20,184,166,.55)' : 'rgba(236,72,153,.55)' } : p));
          } else {
            const custom = s.kind === 'custom';
            const second = !custom && li > 0 && s.kind !== 'bb';
            series = chart.addSeries(LineSeries, {
              color: custom ? ((s as any).colors?.[line] || colour) : (second ? '#64748b' : colour),
              lineWidth: (s.kind === 'bb' && line !== 'middle' ? Math.max(1, width - 1) : width) as 1 | 2 | 3 | 4,
              lineStyle: second ? LineStyle.Dashed : (s.kind === 'bb' && line === 'middle' ? LineStyle.Dotted : LineStyle.Solid),
              priceLineVisible: false, lastValueVisible: pane > 0, crosshairMarkerVisible: false,
            }, pane);
            series.setData(points);
          }
          if (li === 0) for (const lv of levels)
            series.createPriceLine({ price: lv, color: '#94a3b8', lineWidth: 1, lineStyle: LineStyle.Dashed, axisLabelVisible: true, title: '' });
          this.indSeries.push(series);
        });
      }
      // the price pane keeps about four parts in five; each indicator pane gets an equal share of the rest
      chart.panes().forEach((p, i) => p.setStretchFactor(i === 0 ? 4 : 1));
    }
    this.extraPx.set(panes.length * PANE_PX);
    this.showBar(this.lastHover >= 0 && this.lastHover < this.bars().length ? this.lastHover : this.bars().length - 1);
    requestAnimationFrame(() => this.redraw());
  }

  /** The indicator lines of the legend for the bar at index i. */
  private readIndicators(i: number): void {
    const data = this.indData;
    const b = this.bars()[i];
    if (!data || !b) { this.indRead.set([]); return; }
    const j = data.at.get(b.t);
    const items = this.inds();
    this.indRead.set(data.series.filter(s => items.some(it => it.key === s.key && !it.hidden)).map(s => ({
      key: s.key, label: s.label, colour: this.indColour(Math.max(0, items.findIndex(it => it.key === s.key))),
      text: Object.values(s.lines).map(v => j === undefined || v[j] === null ? '–' : this.num(v[j] as number)).join(' / '),
    })));
  }

  private num(v: number): string { return v.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }); }

  // ── Drawings ───────────────────────────────────────────────────────────

  min(a: number, b: number): number { return Math.min(a, b); }
  abs(a: number): number { return Math.abs(a); }

  pickTool(t: DrawType | null): void {
    this.tool.set(this.tool() === t ? null : t);
    this.selected.set(null);
    this.pending = null;
    this.pendingOn.set(false);
    this.toolMsg.set(null);
    this.redraw();
  }

  drawLabel(d: Drawing): string {
    const name = DRAW_TOOLS.find(x => x.type === d.type)?.label || d.type;
    const when = this.fmtTime(d.points[0].t).replace(' IST', '');
    if (d.type === 'hline' || d.type === 'hray') return `${name} at ${this.price(d.points[0].p)}`;
    if (d.type === 'text') return `${name}: "${d.text}"`;
    if (d.type === 'fib' || d.type === 'fibext' || d.type === 'measure') return `${name} ${this.price(d.points[0].p)} to ${this.price(d.points[1].p)}`;
    return `${name}, ${when}`;
  }

  /** The time and price under a point of the drawing layer, or null outside the candles. */
  private pointAt(e: PointerEvent): DrawPoint | null {
    if (!this.chart || !this.main) return null;
    const box = this.svgEl.nativeElement.getBoundingClientRect();
    const x = e.clientX - box.left, y = e.clientY - box.top;
    const l = this.chart.timeScale().coordinateToLogical(x);
    const p = this.main.coordinateToPrice(y);
    const t = l === null ? null : timeOfLogical(this.bars().map(b => b.t), l);
    if (t === null || p === null || !(p > 0)) return null;
    return { t, p: Math.round(p * 100) / 100 };
  }

  drawDown(e: PointerEvent): void {
    const tool = this.tool();
    if (!tool) return;
    e.preventDefault();
    const pt = this.pointAt(e);
    if (!pt) return;
    const spec = DRAW_TOOLS.find(d => d.type === tool)!;
    if (spec.points === 2 && !this.pending) { this.pending = pt; this.pendingOn.set(true); this.redraw(); return; }
    const d: Drawing = { type: tool, points: spec.points === 2 ? [this.pending!, pt] : [pt], color: this.colour() };
    if (tool === 'text') {
      const text = this.noteText.trim();
      if (!text) { this.toolMsg.set('Write the note first, then tap the chart.'); return; }
      if (!wordAllowed(text)) { this.toolMsg.set(WORD_MESSAGE); return; }
      d.text = text;
    }
    this.pending = null;
    this.pendingOn.set(false);
    this.toolMsg.set(null);
    this.saveDrawings([...this.drawings(), d]);
  }

  drawMove(e: PointerEvent): void {
    if (!this.pending) return;
    this.hoverPt = this.pointAt(e);
    this.redraw();
  }

  removeDrawing(i: number): void {
    if (this.drawings()[i]?.locked) { this.drawMsg.set('This drawing is locked. Unlock it first.'); return; }
    this.selected.set(null);
    this.saveDrawings(this.drawings().filter((_, j) => j !== i));
  }

  clearDrawings(): void {
    const locked = this.drawings().filter(d => d.locked).length;
    const n = this.drawings().length - locked;
    if (!n) { this.drawMsg.set('Every drawing is locked. Unlock one first.'); return; }
    if (!confirm(`Remove ${n} drawing${n === 1 ? '' : 's'} on ${this.symbol()}?${locked ? ` ${locked} locked one${locked === 1 ? ' stays' : 's stay'}.` : ''} You can undo this.`)) return;
    this.selected.set(null);
    this.saveDrawings(this.drawings().filter(d => d.locked));
  }

  /** Colour, lock or note text of the selected drawing. A locked drawing only takes "unlock". */
  changeSelected(patch: Partial<Drawing>): void {
    const i = this.selected();
    if (i === null) return;
    const d = this.drawings()[i];
    if (!d || (d.locked && !('locked' in patch))) return;
    this.saveDrawings(this.drawings().map((x, j) => j === i ? { ...x, ...patch } : x));
  }

  changeSelectedText(text: string): void {
    const t = (text || '').trim();
    if (!t) { this.toolMsg.set('A note needs text.'); return; }
    if (!wordAllowed(t)) { this.toolMsg.set(WORD_MESSAGE); return; }
    this.toolMsg.set(null);
    this.changeSelected({ text: t });
  }

  undo(): void {
    const prev = this.undoStack.pop();
    if (!prev) return;
    this.redoStack.push(this.drawings());
    this.selected.set(null);
    this.saveDrawings(prev, false);
  }

  redo(): void {
    const next = this.redoStack.pop();
    if (!next) return;
    this.undoStack.push(this.drawings());
    this.selected.set(null);
    this.saveDrawings(next, false);
  }

  @HostListener('document:keydown', ['$event']) keys(e: KeyboardEvent): void {
    const tag = (e.target as HTMLElement)?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || !this.canDraw) return;
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') { e.preventDefault(); e.shiftKey ? this.redo() : this.undo(); }
    else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'y') { e.preventDefault(); this.redo(); }
    else if ((e.key === 'Delete' || e.key === 'Backspace') && this.selected() !== null) { e.preventDefault(); this.removeDrawing(this.selected()!); }
  }

  /** Bar position and price under the pointer. */
  private posAt(e: PointerEvent): { l: number; p: number } | null {
    if (!this.chart || !this.main) return null;
    const box = this.svgEl.nativeElement.getBoundingClientRect();
    const l = this.chart.timeScale().coordinateToLogical(e.clientX - box.left);
    const p = this.main.coordinateToPrice(e.clientY - box.top);
    return l === null || p === null ? null : { l, p };
  }

  /** Selects a drawing; unless it is locked, dragging moves it (saved when let go). */
  grab(e: PointerEvent, di: number): void {
    e.preventDefault();
    e.stopPropagation();
    this.selected.set(di);
    this.redraw();
    const d = this.drawings()[di];
    const at = this.posAt(e);
    if (!d || d.locked || !at) return;
    this.drag = { di, l: at.l, p: at.p, orig: d, moved: false };
    window.addEventListener('pointermove', this.dragMove);
    window.addEventListener('pointerup', this.dragEnd, { once: true });
  }

  private dragMove = (e: PointerEvent) => {
    const g = this.drag;
    const at = g && this.posAt(e);
    if (!g || !at) return;
    const ts = this.bars().map(b => b.t);
    const dl = at.l - g.l, dp = at.p - g.p;
    const moved: Drawing = { ...g.orig, points: g.orig.points.map(pt => {
      const l = logicalOf(ts, pt.t);
      const t = l === null ? pt.t : (timeOfLogical(ts, l + dl) ?? pt.t);
      return { t, p: Math.max(0.01, Math.round((pt.p + dp) * 100) / 100) };
    }) };
    g.moved = true;
    this.drawings.set(this.drawings().map((x, j) => j === g.di ? moved : x));
    this.redraw();
  };

  private dragEnd = () => {
    window.removeEventListener('pointermove', this.dragMove);
    const g = this.drag;
    this.drag = null;
    if (!g || !g.moved) return;
    const now = this.drawings();
    this.drawings.set(now.map((x, j) => j === g.di ? g.orig : x));      // so undo returns to where it was
    this.saveDrawings(now);
  };

  private loadDrawings(): void {
    const sym = this.symbol();
    this.undoStack = [];
    this.redoStack = [];
    this.selected.set(null);
    this.api.get<any>(BASE + '/drawings', { symbol: sym }).subscribe({
      next: r => {
        if (sym !== this.symbol()) return;
        this.drawings.set(r.data.items || []); this.drawMsg.set(null); this.redraw();
        const pend = this.layoutDrawings;
        if (pend && pend.symbol === sym) {
          this.layoutDrawings = null;
          const same = JSON.stringify(pend.items) === JSON.stringify(this.drawings());
          if (!same && this.canDraw && (!this.drawings().length || confirm(`Show the layout's ${pend.items.length} drawing${pend.items.length === 1 ? '' : 's'} in place of the ${this.drawings().length} now on ${sym}? You can undo this.`)))
            this.saveDrawings(pend.items);
        }
      },
      error: e => { this.drawings.set([]); this.drawMsg.set(e?.error?.message || 'The drawings could not be loaded.'); this.redraw(); },
    });
  }

  private saveDrawings(items: Drawing[], record = true): void {
    const before = this.drawings();
    if (record) { this.undoStack.push(before); if (this.undoStack.length > 50) this.undoStack.shift(); this.redoStack = []; }
    this.drawings.set(items);
    this.redraw();
    this.api.put<any>(BASE + '/drawings/' + encodeURIComponent(this.symbol()), { items }).subscribe({
      next: r => { this.drawings.set(r.data.items || []); this.drawMsg.set(null); this.redraw(); },
      error: e => { if (record) this.undoStack.pop(); this.drawings.set(before); this.drawMsg.set(e?.error?.message || 'The drawing could not be saved.'); this.redraw(); },
    });
  }

  /** Places every drawing (and the one being drawn) in pixels for the current view. */
  redraw(): void {
    const chart = this.chart, main = this.main;
    if (!chart || !main) return;
    const w = chart.timeScale().width(), h = chart.paneSize(0).height;
    this.svgW.set(w); this.svgH.set(h);
    const ts = this.bars().map(b => b.t);
    const x = (t: number) => { const l = logicalOf(ts, t); return l === null ? null : chart.timeScale().logicalToCoordinate(l as any); };
    const y = (p: number) => main.priceToCoordinate(p);
    const out: Shape[] = [];
    const place = (d: Drawing, preview: boolean, di: number) => {
      const [a, b] = d.points;
      const xa = x(a.t), ya = y(a.p);
      switch (d.type) {
        case 'hline': if (ya !== null) out.push({ kind: 'line', x1: 0, y1: ya, x2: w, y2: ya, color: d.color, preview, di }); break;
        case 'vline': if (xa !== null) out.push({ kind: 'line', x1: xa, y1: 0, x2: xa, y2: h, color: d.color, preview, di }); break;
        case 'text': if (xa !== null && ya !== null) out.push({ kind: 'text', x1: xa, y1: ya, x2: xa, y2: ya, color: d.color, text: d.text, preview, di }); break;
        case 'hray': if (ya !== null && xa !== null) out.push({ kind: 'line', x1: xa, y1: ya, x2: w, y2: ya, color: d.color, preview, di }); break;
        case 'ray': case 'eline': case 'arrow': {
          const xb = x(b.t), yb = y(b.p);
          if (xa === null || ya === null || xb === null || yb === null) break;
          // A ray carries on past its second point; an extended line past both. The far end is
          // found by running the slope out to the edge of the pane rather than guessing a length.
          const far = (fx: number, fy: number, tx: number, ty: number) => {
            const dx = tx - fx, dy = ty - fy;
            if (dx === 0) return { x: tx, y: dy >= 0 ? h : 0 };
            const k = dx > 0 ? (w - tx) / dx : (0 - tx) / dx;
            return { x: dx > 0 ? w : 0, y: ty + dy * k };
          };
          if (d.type === 'eline') {
            const back = far(xb, yb, xa, ya);
            out.push({ kind: 'line', x1: back.x, y1: back.y, x2: xb, y2: yb, color: d.color, preview, di });
          }
          if (d.type === 'arrow') {
            out.push({ kind: 'line', x1: xa, y1: ya, x2: xb, y2: yb, color: d.color, preview, di });
            // The head: two short barbs turned back along the shaft, so no new shape kind is needed.
            const ang = Math.atan2(yb - ya, xb - xa), len = 11, spread = 0.42;
            for (const t of [ang + Math.PI - spread, ang + Math.PI + spread])
              out.push({ kind: 'line', x1: xb, y1: yb, x2: xb + Math.cos(t) * len, y2: yb + Math.sin(t) * len, color: d.color, preview, di });
            break;
          }
          const fwd = far(xa, ya, xb, yb);
          out.push({ kind: 'line', x1: xa, y1: ya, x2: fwd.x, y2: fwd.y, color: d.color, preview, di });
          break;
        }
        case 'measure': {
          // Measurement only: how far apart the two points are, in price, per cent and candles.
          const xb = x(b.t), yb = y(b.p);
          if (xa === null || ya === null || xb === null || yb === null) break;
          out.push({ kind: 'rect', x1: xa, y1: ya, x2: xb, y2: yb, color: d.color, preview, di });
          const diff = b.p - a.p;
          const pct = a.p > 0 ? (diff / a.p) * 100 : 0;
          const ia = ts.indexOf(a.t), ib = ts.indexOf(b.t);
          const span = ia >= 0 && ib >= 0 ? Math.abs(ib - ia) : 0;
          const sign = diff >= 0 ? '+' : '\u2212';
          out.push({ kind: 'label', x1: Math.min(xa, xb), y1: Math.min(ya, yb), x2: xa, y2: ya, color: d.color,
            text: sign + this.price(Math.abs(diff)) + '  ' + sign + Math.abs(pct).toFixed(2) + '%  ' + span + ' candle' + (span === 1 ? '' : 's'),
            preview, di });
          break;
        }
        case 'fibext': {
          const xb = x(b.t);
          if (xa === null || xb === null) break;
          const left = Math.min(xa, xb), right = Math.max(xa, xb);
          out.push({ kind: 'line', x1: xa, y1: y(a.p) ?? 0, x2: xb, y2: y(b.p) ?? 0, color: d.color, preview, di, dashed: true });
          for (const lv of FIB_EXT_LEVELS) {
            const price = a.p + (b.p - a.p) * lv, yy = y(price);
            if (yy === null) continue;
            out.push({ kind: 'line', x1: left, y1: yy, x2: right + (right - left) * 0.6, y2: yy, color: d.color, preview, di });
            out.push({ kind: 'label', x1: left, y1: yy, x2: left, y2: yy, color: d.color, text: `${(lv * 100).toFixed(1).replace('.0', '')}%  ${this.price(price)}`, preview, di });
          }
          break;
        }
        case 'fib': {
          const xb = x(b.t);
          if (xa === null || xb === null) break;
          const left = Math.min(xa, xb), right = Math.max(xa, xb);
          out.push({ kind: 'line', x1: xa, y1: y(a.p) ?? 0, x2: xb, y2: y(b.p) ?? 0, color: d.color, preview, di, dashed: true });
          for (const lv of FIB_LEVELS) {
            const price = a.p + (b.p - a.p) * lv, yy = y(price);
            if (yy === null) continue;
            out.push({ kind: 'line', x1: left, y1: yy, x2: right, y2: yy, color: d.color, preview, di });
            out.push({ kind: 'label', x1: left, y1: yy, x2: left, y2: yy, color: d.color, text: `${(lv * 100).toFixed(1).replace('.0', '')}%  ${this.price(price)}`, preview, di });
          }
          break;
        }
        default: {
          const xb = x(b.t), yb = y(b.p);
          if (xa !== null && ya !== null && xb !== null && yb !== null)
            out.push({ kind: d.type === 'rect' ? 'rect' : 'line', x1: xa, y1: ya, x2: xb, y2: yb, color: d.color, preview, di });
        }
      }
    };
    this.drawings().forEach((d, i) => place(d, false, i));
    const tool = this.tool();
    if (this.pending && this.hoverPt && tool) place({ type: tool, points: [this.pending, this.hoverPt], color: this.colour() }, true, -1);
    else if (this.pending && tool) place({ type: 'text', points: [this.pending], color: this.colour(), text: '•' }, true, -1);
    this.shapes.set(out);
    this.placeMarks();
  }

  // ── Layouts ────────────────────────────────────────────────────────────

  private loadLayouts(): void {
    this.api.get<any>(BASE + '/layouts').subscribe({
      next: r => this.layouts.set(r.data.items || []),
      error: () => this.layouts.set([]),
    });
  }

  private layoutSettings() {
    return { symbol: this.symbol(), tf: this.tf(), type: this.type(), log: this.logScale(), indicators: this.inds(), drawings: this.drawings() };
  }

  applyLayout(id: number | null): void {
    this.layoutId.set(id);
    this.layoutMsg.set(null);
    const l = this.layouts().find(x => x.id === id);
    if (!l) return;
    const s = l.settings;
    if (s.type !== this.type()) this.setType(s.type);
    if (!!s.log !== this.logScale()) this.toggleLog();
    this.inds.set(this.canInd ? this.toItems(s.indicators || []) : []);
    this.remember();
    const sym = s.symbol || this.symbol();
    if (s.drawings) this.layoutDrawings = { symbol: sym, items: s.drawings };
    const changeSym = sym !== this.symbol();
    if (changeSym) { this.symbol.set(sym); this.query = sym; }
    if (changeSym || s.tf !== this.tf()) { this.tf.set(s.tf); this.before = null; this.viewingPast.set(false); this.load(); }
    else { this.loadIndicators(null); if (s.drawings) this.loadDrawings(); }
    this.layoutMsg.set(`✓ Layout "${l.name}" applied.`);
  }

  saveLayoutAs(): void {
    const name = this.layoutName.trim();
    if (!name) { this.layoutMsg.set('⚠ Give the layout a name.'); return; }
    if (!wordAllowed(name)) { this.layoutMsg.set('⚠ ' + WORD_MESSAGE); return; }
    this.api.post<any>(BASE + '/layouts', { name, settings: this.layoutSettings() }).subscribe({
      next: r => {
        this.layouts.set(r.data.items || []);
        this.layoutId.set(this.layouts().find(l => l.name.toLowerCase() === name.replace(/\s+/g, ' ').toLowerCase())?.id ?? null);
        this.savingAs.set(false);
        this.layoutMsg.set(`✓ Layout "${name}" saved.`);
      },
      error: e => this.layoutMsg.set('⚠ ' + (e?.error?.message || 'The layout could not be saved.')),
    });
  }

  saveLayout(): void {
    const l = this.layouts().find(x => x.id === this.layoutId());
    if (!l) return;
    this.api.put<any>(BASE + '/layouts/' + l.id, { settings: this.layoutSettings() }).subscribe({
      next: r => { this.layouts.set(r.data.items || []); this.layoutMsg.set(`✓ Layout "${l.name}" updated.`); },
      error: e => this.layoutMsg.set('⚠ ' + (e?.error?.message || 'The layout could not be saved.')),
    });
  }

  deleteLayout(): void {
    const l = this.layouts().find(x => x.id === this.layoutId());
    if (!l || !confirm(`Delete the layout "${l.name}"? This cannot be undone.`)) return;
    this.api.delete<any>(BASE + '/layouts/' + l.id).subscribe({
      next: r => { this.layouts.set(r.data.items || []); this.layoutId.set(null); this.layoutMsg.set(`✓ Layout "${l.name}" deleted.`); },
      error: e => this.layoutMsg.set('⚠ ' + (e?.error?.message || 'The layout could not be deleted.')),
    });
  }

  // ── Helpers ────────────────────────────────────────────────────────────

  /** Symbols as the feed and the chart each spell them, reduced to the part that must match. */
  private sameSym(a: any, b: any): boolean {
    const n = (v: any) => String(v || '').toUpperCase().replace(/\.(NS|BO)$/, '').replace(/-(EQ|BE|BZ|SM|ST)$/, '').replace(/\s+/g, '');
    return !!n(a) && n(a) === n(b);
  }

  /** IST wall-clock seconds - the same stamp the server puts on a bar, whatever zone the browser is in. */
  private nowIst(): number { return Math.floor(Date.now() / 1000) + 19800; }

  /**
   * A live price may only touch the chart when it is the chart's own subject. The 30-day lag
   * exists precisely so nothing after the cut-off is shown, the demo provider is a fixture, and a
   * past page is a past page.
   */
  private liveAllowed(): boolean {
    return this.lagDays() === 0 && !this.demo() && !this.viewingPast() && this.before === null;
  }

  private onQuote(q: any): void {
    const now = Date.now();
    if (now > this.feedTickAt) this.feedTickAt = now;   // a tick is itself proof the feed is awake
    if (!this.liveAllowed()) return;
    if (!this.sameSym(q?.symbol, this.symbol()) && !this.sameSym(q?.tradingSymbol, this.symbol())) return;
    const ltp = Number(q?.ltp ?? q?.currentPrice);
    if (!isFinite(ltp) || ltp <= 0) return;
    this.symTickAt.set(now);

    // Always read the volume, even on a tick that changes no bar, or the next difference would
    // carry the readings in between.
    const cum = Number(q?.volume);
    let dv = 0;
    if (isFinite(cum) && cum >= 0) {
      if (this.prevCumVol !== null && cum > this.prevCumVol) dv = cum - this.prevCumVol;
      this.prevCumVol = cum;
    }

    const list = [...this.bars()];
    if (!list.length) return;
    const i = list.length - 1;
    const last = list[i];
    const tf = this.tf();

    if (tf === '1D') {
      // A daily bar is stamped at the session date, midnight. The tick carries the day's own
      // open, high, low and total volume, so today's bar is read off the quote rather than
      // folded together here.
      const dayT = Math.floor(this.nowIst() / 86400) * 86400;
      if (dayT < last.t) return;
      const mine = last.t === dayT;
      const o = Number(q?.open), h = Number(q?.high), l = Number(q?.low);
      const bar: Bar = {
        t: dayT,
        o: isFinite(o) && o > 0 ? o : (mine ? last.o : ltp),
        h: Math.max(isFinite(h) && h > 0 ? h : 0, ltp, mine ? last.h : 0),
        l: Math.min(isFinite(l) && l > 0 ? l : ltp, ltp, mine ? last.l : ltp),
        c: ltp,
        v: isFinite(cum) && cum > 0 ? cum : (mine ? last.v : 0),
      };
      if (mine) list[i] = bar; else { list.push(bar); this.lastPartial = true; }
    } else if (this.intraday()) {
      // Never invent an intraday bucket: the server counts them from 09:15 and clips them at the
      // close, and a bar on the wrong grid is worse than no live bar at all. While the last bar
      // is still open its price is folded in; once its time has passed, the server is asked for
      // the next one.
      const step = STEP_SECONDS[tf] || 60;
      if (!this.lastPartial || this.nowIst() >= last.t + step) { this.refetchBars(); return; }
      list[i] = { ...last, h: Math.max(last.h, ltp), l: Math.min(last.l, ltp), c: ltp, v: last.v + dv };
    } else {
      // A week or a month in progress: price only. Its volume is a sum of whole sessions, and
      // today's running total cannot be put back into that sum without double counting.
      if (!this.lastPartial) return;
      list[i] = { ...last, h: Math.max(last.h, ltp), l: Math.min(last.l, ltp), c: ltp };
    }
    this.setBars(list, true);
  }

  /** Quietly replaces the bars so the server mints the new bucket on its own grid. Keeps the view. */
  private async refetchBars(): Promise<void> {
    const now = Date.now();
    if (now - this.refetchAt < 20000 || this.busy()) return;
    this.refetchAt = now;
    const id = this.req;
    try {
      const r = await this.fetch(null, PAGE);
      if (id !== this.req) return;
      this.lastPartial = !!r.data.last_partial;
      this.hasMore.set(!!r.data.has_more);
      this.asOf.set(r.data.as_of);
      this.prevCumVol = null;          // the server's figure is the new baseline
      this.setBars(r.data.bars, true);
    } catch { /* the chip already says the feed is quiet; the next tick tries again */ }
  }

  /** What the chip says, and why. Only ever reports what this screen can actually know. */
  liveState = computed(() => {
    this.clock();
    if (this.demo()) return { k: 'warn', t: 'Demo data' };
    if (this.lagDays() > 0) return { k: 'warn', t: 'Delayed ' + this.lagDays() + ' days' };
    if (this.viewingPast()) return { k: 'warn', t: 'Past date' };
    const conn = this.livePrices.connectionState();
    if (conn === 'connecting') return { k: 'off', t: 'Connecting' };
    if (conn !== 'connected') return { k: 'off', t: 'Disconnected' };
    const seen = this.symTickAt();
    if (seen && Date.now() - seen < 90000) return { k: 'live', t: 'Live' };
    if (Date.now() - this.feedTickAt > 120000) return { k: 'off', t: 'Market closed' };
    return { k: 'wait', t: 'Waiting for prices' };
  });

  private setLag(l: any): void {
    if (!l) return;
    this.lagDays.set(l.lag_days || 0);
    this.cutOff.set(l.lag_days > 0 ? l.cut_off : null);
  }

  private remember(): void {
    try { localStorage.setItem(LAST_KEY, JSON.stringify({ symbol: this.symbol(), tf: this.tf(), type: this.type(), log: this.logScale(), ind: this.inds(), marks: this.markOn(), info: this.infoPos() })); } catch { /* storage full or blocked */ }
  }

  // ── Phases 4 to 6 ──────────────────────────────────────────────────────

  togglePanel(p: 'markers' | 'strategy' | 'alerts'): void {
    this.panel.set(this.panel() === p ? null : p);
    if (this.panel() === 'strategy') this.loadStrategies();
    if (this.panel() === 'alerts') this.loadAlerts();
    if (this.panel() === 'markers') this.loadMarkRules();
  }

  private static readonly COND_OPS = ['gt', 'lt', 'cross_above', 'cross_below', 'and', 'or', 'not'];
  conditionsOf(def: any): { id: string; name: string }[] {
    return (def?.steps || []).filter((s: any) => ChartComponent.COND_OPS.includes(s.op)).map((s: any) => ({ id: s.id, name: s.name }));
  }

  shapeIcon(s: string): string {
    return ({ arrow_up: '⬆', arrow_down: '⬇', triangle_up: '▲', triangle_down: '▼', circle: '●', square: '■', diamond: '◆', flag: '⚑', cross: '✕' } as any)[s] || '•';
  }
  shapeName(s: string): string { return s.replace('_', ' ').replace(/^./, c => c.toUpperCase()); }
  colourName(c: string): string { return ({ '#2563eb': 'Blue', '#64748b': 'Grey', '#8b5cf6': 'Violet', '#14b8a6': 'Teal', '#f59e0b': 'Amber', '#ec4899': 'Pink' } as any)[c] || c; }
  condName(r: MarkRule): string { return r.conditions.find(c => c.id === r.step)?.name || 'condition'; }

  private loadMarkRules(): void {
    if (!this.canMarker) return;
    this.api.get<any>(BASE + '/markers').subscribe({
      next: r => {
        const d = r.data;
        this.markRules.set(d.items || []);
        this.markTemplates.set(d.templates || []);
        this.markOpts.set({ shapes: d.shapes || [], colours: d.colours || [] });
        const ids = new Set((d.items || []).map((x: MarkRule) => x.id));
        const on = this.markOn().filter(id => ids.has(id));
        if (on.length !== this.markOn().length) { this.markOn.set(on); this.remember(); }
      },
      error: () => this.markRules.set([]),
    });
  }

  toggleMark(id: number): void {
    const on = this.markOn();
    if (!on.includes(id) && on.length >= 10) { this.markMsg.set('⚠ A chart shows at most 10 marker rules.'); return; }
    this.markOn.set(on.includes(id) ? on.filter(x => x !== id) : [...on, id]);
    this.remember();
    this.loadMarks();
  }

  newMark(): void {
    const t = this.markTemplates()[0];
    this.markMsg.set(null);
    this.markForm.set({ id: null, name: t ? t.name : '', source: t ? 'tpl:' + t.key : '', definition: t ? t.definition : null,
      step: t ? this.conditionsOf(t.definition).slice(-1)[0]?.id || '' : '', style: { shape: 'arrow_up', position: 'below', color: '#2563eb', size: 'medium', label: '' } });
  }

  editMark(r: MarkRule): void {
    this.markMsg.set(null);
    this.markForm.set({ id: r.id, name: r.name, source: 'keep', definition: r.definition, step: r.step, style: { ...r.style } });
  }

  pickMarkSource(src: string): void {
    const f = this.markForm();
    if (!f) return;
    let def: any = null, name = f.name;
    if (src.startsWith('tpl:')) { const t = this.markTemplates().find(x => x.key === src.slice(4)); def = t?.definition; if (!f.id && t) name = t.name; }
    else if (src.startsWith('my:')) { const m = this.myIndsFull().find(x => x.id === Number(src.slice(3))); def = m?.definition; if (!f.id && m) name = m.name; }
    else if (src === 'keep') def = this.markRules().find(x => x.id === f.id)?.definition;
    const conds = this.conditionsOf(def);
    this.markForm.set({ ...f, source: src, definition: def, name, step: conds.slice(-1)[0]?.id || '' });
  }

  formConditions(): { id: string; name: string }[] { return this.conditionsOf(this.markForm()?.definition); }
  formConditionName(): string { const f = this.markForm(); return this.formConditions().find(c => c.id === f?.step)?.name || 'none picked'; }

  saveMark(): void {
    const f = this.markForm();
    if (!f) return;
    if (!f.name.trim()) { this.markMsg.set('⚠ Give the rule a name.'); return; }
    if (!wordAllowed(f.name) || !wordAllowed(f.style.label)) { this.markMsg.set('⚠ ' + WORD_MESSAGE); return; }
    if (!f.definition || !f.step) { this.markMsg.set('⚠ Pick a condition.'); return; }
    const body = { name: f.name.trim(), definition: f.definition, step: f.step, style: f.style };
    const req = f.id ? this.api.put<any>(`${BASE}/markers/${f.id}`, body) : this.api.post<any>(BASE + '/markers', body);
    req.subscribe({
      next: r => {
        this.markRules.set(r.data.list.items || []);
        this.markForm.set(null);
        this.markMsg.set(`✓ "${body.name}" saved.`);
        const id = r.data.id;
        if (id && !this.markOn().includes(id) && this.markOn().length < 10) { this.markOn.set([...this.markOn(), id]); this.remember(); }
        this.loadMarks();
      },
      error: e => this.markMsg.set('⚠ ' + (e?.error?.message || 'The rule could not be saved.')),
    });
  }

  deleteMark(r: MarkRule): void {
    if (!confirm(`Delete the marker rule "${r.name}"? Its Telegram alerts are removed too. This cannot be undone.`)) return;
    this.api.delete<any>(`${BASE}/markers/${r.id}`).subscribe({
      next: res => { this.markRules.set(res.data.list.items || []); this.markOn.set(this.markOn().filter(x => x !== r.id)); this.remember(); this.loadMarks(); this.markMsg.set(`✓ "${r.name}" deleted.`); },
      error: e => this.markMsg.set('⚠ ' + (e?.error?.message || 'Could not delete.')),
    });
  }

  /** Markers and the strategy for the candles on screen (the same window as the indicators). */
  private async loadMarks(): Promise<void> {
    const id = ++this.markReq;
    const bars = this.bars();
    if (!bars.length) { this.markData.set([]); this.cmRes.set({}); this.placeMarks(); return; }
    const win = { symbol: this.symbol(), tf: this.tf(), before: bars[bars.length - 1].t + 1, count: Math.min(bars.length, KEEP_MAX) };
    if (this.canMarker && this.markOn().length) {
      try {
        const r = await firstValueFrom(this.api.get<any>(BASE + '/markers/run', { ...win, rules: this.markOn().join(',') }));
        if (id !== this.markReq) return;
        this.markData.set(r.data.rules || []);
      } catch (e: any) {
        if (id !== this.markReq) return;
        this.markData.set([]);
        this.markMsg.set('⚠ ' + (e?.error?.message || 'The markers could not be loaded.'));
      }
    } else this.markData.set([]);
    if (this.canMarker || this.scanOverlay()) await this.runCm(id);
    if (id !== this.markReq) return;
    if (this.canStrategy && this.stratId()) await this.runStrategy(id);
    this.placeMarks();
  }

  private loadStrategies(): void {
    this.api.get<any>(BASE + '/strategies', { tf: this.tf() }).subscribe({
      next: r => this.strategies.set(r.data.items || []),
      error: e => this.stratMsg.set('⚠ ' + (e?.error?.message || 'The strategies could not be loaded.')),
    });
  }

  pickStrategy(id: number | null): void {
    this.stratId.set(id);
    this.stratIgnore = [];
    this.stratRun = null;
    this.stratNeeds.set([]);
    this.stratRes.set(null);
    this.stratMsg.set(null);
    if (id) this.loadMarks(); else this.placeMarks();
  }

  clearStrategy(): void { this.pickStrategy(null); }

  ignoreNeeds(): void {
    this.stratIgnore = [...this.stratIgnore, ...this.stratNeeds().map(n => n.column)];
    this.stratNeeds.set([]);
    this.loadMarks();
  }

  private async runStrategy(reqId: number): Promise<void> {
    const bars = this.bars();
    const params: Record<string, string | number> = { symbol: this.symbol(), tf: this.tf(), before: bars[bars.length - 1].t + 1, count: Math.min(bars.length, KEEP_MAX) };
    if (this.stratIgnore.length) params['ignore'] = this.stratIgnore.join(',');
    if (this.stratRun) params['run'] = this.stratRun;
    try {
      const r = await firstValueFrom(this.api.get<any>(`${BASE}/strategies/${this.stratId()}/run`, params));
      if (reqId !== this.markReq) return;
      const d = r.data;
      this.stratMsg.set(null);
      if (!d.ok) { this.stratNeeds.set(d.needs || []); this.stratRes.set(null); return; }
      this.stratNeeds.set([]);
      this.stratRes.set(d);
    } catch (e: any) {
      if (reqId !== this.markReq) return;
      this.stratRes.set(null);
      this.stratMsg.set('⚠ ' + (e?.error?.message || 'The strategy could not be run on this chart.'));
    }
  }

  compareCols(): string[] {
    const r = this.stratRes();
    return Object.keys(r?.last?.values || {});
  }

  fmtVal(v: any): string {
    if (v === null || v === undefined || v === '') return '–';
    return typeof v === 'number' ? v.toLocaleString('en-IN', { maximumFractionDigits: 2 }) : String(v);
  }

  /** Positions every mark from the loaded results; called on every redraw (scroll, zoom, resize). */
  private placeMarks(): void {
    const chart = this.chart, main = this.main;
    if (!chart || !main) { this.marks.set([]); return; }
    const ts = chart.timeScale();
    const out: Mark[] = [];
    const sizes: Record<string, number> = { small: 4.5, medium: 6.5, large: 9 };
    const vr = ts.getVisibleLogicalRange();
    let visible = 0;
    const put = (key: string, t: number, st: MarkStyle, tip: string[]) => {
      const i = this.index.get(t);
      if (i === undefined) return;
      if (vr && i >= vr.from && i <= vr.to) visible++;
      const b = this.bars()[i];
      const x = ts.logicalToCoordinate(i as any);
      if (x === null || x < -20 || x > this.svgW() + 20) return;
      const s = sizes[st.size] || 6.5;
      const yy = st.position === 'above' ? main.priceToCoordinate(b.h) : st.position === 'below' ? main.priceToCoordinate(b.l) : main.priceToCoordinate(b.c);
      if (yy === null) return;
      const y = st.position === 'above' ? yy - s - 5 : st.position === 'below' ? yy + s + 5 : yy;
      const ly = st.position === 'above' ? y - s - 3 : y + s + 11;
      const hollow = st.shape === 'cross';
      out.push({ key, t, d: this.shapePath(st.shape, x, y, s), fill: hollow ? 'none' : st.color, stroke: st.color, x, y, label: st.label, lx: x, ly, tip });
    };
    for (const r of this.markData()) {
      r.times.forEach((t: number, k: number) => {
        const vals = r.values[k] || {};
        put(r.id + ':' + t, t, r.style, [r.name + ': Condition met', this.fmtTime(t), ...Object.entries(vals).map(([n, v]) => n + ': ' + (v === null ? '–' : this.num(v as number)))]);
      });
    }
    for (const m of this.cmDrawn()) {
      const r = m.active ? this.cmRes()[m.id] : undefined;
      if (!r || r.error) continue;
      const ex = new Map(r.explained.map(e => [e.i, e]));
      const st: MarkStyle = { shape: m.style.shape, position: m.style.position, color: m.style.colour, size: m.style.size, label: m.style.label };
      for (const i of (m.style.mark === 'every' ? r.met : r.firstMet)) {
        const b = this.bars()[i];
        if (!b) continue;
        const e = ex.get(i);
        put('c' + m.id + ':' + b.t, b.t, st, [(m.id < 0 ? 'Scanner: ' : 'Condition marker: ') + m.name, this.fmtTime(b.t) + ' · Condition met', ...(e ? this.clauseLines(e) : [])]);
      }
    }
    const sr = this.stratRes();
    if (sr?.times) {
      const st: MarkStyle = { shape: 'flag', position: 'above', color: '#64748b', size: 'medium', label: '' };
      sr.times.forEach((t: number, k: number) => put('s:' + t, t, st, [sr.name + ': Condition met', this.fmtTime(t), ...(sr.matched[k] || [])]));
      if (sr.last) {
        const i = this.index.get(sr.last.time);
        const x = i === undefined ? null : ts.logicalToCoordinate(i as any);
        if (x !== null) out.push({ key: 'last', t: sr.last.time, d: '', fill: 'none', stroke: '#64748b', x, y: 0, line: true,
          label: 'Latest closed candle: ' + (sr.last.met ? '✓ Condition met' : '○ Condition not met'), lx: Math.max(4, x - 190), ly: 12, tip: [] });
      }
    }
    this.marks.set(out);
    this.visibleMarks.set(visible);
  }

  private shapePath(shape: string, x: number, y: number, s: number): string {
    const f = (n: number) => n.toFixed(1);
    switch (shape) {
      case 'arrow_up': return `M${f(x)} ${f(y - s)} L${f(x + s)} ${f(y)} L${f(x + s / 2.5)} ${f(y)} L${f(x + s / 2.5)} ${f(y + s)} L${f(x - s / 2.5)} ${f(y + s)} L${f(x - s / 2.5)} ${f(y)} L${f(x - s)} ${f(y)} Z`;
      case 'arrow_down': return `M${f(x)} ${f(y + s)} L${f(x + s)} ${f(y)} L${f(x + s / 2.5)} ${f(y)} L${f(x + s / 2.5)} ${f(y - s)} L${f(x - s / 2.5)} ${f(y - s)} L${f(x - s / 2.5)} ${f(y)} L${f(x - s)} ${f(y)} Z`;
      case 'triangle_up': return `M${f(x)} ${f(y - s)} L${f(x + s)} ${f(y + s)} L${f(x - s)} ${f(y + s)} Z`;
      case 'triangle_down': return `M${f(x)} ${f(y + s)} L${f(x + s)} ${f(y - s)} L${f(x - s)} ${f(y - s)} Z`;
      case 'circle': return `M${f(x - s)} ${f(y)} a${f(s)} ${f(s)} 0 1 0 ${f(2 * s)} 0 a${f(s)} ${f(s)} 0 1 0 ${f(-2 * s)} 0 Z`;
      case 'square': return `M${f(x - s)} ${f(y - s)} h${f(2 * s)} v${f(2 * s)} h${f(-2 * s)} Z`;
      case 'diamond': return `M${f(x)} ${f(y - s)} L${f(x + s)} ${f(y)} L${f(x)} ${f(y + s)} L${f(x - s)} ${f(y)} Z`;
      case 'flag': return `M${f(x - s / 2)} ${f(y + s)} L${f(x - s / 2)} ${f(y - s)} L${f(x + s)} ${f(y - s / 2)} L${f(x - s / 2)} ${f(y)} Z`;
      case 'cross': return `M${f(x - s)} ${f(y - s)} L${f(x + s)} ${f(y + s)} M${f(x + s)} ${f(y - s)} L${f(x - s)} ${f(y + s)}`;
      default: return `M${f(x - s)} ${f(y)} a${f(s)} ${f(s)} 0 1 0 ${f(2 * s)} 0 a${f(s)} ${f(s)} 0 1 0 ${f(-2 * s)} 0 Z`;
    }
  }

  showTip(m: Mark): void {
    const w = this.svgW();
    this.tip.set({ x: Math.min(Math.max(4, m.x + 12), Math.max(4, w - 240)), y: Math.max(4, m.y - 10), lines: m.tip });
  }

  jumpTo(t: number): void {
    const i = this.index.get(t);
    if (i === undefined || !this.chart) return;
    const span = this.intraday() ? 120 : 90;
    this.chart.timeScale().setVisibleLogicalRange({ from: i - span * 0.7, to: i + span * 0.3 });
  }

  /** The info table can be dragged anywhere over the chart; where it was left is remembered. */
  infoGrab(e: PointerEvent): void {
    e.preventDefault();
    const box = (e.target as HTMLElement).closest('.infot') as HTMLElement | null;
    const start = { x: this.infoX(), y: this.infoPos().y < 0 ? (box?.offsetTop ?? 8) : this.infoPos().y };
    const onMove = (ev: PointerEvent) => this.infoPos.set({
      x: Math.round(Math.max(0, Math.min(Math.max(0, this.svgW() - 120), start.x + (ev.clientX - e.clientX)))),
      y: Math.round(Math.max(0, Math.min(Math.max(0, this.svgH() - 40), start.y + (ev.clientY - e.clientY)))),
    });
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', () => { window.removeEventListener('pointermove', onMove); this.remember(); }, { once: true });
  }

  private loadAlerts(): void {
    this.api.get<any>(BASE + '/alerts').subscribe({
      next: r => this.alerts.set(r.data),
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alerts could not be loaded.')),
    });
  }

  addAlert(kind: 'rule' | 'strategy', id: number): void {
    const tf = ['15m', '1H', '1D', '1W'].includes(this.tf()) ? this.tf() : '1D';
    this.api.post<any>(BASE + '/alerts', { kind, ref_id: id, timeframe: tf }).subscribe({
      next: r => {
        this.alerts.set(r.data.list);
        this.panel.set('alerts');
        this.alertTexts.set([]);
        this.alertMsg.set(`✓ Sending to Telegram on ${tf} candles. Press "Preview" to see the message.`);
      },
      error: e => { this.panel.set('alerts'); this.loadAlerts(); this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alert could not be turned on.')); },
    });
  }

  previewAlert(id: number): void {
    this.alertTexts.set([]);
    this.api.get<any>(`${BASE}/alerts/${id}/preview`).subscribe({
      next: r => {
        const d = r.data;
        this.alertTexts.set(d.texts || []);
        this.alertMsg.set(d.texts?.length
          ? `Preview for ${d.channel}${d.demo ? ' (demo mode)' : ''}. Nothing has been posted.`
          : `No stock on your watchlist became true on its newest closed candle${d.already_sent ? ' (' + d.already_sent + ' already sent)' : ''}. Checked ${d.checked}.`);
      },
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'No preview.')),
    });
  }

  checkAlert(id: number): void {
    this.api.post<any>(`${BASE}/alerts/${id}/check`, {}).subscribe({
      next: r => { this.alertMsg.set('✓ ' + (r.data.message || 'Checked.')); this.loadAlerts(); },
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'Could not check.')),
    });
  }

  deleteAlert(id: number): void {
    if (!confirm('Stop sending this alert to Telegram?')) return;
    this.api.delete<any>(`${BASE}/alerts/${id}`).subscribe({
      next: r => { this.alerts.set(r.data.list); this.alertTexts.set([]); this.alertMsg.set('✓ Alert removed.'); },
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'Could not remove.')),
    });
  }


  // ── Condition markers on the shared Strategy Builder (V126) ──────────────
  // The rules are kept on the server (/rules/markers); the chart works them out in a Web Worker with the
  // same engine the Scanner and alerts use, over the closed candles this screen was given.

  cm = signal<any>(null);
  cmItems = signal<Cm[]>([]);
  cmForm = signal<CmForm | null>(null);
  /** The rule shown in the builder; set when a rule is opened, not on every edit. */
  cmValue = signal<any>(null);
  cmMsg = signal<string | null>(null);
  cmRes = signal<Record<number, RuleResult>>({});
  cmClosed = signal(0);
  cmNeeds = signal<{ id: string; message: string }[]>([]);
  cmPreview = signal<string | null>(null);
  cmSaved = signal<any>(null);
  cmLibrary = signal<{ key: string; name: string; rule: any }[]>([]);
  cmAlertFor = signal<number | null>(null);
  cmAlert = { telegram: false, notify: true, timeframe: '1D' };
  cmTexts = signal<string[]>([]);
  cmHistory = signal<any>(null);
  readonly cmShapes = ['arrow_up', 'arrow_down', 'triangle_up', 'triangle_down', 'circle', 'square', 'diamond', 'flag', 'cross'];
  readonly cmColours = ['#3b82f6', '#64748b', '#0ea5e9', '#6366f1', '#14b8a6', '#a855f7', '#f59e0b', '#ec4899'];
  private ruleWorker = new RuleWorker();
  private cmReq = 0;
  private cmDraftTimer: any;
  private lastPartial = false;
  cmActive = computed(() => this.cmItems().filter(m => m.active).length);
  /** A scan handed over by a Scanner symbol link: drawn like a condition marker (id -1), never saved. */
  scanOverlay = signal<{ name: string; rule: any } | null>(null);
  cmDrawn = computed<Cm[]>(() => {
    const so = this.scanOverlay();
    if (!so) return this.cmItems();
    const item: Cm = { id: -1, owner_id: 0, name: so.name, definition: so.rule, strategy_id: null, ignored_clauses: [], order: 0, active: true, shared: 'none', read_only: true, alert: null,
      style: { shape: 'diamond', position: 'above', colour: '#f59e0b', size: 'medium', label: so.name.slice(0, 12), mark: 'start' } };
    return [...this.cmItems(), item];
  });
  scanOverlayError(): string | null { return this.cmRes()[-1]?.error || null; }
  scanOverlayCount(): number { const r = this.cmRes()[-1]; return r && !r.error ? r.firstMet.length : 0; }

  /** Reads the scan a Scanner link left in this tab; old or malformed hand-overs are ignored. */
  private readScanOverlay(): void {
    try {
      const v = JSON.parse(sessionStorage.getItem(CHART_SCAN_KEY) || 'null');
      if (v && typeof v.name === 'string' && v.rule?.condition?.type === 'group' && v.rule?.baseFilter?.type === 'group' && Date.now() - Number(v.at) < 86400e3)
        this.scanOverlay.set({ name: v.name.slice(0, 60) || 'Scan', rule: v.rule });
    } catch { this.scanOverlay.set(null); }
  }

  dropScanOverlay(): void {
    this.scanOverlay.set(null);
    try { sessionStorage.removeItem(CHART_SCAN_KEY); } catch { /* nothing to remove */ }
    const r = { ...this.cmRes() }; delete r[-1]; this.cmRes.set(r);
    this.placeMarks();
  }

  private loadCm(): void {
    if (!this.canMarker) return;
    this.api.get<any>('/rules/markers').subscribe({
      next: r => { this.cm.set(r.data); this.cmItems.set(r.data.items || []); this.loadMarks(); },
      error: () => { this.cm.set(null); this.cmItems.set([]); },
    });
  }

  private cmList(d: any, msg?: string): void {
    this.cm.set(d); this.cmItems.set(d.items || []);
    if (msg) this.cmMsg.set(msg);
    this.loadMarks();
  }

  private cmFail(e: any, what: string): void { this.cmMsg.set('⚠ ' + (e?.error?.message || what)); }

  cmCount(m: Cm): string {
    const r = this.cmRes()[m.id];
    if (!r || r.error) return '…';
    const n = (m.style.mark === 'every' ? r.met : r.firstMet).length;
    return n + ' marker' + (n === 1 ? '' : 's') + ' in the loaded candles';
  }

  cmErr(id: number): string | null { return this.cmRes()[id]?.error || null; }

  cmText(def: any): string {
    try { return ruleTools().ruleText(def, engineTf(this.tf())); } catch { return ''; }
  }

  private blankStyle(name = ''): CmStyle { return { shape: 'arrow_up', position: 'below', colour: '#3b82f6', size: 'medium', label: name.slice(0, 12), mark: 'start' }; }

  async cmNew(): Promise<void> {
    this.cmMsg.set(null); this.cmNeeds.set([]); this.cmPreview.set(null);
    const own = !!this.cm()?.can_build;
    this.cmForm.set({ id: null, name: '', source: own ? 'own' : 'saved', definition: null, pick: '', ignored: [], style: this.blankStyle(), active: true });
    this.cmValue.set(null);
    if (!own) this.cmLoadSaved();
  }

  cmEdit(m: Cm): void {
    this.cmMsg.set(null); this.cmNeeds.set([]); this.cmPreview.set(null);
    this.cmForm.set({ id: m.id, name: m.name, source: m.strategy_id ? 'saved' : 'own', definition: m.definition, pick: m.strategy_id ? 's:' + m.strategy_id : '',
      ignored: [...(m.ignored_clauses || [])], style: { ...this.blankStyle(), ...m.style }, active: m.active });
    this.cmValue.set(m.definition);
    if (m.strategy_id) this.cmLoadSaved();
    this.cmDraft();
  }

  cmSource(s: 'own' | 'saved'): void {
    const f = this.cmForm();
    if (!f) return;
    this.cmForm.set({ ...f, source: s, pick: s === 'own' ? '' : f.pick });
    if (s === 'saved') this.cmLoadSaved(); else this.cmValue.set(f.definition);
  }

  private cmLoadSaved(): void {
    this.api.get<any>('/rules/strategies').subscribe({ next: r => this.cmSaved.set(r.data), error: () => this.cmSaved.set({ mine: [], shared: [] }) });
    loadRuleModule().then(() => this.cmLibrary.set(ruleTools().library(engineTf(this.tf())))).catch(() => this.cmLibrary.set([]));
  }

  cmPick(v: string): void {
    const f = this.cmForm();
    if (!f) return;
    let def: any = null, name = f.name;
    if (v.startsWith('s:')) {
      const id = Number(v.slice(2));
      const s = [...(this.cmSaved()?.mine || []), ...(this.cmSaved()?.shared || [])].find((x: any) => x.id === id);
      def = s?.definition; if (s && !name) name = s.name.slice(0, 40);
    } else if (v.startsWith('l:')) {
      const l = this.cmLibrary().find(x => x.key === v.slice(2));
      def = l?.rule; if (l && !name) name = l.name.slice(0, 40);
    }
    this.cmForm.set({ ...f, pick: v, definition: def, name, ignored: [], style: { ...f.style, label: f.style.label || name.slice(0, 12) } });
    this.cmDraft();
  }

  cmRuleChanged(rule: any): void {
    const f = this.cmForm();
    if (!f) return;
    f.definition = rule;
    clearTimeout(this.cmDraftTimer);
    this.cmDraftTimer = setTimeout(() => this.cmDraft(), 350);
  }

  /** Live preview: the draft rule on this chart's closed candles, and any clause the chart cannot calculate. */
  private async cmDraft(): Promise<void> {
    const f = this.cmForm();
    if (!f?.definition) { this.cmPreview.set(null); this.cmNeeds.set([]); return; }
    try { await loadRuleModule(); } catch { return; }
    const tf = engineTf(this.tf());
    const problems = ruleTools().checkRule(ruleTools().withoutClauses(f.definition, f.ignored), tf, { maxClauses: this.cm()?.limits?.max_clauses ?? 10 });
    const needs = problems.filter((p: any) => p.level === 'error' && p.clauseId && /cannot calculate/.test(p.message));
    this.cmNeeds.set(needs.map((p: any) => ({ id: p.clauseId, message: p.message })));
    const blocking = problems.find((p: any) => p.level === 'error' && !needs.includes(p));
    if (blocking) { this.cmPreview.set('⚠ ' + blocking.message); return; }
    if (needs.length) { this.cmPreview.set(null); return; }
    const bars = this.bars();
    if (!bars.length) { this.cmPreview.set('no candles loaded.'); return; }
    const rep = await this.ruleWorker.run([{ key: 'draft', rule: ruleTools().withoutClauses(f.definition, f.ignored) }], this.flatCandles(), tf, this.lastPartial,
      { maxClauses: this.cm()?.limits?.max_clauses ?? 10 }, { draft: [] });
    const r = rep.results?.[0];
    if (rep.error || r?.error) { this.cmPreview.set('⚠ ' + (rep.error || r?.error)); return; }
    const closed = rep.closed ?? 0;
    const lastMet = r!.met.includes(closed - 1);
    this.cmPreview.set(`${r!.firstMet.length} time${r!.firstMet.length === 1 ? '' : 's'} the condition became met in ${closed} closed candles; `
      + `latest closed candle: ${lastMet ? '✓ Condition met' : '○ Condition not met'}.`);
  }

  cmIgnore(): void {
    const f = this.cmForm();
    if (!f) return;
    this.cmForm.set({ ...f, ignored: [...new Set([...f.ignored, ...this.cmNeeds().map(n => n.id)])] });
    this.cmNeeds.set([]);
    this.cmDraft();
  }

  cmCancel(): void { this.cmForm.set(null); this.cmNeeds.set([]); this.cmPreview.set(null); }

  private cmBody(f: CmForm): any | null {
    const name = f.name.trim();
    if (!name) { this.cmMsg.set('⚠ Give the rule a name.'); return null; }
    if (!wordAllowed(name) || !wordAllowed(f.style.label)) { this.cmMsg.set('⚠ ' + WORD_MESSAGE); return null; }
    if (!f.definition) { this.cmMsg.set('⚠ ' + (f.source === 'saved' ? 'Pick a strategy.' : 'Add at least one clause.')); return null; }
    if (this.cmNeeds().length) { this.cmMsg.set('⚠ Choose Ignore or Cancel for the clauses the chart cannot calculate.'); return null; }
    const body: any = { name, style: { ...f.style, label: f.style.label.trim() }, ignored_clauses: f.ignored, active: f.active };
    if (f.source === 'saved' && f.pick.startsWith('s:')) body.strategy_id = Number(f.pick.slice(2));
    else body.definition = f.definition;
    return body;
  }

  cmSave(): void {
    const f = this.cmForm();
    if (!f) return;
    const body = this.cmBody(f);
    if (!body) return;
    const req = f.id ? this.api.put<any>(`/rules/markers/${f.id}`, body) : this.api.post<any>('/rules/markers', body);
    req.subscribe({
      next: r => { this.cmForm.set(null); this.cmPreview.set(null); this.cmList(r.data.list, `✓ "${body.name}" saved.`); },
      error: e => this.cmFail(e, 'The rule could not be saved.'),
    });
  }

  cmSaveStrategy(): void {
    const f = this.cmForm();
    if (!f?.definition) return;
    const name = f.name.trim();
    if (!name) { this.cmMsg.set('⚠ Give the rule a name first.'); return; }
    if (!wordAllowed(name)) { this.cmMsg.set('⚠ ' + WORD_MESSAGE); return; }
    this.api.post<any>('/rules/strategies', { name, description: '', definition: f.definition }).subscribe({
      next: r => { this.cmSaved.set(r.data.list); this.cmMsg.set(`✓ Saved as the strategy "${name}". It is in My scans for the Scanner and alerts too.`); },
      error: e => this.cmFail(e, 'The strategy could not be saved.'),
    });
  }

  cmToggle(m: Cm): void {
    this.api.put<any>(`/rules/markers/${m.id}`, { active: !m.active }).subscribe({
      next: r => this.cmList(r.data.list), error: e => { this.cmFail(e, 'Could not change it.'); this.loadCm(); },
    });
  }

  cmMove(i: number, by: number): void {
    const ids = this.cmItems().map(m => m.id);
    const j = i + by;
    if (j < 0 || j >= ids.length) return;
    [ids[i], ids[j]] = [ids[j], ids[i]];
    this.api.put<any>('/rules/markers/order', { ids }).subscribe({ next: r => this.cmList(r.data.list), error: e => this.cmFail(e, 'Could not move it.') });
  }

  cmCopy(m: Cm): void {
    this.api.post<any>(`/rules/markers/${m.id}/copy`, {}).subscribe({
      next: r => this.cmList(r.data.list, `✓ Copied "${m.name}". The copy is switched off until you turn it on.`), error: e => this.cmFail(e, 'Could not copy.'),
    });
  }

  cmDelete(m: Cm): void {
    if (!confirm(`Delete the marker rule "${m.name}"? Its alert is removed too. This cannot be undone.`)) return;
    this.api.delete<any>(`/rules/markers/${m.id}`).subscribe({ next: r => this.cmList(r.data.list, `✓ "${m.name}" deleted.`), error: e => this.cmFail(e, 'Could not delete.') });
  }

  cmShare(m: Cm, shared: string): void {
    this.api.put<any>(`/rules/markers/${m.id}/share`, { shared }).subscribe({ next: r => this.cmList(r.data.list, '✓ Sharing changed.'), error: e => { this.cmFail(e, 'Could not share.'); this.loadCm(); } });
  }

  cmAlertOpen(m: Cm): void {
    if (this.cmAlertFor() === m.id) { this.cmAlertFor.set(null); return; }
    const tf = ['15m', '1H', '1D', '1W'].includes(this.tf()) ? this.tf() : '1D';
    this.cmAlert = m.alert ? { telegram: !!m.alert.telegram, notify: !!m.alert.notify, timeframe: m.alert.timeframe } : { telegram: false, notify: true, timeframe: tf };
    this.cmTexts.set([]); this.cmHistory.set(null);
    this.cmAlertFor.set(m.id);
  }

  cmAlertSave(m: Cm): void {
    this.api.put<any>(`/rules/markers/${m.id}/alert`, this.cmAlert).subscribe({
      next: r => this.cmList(r.data.list, this.cmAlert.telegram || this.cmAlert.notify ? `✓ Alert on for "${m.name}" on ${this.cmAlert.timeframe} candles.` : `✓ Alert off for "${m.name}".`),
      error: e => this.cmFail(e, 'The alert could not be saved.'),
    });
  }

  cmAlertPreview(m: Cm): void {
    this.cmTexts.set([]);
    this.api.get<any>(`/rules/markers/${m.id}/alert/preview`).subscribe({
      next: r => {
        const d = r.data;
        this.cmTexts.set(d.texts || []);
        this.cmMsg.set(d.texts?.length ? `Preview${d.telegram ? ' for ' + d.channel : ''}${d.demo ? ' (demo mode)' : ''}. Nothing has been sent.`
          : `No stock on your watchlist met the condition newly on its latest closed candle${d.already_sent ? ' (' + d.already_sent + ' already sent)' : ''}. Checked ${d.checked}.`);
      },
      error: e => this.cmFail(e, 'No preview.'),
    });
  }

  cmAlertCheck(m: Cm): void {
    this.api.post<any>(`/rules/markers/${m.id}/alert/check`, {}).subscribe({
      next: r => { this.cmMsg.set('✓ ' + (r.data.message || (r.data.posted + ' stock(s) reported: ' + r.data.status))); this.cmAlertHistory(m); },
      error: e => this.cmFail(e, 'Could not check.'),
    });
  }

  cmAlertHistory(m: Cm): void {
    this.api.get<any>(`/rules/markers/${m.id}/alerts`).subscribe({ next: r => this.cmHistory.set(r.data), error: e => this.cmFail(e, 'No history.') });
  }

  /** Bars as the worker takes them: [t ms, o, h, l, c, v, ...], the IST wall clock written as UTC. */
  private flatCandles(): number[] {
    const out: number[] = [];
    for (const b of this.bars()) out.push(b.t * 1000, b.o, b.h, b.l, b.c, b.v);
    return out;
  }

  /** Runs the active condition markers in the worker; explanations for the marked candles (hover) and the latest closed one (info table). */
  private async runCm(reqId: number): Promise<void> {
    const on = this.cmDrawn().filter(m => m.active);
    if (!on.length || !this.bars().length) { this.cmRes.set({}); return; }
    try { await loadRuleModule(); } catch { this.cmMsg.set('⚠ The rule engine could not be loaded.'); return; }
    const tf = engineTf(this.tf());
    const id = ++this.cmReq;
    const rules = on.map(m => ({ key: String(m.id), rule: ruleTools().withoutClauses(m.definition, m.ignored_clauses || []) }));
    // The Scanner's scan was checked against this login's limits when it ran; the chart only draws it.
    const limits = { maxClauses: this.scanOverlay() ? 40 : (this.cm()?.limits?.max_clauses ?? 10) };
    // First pass: where each rule is met. Second pass: explain only the candles that get a marker (at most 300 each).
    const first = await this.ruleWorker.run(rules, this.flatCandles(), tf, this.lastPartial, limits);
    if (id !== this.cmReq || reqId !== this.markReq) return;
    if (first.error) { this.cmMsg.set('⚠ ' + first.error); this.cmRes.set({}); return; }
    const closed = first.closed ?? 0;
    const explainAt: Record<string, number[]> = {};
    for (const r of first.results || []) {
      const m = on.find(x => String(x.id) === r.key)!;
      const idx = (m.style.mark === 'every' ? r.met : r.firstMet).slice(-300);
      explainAt[r.key] = [...idx, closed - 1];
    }
    const second = await this.ruleWorker.run(rules, this.flatCandles(), tf, this.lastPartial, limits, explainAt);
    if (id !== this.cmReq || reqId !== this.markReq) return;
    const res: Record<number, RuleResult> = {};
    for (const r of second.results || []) res[Number(r.key)] = r;
    this.cmClosed.set(closed);
    this.cmRes.set(res);
  }

  /** Hover lines: each clause with ✓ or ✗ and its exact values. */
  private clauseLines(e: RuleResult['explained'][number]): string[] {
    return e.clauses.map(c => (c.met ? '✓ ' : '✗ ') + (c.base ? 'Base Filter: ' : '') + c.text
      + (Object.keys(c.values).length ? ' (' + Object.entries(c.values).map(([k, v]) => k + ' ' + (v === null ? '–' : this.num(v))).join(', ') + ')' : ''));
  }

  private cmLegend = computed(() => this.cmItems().filter(m => m.active).map(m => ({ id: m.id, name: m.name, colour: m.style.colour, icon: this.shapeIcon(m.style.shape) })));
  cmLegendItems(): { id: number; name: string; colour: string; icon: string }[] { return this.cmLegend(); }

  price(p: number): string { return p.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }); }

  vol(v: number): string {
    if (v >= 1e7) return (v / 1e7).toFixed(2) + ' Cr';
    if (v >= 1e5) return (v / 1e5).toFixed(2) + ' L';
    return v.toLocaleString('en-IN');
  }

  fmtTime(t: number): string {
    const d = new Date(t * 1000);
    const date = d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
    if (!this.intraday()) return this.tf() === '1M' ? d.toLocaleDateString('en-IN', { month: 'short', year: 'numeric', timeZone: 'UTC' })
      : (this.tf() === '1W' ? 'Week of ' : '') + date;
    return date + ' ' + d.toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit', hour12: false, timeZone: 'UTC' }) + ' IST';
  }

  fmtDate(iso: string): string {
    return new Date(iso + 'T00:00:00Z').toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
  }
}

/** Heikin Ashi candles from ordinary ones (a chart type, not an indicator). */
export function heikinAshi(list: Bar[]): Bar[] {
  const out: Bar[] = [];
  let po = 0, pc = 0;
  list.forEach((b, i) => {
    const c = (b.o + b.h + b.l + b.c) / 4;
    const o = i === 0 ? (b.o + b.c) / 2 : (po + pc) / 2;
    out.push({ t: b.t, o, h: Math.max(b.h, o, c), l: Math.min(b.l, o, c), c, v: b.v });
    po = o; pc = c;
  });
  return out;
}
