import { Component, Input, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { HttpClient, HttpParams } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { ApiService } from '../../core/services/api.service';

type Tab = 'overview' | 'breadth' | 'sectors' | 'history' | 'alerts' | 'coverage' | 'download';

const ICON: Record<string, string> = { up: '▲', warn: '◆', down: '▼', flat: '■' };
const PHASE: Record<string, string> = {
  IMPROVING: 'Improving', LEADING: 'Leading', EARLY_WEAKNESS: 'Early weakness', BEARISH_CONFIRMATION: 'Bearish',
  NEUTRAL: 'Neutral', LAGGING: 'Lagging', WEAKENING: 'Weakening',
};

/**
 * Market Intelligence (design v5, section 15). Everything comes from GET /tracker/intel; the server decides the scope
 * (live for platform logins, the stored reading on or before the 30-day cut-off for institute logins).
 * Colour is never the only signal: every tone carries an arrow or a word. The sector heatmap uses blue for
 * strength and orange for weakness, which stays apart for the common kinds of colour blindness.
 */
@Component({
  selector: 'app-market-intel',
  standalone: true,
  imports: [CommonModule, RouterLink],
  styles: [`
    :host{display:block}
    .tabs{display:flex;gap:4px;overflow-x:auto;scrollbar-width:none;border-bottom:1px solid var(--border);margin-bottom:16px;-webkit-overflow-scrolling:touch}
    .tabs::-webkit-scrollbar{display:none}
    .tab{flex:0 0 auto;padding:9px 14px;font-size:13px;font-weight:600;color:var(--text-muted);border-bottom:2px solid transparent;white-space:nowrap;background:none}
    .tab[aria-selected="true"]{color:var(--text);border-bottom-color:var(--primary)}
    .grid{display:grid;gap:14px}
    .g2{grid-template-columns:repeat(auto-fit,minmax(min(100%,340px),1fr))}
    .g3{grid-template-columns:repeat(auto-fit,minmax(min(100%,260px),1fr))}
    .banner{display:flex;gap:14px;align-items:flex-start;border:1px solid var(--mk-flat-line);background:var(--mk-flat-soft);border-radius:14px;padding:16px 18px}
    .banner.up{border-color:var(--mk-up-line);background:var(--mk-up-soft)}
    .banner.warn{border-color:var(--mk-warn-line);background:var(--mk-warn-soft)}
    .banner.down{border-color:var(--mk-down-line);background:var(--mk-down-soft)}
    .banner .ic{font-size:26px;line-height:1}
    .banner.up .ic,.t-up{color:var(--mk-up-text)} .banner.warn .ic,.t-warn{color:var(--mk-warn-text)} .banner.down .ic,.t-down{color:var(--mk-down-text)} .t-flat{color:var(--mk-flat-text)}
    .cond{font-size:22px;font-weight:800;letter-spacing:-.01em;color:var(--text)}
    .muted{color:var(--text-muted)} .faint{color:var(--text-faint)}
    .num{font-variant-numeric:tabular-nums}
    .bar{height:10px;border-radius:6px;background:var(--surface-sunken);overflow:hidden;display:flex}
    .bar>i{display:block;height:100%}
    .fill{background:var(--primary)}
    .ladder{display:grid;grid-template-columns:4.5rem 1fr 3.4rem 3.6rem;gap:8px 10px;align-items:center;font-size:13px}
    .kpis{grid-template-columns:repeat(3,minmax(0,1fr))}
    @media (max-width:640px){.kpis{grid-template-columns:1fr 1fr}}
    /* Home: the five summary boxes, then the four detail cards, each in one row on a desktop. */
    .row4{margin-top:14px}
    @media (min-width:1100px){.kpis.five{grid-template-columns:repeat(5,minmax(0,1fr))} .row4{grid-template-columns:repeat(4,minmax(0,1fr))}}
    .row4 .tcard{min-width:0}
    .bd{display:grid;grid-template-columns:minmax(8rem,11rem) 1fr 5.2rem;gap:8px 10px;align-items:center;font-size:13px}
    .conflict{border:1px solid var(--mk-warn-line);background:var(--mk-warn-soft);border-radius:12px;padding:12px 14px;font-size:13px;color:var(--text)}
    .nodata{display:inline-flex;align-items:center;gap:6px;color:var(--text-muted);font-size:13px;font-weight:600}
    .nodata::before{content:'○'}
    .kpi button{all:unset;cursor:pointer;display:block;width:100%}
    .rule{margin-top:8px;font-size:12px;color:var(--text-muted);border-top:1px dashed var(--border);padding-top:6px}
    .heat{display:grid;gap:8px;grid-template-columns:repeat(auto-fill,minmax(150px,1fr))}
    .tile{border:1px solid var(--border);border-radius:10px;padding:10px 12px;text-align:left;color:var(--text);min-height:84px}
    .tile b{display:block;font-size:13px;margin-bottom:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse}
    th,td{white-space:nowrap;font-size:12.5px;padding:7px 10px;border-bottom:1px solid var(--border);text-align:left}
    th{color:var(--text-muted);font-weight:600;background:var(--surface-sunken);position:sticky;top:0}
    td.r,th.r{text-align:right;font-variant-numeric:tabular-nums}
    tr.click{cursor:pointer} tr.click:hover td{background:var(--surface-hover)}
    .seg{display:inline-flex;border:1px solid var(--border-strong);border-radius:8px;overflow:hidden}
    .seg button{padding:6px 12px;font-size:12.5px;font-weight:600;color:var(--text-muted);background:var(--surface-raised)}
    .seg button[aria-pressed="true"]{background:var(--primary-soft);color:var(--text)}
    .drawer-bg{position:fixed;inset:0;background:rgba(0,0,0,.45);z-index:60}
    .drawer{position:fixed;top:0;right:0;bottom:0;width:min(420px,100vw);background:var(--surface);border-left:1px solid var(--border);z-index:61;overflow-y:auto;padding:18px}
    @media (max-width:640px){.drawer{top:auto;left:0;width:100%;max-height:80vh;border-left:0;border-top:1px solid var(--border);border-radius:16px 16px 0 0}}
    .alert{display:flex;gap:12px;padding:12px 0;border-bottom:1px solid var(--border)}
    .alert .ic{width:1.4rem;text-align:center;font-size:15px}
    .chip-row{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
    svg text{font-family:inherit}
  `],
  template: `
<div [ngClass]="embedded ? '' : 'p-4 sm:p-6'">
  <div class="flex flex-wrap items-start gap-3 mb-3">
    <div class="flex-1 min-w-[240px]">
      @if (embedded) {
        <h3 class="text-base font-bold">Market breadth</h3>
      } @else {
        <h1 class="text-xl font-bold">Market Intelligence</h1>
      }
      <p class="text-sm muted mt-1">Nifty 500 breadth: what the market condition is and why. For education only, not a recommendation to buy or sell.</p>
    </div>
    <div class="chip-row">
      @if (d(); as v) {
        @if (v.scope === 'INSTITUTE') {
          <span class="mk mk-warn" [title]="'Prices on or before ' + v.data?.cut_off">Delayed {{ v.data?.lag_days }} D</span>
        } @else {
          <span class="mk" [ngClass]="v.data?.mode === 'LIVE' ? 'mk-up mk-live' : 'mk-flat'">{{ v.data?.mode === 'LIVE' ? 'Live' : 'Close' }}</span>
        }
        @if (v.as_of) { <span class="text-xs muted">Reading of {{ v.as_of }}</span> }
        @if (age(); as a) { <span class="text-xs muted">· computed {{ a }}</span> }
      }
      <button class="btn-secondary text-xs" (click)="load()" [disabled]="loading()">{{ loading() ? 'Loading…' : 'Reload' }}</button>
    </div>
  </div>

  @if (!embedded) {
  <div class="tabs" role="tablist" aria-label="Market Intelligence sections">
    @for (t of tabs; track t.key) {
      <button class="tab" role="tab" [attr.aria-selected]="tab() === t.key" (click)="tab.set(t.key)">{{ t.label }}</button>
    }
  </div>
  }

  @if (error()) { <p class="mk mk-down" role="alert" style="white-space:normal">{{ error() }}</p> }

  @if (d(); as v) {
    @if (!v.available && (embedded || (tab() !== 'download' && tab() !== 'sectors'))) {
      <section class="tcard mb-4"><div class="tcard-body">
        <span class="nodata">No data</span>
        <p class="text-sm muted mt-2">{{ v.message }}</p>
      </div></section>
    }

    <!-- ═════════ OVERVIEW ═════════ -->
    @if (show('overview') && o(); as ov) {
      <div class="grid">
        @if (!embedded) {
        <div class="banner" [ngClass]="ov.tone" role="status">
          <span class="ic" aria-hidden="true">{{ icon(ov.tone) }}</span>
          <div class="flex-1">
            <div class="cond">{{ ov.condition_label }}</div>
            <div class="text-sm" style="color:var(--text)">{{ ov.action }}</div>
            <div class="text-xs muted mt-1">
              @if (ov.previous_condition) { Previous reading ({{ ov.previous_date }}): {{ ov.previous_condition }}. }
              Bands: Strong Buy 80+, Buy 60-79, No Trade 40-59, Sell 20-39, Strong Sell under 20.
            </div>
            @if (ov.strong_buy_blocked_by?.length) {
              <div class="text-xs muted mt-1">Not Strong Buy because: {{ ov.strong_buy_blocked_by.join('; ') }}.</div>
            }
          </div>
        </div>
        }

        @if (ov.conflicts?.length) {
          <div class="conflict" role="note">
            <b>◆ Signals disagree</b>
            <ul class="mt-1" style="list-style:disc;padding-left:18px">
              @for (c of ov.conflicts; track $index) { <li>{{ c.text }}</li> }
            </ul>
          </div>
        }

        <div class="grid g2">
          @if (!embedded) {
          <section class="tcard">
            <div class="tcard-head"><span class="tcard-title">Health score</span>
              @if (ov.score_change != null) { <span class="text-xs num" [ngClass]="chg(ov.score_change)">{{ abs(ov.score_change) }} since {{ ov.previous_date }}</span> }
              @else { <span class="text-xs faint">No earlier reading</span> }
            </div>
            <div class="tcard-body flex flex-col items-center">
              <svg viewBox="0 0 220 150" width="100%" style="max-width:300px" role="img" [attr.aria-label]="'Health score ' + ov.score + ' of 100, ' + ov.condition_label">
                @for (b of bands; track b.from) {
                  <path [attr.d]="arc(b.from, b.to)" fill="none" [attr.stroke]="b.colour" stroke-width="16" />
                }
                <line x1="110" y1="112" [attr.x2]="needle(ov.score).x" [attr.y2]="needle(ov.score).y" stroke="var(--text)" stroke-width="3" stroke-linecap="round"/>
                <circle cx="110" cy="112" r="5" fill="var(--text)"/>
                <text x="110" y="146" text-anchor="middle" font-size="26" font-weight="800" fill="var(--text)">{{ ov.score ?? '–' }}</text>
                <text x="20" y="126" text-anchor="middle" font-size="9" fill="var(--text-muted)">0</text>
                <text x="200" y="126" text-anchor="middle" font-size="9" fill="var(--text-muted)">100</text>
              </svg>
              @if (ov.size_guide) {
                <p class="text-xs muted mt-1 text-center">{{ ov.size_guide.label }}: {{ ov.size_guide.multiple }}× normal size.</p>
              }
            </div>
          </section>
          }

          <section class="tcard">
            <div class="tcard-head"><span class="tcard-title">Moving-average ladder</span><span class="text-xs muted">% of stocks above</span></div>
            <div class="tcard-body ladder">
              @for (l of ov.ladder; track l.days) {
                <span class="muted">{{ l.days }}-day</span>
                <div class="bar" role="img" [attr.aria-label]="l.pct == null ? 'no data' : l.pct + ' percent'"><i class="fill" [style.width.%]="l.pct ?? 0"></i></div>
                @if (l.pct == null) { <span class="nodata">No data</span> } @else { <b class="num text-right">{{ l.pct }}%</b> }
                <span class="text-xs num text-right" [ngClass]="chg(l.change)">{{ l.change == null ? '' : abs(l.change) }}</span>
              }
              <p class="text-xs muted" style="grid-column:1/-1">Short-term (20) above long-term (200) means a broadening rally; the reverse means the long trend is holding while the near term weakens.</p>
            </div>
          </section>
        </div>

        <div class="kpi-grid kpis" [class.five]="embedded">
          @for (k of shownKpis(); track k.key) {
            <div class="kpi" [ngClass]="'kpi-' + k.tone">
              <button type="button" (click)="toggleRule(k.key)" [attr.aria-expanded]="rule() === k.key">
                <div class="kpi-label">{{ k.label }}</div>
                @if (k.value == null) { <div class="kpi-value"><span class="nodata">No data</span></div> }
                @else { <div class="kpi-value">{{ k.value }}</div> }
                <div class="kpi-sub">{{ k.sub }}</div>
                @if (k.spark) {
                  <svg viewBox="0 0 120 28" width="100%" height="28" aria-hidden="true" class="mt-1">
                    <path [attr.d]="k.spark" fill="none" stroke="var(--primary)" stroke-width="1.6"/>
                  </svg>
                }
              </button>
              @if (rule() === k.key) { <div class="rule">{{ k.rule }}</div> }
            </div>
          }
        </div>

        @if (!embedded) {
        <div class="grid g2">
          <section class="tcard">
            <div class="tcard-head"><span class="tcard-title">Score breakdown</span><span class="text-xs muted">points earned of each part</span></div>
            <div class="tcard-body bd">
              @for (b of ov.breakdown; track b.key) {
                <span [title]="b.rule">{{ b.label }}</span>
                <div class="bar" [title]="b.rule"><i class="fill" [style.width.%]="b.max ? (b.earned / b.max * 100) : 0"></i></div>
                <span class="num text-right" style="white-space:nowrap">{{ b.earned ?? '–' }} / {{ b.max }}</span>
              }
              <details class="text-xs muted" style="grid-column:1/-1"><summary>How each part is scored</summary>
                <ul class="mt-1" style="list-style:disc;padding-left:18px">@for (b of ov.breakdown; track b.key) { <li><b>{{ b.label }}</b>: {{ b.rule }}</li> }</ul>
              </details>
            </div>
          </section>

          <section class="tcard">
            <div class="tcard-head"><span class="tcard-title">Sectors</span><span class="text-xs muted">{{ sec()?.as_of ? 'as of ' + sec()?.as_of : '' }}</span></div>
            <div class="tcard-body">
              @if (sec()?.rows?.length) {
                <div class="grid" style="grid-template-columns:1fr 1fr;gap:12px">
                  <div><div class="text-xs muted mb-1">▲ Strongest</div>
                    @for (s of sec()?.best; track s.sector) { <button class="block text-left text-sm py-1 w-full" (click)="open(s)">{{ s.sector }} <span class="num muted">{{ s.sector_health_score }}</span></button> }
                  </div>
                  <div><div class="text-xs muted mb-1">▼ Weakest</div>
                    @for (s of sec()?.worst; track s.sector) { <button class="block text-left text-sm py-1 w-full" (click)="open(s)">{{ s.sector }} <span class="num muted">{{ s.sector_health_score }}</span></button> }
                  </div>
                </div>
              } @else { <span class="nodata">No data</span><p class="text-xs muted mt-1">No sector reading yet.</p> }
            </div>
          </section>
        </div>
        }
      </div>
    }

    <!-- ═════════ BREADTH ═════════ -->
    @if (show('breadth') && o(); as ov) {
      <div class="grid g2 row4">
        <section class="tcard">
          <div class="tcard-head"><span class="tcard-title">Advance / decline</span>
            @if (ov.breadth.advance_decline_ratio != null) { <span class="text-xs num">Ratio {{ ov.breadth.advance_decline_ratio }}</span> }</div>
          <div class="tcard-body">
            @if (ov.breadth.advance_decline_status === 'NO_DATA') { <span class="nodata">No data</span><p class="text-xs muted mt-1">No stock had both today's and the previous close.</p> }
            @else {
              <div class="bar" style="height:22px" role="img" [attr.aria-label]="ov.breadth.advancing + ' advancing, ' + ov.breadth.declining + ' declining'">
                <i [style.width.%]="share(ov.breadth.advancing, ov.breadth)" style="background:var(--mk-up)"></i>
                <i [style.width.%]="share(ov.breadth.unchanged, ov.breadth)" style="background:var(--mk-flat)"></i>
                <i [style.width.%]="share(ov.breadth.declining, ov.breadth)" style="background:var(--mk-down)"></i>
              </div>
              <div class="flex justify-between text-sm mt-2 num">
                <span class="t-up">▲ {{ ov.breadth.advancing }} advancing</span>
                @if (ov.breadth.unchanged != null) { <span class="t-flat">■ {{ ov.breadth.unchanged }}</span> }
                <span class="t-down">▼ {{ ov.breadth.declining }} declining</span>
              </div>
              <p class="text-xs muted mt-2">Above 1.5 is broad buying; below 1 more stocks fell than rose. 2 or more earns the full 15 points.</p>
            }
          </div>
        </section>

        <section class="tcard">
          <div class="tcard-head"><span class="tcard-title">New 52-week highs and lows</span></div>
          <div class="tcard-body">
            @if (ov.breadth.highs_lows_status === 'NO_DATA') {
              <span class="nodata">No data</span>
              <p class="text-xs muted mt-1">Zero highs and zero lows across the whole universe is more likely a gap in the stored candles than a real reading, so it is not shown as a figure.</p>
            } @else {
              <div class="grid" style="grid-template-columns:1fr 1fr">
                <div><div class="kpi-label">New highs</div><div class="kpi-value t-up">▲ {{ ov.breadth.new_highs }}</div></div>
                <div><div class="kpi-label">New lows</div><div class="kpi-value t-down">▼ {{ ov.breadth.new_lows }}</div></div>
              </div>
              <p class="text-xs muted mt-2">Highs/lows ratio {{ ov.breadth.nh_nl_ratio ?? 'n/a (no lows)' }}. More highs than lows supports a rising market.</p>
            }
          </div>
        </section>

        <section class="tcard">
          <div class="tcard-head"><span class="tcard-title">Volume participation</span></div>
          <div class="tcard-body">
            @if (ov.breadth.volume_participation_pct == null) { <span class="nodata">No data</span> } @else {
              <div class="kpi-value">{{ ov.breadth.volume_participation_pct }}%</div>
              <div class="bar mt-2"><i class="fill" [style.width.%]="ov.breadth.volume_participation_pct"></i></div>
              <p class="text-xs muted mt-2">{{ ov.breadth.stocks_above_avg_volume ?? '–' }} stocks traded above their 20-day average volume. Above 50% means the move has participation.</p>
            }
          </div>
        </section>

        <section class="tcard">
          <div class="tcard-head"><span class="tcard-title">Composite RSI (14)</span>
            <span class="mk" [ngClass]="stateClass(ov.breadth.composite_rsi_state)">{{ stateWord(ov.breadth.composite_rsi_state) }}</span></div>
          <div class="tcard-body">
            @if (ov.breadth.composite_rsi == null) { <span class="nodata">No data</span><p class="text-xs muted mt-1">Needs 200 sessions of the equal-weight index.</p> } @else {
              <div class="kpi-value">{{ ov.breadth.composite_rsi }}</div>
              <svg viewBox="0 0 300 34" width="100%" class="mt-2" role="img" [attr.aria-label]="'RSI ' + ov.breadth.composite_rsi">
                <rect x="0" y="8" width="120" height="10" fill="var(--mk-down-soft)" stroke="var(--mk-down-line)"/>
                <rect x="120" y="8" width="60" height="10" fill="var(--mk-flat-soft)" stroke="var(--mk-flat-line)"/>
                <rect x="180" y="8" width="120" height="10" fill="var(--mk-up-soft)" stroke="var(--mk-up-line)"/>
                <polygon [attr.points]="rsiMarker(ov.breadth.composite_rsi)" fill="var(--text)"/>
                <text x="120" y="32" text-anchor="middle" font-size="9" fill="var(--text-muted)">40</text>
                <text x="180" y="32" text-anchor="middle" font-size="9" fill="var(--text-muted)">60</text>
              </svg>
              <p class="text-xs muted mt-1">Below 40 bearish, 40 to 60 neutral, above 60 bullish. Trend: {{ stateWord(ov.breadth.composite_trend) }}.</p>
            }
          </div>
        </section>
      </div>
    }

    <!-- ═════════ SECTORS ═════════ -->
    @if (show('sectors')) {
      @if (sec(); as s) {
        @if (s.history_building) {
          <div class="conflict mb-3" role="note"><b>◔ History building</b> — {{ s.history_days }} of {{ s.history_needed }} sessions stored. The 1, 3 and 6-month rotation appears once {{ s.history_needed }} sessions are kept (one snapshot is written after each close).</div>
        }
        <div class="flex flex-wrap items-center gap-3 mb-3">
          <div class="seg" role="group" aria-label="Sector view">
            <button [attr.aria-pressed]="secView() === 'heat'" (click)="secView.set('heat')">Heatmap</button>
            <button [attr.aria-pressed]="secView() === 'table'" (click)="secView.set('table')">Table</button>
          </div>
          <span class="text-xs muted">{{ s.source === 'LIVE' ? 'Live scan' : 'Stored snapshot' }}{{ s.as_of ? ' of ' + s.as_of : '' }} · colour = relative strength vs the index: <span style="color:var(--mk-info-text)">▲ blue stronger</span>, <span style="color:var(--mk-warn-text)">▼ orange weaker</span></span>
        </div>
        @if (!s.rows?.length) { <section class="tcard"><div class="tcard-body"><span class="nodata">No data</span><p class="text-xs muted mt-1">No sector reading{{ d()?.scope === 'INSTITUTE' ? ' on or before the cut-off' : '' }} yet.</p></div></section> }
        @else if (secView() === 'heat') {
          <div class="heat">
            @for (r of s.rows; track r.sector) {
              <button class="tile" [style.background]="heat(r.relative_strength)" (click)="open(r)" [attr.aria-label]="r.sector + ', relative strength ' + r.relative_strength">
                <b>{{ r.sector }}</b>
                <div class="num text-lg font-bold">{{ arrow(r.relative_strength) }} {{ r.relative_strength ?? '–' }}</div>
                <div class="text-xs muted">Health {{ r.sector_health_score ?? '–' }} · {{ phase(r.sector_trend) }}</div>
              </button>
            }
          </div>
        } @else {
          <div class="tcard wrap">
            <table>
              <thead><tr><th>Sector</th><th class="r">Stocks</th><th class="r">Health</th><th>Phase</th><th class="r">Rel. strength</th><th class="r">Return %</th><th class="r">&gt;20 DMA</th><th class="r">&gt;50 DMA</th><th class="r">1 M</th><th class="r">3 M</th><th class="r">6 M</th></tr></thead>
              <tbody>
                @for (r of s.rows; track r.sector) {
                  <tr class="click" (click)="open(r)" tabindex="0" (keydown.enter)="open(r)">
                    <td>{{ r.sector }}</td><td class="r">{{ r.stocks }}</td><td class="r">{{ r.sector_health_score ?? '–' }}</td><td>{{ phase(r.sector_trend) }}</td>
                    <td class="r" [ngClass]="chg(r.relative_strength)">{{ abs(r.relative_strength) }}</td>
                    <td class="r">{{ r.sector_return_pct ?? '–' }}</td><td class="r">{{ r.pct_above_dma20 ?? '–' }}%</td><td class="r">{{ r.pct_above_dma50 ?? '–' }}%</td>
                    @for (k of ['m1','m3','m6']; track k) {
                      <td class="r">@if (r.rotation?.[k] == null) { <span class="faint">{{ s.history_building ? 'building' : '–' }}</span> } @else { <span [ngClass]="chg(r.rotation[k])">{{ abs(r.rotation[k]) }}</span> }</td>
                    }
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      }
    }

    @if (embedded) {
      <!-- On Home these four stay folded at the bottom of the section; one opens at a time. -->
      <div class="chip-row mt-4 mb-3" role="group" aria-label="More market breadth">
        <span class="text-xs muted">More:</span>
        @for (t of moreTabs; track t.key) {
          <button type="button" class="btn-secondary text-xs" [attr.aria-expanded]="more() === t.key" (click)="more.set(more() === t.key ? null : t.key)">
            {{ more() === t.key ? '▾' : '▸' }} {{ t.label }}</button>
        }
      </div>
    }

    <!-- ═════════ HISTORY ═════════ -->
    @if (show('history')) {
      @if (v.history?.length) {
        <section class="tcard mb-4">
          <div class="tcard-head"><span class="tcard-title">Score and condition over time</span>
            <span class="text-xs muted">{{ hasIndex() ? '— score   ┄ Nifty 500 (right scale)' : 'Index closes not stored for these dates' }}</span></div>
          <div class="tcard-body">
            <svg viewBox="0 0 640 220" width="100%" role="img" aria-label="Health score history">
              @for (b of bands; track b.from) {
                <rect x="40" [attr.y]="hy(b.to)" width="560" [attr.height]="hy(b.from) - hy(b.to)" [attr.fill]="b.colour" opacity=".10"/>
                <text x="34" [attr.y]="hy(b.from) + 3" text-anchor="end" font-size="9" fill="var(--text-muted)">{{ b.from }}</text>
              }
              <path [attr.d]="histPath()" fill="none" stroke="var(--primary)" stroke-width="2"/>
              @if (hasIndex()) { <path [attr.d]="indexPath()" fill="none" stroke="var(--text-muted)" stroke-width="1.5" stroke-dasharray="4 3"/> }
              <text x="40" y="214" font-size="9" fill="var(--text-muted)">{{ v.history[0].trade_date }}</text>
              <text x="600" y="214" text-anchor="end" font-size="9" fill="var(--text-muted)">{{ v.history[v.history.length - 1].trade_date }}</text>
            </svg>
          </div>
        </section>
        <section class="tcard wrap">
          <table>
            <thead><tr><th>Date</th><th class="r">Score</th><th>Condition</th><th class="r">&gt;50 DMA</th><th class="r">&gt;200 DMA</th><th class="r">A/D</th><th class="r">Highs / lows</th><th class="r">Nifty 500</th></tr></thead>
            <tbody>
              @for (h of historyDesc(); track h.trade_date) {
                <tr><td>{{ h.trade_date }}</td><td class="r">{{ h.score }}</td>
                  <td><span class="mk" [ngClass]="condClass(h.condition)">{{ h.condition_label || '–' }}</span></td>
                  <td class="r">{{ h.pct_above_50dma ?? '–' }}%</td><td class="r">{{ h.pct_above_200dma ?? '–' }}%</td><td class="r">{{ h.advance_decline_ratio ?? '–' }}</td>
                  <td class="r">@if (h.new_highs === 0 && h.new_lows === 0) { <span class="faint">no data</span> } @else { {{ h.new_highs }} / {{ h.new_lows }} }</td>
                  <td class="r">{{ h.index_close == null ? '–' : (h.index_close | number:'1.2-2') }}</td></tr>
              }
            </tbody>
          </table>
        </section>
      } @else { <section class="tcard"><div class="tcard-body"><span class="nodata">No data</span><p class="text-xs muted mt-1">No stored daily reading yet.</p></div></section> }
    }

    <!-- ═════════ ALERTS ═════════ -->
    @if (show('alerts')) {
      <section class="tcard"><div class="tcard-body">
        @for (a of v.alerts; track $index) {
          <div class="alert">
            <span class="ic" [ngClass]="a.direction === 'UP' ? 't-up' : a.direction === 'DOWN' ? 't-down' : 't-warn'" aria-hidden="true">{{ a.direction === 'UP' ? '▲' : a.direction === 'DOWN' ? '▼' : '◆' }}</span>
            <div><div class="text-sm font-semibold">{{ a.title }}</div><div class="text-sm muted">{{ a.text }}</div><div class="text-xs faint">{{ a.trade_date }} · {{ a.kind === 'CONDITION_CHANGE' ? 'Condition change' : 'Divergence' }}</div></div>
          </div>
        } @empty { <span class="nodata">No alerts</span><p class="text-xs muted mt-1">No condition change or divergence in the stored sessions.</p> }
      </div></section>
    }

    <!-- ═════════ COVERAGE ═════════ -->
    @if (show('coverage')) {
      @if (v.coverage; as c) {
        <div class="kpi-grid mb-4">
          <div class="kpi"><div class="kpi-label">Universe</div><div class="kpi-value text-base">{{ c.universe || '–' }}</div></div>
          <div class="kpi"><div class="kpi-label">Stocks measured</div><div class="kpi-value">{{ c.total_stocks ?? '–' }}</div></div>
          @if (c.detail) {
            <div class="kpi"><div class="kpi-label">Members</div><div class="kpi-value">{{ c.members ?? '–' }}</div></div>
            <div class="kpi kpi-up"><div class="kpi-label">Full history</div><div class="kpi-value">{{ c.full_history ?? '–' }}</div><div class="kpi-sub">{{ c.coverage_pct ?? '–' }}% · {{ c.required_sessions }} sessions</div></div>
            <div class="kpi kpi-warn"><div class="kpi-label">Too little history</div><div class="kpi-value">{{ c.short_history_count ?? '–' }}</div></div>
            <div class="kpi kpi-down"><div class="kpi-label">No data</div><div class="kpi-value">{{ c.no_data_count ?? '–' }}</div></div>
            <div class="kpi kpi-flat"><div class="kpi-label">Stale</div><div class="kpi-value">{{ c.stale_count ?? '–' }}</div></div>
          }
          <div class="kpi"><div class="kpi-label">Last compute</div><div class="kpi-value text-base">{{ c.computed_at || '–' }}</div></div>
        </div>
        @if (c.universe_warning) { <p class="conflict mb-3">◆ {{ c.universe_warning }}</p> }
        @if (c.note) { <p class="text-sm muted">{{ c.note }}</p> }
        @if (c.detail) {
          <div class="grid g3">
            @for (g of coverageLists(c); track g.title) {
              <section class="tcard"><div class="tcard-head"><span class="tcard-title">{{ g.title }}</span><span class="text-xs muted">{{ g.rows.length }}</span></div>
                <div class="tcard-body text-xs" style="max-height:220px;overflow:auto">
                  @for (r of g.rows; track $index) { <div class="py-0.5">{{ r.symbol }} <span class="faint">{{ r.sessions != null ? r.sessions + ' sessions' : '' }} {{ r.last_session || '' }}</span></div> }
                  @empty { <span class="faint">None</span> }
                </div></section>
            }
          </div>
        }
      }
    }

    <!-- ═════════ DOWNLOAD ═════════ -->
    @if (show('download')) {
      <section class="tcard"><div class="tcard-body space-y-3">
        <p class="text-sm muted">CSV files open in Excel. {{ v.scope === 'INSTITUTE' ? 'Only sessions on or before ' + v.data?.cut_off + ' are included.' : '' }}</p>
        <div class="flex flex-wrap gap-2">
          <button class="btn-primary text-sm" (click)="download('status')" [disabled]="!!saving()">{{ saving() === 'status' ? 'Preparing…' : 'Daily market status (CSV)' }}</button>
          <button class="btn-secondary text-sm" (click)="download('sectors')" [disabled]="!!saving()">{{ saving() === 'sectors' ? 'Preparing…' : 'Sector snapshots (CSV)' }}</button>
        </div>
        <p class="text-xs faint">PDF report to follow.</p>
      </div></section>
    }
  } @else if (loading()) {
    <p class="text-sm muted">Loading…</p>
  }

  @if (drawer(); as s) {
    <div class="drawer-bg" (click)="drawer.set(null)"></div>
    <aside class="drawer" role="dialog" aria-modal="true" [attr.aria-label]="s.sector">
      <div class="flex items-start justify-between gap-3 mb-3">
        <div><h2 class="text-lg font-bold">{{ s.sector }}</h2><p class="text-xs muted">{{ s.stocks }} stocks · {{ phase(s.sector_trend) }}</p></div>
        <button class="btn-secondary text-xs" (click)="drawer.set(null)">Close</button>
      </div>
      <div class="kpi-grid">
        <div class="kpi"><div class="kpi-label">Health</div><div class="kpi-value">{{ s.sector_health_score ?? '–' }}</div></div>
        <div class="kpi"><div class="kpi-label">Rel. strength</div><div class="kpi-value" [ngClass]="chg(s.relative_strength)">{{ abs(s.relative_strength) }}</div></div>
        <div class="kpi"><div class="kpi-label">Above 20 DMA</div><div class="kpi-value">{{ s.pct_above_dma20 ?? '–' }}%</div></div>
        <div class="kpi"><div class="kpi-label">Above 50 DMA</div><div class="kpi-value">{{ s.pct_above_dma50 ?? '–' }}%</div></div>
      </div>
      <p class="text-sm mt-3">Buy {{ s.buy ?? '–' }} · Hold {{ s.hold ?? '–' }} · Sell {{ s.sell ?? '–' }} · Early bullish {{ s.early_bullish ?? '–' }} · Early bearish {{ s.early_bearish ?? '–' }}</p>
      <h3 class="text-sm font-semibold mt-4">Health score, last {{ s.trail?.length || 0 }} stored sessions</h3>
      @if ((s.trail?.length || 0) > 1) {
        <svg viewBox="0 0 120 32" width="100%" height="60" aria-hidden="true"><path [attr.d]="spark(s.trail, 120, 32)" fill="none" stroke="var(--primary)" stroke-width="1.5"/></svg>
      } @else { <p class="text-xs muted">History building.</p> }
      <p class="text-xs muted mt-3">Rotation (change in health score): 1 M {{ rot(s, 'm1') }}, 3 M {{ rot(s, 'm3') }}, 6 M {{ rot(s, 'm6') }}.</p>
      <p class="text-xs faint mt-3">Phase rule: from the share above the 20 and 50-day averages, relative strength against the equal-weight index and the change in average RSI.</p>
    </aside>
  }
</div>
  `,
})
export class MarketIntelComponent implements OnInit {
  readonly tabs: { key: Tab; label: string }[] = [
    { key: 'overview', label: 'Overview' }, { key: 'breadth', label: 'Breadth' }, { key: 'sectors', label: 'Sectors' },
    { key: 'history', label: 'History' }, { key: 'alerts', label: 'Alerts' }, { key: 'coverage', label: 'Coverage' },
    { key: 'download', label: 'Download' },
  ];
  // Engine bands; colours are tokens, and every band also has a word in the banner and the history table.
  readonly bands = [
    { from: 0, to: 20, colour: 'var(--mk-down)' }, { from: 20, to: 40, colour: 'var(--mk-down-line)' },
    { from: 40, to: 60, colour: 'var(--mk-warn)' }, { from: 60, to: 80, colour: 'var(--mk-up-line)' },
    { from: 80, to: 100, colour: 'var(--mk-up)' },
  ];

  readonly tab = signal<Tab>('overview');
  /**
   * On Home (Prompt 4) this page is one section: no tabs, no old points score (the six-factor Health
   * Score above replaces it), no old sector card (the Sector Strength teaser replaces it), and
   * History, Alerts, Coverage and Download folded at the bottom.
   */
  @Input() embedded = false;
  readonly moreTabs: { key: Tab; label: string }[] = [
    { key: 'history', label: 'History' }, { key: 'alerts', label: 'Alerts' }, { key: 'coverage', label: 'Coverage' }, { key: 'download', label: 'Download' },
  ];
  readonly more = signal<Tab | null>(null);
  show(k: Tab): boolean {
    if (!this.embedded) return this.tab() === k;
    if (k === 'overview' || k === 'breadth') return true;
    if (k === 'sectors') return false;
    return this.more() === k;
  }
  shownKpis() { return this.embedded ? this.kpis().filter(k => k.key !== 'score') : this.kpis(); }
  readonly d = signal<any>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly rule = signal<string | null>(null);
  readonly secView = signal<'heat' | 'table'>('heat');
  readonly drawer = signal<any>(null);
  readonly saving = signal('');

  readonly o = computed(() => this.d()?.overview ?? null);
  readonly sec = computed(() => this.d()?.sectors ?? null);
  readonly historyDesc = computed(() => [...(this.d()?.history ?? [])].reverse());
  readonly hasIndex = computed(() => (this.d()?.history ?? []).filter((h: any) => h.index_close != null).length > 1);

  readonly kpis = computed(() => {
    const ov = this.o(), s = this.d()?.series;
    if (!ov || !s) return [];
    const b = ov.breadth;
    const tone = (v: number | null, good: number, bad: number) => v == null ? 'flat' : v >= good ? 'up' : v < bad ? 'down' : 'warn';
    const nhnlNoData = b.highs_lows_status === 'NO_DATA';
    return [
      { key: 'score', label: 'Health score', value: ov.score, tone: ov.tone, sub: ov.score_change == null ? 'no earlier reading' : this.signed(ov.score_change) + ' since ' + ov.previous_date,
        spark: this.spark(s.market_health_score), rule: '0 to 100, the sum of the seven parts in the breakdown. Bands: 80+ Strong Buy (with three extra breadth tests), 60 Buy, 40 No Trade, 20 Sell.' },
      { key: 'adr', label: 'A/D ratio', value: b.advance_decline_status === 'NO_DATA' ? null : (b.advance_decline_ratio ?? 'all up'),
        tone: tone(b.advance_decline_ratio, 1.5, 1), sub: b.advancing != null ? b.advancing + ' up · ' + b.declining + ' down' : '',
        spark: this.spark(s.advance_decline_ratio), rule: 'Stocks that closed up divided by stocks that closed down. Above 1.5 is broad buying; below 1 is broad selling.' },
      { key: 'nhnl', label: 'Highs / lows', value: nhnlNoData ? null : b.new_highs + ' / ' + b.new_lows,
        tone: nhnlNoData ? 'flat' : b.new_highs > b.new_lows ? 'up' : b.new_highs < b.new_lows ? 'down' : 'warn', sub: 'new 52-week highs / lows',
        spark: this.spark(s.new_highs), rule: 'A close at or beyond the 52-week high or low. Zero of both is shown as no data, because it is usually a gap in the candles.' },
      { key: 'vol', label: 'Volume participation', value: b.volume_participation_pct == null ? null : b.volume_participation_pct + '%',
        tone: tone(b.volume_participation_pct, 50, 30), sub: 'above 20-day average volume',
        spark: this.spark(s.volume_participation_pct), rule: 'Share of stocks trading above their 20-day average volume. Worth 10 points.' },
      { key: 'rsi', label: 'Composite RSI', value: b.composite_rsi, tone: b.composite_rsi_state === 'BULLISH' ? 'up' : b.composite_rsi_state === 'BEARISH' ? 'down' : 'warn',
        sub: this.stateWord(b.composite_rsi_state), spark: this.spark(s.composite_rsi), rule: 'RSI(14) of an equal-weight index of the universe. Above 60 bullish, below 40 bearish. Worth 5 points.' },
      { key: 'p200', label: 'Above 200-day', value: ov.ladder?.[3]?.pct == null ? null : ov.ladder[3].pct + '%', tone: tone(ov.ladder?.[3]?.pct, 60, 40),
        sub: 'long-term participation', spark: this.spark(s.pct_above_200dma), rule: 'Share of stocks above their 200-day average. Worth 25 points; Strong Buy needs at least 60%.' },
    ];
  });

  constructor(private api: ApiService, private http: HttpClient) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    this.loading.set(true); this.error.set('');
    this.api.get<any>('/tracker/intel').subscribe({
      next: r => { this.d.set(r.data); this.loading.set(false); },
      error: e => { this.loading.set(false); this.error.set(e.error?.message || 'Market Intelligence could not be loaded.'); },
    });
  }

  age(): string | null {
    const v = this.d(); if (!v?.available) return null;
    const s = v.overview?.age_seconds;
    if (typeof s === 'number') return s < 90 ? 'just now' : s < 5400 ? Math.round(s / 60) + ' min ago' : Math.round(s / 3600) + ' h ago';
    return v.overview?.computed_at ? 'at ' + String(v.overview.computed_at).slice(0, 16) : null;
  }

  toggleRule(k: string): void { this.rule.set(this.rule() === k ? null : k); }
  open(s: any): void { this.drawer.set(s); }

  // ── formatting ──
  icon(t: string): string { return ICON[t] ?? '■'; }
  abs(v: number | null | undefined): string { return v == null ? '–' : String(Math.abs(v)); }
  signed(v: number): string { return (v > 0 ? '▲ ' : v < 0 ? '▼ ' : '■ ') + Math.abs(v); }
  chg(v: number | null | undefined): string { return v == null ? '' : v > 0 ? 'chg-up' : v < 0 ? 'chg-down' : 'chg-flat'; }
  arrow(v: number | null): string { return v == null ? '' : v > 0 ? '▲' : v < 0 ? '▼' : '■'; }
  phase(p: string | null): string { return p ? (PHASE[p] ?? p.replace(/_/g, ' ').toLowerCase()) : '–'; }
  stateWord(s: string | null): string { return !s || s === 'UNKNOWN' ? 'No data' : s.charAt(0) + s.slice(1).toLowerCase(); }
  stateClass(s: string | null): string { return s === 'BULLISH' ? 'mk-up' : s === 'BEARISH' ? 'mk-down' : s === 'NEUTRAL' ? 'mk-warn' : 'mk-off'; }
  condClass(c: string | null): string { return c === 'STRONG_BUY' || c === 'BUY' ? 'mk-up' : c === 'NO_TRADE' ? 'mk-warn' : c ? 'mk-down' : 'mk-off'; }
  rot(s: any, k: string): string { const v = s.rotation?.[k]; return v == null ? 'building' : this.signed(v); }
  share(n: number | null, b: any): number {
    const t = (b.advancing ?? 0) + (b.declining ?? 0) + (b.unchanged ?? 0);
    return !t || n == null ? 0 : (n / t) * 100;
  }

  /** Blue for stronger than the index, orange for weaker; the intensity follows the size, capped at 3 points. */
  heat(rs: number | null): string {
    if (rs == null) return 'var(--surface-raised)';
    const pct = Math.round(Math.min(1, Math.abs(rs) / 3) * 55) + 8;
    return `color-mix(in srgb, ${rs >= 0 ? 'var(--mk-info)' : 'var(--mk-warn)'} ${pct}%, var(--surface-raised))`;
  }

  // ── SVG ──
  spark(vals: (number | null)[] | null | undefined, w = 120, h = 28): string {
    const pts = (vals ?? []).map((v, i) => ({ v, i })).filter(p => typeof p.v === 'number') as { v: number; i: number }[];
    if (pts.length < 2) return '';
    const n = (vals ?? []).length, min = Math.min(...pts.map(p => p.v)), max = Math.max(...pts.map(p => p.v)), span = max - min || 1;
    return pts.map((p, k) => `${k ? 'L' : 'M'}${(p.i / (n - 1) * w).toFixed(1)},${(h - 2 - (p.v - min) / span * (h - 4)).toFixed(1)}`).join(' ');
  }

  private polar(score: number, r: number): { x: number; y: number } {
    const a = Math.PI * (1 - Math.max(0, Math.min(100, score)) / 100);
    return { x: 110 + r * Math.cos(a), y: 112 - r * Math.sin(a) };
  }
  arc(from: number, to: number): string {
    const a = this.polar(from, 90), b = this.polar(to, 90);
    return `M${a.x.toFixed(1)},${a.y.toFixed(1)} A90,90 0 0 1 ${b.x.toFixed(1)},${b.y.toFixed(1)}`;
  }
  needle(score: number | null): { x: number; y: number } { return this.polar(score ?? 0, 72); }
  rsiMarker(rsi: number): string { const x = Math.max(0, Math.min(100, rsi)) * 3; return `${x - 5},0 ${x + 5},0 ${x},8`; }

  hy(v: number): number { return 10 + (100 - v) / 100 * 190; }
  histPath(): string {
    const h = this.d()?.history ?? [], n = h.length;
    return h.map((r: any, i: number) => r.score == null ? '' : `${i && h[i - 1]?.score != null ? 'L' : 'M'}${(40 + (n > 1 ? i / (n - 1) : 0) * 560).toFixed(1)},${this.hy(r.score).toFixed(1)}`).join(' ');
  }
  indexPath(): string {
    const h = this.d()?.history ?? [], n = h.length, v = h.map((r: any) => r.index_close).filter((x: any) => x != null);
    if (v.length < 2) return '';
    const min = Math.min(...v), max = Math.max(...v), span = max - min || 1;
    let out = '', pen = false;
    h.forEach((r: any, i: number) => {
      if (r.index_close == null) { pen = false; return; }
      out += `${pen ? 'L' : 'M'}${(40 + (n > 1 ? i / (n - 1) : 0) * 560).toFixed(1)},${(200 - (r.index_close - min) / span * 190).toFixed(1)} `;
      pen = true;
    });
    return out;
  }

  coverageLists(c: any): { title: string; rows: any[] }[] {
    return [{ title: 'Too little history', rows: c.short_history ?? [] }, { title: 'No data', rows: c.no_data ?? [] }, { title: 'Stale', rows: c.stale ?? [] }];
  }

  download(what: 'status' | 'sectors'): void {
    this.saving.set(what); this.error.set('');
    const params = new HttpParams({ fromObject: { what } });
    this.http.get(`${environment.apiUrl}/tracker/intel/export`, { params, responseType: 'blob', observe: 'response' }).subscribe({
      next: r => {
        this.saving.set('');
        const name = /filename="?([^";]+)/.exec(r.headers.get('Content-Disposition') || '')?.[1] || `market_${what}.csv`;
        const url = URL.createObjectURL(r.body!), a = document.createElement('a');
        a.href = url; a.download = name; a.click();
        setTimeout(() => URL.revokeObjectURL(url), 10_000);
      },
      error: () => { this.saving.set(''); this.error.set('The download did not finish. Please try again.'); },
    });
  }
}
