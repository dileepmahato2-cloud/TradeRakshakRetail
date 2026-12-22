import { Component, OnInit, HostListener, ViewChild, signal, inject } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { environment } from '../../../environments/environment';
import { EquityCurveComponent } from './equity-curve.component';
import { TradeFormComponent } from './trade-form.component';
import { MarketRefreshService } from '../../core/services/market-refresh.service';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

/** One page each under the Trade Journal menu; the route's data says which. */
type JournalView = 'all' | 'open' | 'record' | 'sync';

/**
 * Trade Journal — one record of every trade.
 *
 * Replaces two separate screens: the Trading page's "Trading Journal" tab, which read the
 * strategy-aware table, and this screen's old manual-entry form, which wrote to a different one.
 * Two journals meant "what did I make this month" had two answers.
 *
 * Charges are shown on every row because the application computes them now. Nothing did before,
 * so net P&L used to equal gross — and a delivery round trip costs roughly 0.30% of the position,
 * which is more than a one-session hold typically makes.
 */
@Component({
  selector: 'app-journal',
  standalone: true,
  imports: [CommonModule, FormsModule, EquityCurveComponent, TradeFormComponent],
  styles: [`
    :host{display:block}
    .btn{border:1px solid var(--border-strong);border-radius:7px;padding:8px 13px;font-size:12px;font-weight:800;cursor:pointer;color:var(--text);background:var(--surface-raised)}
    .btn:disabled{opacity:.5;cursor:default}
    .active,.primary{background:var(--bg-2563eb, #2563eb);border-color:var(--bd-2563eb, #2563eb);color:#fff}
    .danger{color:var(--tx-ff6b6b, #ff6b6b)}.good{color:var(--tx-5ff5cd, #5ff5cd)}
    .input{background:var(--bg-deep);border:1px solid var(--border-strong);border-radius:6px;color:var(--tx-ffffff, #fff);padding:9px 10px;font-size:12px;width:100%}
    .card{background:var(--surface-sunken);border:1px solid var(--border);border-radius:10px;}
    th,td{padding:8px 10px;border-bottom:1px solid var(--border);text-align:left;font-size:11.5px;white-space:nowrap}
    th{color:var(--tx-c8d8ef, #c8d8ef);background:var(--surface);font-size:10px;text-transform:uppercase;letter-spacing:.4px}
    tr:hover td{background:var(--surface)}
    .kpi{background:var(--surface-sunken);border:1px solid var(--border);border-radius:8px;padding:9px 13px;min-width:0}
    .kpi-l{font-size:9px;color:var(--text-muted);text-transform:uppercase;letter-spacing:.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .kpi-v{font-size:18px;font-weight:800;line-height:1.2}
    /* One line of KPIs that scrolls rather than wrapping into an uneven block. */
    .kpi-row{display:grid;grid-template-columns:repeat(auto-fill,minmax(128px,1fr));gap:8px}
    .kpi-wrap{overflow-x:auto;-webkit-overflow-scrolling:touch;padding-bottom:2px}
    /* Twenty-odd columns never fit a phone. Scroll sideways instead of crushing them. */
    .tbl-wrap{width:100%;overflow-x:auto;-webkit-overflow-scrolling:touch}
    .tbl-wrap table{width:100%;border-collapse:collapse;min-width:2050px}
    .pill{font-size:9px;font-weight:800;border-radius:999px;padding:2px 8px;white-space:nowrap}
    /* Open positions: row actions, the status chart and the Modify dialog. */
    .act{display:flex;gap:5px;align-items:center}
    .act .btn{padding:5px 9px;font-size:10.5px;border-radius:6px}
    .btn.warn{color:var(--primary-text);border-color:var(--primary-soft-border);background:var(--primary-soft)}
    .btn.del{color:var(--danger-text);border-color:var(--danger-border);background:var(--danger-soft)}
    .btn.warn:hover:not(:disabled),.btn.del:hover:not(:disabled){filter:brightness(.97)}
    .exit-in{padding:5px 7px}
    th.r{text-align:right}
    /* The band naming the first group of columns; its label stays in view while the table scrolls. */
    tr.grp th{font-size:11px;font-weight:800;color:var(--text);padding:7px 10px}
    tr.grp th span{position:sticky;left:10px}
    .modal-back{position:fixed;inset:0;background:var(--bga-0f172a-45, rgba(15,23,42,.45));z-index:1000;display:flex;align-items:center;justify-content:center;padding:16px}
    .modal{background:var(--surface);border:1px solid var(--border);border-radius:12px;box-shadow:0 20px 50px rgba(0,0,0,.25);width:min(720px,100%);max-height:calc(100vh - 32px);overflow:auto;padding:18px}
    .modal h3{margin:0 0 4px;font-size:16px;font-weight:800;color:var(--text)}
    .modal .grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px;margin-top:12px}
    .modal label{display:block;font-size:10.5px;font-weight:700;color:var(--text-muted);margin-bottom:4px}
    .modal .full{grid-column:1/-1}
    .modal .foot{display:flex;justify-content:flex-end;gap:8px;margin-top:16px}
    .req{color:var(--danger-text)}
    @media (max-width:640px){ .modal .grid{grid-template-columns:repeat(2,minmax(0,1fr))} }
    .grid-form{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:11px}
    /* Record a Trade: twelve fields in exactly two rows of six.
       A fixed six, not auto-fit, because auto-fit decides the column count from the available
       width and lands on five or seven depending on the window - which is what left the form as a
       ragged three-and-a-bit rows. minmax(0,1fr) lets the columns shrink to share the width
       instead of insisting on a minimum and wrapping. */
    .grid-form-6{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:9px}
    /* The remark is free text and needs room, so it takes the two cells left over
       on row two rather than a third row of its own. */
    .grid-form-6 .span2{grid-column:span 2}
    .grid-form-6 .input{padding:8px 8px;font-size:11.5px}
    .grid-form-6 label{font-size:10px}
    /* ── O.27: keep the stock visible while the table is scrolled ────────────
       Both trade tables are wider than most screens. Pinning the first column keeps the symbol on
       screen, so every figure can still be attributed to its trade.

       Only below 1150px. On a wide screen a sticky column would just add a seam. */
    @media (max-width:1150px){
      .pin-first th:nth-child(1), .pin-first td:nth-child(1){position:sticky;left:0;z-index:2;box-shadow:1px 0 0 var(--border)}
      /* Opaque, or the scrolling columns show through the pinned one. */
      .pin-first th:nth-child(1){background:var(--surface)}
      .pin-first td:nth-child(1){background:var(--surface-sunken)}
      .pin-first tr.grp th:nth-child(1), .pin-first td[colspan]{position:static;box-shadow:none}
    }

    /* 20px of padding either side costs a 375px screen a ninth of its width, and this
       page is mostly tables that want it. The page keeps its breathing room where
       there is room to breathe. */
    @media (max-width:760px){
      .journal-page { padding:10px !important; }
      .tbl-wrap table th, .tbl-wrap table td { padding-left:6px; padding-right:6px; }
    }

    @media (max-width:1150px){
      /* Six columns of a 1150px window is ~150px before padding, and a date input stops being
         usable below that. Three rows of four is the next honest step down - still aligned,
         still readable. */
      .grid-form-6{grid-template-columns:repeat(4,minmax(0,1fr))}
      .grid-form-6 .span2{grid-column:span 4}
    }
    @media (max-width:760px){
      .grid-form-6{grid-template-columns:repeat(2,minmax(0,1fr))}
      .grid-form-6 .span2{grid-column:span 2}
    }
    label{color:var(--text-muted);font-size:10.5px;font-weight:800;display:block;margin-bottom:3px}
  `],
  template: `
<div class="journal-page" style="min-height:100vh;color:var(--text);padding:20px;">

  @if (view()==='all') {
  <section style="background:none;border:0;
                  padding:0 0 4px;margin-bottom:14px;">
    <div style="color:var(--tx-5ff5cd, #5ff5cd);font-size:10.5px;font-weight:800;text-transform:uppercase;letter-spacing:.08em;">
      Trade Journal
    </div>
    <h1 style="color:var(--tx-ffffff, #fff);font-size:23px;font-weight:800;margin:5px 0 7px;">Every trade, one record</h1>
    <p style="color:var(--text-muted);font-size:12.5px;margin:0;line-height:1.6;max-width:900px;">
      Paper and real, manual and automated, including stop-loss and trailing-stop exits.
      Brokerage, STT, exchange and SEBI charges, stamp duty, GST and the depository fee are
      calculated at Dhan&rsquo;s published rates, so <strong>Net</strong> is what you keep &mdash;
      not the same number as Gross.
    </p>
  </section>

  <div style="display:flex;justify-content:flex-end;margin-bottom:12px;">
    @if (access.can('journal.export')) { <button class="btn" (click)="exportCsv()">Export CSV</button> }
  </div>
  }

  <!-- ─────────────────────────────── ALL TRADE DETAILS ─────────────────────────────── -->
  @if (view()==='all') {
    <app-equity-curve #curve></app-equity-curve>

    <div class="card" style="padding:12px;margin-bottom:12px;">
      <!-- The matrix over whatever is currently shown, and a warning when the headline
           figures mix real and simulated money. Real and paper totals must never be read as
           one number. -->
      @if (matrix && matrixKeys().length) {
        <div style="display:flex; gap:9px; flex-wrap:wrap; margin-bottom:10px;">
          @for (k of matrixKeys(); track k) {
            <div style="border:1px solid var(--border); border-radius:7px; padding:6px 10px;
                        background:var(--surface-sunken); min-width:120px;">
              <div style="font-size:9px; color:var(--text-muted); text-transform:uppercase;
                          letter-spacing:.5px;">{{ matrix[k].label }}</div>
              <div style="font-size:14px; font-weight:800; color:var(--text);">
                {{ matrix[k].total }}
                <span style="font-size:9.5px; font-weight:600; color:var(--text-muted);">
                  @if (matrix[k].REAL) { {{ matrix[k].REAL }} real }
                  @if (matrix[k].REAL && matrix[k].PAPER) { &middot; }
                  @if (matrix[k].PAPER) { {{ matrix[k].PAPER }} paper }
                </span>
              </div>
            </div>
          }
        </div>
      }
      @if (mixesAccounts) {
        <div class="note note-warn" style="margin-bottom:10px;">
          These rows contain <strong>both real and simulated</strong> trades, so the totals below
          add two different kinds of money together. Filter by Account Type to read either on its
          own.
        </div>
      }

      <div class="grid-form">
        <div><label>From</label><input class="input" type="date" [(ngModel)]="f.from"></div>
        <div><label>To</label><input class="input" type="date" [(ngModel)]="f.to"></div>
        <div><label>Symbol</label><input class="input" [(ngModel)]="f.symbol" placeholder="Any"></div>
        <div><label>Strategy</label>
          <select class="input" [(ngModel)]="f.strategy">
            <option value="">All strategies</option>
            @for (s of strategies; track s) { <option [value]="s">{{ s }}</option> }
          </select></div>
        <!-- The classification matrix, filterable on both axes. "External Broker" is the
             option that was missing: a trade imported from the broker's own trade book is
             written with is_manual=1, so under a System/Manual choice alone it was
             indistinguishable from an entry the user typed here. -->
        <div><label title="Manual = a real-money trade; Paper = simulated">Type</label>
          <select class="input" [(ngModel)]="f.mode">
            <option value="">Manual and Paper</option>
            <option value="REAL">Manual (real money)</option>
            <option value="PAPER">Paper</option>
          </select></div>
        <div><label>Segment</label>
          <select class="input" [(ngModel)]="f.segment">
            <option value="">All segments</option>
            <option value="EQUITY">Equity</option>
            <option value="FUTURES">Futures</option>
            <option value="OPTIONS">Options</option>
          </select></div>
        <div><label>Position</label>
          <select class="input" [(ngModel)]="f.position">
            <option value="">Open, closed, expired</option>
            <option value="OPEN">Open</option>
            <option value="CLOSED">Closed</option>
            <option value="EXPIRED">Expired</option>
          </select></div>
        <div><label>Origin</label>
          <select class="input" [(ngModel)]="f.source">
            <option value="">All trade types</option>
            <option value="SYSTEM">System Trade</option>
            <option value="MANUAL">Manual Trade</option>
            <option value="EXTERNAL">External Broker Trade</option>
          </select></div>
        <div style="display:flex;align-items:flex-end;gap:7px;">
          <button class="btn primary" (click)="load()" [disabled]="loading()">
            {{ loading() ? 'Loading...' : 'Apply' }}</button>
          <button class="btn" (click)="clearFilters()">Clear</button>
        </div>
      </div>
    </div>

    <!-- Totals over the FILTERED rows, so they always agree with the table below. -->
    <div class="kpi-wrap" style="margin-bottom:12px;">
      <div class="kpi-row">
        <div class="kpi"><div class="kpi-l">Trades</div>
          <div class="kpi-v" style="color:var(--text);">{{ a.totalTrades || 0 }}</div></div>
        <div class="kpi"><div class="kpi-l">Closed</div>
          <div class="kpi-v" style="color:var(--text);">{{ a.closedTrades || 0 }}</div></div>
        <div class="kpi"><div class="kpi-l">Open</div>
          <div class="kpi-v" style="color:var(--text);">{{ a.openTrades || 0 }}</div></div>
        <div class="kpi"><div class="kpi-l">Win Rate</div>
          <div class="kpi-v" [style.color]="(a.winRate||0) >= 50 ? 'var(--tx-5ff5cd, #5ff5cd)' : 'var(--text)'">
            {{ a.winRate || 0 | number:'1.0-1' }}%</div></div>
        <div class="kpi"><div class="kpi-l">Gross P&amp;L</div>
          <div class="kpi-v" [class]="(a.grossPnl||0) >= 0 ? 'good' : 'danger'">
            {{ money(a.grossPnl) }}</div></div>
        <!-- Called out because it was invisible before: nothing computed charges, so net equalled
             gross and every strategy looked better than it was. -->
        <div class="kpi"><div class="kpi-l" title="Brokerage, STT, exchange and SEBI charges, stamp duty, GST and the depository fee.">Charges</div>
          <div class="kpi-v" style="color:var(--tx-fbbf24, #fbbf24);">{{ money(a.totalCharges) }}</div></div>
        <div class="kpi" style="border-color:var(--border-strong);"><div class="kpi-l" title="Realised only - closed trades.">Net P&amp;L</div>
          <div class="kpi-v" [class]="(a.netPnl||0) >= 0 ? 'good' : 'danger'">
            {{ money(a.netPnl) }}</div></div>
        <!-- Separate from realised on purpose: a paper gain on an open position is not money
             taken, and one combined figure would overstate what the account holds. -->
        <div class="kpi"><div class="kpi-l" title="Open positions marked to the current price, net of the exit charges still to pay.">Unrealised</div>
          <div class="kpi-v" [class]="(a.unrealizedPnl||0) >= 0 ? 'good' : 'danger'">
            {{ money(a.unrealizedPnl) }}</div>
          @if (a.unpricedOpenPositions > 0) {
            <div style="font-size:8.5px;color:var(--tx-fbbf24, #fbbf24);"
                 title="These open positions had no price available, so they are not in the figure above.">
              {{ a.unpricedOpenPositions }} unpriced</div>
          }</div>
        <div class="kpi"><div class="kpi-l">Avg Win</div>
          <div class="kpi-v good" style="font-size:15px;">{{ money(a.averageProfit) }}</div></div>
        <div class="kpi"><div class="kpi-l">Avg Loss</div>
          <div class="kpi-v danger" style="font-size:15px;">{{ money(a.averageLoss) }}</div></div>
        <div class="kpi"><div class="kpi-l">Profit Factor</div>
          <div class="kpi-v" style="color:var(--text);font-size:15px;">
            {{ a.profitFactor == null ? 'no losses' : (a.profitFactor | number:'1.2-2') }}</div></div>
      </div>
    </div>

    <!-- Upload trades from Excel: the same checks and charges as Record a Trade, row by row. -->
    <div class="card" style="padding:12px 14px;margin-bottom:12px;">
      <div style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
        <div style="font-size:13px;font-weight:800;color:var(--text);margin-right:6px;">Upload Trades (Excel)</div>
        <button class="btn" (click)="downloadTemplate()">Download Format</button>
        <label class="btn" style="cursor:pointer;">
          {{ uploadFile ? 'Change file' : 'Choose file' }}
          <input type="file" accept=".xlsx,.xls,.csv" style="display:none;" (change)="pickUpload($event)">
        </label>
        @if (uploadFile) { <span style="font-size:11px;color:var(--text-muted);">{{ uploadFile.name }}</span> }
        <button class="btn" (click)="sendUpload(true)" [disabled]="!uploadFile || uploading()">
          {{ uploading() && uploadDry ? 'Checking...' : 'Check file' }}</button>
        <button class="btn primary" (click)="sendUpload(false)"
                [disabled]="!uploadFile || uploading() || !uploadResult?.dry_run || !uploadResult?.valid">
          {{ uploading() && !uploadDry ? 'Recording...' : 'Record ' + (uploadResult?.dry_run ? (uploadResult?.valid || 0) : 0) + ' trade(s)' }}</button>
      </div>
      <div style="font-size:10.5px;color:var(--text-faint);margin-top:6px;">
        Download the format, fill one trade per row, then Check file. Nothing is recorded until you press Record.
        Charges and P&amp;L are calculated here, and no broker order is placed.
      </div>
      @if (uploadMsg) {
        <div class="note" [class.note-warn]="!uploadOk" style="font-size:11px;margin-top:8px;">{{ uploadMsg }}</div>
      }
      @if (uploadResult?.rows?.length) {
        <div class="tbl-wrap" style="margin-top:8px;max-height:260px;overflow:auto;">
          <table style="min-width:640px;">
            <thead><tr><th>Row</th><th>Symbol</th><th>Result</th><th>Details</th></tr></thead>
            <tbody>
              @for (r of uploadResult.rows; track r.row) {
                <tr>
                  <td>{{ r.row }}</td>
                  <td style="font-weight:700;color:var(--text);">{{ r.symbol || '—' }}</td>
                  <td><b [class]="r.status === 'ERROR' ? 'danger' : (r.status === 'SKIPPED' ? '' : 'good')">{{ r.status }}</b></td>
                  <td style="white-space:normal;color:var(--text-muted);">{{ r.message }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      }
    </div>

    <div class="card tbl-wrap pin-first">
      <table>
        <thead>
        <tr class="grp"><th colspan="12"><span>Stock Details</span></th><th colspan="14"></th></tr>
        <tr>
          <th>Symbol</th><th>Type</th><th>Segment</th><th>Side</th>
          <th class="r" title="Lots x lot size = quantity">Lots &times; Lot Size</th>
          <th class="r">Qty</th><th>Entry Date</th><th class="r">Entry Price</th>
          <th class="r">Current</th><th>Exit Date</th><th class="r">Exit Price</th>
          <th class="r">Capital</th>
          <th>Actions</th><th>Strategy</th>
          <th title="How the trade was placed, and whose money it used">Classification</th>
          <th class="r">Stop</th><th class="r">Target</th>
          <th class="r">Charges</th><th class="r">Gross</th>
          <th class="r">Net</th><th class="r">Return</th>
          <th>Exit Reason</th><th>Signal</th><th>Placed</th><th>Executed</th><th>Remark</th>
        </tr></thead>
        <tbody>
          @for (r of rows; track r.source + r.id) {
            <tr>
              <!-- Trade Ref is kept in the database, the API and the CSV; it is only not shown here. -->
              <td style="font-weight:800;color:var(--tx-ffffff, #fff);" [title]="r.symbol">{{ r.instrument || r.symbol }}
                @if (r.legacy) { <span class="pill" style="background:var(--bg-2a2335, #2a2335);color:var(--tx-c4b5fd, #c4b5fd);margin-left:4px;"
                       title="From the older journal table. It has no strategy, mode or lifecycle timestamps - that is why those columns are blank, not a fault.">LEGACY</span> }
                @if (r.strategyTag) { <div style="font-size:9.5px;font-weight:600;color:var(--text-muted);">{{ r.strategyTag }}</div> }</td>
              <td><span class="pill"
                    [style.background]="r.accountType === 'REAL' ? 'var(--bg-3b1116, #3b1116)' : 'var(--surface)'"
                    [style.color]="r.accountType === 'REAL' ? 'var(--tx-fca5a5, #fca5a5)' : 'var(--text-muted)'"
                    [title]="r.accountType === 'REAL' ? 'Real money' : 'Simulated'">
                {{ r.accountType === 'REAL' ? 'Manual' : (r.accountType === 'PAPER' ? 'Paper' : '—') }}</span></td>
              <td>{{ segName(r.segment) }}</td>
              <td [style.color]="(r.side || 'LONG') === 'SHORT' ? 'var(--tx-fca5a5, #fca5a5)' : 'var(--tx-5ff5cd, #5ff5cd)'">
                {{ (r.side || 'LONG') === 'SHORT' ? 'Short' : 'Long' }}</td>
              <td style="text-align:right;font-variant-numeric:tabular-nums;">
                {{ (r.segment || 'EQUITY') === 'EQUITY' ? '—' : (r.lots + ' × ' + r.lotSize) }}</td>
              <td style="text-align:right">{{ r.quantity }}
                @if (r.pendingQty > 0) {
                  <div style="color:var(--tx-fde68a, #fde68a);font-size:9px;"
                       [title]="r.filledQty + ' filled, ' + r.pendingQty + ' still pending at the exchange'">{{ r.filledQty }} filled</div>
                }</td>
              <td>{{ day(r.entryDate) }}</td>
              <td style="text-align:right">{{ (r.entryPrice || r.buyPrice) ? ((r.entryPrice || r.buyPrice) | number:'1.2-2') : '-' }}</td>
              <!-- Live mark for an open position. A dash means no price was found, which is a
                   different fact from a flat position and must not look the same. -->
              <td style="text-align:right;font-weight:700;"
                  [style.color]="r.priceStale ? 'var(--tx-fbbf24, #fbbf24)' : 'var(--tx-ffffff, #fff)'"
                  [title]="r.priceAsOf ? (r.priceStale ? 'Close from ' + r.priceAsOf + ' - not a live price' : 'Live price') : ''">
                {{ r.currentPrice ? (r.currentPrice | number:'1.2-2') : '—' }}
                @if (r.priceStale) {
                  <div style="font-size:8.5px;color:var(--tx-fbbf24, #fbbf24);font-weight:600;">{{ r.priceAsOf }}</div>
                }</td>
              <td>{{ posStatus(r) === 'OPEN' ? '-' : day(r.exitDate) }}</td>
              <td style="text-align:right">{{ exitPrice(r) == null ? '-' : (exitPrice(r) | number:'1.2-2') }}</td>
              <td style="text-align:right">{{ money(r.capitalUtilized) }}</td>
              <td (click)="$event.stopPropagation()">
                @if (editable(r)) {
                  <div class="act">
                    <button class="btn warn" (click)="openEdit(r)">Edit</button>
                    @if (posStatus(r) === 'OPEN') { <button class="btn primary" (click)="openClose(r)">Close trade</button> }
                    <button class="btn del" (click)="deleteRow(r)" [disabled]="deleting()">Delete</button>
                  </div>
                } @else { <span style="color:var(--text-faint);font-size:10px;" title="System and broker-imported trades are records of what the broker did, so they are not edited here.">—</span> }
              </td>
              <td>{{ r.strategyName || r.strategyKey || '—' }}</td>
              <!-- Both halves of the classification on one cell. Red is real money: the
                   distinction has to be visible at a glance, because every other figure on the
                   row means something different depending on it. -->
              <td>
                <span class="pill"
                      [style.background]="r.accountType === 'REAL' ? 'var(--bg-3b1116, #3b1116)' : (r.accountType === 'PAPER' ? 'var(--surface)' : 'var(--bg-2a2335, #2a2335)')"
                      [style.color]="r.accountType === 'REAL' ? 'var(--tx-fca5a5, #fca5a5)' : (r.accountType === 'PAPER' ? 'var(--text-muted)' : 'var(--tx-c4b5fd, #c4b5fd)')"
                      [title]="r.classification || 'Not classified'">
                  {{ r.accountTypeLabel || r.tradingMode || 'Unclassified' }}
                </span>
                <span style="display:block; font-size:9.5px; margin-top:2px;"
                      [style.color]="r.tradeOrigin === 'EXTERNAL' ? 'var(--tx-fbbf24, #fbbf24)' : (r.tradeOrigin === 'SYSTEM' ? 'var(--tx-5ff5cd, #5ff5cd)' : 'var(--text-muted)')">
                  {{ r.tradeTypeLabel || "—" }}
                </span>
              </td>
              <td style="text-align:right;color:var(--tx-fca5a5, #fca5a5);">{{ r.stopLoss ? (r.stopLoss | number:'1.2-2') : '—' }}</td>
              <td style="text-align:right;color:var(--tx-5ff5cd, #5ff5cd);">{{ r.targetPrice ? (r.targetPrice | number:'1.2-2') : '—' }}</td>
              <td style="text-align:right;color:var(--tx-fbbf24, #fbbf24);" [title]="r.chargesBreakdown || ''">{{ money(r.charges) }}</td>
              <!-- For an open trade the stored gross/net are legitimately 0 - they are written
                   at exit - so the live mark is shown instead and flagged as unrealised. -->
              <td style="text-align:right" [class]="(r.marked ? r.unrealizedGross : r.grossPnl) >= 0 ? 'good' : 'danger'">
                {{ money(r.marked ? r.unrealizedGross : r.grossPnl) }}</td>
              <td style="text-align:right;font-weight:800;" [title]="r.pnlNote || ''" [class]="(r.marked ? r.unrealizedNet : r.netPnl) >= 0 ? 'good' : 'danger'">
                {{ money(r.marked ? r.unrealizedNet : r.netPnl) }}
                @if (r.marked) { <span style="font-size:8.5px;color:var(--text-faint);" title="Unrealised: marked to the current price, net of the exit charges still to pay.">unrl</span> }</td>
              <td style="text-align:right" [class]="(r.returnPct||0) >= 0 ? 'good' : 'danger'">
                {{ r.returnPct | number:'1.2-2' }}%</td>
              <td>{{ r.exitReason || '—' }}</td>
              <td style="color:var(--text-faint);font-size:10px;">{{ shortTime(r.signalAt) }}</td>
              <td style="color:var(--text-faint);font-size:10px;">{{ shortTime(r.orderPlacedAt) }}</td>
              <td style="color:var(--text-faint);font-size:10px;">{{ shortTime(r.executedAt) }}</td>
              <td style="white-space:normal;min-width:180px;color:var(--text-muted);">{{ r.userRemarks || '—' }}</td>
            </tr>
          }
          @if (!rows.length && !loading()) {
            <tr><td colspan="26" style="text-align:center;color:var(--text-muted);padding:26px;">
              No trades match these filters.
            </td></tr>
          }
        </tbody>
      </table>
    </div>
    @if (note) { <div style="color:var(--text-faint);font-size:10px;margin-top:8px;line-height:1.6;">{{ note }}</div> }
  }

  <!-- ───────────────────────── OPEN MANUAL POSITIONS ───────────────────────── -->
  @if (view()==='open') {
    <div class="kpi-wrap" style="margin-bottom:12px;">
      <div class="kpi-row">
        <div class="kpi"><div class="kpi-l">Open Positions</div>
          <div class="kpi-v" style="color:var(--text);">{{ openCount }}</div></div>
        <div class="kpi"><div class="kpi-l">Invested</div>
          <div class="kpi-v" style="color:var(--text);">{{ money(openTotals.totalInvested) }}</div></div>
        <div class="kpi" style="border-color:var(--border-strong);">
          <div class="kpi-l" title="After the exit charges still to be paid.">Net Unrealised</div>
          <div class="kpi-v" [class]="(openTotals.totalNetUnrealized||0) >= 0 ? 'good' : 'danger'">
            {{ money(openTotals.totalNetUnrealized) }}</div>
          <!-- Said once, loudly, rather than left for the reader to infer from the per-row dates:
               a total built on stale closes is not today's P&L. -->
          @if (stalePriceCount()) {
            <div style="font-size:8.5px;color:var(--tx-fbbf24, #fbbf24);font-weight:700;"
                 title="These positions are valued at an older session's close because no newer price has been fetched. Re-authenticate Dhan and run a backfill to bring them up to date.">
              {{ stalePriceCount() }} of {{ openCount }} priced from an older session
            </div>
          }</div>
      </div>
    </div>

    <div class="card tbl-wrap pin-first">
      <table style="min-width:1500px;">
        <thead><tr>
          <th>Instrument</th><th>Side</th><th style="text-align:right">Qty</th>
          <th style="text-align:right">Entry</th><th style="text-align:right">Current</th>
          <th style="text-align:right">Invested</th><th style="text-align:right">Unrealised</th>
          <th style="text-align:right">Exit Charges</th><th style="text-align:right">Net Unrealised</th>
          <th style="text-align:right">Return %</th><th>Entered</th>
          <th>Exit Price</th><th>Exit Date</th><th>Actions</th>
        </tr></thead>
        <tbody>
          @for (p of openPositions; track p.id) {
            <tr>
              <td style="font-weight:800;color:var(--tx-ffffff, #fff);">{{ p.instrument || p.symbol }}</td>
              <td [style.color]="p.side === 'SHORT' ? 'var(--tx-fca5a5, #fca5a5)' : 'var(--tx-5ff5cd, #5ff5cd)'">{{ p.side === 'SHORT' ? 'Short' : 'Long' }}</td>
              <td style="text-align:right">{{ p.quantity }}
                @if (p.segment && p.segment !== 'EQUITY') { <div style="font-size:8.5px;color:var(--text-faint);">{{ p.lots }} &times; {{ p.lotSize }}</div> }</td>
              <td style="text-align:right">{{ p.buyPrice | number:'1.2-2' }}</td>
              <!-- Dash, not zero: "no live price" and "worth nothing" must not look alike. -->
              <td style="text-align:right;color:var(--tx-ffffff, #fff);font-weight:700;">
                {{ p.currentPrice == null ? '—' : (p.currentPrice | number:'1.2-2') }}
                <!-- The session the price belongs to. Without it a four-day-old close reads as a
                     live quote, which is exactly how 208.05 got taken for SEIL's current price
                     while it was trading at 200.60. -->
                @if (p.priceStale) {
                  <div style="font-size:8.5px;color:var(--tx-fbbf24, #fbbf24);font-weight:700;"
                       [title]="'This is the close from ' + p.priceAsOf + ', not a live price. No newer data has been fetched for ' + p.symbol + '.'">
                    as of {{ p.priceAsOf }}
                  </div>
                } @else if (p.priceAsOf) {
                  <div style="font-size:8.5px;color:var(--tx-5ff5cd, #5ff5cd);">live</div>
                }</td>
              <td style="text-align:right">{{ money(p.invested) }}</td>
              <td style="text-align:right" [class]="(p.unrealizedPnl||0) >= 0 ? 'good' : 'danger'">
                {{ p.unrealizedPnl == null ? '—' : money(p.unrealizedPnl) }}</td>
              <td style="text-align:right;color:var(--tx-fbbf24, #fbbf24);">
                {{ p.estimatedExitCharges == null ? '—' : money(p.estimatedExitCharges) }}</td>
              <td style="text-align:right;font-weight:800;" [class]="(p.netUnrealizedPnl||0) >= 0 ? 'good' : 'danger'">
                {{ p.netUnrealizedPnl == null ? '—' : money(p.netUnrealizedPnl) }}</td>
              <td style="text-align:right" [class]="(p.unrealizedPct||0) >= 0 ? 'good' : 'danger'">
                {{ p.unrealizedPct == null ? '—' : ((p.unrealizedPct | number:'1.2-2') + '%') }}</td>
              <td style="color:var(--text-faint);font-size:10px;">{{ shortTime(p.entryDate) }}</td>
              <td><input class="input exit-in" style="width:100px;" type="number" min="0" step="0.05"
                         [(ngModel)]="closePrice[p.id]" [placeholder]="p.currentPrice || ''"
                         [attr.aria-label]="'Exit price for ' + p.symbol"></td>
              <td><input class="input exit-in" style="width:132px;" type="date" [min]="day(p.entryDate)" [max]="today()"
                         [ngModel]="closeDate[p.id] ?? today()" (ngModelChange)="closeDate[p.id] = $event"
                         [attr.aria-label]="'Exit date for ' + p.symbol"></td>
              <td>
                <div class="act">
                  <button class="btn primary" (click)="closePosition(p)" [disabled]="closing()">Close</button>
                  <button class="btn warn" (click)="openEdit(p)" [disabled]="closing()">Modify</button>
                  <button class="btn del" (click)="deletePosition(p)" [disabled]="closing() || deleting()">Delete</button>
                </div>
              </td>
            </tr>
          }
          @if (!openPositions.length && !loading()) {
            <tr><td colspan="14" style="text-align:center;color:var(--text-muted);padding:26px;">
              No open manual positions. Trades recorded without an exit price appear here.
            </td></tr>
          }
        </tbody>
      </table>
    </div>
  }

  @if (editRow) {
    <div class="modal-back" (click)="closeEdit()">
      <div class="modal" style="width:min(1060px,100%);" role="dialog" aria-modal="true" aria-labelledby="editTitle" (click)="$event.stopPropagation()">
        <h3 id="editTitle">Edit {{ editRow.instrument || editRow.symbol }}</h3>
        <div style="font-size:11.5px;color:var(--text-muted);margin-bottom:10px;">Charges and P/L are recalculated, and the equity curve is rebuilt from this trade's entry date. No broker order is placed.</div>
        <app-trade-form [trade]="editRow" (saved)="onSaved($event, true)" (cancel)="closeEdit()"></app-trade-form>
      </div>
    </div>
  }

  @if (closeRow) {
    <div class="modal-back" (click)="closeRow = null">
      <div class="modal" style="width:min(460px,100%);" role="dialog" aria-modal="true" aria-labelledby="closeTitle" (click)="$event.stopPropagation()">
        <h3 id="closeTitle">Close {{ closeRow.instrument || closeRow.symbol }}</h3>
        <div style="font-size:11.5px;color:var(--text-muted);">{{ (closeRow.side || 'LONG') === 'SHORT' ? 'Short' : 'Long' }} {{ closeRow.quantity }} at {{ closeRow.buyPrice }}. Exit charges are added at Dhan's rates unless the charges were typed.</div>
        <div class="grid" style="grid-template-columns:repeat(2,minmax(0,1fr));">
          <div><label for="cl-p">{{ closeRow.segment === 'OPTIONS' ? 'Exit premium' : 'Exit price' }} <span class="req">*</span></label>
            <input id="cl-p" class="input" type="number" min="0" step="0.05" [(ngModel)]="closeForm.price"></div>
          <div><label for="cl-d">Exit date <span class="req">*</span></label>
            <input id="cl-d" class="input" type="date" [(ngModel)]="closeForm.date"></div>
        </div>
        @if (closeMsg) { <div style="margin-top:10px;font-size:12px;" class="danger">{{ closeMsg }}</div> }
        <div class="foot">
          <button class="btn" (click)="closeRow = null" [disabled]="closing()">Cancel</button>
          <button class="btn primary" (click)="confirmClose()" [disabled]="closing()">{{ closing() ? 'Closing...' : 'Close trade' }}</button>
        </div>
      </div>
    </div>
  }

  <!-- ───────────────────────── BROKER IMPORT (spec section 9) ───────────────────────── -->
  @if (view()==='sync') {
    <div class="card" style="padding:16px;margin-bottom:12px;">
      <h2 style="color:var(--tx-ffffff, #fff);font-size:17px;font-weight:800;margin:0 0 4px;">Sync with Broker</h2>
      <p style="color:var(--text-muted);font-size:11.5px;margin:0 0 13px;line-height:1.6;max-width:900px;">
        Reads today&rsquo;s executed trades from Dhan and reconciles them against this journal.
        A trade placed in Dhan&rsquo;s own app never passes through TradeRakshak, so the journal
        has no idea it happened and every P&amp;L figure is short by it.
        Matching is on <strong>broker order ID</strong> &mdash; the only identifier both sides
        genuinely share; symbol and quantity collide constantly.
        <strong style="color:var(--tx-fde68a, #fde68a);">Preview first: nothing is written until you press Import.</strong>
      </p>

      <div style="display:flex;gap:9px;flex-wrap:wrap;align-items:center;">
        <button class="btn primary" (click)="previewImport()" [disabled]="importing()">
          {{ importing() ? 'Reading...' : 'Preview today\\'s trades' }}</button>
        @if (importRows.length) {
          <button class="btn" (click)="importSelected()" [disabled]="importing() || !importableCount()">
            Import {{ importableCount() }} selected
          </button>
          <span style="font-size:10.5px;color:var(--text-faint);">
            {{ importAlreadyKnown }} already in the journal &middot; {{ importRows.length }} found
          </span>
        }
      </div>

      @if (importMsg) {
        <div style="margin-top:12px;border-radius:7px;padding:9px 11px;font-size:11.5px;line-height:1.55;"
             [style.color]="importOk ? 'var(--tx-5ff5cd, #5ff5cd)' : 'var(--tx-fca5a5, #fca5a5)'"
             [style.background]="importOk ? 'var(--bg-0b3b37, #0b3b37)' : 'var(--bg-3b1116, #3b1116)'"
             [style.border]="'1px solid ' + (importOk ? 'var(--bd-16d6a4, #16d6a4)' : 'var(--bd-7f1d1d, #7f1d1d)')">{{ importMsg }}</div>
      }
    </div>

    @if (importRows.length) {
      <div class="card tbl-wrap">
        <table style="min-width:1050px;">
          <thead><tr>
            <th style="width:30px;">
              <input type="checkbox" [checked]="allImportSelected()" (change)="toggleAllImport($event)"
                     style="cursor:pointer;" title="Select every trade not already in the journal">
            </th>
            <th>Broker Order ID</th><th>Symbol</th><th>Side</th>
            <th style="text-align:right">Qty</th><th style="text-align:right">Price</th>
            <th>Product</th><th style="text-align:right">Charges</th>
            <th>Traded At</th><th>Status</th>
          </tr></thead>
          <tbody>
            @for (t of importRows; track t.brokerOrderId + t.exchangeTradeId) {
              <tr>
                <td>
                  <!-- A trade already in the journal cannot be ticked: importing it again would
                       double-count a position, which is the one outcome worth making impossible
                       rather than merely warning about. -->
                  <input type="checkbox" [disabled]="t.alreadyInJournal"
                         [checked]="importPicked.has(t.brokerOrderId)"
                         (change)="toggleImport(t)" style="cursor:pointer;">
                </td>
                <td style="color:var(--text-muted);">{{ t.brokerOrderId || '—' }}</td>
                <td style="font-weight:800;color:var(--tx-ffffff, #fff);">{{ t.symbol }}</td>
                <td [style.color]="t.side === 'SELL' ? 'var(--tx-fca5a5, #fca5a5)' : 'var(--tx-5ff5cd, #5ff5cd)'">{{ t.side }}</td>
                <td style="text-align:right">{{ t.quantity }}</td>
                <td style="text-align:right">{{ t.price | number:'1.2-2' }}</td>
                <td>{{ t.productType }}</td>
                <!-- The trade book does not carry charges, so these are calculated at Dhan's
                     published rates rather than left at zero. -->
                <td style="text-align:right;color:var(--tx-fbbf24, #fbbf24);"
                    title="Calculated at Dhan's published rates - the broker's trade book does not include charges.">
                  {{ money(t.estimatedCharges) }}</td>
                <td style="color:var(--text-faint);font-size:10px;">{{ shortTime(t.tradedAt) }}</td>
                <td>
                  <span class="pill"
                        [style.background]="t.alreadyInJournal ? 'var(--bg-0b3b37, #0b3b37)' : 'var(--bg-3a2608, #3a2608)'"
                        [style.color]="t.alreadyInJournal ? 'var(--tx-5ff5cd, #5ff5cd)' : 'var(--tx-fde68a, #fde68a)'">
                    {{ t.alreadyInJournal ? 'IN JOURNAL' : 'NEW' }}
                  </span>
                </td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    } @else if (importPreviewed && !importing()) {
      <div class="card" style="padding:22px;text-align:center;color:var(--text-muted);font-size:11.5px;">
        The broker reported no trades for today.
      </div>
    }
  }

  <!-- ─────────────────────────────── RECORD A TRADE ─────────────────────────── -->
  @if (view()==='record') {
    <div class="card" style="padding:18px;max-width:1180px;">
      <h2 style="color:var(--tx-ffffff, #fff);font-size:17px;font-weight:800;margin:0 0 4px;">Record Trade</h2>
      <p style="color:var(--text-muted);font-size:11.5px;margin:0 0 15px;line-height:1.6;">
        Equity, futures or options. Charges are calculated at Dhan&rsquo;s published rates unless you type them.
        Leave the exit price blank to track the position as open; an F&amp;O position still open after expiry
        is settled automatically at the expiry-day close.
      </p>
      <app-trade-form (saved)="onSaved($event, false)"></app-trade-form>
    </div>
  }
</div>
  `
})
export class JournalComponent implements OnInit {

  view = signal<JournalView>('all');
  loading = signal(false);
  saving = signal(false);
  closing = signal(false);

  rows: any[] = [];
  a: any = {};
  strategies: string[] = [];
  note = '';

  openPositions: any[] = [];
  openTotals: any = {};
  openCount = 0;
  closePrice: Record<number, number | null> = {};
  closeDate: Record<number, string> = {};

  // Edit / Close / Delete
  deleting = signal(false);
  editRow: any = null;
  closeRow: any = null;
  closeForm: { price: number | null; date: string } = { price: null, date: '' };
  closeMsg = '';
  @ViewChild('curve') curve?: EquityCurveComponent;

  // Excel upload
  uploadFile: File | null = null;
  uploading = signal(false);
  uploadDry = true;
  uploadResult: any = null;
  uploadMsg = '';
  uploadOk = false;

  f = { from: '', to: '', symbol: '', strategy: '', mode: '', source: '', segment: '', position: '' };

  /** The origin x account breakdown of the rows on screen, as the server counted them. */
  matrix: any = null;
  /** True when the rows shown mix real and simulated money, so the totals are a mixture. */
  mixesAccounts = false;

  matrixKeys(): string[] {
    return this.matrix ? Object.keys(this.matrix) : [];
  }

  constructor(public access: AccessService, private api: ApiService, private http: HttpClient, route: ActivatedRoute) {
    this.view.set(route.snapshot.data['view'] || 'all');
  }

  /** Each page loads only what it shows. */

  /** During the session: refreshed with the market clock (09:15, every minute, once at 15:30), so live prices show without a reload. */
  private readonly liveTick = inject(MarketRefreshService).ticks.pipe(takeUntilDestroyed()).subscribe(() => this.refreshAll());
  ngOnInit(): void { this.refreshAll(); }

  private params(): any {
    const p: any = {};
    for (const [k, v] of Object.entries(this.f)) if (v) p[k] = v;
    return p;
  }

  load(): void {
    this.loading.set(true);
    this.api.get<any>('/journal/v2', this.params()).subscribe({
      next: r => {
        const d = r?.data || {};
        this.rows = d.rows || [];
        this.a = d.analytics || {};
        this.matrix = d.classificationMatrix || null;
        this.mixesAccounts = !!d.mixesAccounts;
        this.strategies = d.strategies || [];
        this.note = d.note || '';
        this.loading.set(false);
      },
      error: () => { this.rows = []; this.a = {}; this.loading.set(false); }
    });
  }

  loadOpen(): void {
    this.api.get<any>('/journal/v2/open').subscribe({
      next: r => {
        const d = r?.data || {};
        this.openPositions = d.positions || [];
        this.openTotals = d;
        this.openCount = d.count || 0;
      },
      error: () => { this.openPositions = []; this.openCount = 0; }
    });
  }

  /** How many open positions are valued at an older session's close rather than a live price. */
  stalePriceCount(): number {
    return this.openPositions.filter(p => p.priceStale).length;
  }

  // ── Broker trade import (spec section 9) ────────────────────────────────

  importRows: any[] = [];
  importPicked = new Set<string>();
  importing = signal(false);
  importPreviewed = false;
  importAlreadyKnown = 0;
  importMsg = '';
  importOk = false;

  /** Reads the broker's trade book without writing anything. */
  previewImport(): void {
    if (this.importing()) return;
    this.importing.set(true);
    this.importMsg = '';
    this.api.post<any>('/trading/broker-trades/import?dryRun=true', {}).subscribe({
      next: r => {
        const d = r?.data || {};
        this.importRows = d.trades || [];
        this.importAlreadyKnown = d.alreadyInJournal || 0;
        this.importPreviewed = true;
        // Pre-tick everything importable. The common case is "bring in what is missing", and
        // leaving all boxes empty makes the user click five times to say so.
        this.importPicked = new Set(
          this.importRows.filter(t => !t.alreadyInJournal && t.brokerOrderId)
                         .map(t => t.brokerOrderId));
        this.importOk = true;
        this.importMsg = d.message || '';
        this.importing.set(false);
      },
      error: e => {
        this.importRows = [];
        this.importPreviewed = true;
        this.importOk = false;
        this.importMsg = e?.error?.message || 'Could not read the broker trade book.';
        this.importing.set(false);
      }
    });
  }

  importableCount(): number { return this.importPicked.size; }

  allImportSelected(): boolean {
    const avail = this.importRows.filter(t => !t.alreadyInJournal && t.brokerOrderId);
    return avail.length > 0 && avail.every(t => this.importPicked.has(t.brokerOrderId));
  }

  toggleImport(t: any): void {
    if (t.alreadyInJournal || !t.brokerOrderId) return;
    if (this.importPicked.has(t.brokerOrderId)) this.importPicked.delete(t.brokerOrderId);
    else this.importPicked.add(t.brokerOrderId);
  }

  toggleAllImport(ev: any): void {
    const avail = this.importRows.filter(t => !t.alreadyInJournal && t.brokerOrderId);
    if (ev?.target?.checked) avail.forEach(t => this.importPicked.add(t.brokerOrderId));
    else avail.forEach(t => this.importPicked.delete(t.brokerOrderId));
  }

  /**
   * Writes the ticked trades into the journal.
   *
   * The confirmation names the count because this is the one action here that changes the
   * journal, and an imported trade is indistinguishable from a real one afterwards except by its
   * broker_import tag.
   */
  importSelected(): void {
    const ids = Array.from(this.importPicked);
    if (!ids.length) { alert('Nothing ticked to import.'); return; }
    if (!confirm(`Import ${ids.length} broker trade(s) into the journal?\n\n` +
                 `They are recorded as REAL trades, tagged as broker-imported, with charges ` +
                 `calculated at Dhan's published rates. No broker order is placed.`)) return;

    this.importing.set(true);
    this.api.post<any>('/trading/broker-trades/import?dryRun=false', { orderIds: ids }).subscribe({
      next: r => {
        const d = r?.data || {};
        this.importOk = true;
        this.importMsg = d.message || 'Imported.';
        this.importing.set(false);
        // Re-preview so the rows flip to IN JOURNAL rather than still offering themselves.
        this.previewImport();
      },
      error: e => {
        this.importOk = false;
        this.importMsg = e?.error?.message || 'Import failed.';
        this.importing.set(false);
      }
    });
  }

  clearFilters(): void {
    this.f = { from: '', to: '', symbol: '', strategy: '', mode: '', source: '', segment: '', position: '' };
    this.load();
  }

  closePosition(p: any): void {
    const price = this.closePrice[p.id] ?? p.currentPrice;
    if (!price || price <= 0) { alert('Enter an exit price above zero.'); return; }
    const exitDate = this.closeDate[p.id] ?? this.today();
    const problem = this.exitDateProblem(exitDate, p.entryDate);
    if (problem) { alert(problem); return; }
    if (!confirm(`Close ${p.symbol}: ${p.quantity} at ${price} on ${exitDate}?`)) return;
    this.closing.set(true);
    this.api.post<any>(`/journal/v2/${p.id}/close`, { exitPrice: price, exitDate }).subscribe({
      next: r => {
        this.closing.set(false);
        if (r?.data?.success === false) { alert(r?.data?.message || 'Not closed.'); return; }
        delete this.closePrice[p.id];
        delete this.closeDate[p.id];
        alert(r?.data?.message || 'Closed.');
        this.refreshAll();
      },
      error: e => {
        this.closing.set(false);
        alert(e?.error?.message || 'Could not close the position.');
      }
    });
  }

  /** Today in India as YYYY-MM-DD, whatever the computer's own time zone. */
  today(): string { return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' }).format(new Date()); }

  /** The date part, or a dash. */
  day(v: any): string {
    const d = String(v || '').slice(0, 10);
    return /^\d{4}-\d{2}-\d{2}$/.test(d) ? d : '-';
  }

  private exitDateProblem(date: string, entry: any): string {
    if (!date) return 'Enter the exit date.';
    if (date > this.today()) return 'Exit date cannot be in the future.';
    const from = this.day(entry);
    return from !== '-' && date < from ? 'Exit date cannot be before the entry date (' + from + ').' : '';
  }

  /** The exit price, or null while nothing has been sold (an expired option really does exit at 0). */
  exitPrice(r: any): number | null {
    const st = this.posStatus(r);
    const v = Number(r.exitPrice ?? r.sellPrice);
    return st !== 'OPEN' && (v > 0 || st === 'EXPIRED') ? v : null;
  }

  // ── Edit / Close / Delete a manual trade ─────────────────────────────────

  /** Only the user's own hand-entered (or uploaded) trades; system and imported rows are broker records. */
  editable(r: any): boolean {
    return !!r && r.source === 'trading_journal' && !r.legacy && (r.strategyKey || '').toLowerCase() === 'manual';
  }

  /** The position's state: OPEN, CLOSED or EXPIRED (falls back to the order status for older rows). */
  posStatus(r: any): string {
    const ps = String(r?.positionStatus || '').toUpperCase();
    if (ps) return ps;
    const st = String(r?.tradeStatus || '').toUpperCase();
    if (st === 'CLOSED' || Number(r?.sellPrice) > 0) return 'CLOSED';
    return st || 'OPEN';
  }

  segName(s: any): string {
    const v = String(s || 'EQUITY').toUpperCase();
    return v === 'FUTURES' ? 'Futures' : v === 'OPTIONS' ? 'Options' : 'Equity';
  }

  openEdit(r: any): void { this.editRow = { ...r }; }

  closeEdit(): void { this.editRow = null; }

  @HostListener('document:keydown.escape') onEscape(): void {
    if (this.editRow) this.closeEdit();
    else if (this.closeRow && !this.closing()) this.closeRow = null;
  }

  openClose(r: any): void {
    this.closeRow = r;
    this.closeMsg = '';
    this.closeForm = { price: r.currentPrice || null, date: this.today() };
  }

  confirmClose(): void {
    const r = this.closeRow;
    const price = Number(this.closeForm.price);
    if (!(price > 0)) { this.closeMsg = 'Enter an exit price above zero.'; return; }
    const problem = this.exitDateProblem(this.closeForm.date, r.entryDate);
    if (problem) { this.closeMsg = problem; return; }
    this.closing.set(true);
    this.closeMsg = '';
    this.api.post<any>(`/journal/v2/${r.id}/close`, { exitPrice: price, exitDate: this.closeForm.date }).subscribe({
      next: res => {
        this.closing.set(false);
        if (res?.data?.success === false) { this.closeMsg = res?.data?.message || 'Not closed.'; return; }
        this.closeRow = null;
        this.refreshAll();
      },
      error: e => { this.closing.set(false); this.closeMsg = e?.error?.message || 'Could not close the trade.'; }
    });
  }

  deleteRow(r: any): void {
    if (!confirm(`Delete ${r.instrument || r.symbol} (${r.quantity} @ ${r.buyPrice})?\n\nThis removes the record permanently and cannot be undone. The equity curve is rebuilt without it.`)) return;
    this.deleting.set(true);
    this.api.delete<any>(`/journal/v2/${r.id}`).subscribe({
      next: res => {
        this.deleting.set(false);
        if (res?.data?.success === false) { alert(res?.data?.message || 'Nothing was deleted.'); return; }
        this.refreshAll();
      },
      error: e => { this.deleting.set(false); alert(e?.error?.message || 'Could not delete the record.'); }
    });
  }

  /** After the shared form saved: reload the list, the open positions and the curve. */
  onSaved(message: string, fromEdit: boolean): void {
    if (fromEdit) { this.editRow = null; alert(message); }
    this.refreshAll();
  }

  /** Every view of the trades, after any add, edit, close or delete. The server has already rebuilt the curve. */
  refreshAll(): void {
    if (this.view() === 'all') { this.load(); this.curve?.reload(); }
    if (this.view() === 'open') this.loadOpen();
  }

  deletePosition(p: any): void {
    if (!confirm(`Delete ${p.symbol} (${p.quantity} @ ${p.buyPrice})?\n\nThis removes the record permanently and cannot be undone.`)) return;
    this.deleting.set(true);
    this.api.delete<any>(`/journal/v2/${p.id}`).subscribe({
      next: r => {
        this.deleting.set(false);
        if (r?.data?.success === false) { alert(r?.data?.message || 'Nothing was deleted.'); return; }
        delete this.closePrice[p.id];
        this.refreshAll();
      },
      error: e => {
        this.deleting.set(false);
        alert(e?.error?.message || 'Could not delete the record.');
      }
    });
  }

  // ── Excel upload ─────────────────────────────────────────────────────────
  downloadTemplate(): void {
    this.http.get(`${environment.apiUrl}/journal/v2/upload-template`, { responseType: 'blob' }).subscribe({
      next: blob => {
        const url = window.URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'TradeRakshak_Trade_Upload_Template.xlsx';
        document.body.appendChild(a);
        a.click();
        window.URL.revokeObjectURL(url);
        document.body.removeChild(a);
      },
      error: () => { this.uploadOk = false; this.uploadMsg = 'Could not download the format.'; }
    });
  }

  pickUpload(ev: Event): void {
    const input = ev.target as HTMLInputElement;
    this.uploadFile = input.files?.[0] || null;
    this.uploadResult = null;
    this.uploadMsg = '';
    input.value = '';
  }

  sendUpload(dryRun: boolean): void {
    if (!this.uploadFile || this.uploading()) return;
    this.uploading.set(true);
    this.uploadDry = dryRun;
    const fd = new FormData();
    fd.append('file', this.uploadFile, this.uploadFile.name);
    this.http.post<any>(`${environment.apiUrl}/journal/v2/upload?dryRun=${dryRun}`, fd).subscribe({
      next: r => {
        this.uploading.set(false);
        this.uploadResult = r?.data || null;
        this.uploadOk = !!this.uploadResult && (this.uploadResult.failed || 0) === 0;
        this.uploadMsg = this.uploadResult?.message || '';
        if (!dryRun) {
          this.uploadFile = null;
          this.refreshAll();
        }
      },
      error: e => {
        this.uploading.set(false);
        this.uploadOk = false;
        this.uploadResult = null;
        this.uploadMsg = e?.error?.message || 'The file could not be uploaded.';
      }
    });
  }

  exportCsv(): void {
    const q = new URLSearchParams(this.params()).toString();
    this.http.get(`${environment.apiUrl}/journal/v2/export${q ? '?' + q : ''}`,
                  { responseType: 'blob', observe: 'response' }).subscribe({
      next: res => {
        const url = window.URL.createObjectURL(res.body!);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'TradeRakshak_Trade_Journal.csv';
        document.body.appendChild(a);
        a.click();
        window.URL.revokeObjectURL(url);
        document.body.removeChild(a);
      },
      error: () => alert('Export failed.')
    });
  }

  /** Rupees, with a dash for nothing — zero and "not applicable" read differently. */
  money(v: any): string {
    const n = Number(v);
    if (v == null || isNaN(n)) return '—';
    return '₹' + n.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  }

  shortTime(v: any): string {
    const s = String(v || '');
    if (!s || s === 'null') return '—';
    return s.length > 16 ? s.slice(0, 16) : s;
  }

  private num(v: any): number { const n = Number(v); return isNaN(n) ? 0 : n; }
}
