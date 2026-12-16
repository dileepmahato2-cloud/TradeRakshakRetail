import { Component, ElementRef, OnDestroy, OnInit, computed, effect, signal, viewChild } from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { HttpClient, HttpParams } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { Chart, registerables } from 'chart.js';
import { environment } from '../../../environments/environment';
import { AccessService } from '../../core/services/access.service';
import { ApiService } from '../../core/services/api.service';
import { ThemeService } from '../../core/services/theme.service';
Chart.register(...registerables);

type Kind = 'date' | 'text' | 'whole' | 'price' | 'pct' | 'num' | 'fine' | 'rupees' | 'buildup';
interface Column { key: string; label: string; kind: Kind; title?: string; }

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
const PAGE = 50;
/** A day counts as unusual at three times the contract's own average, once there are five sessions to average. */
const UNUSUAL = 3;

/**
 * Future & Option > Option Strike Price: where positions are being built in one stock's options.
 * The server reads the connected broker on each search and stores nothing; filters, tabs, sorting
 * and other dates work on the answer already here.
 */
@Component({
  selector: 'app-option-strikes',
  standalone: true,
  imports: [FormsModule, NgTemplateOutlet],
  styles: [`
    :host{display:block}
    .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:flex-end}
    .bar label{font-size:12px;color:var(--text-muted)}
    .bar .input{display:block;margin-top:3px;width:auto;max-width:260px;height:38px}
    .bar .num{width:130px}
    .tabs{display:flex;gap:6px;flex-wrap:wrap}
    .tab{border:1px solid var(--border-strong);border-radius:8px;padding:7px 13px;font-size:13px;font-weight:600;color:var(--text-2);background:var(--surface-raised);white-space:nowrap}
    .tab.on{background:var(--primary-soft);border-color:var(--primary);color:var(--text)}
    .wrap{overflow:auto;max-height:66vh}
    th,td{white-space:nowrap}
    thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:2}
    th.sort{cursor:pointer;user-select:none}
    .first{position:sticky;left:0;background:var(--surface-sunken);z-index:1}
    thead th.first{z-index:3}
    .r{text-align:right!important;font-variant-numeric:tabular-nums}
    .off{color:var(--text-faint)}
    .up{color:var(--success-text)}.down{color:var(--danger-text)}
    .empty{position:sticky;left:12px;display:inline-block}
    .track{height:8px;border-radius:4px;background:var(--surface-raised);overflow:hidden}
    .track i{display:block;height:100%;background:var(--primary);transition:width .4s}
    .tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px}
    .tile{border:1px solid var(--border);border-radius:8px;padding:10px 12px;background:var(--surface-raised);font-size:12px;color:var(--text-muted)}
    .tile b{display:block;font-size:17px;color:var(--text);margin:2px 0}
    .two{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,420px),1fr));gap:16px}
    .two>*{min-width:0}
    .two th,.two td{padding-left:8px!important;padding-right:8px!important}
    h3{font-size:14px;font-weight:700;color:var(--text);margin-bottom:8px}
    .key{display:inline-block;width:10px;height:10px;border-radius:3px;margin-right:6px}
    .ce{background:var(--series-ce)}.pe{background:var(--series-pe)}
    .plot{position:relative;height:300px}
    .notes{font-size:12.5px;line-height:1.75;color:var(--text-muted)}
    .notes ul{margin:0;padding-left:18px;list-style:disc}
  `],
  template: `
<div class="p-4 sm:p-6">
  <p class="text-sm text-slate-400 mb-4">See which strike of a coming expiry got its first position, with its price, quantity and other details. Each search reads the figures from the connected broker; nothing is stored.</p>

  <form class="card mb-4" (ngSubmit)="search()">
    <div class="tabs mb-3">
      <button type="button" class="tab" [class.on]="scope() === 'one'" [attr.aria-pressed]="scope() === 'one'" (click)="pick('one')">One stock</button>
      <button type="button" class="tab" [class.on]="scope() === 'all'" [attr.aria-pressed]="scope() === 'all'" (click)="pick('all')">All F&amp;O stocks</button>
    </div>
    <div class="bar">
      @if (scope() === 'one') { <label>Stock<input class="input" name="symbol" list="fno-stocks" autocomplete="off" placeholder="Symbol or name" [ngModel]="symbol" (ngModelChange)="typed($event)"></label> }
      <datalist id="fno-stocks">@for (s of stocks(); track s.symbol) { <option [value]="s.symbol">{{ s.name }}</option> }</datalist>
      <label>Expiry<select class="input" name="expiry" [(ngModel)]="expiry" [disabled]="!expiries().length">
        @if (scope() === 'one' && expiries().length > 1) { <option value="ALL">All expiries</option> }
        @for (e of expiries(); track e) { <option [value]="e">{{ month(e) }} · {{ dmy(e) }}</option> }
        @if (!expiries().length) { <option value="">{{ loadingExpiries() ? 'Loading...' : scope() === 'all' ? 'None' : 'Choose a stock' }}</option> }</select></label>
      <label>Activity from<input type="date" class="input" name="from" [(ngModel)]="from" [max]="today"></label>
      <label>Activity to<input type="date" class="input" name="to" [(ngModel)]="to" [max]="today"></label>
      <label>Option type<select class="input" name="type" [(ngModel)]="type"><option value="BOTH">CE and PE</option><option value="CE">CE (calls)</option><option value="PE">PE (puts)</option></select></label>
      @if (scope() === 'one') { <label>Strike<input type="number" class="input num" name="strike" min="0" step="any" placeholder="All strikes" [(ngModel)]="strike"></label> }
      <button type="submit" class="btn-primary text-sm" [disabled]="running() || !expiry">{{ running() ? 'Searching...' : 'Search' }}</button>
      @if (running() && scope() === 'all') { <button type="button" class="btn-secondary text-sm" (click)="stopScan()" [disabled]="scan()?.stopping">{{ scan()?.stopping ? 'Stopping...' : 'Stop' }}</button> }
    </div>
    @if (hint()) { <p class="text-sm text-slate-400 mt-3">{{ hint() }}</p> }
  </form>

  @if (running()) {
    <div class="card mb-4" role="status">
      <p class="text-sm mb-2">@if (reading()) { <b>{{ reading() }}</b>: }{{ total() ? 'Reading from the broker: ' + done() + ' of ' + total() : 'Asking the broker for the listed strikes...' }}</p>
      <div class="track"><i [style.width.%]="total() ? done() / total() * 100 : 3"></i></div>
      <p class="text-sm text-slate-400 mt-2">
        @if (scope() === 'all') {
          @if (scan()?.reading) { {{ scan().stocks_done }} of {{ scan().stocks }} stocks done, now {{ scan().reading }}. }
          @if (scan()?.minutes_left) { About {{ scan().minutes_left }} {{ scan().minutes_left === 1 ? 'minute' : 'minutes' }} left. }
          Every contract that has a position is read one by one, so a far expiry takes around 15 minutes and the nearest one much longer. Results appear below as they come; you can leave this page and return.
        } @else { The broker limits how fast it may be asked, so a first search can take about half a minute for each expiry. Other dates and filters are then immediate. }
      </p>
    </div>
  }
  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }

  @if (scope() === 'all') { @if (scan(); as s) { @if (s.quotes_at || s.message) {
    @if (s.message) { <div class="card mb-4 text-sm" role="status">{{ s.message }}</div> }
    <div class="bar mb-3" style="align-items:center">
      <p class="text-sm" style="flex:1 1 320px"><b>Strikes that traded for the first time · {{ month(s.expiry) }} expiry ({{ dmy(s.expiry) }})</b>
        <span class="text-slate-400"> · {{ dmy(asked['from']) }} to {{ dmy(asked['to']) }} · {{ whole(s.count) }} found among {{ whole(s.listed) }} listed contracts@if (s.broker) { · from {{ s.broker }} }</span></p>
      <ng-container [ngTemplateOutlet]="files"></ng-container>
    </div>
    @if (s.undated && s.not_published) { <p class="text-sm text-amber-400 mb-3">The broker has not published {{ dmy(s.not_published) }} yet. {{ s.undated }} {{ s.undated === 1 ? 'contract' : 'contracts' }} may have traded first on that day and {{ s.undated === 1 ? 'is' : 'are' }} left out. Search again later.</p> }
    <ng-container [ngTemplateOutlet]="table"></ng-container>
  } } }

  @if (scope() === 'one') { @if (result(); as r) {
    @for (x of notices(); track x.expiry) {
      <div class="card mb-4 bar" style="align-items:center" role="status">
        <span class="text-sm flex-1"><b>{{ month(x.expiry) }}:</b> {{ x.message }}@if (x.missing.length) { <span class="off"> Missing: {{ names(x.missing) }}</span> }</span>
        @if (x.missing.length || x.status === 'FAILED') { <button class="btn-secondary text-sm" (click)="retry()" [disabled]="running()">Try again</button> }
      </div>
    }
    @if (r.rows.length) {
      <div class="bar mb-3" style="align-items:center">
        <div class="tabs" style="flex:1 1 320px">
          @for (t of tabs; track t.key) { <button type="button" class="tab" [class.on]="tab() === t.key" [attr.aria-pressed]="tab() === t.key" (click)="openTab(t.key)">{{ t.label }}</button> }
        </div>
        <ng-container [ngTemplateOutlet]="files"></ng-container>
      </div>

      @if (results().length > 1) {
        <div class="bar mb-3"><label>Expiry shown<select class="input" [ngModel]="view()" (ngModelChange)="shown.set($event); page.set(0)">
          @if (!single()) { <option value="">All expiries</option> }
          @for (x of results(); track x.expiry) { <option [value]="x.expiry">{{ month(x.expiry) }} · {{ dmy(x.expiry) }}</option> }</select></label></div>
      }
      <p class="text-sm mb-3"><b>{{ r.symbol }} · {{ r.expiry ? month(r.expiry) + ' expiry (' + dmy(r.expiry) + ')' : 'All expiries' }}</b>
        <span class="text-slate-400"> · {{ dmy(asked.from) }} to {{ dmy(asked.to) }} · {{ r.sessions.length }} trading {{ r.sessions.length === 1 ? 'day' : 'days' }}@if (r.lot_size) { · lot of {{ whole(r.lot_size) }} shares }@if (r.broker) { · from {{ r.broker }} }</span></p>
      @if (r.live_date && r.live_date <= asked.to) { <p class="text-sm text-slate-400 mb-3">{{ dmy(r.live_date) }} is today's row, read at {{ r.live_at.slice(11, 16) }}. It can still change until the broker publishes the day's final data.</p> }
      @if (r.not_published && r.not_published <= asked.to) { <p class="text-sm text-amber-400 mb-3">The broker has not published {{ dmy(r.not_published) }} yet, so that day is missing. Search again later.</p> }

      @if (!single()) { <ng-container [ngTemplateOutlet]="table"></ng-container> }

      @if (tab() === 'analysis') {
        @for (s of sides(); track s.type) {
          <div class="tiles mb-3">
            <div class="tile"><span><i class="key" [class.ce]="s.type === 'CE'" [class.pe]="s.type === 'PE'"></i>{{ s.type }} open interest, {{ dmy(lastDay()) }}</span><b>{{ whole(s.oi) }}</b>
              <span [class.up]="s.change > 0" [class.down]="s.change < 0">{{ plus(s.change) }}</span> over these dates</div>
            <div class="tile"><span>{{ s.type }} volume · premium turnover</span><b>{{ whole(s.volume) }}</b>₹{{ whole(s.turnover) }} (estimated)</div>
            <div class="tile"><span>{{ s.type }} concentration</span><b>{{ s.share === null ? 'Not available' : s.share + '%' }}</b>{{ s.share === null ? '' : 'of the OI is at ' + s.top }}</div>
          </div>
        }
        @if (pcr() !== null) { <p class="text-sm mb-4">Put-call ratio by open interest: <b>{{ pcr() }}</b><span class="text-slate-400"> (PE ÷ CE)</span></p> }

        <div class="card mb-4">
          <div class="bar mb-3" style="align-items:center">
            <h3 class="flex-1" style="margin:0">{{ metricLabel() }} by strike</h3>
            <span class="text-sm">@for (s of sides(); track s.type) { <span style="margin-right:14px"><i class="key" [class.ce]="s.type === 'CE'" [class.pe]="s.type === 'PE'"></i>{{ s.type }}</span> }</span>
            <select class="input" style="width:auto" aria-label="Figure shown in the chart" [ngModel]="metric()" (ngModelChange)="metric.set($event)">@for (m of metrics; track m.key) { <option [value]="m.key">{{ m.label }}</option> }</select>
          </div>
          <div class="plot"><canvas #plot role="img" [attr.aria-label]="metricLabel() + ' by strike; the same figures are in the Strikes tab'"></canvas></div>
        </div>

        <div class="two">
          @for (l of lists(); track l.title) {
            <div class="card"><h3>{{ l.title }}</h3>
              <div class="wrap"><table class="table-base">
                <thead><tr><th>Contract</th>@for (c of l.columns; track c.key) { <th [class.r]="right(c)">{{ c.label }}</th> }<th>Build-up</th></tr></thead>
                <tbody>@for (x of l.rows; track x.contract + (x.date || '')) {
                  <tr><td>{{ whole(x.strike, 2) }} {{ x.type }}</td>
                    @for (c of l.columns; track c.key) { <td [class.r]="right(c)" [class.up]="signed(c) && x[c.key] > 0" [class.down]="signed(c) && x[c.key] < 0">{{ cell(x, c) }}</td> }
                    <td><span class="badge" [class]="badge(x.buildup)">{{ x.buildup_label }}</span></td></tr> }
                  @if (!l.rows.length) { <tr><td [attr.colspan]="l.columns.length + 2"><span class="empty off">None in these dates.</span></td></tr> }</tbody>
              </table></div>
            </div>
          }
        </div>
      }

      @if (tab() === 'compare') {
        <div class="card mb-4">
          <div class="bar">
            <label>Figure<select class="input" [ngModel]="compareKey()" (ngModelChange)="compareKey.set($event)">@for (m of compareMetrics; track m.key) { <option [value]="m.key">{{ m.label }}</option> }</select></label>
            <label>First date<select class="input" [ngModel]="dayA()" (ngModelChange)="dayA.set($event)">@for (d of dates(); track d) { <option [value]="d">{{ dmy(d) }}</option> }</select></label>
            <label>Second date<select class="input" [ngModel]="dayB()" (ngModelChange)="dayB.set($event)">@for (d of dates(); track d) { <option [value]="d">{{ dmy(d) }}</option> }</select></label>
            <label style="display:flex;align-items:center;gap:6px;padding-bottom:9px"><input type="checkbox" [ngModel]="between()" (ngModelChange)="between.set($event)"> Show the days between</label>
          </div>
          @for (s of shifts(); track s.type) { <p class="text-sm mt-3"><i class="key" [class.ce]="s.type === 'CE'" [class.pe]="s.type === 'PE'"></i>{{ s.text }}</p> }
        </div>
        <div class="card"><div class="wrap"><table class="table-base">
          <thead><tr><th class="first">Contract</th>@for (d of compareDates(); track d) { <th class="r">{{ dmy(d) }}</th> }<th class="r">OI change, first to second</th><th>OI trend</th></tr></thead>
          <tbody>
            <tr><td class="first off">Share price (₹)</td>@for (d of compareDates(); track d) { <td class="r off">{{ spot(d) }}</td> }<td></td><td></td></tr>
            @for (m of matrix(); track m.contract) {
              <tr><td class="first">{{ whole(m.strike, 2) }} {{ m.type }}</td>
                @for (v of m.values; track $index) { <td class="r" [class.off]="v === null" [class.up]="compareKey() === 'oi_change' && (v || 0) > 0" [class.down]="compareKey() === 'oi_change' && (v || 0) < 0">{{ v === null ? '-' : compareKey() === 'price' ? whole(v, 2) : compareKey() === 'oi_change' ? plus(v) : whole(v) }}</td> }
                <td class="r" [class.up]="(m.change || 0) > 0" [class.down]="(m.change || 0) < 0">{{ m.change === null ? '-' : plus(m.change) }}</td>
                <td><span class="badge" [class]="m.trend === 'Increasing' ? 'badge-green' : m.trend === 'Decreasing' ? 'badge-red' : 'badge-slate'">{{ m.trend }}</span></td></tr>
            }
          </tbody>
        </table></div></div>
      }
    }

    @if (r.never_traded.length && r.rows.length) { <p class="text-sm text-slate-400 mt-4">{{ r.never_traded.length }} listed {{ r.never_traded.length === 1 ? 'contract has' : 'contracts have' }} never traded and {{ r.never_traded.length === 1 ? 'is' : 'are' }} left out: {{ names(r.never_traded) }}.</p> }
  } }

  @if (rate(); as percent) {
    <details class="card mt-4 notes">
      <summary style="cursor:pointer;font-weight:600">How these figures are made</summary>
      <ul class="mt-2">
        <li>First traded on: the first day the contract ever traded, from its listing on. A position opened that day is that contract's first. Its first price is that day's opening price.</li>
        @if (scope() === 'all') { <li>All F&amp;O stocks: only contracts that hold a position now, or traded today, are read. One that was opened and fully closed again is not listed here; search that stock alone to see it.</li> }
        <li>Long Build-up: price up, OI up. Short Build-up / Writing: price down, OI up. Short Covering: price up, OI down. Long Unwinding: price down, OI down. These are indicators only: every contract has a buyer and a seller, and the figures never show who traded.</li>
        <li>Prices, volume and OI are the broker's. On a day without a trade the OI stays as it was and there is no price.</li>
        <li>IV, Delta, Gamma, Theta (per day) and Vega (per 1 point of IV) are calculated from the closing price with the Black-Scholes formula at {{ percent }}% interest, because the broker keeps no history of them. A dash means no IV fits that price, which happens when the last trade was old.</li>
        <li>Premium turnover is an estimate: volume × the average of the day's high, low and close.</li>
        <li>Average volume is that of the previous 20 trading days, or fewer when the contract is newer.</li>
        <li>The broker supplies only contracts that are still listed, so expired expiries cannot be searched.</li>
        <li>For information only, not investment advice.</li>
      </ul>
    </details>
  }

  <ng-template #files>
    @if (access.can('option_strikes.export')) {
      <span class="text-sm text-slate-400">Download Historical Data</span>
      <button type="button" class="btn-primary text-sm" (click)="download('xlsx')" [disabled]="!!saving() || !fileRows().length || scope() === 'one' && running()">{{ saving() === 'xlsx' ? 'Preparing...' : 'Excel' }}</button>
      <button type="button" class="btn-secondary text-sm" (click)="download('csv')" [disabled]="!!saving() || !fileRows().length || scope() === 'one' && running()">{{ saving() === 'csv' ? 'Preparing...' : 'CSV' }}</button>
    }
  </ng-template>

  <ng-template #table>
    <div class="card mb-4">
      <div class="bar">
        @if (tab() === 'first') { @if (scope() === 'all') { <label>Stock<input class="input num" placeholder="Symbol or name" [ngModel]="find()" (ngModelChange)="find.set($event); page.set(0)"></label> } }
        @else { <label>Minimum change in OI<input type="number" class="input num" [ngModel]="minOiChange()" (ngModelChange)="minOiChange.set($event); page.set(0)"></label> }
        <label>Minimum volume<input type="number" class="input num" min="0" [ngModel]="minVolume()" (ngModelChange)="minVolume.set($event); page.set(0)"></label>
        <label>{{ tab() === 'first' ? 'Minimum position (OI)' : 'Minimum OI' }}<input type="number" class="input num" min="0" [ngModel]="minOi()" (ngModelChange)="minOi.set($event); page.set(0)"></label>
        <label>Minimum premium turnover (₹)<input type="number" class="input num" min="0" [ngModel]="minTurnover()" (ngModelChange)="minTurnover.set($event); page.set(0)"></label>
        @if (tab() !== 'first') { <label>Build-up<select class="input" [ngModel]="buildup()" (ngModelChange)="buildup.set($event); page.set(0)"><option value="">All</option>
          @for (b of buildups; track b.key) { <option [value]="b.key">{{ b.label }}</option> }</select></label> }
        @if (filtered()) { <button type="button" class="btn-secondary text-sm" (click)="clear()">Clear filters</button> }
      </div>
      <p class="text-sm text-slate-400 mt-2">OI and volume are in shares. {{ tab() === 'first' ? 'Each line is a contract that had never traded before. The download holds all of them, without these filters.' : 'The download holds the day-by-day rows with these filters.' }}</p>
    </div>

    <div class="card">
      <div class="wrap"><table class="table-base">
        <thead><tr>
          @for (c of columns(); track c.key) {
            <th class="sort" [class.r]="right(c)" [class.first]="c.key === pinned()" [title]="c.title || ''" [attr.aria-sort]="sort().key === c.key ? (sort().desc ? 'descending' : 'ascending') : null" (click)="sortBy(c)">{{ c.label }}{{ sort().key === c.key ? (sort().desc ? ' ▼' : ' ▲') : '' }}</th>
          }
        </tr></thead>
        <tbody>
          @for (row of pageRows(); track row.contract + (row.date || '')) {
            <tr>@for (c of columns(); track c.key) {
              <td [class.r]="right(c)" [class.first]="c.key === pinned()" [class.up]="signed(c) && row[c.key] > 0" [class.down]="signed(c) && row[c.key] < 0" [class.off]="row[c.key] === null">
                @if (c.kind === 'buildup') { <span class="badge" [class]="badge(row.buildup)">{{ row.buildup_label }}</span> }
                @else { {{ cell(row, c) }}@if (c.key === 'date' && row.live) { <span class="badge badge-amber" style="margin-left:6px">Live</span> } }
              </td> }</tr>
          }
          @if (!rows().length) { <tr><td [attr.colspan]="columns().length"><span class="empty off">{{ filtered() ? 'Nothing matches these filters.' : running() ? 'None found yet.' : tab() === 'first' ? 'No strike traded for the first time on these dates.' : 'Nothing to show for these dates.' }}</span></td></tr> }
        </tbody>
      </table></div>
      <div class="bar mt-3" style="align-items:center">
        <span class="text-sm flex-1">{{ rows().length ? (page() * size + 1) + ' to ' + last() + ' of ' + whole(rows().length) : '' }}</span>
        <button class="btn-secondary text-sm" (click)="page.set(page() - 1)" [disabled]="page() === 0">Previous</button>
        <button class="btn-secondary text-sm" (click)="page.set(page() + 1)" [disabled]="last() >= rows().length">Next</button>
      </div>
    </div>
  </ng-template>
</div>`
})
export class OptionStrikesComponent implements OnInit, OnDestroy {
  readonly size = PAGE;
  readonly tabs = [{ key: 'first', label: 'First-time positions' }, { key: 'strikes', label: 'Strikes' }, { key: 'days', label: 'Day by day' }, { key: 'analysis', label: 'Strike analysis' }, { key: 'compare', label: 'Compare dates' }];
  readonly buildups = [{ key: 'LONG_BUILDUP', label: 'Long Build-up' }, { key: 'SHORT_BUILDUP', label: 'Short Build-up / Writing' }, { key: 'SHORT_COVERING', label: 'Short Covering' },
    { key: 'LONG_UNWINDING', label: 'Long Unwinding' }, { key: 'NO_CHANGE', label: 'No clear change' }, { key: 'FIRST_TRADE', label: 'First traded day' }, { key: 'NO_TRADE', label: 'No trade' }];
  readonly metrics = [{ key: 'oi_change', label: 'Change in OI' }, { key: 'end_oi', label: 'Open interest' }, { key: 'volume', label: 'Volume' }];
  readonly compareMetrics = [{ key: 'oi', label: 'Open interest' }, { key: 'oi_change', label: 'Change in OI' }, { key: 'volume', label: 'Volume' }, { key: 'price', label: 'Option price (₹)' }];

  readonly dayColumns: Column[] = [
    { key: 'date', label: 'Activity date', kind: 'date' }, { key: 'symbol', label: 'Underlying', kind: 'text' },
    { key: 'underlying', label: 'Underlying close', kind: 'price' }, { key: 'expiry', label: 'Expiry', kind: 'date' },
    { key: 'days_to_expiry', label: 'Days to expiry', kind: 'whole' }, { key: 'type', label: 'Type', kind: 'text' },
    { key: 'strike', label: 'Strike', kind: 'price' }, { key: 'contract', label: 'Contract', kind: 'text' },
    { key: 'prev_oi', label: 'Previous OI', kind: 'whole' }, { key: 'oi', label: 'Current OI', kind: 'whole' },
    { key: 'oi_change', label: 'Change in OI', kind: 'whole' }, { key: 'oi_change_pct', label: 'Change in OI %', kind: 'pct', title: 'A dash when there was no OI the day before' },
    { key: 'prev_price', label: 'Previous LTP', kind: 'price', title: 'The last traded close before this day' }, { key: 'price', label: 'Current LTP', kind: 'price' },
    { key: 'price_change_pct', label: 'Price change %', kind: 'pct' }, { key: 'volume', label: 'Volume', kind: 'whole' },
    { key: 'avg_volume', label: 'Average volume', kind: 'whole', title: 'Previous 20 trading days, or fewer when the contract is newer' },
    { key: 'turnover', label: 'Premium turnover (est.)', kind: 'rupees' }, { key: 'iv', label: 'IV %', kind: 'num', title: 'Calculated from the closing price' },
    { key: 'delta', label: 'Delta', kind: 'fine' }, { key: 'gamma', label: 'Gamma', kind: 'fine' }, { key: 'theta', label: 'Theta', kind: 'num' }, { key: 'vega', label: 'Vega', kind: 'num' },
    { key: 'buildup', label: 'Build-up', kind: 'buildup' }];
  readonly firstColumns: Column[] = [
    { key: 'symbol', label: 'Stock', kind: 'text' }, { key: 'strike', label: 'Strike', kind: 'price' }, { key: 'type', label: 'Type', kind: 'text' }, { key: 'expiry', label: 'Expiry', kind: 'date' },
    { key: 'date', label: 'First traded on', kind: 'date' }, { key: 'open', label: 'First price', kind: 'price', title: 'The opening price of that day; a dash while the day is live' }, { key: 'price', label: 'Closing price', kind: 'price' },
    { key: 'oi', label: 'Position opened (OI)', kind: 'whole', title: 'Shares still open at the end of that day' }, { key: 'lots', label: 'Lots', kind: 'whole' }, { key: 'volume', label: 'Volume', kind: 'whole' },
    { key: 'underlying', label: 'Share price', kind: 'price', title: 'Its close that day' }, { key: 'distance_pct', label: 'Strike from share price', kind: 'pct' }, { key: 'days_to_expiry', label: 'Days to expiry', kind: 'whole' },
    { key: 'oi_now', label: 'OI now', kind: 'whole' }, { key: 'price_now', label: 'Latest price', kind: 'price' }, { key: 'since_pct', label: 'Price change since', kind: 'pct' },
    { key: 'high', label: 'Day high', kind: 'price' }, { key: 'low', label: 'Day low', kind: 'price' }, { key: 'turnover', label: 'Premium turnover (est.)', kind: 'rupees' },
    { key: 'iv', label: 'IV %', kind: 'num', title: 'Calculated from the closing price' }, { key: 'delta', label: 'Delta', kind: 'fine' }, { key: 'gamma', label: 'Gamma', kind: 'fine' }, { key: 'theta', label: 'Theta', kind: 'num' }, { key: 'vega', label: 'Vega', kind: 'num' },
    { key: 'contract', label: 'Contract', kind: 'text' }, { key: 'company', label: 'Company', kind: 'text' }];
  readonly strikeColumns: Column[] = [
    { key: 'contract', label: 'Contract', kind: 'text' }, { key: 'type', label: 'Type', kind: 'text' }, { key: 'strike', label: 'Strike', kind: 'price' },
    { key: 'start_oi', label: 'OI before', kind: 'whole', title: 'At the close before the first day shown' }, { key: 'end_oi', label: 'OI at the end', kind: 'whole' },
    { key: 'oi_change', label: 'Change in OI', kind: 'whole' }, { key: 'oi_change_pct', label: 'Change in OI %', kind: 'pct' },
    { key: 'start_price', label: 'Price before', kind: 'price', title: 'Its first close when the contract first traded inside these dates' }, { key: 'end_price', label: 'Price at the end', kind: 'price' },
    { key: 'price_change_pct', label: 'Price change %', kind: 'pct' }, { key: 'volume', label: 'Volume', kind: 'whole' }, { key: 'turnover', label: 'Premium turnover (est.)', kind: 'rupees' },
    { key: 'peak_oi', label: 'Highest OI', kind: 'whole' }, { key: 'peak_date', label: 'Highest OI on', kind: 'date' },
    { key: 'rising_days', label: 'Days OI rose', kind: 'whole' }, { key: 'falling_days', label: 'Days OI fell', kind: 'whole' }, { key: 'buildup', label: 'Build-up', kind: 'buildup' }];

  /** The trading calendar is India's, whatever zone this computer is in. */
  readonly today = new Date(Date.now() + 5.5 * 3600_000).toISOString().slice(0, 10);
  symbol = ''; expiry = ''; from = this.today.slice(0, 8) + '01'; to = this.today; type = 'BOTH'; strike: number | null = null;

  stocks = signal<{ symbol: string; name: string }[]>([]);
  expiries = signal<string[]>([]);
  loadingExpiries = signal(false);
  hint = signal('');
  running = signal(false);
  done = signal(0);
  total = signal(0);
  error = signal('');
  saving = signal('');
  /** One answer for each expiry searched, nearest first. */
  results = signal<any[]>([]);
  /** The expiry chosen above the results; blank for all of them. */
  shown = signal('');
  /** The expiry being read now, when there are several. */
  reading = signal('');
  /** What the result on screen was searched with; the form may have moved on. */
  asked: Record<string, string> = {};

  /** One stock with all its tabs, or every F&O stock for first-time positions only. */
  scope = signal<'one' | 'all'>('one');
  scan = signal<any>(null);
  private scanRows = signal<any[]>([]);
  find = signal('');
  private oneTab = signal('first');
  tab = computed(() => this.scope() === 'all' ? 'first' : this.oneTab());
  page = signal(0);
  sorts = signal<Record<string, { key: string; desc: boolean }>>({ first: { key: 'date', desc: true }, strikes: { key: 'oi_change', desc: true }, days: { key: 'date', desc: true } });
  minOiChange = signal<number | null>(null);
  minVolume = signal<number | null>(null);
  minOi = signal<number | null>(null);
  minTurnover = signal<number | null>(null);
  buildup = signal('');
  metric = signal('oi_change');
  compareKey = signal('oi');
  dayA = signal('');
  dayB = signal('');
  between = signal(true);

  /** These tabs compare strikes with one another, which only means something within one expiry. */
  single = computed(() => this.tab() === 'analysis' || this.tab() === 'compare');
  view = computed(() => this.shown() || (this.single() ? this.results().find(x => x.rows.length)?.expiry || '' : ''));
  notices = computed(() => this.results().filter(x => x.message));
  /** What is on screen: one expiry's answer, or all of them together. */
  result = computed<any>(() => {
    const list = this.results().filter(x => !this.view() || x.expiry === this.view());
    if (!list.length) return null;
    const one = list.length === 1, days = new Map<string, any>(), lots = new Set(list.map(x => x.lot_size));
    for (const x of list) for (const s of x.sessions) if (!days.has(s.date)) days.set(s.date, s);
    return { ...list[0], expiry: one ? list[0].expiry : '', lot_size: lots.size === 1 ? list[0].lot_size : null,
      sessions: [...days.values()].sort((a, b) => a.date.localeCompare(b.date)),
      rows: list.flatMap(x => x.rows), contracts: list.flatMap(x => x.contracts),
      first_trades: list.flatMap(x => x.first_trades), never_traded: list.flatMap(x => one ? x.never_traded : x.never_traded.map((n: string) => `${this.month(x.expiry).slice(0, 3)} ${n}`)) };
  });
  rate = computed(() => this.scope() === 'all' ? this.scan()?.interest_rate_pct : this.result()?.interest_rate_pct);
  pinned = computed(() => this.tab() === 'first' ? 'symbol' : this.tab() === 'strikes' ? 'contract' : '');
  filtered = computed(() => !!this.buildup() || !!this.find().trim() || [this.minOiChange(), this.minVolume(), this.minOi(), this.minTurnover()].some(v => v !== null));
  columns = computed(() => this.tab() === 'first' ? this.firstColumns : this.tab() === 'days' ? this.dayColumns : this.strikeColumns);
  sort = computed(() => this.sorts()[this.tab()] || this.sorts()['strikes']);
  dayRows = computed(() => (this.result()?.rows || []).filter((r: any) => this.allows(r, r.oi)));
  private firstAll = computed<any[]>(() => this.scope() === 'all' ? this.scanRows() : this.result()?.first_trades || []);
  private firstRows = computed(() => {
    const text = this.scope() === 'all' ? this.find().trim().toUpperCase() : '', least = (min: number | null, v: number | null) => min === null || v !== null && v >= min;
    return this.firstAll().filter(r => (!text || r.symbol.includes(text) || r.company.toUpperCase().includes(text))
      && least(this.minVolume(), r.volume) && least(this.minOi(), r.oi) && least(this.minTurnover(), r.turnover));
  });
  fileRows = computed<any[]>(() => this.tab() === 'first' ? this.firstAll() : this.dayRows());
  rows = computed(() => {
    const list = this.tab() === 'first' ? this.firstRows() : this.tab() === 'days' ? this.dayRows() : (this.result()?.contracts || []).filter((r: any) => this.allows(r, r.end_oi));
    const { key, desc } = this.sort(), at = key === 'buildup' ? 'buildup_label' : key;
    // Unknown figures stay last in both directions; equal ones keep strike order.
    return [...list].sort((a, b) => {
      const x = a[at], y = b[at];
      if (x === null || y === null) return x === y ? 0 : x === null ? 1 : -1;
      const n = typeof x === 'number' ? x - y : String(x).localeCompare(String(y));
      return (desc ? -n : n) || (b.date || '').localeCompare(a.date || '') || (a.symbol || '').localeCompare(b.symbol || '') || a.strike - b.strike || a.type.localeCompare(b.type);
    });
  });
  pageRows = computed(() => this.rows().slice(this.page() * PAGE, (this.page() + 1) * PAGE));
  last = computed(() => Math.min(this.rows().length, (this.page() + 1) * PAGE));
  dates = computed<string[]>(() => (this.result()?.sessions || []).map((s: any) => s.date));
  lastDay = computed(() => this.dates()[this.dates().length - 1] || '');

  /** CE and PE totals, and how much of each side sits at its three largest strikes. */
  sides = computed(() => ['CE', 'PE'].map(type => {
    const c: any[] = (this.result()?.contracts || []).filter((x: any) => x.type === type);
    const sum = (k: string) => c.reduce((n, x) => n + (x[k] || 0), 0), oi = sum('end_oi');
    const top = [...c].filter(x => x.end_oi > 0).sort((a, b) => b.end_oi - a.end_oi).slice(0, 3);
    return { type, count: c.length, oi, change: sum('oi_change'), volume: sum('volume'), turnover: sum('turnover'),
      share: oi ? Math.round(top.reduce((n, x) => n + x.end_oi, 0) / oi * 100) : null, top: top.map(x => this.whole(x.strike, 2)).join(', ') };
  }).filter(s => s.count));
  pcr = computed(() => {
    const [ce, pe] = ['CE', 'PE'].map(t => this.sides().find(s => s.type === t));
    return ce?.oi && pe ? (pe.oi / ce.oi).toFixed(2) : null;
  });
  metricLabel = computed(() => this.metrics.find(m => m.key === this.metric())!.label);
  lists = computed(() => {
    const c: any[] = this.result()?.contracts || [], d: any[] = this.result()?.rows || [];
    const pick = (key: string, sign: number) => c.filter(x => x[key] * sign > 0).sort((a, b) => (b[key] - a[key]) * sign).slice(0, 5);
    const oi: Column = { key: 'end_oi', label: 'OI', kind: 'whole' }, change: Column = { key: 'oi_change', label: 'Change in OI', kind: 'whole' },
      price: Column = { key: 'price_change_pct', label: 'Price change %', kind: 'pct' };
    return [
      { title: 'Highest open interest', rows: pick('end_oi', 1), columns: [oi, change, price] },
      { title: 'Largest increase in OI', rows: pick('oi_change', 1), columns: [change, oi, price] },
      { title: 'Largest decrease in OI', rows: pick('oi_change', -1), columns: [change, oi, price] },
      { title: `Unusual volume (${UNUSUAL} times the average or more)`,
        rows: d.filter(x => x.avg_sessions >= 5 && x.avg_volume > 0 && x.volume >= UNUSUAL * x.avg_volume)
          .map(x => ({ ...x, times: x.volume / x.avg_volume })).sort((a, b) => b.times - a.times).slice(0, 10),
        columns: [{ key: 'date', label: 'Date', kind: 'date' }, { key: 'volume', label: 'Volume', kind: 'whole' }, { key: 'times', label: 'Times average', kind: 'num' }, change] as Column[] },
    ];
  });

  compareDates = computed(() => {
    const [a, b] = [this.dayA(), this.dayB()].sort();
    return this.dates().filter(d => this.between() ? d >= a && d <= b : d === a || d === b);
  });
  private byDay = computed(() => new Map<string, any>((this.result()?.rows || []).map((r: any) => [r.contract + r.date, r])));
  matrix = computed(() => {
    const key = this.compareKey(), days = this.compareDates(), all = this.dates();
    return [...(this.result()?.contracts || [])].sort((a: any, b: any) => a.type.localeCompare(b.type) || a.strike - b.strike).map((c: any) => {
      // A contract has no rows before its first trade; its OI was nil then.
      const started = all.find(d => this.byDay().has(c.contract + d)) || '';
      const value = (d: string, k: string) => this.byDay().get(c.contract + d)?.[k] ?? (d < started && k !== 'price' ? 0 : null);
      const oi = days.map(d => value(d, 'oi')), a = oi[0] ?? null, b = oi[oi.length - 1] ?? null;
      const moves = oi.slice(1).map((v, i) => v === null || oi[i] === null ? 0 : v - oi[i]), up = moves.some(m => m > 0), down = moves.some(m => m < 0);
      return { contract: c.contract, strike: c.strike, type: c.type, values: days.map(d => value(d, key)), change: a === null || b === null ? null : b - a,
        trend: up && down ? 'Up and down' : up ? 'Increasing' : down ? 'Decreasing' : 'Unchanged' };
    });
  });
  /** Where each side's open interest is centred on the two dates: the strike averaged by OI. */
  shifts = computed(() => {
    const days = this.compareDates(), a = days[0], b = days[days.length - 1];
    if (!a || a === b) return [];
    return ['CE', 'PE'].flatMap(type => {
      const centre = (d: string) => {
        let sum = 0, n = 0;
        for (const c of this.result()?.contracts || []) if (c.type === type) { const oi = this.byDay().get(c.contract + d)?.oi || 0; sum += oi * c.strike; n += oi; }
        return n ? sum / n : null;
      };
      const x = centre(a), y = centre(b);
      if (x === null || y === null) return [];
      const move = y - x, flat = Math.abs(move) < x * 0.005;
      return [{ type, text: `${type} open interest is centred at ₹${this.whole(y, 0)} on ${this.dmy(b)}, ` + (flat ? `about where it was on ${this.dmy(a)}.`
        : `${move > 0 ? 'up' : 'down'} from ₹${this.whole(x, 0)} on ${this.dmy(a)}: positions moved to ${move > 0 ? 'higher' : 'lower'} strikes.`) }];
    });
  });

  private plot = viewChild<ElementRef<HTMLCanvasElement>>('plot');
  private chart?: Chart;
  private timer?: ReturnType<typeof setTimeout>;
  /** Answers to an older question are dropped. */
  private turn = 0;
  private listedFor = '';

  constructor(public access: AccessService, private api: ApiService, private http: HttpClient, private theme: ThemeService) {
    effect(() => { this.theme.applied(); this.draw(this.plot()?.nativeElement, this.result()?.contracts || [], this.metric()); });
  }

  ngOnInit() {
    this.api.get<any>('/option-strikes/stocks').subscribe({
      next: r => { this.stocks.set(r.data.stocks); this.hint.set(r.data.stocks.length ? '' : r.data.message || 'No F&O stock is listed yet.'); if (this.symbol) this.typed(this.symbol); },
      error: e => this.error.set(this.words(e))
    });
  }

  ngOnDestroy() { clearTimeout(this.timer); this.turn++; this.chart?.destroy(); }

  typed(text: string) {
    this.symbol = text;
    const s = (text || '').trim().toUpperCase();
    if (s === this.listedFor) return;
    this.listedFor = ''; this.expiries.set([]); this.expiry = '';
    if (!this.stocks().some(x => x.symbol === s)) return;
    this.listedFor = s; this.loadingExpiries.set(true); this.hint.set(''); this.error.set('');
    this.api.get<any>('/option-strikes/expiries', { symbol: s }).subscribe({
      next: r => {
        if (this.listedFor !== s) return;
        this.loadingExpiries.set(false); this.expiries.set(r.data.expiries); this.hint.set(r.data.message || '');
        this.expiry = r.data.expiries.length > 1 ? 'ALL' : r.data.expiries[0] || '';
      },
      error: e => { if (this.listedFor === s) { this.loadingExpiries.set(false); this.listedFor = ''; this.error.set(this.words(e)); } }
    });
  }

  openTab(key: string) { this.oneTab.set(key); this.page.set(0); }

  pick(scope: 'one' | 'all') {
    if (scope === this.scope()) return;
    clearTimeout(this.timer); this.turn++; this.running.set(false);
    this.scope.set(scope); this.clear(); this.error.set(''); this.hint.set(''); this.expiries.set([]); this.expiry = ''; this.results.set([]); this.scan.set(null); this.scanRows.set([]);
    if (scope === 'one') { this.listedFor = ''; this.typed(this.symbol); return; }
    this.loadingExpiries.set(true);
    this.api.get<any>('/option-strikes/first-trades/expiries').subscribe({
      next: r => {
        if (this.scope() !== 'all') return;
        this.loadingExpiries.set(false); this.expiries.set(r.data.expiries); this.hint.set(r.data.message || '');
        this.expiry = r.data.expiries[r.data.expiries.length - 1] || '';
      },
      error: e => { if (this.scope() === 'all') { this.loadingExpiries.set(false); this.error.set(this.words(e)); } }
    });
  }

  private askAll(q: Record<string, string>, n: number, action: string) {
    const p: Record<string, string | number> = { ...q, action };
    if (!action) p['have'] = this.scanRows().length;
    this.api.get<any>('/option-strikes/first-trades', p).subscribe({
      next: r => {
        if (n !== this.turn) return;
        const d = r.data;
        this.scan.set(d); this.done.set(d.done); this.total.set(d.total);
        if (d.rows) this.scanRows.set(d.rows);
        this.running.set(d.status === 'RUNNING');
        if (this.running()) this.timer = setTimeout(() => this.askAll(q, n, ''), 2500);
      },
      error: e => { if (n === this.turn) { this.running.set(false); this.error.set(this.words(e)); } }
    });
  }

  stopScan() { clearTimeout(this.timer); this.askAll(this.asked, ++this.turn, 'stop'); }

  search() {
    if (!this.from || !this.to) return this.error.set('Choose both activity dates.');
    if (this.to < this.from) return this.error.set('The end date is before the start date.');
    if (this.scope() === 'all') {
      const n = ++this.turn;
      clearTimeout(this.timer);
      this.asked = { expiry: this.expiry, from: this.from, to: this.to, type: this.type };
      this.error.set(''); this.scan.set(null); this.scanRows.set([]); this.page.set(0); this.done.set(0); this.total.set(0); this.running.set(true);
      return this.askAll(this.asked, n, 'start');
    }
    const q: Record<string, string> = { symbol: this.symbol.trim().toUpperCase(), expiry: this.expiry, from: this.from, to: this.to, type: this.type };
    if (this.strike) q['strike'] = String(this.strike);
    this.run(q);
  }

  /** Contracts already read are not asked for again. */
  retry() { this.run(this.asked); }

  /** One expiry after another, the furthest first; each is on screen as soon as it is read. */
  private run(q: Record<string, string>) {
    clearTimeout(this.timer);
    const n = ++this.turn, list = q['expiry'] === 'ALL' ? [...this.expiries()].reverse() : [q['expiry']];
    this.asked = q; this.error.set(''); this.results.set([]); this.shown.set(''); this.page.set(0); this.running.set(true);
    this.next(q, n, list);
  }

  private next(q: Record<string, string>, n: number, list: string[]) {
    if (!list.length) { this.running.set(false); return; }
    this.done.set(0); this.total.set(0);
    this.reading.set(q['expiry'] === 'ALL' ? this.month(list[0]) : '');
    this.ask({ ...q, expiry: list[0] }, n, true, () => this.next(q, n, list.slice(1)));
  }

  private ask(q: Record<string, string>, n: number, start: boolean, then: () => void) {
    this.api.get<any>('/option-strikes/search', start ? { ...q, start: 'true' } : q).subscribe({
      next: r => {
        if (n !== this.turn) return;
        const d = r.data;
        if (d.status === 'RUNNING') {
          this.done.set(d.done); this.total.set(d.total);
          this.timer = setTimeout(() => this.ask(q, n, false, then), 1200);
          return;
        }
        for (const x of d.rows) { x.symbol = d.symbol; x.expiry = d.expiry; }
        this.results.set([...this.results(), d].sort((a, b) => a.expiry.localeCompare(b.expiry)));
        const days = this.results().flatMap(x => x.sessions.map((s: any) => s.date)).sort();
        this.dayA.set(days[0] || ''); this.dayB.set(days[days.length - 1] || '');
        then();
      },
      error: e => { if (n === this.turn) { this.running.set(false); this.error.set(this.words(e)); } }
    });
  }

  private words(e: any): string { return e.error?.message || 'The server did not answer. Try again.'; }

  private allows(r: any, oi: number | null): boolean {
    const least = (min: number | null, v: number | null) => min === null || v !== null && v >= min;
    return least(this.minOiChange(), r.oi_change) && least(this.minVolume(), r.volume) && least(this.minOi(), oi) && least(this.minTurnover(), r.turnover)
      && (!this.buildup() || r.buildup === this.buildup());
  }

  clear() { this.find.set(''); this.minOiChange.set(null); this.minVolume.set(null); this.minOi.set(null); this.minTurnover.set(null); this.buildup.set(''); this.page.set(0); }

  sortBy(c: Column) {
    const s = this.sort();
    this.sorts.set({ ...this.sorts(), [this.tab()]: { key: c.key, desc: s.key === c.key ? !s.desc : !['text', 'buildup'].includes(c.kind) } });
    this.page.set(0);
  }

  right(c: Column): boolean { return !['text', 'date', 'buildup'].includes(c.kind); }
  signed(c: Column): boolean { return c.kind === 'pct' && c.key !== 'distance_pct' || c.key === 'oi_change'; }
  badge(b: string): string {
    return ({ LONG_BUILDUP: 'badge-green', SHORT_BUILDUP: 'badge-red', SHORT_COVERING: 'badge-blue', LONG_UNWINDING: 'badge-orange' } as Record<string, string>)[b] || 'badge-slate';
  }
  dmy(d: string): string { return d ? `${d.slice(8, 10)}-${d.slice(5, 7)}-${d.slice(0, 4)}` : ''; }
  month(d: string): string { return d ? `${MONTHS[+d.slice(5, 7) - 1]} ${d.slice(0, 4)}` : ''; }
  whole(v: number, max = 0): string { return Number(v).toLocaleString('en-IN', { maximumFractionDigits: max }); }
  plus(v: number): string { return (v > 0 ? '+' : '') + this.whole(v); }
  names(list: string[]): string { return list.length > 12 ? list.slice(0, 12).join(', ') + ` and ${list.length - 12} more` : list.join(', '); }
  spot(d: string): string { const v = (this.result()?.sessions || []).find((s: any) => s.date === d)?.underlying; return v == null ? '-' : this.money(v); }
  private money(v: number): string { return Number(v).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 }); }

  cell(r: any, c: Column): string {
    const v = r[c.key];
    if (v === null || v === undefined) return '-';
    switch (c.kind) {
      case 'date': return this.dmy(v);
      case 'whole': return c.key === 'oi_change' ? this.plus(v) : this.whole(v, c.key === 'lots' ? 2 : 0);
      case 'rupees': return '₹' + this.whole(v);
      case 'price': return '₹' + this.money(v);
      case 'pct': return (v > 0 ? '+' : '') + this.money(v) + '%';
      case 'num': return this.money(v);
      case 'fine': return String(v);
      default: return String(v);
    }
  }

  private draw(el: HTMLCanvasElement | undefined, contracts: any[], key: string) {
    this.chart?.destroy(); this.chart = undefined;
    if (!el || !contracts.length) return;
    const strikes = [...new Set<number>(contracts.map(c => c.strike))].sort((a, b) => a - b);
    const css = (n: string) => this.theme.cssVar(n), name = (v: number) => this.whole(v, 2);
    const short = (v: number) => { const a = Math.abs(v); return a >= 1e7 ? this.whole(v / 1e7, 2) + ' Cr' : a >= 1e5 ? this.whole(v / 1e5, 2) + ' L' : this.whole(v, 2); };
    this.chart = new Chart(el, {
      type: 'bar',
      data: {
        labels: strikes.map(name),
        datasets: ['CE', 'PE'].filter(t => contracts.some(c => c.type === t)).map(t => ({
          label: t, data: strikes.map(s => contracts.find(c => c.type === t && c.strike === s)?.[key] ?? null),
          backgroundColor: css(t === 'CE' ? '--series-ce' : '--series-pe'), borderRadius: 4, maxBarThickness: 22, categoryPercentage: .7, barPercentage: .9 }))
      },
      options: {
        responsive: true, maintainAspectRatio: false, animation: false, interaction: { mode: 'index', intersect: false },
        plugins: { legend: { display: false }, tooltip: { callbacks: { title: i => 'Strike ₹' + i[0].label, label: i => ` ${i.dataset.label}: ${key === 'oi_change' ? this.plus(i.parsed.y ?? 0) : this.whole(i.parsed.y ?? 0)} shares` } } },
        scales: {
          x: { grid: { display: false }, ticks: { color: css('--text-muted') }, title: { display: true, text: 'Strike (₹)', color: css('--text-muted') } },
          y: { grid: { color: css('--border') }, border: { display: false }, ticks: { color: css('--text-muted'), maxTicksLimit: 6, callback: v => short(Number(v)) } }
        }
      }
    });
  }

  download(format: string) {
    this.saving.set(format); this.error.set('');
    const all = this.scope() === 'all', first = this.tab() === 'first', q: Record<string, string> = { ...this.asked, format,
      expiries: all ? this.asked['expiry'] : this.results().filter(x => !this.view() || x.expiry === this.view()).map(x => x.expiry).join(',') };
    delete q['expiry'];
    const more = { minOiChange: this.minOiChange(), minVolume: this.minVolume(), minOi: this.minOi(), minTurnover: this.minTurnover(), buildup: this.buildup() || null };
    if (!first) for (const [k, v] of Object.entries(more)) if (v !== null) q[k] = String(v);
    this.http.get(`${environment.apiUrl}/option-strikes/export${first ? '/first-trades' : ''}`, { params: new HttpParams({ fromObject: q }), responseType: 'blob', observe: 'response' }).subscribe({
      next: r => {
        this.saving.set('');
        const name = /filename="?([^";]+)/.exec(r.headers.get('Content-Disposition') || '')?.[1] || `options.${format}`;
        const url = URL.createObjectURL(r.body!), a = document.createElement('a');
        a.href = url; a.download = name; a.click();
        setTimeout(() => URL.revokeObjectURL(url), 10_000);
      },
      error: async e => {
        this.saving.set('');
        let text = 'The download did not finish. Nothing was saved; please try again.';
        try { text = JSON.parse(await e.error.text()).message || text; } catch { /* no answer to read */ }
        this.error.set(text);
      }
    });
  }
}
