import { Component, ElementRef, HostListener, OnInit, ViewChild, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';
import { CHART_SCAN_KEY, RuleBuilderComponent, WORD_MESSAGE, loadRuleModule, ruleTools } from './rule-module';
import { Tf, TreeCtx, indicatorOp, newClause, newGroupNode, newId } from './rule-tree';

const FORBIDDEN = /\b(buy|sell|long|short|bull|bullish|bear|bearish|target|stop[\s-]?loss|entry|exit|signal)s?\b/i;
const FAV_KEY = 'tr.scanner.favourites';
const COLS_KEY = 'tr.scanner.columns';
const HISTORY = 50;

type SortKey = 'sr' | 'name' | 'symbol' | 'close' | 'change_pct' | 'volume';

/**
 * The columns a person may hide or reorder.
 *
 * <p>Sr. and Symbol are deliberately not among them: both are stuck to the left of the table while
 * it scrolls sideways (.s1 at left:0, .s2 at left:44px), so their offsets only hold while they are
 * the first two columns. Everything else is free.
 */
type OptCol = 'name' | 'close' | 'change_pct' | 'volume';
const OPT_COLS: Array<{ key: OptCol; label: string }> = [
  { key: 'name', label: 'Stock Name' },
  { key: 'close', label: 'Close' },
  { key: 'change_pct', label: '%_Change' },
  { key: 'volume', label: 'Volume' },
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
    .panel{border:1px solid var(--border);border-radius:12px;padding:10px 12px;background:var(--surface-raised);min-width:0}
    .title{display:flex;flex-wrap:wrap;align-items:center;gap:6px 10px}
    .title input{font-size:16px;font-weight:700;background:transparent;border:1px solid transparent;border-radius:8px;padding:4px 6px;color:var(--text);min-width:0;flex:1 1 220px}
    .title input:hover,.title input:focus{border-color:var(--border-strong)}
    .star{min-width:36px;min-height:36px;border:0;background:none;font-size:20px;color:var(--text-muted)}
    .star.on{color:var(--tx-f59e0b, #f59e0b)}
    .links a,.links button{font-size:12.5px;border:1px solid var(--border);border-radius:999px;padding:4px 10px;color:var(--text-2);background:var(--surface);min-height:32px}
    .note{display:flex;flex-wrap:wrap;gap:4px 14px;font-size:12.5px;color:var(--text-2);border:1px solid var(--border);border-radius:10px;padding:7px 10px;background:var(--surface)}
    .tag{border:1px solid var(--border-strong);border-radius:5px;padding:0 6px}
    .plain{font-size:13px;line-height:1.5;background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:8px 10px;white-space:pre-wrap}
    .err{color:var(--danger-text,var(--danger))}
    .ok{color:var(--success-text,var(--success))}
    .help{font-size:13px;line-height:1.55}
    /* results */
    .wrap{overflow:auto;max-height:70vh;border:1px solid var(--border);border-radius:10px}
    .tbl{width:100%;border-collapse:separate;border-spacing:0;font-size:13px;white-space:nowrap}
    .tbl th,.tbl td{padding:7px 9px;border-bottom:1px solid var(--border);text-align:left;background:var(--surface)}
    .tbl th{position:sticky;top:0;z-index:2;background:var(--table-head,var(--surface-raised));font-weight:700;color:var(--text-2)}
    .tbl th button{background:none;border:0;color:inherit;font:inherit;padding:0;min-height:28px}
    .tbl .n{text-align:right;font-variant-numeric:tabular-nums}
    .tbl .s1{position:sticky;left:0;z-index:1;min-width:44px}
    .tbl .s2{position:sticky;left:44px;z-index:1;box-shadow:1px 0 0 var(--border)}
    .tbl th.s1,.tbl th.s2{z-index:3}
    .sym{font-weight:700;color:var(--primary);background:none;border:0;padding:0;min-height:28px}
    .up{color:var(--success-text,var(--tx-15803d, #15803d));background:var(--success-soft,rgba(22,163,74,.1)) !important}
    .down{color:var(--danger-text,var(--tx-b91c1c, #b91c1c));background:var(--danger-soft,rgba(220,38,38,.1)) !important}
    .why td{white-space:normal;background:var(--surface-sunken,var(--surface))}
    .whybox{position:sticky;left:9px;display:block;max-width:680px;white-space:normal}
    .met{color:var(--success-text,var(--tx-15803d, #15803d));font-weight:600}
    .notmet{color:var(--text-muted)}
    .skel{height:14px;border-radius:4px;background:linear-gradient(90deg,var(--surface-raised),var(--surface-hover),var(--surface-raised));background-size:200% 100%;animation:sh 1.2s infinite}
    @keyframes sh{0%{background-position:200% 0}100%{background-position:-200% 0}}
    .pager{display:flex;flex-wrap:wrap;gap:6px;align-items:center;justify-content:space-between;margin-top:8px}
    .pager .pg{min-width:36px;min-height:36px;border:1px solid var(--border);border-radius:8px;background:var(--surface);color:var(--text-2)}
    .pager .pg.on{background:var(--primary);color:#fff;border-color:var(--primary)}
    .runbar{position:sticky;bottom:0;z-index:20;padding:8px 0;background:linear-gradient(transparent,var(--bg) 30%)}
    @media (min-width:768px){.runbar{display:none}}
    .more{position:relative;display:inline-block}
    .menu{position:absolute;z-index:30;top:100%;left:0;margin-top:4px;min-width:210px;background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:10px;box-shadow:0 10px 28px rgba(0,0,0,.25);padding:4px}
    .menu button{display:block;width:100%;text-align:left;padding:9px 10px;border-radius:7px;background:none;border:0;color:var(--text-2);font-size:13px;min-height:38px}
    .menu button:hover,.menu button:focus{background:var(--surface-hover,rgba(127,127,127,.14))}
    .menu button:disabled{opacity:.4}
    .heart{min-height:32px;border:1px solid var(--border);border-radius:999px;padding:2px 10px;background:var(--surface);color:var(--text-2);font-size:13px}
    .heart.on{color:var(--tx-e11d48, #e11d48);border-color:var(--bd-e11d48, #e11d48)}
    .grid2{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:8px 12px}
    .lbl{display:block;font-size:12px;color:var(--text-muted);margin-bottom:3px}
    .chipx{display:inline-block;border:1px solid var(--border);border-radius:999px;padding:1px 8px;margin:2px 4px 2px 0;font-size:12px;background:var(--surface)}
    @media (min-width:1280px){.two{display:grid;grid-template-columns:minmax(0,1.05fr) minmax(0,1fr);gap:16px;align-items:start}.right{position:sticky;top:8px}}
  `],
  template: `
    <div class="p-3 md:p-5" style="min-width:0">
      <!-- a) Title bar -->
      <div class="panel mb-3">
        <div class="title">
          <button type="button" class="star" [class.on]="isFav()" (click)="toggleFav()" [attr.aria-pressed]="isFav()" [attr.aria-label]="isFav() ? 'Remove from favourites' : 'Add to favourites'" title="Favourite">{{ isFav() ? '★' : '☆' }}</button>
          <input [(ngModel)]="name" maxlength="60" aria-label="Scan name" (blur)="checkName()">
          <span class="muted">by {{ owner }}</span>
          @if (current(); as c) {
            @if (c.shared && c.shared !== 'none') {
              @if (c.owner_id === myId()) { <span class="heart" [title]="'Hearts from the people this scan is shared with'">♥ {{ c.likes || 0 }}</span> }
              @else { <button type="button" class="heart" [class.on]="c.liked" (click)="toggleLike(c)" [attr.aria-pressed]="!!c.liked" [attr.aria-label]="(c.liked ? 'Take back your heart' : 'Give this scan a heart') + ', ' + (c.likes || 0) + ' hearts'">{{ c.liked ? '♥' : '♡' }} {{ c.likes || 0 }}</button> }
            }
          }
          @if (canClone()) { <button type="button" class="heart" (click)="duplicate()" title="Make your own copy in My scans">⎘ Clone to My scans</button> }
          <span class="links bar">
            <button type="button" (click)="showHelp.set(!showHelp())" [attr.aria-expanded]="showHelp()">Guide</button>
            <button type="button" (click)="openExamples()">Examples</button>
            <a routerLink="/feedback">Feedback</a>
            @if (meta()?.is_super_admin) { <a routerLink="/scanner-settings">⚙ Scanner settings</a> }
          </span>
        </div>
        @if (current()?.description) { <div class="muted mt-1">{{ current().description }}</div> }
        @if (showHelp()) {
          <div class="help mt-2">
            <b>How a scan works.</b> A group lists filters. "All" means every switched-on filter must be met; "any 2" means at least two.
            A group can hold groups, so "any 1" of several "all" groups means "at least one of these sets is fully met".
            Each filter is judged on the latest closed candle of its own timeframe, or on the candle you choose under "Candle".
            Tap any part of a filter to change it. The switch keeps a filter without using it. Only timeframes with stored data are offered.
          </div>
        }
        <div class="bar mt-2">
          <select class="input" style="width:auto;max-width:280px" [ngModel]="pick()" (ngModelChange)="pickStrategy($event)" aria-label="Open a scan" id="scan-pick">
            <option value="">New scan</option>
            @if (saved()?.mine?.length) { <optgroup label="My scans">@for (s of saved()!.mine; track s.id) { <option [value]="'s:' + s.id">{{ s.name }}</option> }</optgroup> }
            @if (saved()?.shared?.length) { <optgroup label="Shared with me (read-only)">@for (s of saved()!.shared; track s.id) { <option [value]="'s:' + s.id">{{ s.name }} · {{ s.owner_name }}</option> }</optgroup> }
            @if (library().length) { <optgroup label="Ready-made library">@for (l of library(); track l.key) { <option [value]="'l:' + l.key">{{ l.name }}</option> }</optgroup> }
          </select>
          <select class="input" style="width:auto" [(ngModel)]="universe" aria-label="Stocks to scan">
            <option value="NIFTY50">Nifty 50</option><option value="NIFTY100">Nifty 100</option><option value="NIFTY200">Nifty 200</option>
            <option value="NIFTY500">Nifty 500</option><option value="FNO">F&amp;O stocks</option><option value="WATCHLIST">My chart watchlist</option>
            <option value="SINGLE">Stocks I type</option>
          </select>
          @if (universe === 'SINGLE') { <input class="input" style="width:220px" [(ngModel)]="symbolsText" maxlength="400" placeholder="TCS, INFY, RELIANCE" aria-label="Stocks, separated by commas"> }
        </div>
      </div>

      <!-- b) Quick filters: phrases become normal clauses in the tree (a fixed phrase list, never code) -->
      <div class="panel mb-3" role="region" aria-label="Quick filters">
        <form class="bar" (submit)="$event.preventDefault(); quick(true)">
          <label class="lbl" for="qf" style="margin:0;font-weight:700;color:var(--text-2)">Quick filters</label>
          <input id="qf" class="input" style="flex:1 1 260px;min-width:0" [(ngModel)]="quickText" name="qf" maxlength="300" autocomplete="off"
                 placeholder="Describe a filter, for example up 4% + high volume" aria-describedby="qf-help">
          <button type="button" class="ib" (click)="quick(false)" title="Add these as filters in the tree, without running">✎ Draw</button>
          <button type="submit" class="ib primary" [disabled]="busy()" title="Add these as filters and run the scan">Go ▶</button>
        </form>
        <div class="bar mt-2">
          @for (ex of quickChips(); track ex) { <button type="button" class="heart" (click)="quickText = ex; quick(false)">＋ {{ ex }}</button> }
          <span id="qf-help" class="muted">Becomes normal filters you can see and change below.</span>
        </div>
        @if (quickParts().length) {
          <ul class="text-sm mt-2" style="list-style:none;padding:0;margin:0" aria-live="polite">
            @for (p of quickParts(); track $index) {
              <li>@if (p.problem) { <span class="err">✗ {{ p.text }}: {{ p.problem }}</span> } @else { <span class="ok">✓ {{ p.text }}</span> <span class="muted">→ {{ p.as }}</span> }</li>
            }
          </ul>
          @if (quickHelpOn()) { <div class="muted mt-1">{{ quickHelpText }}</div> }
        }
      </div>

      <div class="two">
        <div class="left" style="min-width:0">
          <!-- c) Rule tree. Hidden for protected logic: showing an empty starter tree beside the
               notice would read as "this scan has no filters", which is the opposite of the truth. -->
          <div class="panel" [hidden]="!!protectedId()">
            @if (!meta()) { <div class="muted">{{ loadMsg() }}</div> }
            @else {
              <!-- The one shared builder, the same component the Chart's condition markers and alerts
                   mount, so a rule is written the same way and judged by the same engine everywhere.
                   showUniverse is off: this page already has its own "Stocks to scan" picker above. -->
              <app-rule-builder [value]="rule" [baseTf]="rule.timeframe" [showUniverse]="false"
                                [limits]="meta()?.limits" [timeframes]="tfChoices()" [segments]="meta()?.segments ?? null"
                                (changed)="ruleChanged($event)"
                                (debug)="openDebug($event)" (copyText)="copyText($event)"></app-rule-builder>
            }
          </div>

          <!-- Protected logic (V135): the filters belong to the platform, so they are not drawn.
           The scan still runs, on the server, against the real filters. -->
      @if (protectedId()) {
        <div class="panel mb-3" role="note" style="border-left:3px solid var(--primary)">
          <b>The filters of this scan are not shown.</b>
          <div class="muted mt-1">{{ protectedNote() || 'They belong to the platform. You can run it and see every result, but not read what it asks.' }}</div>
        </div>
      }

      <!-- d) Action row -->
          <div class="bar mt-3">
            <button type="button" class="ib primary hidden md:inline-block" (click)="run()" [disabled]="busy() || !meta()">{{ busy() ? 'Scanning…' : '▶ Run Scan' }}</button>
            <button type="button" class="ib" (click)="undo()" [disabled]="!past.length" title="Undo (Ctrl+Z)" aria-label="Undo">↶ Undo</button>
            <button type="button" class="ib" (click)="redo()" [disabled]="!future.length" title="Redo (Ctrl+Y)" aria-label="Redo">↷ Redo</button>
            <button type="button" class="ib" (click)="showPlain.set(!showPlain())" [attr.aria-expanded]="showPlain()">{{ showPlain() ? 'Hide' : 'Show' }} plain English</button>
            <button type="button" class="ib" (click)="panel.set(panel() === 'backtest' ? null : 'backtest')" [attr.aria-expanded]="panel() === 'backtest'">📅 Backtest Results</button>
            <button type="button" class="ib" (click)="openAlert()" [attr.aria-expanded]="panel() === 'alert'">🔔 Create Alert</button>
            <!-- The screener is now what Strategy Builder opens on, so the module's other
                 screens - saved strategies, backtests, runs, compare, optimise - need a way in
                 from here. Nothing was taken away; only the landing screen changed. -->
            <a class="ib" routerLink="/strategy-builder/strategies" title="Saved strategies, backtests and runs">📈 Strategies &amp; backtests</a>
            @if (meta()?.can_save) { <button type="button" class="ib" (click)="openSave()" [attr.aria-expanded]="panel() === 'save'">Save scan</button> }
            <span class="more">
              <button type="button" class="ib" (click)="moreOpen.set(!moreOpen())" aria-haspopup="menu" [attr.aria-expanded]="moreOpen()">More ▾</button>
              @if (moreOpen()) {
                <div class="menu" role="menu" (click)="moreOpen.set(false)">
                  <button type="button" role="menuitem" (click)="copyText(scanText())">⧉ Copy scan (as text)</button>
                  <button type="button" role="menuitem" (click)="openPaste()">⎘ Paste scan text</button>
                  <button type="button" role="menuitem" (click)="duplicate()" [disabled]="!meta()?.can_save">⊕ Duplicate</button>
                  <button type="button" role="menuitem" (click)="openShare()" [disabled]="!mineId() || !saved()?.can_share">⇪ Share</button>
                  <button type="button" role="menuitem" (click)="exportScan()">⭳ Export</button>
                  <button type="button" role="menuitem" (click)="remove()" [disabled]="!mineId()">✕ Delete</button>
                </div>
              }
            </span>
          </div>
          @if (showPlain()) { <div class="plain mt-2" aria-live="polite">{{ plainText() || 'Add a filter to see the scan in plain English.' }}</div> }
          @for (p of ruleProblems(); track p) { <div class="text-sm err mt-1">⚠ {{ p }}</div> }
          @if (msg()) { <div class="text-sm mt-2" [class.err]="msg()!.startsWith('⚠')" [class.ok]="msg()!.startsWith('✓')" role="status">{{ msg() }}</div> }

          @if (panel() === 'save') {
            <div class="panel mt-2" role="region" aria-label="Save scan">
              <div class="grid2">
                <div><label class="lbl" for="sv-name">Name</label><input id="sv-name" class="input" style="width:100%" [(ngModel)]="name" maxlength="60"></div>
                @if (saved()?.can_share) {
                  <div><label class="lbl" for="sv-share">Who can see it</label>
                    <select id="sv-share" class="input" style="width:100%" [(ngModel)]="shareChoice">
                      <option value="none">Only me (private)</option>
                      @if (isFacilitator()) { <option value="students">My students (read-only)</option> }
                      <option value="institute">My institute (read-only)</option>
                    </select></div>
                }
              </div>
              <label class="lbl mt-2" for="sv-desc">Description (optional)</label>
              <textarea id="sv-desc" class="input" rows="2" style="width:100%" [(ngModel)]="description" maxlength="300" placeholder="What this scan looks for, in your own words"></textarea>
              <div class="bar mt-2"><button type="button" class="ib primary" (click)="save()">{{ mineId() ? 'Save changes' : 'Save as new scan' }}</button><button type="button" class="ib" (click)="panel.set(null)">Close</button>
                <span class="muted">A saved scan also works as Chart condition markers and in alerts.</span></div>
            </div>
          }
          @if (panel() === 'share') {
            <div class="panel mt-2" role="region" aria-label="Share scan">
              <label class="lbl" for="sh-share">Share "{{ name }}" with</label>
              <select id="sh-share" class="input" style="width:auto" [(ngModel)]="shareChoice">
                <option value="none">Nobody (private)</option>
                @if (isFacilitator()) { <option value="students">My students</option> }
                <option value="institute">My institute</option>
              </select>
              <div class="muted mt-1">People you share with can open, run and clone it, but not change it. They can give it a heart.</div>
              <div class="bar mt-2"><button type="button" class="ib primary" (click)="share()">Save sharing</button><button type="button" class="ib" (click)="panel.set(null)">Close</button></div>
            </div>
          }
          @if (panel() === 'alert') {
            <div class="panel mt-2" role="region" aria-label="Create alert">
              <b class="text-sm">🔔 Alert for "{{ alertInfo()?.strategy_name || name }}"</b>
              @if (!alertId()) {
                <div class="text-sm mt-2">ⓘ Save the scan first. An alert runs a saved scan, so it keeps running when you change this screen.</div>
              } @else { @if (alertInfo(); as ai) {
                @if (!ai.can_alert) { <div class="text-sm mt-2">ⓘ Your role cannot create alerts. Ask your administrator.</div> }
                @else {
                  <div class="grid2 mt-2">
                    <div><label class="lbl" for="al-uni">Stocks</label>
                      <select id="al-uni" class="input" style="width:100%" [(ngModel)]="alert.universe">
                        <option value="NIFTY50">Nifty 50</option><option value="NIFTY100">Nifty 100</option><option value="NIFTY200">Nifty 200</option>
                        <option value="NIFTY500">Nifty 500</option><option value="FNO">F&amp;O stocks</option><option value="WATCHLIST">My chart watchlist</option>
                        <option value="SINGLE">Stocks I type</option>
                      </select>
                      @if (alert.universe === 'SINGLE') { <input class="input mt-1" style="width:100%" [(ngModel)]="alert.symbolsText" maxlength="400" placeholder="TCS, INFY" aria-label="Alert stocks, separated by commas"> }
                    </div>
                    <div><label class="lbl" for="al-when">When it runs</label>
                      <select id="al-when" class="input" style="width:100%" [(ngModel)]="alert.schedule">
                        <option value="CANDLE">After each candle closes</option><option value="DAILY">Once a day at a time</option>
                      </select>
                      @if (alert.schedule === 'DAILY') { <input type="time" class="input mt-1" [(ngModel)]="alert.run_at" aria-label="Time of day, IST"> }
                      @else { <label class="lbl mt-1">Delay after the close (seconds) <input type="number" class="input" style="width:90px" min="0" max="600" [(ngModel)]="alert.delay_seconds"></label> }
                    </div>
                    <div><span class="lbl">Where</span>
                      <label class="text-sm" style="display:block"><input type="checkbox" [(ngModel)]="alert.notify"> 🔔 Bell <span class="muted">(email and SMS follow your notification settings)</span></label>
                      <label class="text-sm" style="display:block"><input type="checkbox" [(ngModel)]="alert.telegram" [disabled]="!ai.telegram_access?.allowed"> ✈ Telegram <span class="muted">· {{ ai.channel }}{{ ai.demo ? ' · demo: goes to the Outbox' : '' }}</span></label>
                      @if (ai.telegram_access?.expires_label) { <div class="muted">Telegram alerts until {{ ai.telegram_access.expires_label }}</div> }
                      @if (!ai.telegram_access?.allowed) { <div class="muted">{{ ai.telegram_access?.message }}</div> }
                    </div>
                    <div><span class="lbl">Status</span>
                      <label class="text-sm"><input type="checkbox" [(ngModel)]="alert.active"> {{ alert.active ? 'On' : 'Off' }}</label>
                      <div class="muted">{{ ai.active_now }} of {{ ai.max_active }} active alerts used</div>
                    </div>
                  </div>
                  <div class="muted mt-2">A stock is reported once, when it newly meets the scan on a closed candle. Each message starts with: "This is not a buy or sell call. It is only for education purpose."</div>
                  <div class="bar mt-2">
                    <button type="button" class="ib primary" (click)="saveAlert()" [disabled]="alertBusy()">{{ ai.alert ? 'Save alert' : 'Create alert' }}</button>
                    @if (ai.alert) {
                      <button type="button" class="ib" (click)="checkAlert()" [disabled]="alertBusy()">Check now</button>
                      <button type="button" class="ib" (click)="deleteAlert()" [disabled]="alertBusy()">Delete alert</button>
                    }
                    <button type="button" class="ib" (click)="panel.set(null)">Close</button>
                  </div>
                  @if (ai.alert; as a) {
                    <div class="text-sm mt-2">{{ a.active ? '✓ On' : '○ Off' }} · {{ a.when }} · {{ a.timeframe_label }} candles</div>
                    @if (a.last_run_at) { <div class="muted">Last run {{ a.last_run_at }} IST: {{ a.last_status }}</div> }
                    <div class="text-sm mt-2"><b>Trigger history</b></div>
                    @if (!alertHistory().length) { <div class="muted">Nothing reported yet.</div> }
                    @else {
                      <div class="wrap mt-1" style="max-height:260px"><table class="tbl">
                        <thead><tr><th>Symbol</th><th>Candle</th><th>Sent (IST)</th><th>Where</th></tr></thead>
                        <tbody>@for (h of alertHistory(); track h.symbol + h.candle) { <tr><td>{{ h.symbol }}</td><td>{{ dayOnly(h.candle) }}</td><td>{{ h.sent }}</td><td>{{ h.status || '–' }}</td></tr> }</tbody>
                      </table></div>
                    }
                  }
                }
              } @else { <div class="muted mt-2">Loading…</div> } }
              @if (alertMsg()) { <div class="text-sm mt-2" [class.err]="alertMsg()!.startsWith('⚠')" [class.ok]="alertMsg()!.startsWith('✓')" role="status">{{ alertMsg() }}</div> }
            </div>
          }
          @if (panel() === 'backtest') {
            <div class="panel mt-2" role="region" aria-label="Backtest results">
              <b class="text-sm">📅 Backtest by date</b>
              <div class="muted">Which stocks met these filters on each past closed candle. Nothing about prices afterwards: no profit, loss or win rate.</div>
              <div class="bar mt-2">
                <label class="muted">From <input type="date" class="input" [(ngModel)]="btFrom" [max]="btMax"></label>
                <label class="muted">To <input type="date" class="input" [(ngModel)]="btTo" [max]="btMax"></label>
                <button type="button" class="ib primary" (click)="backtest()" [disabled]="btBusy()">{{ btBusy() ? 'Checking each candle…' : 'Run backtest' }}</button>
              </div>
              <div class="muted mt-1">Up to 60 days on intraday candles, three years on daily ones. Uses the stocks chosen above.</div>
            </div>
          }
          @if (pasteOpen()) {
            <div class="panel mt-2" role="region" aria-label="Paste scan text">
              <label class="muted" for="paste-box">Paste the text of a scan, as Copy as text writes it. It replaces the filters above (Undo brings them back).</label>
              <textarea id="paste-box" class="input mt-1" rows="4" style="width:100%;font-family:ui-monospace,monospace;font-size:12.5px" [(ngModel)]="pasteText" maxlength="20000"
                placeholder="When Close [1D] > EMA(20) AND at least 2 of (RSI(14) [1D] > 50; Volume [1D] > Avg Volume(20))"></textarea>
              @if (pasteError()) { <div class="text-sm err mt-1" role="alert">⚠ {{ pasteError() }}</div> }
              <div class="bar mt-2"><button type="button" class="ib primary" (click)="readPaste()">Read text</button><button type="button" class="ib" (click)="pasteOpen.set(false)">Close</button></div>
            </div>
          }
          @if (dbg(); as d) {
            <div class="panel mt-2" role="region" aria-label="Debug">
              <div class="bar" style="justify-content:space-between"><b class="text-sm">🐞 Debug: {{ d.text }}</b><button type="button" class="ib" (click)="dbg.set(null)" aria-label="Close debug">✕</button></div>
              <div class="bar mt-2">
                <label class="muted">Stock <input class="input" style="width:140px" [(ngModel)]="dbgSymbol" maxlength="30" aria-label="Stock to debug on"></label>
                <button type="button" class="ib primary" (click)="runDebug()" [disabled]="dbgBusy()">{{ dbgBusy() ? 'Judging…' : 'Try on this stock' }}</button>
              </div>
              @if (d.error) { <div class="text-sm err mt-2" role="alert">⚠ {{ d.error }}</div> }
              @if (d.row; as r) {
                <div class="text-sm mt-2"><span [class.met]="r.met" [class.notmet]="!r.met">{{ r.problem ? '⚠ Not judged: ' + r.problem : r.met ? '✓ Condition met' : '✗ Condition not met' }}</span>
                  <span class="muted"> · candle {{ fmtCandle(r.candle) }} · close {{ r.close ?? '–' }}</span></div>
                @for (c of r.clauses; track c.id) {
                  <div class="text-sm"><span [class.met]="c.met" [class.notmet]="!c.met">{{ c.met ? '✓' : '✗' }}</span> {{ c.text }}<span class="muted">{{ vals(c.values) }}</span></div>
                }
              }
              <div class="muted mt-1">Judged by the server on stored candles, latest closed candle only. Prices read: {{ d.read || '–' }}.</div>
            </div>
          }

          <!-- e) Note bar -->
          <div class="note mt-3">
            <span>Prices: <span class="tag">{{ res()?.source || meta()?.source || 'Stored candles' }}</span></span>
            <span>Data as of: <b>{{ asOf() }}</b></span>
            @if (lag()?.lag_days > 0) { <span>⏱ Delayed {{ lag().lag_days }} days: nothing after {{ lag().cut_off }} is used</span> }
            @else { <span>✓ No delay applied to this login</span> }
          </div>
        </div>

        <!-- f) Results -->
        <div class="right mt-3" style="min-width:0" aria-live="polite">
          @if (btErr()) { <div class="panel mb-3 text-sm err" role="alert">⚠ {{ btErr() }}</div> }
          @if (bt(); as b) {
            <div class="panel mb-3" role="region" aria-label="Backtest results list">
              <div class="bar" style="justify-content:space-between">
                <h2 class="text-base font-bold" style="margin:0">Backtest results</h2>
                <div class="bar"><button type="button" class="ib" (click)="btCsv()" [disabled]="!b.dates?.length">CSV</button><button type="button" class="ib" (click)="bt.set(null)" aria-label="Close backtest results">✕</button></div>
              </div>
              @if (b.status === 'NO_DATA') { <div class="mt-2 text-sm">ⓘ {{ b.message }}</div> }
              @else {
                <div class="muted mt-1">{{ b.matches }} times across {{ b.matched_stocks }} of {{ b.checked }} stocks, {{ b.from }} to {{ b.clipped_to || b.to }} · {{ tfName(b.read_timeframe) }} candles
                  @if (b.clipped_to) { · prices for this login end on {{ b.clipped_to }} }
                  @if (b.candles_listed_per_stock_capped) { · some stocks met it on more candles than listed (400 each at most) }</div>
                <div class="muted">{{ b.note }}</div>
                <div class="bar mt-2" role="tablist">
                  <button type="button" class="ib" [class.primary]="btView === 'dates'" (click)="btView = 'dates'" role="tab" [attr.aria-selected]="btView === 'dates'">By date</button>
                  <button type="button" class="ib" [class.primary]="btView === 'stocks'" (click)="btView = 'stocks'" role="tab" [attr.aria-selected]="btView === 'stocks'">By stock</button>
                </div>
                @if (btView === 'dates') {
                  @if (!b.dates.length) { <div class="mt-2 text-sm">No stock met the filters on any candle in this range.</div> }
                  @else {
                    <div class="wrap mt-2" style="max-height:420px"><table class="tbl">
                      <thead><tr><th class="s1" style="min-width:120px">Candle</th><th class="n">Stocks</th><th>Condition met on</th></tr></thead>
                      <tbody>@for (d of b.dates; track d.when) {
                        <tr><td class="s1" style="min-width:120px">{{ d.when }}</td><td class="n">{{ d.count }}</td>
                          <td style="white-space:normal;min-width:260px">@for (x of d.stocks; track x.symbol) { <span class="chipx">✓ {{ x.symbol }}</span> }</td></tr>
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
            </div>
          }
          <div class="panel">
            <div class="bar" style="justify-content:space-between">
              <h2 class="text-base font-bold" style="margin:0">Stocks</h2>
              <div class="bar">
                <button type="button" class="ib" (click)="colsOpen.set(!colsOpen())" [attr.aria-expanded]="colsOpen()">Customize columns</button>
                <button type="button" class="ib" (click)="copyTable()" [disabled]="!view().length">Copy</button>
                <button type="button" class="ib" (click)="csv()" [disabled]="!view().length">CSV</button>
                <button type="button" class="ib" (click)="excel()" [disabled]="!view().length || xlBusy()">{{ xlBusy() ? 'Excel…' : 'Excel' }}</button>
                <input class="input" style="width:150px" [(ngModel)]="search" (ngModelChange)="page.set(1)" placeholder="Search stocks" aria-label="Search stocks">
                <select class="input" style="width:auto" [ngModel]="perPage()" (ngModelChange)="perPage.set(+$event); page.set(1)" aria-label="Stocks per page">
                  <option [value]="10">10 per page</option><option [value]="20">20 per page</option><option [value]="50">50 per page</option>
                </select>
                <label class="muted"><input type="checkbox" [(ngModel)]="showAll" (ngModelChange)="page.set(1)"> Show stocks not met too</label>
              </div>
            </div>

            @if (colsOpen()) {
              <div class="editor mt-2" role="region" aria-label="Customize columns">
                <div class="muted text-sm">Sr. and Symbol always show and stay on the left while the table scrolls.</div>
                @for (k of cols(); track k; let i = $index) {
                  <div class="bar mt-1">
                    <label class="muted" style="min-width:150px">
                      <input type="checkbox" [checked]="true" [disabled]="!canHide(k)" (change)="toggleCol(k)"
                             [attr.aria-label]="'Hide the ' + colLabel(k) + ' column'"> {{ colLabel(k) }}
                    </label>
                    <button type="button" class="ic" title="Move left" [attr.aria-label]="'Move ' + colLabel(k) + ' left'" (click)="moveCol(k, -1)" [disabled]="i === 0">↑</button>
                    <button type="button" class="ic" title="Move right" [attr.aria-label]="'Move ' + colLabel(k) + ' right'" (click)="moveCol(k, 1)" [disabled]="i === cols().length - 1">↓</button>
                  </div>
                }
                @for (c of optCols; track c.key) {
                  @if (!colShown(c.key)) {
                    <div class="bar mt-1">
                      <label class="muted" style="min-width:150px">
                        <input type="checkbox" [checked]="false" (change)="toggleCol(c.key)"
                               [attr.aria-label]="'Show the ' + c.label + ' column'"> {{ c.label }}
                      </label>
                      <span class="muted text-sm">hidden</span>
                    </div>
                  }
                }
                <div class="add"><button type="button" (click)="resetCols()">Show all again</button><button type="button" (click)="colsOpen.set(false)">Done</button></div>
              </div>
            }

            @if (busy()) {
              <div class="wrap mt-2"><table class="tbl"><tbody>
                @for (k of [1,2,3,4,5,6]; track k) { <tr>@for (c of [1,2,3,4,5,6]; track c) { <td><div class="skel" style="width:70px"></div></td> }</tr> }
              </tbody></table></div>
              <div class="muted mt-1">Judging the latest closed candle of each stock…</div>
            } @else if (res()?.status === 'NO_DATA') {
              <div class="mt-3 text-sm" role="status">ⓘ {{ res().message }}</div>
            } @else if (error()) {
              <div class="mt-3 text-sm err" role="alert">⚠ {{ error() }}</div>
            } @else if (!res()) {
              <div class="mt-3 muted">Build your scan, then press Run Scan. The stocks that meet it on their latest closed candle are listed here.</div>
            } @else {
              <div class="muted mt-2">{{ res().met }} of {{ res().checked }} stocks meet the scan
                @if (res().not_enough_data) { · {{ res().not_enough_data }} had too few candles to judge every filter }
                @if (res().cut_to) { · only the first {{ res().cut_to }} stocks of the list were scanned (the most for your role) }</div>
              <div class="wrap mt-2" #wrap>
                <table class="tbl">
                  <thead><tr>
                    <th class="s1"><button type="button" (click)="sortBy('sr')" [attr.aria-sort]="ariaSort('sr')">Sr.{{ arrow('sr') }}</button></th>
                    <th class="s2"><button type="button" (click)="sortBy('symbol')" [attr.aria-sort]="ariaSort('symbol')">Symbol{{ arrow('symbol') }}</button></th>
                    @for (k of cols(); track k) {
                      <th [class.n]="k !== 'name'"><button type="button" (click)="sortBy(k)" [attr.aria-sort]="ariaSort(k)">{{ colLabel(k) }}{{ arrow(k) }}</button></th>
                    }
                    @if (showAll) { <th>Result</th> }
                    <th>Why</th>
                  </tr></thead>
                  <tbody>
                    @for (row of pageRows(); track row.symbol) {
                      <tr>
                        <td class="s1 n">{{ row.sr }}</td>
                        <td class="s2"><a class="sym" [routerLink]="['/chart']" [queryParams]="{ symbol: row.symbol, tf: chartTf(), scan: 1 }" (click)="toChart()" [attr.aria-label]="'Open the chart of ' + row.symbol + ' with this scan marked'">{{ row.symbol }}</a></td>
                        @for (k of cols(); track k) {
                          @switch (k) {
                            @case ('name') { <td>{{ row.name }}</td> }
                            @case ('close') { <td class="n">{{ row.close == null ? '–' : (row.close | number: '1.2-2') }}</td> }
                            @case ('change_pct') { <td class="n" [class.up]="row.change_pct > 0" [class.down]="row.change_pct < 0">{{ fmtChange(row.change_pct) }}</td> }
                            @case ('volume') { <td class="n">{{ row.volume == null ? '–' : (row.volume | number) }}</td> }
                          }
                        }
                        @if (showAll) { <td [class.met]="row.met" [class.notmet]="!row.met">{{ row.problem ? '⚠ Not judged' : row.met ? '✓ Condition met' : '○ Condition not met' }}</td> }
                        <td><button type="button" class="ib" style="min-height:30px;padding:2px 8px" (click)="toggleWhy(row.symbol)" [attr.aria-expanded]="open.has(row.symbol)">{{ open.has(row.symbol) ? '▾' : '▸' }} {{ row.met ? 'Why it matched' : 'Details' }}</button></td>
                      </tr>
                      @if (open.has(row.symbol)) {
                        <tr class="why"><td [attr.colspan]="span()"><div class="whybox" [style.width.px]="whyW">
                          <div class="muted">Candle: {{ fmtCandle(row.candle) }}@if (row.problem) { · ⚠ {{ row.problem }} }</div>
                          @for (c of row.clauses; track c.id) {
                            <div class="text-sm"><span [class.met]="c.met" [class.notmet]="!c.met">{{ c.met ? '✓ Condition met' : '✗ Condition not met' }}</span> — {{ c.text }}<span class="muted">{{ vals(c.values) }}</span></div>
                          }
                        </div></td></tr>
                      }
                    } @empty {
                      <tr><td [attr.colspan]="span()" class="muted" style="white-space:normal">{{ res().rows?.length ? (search ? 'No stock matches the search.' : 'No stock meets this scan on its latest closed candle.') : 'No stock could be judged.' }}</td></tr>
                    }
                  </tbody>
                </table>
              </div>
              <div class="pager">
                <span class="muted">{{ view().length }} stocks</span>
                <span class="bar">
                  <label class="muted">Page # <input class="input" type="number" min="1" [max]="pages()" style="width:64px" [ngModel]="page()" (ngModelChange)="goPage(+$event)"></label>
                  <button type="button" class="pg" (click)="goPage(page() - 1)" [disabled]="page() <= 1" aria-label="Previous page">‹</button>
                  @for (p of pageNumbers(); track p) { <button type="button" class="pg" [class.on]="p === page()" (click)="goPage(p)" [attr.aria-current]="p === page() ? 'page' : null">{{ p }}</button> }
                  <button type="button" class="pg" (click)="goPage(page() + 1)" [disabled]="page() >= pages()" aria-label="Next page">›</button>
                </span>
              </div>
              @if (res().missing?.length) { <div class="muted mt-1">No stored prices for {{ res().missing.length }} stock{{ res().missing.length === 1 ? '' : 's' }}.</div> }
            }
          </div>
        </div>
      </div>

      <div class="muted mt-3">For education only. Not a buy or sell call. A scan lists where your own filters are met; it does not recommend anything.</div>

      <!-- Phone: Run Scan always at hand -->
      <div class="runbar"><button type="button" class="ib primary" style="width:100%;min-height:46px;font-size:15px" (click)="run()" [disabled]="busy() || !meta()">{{ busy() ? 'Scanning…' : '▶ Run Scan' }}</button></div>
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
  showHelp = signal(false);
  showPlain = signal(true);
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
  panel = signal<'save' | 'share' | 'alert' | 'backtest' | null>(null);
  moreOpen = signal(false);
  description = '';
  shareChoice = 'none';
  alertInfo = signal<any>(null);
  alertHistory = signal<any[]>([]);
  alertMsg = signal<string | null>(null);
  alertBusy = signal(false);
  alert: any = { universe: 'NIFTY50', symbolsText: '', schedule: 'CANDLE', run_at: '16:00', delay_seconds: 20, notify: true, telegram: false, active: true };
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
  showAll = false;
  sortKey: SortKey = 'sr';
  sortDir: 1 | -1 = 1;
  open = new Set<string>();
  past: string[] = [];
  future: string[] = [];
  private savedId: number | null = null;
  private lastSnap = '';
  private moduleReady = false;

  @HostListener('document:keydown.escape')
  escMenu(): void { this.moreOpen.set(false); }

  @HostListener('document:click', ['$event'])
  closeMenu(e: MouseEvent): void {
    if (this.moreOpen() && !(e.target as HTMLElement)?.closest?.('.more')) this.moreOpen.set(false);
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
    if (go && !r.problems.length) this.run();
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
    if (this.panel() === 'save' || this.panel() === 'share') this.panel.set(null);
    if (this.panel() === 'alert') this.loadAlert();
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
  }

  openExamples(): void {
    this.msg.set('Pick a ready-made scan from the list under "Open a scan".');
    document.getElementById('scan-pick')?.focus();
  }

  checkName(): boolean {
    if (FORBIDDEN.test(this.name)) { this.msg.set('⚠ ' + WORD_MESSAGE); return false; }
    return true;
  }

  save(): void {
    const name = this.name.trim();
    if (!name || name === 'Untitled scan') { this.msg.set('⚠ Give the scan a name first.'); return; }
    if (!this.checkName()) return;
    this.recheck();
    const def = { ...this.rule, universe: this.universe === 'SINGLE' ? 'SINGLE' : this.universe };
    const description = this.description.trim();
    if (FORBIDDEN.test(description)) { this.msg.set('⚠ ' + WORD_MESSAGE); return; }
    const req = this.savedId ? this.api.put<any>(`/rules/strategies/${this.savedId}`, { name, description, definition: def })
      : this.api.post<any>('/rules/strategies', { name, description, definition: def });
    req.subscribe({
      next: r => {
        this.saved.set(r.data.list);
        const mine = (r.data.list?.mine || []).find((s: any) => s.id === r.data.id) || (r.data.list?.mine || []).find((s: any) => s.name === name);
        if (mine) { this.savedId = mine.id; this.pick.set('s:' + mine.id); }
        this.panel.set(null);
        this.msg.set(`✓ Saved "${name}". It works on the Chart and for alerts too.`);
        if (mine && this.saved()?.can_share && this.shareChoice !== (mine.shared || 'none')) this.share(true);
      },
      error: e => this.msg.set('⚠ ' + (e?.error?.message || 'The scan could not be saved.')),
    });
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

  openSave(): void {
    if (this.panel() === 'save') { this.panel.set(null); return; }
    if (!this.checkName()) return;
    this.panel.set('save');
  }

  openShare(): void {
    if (!this.savedId) { this.msg.set('⚠ Save the scan first, then share it.'); return; }
    this.shareChoice = this.current()?.shared || 'none';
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

  openAlert(): void {
    if (this.panel() === 'alert') { this.panel.set(null); return; }
    this.panel.set('alert');
    this.loadAlert();
  }

  loadAlert(): void {
    this.alertMsg.set(null);
    const id = this.alertId();
    if (!id) { this.alertInfo.set(null); return; }
    this.api.get<any>(`/rules/strategies/${id}/alert`).subscribe({
      next: r => {
        const d = r.data;
        this.alertInfo.set(d);
        const a = d.alert;
        this.alert = a ? { universe: a.universe, symbolsText: (a.symbols || []).join(', '), schedule: a.schedule, run_at: a.run_at || '16:00', delay_seconds: a.delay_seconds, notify: a.notify, telegram: a.telegram, active: a.active }
          : { universe: this.universe, symbolsText: this.symbolsText, schedule: 'CANDLE', run_at: '16:00', delay_seconds: 20, notify: true, telegram: false, active: true };
        if (a) this.loadHistory(id); else this.alertHistory.set([]);
      },
      error: e => this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alert could not be opened.')),
    });
  }

  private loadHistory(id: number): void {
    this.api.get<any>(`/rules/strategies/${id}/alert/history`).subscribe({ next: r => this.alertHistory.set(r.data.rows || []), error: () => this.alertHistory.set([]) });
  }

  saveAlert(): void {
    const id = this.alertId();
    if (!id) return;
    const body: any = { universe: this.alert.universe, schedule: this.alert.schedule, run_at: this.alert.run_at, delay_seconds: this.alert.delay_seconds,
      notify: this.alert.notify, telegram: this.alert.telegram, active: this.alert.active };
    if (this.alert.universe === 'SINGLE') body.symbols = String(this.alert.symbolsText || '').split(/[\s,]+/).map((x: string) => x.trim().toUpperCase()).filter(Boolean).slice(0, 100);
    this.alertBusy.set(true);
    this.api.put<any>(`/rules/strategies/${id}/alert`, body).subscribe({
      next: r => { this.alertBusy.set(false); this.alertInfo.set(r.data); this.alertMsg.set('✓ Alert saved. ' + (r.data.alert?.when || '')); this.loadHistory(id); },
      error: e => { this.alertBusy.set(false); this.alertMsg.set('⚠ ' + (e?.error?.message || 'The alert could not be saved.')); },
    });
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

  moveCol(k: OptCol, by: number): void {
    const next = [...this.cols()];
    const i = next.indexOf(k), j = i + by;
    if (i < 0 || j < 0 || j >= next.length) return;
    [next[i], next[j]] = [next[j], next[i]];
    this.saveCols(next);
  }

  resetCols(): void { this.saveCols(OPT_COLS.map(c => c.key)); }

  colLabel(k: OptCol): string { return OPT_COLS.find(c => c.key === k)?.label ?? k; }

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

  /** Sr. + Symbol + the chosen columns + Result (when shown) + Why: what a full-width row spans. */
  span(): number { return 2 + this.cols().length + (this.showAll ? 1 : 0) + 1; }
  private favKey(): string { return this.pick() || 'new'; }
  isFav(): boolean { return this.favs().includes(this.favKey()); }
  toggleFav(): void {
    const k = this.favKey();
    const next = this.isFav() ? this.favs().filter(x => x !== k) : [...this.favs(), k];
    this.favs.set(next);
    try { localStorage.setItem(FAV_KEY, JSON.stringify(next)); } catch { /* private mode */ }
  }

  // ------------------------------------------------------------------ run

  run(): void {
    this.recheck();
    const blocking = this.ruleProblems().length || [...this.ctx.problems.values()].some(p => p.length);
    const guarded = this.protectedId();
    if (!guarded && !this.rule.condition.items.length) { this.msg.set('⚠ Add at least one filter.'); return; }
    if (!guarded && blocking && this.ruleProblems().length) { this.msg.set('⚠ ' + this.ruleProblems()[0]); return; }
    // A protected scan is run by id: the server reads its filters and the browser never has them.
    const body: any = guarded ? { strategy_id: guarded, universe: this.universe }
                              : { definition: this.rule, universe: this.universe };
    if (this.universe === 'SINGLE') body.symbols = this.symbolsText.split(/[\s,]+/).map(s => s.trim().toUpperCase()).filter(Boolean).slice(0, 100);
    this.busy.set(true); this.msg.set(null); this.error.set(null); this.open.clear(); this.page.set(1);
    this.api.post<any>('/rules/scan', body).subscribe({
      next: r => { this.res.set(r.data); this.busy.set(false); },
      error: e => { this.busy.set(false); this.res.set(null); this.error.set(e?.error?.message || 'The scan could not be run. Try again in a moment.'); },
    });
  }

  // ------------------------------------------------------------------ results

  lag(): any { return this.res()?.data_lag ?? this.meta()?.data_lag; }
  asOf(): string { const d = this.res()?.data_as_of; return d ? this.fmtCandle(d) : (this.lag()?.cut_off ? 'up to ' + this.lag().cut_off : 'latest stored candle'); }

  /** Rows after the met-only choice, the search and the sort, numbered in scan order. */
  view(): any[] {
    const r = this.res();
    if (!r?.rows) return [];
    let rows = r.rows.filter((x: any) => this.showAll || x.met).map((x: any, i: number) => ({ ...x, sr: i + 1 }));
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

  sortBy(k: SortKey): void { if (this.sortKey === k) this.sortDir = this.sortDir === 1 ? -1 : 1; else { this.sortKey = k; this.sortDir = k === 'change_pct' || k === 'volume' ? -1 : 1; } }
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
    const cell = (r: any, k: OptCol): string => {
      const v = k === 'name' ? (r.name ?? '') : r[k];
      return v == null ? '' : String(v);
    };
    const keys = this.cols();
    return [['Sr.', 'Symbol', ...keys.map(k => this.colLabel(k)), 'Result'],
      ...this.view().map(r => [String(r.sr), r.symbol, ...keys.map(k => cell(r, k)),
        r.problem ? 'Not judged' : r.met ? 'Condition met' : 'Condition not met'])];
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
