import { Component, OnDestroy, OnInit, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../../core/services/api.service';
import { AuthService } from '../../../core/services/auth.service';
import {
  McapSegment, categoryLabel, defaultSegment, errorText, fileToBase64, inr, inrInt, listParams, segmentTag, selectable
} from './market-cap.logic';

type Tab = 'companies' | 'detail' | 'backfill' | 'segments';

/**
 * Data Warehouse section 11: Market Capitalisation. Everything comes from our own server; the browser never
 * calls NSE or AMFI. A switched-off segment is shown greyed out and nothing is requested for it.
 */
@Component({
  selector: 'app-market-cap-section',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    :host { display:block; }
    .mc-tabs { display:flex; gap:4px; border-bottom:1px solid var(--border); margin:4px 0 12px; overflow-x:auto; }
    .mc-tabs button { background:none; border:0; border-bottom:2px solid transparent; color:var(--text-2); padding:8px 12px; font:inherit; cursor:pointer; white-space:nowrap; }
    .mc-tabs button.on { color:var(--primary-text); border-color:var(--primary-text); }
    .seg { display:flex; gap:6px; flex-wrap:wrap; margin-bottom:10px; }
    .chip { border:1px solid var(--border); background:var(--surface-raised); color:var(--text-2); border-radius:999px; padding:5px 12px; font:inherit; font-size:13px; cursor:pointer; display:inline-flex; gap:6px; align-items:center; }
    .chip.on { background:var(--primary-soft); border-color:var(--primary-soft-border); color:var(--primary-text); font-weight:600; }
    .chip:disabled { opacity:.45; cursor:not-allowed; }
    .chip .tag { font-size:10.5px; border:1px solid var(--border-strong); border-radius:4px; padding:0 4px; color:var(--text-muted); }
    .bar { display:flex; gap:8px; flex-wrap:wrap; align-items:center; margin-bottom:10px; }
    .bar input, .bar select { background:var(--surface-sunken); color:var(--text); border:1px solid var(--border); border-radius:8px; padding:7px 10px; font:inherit; font-size:13px; }
    .bar input[type=search] { flex:1 1 220px; max-width:340px; min-width:0; }
    .meta { font-size:12px; color:var(--text-muted); margin-left:auto; }
    .tw { overflow:auto; border:1px solid var(--border); border-radius:8px; }
    table { border-collapse:collapse; width:100%; font-size:13px; }
    th, td { padding:8px 10px; text-align:right; white-space:nowrap; border-bottom:1px solid var(--border); }
    th { background:var(--table-head, var(--surface-raised)); color:var(--text-2); font-weight:600; position:sticky; top:0; cursor:pointer; user-select:none; }
    th.l, td.l { text-align:left; }
    tbody tr.k:hover td { background:var(--surface-hover); cursor:pointer; }
    .cat { display:inline-block; padding:1px 8px; border-radius:999px; font-size:11.5px; font-weight:600; border:1px solid var(--border); color:var(--text-muted); }
    .cat.LARGE { color:#93c5fd; border-color:#2a4a8a; background:#16274a; }
    .cat.MID { color:var(--warning-text); border-color:var(--warning-border); background:var(--warning-soft); }
    .cat.SMALL { color:var(--success-text); border-color:var(--success-border); background:var(--success-soft); }
    .diff { color:var(--danger-text); font-size:11px; margin-left:4px; }
    .pg { display:flex; gap:8px; align-items:center; justify-content:flex-end; margin-top:10px; font-size:13px; color:var(--text-muted); }
    .grid { display:grid; grid-template-columns:repeat(4, minmax(0,1fr)); gap:10px; }
    .kv { background:var(--surface-sunken); border:1px solid var(--border); border-radius:8px; padding:10px; }
    .kv span { font-size:12px; color:var(--text-muted); display:block; } .kv b { font-size:16px; }
    .ok { color:var(--success-text); } .bad { color:var(--danger-text); } .warn { color:var(--warning-text); } .mut { color:var(--text-muted); }
    .msg { border-radius:8px; padding:10px 12px; font-size:13px; margin:8px 0; border:1px solid; }
    .msg.err { background:var(--danger-soft); border-color:var(--danger-border); color:var(--danger-text); }
    .msg.warn { background:var(--warning-soft); border-color:var(--warning-border); color:var(--warning-text); }
    .msg.info { background:var(--surface-sunken); border-color:var(--border); color:var(--text-2); }
    .state { border:1px dashed var(--border-strong); border-radius:8px; padding:22px; text-align:center; color:var(--text-muted); font-size:13px; }
    .days { display:grid; grid-template-columns:repeat(auto-fill, minmax(34px,1fr)); gap:4px; }
    .d { height:30px; border-radius:5px; font-size:10.5px; display:flex; align-items:center; justify-content:center; border:1px solid; }
    .d.LOADED { background:var(--success-soft); border-color:var(--success-border); color:var(--success-text); }
    .d.MISSING { background:var(--surface-raised); border-color:var(--border-strong); color:var(--text-muted); border-style:dashed; }
    table.gaps { width:100%; border-collapse:collapse; font-size:13px; }
    table.gaps th, table.gaps td { text-align:left; padding:6px 10px; border-bottom:1px solid var(--border); white-space:nowrap; }
    .d.FAILED { background:var(--danger-soft); border-color:var(--danger-border); color:var(--danger-text); }
    .mon { font-size:12px; color:var(--text-muted); margin:10px 0 4px; }
    .two { display:grid; grid-template-columns:1fr 1fr; gap:12px; }
    .drop { border:2px dashed var(--border-strong); border-radius:10px; padding:16px; text-align:center; color:var(--text-muted); font-size:13px; }
    .drop.over { border-color:var(--primary-text); }
    .prog { height:8px; border-radius:999px; background:var(--surface-raised); overflow:hidden; margin:8px 0; }
    .prog i { display:block; height:100%; background:var(--primary); }
    textarea { width:100%; background:var(--surface-sunken); color:var(--text); border:1px solid var(--border); border-radius:8px; padding:8px; font:inherit; min-height:52px; }
    code { font-size:12px; overflow-wrap:anywhere; }
    @media (max-width: 900px) {
      .grid { grid-template-columns:repeat(2, minmax(0,1fr)); } .two { grid-template-columns:1fr; }
      .bar input[type=search] { flex-basis:100%; max-width:none; } .meta { margin-left:0; }
    }
  `],
  template: `
  <div class="mc-tabs" role="tablist">
    <button [class.on]="tab === 'companies'" (click)="go('companies')">Companies</button>
    <button [class.on]="tab === 'detail'" (click)="go('detail')">Company detail</button>
    <button [class.on]="tab === 'backfill'" (click)="go('backfill')">Backfill</button>
    <button [class.on]="tab === 'segments'" (click)="go('segments')">Segments</button>
  </div>

  @if (segError) { <div class="msg err">Could not load the segments. {{ segError }} <button class="btn btn-secondary" (click)="loadSegments()">Try again</button></div> }
  @if (tab !== 'segments') {
    <div class="seg" aria-label="Segment">
      @for (s of segments; track s.code) {
        <button class="chip" [class.on]="segment === s.code" [disabled]="!isSelectable(s)" (click)="pickSegment(s)"
                [title]="isSelectable(s) ? s.label : (s.note || (s.label + ' is switched off. No data is requested.'))"
                [attr.data-seg]="s.code">
          {{ s.label }} @if (tagOf(s)) { <span class="tag">{{ tagOf(s) }}</span> }
        </button>
      }
    </div>
    @if (!segLoading && !segment && !segError) { <div class="state">No segment has market cap switched on. Ask a Super Admin to run a test and switch NSE cash on in Segments.</div> }
  }

  <!-- ───────────────────────── Companies ───────────────────────── -->
  @if (tab === 'companies' && segment) {
    <div class="bar">
      <input type="search" placeholder="Search symbol, company or ISIN" [(ngModel)]="search" (keyup.enter)="loadList(0)" (search)="loadList(0)">
      <select [(ngModel)]="category" (change)="loadList(0)" aria-label="Category">
        <option value="">All categories</option><option value="LARGE">Large cap</option><option value="MID">Mid cap</option><option value="SMALL">Small cap</option>
      </select>
      <select [(ngModel)]="categoryType" (change)="loadList(0)" aria-label="Which category">
        <option value="official">Official (AMFI) category</option><option value="indicative">Our indicative category</option>
      </select>
      <input type="date" [(ngModel)]="date" (change)="loadList(0)" aria-label="Trade date">
      <button class="btn btn-secondary" (click)="loadList(0)">Search</button>
      <button class="btn btn-secondary" (click)="exportCsv()" [disabled]="!list?.rows?.length">Export</button>
    </div>
    @if (list?.latestFailure; as f) {
      <div class="msg warn">The run for {{ f.trade_date }} failed ({{ f.error_code }}): {{ f.message }} Showing the last released day.</div>
    }
    @if (list?.run; as r) {
      <div class="meta" style="margin:-4px 0 8px; text-align:right;">
        Trade date {{ r.trade_date }} · released {{ r.finished_at | date:'dd-MM HH:mm' }} IST · coverage {{ r.coverage_pct }}% ·
        largest difference from NSE {{ r.max_diff_pct | number:'1.0-6' }}%
        @if (list.ranking; as k) { · six-month average from {{ k.days }} of {{ k.period_days }} trading days
          @if (k.days < k.period_days) { <span class="warn">(incomplete; backfill the missing days)</span> }
          · AMFI list {{ k.amfi_as_on || 'not uploaded' }} }
      </div>
    }
    @if (listLoading) { <div class="state">Loading market caps…</div> }
    @else if (listError) { <div class="msg err">Could not load market caps. {{ listError }} <button class="btn btn-secondary" (click)="loadList(page)">Try again</button></div> }
    @else if (list && !list.run) { <div class="state">No released day yet in {{ segment }}. Load NSE's files on the Backfill tab.</div> }
    @else if (list && !list.rows?.length) { <div class="state">No companies match{{ search ? ' “' + search + '”' : '' }}{{ category ? ' in ' + catLabel(category) : '' }}. Clear the search or pick another category.</div> }
    @else if (list) {
      <div class="tw"><table>
        <thead><tr>
          <th class="l" (click)="sortBy('symbol')">Symbol{{ arrow('symbol') }}</th>
          <th class="l" (click)="sortBy('company')">Company{{ arrow('company') }}</th>
          <th (click)="sortBy('close')">Close (₹){{ arrow('close') }}</th>
          <th (click)="sortBy('mcap')">Market cap (₹ cr){{ arrow('mcap') }}</th>
          <th class="l" (click)="sortBy('official')">Official (AMFI){{ arrow('official') }}</th>
          <th class="l" (click)="sortBy('indicative')">Indicative{{ arrow('indicative') }}</th>
          <th (click)="sortBy('date')">Trade date</th>
        </tr></thead>
        <tbody>
          @for (r of list.rows; track r.isin) {
            <tr class="k" (click)="openDetail(r.symbol)">
              <td class="l"><b>{{ r.symbol }}</b></td><td class="l">{{ r.company }}</td>
              <td>{{ fmt(r.close_price) }}</td><td>{{ fmt(r.mcap_cr) }}</td>
              <td class="l"><span class="cat {{ r.official_category }}">{{ catLabel(r.official_category) }}</span></td>
              <td class="l"><span class="cat {{ r.indicative_category }}">{{ catLabel(r.indicative_category) }}</span>
                @if (r.official_category && r.indicative_category && r.official_category !== r.indicative_category) { <span class="diff">differs</span> }</td>
              <td>{{ r.run_date }}</td>
            </tr>
          }
        </tbody>
      </table></div>
      <div class="pg"><span>{{ page * size + 1 }}–{{ min(list.total, page * size + size) }} of {{ fmtInt(list.total) }} companies</span>
        <button class="btn btn-secondary" [disabled]="page === 0" (click)="loadList(page - 1)">Previous</button>
        <button class="btn btn-secondary" [disabled]="(page + 1) * size >= list.total" (click)="loadList(page + 1)">Next</button></div>
    }
  }

  <!-- ───────────────────────── Company detail ───────────────────────── -->
  @if (tab === 'detail' && segment) {
    <div class="bar"><input type="search" placeholder="Symbol, e.g. RELIANCE" [(ngModel)]="detailSymbol" (keyup.enter)="loadDetail()">
      <button class="btn btn-secondary" (click)="loadDetail()">Show</button></div>
    @if (detailLoading) { <div class="state">Loading…</div> }
    @else if (detailError) { <div class="msg err">{{ detailError }}</div> }
    @else if (!detail) { <div class="state">Pick a company on the Companies tab, or type its symbol.</div> }
    @else {
      <div class="bar"><b style="font-size:16px;">{{ detail.symbol }} · {{ detail.company_name || detail.symbol }}</b>
        <span class="meta">{{ segment }} · ISIN {{ detail.isin }} · series {{ detail.series }}</span></div>
      <div class="grid">
        <div class="kv"><span>Close (₹), {{ detail.trade_date }}</span><b>{{ fmt(detail.close_price) }}</b>
          @if (detail.last_trade_date && detail.last_trade_date !== detail.trade_date) { <span class="warn">last traded {{ detail.last_trade_date }}</span> }</div>
        <div class="kv"><span>Issued shares</span><b>{{ fmtInt(detail.issued_shares) }}</b></div>
        <div class="kv"><span>Market cap (₹ cr)</span><b>{{ fmt(detail.mcap_cr) }}</b><span>NSE's figure {{ fmt(detail.published_mcap_cr) }}</span></div>
        <div class="kv"><span>Six-month average (₹ cr) from {{ detail.period_start }}</span><b>{{ fmt(detail.avg_mcap_cr) }}</b>
          <span [class.warn]="detail.days < detail.period_days">{{ detail.days }} of {{ detail.period_days }} trading days</span></div>
        <div class="kv"><span>Rank (indicative)</span><b>{{ detail.rank ?? '–' }}</b></div>
        <div class="kv"><span>Indicative category</span><b><span class="cat {{ detail.category }}">{{ catLabel(detail.category) }}</span></b></div>
        <div class="kv"><span>Official AMFI category{{ detail.amfi_as_on ? ' (list of ' + detail.amfi_as_on + ')' : '' }}</span>
          <b><span class="cat {{ detail.official_category }}">{{ detail.amfi_as_on ? catLabel(detail.official_category) : 'AMFI list not uploaded' }}</span></b>
          @if (detail.official_rank) { <span>AMFI rank {{ detail.official_rank }}</span> }</div>
        <div class="kv"><span>Validation</span><b [class.ok]="detailPassed()" [class.bad]="!detailPassed()">{{ detailPassed() ? 'Within ' + 'tolerance of NSE' : 'Check failed' }}</b>
          <span>difference {{ detail.diff_pct | number:'1.0-6' }}%</span></div>
      </div>
      <h3 style="font-size:14px; margin:14px 0 6px;">Checks for {{ detail.trade_date }}</h3>
      <div class="tw"><table><thead><tr><th class="l">Check</th><th>Ours</th><th>Published</th><th>Difference %</th><th class="l">Result</th></tr></thead><tbody>
        @for (v of detail.validation; track $index) {
          <tr><td class="l">{{ v.code }}</td><td>{{ v.ours === null ? '–' : fmt(v.ours) }}</td><td>{{ v.published === null ? '–' : fmt(v.published) }}</td>
            <td>{{ v.diff_pct === null ? '–' : (v.diff_pct | number:'1.0-6') }}</td><td class="l" [class.ok]="v.passed" [class.bad]="!v.passed" style="white-space:normal;">{{ v.message }}</td></tr>
        }
      </tbody></table></div>
      <p class="mut" style="font-size:12px;">Market cap (₹ cr) = NSE close × issued shares ÷ 1,00,00,000. Ranks use the unrounded six-month average: 1–100 Large, 101–250 Mid, 251+ Small.</p>
    }
  }

  <!-- ───────────────────────── Backfill ───────────────────────── -->
  @if (tab === 'backfill' && segment) {
    @if (bfLoading && !bf) { <div class="state">Loading the calendar…</div> }
    @if (bfError) { <div class="msg err">{{ bfError }}</div> }
    <div class="bar" style="margin-bottom:10px;">
      <label>From <input type="date" [(ngModel)]="bfFrom" [max]="bfTo || null"></label>
      <label>To <input type="date" [(ngModel)]="bfTo" [min]="bfFrom || null"></label>
      <button class="btn btn-secondary" [disabled]="bfLoading || !bfFrom || !bfTo" (click)="showPeriod()">Show gaps</button>
      <button class="btn btn-secondary" [disabled]="bfLoading" (click)="sixMonths()">Ranking period</button>
    </div>
    @if (bf) {
      <div class="grid" style="margin-bottom:10px;">
        <div class="kv"><span>Trading days {{ bf.from }} to {{ bf.to }}</span><b>{{ bf.days.length }}</b></div>
        <div class="kv"><span>Stored and validated</span><b class="ok">{{ bf.loaded }}</b></div>
        <div class="kv"><span>Not stored</span><b>{{ bf.missing }}</b></div>
        <div class="kv"><span>Partly stored (files in, failed a check)</span><b class="bad">{{ bf.failed }}</b></div>
      </div>
      @if (gaps().length === 0) {
        <div class="state">Every trading day from {{ bf.from }} to {{ bf.to }} is stored and validated.</div>
      } @else {
        <div class="mut" style="font-size:12px;">Only the days that need loading are listed. Weekends and NSE holidays (from our holiday calendar) are left out.</div>
        <div class="tw" style="max-height:360px;">
          <table class="gaps">
            <thead><tr><th>Date</th><th>Day</th><th>State</th><th>Why</th></tr></thead>
            <tbody>@for (d of gaps(); track d.date) {
              <tr><td>{{ d.date }}</td><td>{{ weekday(d.date) }}</td>
                <td><span class="d {{ d.status }}" style="display:inline-flex;height:auto;padding:2px 8px;">{{ d.status === 'FAILED' ? 'Partly stored' : 'Not stored' }}</span></td>
                <td class="mut">{{ d.reason || (d.status === 'MISSING' ? 'No NSE file received for this day.' : '') }}</td></tr>
            }</tbody>
          </table>
        </div>
      }
      <div class="two" style="margin-top:14px;">
        <div class="panel" style="padding:12px;">
          <b>1. Fetch missing days from NSE</b>
          <p class="mut" style="font-size:12.5px;">Asks NSE's public archive for the missing days only, one at a time. If NSE refuses a file the day stays Missing with the reason; upload it instead.</p>
          <div class="mut" style="font-size:12px;">For the period above: {{ bfFrom }} to {{ bfTo }}.</div>
          @if (canLoad) {
            <div class="bar"><button class="btn btn-primary" [disabled]="busy || running()" (click)="startFetch()">Fetch missing days</button>
              @if (running()) { <button class="btn btn-secondary" style="color:var(--danger-text);" (click)="stopFetch()">Stop</button> }</div>
          } @else { <div class="mut" style="font-size:12px;">Only administrators can load data.</div> }
          @if (bf.job; as j) {
            <div style="font-size:13px;"><b>{{ j.status === 'RUNNING' ? 'Running' : j.status }}:</b> {{ j.days_done }} of {{ j.days_total }} days
              @if (j.current_day) { · now {{ j.current_day }} } @if (j.stop_requested && j.status === 'RUNNING') { · stopping after this day }</div>
            <div class="prog"><i [style.width.%]="j.days_total ? (100 * j.days_done / j.days_total) : 0"></i></div>
            @if (j.message) { <div class="mut" style="font-size:12px;">{{ j.message }}</div> }
          }
        </div>
        <div class="panel" style="padding:12px;">
          <b>2. Upload NSE files by hand</b>
          @if (canLoad) {
            <div class="drop" [class.over]="dragOver" (dragover)="$event.preventDefault(); dragOver = true" (dragleave)="dragOver = false" (drop)="onDrop($event)">
              <b>Drop files here</b> or <label style="text-decoration:underline; cursor:pointer;">choose files<input type="file" multiple hidden accept=".zip,.csv" (change)="onPick($event)"></label><br>
              PRddmmyy.zip, or MCAPddmmyyyy.csv with sec_bhavdata_full_ddmmyyyy.csv. Many days at once is fine.</div>
            <p class="mut" style="font-size:12.5px;">Market-cap files only. For industry data: <a routerLink="/data-warehouse/market-data" fragment="industry" style="text-decoration:underline; font-weight:600;">Upload industry data</a></p>
            <p class="mut" style="font-size:12.5px;">Or copy them to the server's drop folder <code>{{ bf.dropFolder }}</code>; the evening job reads it, or
              <button class="btn btn-secondary" [disabled]="busy" (click)="scanDrop()">Scan drop folder now</button></p>
          } @else { <div class="mut" style="font-size:12px;">Only administrators can load data.</div> }
          @if (busy) { <div class="state" style="padding:10px;">Working… each file is checked before it is stored.</div> }
          @if (actionError) { <div class="msg err">{{ actionError }}</div> }
          @if (outcomes.length) {
            <div class="tw" style="margin-top:8px;"><table><thead><tr><th class="l">File</th><th class="l">Day</th><th class="l">Result</th></tr></thead><tbody>
              @for (o of outcomes; track $index) { <tr><td class="l">{{ o.file }}</td><td class="l">{{ o.tradeDate || '–' }}</td>
                <td class="l" [class.ok]="o.result === 'LOADED'" [class.bad]="o.result === 'FAILED' || o.result === 'REFUSED'" style="white-space:normal;">{{ o.result }}: {{ o.message }}</td></tr> }
            </tbody></table></div>
          }
        </div>
      </div>
      <h3 style="font-size:14px; margin:14px 0 6px;">Files received</h3>
      @if (!bf.files?.length) { <div class="state">No files received yet.</div> }
      @else {
        <div class="tw"><table><thead><tr><th class="l">Received (IST)</th><th class="l">File</th><th class="l">How</th><th class="l">Trade date</th><th class="l">Result</th></tr></thead><tbody>
          @for (f of bf.files; track f.id) { <tr><td class="l">{{ f.received_at | date:'dd-MM-yyyy HH:mm' }}</td><td class="l">{{ f.file_name }}</td><td class="l">{{ via(f.received_via) }}</td>
            <td class="l">{{ f.trade_date || '–' }}</td><td class="l" [class.ok]="f.status === 'LOADED'" [class.bad]="f.status === 'FAILED' || f.status === 'REFUSED'" style="white-space:normal; min-width:260px;">{{ f.status }}{{ f.message ? ': ' + f.message : '' }}</td></tr> }
        </tbody></table></div>
        <div class="pg"><span>{{ bf.filesPage * bf.filesSize + 1 }}–{{ min(bf.filesTotal, (bf.filesPage + 1) * bf.filesSize) }} of {{ fmtInt(bf.filesTotal) }} files · page {{ bf.filesPage + 1 }} of {{ filePages() }}</span>
          <button class="btn btn-secondary" [disabled]="bf.filesPage === 0" (click)="goFiles(0)">First</button>
          <button class="btn btn-secondary" [disabled]="bf.filesPage === 0" (click)="goFiles(bf.filesPage - 1)">Previous</button>
          <button class="btn btn-secondary" [disabled]="bf.filesPage + 1 >= filePages()" (click)="goFiles(bf.filesPage + 1)">Next</button>
          <button class="btn btn-secondary" [disabled]="bf.filesPage + 1 >= filePages()" (click)="goFiles(filePages() - 1)">Last</button></div>
      }
      @if (canLoad) {
        <div class="bar" style="margin-top:12px;"><button class="btn btn-secondary" [disabled]="busy || !bf.loaded" (click)="recompute()">Recompute six-month averages and ranks</button>
          <span class="meta">{{ bf.missing + bf.failed ? (bf.missing + bf.failed) + ' day(s) still Missing or Failed: the average is shown as incomplete.' : 'Every day of the period is in.' }}</span></div>
        @if (recomputeMsg) { <div class="msg info">{{ recomputeMsg }}</div> }
      }
    }
  }

  <!-- ───────────────────────── Segments ───────────────────────── -->
  @if (tab === 'segments') {
    <p class="mut" style="font-size:13px; margin-top:0;">One switch per segment, the same one System Settings uses. Only the Super Admin can change it; a reason is required and kept in the audit log. A segment can be switched on only when it has a file reader, a validation source and a passed test run.</p>
    @if (segLoading) { <div class="state">Loading segments…</div> }
    @else {
      <div class="tw"><table><thead><tr><th class="l">Segment</th><th class="l">On</th><th class="l">File reader</th><th class="l">Checked against</th><th class="l">Last passed test run</th><th class="l">Market cap</th>@if (superAdmin) { <th class="l"></th> }</tr></thead><tbody>
        @for (s of segments; track s.code) {
          <tr><td class="l">{{ s.label }}</td><td class="l" [class.ok]="s.enabled" [class.mut]="!s.enabled">{{ s.enabled ? 'On' : 'Off' }}</td>
            <td class="l">{{ s.mcapReader || 'None' }}</td><td class="l" style="white-space:normal; min-width:180px;">{{ s.validationSource || '–' }}</td>
            <td class="l">{{ s.testPassedAt ? (s.testPassedAt | date:'dd-MM-yyyy HH:mm') : 'Never' }}</td>
            <td class="l">{{ s.mcapActive ? ('Last released ' + (s.lastReleased || 'none yet')) : (s.enabled ? 'No reader: skipped' : 'Off: nothing runs') }}</td>
            @if (superAdmin) { <td class="l"><button class="btn btn-secondary" (click)="askToggle(s)">{{ s.enabled ? 'Switch off' : 'Switch on' }}</button>
              @if (s.mcapReader) { <button class="btn btn-secondary" style="margin-left:6px;" (click)="testFor = s; testError = ''; testResult = null">Test run</button> } </td> }
          </tr>
        }
      </tbody></table></div>
      @if (pending; as p) {
        <div class="panel" style="padding:12px; margin-top:12px;">
          <b>{{ p.enabled ? 'Switch on' : 'Switch off' }} {{ p.seg.label }}</b>
          <div class="mut" style="font-size:13px; margin:6px 0;">Reason (required)</div>
          <textarea [(ngModel)]="reason"></textarea>
          <div class="bar" style="margin-top:8px;"><button class="btn btn-primary" [disabled]="busy || reason.trim().length < 5" (click)="confirmToggle()">{{ p.enabled ? 'Switch on' : 'Switch off' }}</button>
            <button class="btn btn-secondary" (click)="pending = null; toggleError = ''">Cancel</button></div>
          @if (toggleError) { <div class="msg err"><b>Refused by the server.</b> {{ toggleError }}</div> }
        </div>
      }
      @if (testFor; as t) {
        <div class="panel" style="padding:12px; margin-top:12px;">
          <b>Test run for {{ t.label }}</b>
          <p class="mut" style="font-size:12.5px;">Every check runs on one day's NSE file, and nothing is released. A pass is what allows the segment to be switched on.</p>
          <input type="file" multiple accept=".zip,.csv" (change)="runTest($event, t)">
          @if (busy) { <div class="mut">Checking…</div> }
          @if (testError) { <div class="msg err">{{ testError }}</div> }
          @if (testResult; as r) { <div class="msg" [class.info]="r.status === 'TEST_PASSED'" [class.err]="r.status !== 'TEST_PASSED'">{{ r.status }} for run {{ r.runId }}: {{ r.message }}</div> }
        </div>
      }
    }
  }
  `,
})
export class MarketCapSectionComponent implements OnInit, OnDestroy {
  private readonly api = inject(ApiService);
  private readonly auth = inject(AuthService);
  readonly superAdmin = this.auth.isSuperAdmin();
  readonly canLoad = this.auth.isAdmin();

  tab: Tab = 'companies';
  segments: McapSegment[] = [];
  segment: string | null = null;
  segLoading = false;
  segError = '';

  search = ''; category = ''; categoryType = 'official'; date = ''; sort = 'mcap,desc';
  page = 0; readonly size = 50;
  list: any = null; listLoading = false; listError = '';

  detailSymbol = ''; detail: any = null; detailLoading = false; detailError = '';

  bf: any = null; bfLoading = false; bfError = ''; bfFrom = ''; bfTo = ''; filePage = 0;
  private bfSeq = 0;
  busy = false; actionError = ''; outcomes: any[] = []; dragOver = false; recomputeMsg = '';
  private poll: any = null;

  pending: { seg: McapSegment; enabled: boolean } | null = null; reason = ''; toggleError = '';
  testFor: McapSegment | null = null; testResult: any = null; testError = '';

  ngOnInit(): void { this.loadSegments(); }
  ngOnDestroy(): void { this.stopPoll(); }

  // ── helpers used by the template
  fmt = (v: any) => inr(v);
  fmtInt = (v: any) => inrInt(v);
  catLabel = (c: any) => categoryLabel(c);
  isSelectable = (s: McapSegment) => selectable(s);
  tagOf = (s: McapSegment) => segmentTag(s);
  min = Math.min;
  via(v: string): string { return v === 'FETCH' ? 'Fetched' : v === 'UPLOAD' ? 'Uploaded' : v === 'DROP_FOLDER' ? 'Drop folder' : v; }
  arrow(col: string): string { const [c, d] = this.sort.split(','); return c === col ? (d === 'asc' ? ' ▴' : ' ▾') : ''; }
  running(): boolean { return this.bf?.job?.status === 'RUNNING'; }
  detailPassed(): boolean { return !(this.detail?.validation || []).some((v: any) => !v.passed); }

  go(t: Tab): void {
    this.tab = t;
    if (t !== 'backfill') this.stopPoll();
    if (!this.segment && t !== 'segments') return;
    if (t === 'companies' && !this.list) this.loadList(0);
    if (t === 'backfill') this.loadBackfill();
  }

  loadSegments(): void {
    this.segLoading = true; this.segError = '';
    this.api.get<any>('/segments').subscribe({
      next: r => {
        this.segments = r?.data || [];
        this.segLoading = false;
        if (!this.segment || !this.segments.some(s => s.code === this.segment && selectable(s))) this.segment = defaultSegment(this.segments);
        if (this.segment && this.tab === 'companies') this.loadList(0);
        if (this.segment && this.tab === 'backfill') this.loadBackfill();
      },
      error: e => { this.segLoading = false; this.segError = errorText(e, 'Please try again.'); },
    });
  }

  /** A greyed-out segment does nothing: no request is made. */
  pickSegment(s: McapSegment): void {
    if (!selectable(s) || s.code === this.segment) return;
    this.segment = s.code;
    this.list = null; this.detail = null; this.bf = null;
    this.go(this.tab);
  }

  loadList(page: number): void {
    if (!this.segment) return;
    this.page = Math.max(0, page);
    this.listLoading = true; this.listError = '';
    this.api.get<any>('/market-cap', listParams({ segment: this.segment, date: this.date, category: this.category,
      categoryType: this.categoryType, search: this.search, sort: this.sort, page: this.page, size: this.size })).subscribe({
      next: r => { this.list = r?.data; this.listLoading = false; },
      error: e => { this.listLoading = false; this.list = null; this.listError = errorText(e, 'Please try again.'); },
    });
  }

  sortBy(col: string): void {
    const [c, d] = this.sort.split(',');
    this.sort = col + ',' + (c === col && d === 'desc' ? 'asc' : 'desc');
    this.loadList(0);
  }

  exportCsv(): void {
    const rows = this.list?.rows || [];
    const head = ['Symbol', 'Company', 'ISIN', 'Close (Rs)', 'Market cap (Rs cr)', 'Official (AMFI)', 'Indicative', 'Trade date'];
    const q = (v: any) => '"' + String(v ?? '').replace(/"/g, '""') + '"';
    const body = rows.map((r: any) => [r.symbol, r.company, r.isin, r.close_price, r.mcap_cr, categoryLabel(r.official_category),
      categoryLabel(r.indicative_category), r.run_date].map(q).join(','));
    const blob = new Blob([[head.join(','), ...body].join('\r\n')], { type: 'text/csv' });
    const a = document.createElement('a');
    a.href = URL.createObjectURL(blob);
    a.download = `market-cap-${this.segment}-${this.list?.run?.trade_date || 'latest'}-page${this.page + 1}.csv`;
    a.click();
    URL.revokeObjectURL(a.href);
  }

  openDetail(symbol: string): void { this.detailSymbol = symbol; this.tab = 'detail'; this.loadDetail(); }

  loadDetail(): void {
    if (!this.segment || !this.detailSymbol.trim()) return;
    this.detailLoading = true; this.detailError = '';
    this.api.get<any>('/market-cap/' + encodeURIComponent(this.detailSymbol.trim().toUpperCase()), { segment: this.segment }).subscribe({
      next: r => { this.detail = r?.data; this.detailLoading = false; },
      error: e => { this.detailLoading = false; this.detail = null; this.detailError = errorText(e, 'Could not load the company.'); },
    });
  }

  // ── Backfill
  loadBackfill(quiet = false): void {
    if (!this.segment) return;
    if (!quiet) { this.bfLoading = true; this.bfError = ''; }
    const p: Record<string, string> = { segment: this.segment, filePage: String(this.filePage) };
    const seq = ++this.bfSeq;
    if (this.bfFrom && this.bfTo) { p['from'] = this.bfFrom; p['to'] = this.bfTo; }
    this.api.get<any>('/market-cap/backfill', p).subscribe({
      next: r => {
        if (seq !== this.bfSeq) return;   // a later page or period was asked for meanwhile
        this.bf = r?.data; this.bfLoading = false; this.filePage = this.bf?.filesPage ?? 0;
        if (!this.bfFrom) this.bfFrom = this.bf?.from; if (!this.bfTo) this.bfTo = this.bf?.to;
        if (this.running()) this.startPoll(); else this.stopPoll();
      },
      error: e => { if (seq !== this.bfSeq) return; this.bfLoading = false; this.bfError = errorText(e, 'Could not load the calendar.'); },
    });
  }

  filePages(): number { return Math.max(1, Math.ceil((this.bf?.filesTotal || 0) / (this.bf?.filesSize || 10))); }
  goFiles(page: number): void { this.filePage = Math.max(0, page); this.loadBackfill(true); }

  /** Only the days that need loading: not stored at all, or files in but a check failed (so nothing was released). */
  gaps(): any[] {
    return (this.bf?.days || []).filter((d: any) => d.status !== 'LOADED');
  }

  weekday(date: string): string {
    return new Date(date + 'T00:00:00').toLocaleDateString('en-IN', { weekday: 'short' });
  }

  showPeriod(): void { this.loadBackfill(); }

  /** Back to the server's default: the six-month period the ranking averages over. */
  sixMonths(): void { this.bfFrom = ''; this.bfTo = ''; this.loadBackfill(); }

  months(): { key: string; label: string; days: any[] }[] {
    const out: { key: string; label: string; days: any[] }[] = [];
    for (const d of this.bf?.days || []) {
      const key = d.date.slice(0, 7);
      let m = out.find(x => x.key === key);
      if (!m) { m = { key, label: new Date(d.date + 'T00:00:00').toLocaleDateString('en-IN', { month: 'short', year: 'numeric' }), days: [] }; out.push(m); }
      m.days.push(d);
    }
    return out;
  }

  startFetch(): void {
    this.busy = true; this.actionError = '';
    this.api.post<any>('/market-cap/backfill/fetch', { segment: this.segment, from: this.bfFrom, to: this.bfTo }).subscribe({
      next: () => { this.busy = false; this.loadBackfill(true); },
      error: e => { this.busy = false; this.actionError = errorText(e, 'Could not start.'); },
    });
  }

  stopFetch(): void {
    this.api.post<any>('/market-cap/backfill/stop', { segment: this.segment }).subscribe({
      next: () => this.loadBackfill(true),
      error: e => this.actionError = errorText(e, 'Could not stop.'),
    });
  }

  onPick(ev: Event): void {
    const files = Array.from((ev.target as HTMLInputElement).files || []);
    (ev.target as HTMLInputElement).value = '';
    this.upload(files);
  }

  onDrop(ev: DragEvent): void {
    ev.preventDefault(); this.dragOver = false;
    this.upload(Array.from(ev.dataTransfer?.files || []));
  }

  async upload(files: File[]): Promise<void> {
    if (!files.length) return;
    this.busy = true; this.actionError = ''; this.outcomes = [];
    try {
      const body = { segment: this.segment, files: await Promise.all(files.map(async f => ({ name: f.name, base64: await fileToBase64(f) }))) };
      this.api.post<any>('/market-cap/backfill/upload', body).subscribe({
        next: r => { this.busy = false; this.outcomes = r?.data || []; this.loadBackfill(true); this.list = null; },
        error: e => { this.busy = false; this.actionError = errorText(e, 'The upload failed.'); },
      });
    } catch {
      this.busy = false; this.actionError = 'A file could not be read in the browser.';
    }
  }

  scanDrop(): void {
    this.busy = true; this.actionError = ''; this.outcomes = [];
    this.api.post<any>('/market-cap/backfill/scan-drop', { segment: this.segment }).subscribe({
      next: r => { this.busy = false; this.outcomes = r?.data || []; if (!this.outcomes.length) this.actionError = 'The drop folder is empty.'; this.loadBackfill(true); this.list = null; },
      error: e => { this.busy = false; this.actionError = errorText(e, 'Could not read the drop folder.'); },
    });
  }

  recompute(): void {
    this.busy = true; this.recomputeMsg = '';
    this.api.post<any>('/market-cap/recompute', { segment: this.segment }).subscribe({
      next: r => { this.busy = false; const s = r?.data;
        this.recomputeMsg = `Re-ranked ${s.companies} companies (${s.large} large, ${s.mid} mid, ${s.small} small; ${s.amfiOnly} from AMFI averages) over ${s.days} of ${s.periodDays} trading days.` + (s.problem ? ' ' + s.problem : '');
        this.list = null; },
      error: e => { this.busy = false; this.recomputeMsg = errorText(e, 'Could not recompute.'); },
    });
  }

  private startPoll(): void { if (!this.poll) this.poll = setInterval(() => this.loadBackfill(true), 3000); }
  private stopPoll(): void { if (this.poll) { clearInterval(this.poll); this.poll = null; } }

  // ── Segments
  askToggle(s: McapSegment): void { this.pending = { seg: s, enabled: !s.enabled }; this.reason = ''; this.toggleError = ''; }

  confirmToggle(): void {
    if (!this.pending) return;
    this.busy = true; this.toggleError = '';
    this.api.patch<any>('/segments/' + this.pending.seg.code, { enabled: this.pending.enabled, reason: this.reason }).subscribe({
      next: r => { this.busy = false; this.segments = r?.data || this.segments; this.pending = null; this.loadSegments(); },
      error: e => { this.busy = false; this.toggleError = errorText(e, 'The change was refused.'); },
    });
  }

  async runTest(ev: Event, s: McapSegment): Promise<void> {
    const files = Array.from((ev.target as HTMLInputElement).files || []);
    (ev.target as HTMLInputElement).value = '';
    if (!files.length) return;
    this.busy = true; this.testError = ''; this.testResult = null;
    const body = { files: await Promise.all(files.map(async f => ({ name: f.name, base64: await fileToBase64(f) }))) };
    this.api.post<any>('/segments/' + s.code + '/test-run', body).subscribe({
      next: r => { this.busy = false; this.testResult = r?.data; this.loadSegments(); },
      error: e => { this.busy = false; this.testError = errorText(e, 'The test run failed.'); },
    });
  }
}
