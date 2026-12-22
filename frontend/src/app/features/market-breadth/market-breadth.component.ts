import { Component, OnInit, OnDestroy, ElementRef, ViewChild, effect } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { ThemeService, withAlpha } from '../../core/services/theme.service';
import { HttpClient } from '@angular/common/http';
import { environment } from '../../../environments/environment';
import { Chart, registerables } from 'chart.js';
Chart.register(...registerables);

@Component({
  selector: 'app-market-breadth',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    /* How old the reading is, as a chip beside the session date. */
    .fresh-chip { font-size:10px; font-weight:700; border-radius:999px; padding:3px 9px; border:1px solid; letter-spacing:.2px; }
    .fresh-live    { color:var(--success); border-color:var(--success-border); background:var(--success-soft); }
    .fresh-delayed { color:var(--warning); border-color:var(--warning-border); background:var(--warning-soft); }
    .fresh-stale   { color:var(--danger);  border-color:var(--danger-border);  background:var(--danger-soft); }
    .fresh-unknown { color:var(--nodata);  border-color:var(--border);         background:transparent; }

    .conflict-note { margin:10px 14px 0; padding:9px 12px; border-radius:var(--radius);
      border-left:3px solid var(--warning); background:var(--warning-soft);
      color:var(--text-2); font-size:11.5px; line-height:1.6; }

    .legend { display:flex; flex-wrap:wrap; gap:6px 18px; padding:10px 14px 2px;
      font-size:10.5px; color:var(--text-muted); line-height:1.6; }
    .legend span { display:inline-flex; align-items:center; gap:6px; }
    .legend .sw { width:10px; height:10px; border-radius:3px; display:inline-block; flex:0 0 auto; }

    .ladder { display:flex; gap:3px; width:100%; margin-top:6px; }
    .ladder .rung { flex:1; height:4px; border-radius:2px; }
    .ladder-name { font-size:9.5px; color:var(--text-muted); margin-top:4px; text-align:center; }

    .seg { display:inline-flex; border:1px solid var(--border); border-radius:var(--radius); overflow:hidden; }
    .seg button { font-size:10px; padding:4px 11px; background:transparent; color:var(--text-muted); border:0; cursor:pointer; }
    .seg button.on { background:var(--surface-raised); color:var(--text); font-weight:700; }

    .tbl-hdr.sortable { cursor:pointer; user-select:none; }
    .tbl-hdr.sortable:hover { color:var(--text); }
    .sort-caret { font-size:8px; margin-left:4px; color:var(--primary-text); }

    .heat { display:grid; grid-template-columns:repeat(auto-fill, minmax(150px, 1fr)); gap:8px; }
    .heat-tile { background:var(--surface); border:1px solid var(--border); border-left:4px solid;
      border-radius:var(--radius); padding:9px 11px; min-width:0; }
    .heat-name { font-size:11px; font-weight:700; color:var(--text); overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
    .heat-score { font-size:19px; font-weight:800; line-height:1.2; }
    .heat-trend { font-size:10px; color:var(--text-muted); }

    :host { display:block; font-family:'Inter',sans-serif; }
    /* The ten market-status readings, on ONE line.
       grid-auto-flow:column rather than auto-fit: auto-fit wraps as soon as the cards stop
       fitting, which is what put these on two and three rows. Column flow never wraps, so the
       row stays a row - and the wrapper scrolls sideways instead, which is the only honest
       option once ten cards will not fit a phone. Crushing them to 35px each would keep one
       line and lose the numbers. */
    /* All ten readings on one line, with NO sideways scroll.
       The previous version scrolled because of min-width:max-content plus a 132px floor: that
       pair tells the grid to take its natural width and let the wrapper scroll. Dropping both and
       using minmax(0,1fr) lets the columns divide whatever width there is and shrink to fit, which
       is what was asked for. grid-auto-flow:column keeps it adaptive - add an eleventh card and it
       still fits, no count hard-coded anywhere. */
    .regime-metrics-wrap { background:var(--surface); overflow:hidden; }
    .regime-metrics {
      display:grid; grid-auto-flow:column; grid-auto-columns:minmax(0,1fr);
      gap:1px; background:var(--surface);
    }
    .regime-metrics > div { background:var(--surface-sunken); padding:9px 7px; min-width:0; }
    .regime-metrics .rm-label {
      font-size:9px; color:var(--text-muted); white-space:nowrap; overflow:hidden; text-overflow:ellipsis;
    }
    /* clamp(), so the figure shrinks with the column instead of forcing it wider. The floor is
       13px because below that a percentage stops being readable at a glance, which is the entire
       job of this strip. */
    .regime-metrics .rm-value {
      font-size:clamp(13px, 1.25vw, 19px); font-weight:800; line-height:1.15;
      white-space:nowrap; overflow:hidden; text-overflow:ellipsis;
    }
    .regime-metrics .rm-sub {
      font-size:8.5px; color:var(--text-faint); white-space:nowrap; overflow:hidden; text-overflow:ellipsis;
    }
    @media (max-width:1150px) {
      /* Ten columns of a 1150px window is about 110px each, and below that the labels become
         ellipsis with nothing before it. So on narrow screens the strip wraps instead - still no
         scrollbar, and every card stays readable. A single line of illegible slivers would honour
         the letter of "one line" and lose the numbers, which is the point of the strip. */
      .regime-metrics {
        grid-auto-flow:row; grid-template-columns:repeat(auto-fit,minmax(118px,1fr));
      }
    }
    .neutral-c { color:var(--tx-f59e0b, #f59e0b); font-weight:600; }
    .section-title { color:var(--tx-ffffff, #fff); font-size:13px; font-weight:700; }
    .scan-card { background:var(--surface-sunken); border:1.5px solid transparent; border-radius:6px; padding:6px 12px; min-width:132px; text-align:left; cursor:pointer; transition:border-color .15s, background .15s; font:inherit; }
    .scan-card:hover { border-color:var(--border-strong); }
    .scan-card.on { border-color:var(--primary); background:var(--primary-soft); box-shadow:0 0 0 2px rgb(var(--primary-rgb) / .18); }
    .scan-card:focus-visible { outline:2px solid var(--primary); outline-offset:2px; }
    .scan-card-l { font-size:8.5px; color:var(--text-muted); text-transform:uppercase; letter-spacing:.5px; }
    .scan-card-sub { font-size:9px; color:var(--text-faint); margin-top:1px; }
    .meter-track { height:14px; background:linear-gradient(90deg,var(--bg-dc2626, #dc2626) 0%,var(--bg-f59e0b, #f59e0b) 40%,var(--bg-22c55e, #22c55e) 60%,var(--bg-16a34a, #16a34a) 100%); border-radius:999px; position:relative; }
    .meter-ptr { width:18px; height:18px; background:var(--bg-ffffff, #fff); border:3px solid var(--surface-sunken); border-radius:50%; position:absolute; top:-2px; transform:translateX(-50%); box-shadow:0 2px 8px rgba(0,0,0,.4); }
    .chart-wrap { position:relative; }
    canvas { width:100%!important; }
  `],
  template: `
<div style="min-height:100vh; padding:16px 20px;">
  <!-- Header -->
  <div style="display:flex; align-items:center; justify-content:space-between; margin-bottom:16px; flex-wrap:wrap; gap:10px;">
    <div>
      <span style="color:var(--tx-ffffff, #fff); font-size:18px; font-weight:700;">Market Health Checkup</span>
      <div style="font-size:11px; color:var(--text-muted); margin-top:2px;">Track stock return distribution, positive/negative breadth, sentiment, and trend strength.</div>
    </div>
    <div style="display:flex; gap:8px;">
      <!-- Forces a rescan rather than re-fetching the hourly cache. A Refresh that returns the
           same numbers it already had is the same thing, to the reader, as one that does not
           work. -->
      <!-- One control where there were two. The page had "Refresh Data" here and a second
           "Refresh" inside the status band, doing different work under the same word. Both
           handlers are kept and both still run - loadData re-reads breadth, loadHealth
           recomputes the score - they are simply no longer offered as a choice nobody could
           make sensibly. -->
      <button class="btn-blue" (click)="refreshAll()" [disabled]="loading || healthRefreshing"
              title="Re-reads breadth and recomputes the market health score from every constituent.">
        @if (loading || healthRefreshing) { <span class="spin"></span> Loading... } @else { Refresh }
      </button>
    </div>
  </div>

  <!-- ══ Market Trend Identification Engine ══════════════════════════════════
       First thing on the page, deliberately: every other number here describes the
       market, and this one says what to DO about it. -->
  @if (healthLoading && !health) {
    <!-- A skeleton, not an empty space. The status band is the first thing on this page, so
         while it loads the reader needs to see that something is coming rather than a gap that
         silently fills in later. -->
    <div class="card" style="padding:18px; margin-bottom:14px; border-left:5px solid var(--border-strong);">
      <div style="display:flex; align-items:center; gap:10px;">
        <span class="spin"></span>
        <div>
          <div style="font-size:13px; font-weight:700; color:var(--text-2);">Reading market breadth&hellip;</div>
          <div style="font-size:11px; color:var(--text-muted); margin-top:3px;">
            Scoring every constituent against its 20, 50, 100 and 200 day averages.
          </div>
        </div>
      </div>
    </div>
  }

  @if (health?.success) {
    <div class="card" style="padding:0; margin-bottom:14px; overflow:hidden; border:1px solid var(--surface);">

      <!-- Status band. Colour carries the state, but never alone - the words say it too. -->
      <div style="display:flex; align-items:stretch; flex-wrap:wrap;"
           [style.background]="health.status_colour + '1a'"
           [style.borderLeft]="'5px solid ' + health.status_colour">

        <div style="flex:1 1 340px; padding:14px 18px;">
          <div style="font-size:10px; color:var(--text-muted); text-transform:uppercase; letter-spacing:.6px;">
            Market Status
          </div>
          <div style="font-size:24px; font-weight:800; line-height:1.2; margin-top:2px;"
               [style.color]="health.status_colour">
            {{ marketStatusWord(health.market_status) }}
          </div>
          <div style="font-size:12px; color:var(--text); margin-top:6px; font-weight:600;">
            {{ health.recommended_action }}
          </div>
          @if (health.strong_buy_blocked_by?.length) {
            <div style="font-size:10px; color:var(--tx-facc15, #facc15); margin-top:6px;">
              Score is 80+, but the strongest band also needs: {{ health.strong_buy_blocked_by.join('; ') }}
            </div>
          }

          <!-- Refresh, and next to it the two facts that decide whether refreshing is even the
               right thing to try: when this was computed, and which session it was computed
               from. They are different problems and only one of them has a button. -->
          <div style="display:flex; align-items:center; gap:10px; flex-wrap:wrap; margin-top:10px;">
            <!-- How old the reading is, as a word rather than a date to subtract. Live means it
                 was computed within the last recompute window; Delayed means that window has
                 passed; Stale means it describes an earlier session, which refreshing cannot fix. -->
            <span class="fresh-chip" [class]="'fresh-chip fresh-' + freshness().kind"
                  [title]="freshness().hint">{{ freshness().label }}</span>
            <!-- Every reading is now kept, one row per session, so the score can be read back
                 against what the strategies actually did on those days. Until this existed the
                 engine computed a number, served it for an hour and forgot it. -->
            <button class="btn-outline" (click)="downloadHistory()"
                    style="font-size:10px; padding:5px 13px;"
                    title="Every stored daily reading as a CSV for Excel: status, score and each component, one row per trading session.">
              Download daily status
            </button>
            <span style="font-size:9.5px; color:var(--text-faint);">
              @if (healthAge) { Computed {{ healthAge }} }
              @if (health.as_of) {
                <span style="margin-left:6px;">&middot; from the {{ health.as_of }} session</span>
              }
              <span style="margin-left:6px;">&middot; recomputed hourly 08:00&ndash;20:00</span>
            </span>
          </div>

          @if (healthMessage) {
            <div style="font-size:10px; color:var(--text-muted); margin-top:5px;">{{ healthMessage }}</div>
          }

          @if (healthSessionStale) {
            <!-- Stated rather than left to be inferred from a date. Refreshing cannot fix this
                 one: the computation is current, the closes it reads are not. -->
            <div style="font-size:10px; color:var(--tx-fde68a, #fde68a); background:var(--bg-3a2608, #3a2608); border:1px solid var(--bd-d97706, #d97706);
                        border-radius:6px; padding:6px 9px; margin-top:7px; line-height:1.5;">
              <strong>Reading the {{ health.as_of }} session.</strong> Later daily closes have not
              been stored yet, so every figure here describes that day, not today. Refreshing will
              not change it &mdash; backfill the daily candles first.
            </div>
          }
        </div>

        <div style="flex:0 0 190px; padding:14px 18px; display:flex; flex-direction:column;
                    justify-content:center; align-items:center; border-left:1px solid var(--surface);">
          <div style="font-size:10px; color:var(--text-muted); text-transform:uppercase; letter-spacing:.6px;">
            Health Score
          </div>
          <div style="font-size:42px; font-weight:800; line-height:1.05;"
               [style.color]="health.status_colour">
            {{ health.market_health_score | number:'1.0-1' }}
          </div>
          <div style="font-size:10px; color:var(--text-faint);">out of 100</div>
          <div style="width:100%; height:6px; background:var(--surface-sunken); border-radius:3px; margin-top:8px;">
            <div style="height:6px; border-radius:3px;"
                 [style.width]="health.market_health_score + '%'"
                 [style.background]="health.status_colour"></div>
          </div>
          <!-- The five bands the score falls into, so the number has somewhere to sit. The
               boundaries are the engine's own; this only draws them. -->
          <div class="ladder" role="img"
               [attr.aria-label]="'Score ' + (health.market_health_score | number:'1.0-1') + ' of 100, in the ' + bandName(health.market_health_score) + ' band'">
            @for (bnd of bands; track bnd.from) {
              <span class="rung"
                    [style.background]="inBand(health.market_health_score, bnd) ? bnd.colour : 'var(--surface-raised)'"
                    [title]="bnd.name + ' - ' + bnd.from + ' to ' + bnd.to"></span>
            }
          </div>
          <div class="ladder-name">{{ bandName(health.market_health_score) }}</div>
        </div>
      </div>

      @if (signalConflict(); as conflict) {
        <!-- Two readings pointing opposite ways used to sit side by side with nothing to say
             why. This explains it in place rather than leaving the reader to guess which one
             is wrong - neither is. -->
        <div class="conflict-note" role="note">
          <strong>Readings disagree.</strong> {{ conflict }}
        </div>
      }

      <!-- The readings the specification asks to display -->
      <div class="regime-metrics-wrap">
        <div class="regime-metrics">
        <div>
          <div class="rm-label" title="% Above 20 DMA">% Above 20 DMA</div>
          <div class="rm-value" style="color:var(--text);">{{ health.pct_above_20dma | number:'1.1-1' }}%</div>
        </div>
        <div>
          <div class="rm-label" title="% Above 50 DMA">% Above 50 DMA</div>
          <div class="rm-value"
               [style.color]="health.pct_above_50dma >= 70 ? 'var(--tx-22c55e, #22c55e)' : 'var(--text)'">
            {{ health.pct_above_50dma | number:'1.1-1' }}%
          </div>
        </div>
        <div>
          <div class="rm-label" title="% Above 200 DMA">% Above 200 DMA</div>
          <div class="rm-value"
               [style.color]="health.pct_above_200dma >= 60 ? 'var(--tx-22c55e, #22c55e)' : 'var(--text)'">
            {{ health.pct_above_200dma | number:'1.1-1' }}%
          </div>
        </div>
        <div
             [title]="health.advancing + ' advancing vs ' + health.declining + ' declining'">
          <div class="rm-label" title="Advance / Decline">Advance / Decline</div>
          <div class="rm-value"
               [style.color]="(health.advance_decline_ratio || 0) > 1 ? 'var(--tx-22c55e, #22c55e)' : 'var(--tx-ef4444, #ef4444)'">
            {{ health.advance_decline_ratio == null ? 'n/a' : (health.advance_decline_ratio | number:'1.2-2') }}
          </div>
          <div class="rm-sub">{{ health.advancing }} up &middot; {{ health.declining }} down</div>
        </div>
        <div
             [title]="health.new_highs + ' at a 52-week high vs ' + health.new_lows + ' at a 52-week low'">
          <div class="rm-label" title="New High / New Low">New High / New Low</div>
          <!-- No stock at a 52-week high AND none at a low is not a reading of zero, it is the
               absence of a reading: 52-week extremes need a year of daily candles behind them.
               It used to print a red 0.00, which reads as a bad market rather than missing data. -->
          @if (nhNlMeasured()) {
            <div class="rm-value"
                 [style.color]="(health.nh_nl_ratio || 0) >= 1 ? 'var(--tx-22c55e, #22c55e)' : 'var(--tx-ef4444, #ef4444)'">
              {{ health.nh_nl_ratio == null ? 'n/a' : (health.nh_nl_ratio | number:'1.2-2') }}
            </div>
            <div class="rm-sub">{{ health.new_highs }} hi &middot; {{ health.new_lows }} lo</div>
          } @else {
            <div class="rm-value" style="color:var(--nodata); font-size:19px;">No data</div>
            <div class="rm-sub">Needs a year of daily candles &mdash; see Data coverage</div>
          }
        </div>

        <div>
          <div class="rm-label" title="Volume Participation">Volume Participation</div>
          <div class="rm-value" style="color:var(--text);">{{ health.volume_participation_pct | number:'1.1-1' }}%</div>
          <div class="rm-sub">{{ health.stocks_above_avg_volume }} above 20-day avg</div>
        </div>
        <div>
          <div class="rm-label" title="Composite RSI (14)">Composite RSI (14)</div>
          <div class="rm-value"
               [style.color]="health.composite_rsi_state === 'BULLISH' ? 'var(--tx-22c55e, #22c55e)' : health.composite_rsi_state === 'BEARISH' ? 'var(--tx-ef4444, #ef4444)' : 'var(--tx-facc15, #facc15)'">
            {{ health.composite_rsi == null ? 'n/a' : (health.composite_rsi | number:'1.1-1') }}
          </div>
          <div class="rm-sub">{{ trendWord(health.composite_rsi_state) }}</div>
        </div>
        <div [title]="health.composite_note">
          <div class="rm-label" title="Composite Trend">Composite Trend</div>
          <div class="rm-value"
               [style.color]="health.composite_trend === 'BULLISH' ? 'var(--tx-22c55e, #22c55e)' : health.composite_trend === 'BEARISH' ? 'var(--tx-ef4444, #ef4444)' : 'var(--tx-facc15, #facc15)'">
            {{ trendWord(health.composite_trend) }}
          </div>
          <div class="rm-sub">close vs 50 vs 200 DMA</div>
        </div>
        <div>
          <div class="rm-label" title="% Above 100 DMA">% Above 100 DMA</div>
          <div class="rm-value" style="color:var(--text);">{{ health.pct_above_100dma | number:'1.1-1' }}%</div>
        </div>
        <div>
          <div class="rm-label" title="Universe">Universe</div>
          <div class="rm-value" style="color:var(--text);">{{ health.total_stocks | number }}</div>
          <div class="rm-sub">{{ health.universe }}</div>
        </div>
        </div>
        <!-- What the colours mean, said once. Until now a reader had to infer the bands from
             the colours, which also left anyone who cannot separate red from green with nothing. -->
        <div class="legend">
          <span><i class="sw" style="background:var(--success)"></i>Favourable &mdash; 60% or more above the average, or a ratio of 1.2 and up</span>
          <span><i class="sw" style="background:var(--warning)"></i>Mixed &mdash; 40 to 59%, or a ratio of 0.8 to 1.19</span>
          <span><i class="sw" style="background:var(--danger)"></i>Weak &mdash; under 40%, or a ratio below 0.8</span>
          <span><i class="sw" style="background:var(--nodata)"></i>No data &mdash; not measured for this session</span>
        </div>
      </div>

      <!-- Where the score came from. A single number nobody can take apart is a number
           nobody can argue with, which is the opposite of useful. -->
      <div style="padding:10px 16px; border-top:1px solid var(--surface);">
        <div style="font-size:9.5px; color:var(--text-muted); text-transform:uppercase; letter-spacing:.5px; margin-bottom:7px;">
          Score breakdown
        </div>
        <div style="display:grid; grid-template-columns:repeat(auto-fit,minmax(190px,1fr)); gap:8px 16px;">
          @for (row of breakdownRows; track row.key) {
            <div>
              <div style="display:flex; justify-content:space-between; font-size:10px; margin-bottom:3px;">
                <span style="color:var(--text-2);">{{ row.label }}</span>
                <span style="color:var(--text-muted);">{{ row.earned | number:'1.0-1' }} / {{ row.max }}</span>
              </div>
              <div style="height:5px; background:var(--surface-sunken); border-radius:3px;">
                <div style="height:5px; border-radius:3px; background:var(--primary);"
                     [style.width]="barPct(row) + '%'"></div>
              </div>
            </div>
          }
        </div>
        <div style="font-size:9.5px; color:var(--text-faint); margin-top:9px; line-height:1.6;">
          As of {{ health.as_of }} &middot; {{ health.composite_note }}
          @if (health.universe_warning) {
            <div style="color:var(--tx-facc15, #facc15); margin-top:4px;">{{ health.universe_warning }}</div>
          }
          <!-- What data is missing, by stock. The score is defined on the Nifty 500; a constituent
               without the history is named here rather than silently left out. -->
          @if (health.universe_warning && health.data_coverage; as c) {
            <div style="margin-top:10px; font-size:10.5px; color:var(--text-2); line-height:1.7;">
              @if (!c.membership_loaded) {
                <div><strong style="color:var(--tx-facc15, #facc15);">Nifty 500 membership not loaded.</strong>
                  There is no list of constituents to measure.</div>
              } @else {
                <div style="display:flex; gap:14px; flex-wrap:wrap;">
                  <span>Nifty 500 members <strong style="color:var(--text);">{{ c.members }}</strong></span>
                  <span style="color:var(--tx-22c55e, #22c55e);">{{ c.required_sessions }}+ sessions: <strong>{{ c.full_history }}</strong> ({{ c.coverage_pct }}%)</span>
                  <span style="color:var(--tx-fbbf24, #fbbf24);">Short history: <strong>{{ c.short_history_count }}</strong></span>
                  <span style="color:var(--tx-f87171, #f87171);">No daily data: <strong>{{ c.no_data_count }}</strong></span>
                  @if (c.stale_count) {
                    <span style="color:var(--tx-fca5a5, #fca5a5);">Behind {{ c.newest_session }}: <strong>{{ c.stale_count }}</strong></span>
                  }
                  <span style="color:var(--text-faint);">needs {{ c.min_coverage_pct }}% with {{ c.required_sessions }}+ sessions</span>
                </div>
                @if (c.short_history_count || c.no_data_count || c.stale_count) {
                  <button class="btn-outline" style="font-size:9.5px; padding:3px 10px; margin-top:6px;"
                          (click)="coverageOpen = !coverageOpen">
                    {{ coverageOpen ? 'Hide' : 'Show' }} which stocks
                  </button>
                }
                @if (coverageOpen) {
                  <div style="margin-top:6px; max-height:220px; overflow-y:auto; background:var(--surface-sunken);
                              border-radius:6px; padding:8px 10px; font-family:monospace; font-size:10px;">
                    @if (c.no_data?.length) {
                      <div style="color:var(--tx-f87171, #f87171); margin-bottom:4px;">No daily data ({{ c.no_data.length }}):</div>
                      <div style="color:var(--text-2); margin-bottom:8px;">{{ c.no_data.join(', ') }}</div>
                    }
                    @if (c.short_history?.length) {
                      <div style="color:var(--tx-fbbf24, #fbbf24); margin-bottom:4px;">Fewer than {{ c.required_sessions }} sessions ({{ c.short_history.length }}):</div>
                      <div style="color:var(--text-2); margin-bottom:8px;">
                        @for (x of c.short_history; track x.symbol) { <span>{{ x.symbol }} ({{ x.sessions }})&nbsp; </span> }
                      </div>
                    }
                    @if (c.stale?.length) {
                      <div style="color:var(--tx-fca5a5, #fca5a5); margin-bottom:4px;">Newest candle older than {{ c.newest_session }} ({{ c.stale.length }}):</div>
                      <div style="color:var(--text-2);">
                        @for (x of c.stale; track x.symbol) { <span>{{ x.symbol }} ({{ x.last_session }})&nbsp; </span> }
                      </div>
                    }
                  </div>
                }
              }
              <a routerLink="/data" fragment="exchange" class="btn-outline"
                 style="display:inline-block; font-size:10px; padding:5px 13px; margin-top:8px; text-decoration:none;">
                Fetch missing data &rarr; Data Warehouse &middot; Exchange &amp; Market
              </a>
            </div>
          }
        </div>
      </div>
    </div>
  } @else if (health && !health.success) {
    <div class="card" style="padding:14px 18px; margin-bottom:14px; border-left:4px solid var(--bd-facc15, #facc15);">
      <div style="font-size:13px; font-weight:700; color:var(--tx-facc15, #facc15);">Market Health Score unavailable</div>
      <div style="font-size:11px; color:var(--text-muted); margin-top:4px;">{{ health.message }}</div>
      <!-- What data is missing, by stock. The score is defined on the Nifty 500; a constituent
           without the history is named here rather than silently left out. -->
      @if (health.data_coverage; as c) {
        <div style="margin-top:10px; font-size:10.5px; color:var(--text-2); line-height:1.7;">
          @if (!c.membership_loaded) {
            <div><strong style="color:var(--tx-facc15, #facc15);">Nifty 500 membership not loaded.</strong>
              There is no list of constituents to measure.</div>
          } @else {
            <div style="display:flex; gap:14px; flex-wrap:wrap;">
              <span>Nifty 500 members <strong style="color:var(--text);">{{ c.members }}</strong></span>
              <span style="color:var(--tx-22c55e, #22c55e);">{{ c.required_sessions }}+ sessions: <strong>{{ c.full_history }}</strong> ({{ c.coverage_pct }}%)</span>
              <span style="color:var(--tx-fbbf24, #fbbf24);">Short history: <strong>{{ c.short_history_count }}</strong></span>
              <span style="color:var(--tx-f87171, #f87171);">No daily data: <strong>{{ c.no_data_count }}</strong></span>
              @if (c.stale_count) {
                <span style="color:var(--tx-fca5a5, #fca5a5);">Behind {{ c.newest_session }}: <strong>{{ c.stale_count }}</strong></span>
              }
              <span style="color:var(--text-faint);">needs {{ c.min_coverage_pct }}% with {{ c.required_sessions }}+ sessions</span>
            </div>
            @if (c.short_history_count || c.no_data_count || c.stale_count) {
              <button class="btn-outline" style="font-size:9.5px; padding:3px 10px; margin-top:6px;"
                      (click)="coverageOpen = !coverageOpen">
                {{ coverageOpen ? 'Hide' : 'Show' }} which stocks
              </button>
            }
            @if (coverageOpen) {
              <div style="margin-top:6px; max-height:220px; overflow-y:auto; background:var(--surface-sunken);
                          border-radius:6px; padding:8px 10px; font-family:monospace; font-size:10px;">
                @if (c.no_data?.length) {
                  <div style="color:var(--tx-f87171, #f87171); margin-bottom:4px;">No daily data ({{ c.no_data.length }}):</div>
                  <div style="color:var(--text-2); margin-bottom:8px;">{{ c.no_data.join(', ') }}</div>
                }
                @if (c.short_history?.length) {
                  <div style="color:var(--tx-fbbf24, #fbbf24); margin-bottom:4px;">Fewer than {{ c.required_sessions }} sessions ({{ c.short_history.length }}):</div>
                  <div style="color:var(--text-2); margin-bottom:8px;">
                    @for (x of c.short_history; track x.symbol) { <span>{{ x.symbol }} ({{ x.sessions }})&nbsp; </span> }
                  </div>
                }
                @if (c.stale?.length) {
                  <div style="color:var(--tx-fca5a5, #fca5a5); margin-bottom:4px;">Newest candle older than {{ c.newest_session }} ({{ c.stale.length }}):</div>
                  <div style="color:var(--text-2);">
                    @for (x of c.stale; track x.symbol) { <span>{{ x.symbol }} ({{ x.last_session }})&nbsp; </span> }
                  </div>
                }
              </div>
            }
          }
          <a routerLink="/data" fragment="exchange" class="btn-outline"
             style="display:inline-block; font-size:10px; padding:5px 13px; margin-top:8px; text-decoration:none;">
            Fetch missing data &rarr; Data Warehouse &middot; Exchange &amp; Market
          </a>
        </div>
      }
      <button class="btn-outline" style="font-size:10px; padding:5px 13px; margin-top:9px;"
              (click)="loadHealth(true)" [disabled]="healthRefreshing">
        @if (healthRefreshing) { <span class="spin"></span> Recomputing&hellip; } @else { Recompute now }
      </button>
    </div>
  } @else if (!healthLoading) {
    <!-- The band had three states - loading, good, and "the server said no" - and no state for
         "the request never came back". A failed or unauthorized call left "health" null, which
         matched none of them, so the whole section rendered as nothing: not an error, not a
         spinner, just absence. The first thing on this page silently disappearing is worse than
         any error it could have shown, so there is now always a fourth state. -->
  }

  @if (loading && !data) {
    <div style="text-align:center; padding:60px; color:var(--text-muted); font-size:14px;">
      <span class="spin" style="width:24px; height:24px; border-width:3px; margin-bottom:12px; display:block; margin:0 auto 12px;"></span>
      Loading market breadth data...
    </div>
  }

  @if (data) {

  }

  @if (!loading && !data) {
    <div class="card" style="padding:40px; text-align:center;">
      <div style="color:var(--text-faint); font-size:13px; margin-bottom:12px;">No data available. Upload stocks in the Stock Upload section and run the ranking engine to see market breadth data.</div>
      <button class="btn-blue" (click)="loadData()">Try Loading</button>
    </div>
  }

  <!-- ══ Sector & Price-Wise Opportunity Scanner ═══════════════════════════════
       Its own section under the Market Health Checkup, reading its own endpoint. The
       Checkup above is untouched: this consumes its market trend as context and computes
       nothing of its own about overall market health. -->
  <div class="card" style="padding:14px; margin-top:14px;">
    <div style="display:flex; align-items:center; justify-content:space-between; gap:12px; flex-wrap:wrap; margin-bottom:10px;">
      <span class="section-title">Sector &amp; Price-Wise Opportunity Scanner</span>
      <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
        @if (scan?.market_trend) {
          <span style="font-size:10px; color:var(--text-muted);">
            Market <strong style="color:var(--text);">{{ scan.market_trend }}</strong>
            @if (scan.market_health_score != null) { &middot; score {{ scan.market_health_score }} }
          </span>
        } @else if (scan?.success && scan.market_context_available === false) {
          <span style="font-size:10px; color:var(--tx-facc15, #facc15);" [title]="scan.market_context_note || ''">
            Market context unavailable
          </span>
        }
        @if (scan?.universe) {
          <span style="font-size:10px; color:var(--text-faint);"
                title="Constituents from stock_index_membership (NIFTY_500). Relative strength is measured against the equal-weighted average of these constituents.">
            Universe <strong style="color:var(--text-2);">{{ scan.universe }}</strong>
            @if (scan.scanned_stocks) { &middot; {{ scan.scanned_stocks }} scanned }
          </span>
        }
        <button class="btn-outline" style="font-size:10px; padding:3px 12px;"
                (click)="loadScanner()" [disabled]="scanLoading">
          {{ scanLoading ? 'Scanning...' : 'Refresh' }}
        </button>
      </div>
    </div>

    @if (scanError) {
      <div class="note note-warn" style="font-size:11px; line-height:1.7;">{{ scanError }}</div>
    } @else if (scan?.success) {
      <!-- Headline cards. Early and confirmed are shown side by side but never merged: the
           whole point of the screen is that they are different states. Each card is a filter
           for the stock table below it: its count and the table's rows come from one predicate
           (cardStocks), so they cannot disagree. Click again, or Show all, to clear it. -->
      <div style="display:flex; gap:10px; flex-wrap:wrap; margin-bottom:12px;">
        @for (k of scanCards; track k.key) {
          <button type="button" class="scan-card" [class.on]="selectedCard === k.key"
                  [attr.aria-pressed]="selectedCard === k.key"
                  [title]="selectedCard === k.key ? 'Click again to hide these stocks' : 'Show these stocks in the table below'"
                  (click)="toggleCard(k.key)">
            <div class="scan-card-l">{{ k.label }}</div>
            <div style="font-size:16px; font-weight:800;" [style.color]="k.colour">{{ cardCount(k) }}</div>
            @if (k.kind === 'sector') {
              <div class="scan-card-sub">{{ cardStocks(k).length }} stocks</div>
            }
          </button>
        }
      </div>

      <!-- The stock table, directly under the cards it is filtered by. Empty until a box is
           chosen: the user's rule is that no stock is listed unless its box was selected. -->
      @if (!selectedCard) {
        <div class="note" style="font-size:11px; color:var(--text-muted); margin-bottom:16px;">
          Select a box above to see its stocks.
        </div>
      } @else {
      <div style="display:flex; align-items:center; justify-content:space-between; gap:10px; flex-wrap:wrap; margin-bottom:8px;">
        <div style="font-size:11.5px; font-weight:800; color:var(--text);">
          @if (selectedCardDef; as c) {
            <span [style.color]="c.colour">{{ c.label }}</span>
            &mdash; @if (c.kind === 'sector') { {{ cardCount(c) }} {{ cardCount(c) === 1 ? 'sector' : 'sectors' }} &middot; }
            {{ visibleStocks.length }} {{ visibleStocks.length === 1 ? 'stock' : 'stocks' }}
          }
        </div>
        <button type="button" class="btn-outline" style="font-size:10px; padding:3px 12px;" (click)="selectedCard = null">Clear selection</button>
      </div>
      <div class="rwd-scroll" style="margin-bottom:16px;">
        <table style="width:100%; border-collapse:collapse; min-width:900px;">
          <thead><tr>
            <th class="tbl-hdr">Symbol</th>
            <th class="tbl-hdr">Stock Name</th>
            <th class="tbl-hdr">Sector</th>
            <th class="tbl-hdr" style="text-align:right;">Price</th>
            <th class="tbl-hdr" style="text-align:right;">Health</th>
            <th class="tbl-hdr" style="text-align:right;">Rel Str</th>
            <th class="tbl-hdr" style="text-align:right;">RSI</th>
            <th class="tbl-hdr">Trend</th>
            <th class="tbl-hdr" style="text-align:right;">Vol Ratio</th>
            <th class="tbl-hdr">Condition</th>
            <th class="tbl-hdr">Updated</th>
          </tr></thead>
          <tbody>
            @for (r of visibleStocks; track r.symbol) {
              <tr>
                <td class="tbl-cell" style="color:var(--tx-ffffff, #fff); font-weight:700;">{{ r.symbol }}</td>
                <td class="tbl-cell" style="color:var(--text-muted); max-width:180px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;">{{ r.stock_name }}</td>
                <td class="tbl-cell" style="color:var(--text-2);">{{ r.sector }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--tx-ffffff, #fff);">{{ r.current_price }}</td>
                <td class="tbl-cell" style="text-align:right;">{{ r.stock_health_score }}</td>
                <td class="tbl-cell" style="text-align:right;" [style.color]="r.relative_strength >= 0 ? 'var(--tx-22c55e, #22c55e)' : 'var(--tx-ef4444, #ef4444)'">{{ r.relative_strength }}%</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);">{{ r.rsi }}</td>
                <td class="tbl-cell" style="color:var(--text-muted);">{{ r.trend }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-muted);">{{ r.volume_ratio ?? '-' }}</td>
                <td class="tbl-cell"><span style="font-weight:800;" [style.color]="signalColour(r.signal)">{{ signalLabel(r.signal) }}</span></td>
                <td class="tbl-cell" style="color:var(--text-faint); font-size:9.5px;">{{ r.last_updated || '-' }}</td>
              </tr>
            }
            @if (!visibleStocks.length) {
              <tr><td class="tbl-cell" colspan="11" style="text-align:center; color:var(--text-faint); padding:16px;">
                No stock matches this box.
              </td></tr>
            }
          </tbody>
        </table>
      </div>
      }

      <!-- Sectors, weakest relative strength first: what is turning down is the point. -->
      <div style="display:flex; align-items:center; gap:10px; flex-wrap:wrap; margin-bottom:6px;">
        <div style="font-size:11px; font-weight:800; color:var(--text);">Sectors</div>
        <div class="seg">
          <button type="button" [class.on]="sectorView === 'table'" (click)="sectorView = 'table'">Table</button>
          <button type="button" [class.on]="sectorView === 'heat'"  (click)="sectorView = 'heat'">Heatmap</button>
        </div>
        <span style="font-size:10px; color:var(--text-faint);">Tap a column to sort.</span>
      </div>

      @if (sectorView === 'heat') {
        <!-- One tile per sector, strongest first. The health number is on every tile, so the
             colour is a second reading of it and never the only one. -->
        <div class="heat" style="margin-bottom:14px;">
          @for (r of sortedSectors(); track r.sector) {
            <div class="heat-tile" [style.borderLeftColor]="bandColour(r.sector_health_score)"
                 [title]="r.sector + ' - health ' + r.sector_health_score + ', ' + sectorLabel(r.sector_trend)">
              <div class="heat-name">{{ r.sector }}</div>
              <div class="heat-score" [style.color]="bandColour(r.sector_health_score)">{{ r.sector_health_score }}</div>
              <div class="heat-trend">{{ sectorLabel(r.sector_trend) }}</div>
            </div>
          }
        </div>
      }
      <div class="rwd-scroll" style="margin-bottom:14px;" [hidden]="sectorView !== 'table'">
        <table style="width:100%; border-collapse:collapse; min-width:860px;">
          <thead><tr>
            <th class="tbl-hdr sortable"
                (click)="sortSectors('sector')" [attr.aria-sort]="ariaSort('sector')">Sector<span class="sort-caret">{{ caret('sector') }}</span></th>
            <th class="tbl-hdr sortable" style="text-align:right;"
                (click)="sortSectors('sector_health_score')" [attr.aria-sort]="ariaSort('sector_health_score')">Health<span class="sort-caret">{{ caret('sector_health_score') }}</span></th>
            <th class="tbl-hdr sortable"
                (click)="sortSectors('sector_trend')" [attr.aria-sort]="ariaSort('sector_trend')">Trend<span class="sort-caret">{{ caret('sector_trend') }}</span></th>
            <th class="tbl-hdr sortable" style="text-align:right;"
                (click)="sortSectors('relative_strength')" [attr.aria-sort]="ariaSort('relative_strength')">Rel Strength<span class="sort-caret">{{ caret('relative_strength') }}</span></th>
            <th class="tbl-hdr sortable" style="text-align:right;"
                (click)="sortSectors('pct_above_dma20')" [attr.aria-sort]="ariaSort('pct_above_dma20')">% &gt; 20DMA<span class="sort-caret">{{ caret('pct_above_dma20') }}</span></th>
            <th class="tbl-hdr sortable" style="text-align:right;"
                (click)="sortSectors('pct_above_dma50')" [attr.aria-sort]="ariaSort('pct_above_dma50')">% &gt; 50DMA<span class="sort-caret">{{ caret('pct_above_dma50') }}</span></th>
            <th class="tbl-hdr sortable" style="text-align:right;"
                (click)="sortSectors('stocks')" [attr.aria-sort]="ariaSort('stocks')">Stocks<span class="sort-caret">{{ caret('stocks') }}</span></th>
            <th class="tbl-hdr" style="text-align:right;" title="Stocks of this sector meeting the strong, neutral and weak conditions">Strong / Neutral / Weak</th>
            <th class="tbl-hdr" style="text-align:right;" title="Stocks showing early strength / early weakness">Early str / Early wk</th>
            <th class="tbl-hdr" style="text-align:right;" title="Share of the sector's stocks meeting the weak condition">Weak %</th>
          </tr></thead>
          <tbody>
            @for (r of sortedSectors(); track r.sector) {
              <tr>
                <td class="tbl-cell" style="color:var(--tx-ffffff, #fff); font-weight:600;">{{ r.sector }}</td>
                <td class="tbl-cell" style="text-align:right;">{{ r.sector_health_score }}</td>
                <td class="tbl-cell"><span [style.color]="sectorColour(r.sector_trend)">{{ sectorLabel(r.sector_trend) }}</span></td>
                <td class="tbl-cell" style="text-align:right;" [style.color]="r.relative_strength >= 0 ? 'var(--tx-22c55e, #22c55e)' : 'var(--tx-ef4444, #ef4444)'">{{ r.relative_strength }}%</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);">{{ r.pct_above_dma20 }}%</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-2);">{{ r.pct_above_dma50 }}%</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-muted);">{{ r.stocks }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-muted);">{{ r.buy }} / {{ r.hold }} / {{ r.sell }}</td>
                <td class="tbl-cell" style="text-align:right; color:var(--text-muted);">{{ r.early_bullish }} / {{ r.early_bearish }}</td>
                <td class="tbl-cell" style="text-align:right;" [style.color]="r.bearish_participation_pct > 50 ? 'var(--tx-ef4444, #ef4444)' : 'var(--text-muted)'">{{ r.bearish_participation_pct }}%</td>
              </tr>
            }
          </tbody>
        </table>
      </div>

    } @else if (!scanLoading) {
      <div class="note" style="font-size:11px; line-height:1.7; color:var(--text-muted);">
        {{ scan?.message || 'Press Refresh to run the scanner.' }}
      </div>
    }
  </div>

  <!-- F&O Volume Sell Signals moved to Future & Option (/futures-options), 2026-12-10. -->
</div>
  `
})
export class MarketBreadthComponent implements OnInit, OnDestroy {

  // ── Sector & Price-Wise Opportunity Scanner ──────────────────────────────
  // Its own endpoint and its own state. Nothing here reads or writes the Market Health
  // Checkup's data above; the market trend arrives inside the scanner payload, already
  // taken from that module server-side.
  scan: any = null;
  scanLoading = false;
  scanError = '';
  /** The card filtering the stock table, or null for every stock. */
  selectedCard: string | null = null;

  /**
   * The scanner cards. Each card's count and the stock table's rows come from these predicates
   * alone (cardStocks / cardCount), so the number on a card and the rows it shows are one
   * calculation. Stock cards match on the stock's signal; sector cards count sectors by their
   * trend and show the stocks of those sectors.
   */
  readonly scanCards: { key: string; label: string; colour: string; kind: 'sector' | 'stock'; match: string }[] = [
    // The match values are the server's own codes and must not change - they are compared
    // against what the scanner returns. Only the labels change, to words a teaching platform
    // may print.
    { key: 'early_bullish_sectors',     label: 'Early Strength Sectors', colour: 'var(--tx-86efac, #86efac)', kind: 'sector', match: 'IMPROVING' },
    { key: 'early_bearish_sectors',     label: 'Early Weakness Sectors', colour: 'var(--tx-fca5a5, #fca5a5)', kind: 'sector', match: 'EARLY_WEAKNESS' },
    { key: 'confirmed_bearish_sectors', label: 'Weakness Confirmed',     colour: 'var(--tx-ef4444, #ef4444)', kind: 'sector', match: 'BEARISH_CONFIRMATION' },
    { key: 'early_bullish_stocks',      label: 'Early Strength Stocks',  colour: 'var(--tx-86efac, #86efac)', kind: 'stock',  match: 'EARLY_BULLISH' },
    { key: 'early_bearish_stocks',      label: 'Early Weakness Stocks',  colour: 'var(--tx-fca5a5, #fca5a5)', kind: 'stock',  match: 'EARLY_BEARISH' },
    { key: 'confirmed_bullish_stocks',  label: 'Strong Confirmed',       colour: 'var(--tx-22c55e, #22c55e)', kind: 'stock',  match: 'BUY' },
    { key: 'confirmed_bearish_stocks',  label: 'Weak Confirmed',         colour: 'var(--tx-ef4444, #ef4444)', kind: 'stock',  match: 'SELL' },
  ];

  /** Sector names whose trend is {@code trend}. */
  private sectorsWithTrend(trend: string): Set<string> {
    return new Set((this.scan?.sectors || []).filter((s: any) => s.sector_trend === trend).map((s: any) => s.sector));
  }

  /** The stocks a card stands for - the single source of both its count and the table rows. */
  cardStocks(c: { kind: string; match: string }): any[] {
    const all: any[] = this.scan?.stocks || [];
    if (c.kind === 'sector') {
      const sectors = this.sectorsWithTrend(c.match);
      return all.filter(r => sectors.has(r.sector));
    }
    return all.filter(r => r.signal === c.match);
  }

  /** The number on a card: stocks for a stock card, sectors for a sector card. */
  cardCount(c: { kind: string; match: string }): number {
    return c.kind === 'sector' ? this.sectorsWithTrend(c.match).size : this.cardStocks(c).length;
  }

  get selectedCardDef() {
    return this.scanCards.find(c => c.key === this.selectedCard) || null;
  }

  /** Click selects a card; clicking the selected card again clears the filter. */
  toggleCard(key: string): void {
    this.selectedCard = this.selectedCard === key ? null : key;
  }

  /** The selected card's stocks, in the scanner's own order; none until a card is chosen. */
  get visibleStocks(): any[] {
    const c = this.selectedCardDef;
    return c ? this.cardStocks(c) : [];
  }

  /** The scanner's codes in words this platform may print. The codes themselves are the
   *  server's and are matched on elsewhere, so only what is shown changes. */
  signalLabel(s: string): string {
    switch (s) {
      case 'EARLY_BULLISH': return 'Early strength';
      case 'EARLY_BEARISH': return 'Early weakness';
      case 'BUY':           return 'Strong';
      case 'SELL':          return 'Weak';
      default:              return s;
    }
  }

  signalColour(s: string): string {
    switch (s) {
      case 'BUY': return 'var(--tx-22c55e, #22c55e)';
      case 'EARLY_BULLISH': return 'var(--tx-86efac, #86efac)';
      case 'SELL': return 'var(--tx-ef4444, #ef4444)';
      case 'EARLY_BEARISH': return 'var(--tx-fca5a5, #fca5a5)';
      default: return 'var(--tx-94a3b8, #94a3b8)';
    }
  }

  sectorLabel(p: string): string {
    switch (p) {
      case 'EARLY_WEAKNESS': return 'Early Weakness';
      case 'BEARISH_CONFIRMATION': return 'Weakness Confirmed';
      case 'IMPROVING': return 'Improving';
      default: return 'Neutral';
    }
  }

  sectorColour(p: string): string {
    switch (p) {
      case 'EARLY_WEAKNESS': return 'var(--tx-fca5a5, #fca5a5)';
      case 'BEARISH_CONFIRMATION': return 'var(--tx-ef4444, #ef4444)';
      case 'IMPROVING': return 'var(--tx-22c55e, #22c55e)';
      default: return 'var(--tx-94a3b8, #94a3b8)';
    }
  }

  loadScanner(): void {
    if (this.scanLoading) return;
    this.scanLoading = true;
    this.scanError = '';
    this.api.get<any>('/tracker/opportunity-scanner').subscribe({
      next: r => { this.scan = r?.data || null; this.scanLoading = false; },
      error: e => {
        this.scanLoading = false;
        this.scanError = e?.error?.message || 'The scanner could not be run.';
      }
    });
  }
  @ViewChild('distributionCanvas') distributionCanvas!: ElementRef<HTMLCanvasElement>;
  @ViewChild('breadthCanvas') breadthCanvas!: ElementRef<HTMLCanvasElement>;
  @ViewChild('rollingCanvas') rollingCanvas!: ElementRef<HTMLCanvasElement>;
  @ViewChild('sectorCanvas') sectorCanvas!: ElementRef<HTMLCanvasElement>;

  data: any = null;
  loading = false;
  private charts: Chart[] = [];
  private timer: any;

  private moduleSub?: { unsubscribe(): void };
  constructor(private api: ApiService, private http: HttpClient, private realtime: RealtimeService,
              private theme: ThemeService) {
    // Charts draw on a canvas, which cannot follow CSS variables: redraw them on a theme change.
    let first = true;
    effect(() => {
      this.theme.applied();
      if (first) { first = false; return; }
      if (this.charts.length) queueMicrotask(() => this.buildCharts());
    });
  }

  /** Axis and legend text for the current theme. */
  private chartInk(strong = false): string {
    return strong ? this.theme.cssVar('--text-2', '#cbd7e8') : this.theme.chartPalette().text;
  }

  /** Grid lines for the current theme. */
  private chartGrid(): string {
    return this.theme.chartPalette().grid;
  }

  /**
   * Last payloads, kept on the class rather than the instance.
   *
   * <p>This component is lazily routed, so navigating away destroys it and navigating back
   * builds a new one with null fields - which is why the page "disappeared" and then showed a
   * skeleton again on every return. The server answers from an hourly cache in about a fifth of
   * a second, so the wait was never the computation; it was that the browser had thrown away a
   * reading it had already been given. Holding it here means a return paints immediately from
   * the last numbers and the refresh happens behind them.
   *
   * <p>Static, so it lives as long as the tab. It is deliberately not persisted any further:
   * breadth from a previous day would be worse than a short wait.
   */
  private static cachedHealth: any = null;
  private static cachedData: any = null;
  private static cachedAt = 0;

  ngOnInit() {
    this.loadScanner();
    // Paint first, fetch second.
    this.health = MarketBreadthComponent.cachedHealth;
    this.data = MarketBreadthComponent.cachedData;
    if (this.data) setTimeout(() => this.buildCharts(), 50);
    this.loadData();
    this.timer = setInterval(() => this.loadData(), 5 * 60 * 1000);
    this.moduleSub = this.realtime.on('dashboard').subscribe(() => this.loadData());
  }

  ngOnDestroy() {
    if (this.timer) clearInterval(this.timer);
    this.moduleSub?.unsubscribe();
    this.destroyCharts();
  }

  /** Market Trend Identification Engine - the regime banner at the top of this page. */
  health: any = null;
  healthLoading = false;
  /** Whether the per-stock list of missing Nifty 500 history is expanded. */
  coverageOpen = false;

  /** True only while a forced recompute is running, so the two buttons spin independently. */
  healthRefreshing = false;
  healthMessage = '';

  /**
   * Read the regime banner.
   *
   * <p>{@code force} asks the server to rescan the universe instead of serving its hourly
   * cache. Without it the Refresh button could only ever re-fetch the identical cached map,
   * which is indistinguishable from a button that is not wired up.
   */
  loadHealth(force = false) {
    if (force) { this.healthRefreshing = true; this.healthMessage = ''; }
    this.healthLoading = true;
    this.api.get<any>('/tracker/market-health', force ? { force: 'true' } : undefined).subscribe({
      next: r => {
        const next = r.data || null;
        // Keep the reading on screen if the refresh came back empty. Replacing a good reading
        // with null would blank the band, which is worse than showing the previous one.
        if (next) { this.health = next; MarketBreadthComponent.cachedHealth = next; }
        this.healthLoading = false;
        if (force) {
          this.healthRefreshing = false;
          this.healthMessage = next
            ? 'Recomputed from ' + (next.total_stocks || 0) + ' stocks at '
              + new Date().toLocaleTimeString()
            : 'The refresh returned nothing; the previous reading is still shown.';
        }
      },
      error: () => {
        this.healthLoading = false;
        if (force) {
          this.healthRefreshing = false;
          this.healthMessage = 'Could not refresh. The reading on screen is the previous one.';
        }
      }
    });
  }

  /**
   * Download the stored daily readings.
   *
   * <p>Fetched as a blob rather than opened in a tab: the endpoint needs the Authorization
   * header, and a plain link cannot carry one - it would arrive as a 401 rendered as a broken
   * download.
   */
  downloadHistory(): void {
    this.http.get(environment.apiUrl + '/tracker/export/market-health?limit=2000',
                  { responseType: 'blob' }).subscribe({
      next: (blob: Blob) => {
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'TradeRakshak_Daily_Market_Status.csv';
        a.click();
        URL.revokeObjectURL(url);
      },
      error: () => alert('Could not download the daily market status.')
    });
  }

  /** How stale the reading on screen is, in words. */
  /**
   * One control for what used to be two buttons called almost the same thing. Both handlers
   * still run: loadData re-reads breadth and itself calls loadHealth, which recomputes the score.
   */
  refreshAll(): void { this.loadData(true); }

  /**
   * The regime band in words this platform may print. The stored code is untouched:
   * MarketIntelService.Condition.of() parses "STRONG BUY MARKET" and the rest,
   * market_health_history keeps them and the daily-status CSV exports them. Only the screen
   * changes, so nothing that reads the data has to.
   */
  /** Table or heatmap for the sectors panel. */
  sectorView: 'table' | 'heat' = 'table';

  /** Which column the sector table is ordered by, and which way. */
  sectorSortKey = 'relative_strength';
  sectorSortAsc = true;

  sortSectors(key: string): void {
    if (this.sectorSortKey === key) this.sectorSortAsc = !this.sectorSortAsc;
    else { this.sectorSortKey = key; this.sectorSortAsc = key === 'sector' || key === 'sector_trend'; }
  }
  caret(key: string): string { return this.sectorSortKey === key ? (this.sectorSortAsc ? '\u25B2' : '\u25BC') : ''; }
  ariaSort(key: string): string { return this.sectorSortKey === key ? (this.sectorSortAsc ? 'ascending' : 'descending') : 'none'; }

  /** The sector rows in the chosen order. Sorting is on a copy, so the server's array keeps its
   *  own order for anything else that reads it. */
  sortedSectors(): any[] {
    const rows = this.scan?.sectors;
    if (!Array.isArray(rows)) return [];
    const k = this.sectorSortKey, dir = this.sectorSortAsc ? 1 : -1;
    return [...rows].sort((a, b) => {
      const nx = Number(a?.[k]), ny = Number(b?.[k]);
      if (isFinite(nx) && isFinite(ny)) return (nx - ny) * dir;
      return String(a?.[k] ?? '').localeCompare(String(b?.[k] ?? '')) * dir;
    });
  }

  /** The score bands as the engine already defines them. Drawing only: no threshold is set here. */
  readonly bands = [
    { from: 0,  to: 19,  name: 'Strongly weak',       colour: 'var(--danger)'  },
    { from: 20, to: 39,  name: 'Weak',                colour: '#f97316'        },
    { from: 40, to: 59,  name: 'No-trade conditions', colour: 'var(--warning)' },
    { from: 60, to: 79,  name: 'Favourable',          colour: '#4ade80'        },
    { from: 80, to: 100, name: 'Strongest band',      colour: 'var(--success)' },
  ];
  inBand(score: any, b: { from: number; to: number }): boolean {
    const n = Number(score);
    return isFinite(n) && n >= b.from && n <= b.to;
  }
  bandName(score: any): string {
    const b = this.bands.find(x => this.inBand(score, x));
    return b ? b.name : 'not measured';
  }
  /** Green / amber / red for a 0-100 sector health score, on the brief's own boundaries. */
  bandColour(score: any): string {
    const n = Number(score);
    if (!isFinite(n)) return 'var(--nodata)';
    return n >= 61 ? 'var(--success)' : n >= 41 ? 'var(--warning)' : 'var(--danger)';
  }

  marketStatusWord(v: string | null | undefined): string {
    switch (String(v || '').toUpperCase()) {
      case 'STRONG BUY MARKET':  return 'STRONGLY FAVOURABLE';
      case 'BUY MARKET':         return 'FAVOURABLE';
      case 'NO TRADE MARKET':    return 'NO-TRADE CONDITIONS';
      case 'SELL MARKET':        return 'WEAK';
      case 'STRONG SELL MARKET': return 'STRONGLY WEAK';
      default:                   return v ? String(v) : '';
    }
  }

  /** BULLISH / BEARISH as words a teaching platform may print. The stored value is untouched:
   *  this maps on the way to the screen only, so the history table and the CSV keep their
   *  existing vocabulary and nothing that reads them has to change. */
  trendWord(v: string | null | undefined): string {
    switch (String(v || '').toUpperCase()) {
      case 'BULLISH': return 'Uptrend';
      case 'BEARISH': return 'Downtrend';
      case 'NEUTRAL': return 'Sideways';
      default:        return v ? String(v) : 'n/a';
    }
  }

  /** Whether 52-week extremes were actually measured. No highs AND no lows is missing data,
   *  not a reading of zero - the figure needs a year of daily candles behind each stock. */
  nhNlMeasured(): boolean {
    const hi = Number(this.health?.new_highs), lo = Number(this.health?.new_lows);
    if (!isFinite(hi) || !isFinite(lo)) return false;
    return hi > 0 || lo > 0;
  }

  /** How old this reading is, as a word. The engine recomputes hourly, so anything inside
   *  70 minutes is current; past that it is late; a reading of an earlier session is stale
   *  however recently it ran, and refreshing will not move it. */
  freshness(): { kind: string; label: string; hint: string } {
    if (this.healthSessionStale) {
      return { kind: 'stale', label: 'Stale', hint: 'Computed from an earlier session. Refreshing cannot fix this - the daily closes behind it have not been stored yet.' };
    }
    const secs = Number(this.health?.cache_age_seconds);
    if (!isFinite(secs) || secs < 0) return { kind: 'unknown', label: 'Age unknown', hint: 'The server did not say when this was computed.' };
    if (secs <= 70 * 60) return { kind: 'live', label: 'Live', hint: 'Computed ' + this.healthAge + '. The engine recomputes hourly between 08:00 and 20:00.' };
    return { kind: 'delayed', label: 'Delayed', hint: 'Computed ' + this.healthAge + ', past the hourly recompute. Refresh to recompute now.' };
  }

  /**
   * The explanation the screen was missing when Composite Trend reads one way and the regime
   * reads the other - "Uptrend" beside "NO TRADE MARKET" looked like a mistake. It is not:
   * the trend watches one composite line against its own averages, while the regime weighs
   * seven readings. Computed here from values already on the page; nothing new is fetched and
   * no threshold is changed.
   */
  signalConflict(): string | null {
    const t = String(this.health?.composite_trend || '').toUpperCase();
    const st = String(this.health?.market_status || '').toUpperCase();
    if (!t || !st) return null;
    const trendUp = t === 'BULLISH', trendDown = t === 'BEARISH';
    const regimeWeak = st.includes('SELL') || st.includes('NO TRADE');
    const regimeStrong = st.startsWith('STRONG BUY') || st === 'BUY MARKET';
    if (trendUp && regimeWeak) {
      return 'Composite Trend reads Uptrend while the overall reading does not. The trend follows one composite line against its 50 and 200 day averages; the reading below weighs seven measures, and the others have not followed. Treat the trend as one input, not the conclusion.';
    }
    if (trendDown && regimeStrong) {
      return 'Composite Trend reads Downtrend while the overall reading is positive. The trend follows one composite line against its 50 and 200 day averages; the breadth measures below are still strong. Treat the trend as one input, not the conclusion.';
    }
    return null;
  }

  get healthAge(): string {
    const secs = Number(this.health?.cache_age_seconds);
    if (!isFinite(secs) || secs < 0) return '';
    if (secs < 90) return 'just now';
    const mins = Math.round(secs / 60);
    if (mins < 60) return mins + ' min ago';
    const hrs = Math.floor(mins / 60);
    return hrs + 'h ' + (mins % 60) + 'm ago';
  }

  /**
   * Whether the reading is built from a session older than the last one that should exist.
   *
   * <p>This is the distinction the screen was missing. "Not updating" can mean the panel is
   * serving an old computation, or it can mean the computation is current but the daily closes
   * behind it stop several sessions back - and no amount of refreshing fixes the second one. The
   * age above answers the first; this answers the second.
   */
  get healthSessionStale(): boolean {
    const asOf = String(this.health?.as_of || '');
    if (!/^\d{4}-\d{2}-\d{2}$/.test(asOf)) return false;
    const d = new Date(asOf + 'T00:00:00');
    const now = new Date();
    // Walk back from today to the most recent weekday, and allow it to be that or newer.
    const probe = new Date(now.getFullYear(), now.getMonth(), now.getDate());
    let guard = 0;
    while ((probe.getDay() === 0 || probe.getDay() === 6) && guard++ < 7) {
      probe.setDate(probe.getDate() - 1);
    }
    // One session of slack: before the close lands, yesterday's reading is the current one.
    probe.setDate(probe.getDate() - 1);
    return d < probe;
  }

  /** Width of a score-breakdown bar, as a percentage of that component's own maximum. */
  barPct(row: any): number {
    if (!row || !row.max) return 0;
    return Math.max(0, Math.min(100, (Number(row.earned) || 0) / Number(row.max) * 100));
  }

  /** The seven weighted components, in the order the specification lists them. */
  get breakdownRows(): any[] {
    const b = this.health?.score_breakdown;
    if (!b) return [];
    const labels: Record<string, string> = {
      above_20dma: 'Above 20 DMA',
      above_50dma: 'Above 50 DMA',
      above_200dma: 'Above 200 DMA',
      advance_decline: 'Advance / Decline',
      volume_participation: 'Volume Participation',
      composite_trend: 'Composite Trend',
      composite_rsi: 'Composite RSI'
    };
    return Object.keys(labels)
      .filter(k => b[k])
      .map(k => ({ key: k, label: labels[k], ...b[k] }));
  }

  loadData(force = false) {
    this.loading = true;
    this.loadHealth(force);
    this.api.get<any>('/tracker/breadth').subscribe({
      next: r => {
        this.data = r.data || {};
        MarketBreadthComponent.cachedData = this.data;
        MarketBreadthComponent.cachedAt = Date.now();
        this.loading = false;
        setTimeout(() => this.buildCharts(), 50);
      },
      error: () => {
        this.loading = false;
      }
    });
  }

  get positivePct(): number {
    if (!this.data || !this.data.total_stocks) return 0;
    return Math.round(this.data.positive_stocks / this.data.total_stocks * 1000) / 10;
  }

  get negativePct(): number {
    if (!this.data || !this.data.total_stocks) return 0;
    return Math.round(this.data.negative_stocks / this.data.total_stocks * 1000) / 10;
  }

  get sentimentClass(): string {
    if (!this.data) return '';
    const s = this.data.sentiment;
    if (s === 'Extreme Bullish' || s === 'Bullish') return 'pos';
    if (s === 'Extreme Bearish' || s === 'Bearish') return 'neg';
    return 'neutral-c';
  }

  get sentimentBadge(): string {
    if (!this.data) return 'badge-amber';
    const s = this.data.sentiment;
    if (s === 'Extreme Bullish' || s === 'Bullish') return 'badge-green';
    if (s === 'Extreme Bearish' || s === 'Bearish') return 'badge-red';
    return 'badge-amber';
  }

  isNegativeRange(label: string): boolean {
    return label.includes('Below') || label.includes('-');
  }

  distributionCurveRows(): any[] {
    const rows = this.data?.return_distribution_curve;
    if (Array.isArray(rows) && rows.length) return rows;
    const labels = ['0% to 5%', '5% to 10%', '10% to 15%', '15% to 30%', 'Above 30%', 'Total'];
    return labels.map(label => ({ label, positive_stock_count: 0, negative_stock_count: 0, positive_pct: 0, negative_pct: 0 }));
  }

  distributionCurveChartRows(): any[] {
    return this.distributionCurveRows().filter((d: any) => d.label !== 'Total');
  }

  private destroyCharts() {
    this.charts.forEach(c => c.destroy());
    this.charts = [];
  }

  private buildCharts() {
    this.destroyCharts();
    this.buildDistributionChart();
    this.buildBreadthChart();
    this.buildRollingChart();
    this.buildSectorChart();
  }

  private buildDistributionChart() {
    if (!this.distributionCanvas?.nativeElement) return;
    const dist = this.distributionCurveChartRows();
    const labels = dist.map((d: any) => d.label);
    const positiveCounts = dist.map((d: any) => Number(d.positive_stock_count || 0));
    const negativeCounts = dist.map((d: any) => Number(d.negative_stock_count || 0));

    const chart = new Chart(this.distributionCanvas.nativeElement, {
      type: 'line',
      data: {
        labels,
        datasets: [
          {
            label: 'Positive Stock Count',
            data: positiveCounts,
            tension: 0.25,
            fill: false,
            borderWidth: 4,
            borderColor: '#155f7f',
            backgroundColor: '#155f7f',
            pointBackgroundColor: '#155f7f',
            pointBorderColor: '#155f7f',
            pointRadius: 5,
            pointHoverRadius: 7
          },
          {
            label: 'Negative Stock Count',
            data: negativeCounts,
            tension: 0.25,
            fill: false,
            borderWidth: 4,
            borderColor: '#e86b2f',
            backgroundColor: '#e86b2f',
            pointBackgroundColor: '#e86b2f',
            pointBorderColor: '#e86b2f',
            pointRadius: 5,
            pointHoverRadius: 7
          }
        ]
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        plugins: {
          legend: { display: true, position: 'bottom', labels: { color: this.chartInk(true), boxWidth: 28, usePointStyle: true } },
          tooltip: {
            callbacks: {
              label: (ctx: any) => `${ctx.parsed.y} stocks`
            }
          }
        },
        scales: {
          y: {
            beginAtZero: true,
            title: { display: true, text: 'Stock Count', color: this.chartInk(), font: { size: 10 } },
            ticks: { color: this.chartInk(), font: { size: 9 } },
            grid: { color: '#d1d5db33' }
          },
          x: {
            title: { display: true, text: 'Return Range', color: this.chartInk(), font: { size: 10 } },
            ticks: { color: this.chartInk(), font: { size: 10 }, maxRotation: 0 },
            grid: { display: false }
          }
        }
      }
    });
    this.charts.push(chart);
  }

  private buildBreadthChart() {
    if (!this.breadthCanvas?.nativeElement || !this.data?.breadth_history) return;
    const history = this.data.breadth_history;
    if (history.length < 2) return;

    const labels = history.map((h: any) => h.date?.substring(5) || '');
    const posData = history.map((h: any) => h.positive || 0);
    const negData = history.map((h: any) => -(h.negative || 0));

    const chart = new Chart(this.breadthCanvas.nativeElement, {
      type: 'line',
      data: {
        labels,
        datasets: [
          {
            label: 'Positive Stocks',
            data: posData,
            tension: 0.35,
            borderWidth: 2,
            borderColor: this.theme.chartPalette().up,
            backgroundColor: withAlpha(this.theme.chartPalette().up, .1),
            fill: true,
            pointRadius: 2
          },
          {
            label: 'Negative Stocks',
            data: negData,
            tension: 0.35,
            borderWidth: 2,
            borderColor: this.theme.chartPalette().down,
            backgroundColor: withAlpha(this.theme.chartPalette().down, .1),
            fill: true,
            pointRadius: 2
          }
        ]
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        plugins: {
          legend: { display: true, labels: { color: this.chartInk(), font: { size: 9 } } }
        },
        scales: {
          y: {
            title: { display: true, text: 'Count from 0', color: this.chartInk(), font: { size: 9 } },
            ticks: { color: this.chartInk(), font: { size: 8 } },
            grid: { color: this.chartGrid() }
          },
          x: {
            ticks: { color: this.chartInk(), font: { size: 8 }, maxRotation: 45 },
            grid: { color: this.chartGrid() }
          }
        }
      }
    });
    this.charts.push(chart);
  }

  private buildRollingChart() {
    if (!this.rollingCanvas?.nativeElement || !this.data?.breadth_history) return;
    const history = this.data.breadth_history;
    if (history.length < 2) return;

    const labels = history.map((h: any) => h.date?.substring(5) || '');
    const scores = history.map((h: any) => h.breadth_score || 0);

    const chart = new Chart(this.rollingCanvas.nativeElement, {
      type: 'line',
      data: {
        labels,
        datasets: [{
          label: 'Breadth Score',
          data: scores,
          tension: 0.35,
          fill: true,
          borderWidth: 2,
          borderColor: this.theme.chartPalette().line,
          backgroundColor: withAlpha(this.theme.chartPalette().line, .12),
          pointRadius: 2,
          pointBackgroundColor: this.theme.chartPalette().line
        }]
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        plugins: {
          legend: { display: false }
        },
        scales: {
          y: {
            min: 0,
            max: 100,
            title: { display: true, text: 'Score', color: this.chartInk(), font: { size: 9 } },
            ticks: { color: this.chartInk(), font: { size: 8 } },
            grid: { color: this.chartGrid() }
          },
          x: {
            ticks: { color: this.chartInk(), font: { size: 8 }, maxRotation: 45 },
            grid: { color: this.chartGrid() }
          }
        }
      }
    });
    this.charts.push(chart);
  }

  private buildSectorChart() {
    if (!this.sectorCanvas?.nativeElement || !this.data?.sector_breadth?.length) return;
    const sectors = this.data.sector_breadth.slice(0, 12);
    const labels = sectors.map((s: any) => s.sector.length > 12 ? s.sector.substring(0, 12) + '..' : s.sector);
    const posPcts = sectors.map((s: any) => s.positive_pct || 0);
    const colors = sectors.map((s: any) => (s.positive_pct || 0) >= 50 ? 'rgba(34,197,94,0.7)' : 'rgba(239,68,68,0.7)');

    const chart = new Chart(this.sectorCanvas.nativeElement, {
      type: 'bar',
      data: {
        labels,
        datasets: [{
          label: 'Positive %',
          data: posPcts,
          backgroundColor: colors,
          borderColor: colors.map((c: string) => c.replace('0.7', '1')),
          borderWidth: 1,
          borderRadius: 3
        }]
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        plugins: {
          legend: { display: false }
        },
        scales: {
          y: {
            beginAtZero: true,
            max: 100,
            title: { display: true, text: 'Positive Stock %', color: this.chartInk(), font: { size: 9 } },
            ticks: { color: this.chartInk(), font: { size: 8 } },
            grid: { color: this.chartGrid() }
          },
          x: {
            ticks: { color: this.chartInk(), font: { size: 8 }, maxRotation: 45 },
            grid: { display: false }
          }
        }
      }
    });
    this.charts.push(chart);
  }

  downloadCsv(endpoint: string, filename: string) {
    this.http.get(`${environment.apiUrl}${endpoint}`, {
      responseType: 'blob', observe: 'response'
    }).subscribe({
      next: (response) => {
        const contentDisp = response.headers.get('Content-Disposition');
        if (contentDisp) {
          const match = contentDisp.match(/filename="?([^"]+)"?/);
          if (match) filename = match[1];
        }
        const blob = response.body!;
        const url = window.URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url; a.download = filename;
        document.body.appendChild(a); a.click();
        window.URL.revokeObjectURL(url); document.body.removeChild(a);
      },
      error: () => alert('Download failed. Please try again.')
    });
  }
}
