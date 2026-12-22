import { ChangeDetectorRef, Component, ElementRef, NgZone, OnDestroy, OnInit, ViewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

const STORE_KEY = 'tr_fno_sell_view_v1';
const TF_KEY = 'tr_fno_stoch_tf_v1';

/** Strict-mode filters, in the order they are offered. Keys match FnoSellRules on the server. */
const STRICT_FILTERS: { key: string; label: string }[] = [
  { key: 'BUILDUP_BEARISH', label: 'Short buildup or long unwinding' },
  { key: 'BUILDUP_SHORT', label: 'Short buildup only' },
  { key: 'NO_SHORT_COVERING', label: 'Not short covering' },
  { key: 'VWAP', label: 'Below VWAP' },
  { key: 'BELOW_LOW', label: 'Below prev-day / opening low' },
  { key: 'EMA', label: 'Below 20 EMA' },
  { key: 'INDEX', label: 'NIFTY or sector falling' },
  { key: 'OPTION_OI', label: 'Call OI up, put OI down' },
  { key: 'NEXT_CANDLE', label: 'Held to next candle' },
  { key: 'TIMING', label: 'Not opening/closing window' },
  { key: 'EVENT', label: 'No event today' },
];

/**
 * Future & Option > F&O Volume: one list of F&O stocks that meet all four conditions,
 * volume above the 20-day average and above yesterday, price below yesterday's close, and Stoch RSI
 * (14, 28, 3, 3) %K and %D both above 80 on the latest completed candle.
 *
 * The server checks every minute, decides every row and keeps each trading day; this only shows them.
 * The OI buildup, score, checklist, PE suggestion and win rates describe the signals; only Strict
 * mode (off by default) can hide one.
 */
@Component({
  selector: 'app-fno-volume-sell',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  host: { '(document:keydown.escape)': 'details = false' },
  styles: [`
    :host { display:block; }
    .page { padding:4px 0 24px; }
    .card { background:var(--surface-sunken); border:1px solid var(--border); border-radius:10px; }
    .section-title { font-size:14px; font-weight:800; color:var(--text); }
    .btn-outline { border:1px solid var(--border-strong); background:var(--surface); color:var(--text-2); border-radius:6px; cursor:pointer; font-weight:700; }
    .btn-outline:disabled { opacity:.55; cursor:default; }
    .fno-tab { font-size:10px; padding:3px 10px; }
    .fno-tab.on, .fno-select.on { border-color:var(--primary); color:var(--text); background:var(--primary-soft); }
    .fno-select { font-size:10px; padding:3px 8px; border:1px solid var(--border); border-radius:6px; background:var(--surface); color:var(--text-muted); }
    .fno-asof { font-size:10.5px; color:var(--text-muted); margin-bottom:4px; }
    .fno-asof strong { color:var(--text); }
    .fno-badge { display:inline-block; font-size:8.5px; font-weight:800; letter-spacing:.5px; padding:1px 6px; border-radius:4px; margin-right:6px; background:var(--surface); color:var(--text-2); }
    .fno-badge.live { background:rgb(250 204 21 / .15); color:var(--tx-facc15, #facc15); }
    .note { border-radius:7px; padding:8px 10px; background:var(--surface); }
    .note-warn { color:var(--tx-fbbf24, #fbbf24); background:rgb(251 191 36 / .08); }
    .tbl-hdr { font-size:9.5px; font-weight:800; text-transform:uppercase; letter-spacing:.4px; color:var(--text-muted); padding:7px 8px; border-bottom:1px solid var(--border); white-space:nowrap; }
    .tbl-cell { font-size:11.5px; padding:7px 8px; border-bottom:1px solid var(--border); white-space:nowrap; font-variant-numeric:tabular-nums; }
    .sortable { cursor:pointer; user-select:none; }
    .rwd-scroll { overflow-x:auto; }
    .chips { display:flex; flex-wrap:wrap; gap:5px; align-items:center; }
    .chip { border:1px solid var(--border-strong); background:var(--surface); color:var(--text-2); border-radius:999px; padding:3px 9px; font-size:10.5px; font-weight:700; cursor:pointer; white-space:nowrap; }
    .chip.on { background:var(--primary-soft); border-color:var(--primary-soft-border); color:var(--primary-text); }
    .chip:disabled { opacity:.5; cursor:default; }
    .lbl { font-size:9.5px; font-weight:800; text-transform:uppercase; letter-spacing:.5px; color:var(--text-muted); margin-right:3px; }
    .switch { display:inline-flex; align-items:center; gap:7px; cursor:pointer; font-size:11.5px; font-weight:800; color:var(--text); }
    .switch input { width:15px; height:15px; }
    .tag { display:inline-flex; align-items:center; gap:4px; border-radius:5px; padding:2px 7px; font-size:10px; font-weight:800; white-space:nowrap; }
    .tag.SHORT_BUILDUP { background:var(--bg-7f1d1d, #7f1d1d); color:#fecaca; }
    .tag.LONG_UNWINDING { background:var(--bg-3b1116, #3b1116); color:var(--tx-fca5a5, #fca5a5); }
    .tag.LONG_BUILDUP { background:var(--bg-064e3b, #064e3b); color:var(--tx-6ee7b7, #6ee7b7); }
    .tag.SHORT_COVERING { background:var(--bg-0b3b37, #0b3b37); color:var(--tx-5ff5cd, #5ff5cd); }
    .tag.NEUTRAL { background:var(--surface); color:var(--text-muted); }
    .tag.UNKNOWN { background:transparent; color:var(--text-faint); border:1px dashed var(--border); }
    .score { display:inline-flex; align-items:center; gap:5px; font-weight:800; }
    .score .b { border-radius:4px; padding:1px 6px; font-size:9.5px; }
    .score .Strong { background:var(--bg-7f1d1d, #7f1d1d); color:#fecaca; }
    .score .Moderate { background:var(--bg-3b1116, #3b1116); color:var(--tx-fca5a5, #fca5a5); }
    .score .Weak { background:var(--surface); color:var(--text-muted); }
    .exp { cursor:pointer; color:var(--text-muted); font-size:11px; width:22px; text-align:center; }
    .detail { background:var(--surface); padding:0; border-bottom:1px solid var(--border); }
    /* Pinned to the visible part of the scrolling table, so the whole panel is readable without scrolling sideways. */
    .detail-pin { position:sticky; left:0; box-sizing:border-box; padding:12px 14px; container-type:inline-size; }
    .dgrid { display:grid; grid-template-columns:minmax(300px,1.1fr) minmax(320px,1.4fr); gap:16px; }
    @container (max-width:760px) { .dgrid { grid-template-columns:1fr; } }
    .ck { display:grid; grid-template-columns:18px 1fr 42px; gap:3px 8px; font-size:11px; align-items:start; }
    .ck .pass { color:var(--tx-22c55e, #22c55e); font-weight:800; } .ck .fail { color:var(--tx-ef4444, #ef4444); font-weight:800; } .ck .na { color:var(--text-faint); }
    .ck .pts { text-align:right; font-variant-numeric:tabular-nums; color:var(--text-2); }
    .ck .det { grid-column:2 / 4; color:var(--text-faint); font-size:10px; margin-bottom:3px; }
    .h { font-size:10px; font-weight:800; text-transform:uppercase; letter-spacing:.5px; color:var(--text-muted); margin-bottom:6px; }
    .mini th { font-size:9px; font-weight:800; color:var(--text-muted); text-align:right; padding:4px 6px; border-bottom:1px solid var(--border); white-space:nowrap; }
    .mini td { font-size:11px; padding:5px 6px; border-bottom:1px solid var(--border); text-align:right; white-space:nowrap; font-variant-numeric:tabular-nums; }
    .mini th:first-child, .mini td:first-child { text-align:left; }
    .disc { font-size:10px; color:var(--text-faint); margin-top:6px; font-style:italic; }
    td.co { max-width:190px; overflow:hidden; text-overflow:ellipsis; }
    .tag.SIG { background:var(--bg-7f1d1d, #7f1d1d); color:#fecaca; }
    .tag.EARLIER { background:var(--surface); color:var(--text-muted); border:1px solid var(--border); }
    .bd { color:var(--text-2); font-size:10.5px; margin-left:6px; }
    .rule { border:1px solid var(--primary-soft-border); border-left:4px solid var(--primary); background:var(--primary-soft); color:var(--text); border-radius:8px; padding:10px 14px; }
    .rule ol { margin:0; padding-left:18px; font-size:12px; line-height:1.9; font-weight:700; }
    .strip { display:flex; flex-wrap:wrap; gap:6px 8px; align-items:center; padding:8px 12px; font-size:11.5px; font-weight:700; }
    .strip i { font-style:normal; font-weight:600; color:var(--text-muted); }
    .modal { position:fixed; inset:0; z-index:60; background:rgb(0 0 0 / .55); display:flex; justify-content:center; align-items:flex-start; padding:30px 16px; overflow:auto; }
    .sheet { width:min(1000px, 100%); background:var(--surface); color:var(--text-2); border:1px solid var(--border-strong); border-radius:12px; padding:22px 24px; font-size:12px; line-height:1.8; }
    .sheet h3 { font-size:15px; font-weight:800; color:var(--text); margin:0; }
    .sheet h4 { font-size:11.5px; font-weight:800; color:var(--text); margin:16px 0 4px; }
    .sheet ul { margin:0; padding-left:18px; }
    .up { color:var(--tx-22c55e, #22c55e); } .down { color:var(--tx-ef4444, #ef4444); }
  `],
  template: `
<div class="page">
  <div class="card" style="padding:14px;">
    <div style="display:flex; align-items:center; justify-content:space-between; gap:12px; flex-wrap:wrap; margin-bottom:8px;">
      <div style="display:flex; align-items:center; gap:12px; flex-wrap:wrap;">
        <span class="section-title">F&amp;O Volume</span>
        <span style="font-size:10.5px; color:var(--text-muted);" title="During the market the latest completed daily candle is the previous session's; today's counts after the close.">Stoch RSI on the Daily candle</span>
        <a routerLink="/futures-options/backtest" class="btn btn-secondary" style="font-size:11px; padding:4px 10px;"
           title="Study how these conditions behaved over stored history.">Backtesting study</a>
      </div>
      <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
        <select class="fno-select" [ngModel]="date" (ngModelChange)="pickDate($event)" aria-label="Trading day"
                title="Trading days only. Weekends and market holidays are not listed.">
          @for (d of dates; track d) { <option [value]="d">{{ d }}{{ d === fno?.today ? ' (today)' : '' }}</option> }
        </select>
        <button class="btn-outline fno-tab on" type="button" (click)="details = true">Strategy Details</button>
        <button class="btn-outline" style="font-size:10px; padding:3px 12px;" (click)="loadFno()" [disabled]="fnoLoading">
          {{ fnoLoading ? 'Loading...' : 'Refresh' }}
        </button>
      </div>
    </div>

    <div class="note" style="font-size:10.5px; margin-bottom:8px;">For education only: the list describes volume, price and momentum. It is not a buy or sell recommendation.</div>
    <div class="rule strip" style="margin-bottom:10px;">
      <span>Volume &gt; 20-day average</span><i>and</i><span>Volume &gt; yesterday</span><i>and</i>
      <span>Price &lt; yesterday's close</span><i>and</i><span>Stoch RSI (14, 28, 3, 3) %K and %D both above 80</span>
    </div>

    <!-- Strict mode and filters -->
    <div style="display:flex; flex-direction:column; gap:8px; margin-bottom:10px; padding:9px 10px; border:1px solid var(--border); border-radius:8px;">
      <div class="chips">
        <label class="switch" title="Off: every signal is shown. On: signals failing the filters you pick are hidden.">
          <input type="checkbox" [ngModel]="strict" (ngModelChange)="setStrict($event)"> Strict mode
        </label>
        <span style="font-size:10.5px; color:var(--text-muted);">
          {{ strict ? 'On - signals failing the selected filters are hidden. A check with no data counts as failed.' : 'Off - every signal is shown.' }}
        </span>
        @if (strict && hiddenByStrict > 0) {
          <span style="font-size:10.5px; color:var(--tx-fbbf24, #fbbf24); font-weight:700;">{{ hiddenByStrict }} hidden by Strict mode</span>
        }
      </div>
      @if (strict) {
        <div class="chips">
          <span class="lbl">Require</span>
          @for (f of strictFilters; track f.key) {
            <button type="button" class="chip" [class.on]="strictOn.has(f.key)" (click)="toggleStrict(f.key)">{{ f.label }}</button>
          }
          <span class="lbl" style="margin-left:8px;">Min score</span>
          <select class="fno-select" [ngModel]="minScore" (ngModelChange)="setMinScore($event)">
            <option [ngValue]="null">Any</option>
            <option [ngValue]="60">60 (Moderate)</option>
            <option [ngValue]="75">75 (Strong)</option>
          </select>
        </div>
      }
    </div>

    @if (fnoError) {
      <div class="note note-warn" style="font-size:11px;">{{ fnoError }}</div>
    }
    @if (fno?.contract_list?.stale) {
      <div class="note note-warn" style="font-size:10.5px; margin-bottom:8px;">{{ fno.contract_list.message }}</div>
    }
    @if (fno?.behind) {
      <div class="note note-warn" style="font-size:10.5px; margin-bottom:8px;">{{ fno.behind }}</div>
    }

    @if (fno; as v) {
      <div class="fno-asof">
        @if (v.live) { <span class="fno-badge live">LIVE</span> }
        @else { <span class="fno-badge">{{ v.date }}</span> @if (!v.market_day && !picked) { Market closed today; this is the last trading day. } }
        @if (v.check; as c) {
          @if (c.rebuilt) {
            <span style="color:var(--tx-facc15, #facc15);">Worked out on {{ c.last_check_at }} from that day's candles; the application did not check it live.</span>
          } @else { Last check <strong>{{ c.last_check_at }}</strong> }
          &middot; {{ c.evaluated }} of {{ c.universe }} F&amp;O stocks checked
          &middot; {{ c.volume_price }} met volume and price
          &middot; <strong>{{ v.rows.length + hiddenByStrict }}</strong> signal{{ v.rows.length + hiddenByStrict === 1 ? '' : 's' }}
          @if (c.old_rule) { <div style="color:var(--tx-fbbf24, #fbbf24);">This day was stored under the earlier rule, which also needed %K to cross below %D, so stocks may be missing.</div> }
        }
      </div>
      @for (n of (v.check?.notes || []); track $index) {
        <div style="font-size:10px; color:var(--text-faint); margin-bottom:2px;">{{ n }}</div>
      }
      @if (buildupWaiting; as w) { <div style="font-size:10px; color:var(--tx-fbbf24, #fbbf24); margin-bottom:2px;">OI Buildup not known yet for {{ w.count }} stock{{ w.count === 1 ? '' : 's' }}: {{ w.why }}</div> }
      @if (marketNote) { <div style="font-size:10px; color:var(--tx-fbbf24, #fbbf24); margin-bottom:2px;">{{ marketNote }}</div> }

      <div class="rwd-scroll" style="margin-top:6px;" #tableScroll>
        <table style="width:100%; border-collapse:collapse; min-width:1500px;">
          <thead><tr>
            <th class="tbl-hdr" style="width:22px;"></th>
            @for (c of fnoCols; track c.key) {
              <th class="tbl-hdr sortable" [style.text-align]="c.right ? 'right' : 'left'" (click)="sortFno(c.key)"
                  [title]="c.title || ('Sort by ' + c.label)">
                {{ c.label }}@if (fnoSort.key === c.key) { {{ fnoSort.dir === 'desc' ? '▼' : '▲' }} }
              </th>
            }
          </tr></thead>
          <tbody>
            @for (r of fnoRows; track r.symbol) {
              <tr>
                <td class="tbl-cell exp" (click)="toggleRow(r.symbol)" [attr.aria-expanded]="open.has(r.symbol)"
                    [title]="open.has(r.symbol) ? 'Hide details' : 'Checklist'">{{ open.has(r.symbol) ? '▾' : '▸' }}</td>
                <td class="tbl-cell" style="color:var(--text); font-weight:700;">{{ r.symbol }}</td>
                <td class="tbl-cell co" style="color:var(--text-2);" [title]="r.company_name || ''">{{ r.company_name || '-' }}</td>
                <td class="tbl-cell" style="color:var(--text-2);">{{ r.sector || '-' }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text);" [title]="r.quoted ? 'Latest price. At the signal: ' + r.price_at_signal : 'Price at the signal'">{{ r.price | number:'1.2-2' }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);">{{ r.prev_close | number:'1.2-2' }}</td>
                <td class="tbl-cell" style="text-align:right;" [class.up]="r.change_pct > 0" [class.down]="r.change_pct < 0">{{ r.change_pct | number:'1.2-2' }}%</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);" [title]="r.quoted ? 'At the signal: ' + fmtVol(r.volume_at_signal) : 'Cumulative volume at the signal'">{{ fmtVol(r.volume) }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);">{{ fmtVol(r.avg_volume_20) }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);">{{ fmtVol(r.prev_volume) }}</td>
                <td class="tbl-cell" style="text-align:right; font-weight:800; color:var(--tx-fca5a5, #fca5a5);">{{ r.volume_ratio | number:'1.2-2' }}x</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);" [title]="'Previous candle ' + r.stoch_k_prev">{{ r.stoch_k | number:'1.2-2' }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);" [title]="'Previous candle ' + r.stoch_d_prev">{{ r.stoch_d | number:'1.2-2' }}</td>
                <td class="tbl-cell"><span class="tag" [ngClass]="r.status === 'EARLIER' ? 'EARLIER' : 'SIG'" [title]="stochTitle(r)">{{ r.status === 'EARLIER' ? 'Yes · earlier today' : 'Yes' }}</span></td>
                <td class="tbl-cell" style="color:var(--text-2);" [title]="r.signal_at + ', on the candle ' + r.candle_start + ' to ' + r.candle_end.slice(11)">{{ r.signal_at.slice(11) }}</td>
                <td class="tbl-cell">
                  @if (r.buildup) {
                    <span class="tag" [ngClass]="r.buildup" [title]="r.buildup_note || ''">
                      @if (r.buildup === 'SHORT_COVERING') { <span aria-hidden="true">⚠</span> }
                      {{ r.buildup_label }}@if (r.buildup === 'SHORT_COVERING') { <span style="font-weight:600;">&middot; price rising</span> }
                    </span><span class="bd">{{ buildupDetail(r) }}</span>
                  } @else { <span style="color:var(--text-faint);">-</span> }
                </td>
                <td class="tbl-cell" style="text-align:right;" [class.up]="r.fut_oi_change_pct > 0" [class.down]="r.fut_oi_change_pct < 0"
                    [title]="r.fut_price_change_pct != null ? 'Futures price ' + r.fut_price_change_pct + '%' : ''">
                  {{ r.fut_oi_change_pct != null ? ((r.fut_oi_change_pct > 0 ? '+' : '') + (r.fut_oi_change_pct | number:'1.2-2') + '%') : '-' }}
                </td>
                <td class="tbl-cell">
                  @if (r.score != null) {
                    <span class="score">{{ r.score }} <span class="b" [ngClass]="r.score_label">{{ r.score_label }}</span></span>
                  } @else { <span style="color:var(--text-faint);" title="No score was recorded for this signal">-</span> }
                </td>
              </tr>
              @if (open.has(r.symbol)) {
                <tr><td [attr.colspan]="fnoCols.length + 1" class="detail">
                  <div class="detail-pin" [style.width.px]="pinWidth || null">
                  <div class="dgrid">
                    <div>
                      <div class="h">Checklist &middot; score {{ r.score ?? '-' }}{{ r.score_label ? ' (' + r.score_label + ')' : '' }}</div>
                      @if (r.checks?.length) {
                        <div class="ck">
                          <span class="na">&nbsp;</span><span style="color:var(--text-2);">Signal (base)</span><span class="pts">{{ base }}</span>
                          @for (ch of r.checks; track ch.key) {
                            <span [class.pass]="ch.status === 'PASS'" [class.fail]="ch.status === 'FAIL'" [class.na]="ch.status === 'NA'"
                                  [attr.aria-label]="ch.status">{{ ch.status === 'PASS' ? '✓' : ch.status === 'FAIL' ? '✗' : '–' }}</span>
                            <span style="color:var(--text);">{{ ch.label }}</span>
                            <span class="pts">{{ ch.points > 0 ? '+' : '' }}{{ ch.points }}</span>
                            @if (ch.detail) { <span class="det">{{ ch.detail }}</span> }
                          }
                        </div>
                        <div style="font-size:10px; color:var(--text-faint); margin-top:6px;">✓ passed &middot; ✗ failed &middot; – no data (scores nothing). Points and thresholds: System Settings &rsaquo; FNO_VOLUME_SELL.</div>
                      } @else {
                        <div style="font-size:11px; color:var(--text-faint);">No checklist was recorded for this signal.</div>
                      }
                    </div>
                  </div>
                  </div>
                </td></tr>
              }
            }
            @if (!fnoRows.length) {
              <tr><td class="tbl-cell" [attr.colspan]="fnoCols.length + 1" style="color:var(--text-2); padding:16px 12px;">
                <!-- The table is far wider than the screen: the text stays in the part that is visible. -->
                <div style="position:sticky; left:12px; width:min(860px, calc(100vw - 48px)); white-space:normal; line-height:1.6;">{{ emptyText(v) }}</div>
              </td></tr>
            }
          </tbody>
        </table>
      </div>
      <div style="font-size:10px; color:var(--text-faint); margin-top:6px; line-height:1.6;">
        Volume Ratio = cumulative volume / 20-day average. Signal Time is the first check at which all four held.
        @if (v.live) { "Earlier today": all four held at that time but no longer do. }
        @if (fnoHasOptionGaps) { A dash in Score: no score was recorded. }
        For analysis only, not investment advice.
      </div>
    }
  </div>

  <!-- The win-rate card (target / SL outcomes) was taken off the screen on 2026-12-16: education only, no trade plans. The server side is kept. -->
</div>

@if (details) {
  <div class="modal" (click)="details = false">
    <div class="sheet" role="dialog" aria-modal="true" aria-labelledby="fnoRules" (click)="$event.stopPropagation()">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:12px; margin-bottom:12px;">
        <h3 id="fnoRules">F&amp;O Volume: Strategy Details</h3>
        <button type="button" class="btn-outline" style="font-size:11px; padding:5px 16px;" (click)="details = false">Close</button>
      </div>
      <div class="rule">
        <div style="font-size:11px; font-weight:800; letter-spacing:.4px; margin-bottom:4px;">A STOCK IS LISTED WHEN ALL FOUR ARE TRUE</div>
        <ol>
          <li>Today's cumulative volume &gt; average volume of the previous 20 trading days</li>
          <li>Today's cumulative volume &gt; yesterday's total volume</li>
          <li>Current price &lt; yesterday's close</li>
          <li>Stoch RSI (14, 28, 3, 3): %K and %D both above 80</li>
        </ol>
      </div>
      <h4>Which stocks</h4>
      <div>Only stocks that have both futures and options on NSE today.</div>
      <h4>When it is checked</h4>
      <ul>
        <li>Every minute from 09:15. The first signal of a stock each day is stored with its time, price and volume.</li>
        <li>Volume and price are live. Stoch RSI is read on the latest completed daily candle only.</li>
        <li>14 is the RSI length, 28 the stochastic length, and the two 3s smooth %K and %D. Exactly 80 is not above 80.</li>
      </ul>
      <h4>OI Buildup column</h4>
      <div>From the stock's near-month future, against the previous session. It describes a signal and never adds or removes one.</div>
      <ul>
        <li>Short buildup: price down, OI up</li>
        <li>Long unwinding: price down, OI down</li>
        <li>Long buildup: price up, OI up</li>
        <li>Short covering: price up, OI down</li>
        <li>Neutral: OI moved too little to say</li>
      </ul>
      <h4>Score and Strict mode</h4>
      <div>The score and checklist describe a stock on the list. Stocks are hidden only when you turn on Strict mode.</div>
      <div class="disc">For education only. Not a buy or sell recommendation, and TradeRakshak is not a SEBI-registered adviser.</div>
    </div>
  </div>
}
  `
})
export class FnoVolumeSellComponent implements OnInit, OnDestroy {
  /** Daily only since 2026-12-16 (owner removed the 1 hour choice). */
  timeframe: '60' | 'DAILY' = 'DAILY';
  /** The trading day on screen; {@link picked} says whether the user chose it. */
  date = '';
  picked = false;
  fno: any = null;
  fnoLoading = false;
  fnoError = '';
  fnoSort: { key: string; dir: 'asc' | 'desc' } = { key: 'volume_ratio', dir: 'desc' };
  private fnoTimer: any;
  private fnoRequest = 0;
  open = new Set<string>();
  /** Visible width of the scrolling table; the expanded panel is pinned to it. */
  pinWidth = 0;
  private resize?: ResizeObserver;
  @ViewChild('tableScroll') set tableScroll(el: ElementRef<HTMLElement> | undefined) {
    this.resize?.disconnect();
    if (!el || typeof ResizeObserver === 'undefined') return;
    this.resize = new ResizeObserver(([e]) => {
      const w = Math.floor(e.contentRect.width);
      if (w !== this.pinWidth) this.zone.run(() => { this.pinWidth = w; this.cdr.markForCheck(); });
    });
    this.resize.observe(el.nativeElement);
  }

  readonly strictFilters = STRICT_FILTERS;
  strict = false;
  strictOn = new Set<string>(['BUILDUP_BEARISH']);
  minScore: number | null = null;
  details = false;

  stats: any = null;
  statsMode: 'live' | 'backtest' | '' = '';
  statsLoading = false;
  statsError = '';
  btDays = 60;

  get fnoCols(): { key: string; label: string; right?: boolean; title?: string }[] {
    const now = !this.fno || this.fno.date === this.fno.today;
    return [
      { key: 'symbol', label: 'Stock' }, { key: 'company_name', label: 'Company' }, { key: 'sector', label: 'Sector' },
      { key: 'price', label: 'Price', right: true, title: now ? 'Current price' : 'Price at the signal' },
      { key: 'prev_close', label: 'Prev Close', right: true, title: "Previous day's close" }, { key: 'change_pct', label: 'Chg %', right: true, title: '% change' },
      { key: 'volume', label: 'Vol', right: true, title: now ? "Today's cumulative volume" : 'Cumulative volume at the signal' },
      { key: 'avg_volume_20', label: '20D Avg Vol', right: true, title: 'Average of the previous 20 full sessions; the signal day is not included' },
      { key: 'prev_volume', label: 'Prev Vol', right: true, title: 'The full volume of the session before the signal day' },
      { key: 'volume_ratio', label: 'Vol Ratio', right: true, title: 'Cumulative volume / 20-day average' },
      { key: 'stoch_k', label: '%K', right: true, title: 'Stoch RSI %K on the latest completed candle at the signal' },
      { key: 'stoch_d', label: '%D', right: true, title: 'Stoch RSI %D on the latest completed candle at the signal' },
      { key: 'status', label: 'K&D>80', title: '%K and %D above 80' }, { key: 'signal_at', label: 'Time', title: 'Signal time' },
      { key: 'buildup', label: 'OI Build-up', title: 'From the near-month future: price change and OI change vs the previous session' },
      { key: 'fut_oi_change_pct', label: 'Fut OI Chg %', right: true, title: 'Futures OI change %' },
      { key: 'score', label: 'Score', title: 'Confidence 0-100: a listing is 50, confirmations add, penalties subtract' },
    ];
  }

  get dates(): string[] { return [...new Set<string>([...(this.fno?.dates || []), this.date].filter(Boolean))].sort().reverse(); }

  constructor(private api: ApiService, private zone: NgZone, private cdr: ChangeDetectorRef) {
    this.restore();
  }

  get base(): number { return this.fno?.secondary?.base ?? 50; }

  get marketNote(): string { return (this.fno?.rows || []).find((r: any) => r.market_note)?.market_note || ''; }

  /** Stocks whose OI buildup the server could not work out yet, and its reason for the first of them. */
  get buildupWaiting(): { count: number; why: string } | null {
    const w = (this.fno?.rows || []).filter((r: any) => r.buildup === 'UNKNOWN' && r.buildup_note);
    return w.length ? { count: w.length, why: w[0].buildup_note } : null;
  }

  get hiddenByStrict(): number { return this.fno?.hidden_by_strict || 0; }

  /** The shown list, sorted; Volume Ratio high to low unless a header was clicked. */
  get fnoRows(): any[] {
    const rows: any[] = this.fno?.rows || [];
    const { key, dir } = this.fnoSort;
    const sign = dir === 'desc' ? -1 : 1;
    return [...rows].sort((a, b) => {
      const x = a[key], y = b[key];
      if (x == null && y == null) return 0;
      if (x == null) return 1;                       // blanks last either way
      if (y == null) return -1;
      return (typeof x === 'number' && typeof y === 'number' ? x - y : String(x).localeCompare(String(y))) * sign;
    });
  }

  get fnoHasOptionGaps(): boolean {
    return (this.fno?.rows || []).some((r: any) => r.premium == null || r.oi == null);
  }

  get statsGroups(): any[] {
    return (this.stats?.groups || []).filter((g: any) => g.key === 'ALL' || g.signals > 0);
  }

  vsBase(g: any): number | null {
    const all = (this.stats?.groups || []).find((x: any) => x.key === 'ALL');
    if (g.win_rate == null || all?.win_rate == null) return null;
    return Math.round((g.win_rate - all.win_rate) * 100) / 100;
  }

  emptyText(v: any): string {
    if (this.hiddenByStrict > 0) return 'Every signal is hidden by Strict mode.';
    return v.message || 'No stock qualifies.';
  }

  buildupDetail(r: any): string {
    const p = r.fut_price_change_pct, o = r.fut_oi_change_pct;
    const f = (v: number) => (v > 0 ? '+' : '') + v.toFixed(2) + '%';
    return [p != null ? `Future ${f(p)}` : '', o != null ? `OI ${f(o)}` : ''].filter(Boolean).join(' · ');
  }

  outcomeLabel(o: string): string {
    return ({ TARGET_HIT: 'Target hit', SL_HIT: 'SL hit', TIME_EXIT: 'Time exit', OPEN: 'Open', NO_PLAN: 'No plan' } as any)[o] || '-';
  }

  sortFno(key: string): void {
    this.fnoSort = this.fnoSort.key === key
      ? { key, dir: this.fnoSort.dir === 'desc' ? 'asc' : 'desc' }
      : { key, dir: ['symbol', 'company_name', 'sector', 'buildup', 'option_type', 'expiry'].includes(key) ? 'asc' : 'desc' };
  }

  toggleRow(sym: string): void { this.open.has(sym) ? this.open.delete(sym) : this.open.add(sym); }

  // ── Strict mode and buildup filter (remembered in this browser) ──────────
  setStrict(on: boolean): void { this.strict = on; this.save(); this.loadFno(); }
  toggleStrict(k: string): void { this.strictOn.has(k) ? this.strictOn.delete(k) : this.strictOn.add(k); this.save(); this.loadFno(); }
  setMinScore(v: number | null): void { this.minScore = v; this.save(); this.loadFno(); }

  private save(): void {
    try {
      localStorage.setItem(STORE_KEY, JSON.stringify({ strict: this.strict, filters: [...this.strictOn], minScore: this.minScore }));
    } catch { /* storage blocked: choices are just not remembered */ }
  }

  private restore(): void {

    try {
      const s = JSON.parse(localStorage.getItem(STORE_KEY) || 'null');
      if (!s) return;
      this.strict = !!s.strict;
      if (Array.isArray(s.filters)) this.strictOn = new Set(s.filters.filter((f: string) => STRICT_FILTERS.some(x => x.key === f)));
      this.minScore = s.minScore === 60 || s.minScore === 75 ? s.minScore : null;
    } catch { /* a corrupt entry falls back to the defaults */ }
  }

  /** Indian grouping, whole numbers: 1,52,34,500. */
  fmtVol(v: any): string { return v == null ? '-' : Math.round(Number(v)).toLocaleString('en-IN'); }
  fmtSigned(v: any): string { const n = Math.round(Number(v)); return (n > 0 ? '+' : '') + n.toLocaleString('en-IN'); }

  stochTitle(r: any): string {
    return `%K ${r.stoch_k} and %D ${r.stoch_d} on the candle ${r.candle_start} to ${r.candle_end.slice(11)}`;
  }

  setTimeframe(tf: '60' | 'DAILY'): void {
    this.timeframe = tf;
    try { localStorage.setItem(TF_KEY, tf); } catch { /* not remembered */ }
    this.loadFno();
    if (this.statsMode === 'live') this.loadStats();
  }

  /** The newest day offered is the one the page opens on: choosing it goes back to following the market. */
  pickDate(d: string): void {
    this.picked = d !== this.fno?.dates?.[0];
    this.date = d;
    this.open.clear();
    this.loadFno();
  }

  loadFno(): void {
    const id = ++this.fnoRequest;
    this.fnoLoading = true;
    this.fnoError = '';
    const params: Record<string, string> = { timeframe: this.timeframe };
    if (this.picked && this.date) params['date'] = this.date;
    if (this.strict) {
      params['strict'] = 'true';
      params['filters'] = [...this.strictOn].join(',');
      if (this.minScore != null) params['minScore'] = String(this.minScore);
    }
    this.api.get<any>('/tracker/fno-volume-sell', params).subscribe({
      next: r => {
        if (id !== this.fnoRequest) return;          // a newer click or refresh is on its way
        this.fno = r?.data || null;
        this.date = this.fno?.date || '';
        this.fnoLoading = false;
      },
      error: e => {
        if (id !== this.fnoRequest) return;
        this.fnoLoading = false;
        this.fnoError = e?.error?.message || 'F&O Volume could not be loaded.';
      }
    });
  }

  loadStats(): void {
    this.statsMode = 'live';
    this.statsLoading = true;
    this.statsError = '';
    this.api.get<any>('/tracker/fno-volume-sell/stats', { timeframe: this.timeframe }).subscribe({
      next: r => { this.stats = r?.data || null; this.statsLoading = false; },
      error: e => { this.statsLoading = false; this.statsError = e?.error?.message || 'Stats could not be loaded.'; }
    });
  }

  runBacktest(): void {
    this.statsMode = 'backtest';
    this.statsLoading = true;
    this.statsError = '';
    this.api.get<any>('/tracker/fno-volume-sell/backtest', { days: this.btDays }).subscribe({
      next: r => { this.stats = r?.data || null; this.statsLoading = false; },
      error: e => { this.statsLoading = false; this.statsError = e?.error?.message || 'The backtest could not be run.'; }
    });
  }

  ngOnInit(): void {
    this.loadFno();
    // Every minute, unless an earlier day was picked: that one does not change. A page left open
    // overnight moves to the new day by itself at 09:15.
    this.fnoTimer = setInterval(() => { if (!this.picked) this.loadFno(); }, 60 * 1000);
  }

  ngOnDestroy(): void {
    if (this.fnoTimer) clearInterval(this.fnoTimer);
    this.resize?.disconnect();
  }
}
