import { Component, ElementRef, HostListener, OnInit, ViewChild, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';
import { CHART_SCAN_KEY, RuleBuilderComponent, WORD_MESSAGE, loadRuleModule, ruleTools } from './rule-module';
import { Tf, TreeCtx, indicatorOp, newClause, newGroupNode, newId } from './rule-tree';

const FORBIDDEN = /\b(buy|sell|long|short|bull|bullish|bear|bearish|target|stop[\s-]?loss|entry|exit|signal)s?\b/i;
const FAV_KEY = 'tr.scanner.favourites';
const COLS_KEY = 'tr.scanner.columns.v2';
const HISTORY = 50;

type SortKey = 'sr' | 'symbol' | OptCol;

/**
 * The result columns after Symbol, in the order the Strategy Builder design gives them. Symbol always shows
 * and stays on the left while the table scrolls sideways; the rest can be hidden from Columns.
 */
type OptCol = 'sector' | 'close' | 'change_pct' | 'market_cap' | 'qualify_date' | 'run_date';
const OPT_COLS: Array<{ key: OptCol; label: string; title: string }> = [
  { key: 'sector', label: 'Sector', title: 'NSE industry, from the NSE index lists' },
  { key: 'close', label: 'LTP (₹)', title: 'Close of the latest closed candle' },
  { key: 'change_pct', label: 'Change %', title: 'Change from the previous close' },
  { key: 'market_cap', label: 'Market cap', title: 'Large, Mid or Small cap, from the AMFI list in force' },
  { key: 'qualify_date', label: 'Qualify Date', title: 'First day of the current unbroken run of days the stock met every condition' },
  { key: 'run_date', label: 'Date', title: 'The day the strategy was run (IST)' },
];

/**
 * The Scanner: a rule tree (groups of "all / any N of the below filters", clauses written as sentences) judged on
 * each stock's latest closed candle. Each clause names its own timeframe, chosen from the timeframe registry, so
 * only timeframes with stored data are offered. The rule is the shared engine's format: the same scan gives the
 * same answer here, as Chart condition markers and in alerts. Prices are the stored candles the chart shows this
 * login (the server applies the data lag).
 */
@Component({
  selector: 'app-rule-scanner',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink, RuleBuilderComponent],
  styles: [`
    :host{display:block}
    .bar{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
    .muted{color:var(--text-muted);font-size:12.5px}
    .ib{min-height:36px;border:1px solid var(--border-strong);border-radius:8px;padding:5px 11px;font-size:13px;background:var(--surface-raised);color:var(--text-2);white-space:nowrap}
    .ib:disabled{opacity:.4}
    .ib.primary{background:var(--primary);border-color:var(--primary);color:#fff;font-weight:700}
    .ib.sm{min-height:30px;padding:2px 9px;font-size:12.5px}
    .panel{border:1px solid var(--border);border-radius:14px;padding:16px 18px;background:var(--surface-raised);min-width:0}
    .sec-h{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px}
    .sec-h h2{margin:0;font-size:15px;font-weight:700;color:var(--text)}
    /* the top bar: name, saved state, More, Save and run - always in view */
    .top{position:sticky;top:0;z-index:25;display:flex;flex-wrap:wrap;align-items:center;justify-content:flex-end;gap:8px;padding:8px 0;margin-bottom:6px;background:var(--bg);border-bottom:1px solid var(--border)}
    .top .open{width:auto;max-width:240px;margin-right:auto}
    .top .go{min-height:40px;padding:6px 18px;font-size:14px}
    .ib.ghost{background:transparent;border-color:transparent;font-weight:600;color:var(--text)}
    .ib.ghost:hover:not(:disabled){background:var(--surface-hover,rgba(127,127,127,.14))}
    .state{font-size:12.5px;color:var(--text-muted);white-space:nowrap}
    .state.dirty{color:var(--tx-b45309, #b45309)}
    /* the title: the strategy's name, and what Save and run does */
    .title{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:4px 16px;margin:10px 0 12px}
    .title .name{font-size:22px;font-weight:800;letter-spacing:.2px;background:transparent;border:1px solid transparent;border-radius:8px;padding:2px 6px;margin-left:-6px;color:var(--text);min-width:0;flex:1 1 260px}
    .title .name:hover,.title .name:focus{border-color:var(--border-strong)}
    @media (max-width:640px){.top .go{flex:1 1 100%;order:9}.top .open{max-width:none;flex:1 1 0;min-width:0}.title .name{font-size:18px}}
    /* the setup sentence */
    .setup{display:flex;flex-wrap:wrap;align-items:center;gap:6px 8px;font-size:15px;color:var(--text)}
    .setup select,.setup input{width:auto;max-width:100%;font-weight:600}
    .setup .undo{margin-left:auto;gap:2px}
    /* quick add: one bar, the label inside it, Convert on the right */
    .quick{display:flex;align-items:center;gap:8px;border:1px solid var(--border);border-radius:10px;background:var(--surface);padding:5px 5px 5px 12px}
    .quick label{font-size:11.5px;font-weight:800;letter-spacing:.6px;text-transform:uppercase;color:var(--primary);white-space:nowrap}
    .quick input{flex:1 1 auto;min-width:0;background:transparent;border:0;outline:0;color:var(--text);font-size:14px;min-height:34px}
    .quick:focus-within{border-color:var(--primary)}
    .sec-h .h{display:flex;flex-wrap:wrap;align-items:baseline;gap:4px 10px}
    .sec-h h2{font-size:17px}
    /* alert */
    .grid4{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px 14px}
    @media (max-width:900px){.grid4{grid-template-columns:repeat(2,minmax(0,1fr))}}
    @media (max-width:520px){.grid4{grid-template-columns:1fr}}
    .sendrow{display:flex;flex-wrap:wrap;align-items:center;gap:8px 12px}
    .sendrow .hours{margin-left:auto}
    .pill{min-height:34px;border:1px solid var(--border-strong);border-radius:999px;padding:4px 13px;background:transparent;color:var(--text-2);font-size:13px;font-weight:600}
    .pill.on{background:color-mix(in srgb,var(--primary) 18%,transparent);border-color:color-mix(in srgb,var(--primary) 55%,var(--border));color:var(--text)}
    .pill:disabled{opacity:.45}
    @media (max-width:640px){.panel{padding:12px}.sendrow .hours{margin-left:0}}
    .plain{font-size:13px;line-height:1.5;background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:8px 10px;white-space:pre-wrap}
    .err{color:var(--danger-text,var(--danger))}
    .ok{color:var(--success-text,var(--success))}
    .note{display:flex;flex-wrap:wrap;gap:4px 14px;font-size:12.5px;color:var(--text-2)}
    .tag{border:1px solid var(--border-strong);border-radius:5px;padding:0 6px}
    /* alert */
    .grid2{display:grid;grid-template-columns:repeat(auto-fit,minmax(200px,1fr));gap:10px 14px}
    .lbl{display:block;font-size:12px;color:var(--text-muted);margin-bottom:3px}
    .chk{display:flex;align-items:center;gap:6px;font-size:13px;min-height:30px}
    .switch{display:inline-flex;align-items:center;gap:8px;font-size:13px;font-weight:600;cursor:pointer}
    .switch input{width:38px;height:22px;appearance:none;-webkit-appearance:none;border-radius:999px;background:var(--border-strong);position:relative;cursor:pointer;margin:0;transition:background .15s}
    .switch input::after{content:'';position:absolute;top:3px;left:3px;width:16px;height:16px;border-radius:50%;background:#fff;transition:left .15s}
    .switch input:checked{background:var(--primary)}
    .switch input:checked::after{left:19px}
    .switch input:focus-visible{outline:2px solid var(--primary);outline-offset:2px}
    /* results */
    .wrap{overflow:auto;max-height:70vh;border:1px solid var(--border);border-radius:10px;-webkit-overflow-scrolling:touch}
    .tbl{width:100%;border-collapse:separate;border-spacing:0;font-size:13px;white-space:nowrap}
    .tbl th,.tbl td{padding:7px 10px;border-bottom:1px solid var(--border);text-align:left;background:var(--surface)}
    .tbl th{position:sticky;top:0;z-index:2;background:var(--table-head,var(--surface-raised));font-weight:700;color:var(--text-2)}
    .tbl th button{background:none;border:0;color:inherit;font:inherit;padding:0;min-height:28px}
    .tbl .n{text-align:right;font-variant-numeric:tabular-nums}
    .tbl .s1{position:sticky;left:0;z-index:1;box-shadow:1px 0 0 var(--border);min-width:96px}
    .tbl th.s1{z-index:3}
    .sym{font-weight:700;color:var(--primary);background:none;border:0;padding:0;min-height:28px}
    .up{color:var(--success-text,var(--tx-15803d, #15803d))}
    .down{color:var(--danger-text,var(--tx-b91c1c, #b91c1c))}
    .why td{white-space:normal;background:var(--surface-sunken,var(--surface))}
    .whybox{position:sticky;left:10px;display:block;max-width:680px;white-space:normal}
    .met{color:var(--success-text,var(--tx-15803d, #15803d));font-weight:600}
    .notmet{color:var(--text-muted)}
    .cap{display:inline-block;border-radius:999px;padding:1px 8px;font-size:12px;border:1px solid var(--border)}
    .skel{height:14px;border-radius:4px;background:linear-gradient(90deg,var(--surface-raised),var(--surface-hover),var(--surface-raised));background-size:200% 100%;animation:sh 1.2s infinite}
    @keyframes sh{0%{background-position:200% 0}100%{background-position:-200% 0}}
    .empty{padding:30px 12px;text-align:center;border:0;border-radius:10px;color:var(--text-2);font-size:13.5px}
    .empty svg{display:block;margin:0 auto 8px;color:var(--text-muted)}
    .empty b{display:block;font-size:15px;color:var(--text);margin-bottom:4px}
    .pager{display:flex;flex-wrap:wrap;gap:6px;align-items:center;justify-content:space-between;margin-top:8px}
    .pager .pg{min-width:36px;min-height:36px;border:1px solid var(--border);border-radius:8px;background:var(--surface);color:var(--text-2)}
    .pager .pg.on{background:var(--primary);color:#fff;border-color:var(--primary)}
    .more{position:relative;display:inline-block}
    .menu{position:absolute;z-index:30;top:100%;right:0;margin-top:4px;min-width:220px;background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:10px;box-shadow:0 10px 28px rgba(0,0,0,.25);padding:4px}
    .menu.left{left:0;right:auto}
    .menu button,.menu a{display:block;width:100%;text-align:left;padding:9px 10px;border-radius:7px;background:none;border:0;color:var(--text-2);font-size:13px;min-height:38px;text-decoration:none}
    .menu button:hover,.menu button:focus,.menu a:hover,.menu a:focus{background:var(--surface-hover,rgba(127,127,127,.14))}
    .menu button:disabled{opacity:.4}
    .menu hr{border:0;border-top:1px solid var(--border);margin:4px 0}
    .menu .on::after{content:' ✓';color:var(--primary)}
    .chipx{display:inline-block;border:1px solid var(--border);border-radius:999px;padding:1px 8px;margin:2px 4px 2px 0;font-size:12px;background:var(--surface)}
    .heart{min-height:32px;border:1px solid var(--border);border-radius:999px;padding:2px 10px;background:var(--surface);color:var(--text-2);font-size:13px}
    .heart.on{color:var(--tx-e11d48, #e11d48);border-color:var(--bd-e11d48, #e11d48)}
  `],
  template: `
    <div class="p-3 md:p-5" style="min-width:0">
      <!-- Top bar: always in view while the page scrolls. One main button. -->
      <div class="top" role="toolbar" aria-label="Strategy">
        <select class="input open" [ngModel]="pick()" (ngModelChange)="pickStrategy($event)" aria-label="Open a strategy" id="scan-pick">
          <option value="">New strategy</option>
          @if (saved()?.mine?.length) { <optgroup label="My strategies">@for (s of saved()!.mine; track s.id) { <option [value]="'s:' + s.id">{{ s.name }}</option> }</optgroup> }
          @if (saved()?.shared?.length) { <optgroup label="Shared with me (read-only)">@for (s of saved()!.shared; track s.id) { <option [value]="'s:' + s.id">{{ s.name }} · {{ s.owner_name }}</option> }</optgroup> }
          @if (library().length) { <optgroup label="Ready-made library">@for (l of library(); track l.key) { <option [value]="'l:' + l.key">{{ l.name }}</option> }</optgroup> }
        </select>
        <span class="state" [class.dirty]="dirty()" role="status">{{ dirty() ? 'Not saved' : (mineId() ? 'Saved' : 'Draft') }}</span>
        <span class="more" data-menu="more">
          <button type="button" class="ib ghost" (click)="toggleMenu('more')" aria-haspopup="menu" [attr.aria-expanded]="menu() === 'more'">More ▾</button>
          @if (menu() === 'more') {
            <div class="menu" role="menu" (click)="menu.set(null)">
              <button type="button" role="menuitem" (click)="rename()">Rename</button>
              <button type="button" role="menuitem" (click)="openPanel('backtest')">Backtest</button>
              <button type="button" role="menuitem" (click)="testWhole()">Test on one stock</button>
              <button type="button" role="menuitem" [class.on]="debugMode()" (click)="debugMode.set(!debugMode())" [attr.aria-checked]="debugMode()">Debug mode</button>
              <button type="button" role="menuitem" (click)="openPanel('settings')">Strategy settings</button>
              <button type="button" role="menuitem" (click)="openShare()" [disabled]="!saved()?.can_share">Sharing</button>
              <button type="button" role="menuitem" (click)="exportResults()" [disabled]="!view().length">Export results</button>
              <hr>
              <button type="button" role="menuitem" (click)="copyText(scanText())">Copy as text</button>
              <button type="button" role="menuitem" (click)="openPaste()">Paste text</button>
              <button type="button" role="menuitem" (click)="duplicate()" [disabled]="!meta()?.can_save">Duplicate</button>
              <button type="button" role="menuitem" (click)="remove()" [disabled]="!mineId()">Delete</button>
              <a role="menuitem" routerLink="/strategy-builder/strategies">Strategies &amp; backtests</a>
              @if (meta()?.is_super_admin) { <a role="menuitem" routerLink="/scanner-settings">Scanner settings</a> }
            </div>
          }
        </span>
        <button type="button" class="ib primary go" (click)="saveAndRun()" [disabled]="busy() || saving() || !meta()">{{ saving() ? 'Saving…' : busy() ? 'Running…' : 'Save and run' }}</button>
      </div>

      <!-- Title: the strategy's name, renamed in place or from More -->
      <div class="title">
        <input #nameBox class="name" [(ngModel)]="name" (ngModelChange)="markDirty()" maxlength="60" aria-label="Strategy name" (blur)="checkName()">
        <span class="muted">Save and run shows matching stocks{{ alert.active ? ' and turns on your alert' : '' }}.</span>
      </div>

      @if (msg()) { <div class="text-sm mb-2" [class.err]="msg()!.startsWith('⚠')" [class.ok]="msg()!.startsWith('✓')" role="status">{{ msg() }}</div> }
      @if (current(); as c) {
        @if (c.shared && c.shared !== 'none') {
          <div class="bar mb-2">
            @if (c.owner_id === myId()) { <span class="heart">♥ {{ c.likes || 0 }}</span> }
            @else { <button type="button" class="heart" [class.on]="c.liked" (click)="toggleLike(c)" [attr.aria-pressed]="!!c.liked">{{ c.liked ? '♥' : '♡' }} {{ c.likes || 0 }}</button> <span class="muted">by {{ owner }}</span> }
          </div>
        }
      }

      <!-- Conditions, with the setup sentence on top -->
      <section class="panel mb-3" aria-label="Conditions">
      <div class="setup mb-3">
        <span>Find</span>
        <select class="input" [(ngModel)]="universe" (ngModelChange)="markDirty()" aria-label="Stock list">
          <option value="NIFTY50">Nifty 50</option><option value="NIFTY100">Nifty 100</option><option value="NIFTY200">Nifty 200</option>
          <option value="NIFTY500">Nifty 500</option><option value="FNO">F&amp;O</option><option value="WATCHLIST">My chart watchlist</option>
          <option value="SINGLE">stocks I type:</option>
        </select>
        @if (universe === 'SINGLE') { <input class="input" style="width:200px" [(ngModel)]="symbolsText" (ngModelChange)="markDirty()" maxlength="400" placeholder="TCS, INFY, RELIANCE" aria-label="Stocks, separated by commas"> }
        <span>stocks in</span>
        <select class="input" [ngModel]="rule.segment || 'CASH'" (ngModelChange)="setSegment($event)" aria-label="Segment">
          @for (s of segmentChoices(); track s.code) { <option [value]="s.code" [disabled]="s.usable === false">{{ s.label }}{{ s.usable === false ? ' (no data)' : '' }}</option> }
        </select>
        <span>where {{ topWord() }} of these are true:</span>
        <span class="bar undo">
          <button type="button" class="ib sm ghost" (click)="undo()" [disabled]="!past.length" title="Undo (Ctrl+Z)" aria-label="Undo">↶</button>
          <button type="button" class="ib sm ghost" (click)="redo()" [disabled]="!future.length" title="Redo (Ctrl+Y)" aria-label="Redo">↷</button>
        </span>
      </div>
        <form class="quick mb-2" (submit)="$event.preventDefault(); quick(false)" role="search" aria-label="Quick add">
          <label for="qf">Quick add</label>
          <input id="qf" [(ngModel)]="quickText" name="qf" maxlength="300" autocomplete="off" list="qf-examples"
                 placeholder="Type in words, e.g. up 4% with high volume on daily">
          <datalist id="qf-examples">@for (ex of quickChips(); track ex) { <option [value]="ex"></option> }</datalist>
          <button type="submit" class="ib primary" title="Turn the words into conditions below">Convert</button>
        </form>
        @if (quickParts().length) {
          <ul class="text-sm mb-2" style="list-style:none;padding:0;margin:0" aria-live="polite">
            @for (p of quickParts(); track $index) {
              <li>@if (p.problem) { <span class="err">✗ {{ p.text }}: {{ p.problem }}</span> } @else { <span class="ok">✓ {{ p.text }}</span> <span class="muted">→ {{ p.as }}</span> }</li>
            }
          </ul>
          @if (quickHelpOn()) { <div class="muted mb-2">{{ quickHelpText }}</div> }
        }
        @if (protectedId()) {
          <div class="panel" role="note" style="border-left:3px solid var(--primary)">
            <b>The conditions of this strategy are not shown.</b>
            <div class="muted mt-1">{{ protectedNote() || 'They belong to the platform. You can run it and see every result, but not read what it asks.' }}</div>
          </div>
        }
        <div [hidden]="!!protectedId()">
          @if (!meta()) { <div class="muted">{{ loadMsg() }}</div> }
          @else {
            <app-rule-builder [value]="rule" [baseTf]="rule.timeframe" [showUniverse]="false" [simple]="true"
                              [limits]="meta()?.limits" [timeframes]="tfChoices()" [segments]="meta()?.segments ?? null"
                              (changed)="ruleChanged($event)"
                              (debug)="openDebug($event)" (copyText)="copyText($event)"></app-rule-builder>
          }
        </div>
        @for (p of ruleProblems(); track p) { <div class="text-sm err mt-1">⚠ {{ p }}</div> }
        @if (debugMode()) { <div class="plain mt-2" aria-live="polite">{{ plainText() || 'Add a condition to see it in plain English.' }}</div> }

        @if (pasteOpen()) {
          <div class="panel mt-2" role="region" aria-label="Paste text">
            <label class="muted" for="paste-box">Paste the text of a strategy, as Copy as text writes it. It replaces the conditions above (Undo brings them back).</label>
            <textarea id="paste-box" class="input mt-1" rows="4" style="width:100%;font-family:ui-monospace,monospace;font-size:12.5px" [(ngModel)]="pasteText" maxlength="20000"
              placeholder="When Close [1D] > EMA(20) AND RSI(14) [1D] > 50"></textarea>
            @if (pasteError()) { <div class="text-sm err mt-1" role="alert">⚠ {{ pasteError() }}</div> }
            <div class="bar mt-2"><button type="button" class="ib primary" (click)="readPaste()">Read text</button><button type="button" class="ib" (click)="pasteOpen.set(false)">Close</button></div>
          </div>
        }
        @if (dbg(); as d) {
          <div class="panel mt-2" role="region" aria-label="Test on one stock">
            <div class="bar" style="justify-content:space-between"><b class="text-sm">Test: {{ d.text }}</b><button type="button" class="ib sm" (click)="dbg.set(null)" aria-label="Close test">✕</button></div>
            <div class="bar mt-2">
              <label class="muted">Stock <input class="input" style="width:140px" [(ngModel)]="dbgSymbol" maxlength="30" aria-label="Stock to test on"></label>
              <button type="button" class="ib primary" (click)="runDebug()" [disabled]="dbgBusy()">{{ dbgBusy() ? 'Judging…' : 'Test on this stock' }}</button>
            </div>
            @if (d.error) { <div class="text-sm err mt-2" role="alert">⚠ {{ d.error }}</div> }
            @if (d.row; as r) {
              <div class="text-sm mt-2"><span [class.met]="r.met" [class.notmet]="!r.met">{{ r.problem ? '⚠ Not judged: ' + r.problem : r.met ? '✓ True' : '✗ Not true' }}</span>
                <span class="muted"> · candle {{ fmtCandle(r.candle) }} · close {{ r.close ?? '–' }}</span></div>
              @for (c of r.clauses; track c.id) {
                <div class="text-sm"><span [class.met]="c.met" [class.notmet]="!c.met">{{ c.met ? '✓' : '✗' }}</span> {{ c.text }}<span class="muted">{{ vals(c.values) }}</span></div>
              }
            }
            <div class="muted mt-1">Judged by the server on stored candles, latest closed candle only. Prices read: {{ d.read || '–' }}.</div>
          </div>
        }
        @if (panel() === 'settings') {
          <div class="panel mt-2" role="region" aria-label="Strategy settings">
            <b class="text-sm">Strategy settings</b>
            <label class="lbl mt-2" for="sv-desc">Description (optional)</label>
            <textarea id="sv-desc" class="input" rows="2" style="width:100%" [(ngModel)]="description" (ngModelChange)="markDirty()" maxlength="300" placeholder="What this strategy looks for, in your own words"></textarea>
            @if (saved()?.can_share) {
              <label class="lbl mt-2" for="sv-share">Who can see it</label>
              <select id="sv-share" class="input" style="width:auto" [(ngModel)]="shareChoice" (ngModelChange)="markDirty()">
                <option value="none">Only me (private)</option>
                @if (isFacilitator()) { <option value="students">My students (read-only)</option> }
                <option value="institute">My institute (read-only)</option>
              </select>
            }
            <div class="muted mt-2">Saved with the strategy when you press Save and run. A saved strategy also works as Chart condition markers.</div>
            <div class="bar mt-2"><button type="button" class="ib" (click)="panel.set(null)">Close</button></div>
          </div>
        }
        @if (panel() === 'share') {
          <div class="panel mt-2" role="region" aria-label="Sharing">
            <label class="lbl" for="sh-share">Share "{{ name }}" with</label>
            <select id="sh-share" class="input" style="width:auto" [(ngModel)]="shareChoice">
              <option value="none">Nobody (private)</option>
              @if (isFacilitator()) { <option value="students">My students</option> }
              <option value="institute">My institute</option>
            </select>
            <div class="muted mt-1">People you share with can open, run and copy it, but not change it.</div>
            <div class="bar mt-2"><button type="button" class="ib primary" (click)="share()" [disabled]="!mineId()">Save sharing</button><button type="button" class="ib" (click)="panel.set(null)">Close</button>
              @if (!mineId()) { <span class="muted">Save the strategy first.</span> }</div>
          </div>
        }
        @if (panel() === 'backtest') {
          <div class="panel mt-2" role="region" aria-label="Backtest">
            <b class="text-sm">Backtest by date</b>
            <div class="muted">Which stocks met these conditions on each past closed candle. Nothing about prices afterwards: no profit, loss or win rate.</div>
            <div class="bar mt-2">
              <label class="muted">From <input type="date" class="input" [(ngModel)]="btFrom" [max]="btMax"></label>
              <label class="muted">To <input type="date" class="input" [(ngModel)]="btTo" [max]="btMax"></label>
              <button type="button" class="ib primary" (click)="backtest()" [disabled]="btBusy()">{{ btBusy() ? 'Checking each candle…' : 'Run backtest' }}</button>
              <button type="button" class="ib" (click)="panel.set(null)">Close</button>
            </div>
            <div class="muted mt-1">Up to 60 days on intraday candles, three years on daily ones. Uses the stocks chosen above.</div>
          </div>
        }
      </section>

      <!-- 2) Alert -->
      <section class="panel mb-3" aria-labelledby="h-alert">
        <div class="sec-h">
          <span class="h"><h2 id="h-alert">Alert</h2><span class="muted">{{ alertInfo()?.alert?.active ? 'Active' : alert.active ? 'Starts when you save and run' : 'Off' }}</span></span>
          <label class="switch"><input type="checkbox" role="switch" [(ngModel)]="alert.active" (ngModelChange)="markDirty()" [attr.aria-checked]="alert.active" aria-label="Alert on or off" [disabled]="alertInfo() && !alertInfo().can_alert"> {{ alert.active ? 'On' : 'Off' }}</label>
        </div>
        @if (alertInfo() && !alertInfo().can_alert) {
          <div class="text-sm">ⓘ Your role cannot create alerts. Ask your administrator.</div>
        } @else {
          <div [style.opacity]="alert.active ? 1 : .6">
          <div class="grid4">
            <div><label class="lbl" for="al-name">Alert name</label>
              <input id="al-name" class="input" style="width:100%" [(ngModel)]="alert.name" (ngModelChange)="markDirty()" maxlength="60" [placeholder]="name"></div>
            <div><label class="lbl" for="al-notify">Notify when</label>
              <select id="al-notify" class="input" style="width:100%" [(ngModel)]="alert.notify_when" (ngModelChange)="markDirty()">
                <option value="NEW">A new stock enters the results</option>
                <option value="EVERY">Every check, for each matching stock</option>
              </select></div>
            <div><label class="lbl" for="al-when">Check</label>
              <select id="al-when" class="input" style="width:100%" [(ngModel)]="alert.schedule" (ngModelChange)="markDirty()">
                <option value="CANDLE">After each {{ tfName(rule.timeframe) }} candle close</option><option value="DAILY">Once a day at a set time</option>
              </select>
              @if (alert.schedule === 'DAILY') { <input type="time" class="input mt-1" [(ngModel)]="alert.run_at" (ngModelChange)="markDirty()" aria-label="Time of day, IST"> <span class="muted">IST</span> }
            </div>
            <div><label class="lbl" for="al-until">Active until</label>
              <input id="al-until" type="date" class="input" style="width:100%" [(ngModel)]="alert.active_until" (ngModelChange)="markDirty()" [min]="today"
                [title]="alert.active_until ? 'Switches itself off after this day' : 'Empty: runs until you switch it off'"></div>
          </div>
          <div class="sendrow mt-3">
            <span class="lbl" style="margin:0">Send to</span>
            <span class="bar" role="group" aria-label="Send to">
              <button type="button" class="pill" [class.on]="alert.notify" [attr.aria-pressed]="!!alert.notify" (click)="alert.notify = !alert.notify; markDirty()">{{ alert.notify ? '✓' : '+' }} In-app</button>
              <button type="button" class="pill" [class.on]="alert.telegram" [attr.aria-pressed]="!!alert.telegram" (click)="alert.telegram = !alert.telegram; markDirty()"
                [disabled]="alertInfo() && !alertInfo().telegram_access?.allowed" [title]="alertInfo()?.channel ? 'To ' + alertInfo().channel + (alertInfo().demo ? ' (demo: goes to the Outbox)' : '') : ''">{{ alert.telegram ? '✓' : '+' }} Telegram</button>
              <button type="button" class="pill" [class.on]="alert.email" [attr.aria-pressed]="!!alert.email" (click)="alert.email = !alert.email; markDirty()"
                [disabled]="alertInfo()?.email_ready === false" [title]="alertInfo()?.email_ready === false ? 'Email is not set up on the platform yet' : ''">{{ alert.email ? '✓' : '+' }} Email</button>
              <button type="button" class="pill" disabled title="Not available yet: the app has no push service">+ Mobile push</button>
            </span>
            <label class="chk hours"><input type="checkbox" [(ngModel)]="alert.market_hours_only" (ngModelChange)="markDirty()"> Market hours only (09:15–15:30 IST)</label>
          </div>
          @if (alertInfo() && !alertInfo().telegram_access?.allowed) { <div class="muted mt-1">Telegram: {{ alertInfo().telegram_access?.message }}</div> }
          @if (alertInfo()?.email_ready === false) { <div class="muted mt-1">Email is not set up on the platform yet.</div> }
          <div class="muted mt-1">Mobile push is not available yet.</div>
          @if (alert.market_hours_only && alert.schedule === 'CANDLE' && dailyOnly()) { <div class="muted err mt-1">Daily candles are judged after the close, so this alert would never run. Choose "Once a day at a set time" between 09:15 and 15:30.</div> }
          </div>
          <div class="muted mt-2">Each message starts with: "This is not a buy or sell call. It is only for education purpose." Save and run {{ alert.active ? 'turns this alert on' : 'keeps it off' }}.</div>
          @if (alertInfo()?.alert; as a) {
            <div class="bar mt-2">
              <span class="text-sm">{{ a.active ? '✓ On' : '○ Off' }} · {{ a.when }} · {{ a.timeframe_label }} candles</span>
              <button type="button" class="ib sm" (click)="checkAlert()" [disabled]="alertBusy()">Check now</button>
              <button type="button" class="ib sm" (click)="deleteAlert()" [disabled]="alertBusy()">Delete alert</button>
              <button type="button" class="ib sm" (click)="showHistory.set(!showHistory())" [attr.aria-expanded]="showHistory()">History</button>
            </div>
            @if (a.last_run_at) { <div class="muted">Last check {{ a.last_run_at }} IST: {{ a.last_status }}</div> }
            @if (showHistory()) {
              @if (!alertHistory().length) { <div class="muted mt-1">Nothing reported yet.</div> }
              @else {
                <div class="wrap mt-1" style="max-height:240px"><table class="tbl">
                  <thead><tr><th>Symbol</th><th>Candle</th><th>Sent (IST)</th><th>Where</th></tr></thead>
                  <tbody>@for (h of alertHistory(); track h.symbol + h.candle) { <tr><td>{{ h.symbol }}</td><td>{{ dayOnly(h.candle) }}</td><td>{{ h.sent }}</td><td>{{ h.status || '–' }}</td></tr> }</tbody>
                </table></div>
              }
            }
          }
          @if (alertInfo(); as ai) { <div class="muted mt-1">{{ ai.active_now }} of {{ ai.max_active }} active alerts used.</div> }
        }
        @if (alertMsg()) { <div class="text-sm mt-2" [class.err]="alertMsg()!.startsWith('⚠')" [class.ok]="alertMsg()!.startsWith('✓')" role="status">{{ alertMsg() }}</div> }
      </section>

      <!-- 3) Results -->
      <section #results class="panel mb-3" aria-labelledby="h-res" aria-live="polite" style="scroll-margin-top:70px">
        <div class="sec-h">
          <span class="h"><h2 id="h-res">Results</h2><span class="muted">Matching stocks · {{ busy() ? 'running…' : !res() ? 'not run yet' : res().status === 'NO_DATA' ? 'could not run' : res().met + ' of ' + res().checked + (res().run_date ? ' · run ' + fmtDay(res().run_date) : '') }}</span></span>
          <span class="bar">
            @if (res()?.rows?.length) { <input class="input" style="width:140px" [(ngModel)]="search" (ngModelChange)="page.set(1)" placeholder="Search" aria-label="Search results"> }
            <span class="more" data-menu="cols">
              <button type="button" class="ib sm" (click)="toggleMenu('cols')" aria-haspopup="menu" [attr.aria-expanded]="menu() === 'cols'">Columns ▾</button>
              @if (menu() === 'cols') {
                <div class="menu" role="menu" aria-label="Columns">
                  <div class="muted" style="padding:6px 10px">Symbol always shows.</div>
                  @for (c of optCols; track c.key) {
                    <label class="chk" style="padding:2px 10px"><input type="checkbox" [checked]="colShown(c.key)" (change)="toggleCol(c.key)"> {{ c.label }}</label>
                  }
                  <button type="button" (click)="resetCols()">Show all</button>
                </div>
              }
            </span>
            <span class="more" data-menu="export">
              <button type="button" class="ib sm" (click)="toggleMenu('export')" aria-haspopup="menu" [attr.aria-expanded]="menu() === 'export'" [disabled]="!view().length">Export ▾</button>
              @if (menu() === 'export') {
                <div class="menu" role="menu" (click)="menu.set(null)">
                  <button type="button" role="menuitem" (click)="csv()">CSV file</button>
                  <button type="button" role="menuitem" (click)="excel()" [disabled]="xlBusy()">Excel file</button>
                  <button type="button" role="menuitem" (click)="copyTable()">Copy table</button>
                </div>
              }
            </span>
          </span>
        </div>

        @if (busy()) {
          <div class="wrap"><table class="tbl"><tbody>
            @for (k of [1,2,3,4,5]; track k) { <tr>@for (c of [1,2,3,4,5,6,7]; track c) { <td><div class="skel" style="width:64px"></div></td> }</tr> }
          </tbody></table></div>
          <div class="muted mt-1">Judging the latest closed candle of each stock…</div>
        } @else if (res()?.status === 'NO_DATA') {
          <div class="empty" role="status"><b>Could not run</b>{{ res().message }}</div>
        } @else if (error()) {
          <div class="empty err" role="alert"><b>Could not run</b>{{ error() }}</div>
        } @else if (!res()) {
          <div class="empty">
            <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 3v18h18"/><path d="M7 15l4-4 3 3 6-7"/></svg>
            <b>No results yet</b>Save and run to list stocks that pass every condition.</div>
        } @else if (!res().met && !debugMode()) {
          <div class="empty" role="status"><b>No stocks match</b>None of the {{ res().checked }} stocks checked meets these conditions on its latest closed candle{{ res().data_as_of ? ' (' + fmtCandle(res().data_as_of) + ')' : '' }}. Try loosening a condition, or turn on Debug mode under More to see why each stock missed.</div>
        } @else {
          <div class="muted mb-2">{{ res().met }} of {{ res().checked }} stocks meet the conditions
            @if (res().not_enough_data) { · {{ res().not_enough_data }} had too few candles to judge }
            @if (res().cut_to) { · only the first {{ res().cut_to }} stocks were checked (the most for your role) }</div>
          <div class="wrap" #wrap>
            <table class="tbl">
              <thead><tr>
                <th class="s1"><button type="button" (click)="sortBy('symbol')" [attr.aria-sort]="ariaSort('symbol')">Symbol{{ arrow('symbol') }}</button></th>
                @for (k of cols(); track k) {
                  <th [class.n]="k === 'close' || k === 'change_pct'"><button type="button" (click)="sortBy(k)" [attr.aria-sort]="ariaSort(k)" [title]="colTitle(k)">{{ colLabel(k) }}{{ arrow(k) }}</button></th>
                }
                @if (debugMode()) { <th>Result</th><th>Why</th> }
              </tr></thead>
              <tbody>
                @for (row of pageRows(); track row.symbol) {
                  <tr>
                    <td class="s1"><a class="sym" [routerLink]="['/chart']" [queryParams]="{ symbol: row.symbol, tf: chartTf(), scan: 1 }" (click)="toChart()" [title]="row.name || row.symbol" [attr.aria-label]="'Open the chart of ' + row.symbol + ' with these conditions marked'">{{ row.symbol }}</a></td>
                    @for (k of cols(); track k) {
                      @switch (k) {
                        @case ('sector') { <td>{{ row.sector || '–' }}</td> }
                        @case ('close') { <td class="n">{{ row.close == null ? '–' : (row.close | number: '1.2-2') }}</td> }
                        @case ('change_pct') { <td class="n" [class.up]="row.change_pct > 0" [class.down]="row.change_pct < 0">{{ fmtChange(row.change_pct) }}</td> }
                        @case ('market_cap') { <td>@if (row.market_cap) { <span class="cap">{{ row.market_cap }}</span> } @else { <span class="muted" [title]="res().amfi?.loaded ? 'Not in the AMFI list in force' : 'The AMFI list has not been uploaded yet'">{{ res().amfi?.loaded ? '–' : 'Not loaded' }}</span> }</td> }
                        @case ('qualify_date') { <td [title]="row.qualify_limited ? 'The run reaches the oldest stored candle, so it may have started earlier' : ''">{{ row.qualify_date ? (row.qualify_limited ? 'on or before ' : '') + fmtDay(row.qualify_date) : '–' }}</td> }
                        @case ('run_date') { <td>{{ fmtDay(row.run_date || res().run_date) }}</td> }
                      }
                    }
                    @if (debugMode()) {
                      <td [class.met]="row.met" [class.notmet]="!row.met">{{ row.problem ? '⚠ Not judged' : row.met ? '✓ Met' : '○ Not met' }}</td>
                      <td><button type="button" class="ib sm" (click)="toggleWhy(row.symbol)" [attr.aria-expanded]="open.has(row.symbol)">{{ open.has(row.symbol) ? '▾' : '▸' }} Why</button></td>
                    }
                  </tr>
                  @if (debugMode() && open.has(row.symbol)) {
                    <tr class="why"><td [attr.colspan]="span()"><div class="whybox" [style.width.px]="whyW">
                      <div class="muted">Candle: {{ fmtCandle(row.candle) }}@if (row.problem) { · ⚠ {{ row.problem }} }</div>
                      @for (c of row.clauses; track c.id) {
                        <div class="text-sm"><span [class.met]="c.met" [class.notmet]="!c.met">{{ c.met ? '✓' : '✗' }}</span> {{ c.text }}<span class="muted">{{ vals(c.values) }}</span></div>
                      }
                    </div></td></tr>
                  }
                } @empty {
                  <tr><td [attr.colspan]="span()" class="muted" style="white-space:normal">{{ search ? 'No stock matches the search.' : 'No stock could be judged.' }}</td></tr>
                }
              </tbody>
            </table>
          </div>
          <div class="pager">
            <span class="bar">
              <span class="muted">{{ view().length }} stocks</span>
              <select class="input" style="width:auto" [ngModel]="perPage()" (ngModelChange)="perPage.set(+$event); page.set(1)" aria-label="Stocks per page">
                <option [value]="20">20 per page</option><option [value]="50">50 per page</option><option [value]="100">100 per page</option>
              </select>
            </span>
            @if (pages() > 1) {
              <span class="bar">
                <button type="button" class="pg" (click)="goPage(page() - 1)" [disabled]="page() <= 1" aria-label="Previous page">‹</button>
                @for (p of pageNumbers(); track p) { <button type="button" class="pg" [class.on]="p === page()" (click)="goPage(p)" [attr.aria-current]="p === page() ? 'page' : null">{{ p }}</button> }
                <button type="button" class="pg" (click)="goPage(page() + 1)" [disabled]="page() >= pages()" aria-label="Next page">›</button>
              </span>
            }
          </div>
          @if (res().missing?.length) { <div class="muted mt-1">No stored prices for {{ res().missing.length }} stock{{ res().missing.length === 1 ? '' : 's' }}.</div> }
        }
        @if (res() && res().status !== 'NO_DATA') {
          <div class="note mt-2">
            <span>Prices: <span class="tag">{{ res()?.source || meta()?.source || 'Stored candles' }}</span> as of <b>{{ asOf() }}</b></span>
            @if (lag()?.lag_days > 0) { <span>Delayed {{ lag().lag_days }} days: nothing after {{ lag().cut_off }} is used</span> }
            <span>Market cap: {{ res().amfi?.loaded ? 'AMFI list as on ' + fmtDay(res().amfi.as_on) : 'AMFI list not loaded yet' }}</span>
            <span>Sector: NSE industry, where the stock is in a loaded NSE index</span>
            <span>Qualify Date: first day of the current unbroken run of days the stock met every condition</span>
          </div>
        }
      </section>

      <!-- Backtest results, when one was run -->
      @if (btErr()) { <div class="panel mb-3 text-sm err" role="alert">⚠ {{ btErr() }}</div> }
      @if (bt(); as b) {
        <section class="panel mb-3" role="region" aria-label="Backtest results">
          <div class="sec-h">
            <h2>Backtest results</h2>
            <span class="bar"><button type="button" class="ib sm" (click)="btCsv()" [disabled]="!b.dates?.length">CSV</button><button type="button" class="ib sm" (click)="bt.set(null)" aria-label="Close backtest results">✕</button></span>
          </div>
          @if (b.status === 'NO_DATA') { <div class="text-sm">ⓘ {{ b.message }}</div> }
          @else {
            <div class="muted">{{ b.matches }} times across {{ b.matched_stocks }} of {{ b.checked }} stocks, {{ b.from }} to {{ b.clipped_to || b.to }} · {{ tfName(b.read_timeframe) }} candles
              @if (b.clipped_to) { · prices for this login end on {{ b.clipped_to }} }
              @if (b.candles_listed_per_stock_capped) { · some stocks met it on more candles than listed (400 each at most) }</div>
            <div class="muted">{{ b.note }}</div>
            <div class="bar mt-2" role="tablist">
              <button type="button" class="ib sm" [class.primary]="btView === 'dates'" (click)="btView = 'dates'" role="tab" [attr.aria-selected]="btView === 'dates'">By date</button>
              <button type="button" class="ib sm" [class.primary]="btView === 'stocks'" (click)="btView = 'stocks'" role="tab" [attr.aria-selected]="btView === 'stocks'">By stock</button>
            </div>
            @if (btView === 'dates') {
              @if (!b.dates.length) { <div class="mt-2 text-sm">No stock met the conditions on any candle in this range.</div> }
              @else {
                <div class="wrap mt-2" style="max-height:420px"><table class="tbl">
                  <thead><tr><th class="s1" style="min-width:120px">Candle</th><th class="n">Stocks</th><th>Met on</th></tr></thead>
                  <tbody>@for (d of b.dates; track d.when) {
                    <tr><td class="s1" style="min-width:120px">{{ d.when }}</td><td class="n">{{ d.count }}</td>
                      <td style="white-space:normal;min-width:260px">@for (x of d.stocks; track x.symbol) { <span class="chipx">{{ x.symbol }}</span> }</td></tr>
                  }</tbody>
                </table></div>
              }
            } @else {
              <div class="wrap mt-2" style="max-height:420px"><table class="tbl">
                <thead><tr><th class="s1" style="min-width:110px">Symbol</th><th>Stock Name</th><th class="n">Times met</th><th class="n">Candles checked</th><th>Last met</th></tr></thead>
                <tbody>@for (x of b.stocks; track x.symbol) {
                  <tr><td class="s1" style="min-width:110px">{{ x.symbol }}</td><td>{{ x.name }}</td><td class="n">{{ x.times }}{{ x.more ? '+' : '' }}</td><td class="n">{{ x.candles }}</td>
                    <td>{{ x.problem ? '⚠ ' + x.problem : (x.when.length ? x.when[x.when.length - 1] : '–') }}</td></tr>
                }</tbody>
              </table></div>
            }
          }
        </section>
      }

      <div class="muted mt-3">For education only. Not a buy or sell call. The results list where your own conditions are met; they do not recommend anything.</div>
    </div>
  `,
})
export class RuleScannerComponent implements OnInit {
  private api = inject(ApiService);
  private auth = inject(AuthService);

  meta = signal<any>(null);
  loadMsg = signal('Loading the Scanner…');
  saved = signal<any>(null);
  /** Set when the opened scan's filters belong to the platform and were withheld (V135). */
  protectedId = signal<number | null>(null);
  protectedNote = signal<string | null>(null);
  library = signal<{ key: string; name: string; description?: string; rule: any }[]>([]);
  pick = signal('');
  res = signal<any>(null);
  error = signal<string | null>(null);
  msg = signal<string | null>(null);
  busy = signal(false);
  /** Debug mode (More): the plain-English text, stocks not met, and why each row matched or missed. */
  debugMode = signal(false);
  showHistory = signal(false);
  saving = signal(false);
  /** Something changed since the strategy was last saved or opened. */
  dirty = signal(false);
  pasteOpen = signal(false);
  pasteError = signal<string | null>(null);
  pasteText = '';
  dbg = signal<{ node: any; text: string; row?: any; error?: string; read?: string } | null>(null);
  dbgBusy = signal(false);
  dbgSymbol = 'TCS';
  plainText = signal('');
  ruleProblems = signal<string[]>([]);
  page = signal(1);
  perPage = signal(20);
  favs = signal<string[]>(this.readFavs());
  /** Which optional columns show, in the order they show. Kept per browser, like the favourites. */
  cols = signal<OptCol[]>(this.readCols());
  colsOpen = signal(false);
  readonly optCols = OPT_COLS;
  quickText = '';
  quickParts = signal<{ text: string; problem?: string; as?: string }[]>([]);
  quickHelpOn = signal(false);
  quickHelpText = '';
  private starterSnap = '';
  panel = signal<'settings' | 'share' | 'backtest' | null>(null);
  /** The one open drop-down: More, Columns or Export. */
  menu = signal<'more' | 'cols' | 'export' | null>(null);
  description = '';
  shareChoice = 'none';
  alertInfo = signal<any>(null);
  alertHistory = signal<any[]>([]);
  alertMsg = signal<string | null>(null);
  alertBusy = signal(false);
  alert: any = this.defaultAlert();
  today = new Date(Date.now() + 5.5 * 3600e3).toISOString().slice(0, 10);
  btFrom = new Date(Date.now() + 5.5 * 3600e3 - 30 * 86400e3).toISOString().slice(0, 10);
  btTo = this.today;
  btMax = this.today;
  bt = signal<any>(null);
  btErr = signal<string | null>(null);
  btBusy = signal(false);
  btView: 'dates' | 'stocks' = 'dates';

  ctx = new TreeCtx();
  rule: any = this.blankRule();
  name = 'Untitled scan';
  owner = this.auth.currentUser()?.name || 'me';
  universe = 'NIFTY50';
  symbolsText = '';
  search = '';
  sortKey: SortKey = 'sr';
  sortDir: 1 | -1 = 1;
  open = new Set<string>();
  past: string[] = [];
  future: string[] = [];
  private savedId: number | null = null;
  private lastSnap = '';
  private moduleReady = false;

  @HostListener('document:keydown.escape')
  escMenu(): void { this.menu.set(null); }

  @HostListener('document:click', ['$event'])
  closeMenu(e: MouseEvent): void {
    const open = this.menu();
    if (open && !(e.target as HTMLElement)?.closest?.(`[data-menu="${open}"]`)) this.menu.set(null);
  }

  toggleMenu(k: 'more' | 'cols' | 'export'): void { this.menu.set(this.menu() === k ? null : k); }

  @ViewChild('nameBox') nameBox?: ElementRef<HTMLInputElement>;
  @ViewChild('results') resultsBox?: ElementRef<HTMLElement>;

  markDirty(): void { this.dirty.set(true); }

  openPanel(p: 'settings' | 'share' | 'backtest'): void { this.panel.set(this.panel() === p ? null : p); }

  rename(): void {
    setTimeout(() => { const el = this.nameBox?.nativeElement; el?.focus(); el?.select(); }, 0);
  }

  /** Test on one stock: the whole set of conditions, judged by the server on one stock. */
  testWhole(): void {
    if (this.protectedId()) { this.msg.set('⚠ The conditions of this strategy are not shown, so they cannot be tested one stock at a time.'); return; }
    this.openDebug(this.rule.condition);
  }

  exportResults(): void { this.csv(); }

  /** The markets offered in the setup line; both, when the server sent no list. */
  segmentChoices(): Array<{ code: string; label: string; usable?: boolean }> {
    const s = this.meta()?.segments;
    return Array.isArray(s) && s.length ? s.map((x: any) => ({ code: x.code, label: x.label || x.code, usable: x.usable }))
      : [{ code: 'CASH', label: 'Cash' }, { code: 'FUTURES', label: 'Futures' }];
  }

  setSegment(code: string): void {
    if (code === this.rule.segment) return;
    this.rule = { ...this.rule, segment: code };
    this.changed();
  }

  /** "all", "any" or "at least N": how the top group joins its conditions, read from the rule itself. */
  topWord(): string {
    const g = this.rule?.condition;
    if (!g) return 'all';
    const live = (g.items || []).filter((x: any) => x.enabled !== false);
    if (g.op === 'OR' && Number.isInteger(g.atLeast) && g.atLeast > 1) return 'at least ' + g.atLeast;
    if (live.length > 1 && g.items.every((_: any, i: number) => i === 0 || (g.joins?.[i] ?? g.op) === 'OR') && g.op === 'OR') return 'any';
    return 'all';
  }

  /** The conditions read only daily (or longer) candles. */
  dailyOnly(): boolean {
    const t = this.ctx.tfs.find(x => x.code === this.baseTf());
    return (t?.length_minutes ?? 1440) >= 1440;
  }

  private defaultAlert(): any {
    return { name: '', notify_when: 'NEW', schedule: 'CANDLE', run_at: '16:00', delay_seconds: 20, active_until: '',
      notify: true, telegram: false, email: false, market_hours_only: false, active: false };
  }

  ngOnInit(): void {
    this.ctx.changed = () => this.changed();
    this.ctx.copied = t => this.copyText(t);
    this.ctx.text = n => this.nodeText(n);
    this.ctx.debug = n => this.openDebug(n);
    this.api.get<any>('/rules/meta').subscribe({
      next: r => {
        const m = r.data;
        this.ctx.catalog = { indicators: m.catalog?.indicators || [], comparators: m.catalog?.comparators || [], functions: m.catalog?.functions || [] };
        this.ctx.isAdmin = !!m.is_super_admin;
        this.ctx.maxDepth = m.limits?.max_depth || 3;
        this.setTfs(m);
        this.rule = this.starterRule();
        this.lastSnap = this.snap();
        this.starterSnap = this.lastSnap;
        this.meta.set(m);
        this.btDefaults(m.data_lag?.cut_off);
        this.recheck();
      },
      error: e => this.loadMsg.set('⚠ ' + (e?.error?.message || 'The Scanner could not be opened.')),
    });
    this.api.get<any>('/rules/strategies').subscribe({ next: r => this.saved.set(r.data), error: () => this.saved.set({ mine: [], shared: [] }) });
    loadRuleModule().then(() => { this.moduleReady = true; this.library.set(ruleTools().library('1D')); this.recheck(); }).catch(() => this.library.set([]));
  }

  // ------------------------------------------------------------------ the rule

  private blankRule(): any {
    return { schemaVersion: 1, kind: 'rule', timeframe: '1D', universe: 'ALL', symbols: [], segment: 'CASH', baseFilter: newGroupNode(), condition: newGroupNode() };
  }

  /** A first filter to show how a sentence reads: Daily Close greater than Daily EMA(20). */
  private starterRule(): any {
    const r = this.blankRule();
    const tf = this.defaultTf();
    const c = newClause(this.ctx.catalog, tf);
    c.right = indicatorOp(this.ctx.catalog, 'EMA');
    if (c.right.params?.period !== undefined) c.right.params.period = 20;
    r.condition.items.push(c);
    return r;
  }

  private setTfs(m: any): void {
    const seg = this.rule.segment === 'FUTURES' ? 'FUTURES' : 'CASH';
    this.ctx.tfs = ((m?.timeframes?.[seg] || []) as Tf[]);
  }

  defaultTf(): string {
    return (this.ctx.tfs.find(t => t.code === '1D' && t.usable) ?? this.ctx.tfs.find(t => t.usable))?.code ?? '1D';
  }

  /** The shortest timeframe the scan's switched-on filters use: the candles it reads. */
  baseTf(): string {
    const codes = new Set<string>();
    const walk = (n: any) => { if (!n.enabled) return; if (n.type === 'group') n.items.forEach(walk); else codes.add(n.tf); };
    walk(this.rule.condition); walk(this.rule.baseFilter);
    let best: Tf | undefined;
    for (const c of codes) { const t = this.ctx.tfs.find(x => x.code === c); if (t && (!best || (t.length_minutes ?? 0) < (best.length_minutes ?? 0))) best = t; }
    return best?.code ?? this.defaultTf();
  }

  /** Hands this scan to the Chart through this tab's session storage (never the address bar): it draws the scan's condition markers. */
  toChart(): void {
    try { sessionStorage.setItem(CHART_SCAN_KEY, JSON.stringify({ name: this.name.slice(0, 60), rule: this.rule, at: Date.now() })); } catch { /* storage full or off: the chart opens without markers */ }
  }

  chartTf(): string { const b = this.res()?.read_timeframe || this.baseTf(); return b === '1h' ? '1H' : b; }

  private snap(): string { return JSON.stringify({ rule: this.rule, segment: this.rule.segment }); }

  /** Called after every edit: keeps undo history, the plain-English text and the checks up to date. */
  changed(): void {
    const s = this.snap();
    if (s === this.lastSnap) return;
    this.past.push(this.lastSnap);
    if (this.past.length > HISTORY) this.past.shift();
    this.future = [];
    if (JSON.parse(this.lastSnap).segment !== this.rule.segment) this.setTfs(this.meta());
    this.lastSnap = s;
    this.dirty.set(true);
    this.recheck();
  }

  undo(): void { if (this.past.length) { this.future.push(this.lastSnap); this.restore(this.past.pop()!); } }
  redo(): void { if (this.future.length) { this.past.push(this.lastSnap); this.restore(this.future.pop()!); } }

  private restore(s: string): void {
    const v = JSON.parse(s);
    this.rule = v.rule;
    this.rule.segment = v.segment;
    this.setTfs(this.meta());
    this.ctx.editing = null;
    this.lastSnap = s;
    this.recheck();
  }

  @HostListener('document:keydown', ['$event'])
  keys(e: KeyboardEvent): void {
    const t = e.target as HTMLElement;
    if (t && ['INPUT', 'TEXTAREA', 'SELECT'].includes(t.tagName)) return;
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z' && !e.shiftKey) { e.preventDefault(); this.undo(); }
    else if ((e.ctrlKey || e.metaKey) && (e.key.toLowerCase() === 'y' || (e.key.toLowerCase() === 'z' && e.shiftKey))) { e.preventDefault(); this.redo(); }
  }

  /** The engine's own check and plain-English text, on the timeframe the scan will read. */
  private recheck(): void {
    this.rule.segment = this.rule.segment ?? 'CASH';
    this.rule.timeframe = this.baseTf();
    if (!this.moduleReady) return;
    try {
      const tools = ruleTools();
      this.plainText.set(tools.ruleText(this.rule, this.rule.timeframe) + (this.rule.segment === 'FUTURES' ? ' (futures segment)' : ''));
      const problems = tools.checkRule(this.rule, this.rule.timeframe, this.meta()?.limits ? { maxClauses: this.meta().limits.max_clauses, maxDepth: this.meta().limits.max_depth, maxCandles: 30000, maxMillis: 4000 } : undefined);
      const by = new Map<string, string[]>();
      const general: string[] = [];
      for (const p of problems) {
        if (p.clauseId) by.set(p.clauseId, [...(by.get(p.clauseId) || []), p.message]);
        else general.push(p.message);
      }
      this.ctx.problems = by;
      this.ruleProblems.set(general);
    } catch { this.plainText.set(''); }
  }

  /** A filter or group as scan text, its timeframe always written, so it pastes back the same. */
  private nodeText(n: any): string {
    if (!this.moduleReady) return '';
    try { return n.type === 'group' ? ruleTools().expressionText(n, '') : ruleTools().clauseScanText(n); } catch { return ''; }
  }

  scanText(): string {
    if (!this.moduleReady) return '';
    try { return ruleTools().scanText({ ...this.rule, segment: this.rule.segment }); } catch { return ''; }
  }

  // ------------------------------------------------------------------ paste scan text

  openPaste(): void { this.pasteOpen.set(!this.pasteOpen()); this.pasteError.set(null); }

  readPaste(): void {
    if (!this.moduleReady) { this.pasteError.set('The Scanner is still loading. Try again in a moment.'); return; }
    if (FORBIDDEN.test(this.pasteText)) { this.pasteError.set(WORD_MESSAGE); return; }
    const p = ruleTools().parseScanText(this.pasteText, this.defaultTf());
    if (!p.ok) {
      const t = this.pasteText.replace(/\s+/g, ' ').trim();
      this.pasteError.set(p.error + ' (near "' + t.slice(Math.max(0, p.at - 10), p.at + 25) + '")');
      return;
    }
    this.past.push(this.lastSnap);
    this.future = [];
    this.rule = { ...this.rule, condition: p.condition, baseFilter: p.baseFilter, segment: p.segment };

    this.setTfs(this.meta());
    this.ctx.editing = null;
    this.lastSnap = this.snap();
    this.recheck();
    this.pasteOpen.set(false);
    this.pasteError.set(null);
    this.msg.set('✓ Scan text read. Check the filters, then press Run Scan.');
  }

  // ------------------------------------------------------------------ quick filters

  quickChips(): string[] { return this.moduleReady ? ruleTools().quickExamples.slice(0, 2) : ['up 4% + high volume', 'RSI above 60 + close above EMA 20']; }

  /** Phrases → clauses on the default timeframe, added to the tree (replacing the untouched starter filter); Go also runs. */
  quick(go: boolean): void {
    if (!this.moduleReady) { this.msg.set('⚠ The Scanner is still loading. Try again in a moment.'); return; }
    const r = ruleTools().quickFilter(this.quickText, this.defaultTf());
    this.quickHelpText = ruleTools().quickHelp;
    this.quickParts.set(r.parts.map(p => ({ text: p.text, problem: p.problem, as: p.clauses.map((c: any) => ruleTools().clauseScanText(c)).join(' AND ') })));
    this.quickHelpOn.set(r.problems.some((x: string) => x.startsWith('Try:')) || !r.parts.length);
    if (!r.parts.length) { this.quickParts.set([{ text: 'Nothing typed', problem: r.problems[0] }]); return; }
    if (!r.clauses.length) return;
    const fresh = this.snap() === this.starterSnap;
    const items = fresh ? [] : [...this.rule.condition.items];
    const max = this.meta()?.limits?.max_clauses ?? 40;
    const count = (n: any): number => n.type === 'group' ? n.items.reduce((a: number, x: any) => a + count(x), 0) : 1;
    const now = count(this.rule.baseFilter) + items.reduce((a: number, x: any) => a + count(x), 0);
    if (now + r.clauses.length > max) { this.msg.set(`⚠ Your scans may have at most ${max} filters; this would make ${now + r.clauses.length}.`); return; }
    this.rule = { ...this.rule, condition: { ...this.rule.condition, items: [...items, ...r.clauses] } };
    this.ctx.editing = null;
    this.changed();
    const n = r.clauses.length;
    this.msg.set(`✓ Added ${n} filter${n === 1 ? '' : 's'}${fresh ? ' (in place of the example filter)' : ''}${r.problems.length ? '; some words were not understood, see above' : ''}.`);
    if (go && !r.problems.length) void this.runScan();
  }

  // ------------------------------------------------------------------ debug one filter or group

  openDebug(node: any): void {
    const first = this.res()?.rows?.[0]?.symbol;
    if (first) this.dbgSymbol = first;
    else if (this.universe === 'SINGLE' && this.symbolsText.trim()) this.dbgSymbol = this.symbolsText.split(/[\s,]+/)[0].toUpperCase();
    this.dbg.set({ node, text: this.nodeText(node) });
    this.runDebug();
    setTimeout(() => document.querySelector('[aria-label="Debug"]')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' }), 0);
  }

  /** The filter or group alone, judged by the server on one stock: its values on the latest closed candle. */
  runDebug(): void {
    const d = this.dbg();
    if (!d) return;
    const sym = this.dbgSymbol.trim().toUpperCase();
    if (!/^[A-Z0-9&._-]{1,30}$/.test(sym)) { this.dbg.set({ ...d, row: undefined, error: 'Type a stock symbol, for example TCS.' }); return; }
    const node = JSON.parse(JSON.stringify(d.node));
    node.enabled = true;
    const condition = node.type === 'group' ? node : newGroupNode([node]);
    const definition = { ...this.rule, condition, baseFilter: newGroupNode() };
    this.dbgBusy.set(true);
    this.api.post<any>('/rules/scan', { definition, universe: 'SINGLE', symbols: [sym] }).subscribe({
      next: r => {
        this.dbgBusy.set(false);
        const data = r.data;
        if (data.status === 'NO_DATA') { this.dbg.set({ ...d, row: undefined, error: data.message }); return; }
        const row = data.rows?.[0];
        const read = [data.read_timeframe, ...(data.also_read || [])].filter(Boolean).join(', ');
        this.dbg.set({ ...d, row, read, error: row ? undefined : (data.missing?.[0]?.problem || 'No stored prices for this stock.') });
      },
      error: e => { this.dbgBusy.set(false); this.dbg.set({ ...d, row: undefined, error: e?.error?.message || 'The filter could not be judged.' }); },
    });
  }

  // ------------------------------------------------------------------ open / save

  pickStrategy(v: string): void {
    this.pick.set(v);
    let def: any = null;
    this.savedId = null;
    if (v.startsWith('s:')) {
      const s = [...(this.saved()?.mine || []), ...(this.saved()?.shared || [])].find((x: any) => x.id === Number(v.slice(2)));
      // Protected logic (V135): the server sent no definition. Remember the scan's id so Run Scan
      // asks the server to run the real thing, instead of silently running an empty starter rule.
      this.protectedId.set(s?.protected && !s?.definition ? s.id : null);
      this.protectedNote.set(s?.definition_withheld || null);
      def = s?.definition; if (s) { this.name = s.name; this.description = s.description || ''; this.shareChoice = s.shared || 'none'; this.owner = s.owner_name || this.owner; if ((this.saved()?.mine || []).some((x: any) => x.id === s.id)) this.savedId = s.id; }
    } else if (v.startsWith('l:')) {
      const l = this.library().find(x => x.key === v.slice(2));
      def = l?.rule; if (l) { this.name = l.name; this.description = (l as any).description || ''; this.shareChoice = 'none'; this.owner = 'TradeRakshak library'; }
    } else { this.name = 'Untitled scan'; this.description = ''; this.shareChoice = 'none'; this.owner = this.auth.currentUser()?.name || 'me'; }
    if (!v.startsWith('s:')) { this.protectedId.set(null); this.protectedNote.set(null); }
    this.alertInfo.set(null); this.alertHistory.set([]); this.alertMsg.set(null); this.bt.set(null); this.btErr.set(null);
    this.alert = this.defaultAlert();
    if (this.panel() === 'share') this.panel.set(null);
    const next = def ? JSON.parse(JSON.stringify(def)) : this.starterRule();
    next.condition ??= newGroupNode(); next.baseFilter ??= newGroupNode();
    if (next.universe && next.universe !== 'ALL') this.universe = next.universe;
    this.past.push(this.lastSnap);
    this.future = [];
    this.rule = next;

    this.setTfs(this.meta());
    this.ctx.editing = null;
    this.lastSnap = this.snap();
    this.res.set(null);
    this.recheck();
    this.dirty.set(false);
    this.loadAlert();
  }

  checkName(): boolean {
    if (FORBIDDEN.test(this.name)) { this.msg.set('⚠ ' + WORD_MESSAGE); return false; }
    return true;
  }

  /**
   * Saves the strategy: an update when it is mine, otherwise a new one in My strategies (a library or
   * shared strategy is saved as my own copy). An unnamed strategy is named after the moment it is saved,
   * so the one main button never stops at a name; Rename changes it. Resolves false with the reason shown.
   */
  private async saveStrategy(): Promise<boolean> {
    let name = this.name.trim();
    if (!name || name === 'Untitled scan') {
      name = 'Strategy ' + new Date(Date.now() + 5.5 * 3600e3).toISOString().slice(0, 16).replace('T', ' ');
      this.name = name;
    }
    if (!this.checkName()) return false;
    this.recheck();
    if (!this.rule.condition.items.length) { this.msg.set('⚠ Add at least one condition.'); return false; }
    if (this.ruleProblems().length) { this.msg.set('⚠ ' + this.ruleProblems()[0]); return false; }
    const def = { ...this.rule, universe: this.universe === 'SINGLE' ? 'SINGLE' : this.universe };
    const description = this.description.trim();
    if (FORBIDDEN.test(description)) { this.msg.set('⚠ ' + WORD_MESSAGE); return false; }
    const req = this.savedId ? this.api.put<any>(`/rules/strategies/${this.savedId}`, { name, description, definition: def })
      : this.api.post<any>('/rules/strategies', { name, description, definition: def });
    try {
      const r = await firstValueFrom(req);
      this.saved.set(r.data.list);
      const mine = (r.data.list?.mine || []).find((s: any) => s.id === r.data.id) || (r.data.list?.mine || []).find((s: any) => s.name === name);
      if (mine) { this.savedId = mine.id; this.pick.set('s:' + mine.id); }
      this.dirty.set(false);
      if (mine && this.saved()?.can_share && this.shareChoice !== (mine.shared || 'none')) this.share(true);
      return true;
    } catch (e: any) {
      this.msg.set('⚠ ' + (e?.error?.message || 'The strategy could not be saved.'));
      return false;
    }
  }

  /**
   * The one main button: save, run, then the alert (on when its switch is on; an alert that exists is
   * saved with its switch either way, so switching it off here really switches it off), then Results.
   * A strategy this login cannot save (a protected one, or a role without saving) is only run, and says so.
   */
  async saveAndRun(): Promise<void> {
    this.menu.set(null);
    this.msg.set(null);
    const canSave = !!this.meta()?.can_save && !this.protectedId();
    let savedOk = false;
    if (canSave) {
      this.saving.set(true);
      savedOk = await this.saveStrategy();
      this.saving.set(false);
      if (!savedOk) return;
    }
    await this.runScan();
    let alertNote = '';
    if (savedOk) alertNote = await this.syncAlert();
    const parts = [savedOk ? `✓ Saved "${this.name}" and ran it.` : canSave ? '' : 'ⓘ Ran without saving: ' + (this.protectedId() ? 'this strategy belongs to the platform.' : 'your role cannot save strategies.')];
    if (alertNote) parts.push(alertNote);
    this.msg.set(parts.filter(Boolean).join(' '));
    setTimeout(() => this.resultsBox?.nativeElement.scrollIntoView({ behavior: 'smooth', block: 'start' }), 0);
  }

  /** Saves the alert after a save; returns a sentence for the status line ('' when there is nothing to say). */
  private async syncAlert(): Promise<string> {
    const id = this.alertId();
    if (!id) return '';
    try {
      const info = (await firstValueFrom(this.api.get<any>(`/rules/strategies/${id}/alert`))).data;
      this.alertInfo.set(info);
      if (!this.alert.active && !info.alert) return '';
      if (!info.can_alert) return this.alert.active ? 'ⓘ The alert was not turned on: your role cannot create alerts.' : '';
      const r = await firstValueFrom(this.api.put<any>(`/rules/strategies/${id}/alert`, this.alertBody()));
      this.alertInfo.set(r.data);
      this.alertMsg.set(null);
      this.loadHistory(id);
      return this.alert.active ? 'Alert on: ' + (r.data.alert?.when || '') + '.' : 'Alert off.';
    } catch (e: any) {
      const why = e?.error?.message || 'The alert could not be saved.';
      this.alertMsg.set('⚠ ' + why);
      return '⚠ The alert was not saved: ' + why;
    }
  }

  private alertBody(): any {
    const a = this.alert;
    const body: any = { universe: this.universe, schedule: a.schedule, run_at: a.run_at, delay_seconds: a.delay_seconds,
      notify: !!a.notify, telegram: !!a.telegram, email: !!a.email, active: !!a.active, name: (a.name || '').trim(),
      notify_when: a.notify_when, active_until: a.active_until || '', market_hours_only: !!a.market_hours_only };
    if (this.universe === 'SINGLE') body.symbols = this.symbolsText.split(/[\s,]+/).map(x => x.trim().toUpperCase()).filter(Boolean).slice(0, 100);
    return body;
  }

  /** The opened saved scan (mine or shared with me), or null for a new or library scan. */
  current(): any {
    const v = this.pick();
    if (!v.startsWith('s:')) return null;
    const id = Number(v.slice(2));
    return [...(this.saved()?.mine || []), ...(this.saved()?.shared || [])].find((x: any) => x.id === id) || null;
  }
  myId(): number { return this.saved()?.owner_id ?? -1; }
  mineId(): number | null { return this.savedId; }
  /** The saved scan an alert runs: mine, or one shared with me. */
  alertId(): number | null { return this.current()?.id ?? null; }
  isFacilitator(): boolean { return (this.auth.currentUser()?.role || '').toUpperCase() === 'FACILITATOR'; }
  canClone(): boolean { return !!this.meta()?.can_save && (this.pick().startsWith('l:') || (!!this.current() && !this.savedId)); }
  /** A daily candle's time is always 00:00, so only the date is shown. */
  dayOnly(t: string): string { return String(t || '').replace(/ 00:00$/, ''); }
  tfName(code: string): string { return this.ctx.tfs.find(t => t.code === code)?.label || code; }

  openShare(): void {
    if (this.savedId) this.shareChoice = this.current()?.shared || 'none';
    this.panel.set('share');
  }

  share(quiet = false): void {
    if (!this.savedId) return;
    this.api.put<any>(`/rules/strategies/${this.savedId}/share`, { shared: this.shareChoice }).subscribe({
      next: r => {
        this.saved.set(r.data.list);
        if (!quiet) this.panel.set(null);
        const who = this.shareChoice === 'none' ? 'Only you can see it now.' : this.shareChoice === 'students' ? 'Shared with your students (read-only).' : 'Shared with your institute (read-only).';
        this.msg.set('✓ ' + (quiet ? 'Saved. ' : '') + who);
      },
      error: e => this.msg.set('⚠ ' + (e?.error?.message || 'Sharing could not be changed.')),
    });
  }

  toggleLike(c: any): void {
    const req = c.liked ? this.api.delete<any>(`/rules/strategies/${c.id}/like`) : this.api.post<any>(`/rules/strategies/${c.id}/like`, {});
    req.subscribe({
      next: r => {
        const s = this.saved();
        if (!s) return;
        const upd = (x: any) => x.id === c.id ? { ...x, likes: r.data.likes, liked: r.data.liked } : x;
        this.saved.set({ ...s, mine: s.mine.map(upd), shared: s.shared.map(upd) });
      },
      error: e => this.msg.set('⚠ ' + (e?.error?.message || 'The heart could not be saved.')),
    });
  }

  /** Duplicate / Clone: a saved or shared scan is copied on the server into My scans; anything else becomes an unsaved copy. */
  duplicate(): void {
    const c = this.current();
    if (c) {
      this.api.post<any>(`/rules/strategies/${c.id}/clone`, {}).subscribe({
        next: r => { this.saved.set(r.data.list); this.pickStrategy('s:' + r.data.id); this.msg.set(`✓ Copied to My scans as "${r.data.name}".`); },
        error: e => this.msg.set('⚠ ' + (e?.error?.message || 'The scan could not be copied.')),
      });
      return;
    }
    this.savedId = null;
    this.pick.set('');
    this.name = (this.name === 'Untitled scan' ? 'Untitled scan' : this.name + ' (copy)').slice(0, 60);
    this.owner = this.auth.currentUser()?.name || 'me';
    this.shareChoice = 'none';
    this.msg.set('✓ This is now your own unsaved copy. Press Save scan to keep it.');
  }

  exportScan(): void {
    const text = 'For education only. Not a buy or sell call.\n\n' + this.name + '\n' + (this.description ? this.description + '\n' : '') + '\n' + this.scanText() + '\n';
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
    a.download = (this.name || 'scan').replace(/[^A-Za-z0-9 _-]/g, '').trim().replace(/\s+/g, '-') + '.txt';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
    this.msg.set('✓ Exported as text. Paste scan text reads it back.');
  }

  remove(): void {
    if (!this.savedId) return;
    if (!confirm(`Delete "${this.name}"? Alerts that run it are deleted too. This cannot be undone.`)) return;
    this.api.delete<any>(`/rules/strategies/${this.savedId}`).subscribe({
      next: r => { this.saved.set(r.data.list); const n = this.name; this.pickStrategy(''); this.msg.set(`✓ Deleted "${n}".`); },
      error: e => this.msg.set('⚠ ' + (e?.error?.message || 'The scan could not be deleted.')),
    });
  }

  // ------------------------------------------------------------------ alerts

  /** The opened strategy's alert, into the Alert section; a strategy with none starts with the switch off. */
  loadAlert(): void {
    this.alertMsg.set(null);
    const id = this.alertId();
    if (!id) { this.alertInfo.set(null); return; }
    this.api.get<any>(`/rules/strategies/${id}/alert`).subscribe({
      next: r => {
        if (this.alertId() !== id) return;   // another strategy was opened meanwhile
        const d = r.data;
        this.alertInfo.set(d);
        const a = d.alert;
        this.alert = a ? { name: a.name || '', notify_when: a.notify_when || 'NEW', schedule: a.schedule, run_at: a.run_at || '16:00',
            delay_seconds: a.delay_seconds, active_until: a.active_until || '', notify: a.notify, telegram: a.telegram, email: !!a.email,
            market_hours_only: !!a.market_hours_only, active: a.active }
          : this.defaultAlert();
        if (a) this.loadHistory(id); else this.alertHistory.set([]);
      },
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alert could not be opened.')),
    });
  }

  private loadHistory(id: number): void {
    this.api.get<any>(`/rules/strategies/${id}/alert/history`).subscribe({ next: r => this.alertHistory.set(r.data.rows || []), error: () => this.alertHistory.set([]) });
  }

  checkAlert(): void {
    const id = this.alertId();
    if (!id) return;
    this.alertBusy.set(true);
    this.alertMsg.set('Checking the stocks now…');
    this.api.post<any>(`/rules/strategies/${id}/alert/check`, {}).subscribe({
      next: r => { this.alertBusy.set(false); const d = r.data; this.loadAlert(); this.alertMsg.set(d.posted ? `✓ Reported ${d.posted} stock${d.posted === 1 ? '' : 's'}: ${d.status}` : 'ⓘ ' + (d.message || 'Nothing new to report.')); },
      error: e => { this.alertBusy.set(false); this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alert could not be checked.')); },
    });
  }

  deleteAlert(): void {
    const id = this.alertId();
    if (!id || !confirm('Delete this alert and its history? This cannot be undone.')) return;
    this.api.delete<any>(`/rules/strategies/${id}/alert`).subscribe({
      next: r => { this.alertInfo.set(r.data); this.alertHistory.set([]); this.alertMsg.set('✓ Alert deleted.'); },
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alert could not be deleted.')),
    });
  }

  // ------------------------------------------------------------------ backtest by date

  backtest(): void {
    this.recheck();
    if (!this.rule.condition.items.length) { this.btErr.set('Add at least one filter.'); return; }
    if (this.ruleProblems().length) { this.btErr.set(this.ruleProblems()[0]); return; }
    if (!this.btFrom || !this.btTo) { this.btErr.set('Choose both dates.'); return; }
    const body: any = { definition: this.rule, universe: this.universe, from: this.btFrom, to: this.btTo };
    if (this.universe === 'SINGLE') body.symbols = this.symbolsText.split(/[\s,]+/).map(x => x.trim().toUpperCase()).filter(Boolean).slice(0, 100);
    this.btBusy.set(true); this.btErr.set(null); this.bt.set(null);
    this.api.post<any>('/rules/backtest', body).subscribe({
      next: r => { this.btBusy.set(false); this.bt.set(r.data); this.btView = 'dates'; setTimeout(() => document.querySelector('[aria-label="Backtest results list"]')?.scrollIntoView({ behavior: 'smooth', block: 'nearest' }), 0); },
      error: e => { this.btBusy.set(false); this.btErr.set(e?.error?.message || 'The backtest could not be run. Try again in a moment.'); },
    });
  }

  /** The range starts as the 30 days ending on the last date this login is shown prices for (the data lag). */
  private btDefaults(cutOff?: string): void {
    const end = /^\d{4}-\d{2}-\d{2}$/.test(cutOff || '') && cutOff! < this.today ? cutOff! : this.today;
    this.btMax = end;
    this.btTo = end;
    this.btFrom = new Date(Date.parse(end + 'T00:00:00Z') - 30 * 86400e3).toISOString().slice(0, 10);
  }

  btCsv(): void {
    const b = this.bt();
    if (!b?.dates?.length) return;
    const lines = [['Candle', 'Stocks', 'Condition met on'], ...b.dates.map((d: any) => [d.when, String(d.count), d.stocks.map((x: any) => x.symbol).join(' ')])];
    const text = 'For education only. Not a buy or sell call. Shows only where the filters were met, nothing about prices afterwards.\n'
      + lines.map(l => l.map(x => /[",\n]/.test(x) ? '"' + x.replace(/"/g, '""') + '"' : x).join(',')).join('\n');
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([text], { type: 'text/csv' }));
    a.download = (this.name || 'scan').replace(/[^A-Za-z0-9 _-]/g, '').trim().replace(/\s+/g, '-') + '-backtest.csv';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }

  // ------------------------------------------------------------------ favourites (this browser)

  private readFavs(): string[] { try { return JSON.parse(localStorage.getItem(FAV_KEY) || '[]'); } catch { return []; } }

  // ── Customize columns ────────────────────────────────────────────────────

  /**
   * The saved column choice, filtered back against {@link OPT_COLS}.
   *
   * <p>Filtered rather than trusted: the stored value is whatever is in this browser, possibly from
   * an older build that offered a column this one does not, and an unknown key would render an
   * empty cell in every row. An empty or unreadable value means "all of them".
   */
  private readCols(): OptCol[] {
    try {
      const raw = JSON.parse(localStorage.getItem(COLS_KEY) || 'null');
      if (!Array.isArray(raw)) return OPT_COLS.map(c => c.key);
      const known = raw.filter((k: any): k is OptCol => OPT_COLS.some(c => c.key === k));
      return known.length ? [...new Set(known)] : OPT_COLS.map(c => c.key);
    } catch { return OPT_COLS.map(c => c.key); }
  }

  private saveCols(next: OptCol[]): void {
    this.cols.set(next);
    try { localStorage.setItem(COLS_KEY, JSON.stringify(next)); } catch { /* private window: the choice simply does not persist */ }
  }

  colShown(k: OptCol): boolean { return this.cols().includes(k); }

  /** The last visible column may not be hidden: a table of Sr. and Symbol alone says nothing. */
  canHide(k: OptCol): boolean { return !this.colShown(k) || this.cols().length > 1; }

  toggleCol(k: OptCol): void {
    if (this.colShown(k)) {
      if (!this.canHide(k)) return;
      this.saveCols(this.cols().filter(x => x !== k));
    } else {
      // Back in at its natural place, so showing a column again does not send it to the end.
      const order = OPT_COLS.map(c => c.key);
      this.saveCols([...this.cols(), k].sort((a, b) => order.indexOf(a) - order.indexOf(b)));
    }
  }

  resetCols(): void { this.saveCols(OPT_COLS.map(c => c.key)); }

  colLabel(k: OptCol): string { return OPT_COLS.find(c => c.key === k)?.label ?? k; }
  colTitle(k: OptCol): string { return OPT_COLS.find(c => c.key === k)?.title ?? ''; }

  /** A yyyy-MM-dd day as "18 Dec 2026"; read as a calendar day, so no time zone can move it. */
  fmtDay(d: string | null | undefined): string {
    if (!d || !/^\d{4}-\d{2}-\d{2}/.test(d)) return '–';
    return new Date(d.slice(0, 10) + 'T00:00:00Z').toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
  }

  /** What a cell shows, as text: the same words on screen, in Copy, CSV and Excel. */
  cellText(r: any, k: OptCol): string {
    switch (k) {
      case 'sector': return r.sector || '';
      case 'close': return r.close == null ? '' : String(r.close);
      case 'change_pct': return r.change_pct == null ? '' : String(r.change_pct);
      case 'market_cap': return r.market_cap || (this.res()?.amfi?.loaded ? '' : 'Not loaded');
      case 'qualify_date': return r.qualify_date ? (r.qualify_limited ? 'on or before ' : '') + r.qualify_date : '';
      case 'run_date': return r.run_date || this.res()?.run_date || '';
    }
  }

  /**
   * The shared builder handed back an edited rule.
   *
   * <p>Routed through the same {@link changed} the tree used, so undo and redo, the plain-English
   * view and the unsaved-work mark all behave as before: only where the rule comes from has changed.
   */
  /**
   * The widths the builder may offer, for the segment this scan is written in.
   *
   * <p>Straight from the timeframe registry the server sent, so a width with no candles behind it is
   * greyed with the reason instead of being picked and failing at Run Scan. Super Admin is sent the
   * unusable ones too; everyone else only sees what they may use.
   */
  tfChoices(): any[] | null {
    const all = this.meta()?.timeframes;
    if (!all) return null;
    const seg = this.rule?.segment === 'FUTURES' ? 'FUTURES' : 'CASH';
    const list = all[seg];
    return Array.isArray(list) ? list : null;
  }

  ruleChanged(next: any): void {
    if (!next) return;
    this.rule = next;
    this.changed();
  }

  /** Symbol + the chosen columns + Result and Why (Debug mode): what a full-width row spans. */
  span(): number { return 1 + this.cols().length + (this.debugMode() ? 2 : 0); }
  private favKey(): string { return this.pick() || 'new'; }
  isFav(): boolean { return this.favs().includes(this.favKey()); }
  toggleFav(): void {
    const k = this.favKey();
    const next = this.isFav() ? this.favs().filter(x => x !== k) : [...this.favs(), k];
    this.favs.set(next);
    try { localStorage.setItem(FAV_KEY, JSON.stringify(next)); } catch { /* private mode */ }
  }

  // ------------------------------------------------------------------ run

  /** Runs the conditions on the chosen stocks; the outcome (rows or the reason) lands in Results. */
  async runScan(): Promise<void> {
    this.recheck();
    const guarded = this.protectedId();
    if (!guarded && !this.rule.condition.items.length) { this.error.set('Add at least one condition.'); this.res.set(null); return; }
    if (!guarded && this.ruleProblems().length) { this.error.set(this.ruleProblems()[0]); this.res.set(null); return; }
    // A protected strategy is run by id: the server reads its conditions and the browser never has them.
    const body: any = guarded ? { strategy_id: guarded, universe: this.universe }
                              : { definition: this.rule, universe: this.universe };
    if (this.universe === 'SINGLE') body.symbols = this.symbolsText.split(/[\s,]+/).map(s => s.trim().toUpperCase()).filter(Boolean).slice(0, 100);
    this.busy.set(true); this.error.set(null); this.open.clear(); this.page.set(1);
    try {
      const r = await firstValueFrom(this.api.post<any>('/rules/scan', body));
      this.res.set(r.data);
    } catch (e: any) {
      this.res.set(null);
      this.error.set(e?.error?.message || 'The strategy could not be run. Try again in a moment.');
    } finally {
      this.busy.set(false);
    }
  }

  // ------------------------------------------------------------------ results

  lag(): any { return this.res()?.data_lag ?? this.meta()?.data_lag; }
  asOf(): string { const d = this.res()?.data_as_of; return d ? this.fmtCandle(d) : (this.lag()?.cut_off ? 'up to ' + this.lag().cut_off : 'latest stored candle'); }

  /** Rows after the met-only choice, the search and the sort, numbered in scan order. */
  view(): any[] {
    const r = this.res();
    if (!r?.rows) return [];
    let rows = r.rows.filter((x: any) => this.debugMode() || x.met).map((x: any, i: number) => ({ ...x, sr: i + 1 }));
    const q = this.search.trim().toLowerCase();
    if (q) rows = rows.filter((x: any) => x.symbol.toLowerCase().includes(q) || String(x.name || '').toLowerCase().includes(q));
    const k = this.sortKey, d = this.sortDir;
    return rows.sort((a: any, b: any) => {
      const x = a[k], y = b[k];
      if (x == null && y == null) return 0;
      if (x == null) return 1;
      if (y == null) return -1;
      return (typeof x === 'number' ? x - y : String(x).localeCompare(String(y))) * d;
    });
  }

  pages(): number { return Math.max(1, Math.ceil(this.view().length / this.perPage())); }
  pageRows(): any[] { const p = Math.min(this.page(), this.pages()); return this.view().slice((p - 1) * this.perPage(), p * this.perPage()); }
  goPage(p: number): void { if (Number.isFinite(p)) this.page.set(Math.min(Math.max(1, Math.round(p)), this.pages())); }
  pageNumbers(): number[] {
    const n = this.pages(), cur = Math.min(this.page(), n);
    const from = Math.max(1, Math.min(cur - 2, n - 4)), to = Math.min(n, from + 4);
    return Array.from({ length: to - from + 1 }, (_, i) => from + i);
  }

  sortBy(k: SortKey): void { if (this.sortKey === k) this.sortDir = this.sortDir === 1 ? -1 : 1; else { this.sortKey = k; this.sortDir = k === 'change_pct' || k === 'close' || k === 'qualify_date' ? -1 : 1; } }
  arrow(k: SortKey): string { return this.sortKey === k ? (this.sortDir === 1 ? ' ▲' : ' ▼') : ''; }
  ariaSort(k: SortKey): string { return this.sortKey === k ? (this.sortDir === 1 ? 'ascending' : 'descending') : 'none'; }
  /** The "why" text is pinned to the left of the scrolling table, so it may be no wider than the part on screen. */
  whyW = 600;
  @ViewChild('wrap') wrap?: ElementRef<HTMLElement>;
  toggleWhy(s: string): void {
    this.whyW = Math.max(220, (this.wrap?.nativeElement.clientWidth ?? 620) - 24);
    this.open.has(s) ? this.open.delete(s) : this.open.add(s);
  }

  fmtChange(v: number | null): string {
    if (v == null) return '–';
    return (v > 0 ? '▲ +' : v < 0 ? '▼ ' : '') + v.toFixed(2) + '%';
  }

  vals(v: Record<string, number | null>): string {
    const e = Object.entries(v || {});
    return e.length ? ' (' + e.map(([k, x]) => k + ' ' + (x === null ? 'not enough candles' : (Math.round(x * 100) / 100).toLocaleString('en-IN'))).join(', ') + ')' : '';
  }

  fmtCandle(c: string | null): string {
    if (!c) return '–';
    const d = new Date(c + 'Z');
    const day = d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
    const intraday = c.length > 10 && c.slice(11, 16) !== '00:00';
    return intraday ? day + ' ' + c.slice(11, 16) + ' IST' : day;
  }

  /**
   * The table as rows of text, for Copy and CSV.
   *
   * <p>Follows the chosen columns, so a file is what the screen showed. Exporting the fixed six
   * regardless would quietly hand back columns the person had hidden, and in a different order
   * from the one they arranged.
   */
  private tableLines(): string[][] {
    const keys = this.cols();
    const debug = this.debugMode();
    return [['Symbol', ...keys.map(k => this.colLabel(k)), ...(debug ? ['Result'] : [])],
      ...this.view().map(r => [r.symbol, ...keys.map(k => this.cellText(r, k)),
        ...(debug ? [r.problem ? 'Not judged' : r.met ? 'Met' : 'Not met'] : [])])];
  }


  copyTable(): void { this.copyText(this.tableLines().map(l => l.join('\t')).join('\n')); }

  xlBusy = signal(false);

  /**
   * The stocks table as an .xlsx file.
   *
   * <p>The server writes the workbook, as it does for every other Excel download in the app, but
   * from the rows this screen is showing rather than from a fresh scan: a scan run again here could
   * answer differently and hand back stocks the person never saw.
   */
  excel(): void {
    const lines = this.tableLines();
    if (lines.length < 2) { this.msg.set('⚠ There are no stocks to export yet.'); return; }
    this.xlBusy.set(true);
    this.api.postBlob('/rules/scan/excel', {
      title: this.name || 'Scan',
      as_of: this.asOf(),
      headers: lines[0],
      rows: lines.slice(1),
    }).subscribe({
      next: blob => {
        this.xlBusy.set(false);
        const a = document.createElement('a');
        a.href = URL.createObjectURL(blob);
        a.download = (this.name || 'scan').replace(/[^A-Za-z0-9 _-]/g, '').trim().replace(/\s+/g, '-') + '.xlsx';
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        setTimeout(() => URL.revokeObjectURL(a.href), 1000);
      },
      error: () => { this.xlBusy.set(false); this.msg.set('⚠ The Excel file could not be built. Try CSV instead.'); },
    });
  }

  csv(): void {
    const esc = (s: string) => /[",\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
    // A leading = + - @ would make a spreadsheet treat a cell as a formula.
    const safe = (s: string) => /^[=+\-@]/.test(s) && !/^-?\d/.test(s) ? "'" + s : s;
    const text = 'For education only. Not a buy or sell call.\n' + this.tableLines().map(l => l.map(x => esc(safe(x))).join(',')).join('\n');
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([text], { type: 'text/csv' }));
    a.download = (this.name || 'scan').replace(/[^A-Za-z0-9 _-]/g, '').trim().replace(/\s+/g, '-') + '.csv';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  }

  copyText(t: string): void {
    if (!t) { this.msg.set('⚠ Nothing to copy yet.'); return; }
    navigator.clipboard?.writeText(t).then(() => this.msg.set('✓ Copied.'), () => this.msg.set('⚠ The browser did not allow copying.'));
  }
}

void newId;
