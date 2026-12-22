import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';
import { environment } from '../../../environments/environment';
import { MarketCapSectionComponent } from './market-cap/market-cap-section.component';

type WarehouseRow = {
  dataType: string;
  sources: string[];
  acceptedFiles: string;
};

type BackendTable = {
  key: string;
  label: string;
  tableName: string;
  description: string;
};

type StockMasterPreviewRow = {
  id: number;
  exchange: string;
  symbol: string;
  companyName: string;
  sector: string;
  industry: string;
  segment: string;
  status: string;
  source: string;
  series: string;
  isin: string;
  actionType: string;
  remarks: string;
  dateTime: string;
};

type DependentSection = {
  section: string;
  route: string;
  tables: string;
  usage: string;
};

/** The Data Warehouse sections, in the order the navigation lists them. */
export type DwSection =
  | 'overview' | 'exchange' | 'instruments' | 'technical' | 'fundamental'
  | 'import' | 'monitor' | 'quality' | 'manual' | 'cleaning'
  | 'backup' | 'restore' | 'api' | 'history'
  | 'backfill' | 'maintenance' | 'brokers' | 'marketcap';

/** A business centre (D:\System Devlopment logic for data wherehouse.txt): one entry in the top
 *  navigation, holding one or more of the views above. */
export interface DwCentre {
  key: string; num: number; label: string; hint: string; adminOnly?: boolean;
  subs: { key: DwSection; label: string; tab?: 'technical' | 'fundamental' }[];
}

@Component({
  selector: 'app-data-management',
  standalone: true,
  imports: [CommonModule, FormsModule, MarketCapSectionComponent],
  styles: [`
    /* Business centres: card grid and the second row of tabs inside a centre. */
    .dc-grid { display:grid; grid-template-columns:repeat(auto-fill, minmax(150px, 1fr)); gap:8px; }
    .dc-subnav { display:flex; gap:2px; margin-bottom:10px; overflow-x:auto; white-space:nowrap; -webkit-overflow-scrolling:touch; }
    .dc-subnav .tab-btn { flex:0 0 auto; }
    @media (max-width: 639.98px) { .dc-grid { grid-template-columns:repeat(2, minmax(0, 1fr)); } }
    /* Manual-entry form fields: label above input, so a long label never squeezes the
       field it belongs to on a narrow screen. */
    .mf { display:flex; flex-direction:column; gap:4px; font-size:10px; color:var(--text-muted); }
    .mf > span { font-weight:600; }
    .mf input, .mf select { background:var(--surface-sunken); color:var(--text); border:1px solid var(--border);
                            border-radius:4px; padding:5px 7px; font-size:11px; width:100%; }
    .mf input:focus, .mf select:focus { outline:none; border-color:var(--bd-3b82f6, #3b82f6); }
    /* Indeterminate progress: used whenever the backend has not told us the total.
       A sliding sweep says "working, length unknown" without implying a measured
       fraction, which a part-filled bar would. */
    .progress-indeterminate { position:relative; overflow:hidden; }
    .progress-indeterminate::after {
      content:''; position:absolute; top:0; bottom:0; left:0; width:35%;
      background:linear-gradient(90deg, transparent, var(--bg-60a5fa, #60a5fa), transparent);
      animation: dwSweep 1.4s ease-in-out infinite;
    }
    @keyframes dwSweep {
      0%   { transform: translateX(-100%); }
      100% { transform: translateX(340%); }
    }
    @media (prefers-reduced-motion: reduce) {
      .progress-indeterminate::after { animation:none; width:100%; opacity:.35; }
    }
    /* ── Data Warehouse section navigation ──────────────────────────────────
       Wraps instead of scrolling horizontally: 14 items do not fit one row on a
       laptop, and a nav you have to scroll to discover hides its own contents. */
    .dw-nav { display:flex; flex-wrap:wrap; gap:6px; margin-bottom:14px;
              padding:10px; border:1px solid var(--border); border-radius:8px;
              background:var(--surface-sunken); }
    .dw-nav-btn { display:inline-flex; align-items:center; gap:6px;
                  background:var(--surface); color:var(--text-2); border:1px solid var(--border);
                  border-radius:6px; padding:6px 10px; font-size:11px;
                  font-weight:600; cursor:pointer; transition:background .12s,
                  border-color .12s, color .12s; }
    .dw-nav-btn:hover { background:var(--surface-raised); color:var(--tx-ffffff, #fff); border-color:var(--border-strong); }
    .dw-nav-btn.active { background:var(--bg-1d4ed8, #1d4ed8); color:#fff; border-color:var(--bd-3b82f6, #3b82f6); }
    .dw-nav-num { display:inline-flex; align-items:center; justify-content:center;
                  min-width:16px; height:16px; border-radius:4px;
                  background:var(--surface-sunken); color:var(--tx-7f9cc0, #7f9cc0); font-size:9px; font-weight:800; }
    .dw-nav-btn.active .dw-nav-num { background:var(--primary-soft); color:var(--tx-dbeafe, #dbeafe); }
    @media (max-width: 640px) {
      .dw-nav { gap:4px; padding:8px; }
      .dw-nav-btn { font-size:10px; padding:5px 8px; }
    }

    :host { display:block; min-height:100vh; background:var(--bg); color:var(--text); }
    .page { padding:20px; max-width:100%; }
    .title { font-size:22px; font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px; }
    .subtle { color:var(--text-muted); font-size:12px; }
    .panel { background:var(--surface); border:1px solid var(--border); border-radius:8px; overflow:hidden; }
    .table-wrap { overflow-x:auto; }
    table { width:100%; border-collapse:collapse; min-width:1240px; }
    th { background:var(--primary-soft); color:var(--tx-ffffff, #fff); font-size:13px; text-align:left; padding:10px; border-bottom:1px solid var(--border-strong); white-space:nowrap; }
    td { padding:10px; border-bottom:1px solid var(--border); font-size:12px; vertical-align:middle; }
    .warehouse-row { height:64px; }
    .warehouse-row td { border-bottom:0; vertical-align:middle; }
    .accepted-detail-row td { padding:0 10px 12px; border-bottom:1px solid var(--border); }
    tr:hover td { background:var(--surface-raised); }
    .select, .input { background:var(--surface-sunken); border:1px solid var(--border-strong); border-radius:6px; color:var(--text); padding:7px 8px; font-size:12px; width:100%; }
    .btn { border:0; border-radius:6px; padding:8px 12px; font-size:12px; font-weight:700; cursor:pointer; white-space:nowrap; }
    .btn-primary { background:var(--primary); color:#fff; }
    .btn-primary:hover { background:var(--primary-hover); }
    .btn-secondary { background:var(--surface-raised); color:var(--text-2); border:1px solid var(--border-strong); }
    .btn-danger { background:var(--bg-dc2626, #dc2626); color:#fff; }
    .btn:disabled { opacity:.45; cursor:not-allowed; }
    .chip { display:inline-flex; align-items:center; border-radius:999px; border:1px solid var(--border-strong); padding:3px 8px; color:var(--text-2); font-size:11px; margin:0 4px 4px 0; }
    .note { color:var(--text-muted); font-size:11px; line-height:1.4; }
    /* The cap is for the hint under a control in a table cell; a note in a panel uses the panel's width. */
    td .note { max-width:310px; }
    .data-type-cell { min-height:44px; display:flex; align-items:center; }
    .data-type-name { font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px; line-height:1.2; }
    .accepted-file { color:var(--text-muted); font-size:11px; line-height:1.25; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; max-width:720px; }
    .control-cell { vertical-align:middle; }
    .row-status { display:inline-flex; align-items:center; min-width:86px; justify-content:center; border-radius:999px; border:1px solid var(--border-strong); padding:4px 8px; font-size:11px; font-weight:800; color:var(--text-2); text-transform:capitalize; }
    .row-status.running { color:var(--tx-bfdbfe, #bfdbfe); border-color:var(--bd-2563eb, #2563eb); background:rgba(37,99,235,.16); }
    .row-status.completed { color:var(--tx-bbf7d0, #bbf7d0); border-color:var(--bd-16a34a, #16a34a); background:rgba(22,163,74,.16); }
    .row-status.failed { color:var(--tx-fecaca, #fecaca); border-color:var(--bd-dc2626, #dc2626); background:rgba(220,38,38,.16); }
    .row-status.stopped { color:var(--tx-fde68a, #fde68a); border-color:var(--bd-d97706, #d97706); background:rgba(217,119,6,.16); }
    .row-status.partial, .row-status.no-data { color:var(--tx-fde68a, #fde68a); border-color:var(--bd-d97706, #d97706); background:rgba(217,119,6,.16); }
    .row-result { margin-top:5px; font-size:11px; line-height:1.35; color:var(--text-2); min-width:200px; max-width:260px; white-space:normal; }
    .file { color:var(--text-2); font-size:11px; max-width:220px; }
    .status-backdrop { position:fixed; inset:0; background:rgba(0,0,0,.58); display:flex; align-items:flex-start; justify-content:center; z-index:10000; padding:24px 16px; overflow:auto; }
    .status-dialog { width:min(680px, 100%); max-height:calc(100vh - 48px); overflow:auto; background:var(--surface); border:1px solid var(--border-strong); border-radius:8px; padding:20px; box-shadow:0 18px 50px rgba(0,0,0,.4); }
    .backfill-sticky { position:sticky; top:0; z-index:20; margin-bottom:14px; background:var(--surface); border:1px solid var(--border-strong); border-left:4px solid var(--bd-60a5fa, #60a5fa); border-radius:8px; padding:12px 14px; }
    .mini-progress { height:8px; background:var(--border); border-radius:999px; overflow:hidden; margin-top:8px; }
    .status-title { color:var(--tx-ffffff, #fff); font-weight:800; font-size:16px; margin-bottom:8px; }
    .status-line { display:flex; flex-wrap:wrap; justify-content:space-between; gap:4px 14px; padding:8px 0; border-bottom:1px solid var(--border); font-size:12px; }
    /* Label keeps its one line; the value takes the rest and wraps only if it genuinely cannot fit. */
    .status-line > :first-child { flex-shrink:0; max-width:65%; }
    /* In a narrow grid cell the value moves under its label whole, rather than a date splitting in two. */
    .status-line > :last-child { margin-left:auto; text-align:right; }
    .status-line > :last-child { flex:1 1 auto; min-width:0; text-align:right; }
    .spinner { width:18px; height:18px; border:2px solid rgba(255,255,255,.3); border-top-color:var(--bd-60a5fa, #60a5fa); border-radius:50%; animation:spin .8s linear infinite; }
    .progress-grid { display:grid; grid-template-columns:112px 1fr; gap:12px; align-items:center; margin:10px 0; }
    /* Filled by a conic-gradient bound to the live percentage. It used to be a plain
       border with one edge coloured, which looked like a ring but could never move. */
    .progress-ring { width:96px; height:96px; border-radius:50%; display:grid; place-items:center; transition:background .4s ease; }
    .progress-ring-inner { width:78px; height:78px; border-radius:50%; background:var(--surface-sunken); display:grid; place-items:center; }
    .progress-bar { height:18px; border-radius:999px; background:var(--border); overflow:hidden; }
    .progress-fill { height:100%; background:var(--bg-60a5fa, #60a5fa); }
    .progress-meta { display:grid; grid-template-columns:1fr 1fr; gap:8px; margin-top:10px; }
    .progress-meta-item,.step-item { background:var(--surface-sunken); border:1px solid var(--border); border-radius:6px; padding:8px; }
    .step-track { display:grid; grid-template-columns:repeat(5,1fr); gap:8px; margin-top:12px; }
    .step-item.done { border-color:var(--bd-22c55e, #22c55e); }
    .step-item.running { border-color:var(--bd-60a5fa, #60a5fa); }
    .step-item.failed { border-color:var(--bd-ef4444, #ef4444); }
    .step-label { color:var(--text-2); font-size:10px; font-weight:800; }
    .pager { display:flex; align-items:center; justify-content:space-between; gap:10px; flex-wrap:wrap; padding:10px 14px; border-top:1px solid var(--border); }
    .pager-controls { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
    .dash-card { background:var(--surface); border:1px solid var(--border); border-radius:8px; padding:12px; text-align:center; }
    .dash-val { font-size:18px; font-weight:900; line-height:1.2; }
    .dash-label { color:var(--text-muted); font-size:10px; margin-top:4px; }
    .text-blue { color:var(--tx-60a5fa, #60a5fa); } .text-green { color:var(--tx-34d399, #34d399); } .text-red { color:var(--tx-f87171, #f87171); }
    .text-cyan { color:var(--tx-22d3ee, #22d3ee); } .text-amber { color:var(--tx-fbbf24, #fbbf24); } .text-purple { color:var(--tx-a78bfa, #a78bfa); }
    .text-slate { color:var(--text-muted); }
    .tab-btn { background:var(--surface); border:1px solid var(--border); color:var(--text-muted); padding:10px 20px; font-size:13px; font-weight:700; cursor:pointer; border-radius:6px 6px 0 0; border-bottom:0; }
    .tab-btn.active { background:var(--primary-soft); color:var(--tx-ffffff, #fff); border-color:var(--border-strong); }
    .tab-btn:hover:not(.active) { background:var(--surface-raised); color:var(--text-2); }
    .smart-step { display:flex; align-items:flex-start; gap:8px; padding:6px 0; border-bottom:1px solid var(--border); font-size:12px; }
    .smart-step-icon { width:18px; height:18px; flex-shrink:0; display:flex; align-items:center; justify-content:center; font-size:13px; }
    .error-code-badge { display:inline-block; background:rgba(245,158,11,.15); border:1px solid var(--bd-78350f, #78350f); border-radius:4px; padding:2px 8px; color:var(--tx-fbbf24, #fbbf24); font-family:monospace; font-size:11px; font-weight:700; white-space:nowrap; }
    .resolution-box { background:var(--surface-sunken); border:1px solid var(--border); border-radius:6px; padding:10px 12px; margin-top:8px; }
    .resolution-title { color:var(--tx-60a5fa, #60a5fa); font-size:11px; font-weight:700; margin-bottom:4px; }
    .resolution-text { color:var(--text-2); font-size:11px; line-height:1.5; }
    .sm-stats { display:grid; grid-template-columns:repeat(auto-fill,minmax(150px,1fr)); gap:10px; padding:14px; }
    .sm-stat { background:var(--surface-sunken); border:1px solid var(--border); border-radius:8px; padding:12px; text-align:center; }
    .sm-stat-val { font-size:20px; font-weight:900; line-height:1.2; }
    .sm-stat-label { color:var(--text-muted); font-size:10px; margin-top:4px; text-transform:uppercase; letter-spacing:.5px; }
    .sm-actions { display:flex; gap:8px; flex-wrap:wrap; padding:0 14px 14px; }
    .sm-filters { display:flex; gap:8px; flex-wrap:wrap; align-items:center; padding:10px 14px; border-bottom:1px solid var(--border); background:var(--surface); }
    .sm-filters .input, .sm-filters .select { width:auto; min-width:140px; padding:6px 8px; font-size:11px; }
    .badge { display:inline-flex; align-items:center; border-radius:999px; padding:3px 10px; font-size:10px; font-weight:700; text-transform:uppercase; letter-spacing:.3px; }
    .sm-empty { text-align:center; padding:40px 20px; }
    .sm-empty-icon { font-size:40px; margin-bottom:12px; opacity:.4; }
    .sm-empty-title { color:var(--tx-ffffff, #fff); font-size:15px; font-weight:700; margin-bottom:6px; }
    .sm-empty-text { color:var(--text-muted); font-size:12px; line-height:1.5; max-width:420px; margin:0 auto; }
    .sm-skeleton { height:14px; background:var(--surface-raised); border-radius:4px; animation:pulse 1.5s ease-in-out infinite; }
    .sm-log-row { display:grid; grid-template-columns:90px 1fr 80px 70px 70px 70px 70px 70px 1fr; gap:8px; padding:8px 14px; border-bottom:1px solid var(--border); font-size:11px; align-items:center; }
    .sm-log-header { background:var(--surface); font-weight:700; color:var(--text-muted); font-size:10px; text-transform:uppercase; }
    .sm-upload-preview { max-height:300px; overflow-y:auto; }
    .sm-success-msg { background:rgba(22,163,74,.12); border:1px solid #16a34a40; border-radius:8px; padding:12px 14px; margin:10px 14px; }
    .sm-error-msg { background:rgba(220,38,38,.12); border:1px solid #dc262640; border-radius:8px; padding:12px 14px; margin:10px 14px; }
    @keyframes pulse { 0%,100% { opacity:.4; } 50% { opacity:.8; } }
    @keyframes spin { to { transform:rotate(360deg); } }
  `],
  template: `
<div class="page">
  <div style="display:flex; align-items:flex-end; justify-content:space-between; gap:12px; margin-bottom:16px; flex-wrap:wrap;">
    <div>
      <h1 class="title">Data Management Center</h1>
      <p class="subtle">All market data in one place: what is stored, how it arrives, how good it is, and how it is kept safe.</p>
    </div>
    <div style="display:flex; gap:8px; align-items:center;">
      <!-- Status on request. A finished fetch stays on screen for an hour (the strip below the
           section tabs); after that its result is read from here rather than sitting on every
           screen indefinitely. -->
      <button class="btn btn-secondary" (click)="toggleStatusPanel()">
        {{ showStatusPanel ? 'Hide' : 'Fetch' }} Status
        @if (runningJobs().length) { <span class="dw-nav-num" style="margin-left:6px;">{{ runningJobs().length }}</span> }
      </button>
      <button class="btn btn-secondary" (click)="showFetchLogs = !showFetchLogs">{{ showFetchLogs ? 'Hide' : 'View' }} Fetch Logs</button>
    </div>
  </div>

  <!-- The eleven business centres. Each centre holds one or more of the views below; a centre with
       more than one shows them as a second row of tabs. -->
  <div class="dw-nav">
    @for (c of visibleCentres(); track c.key) {
      <button class="dw-nav-btn" [class.active]="dwCentre === c.key" (click)="setCentre(c)" [title]="c.hint">
        <span class="dw-nav-num">{{ c.num }}</span>{{ c.label }}@if (c.adminOnly) { <span title="Super Admin only" style="margin-left:4px;">🔒</span> }
      </button>
    }
  </div>
  @if (currentCentre(); as cc) {
    <div class="subtle" style="font-size:11px; margin:-4px 0 8px;">{{ cc.hint }}</div>
    @if (cc.subs.length > 1) {
      <div class="dc-subnav">
        @for (s of cc.subs; track s.key + (s.tab || '')) {
          <button class="tab-btn" [class.active]="dwSection === s.key && (!s.tab || warehouseTab === s.tab)" (click)="setSub(s)">{{ s.label }}</button>
        }
      </div>
    }
  }


  <!-- The sticky "Dhan Historical OHLCV Backfill" status banner was removed: every control it carried (Refresh Status, View Failed / Skipped, Retry, Stop) already exists in the main backfill panel below, so it duplicated buttons and screen space. Its two most-used buttons now sit in the Skipped & Failed Stocks panel, which is where you go when a fetch has gone wrong. -->

  <!-- Dashboard Cards -->
  @if (dwSection === 'overview') {
  <div class="panel" style="margin-bottom:12px; padding:12px 14px;">
    <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap; margin-bottom:10px;">
      <div>
        <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Data overview</div>
        <div class="subtle" style="font-size:11px;">Measured {{ centreOverview?.measured_at || '…' }}. A figure that cannot be measured shows "Not measured", never a guess.</div>
      </div>
      <button class="btn btn-secondary" (click)="loadCentreOverview(true)" [disabled]="centreOverviewLoading">{{ centreOverviewLoading ? 'Reading…' : 'Refresh' }}</button>
    </div>
    @if (centreOverviewError) { <div class="subtle" style="color:var(--tx-fca5a5, #fca5a5); margin-bottom:8px;">⚠ {{ centreOverviewError }}</div> }
    <div class="dc-grid">
      <div class="dash-card"><div class="dash-val text-blue">{{ fmtCount(centreOverview?.total_symbols) }}</div><div class="dash-label">Total symbols</div></div>
      <div class="dash-card"><div class="dash-val text-cyan">{{ fmtCount(centreOverview?.technical_records) }}</div><div class="dash-label">Technical records</div></div>
      <div class="dash-card"><div class="dash-val text-purple">{{ fmtCount(centreOverview?.fundamental_records) }}</div><div class="dash-label">Fundamental records</div></div>
      <div class="dash-card"><div class="dash-val text-slate">{{ fmtCount(centreOverview?.historical_records) }}</div><div class="dash-label">Historical records</div></div>
      <div class="dash-card" [title]="centreOverview?.live_note || ''"><div class="dash-val text-green">{{ fmtCount(centreOverview?.live_records) }}</div><div class="dash-label">Live records (today)</div></div>
      <div class="dash-card"><div class="dash-val text-blue">{{ fmtCount(centreOverview?.connected_brokers) }}</div><div class="dash-label">Connected brokers</div></div>
      <div class="dash-card" [title]="centreOverview?.missing_note || ''"><div class="dash-val" [class.text-amber]="(centreOverview?.missing_data_count || 0) > 0" [class.text-green]="centreOverview?.missing_data_count === 0">{{ (centreOverview?.missing_data_count || 0) > 0 ? '⚠ ' : '' }}{{ fmtCount(centreOverview?.missing_data_count) }}</div><div class="dash-label">Missing data count</div></div>
      <div class="dash-card"><div class="dash-val text-amber" style="font-size:14px;">{{ centreOverview?.backfill ? (backfillWord(centreOverview.backfill.status) + (centreOverview.backfill.pct != null ? ' · ' + centreOverview.backfill.pct + '%' : '')) : 'None on record' }}</div><div class="dash-label">Backfill status</div></div>
      <div class="dash-card"><div class="dash-val text-slate" style="font-size:13px;">{{ centreOverview?.last_backup?.at || 'None on record' }}</div><div class="dash-label">Last backup{{ centreOverview?.last_backup ? ' · ' + (centreOverview.last_backup.status | lowercase) : '' }}</div></div>
      <div class="dash-card"><div class="dash-val text-slate" style="font-size:13px;">{{ centreOverview?.last_restore?.at || 'None on record' }}</div><div class="dash-label">Last restore{{ centreOverview?.last_restore ? ' · ' + (centreOverview.last_restore.status | lowercase) : '' }}</div></div>
      <div class="dash-card" [title]="centreOverview?.health?.rule || ''"><div class="dash-val" [class.text-green]="(centreOverview?.health?.score ?? -1) >= 80" [class.text-amber]="(centreOverview?.health?.score ?? 100) < 80 && (centreOverview?.health?.score ?? 100) >= 50" [class.text-red]="(centreOverview?.health?.score ?? 100) < 50">{{ centreOverview?.health?.score != null ? healthIcon(centreOverview.health.score) + ' ' + centreOverview.health.score + ' / 100' : 'Not measured' }}</div><div class="dash-label">Database health score</div></div>
      <div class="dash-card" [title]="centreOverview?.storage_note || ''"><div class="dash-val text-purple" style="font-size:14px;">{{ centreOverview?.storage_used || 'Not measured' }}</div><div class="dash-label">Storage used</div></div>
      <div class="dash-card" [title]="centreOverview?.storage_note || ''"><div class="dash-val text-green" style="font-size:14px;">{{ centreOverview?.storage_available || 'Not measured' }}</div><div class="dash-label">Storage available</div></div>
    </div>
    @if (centreOverview?.health?.parts?.length) {
      <div class="table-wrap" style="margin-top:10px;">
        <table style="min-width:560px;">
          <thead><tr><th>Health check</th><th>Result</th><th>Detail</th></tr></thead>
          <tbody>
            @for (p of centreOverview.health.parts; track p.name) {
              <tr><td>{{ p.name }}</td><td><span [class]="healthClass(p.status)">{{ healthWord(p.status) }}</span></td><td class="subtle">{{ p.detail }}</td></tr>
            }
          </tbody>
        </table>
      </div>
    }
  </div>
  <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:4px 0 6px;">Fetch activity</div>
  <div style="display:grid; grid-template-columns:repeat(auto-fill, minmax(160px, 1fr)); gap:10px; margin-bottom:16px;">
    <div class="dash-card"><div class="dash-val text-blue">{{ dashStats?.todayFetchCount || 0 }}</div><div class="dash-label">Today's Fetches</div></div>
    <div class="dash-card"><div class="dash-val text-green">{{ dashStats?.completedJobs || 0 }}</div><div class="dash-label">Completed Jobs</div></div>
    <div class="dash-card"><div class="dash-val text-red">{{ dashStats?.failedJobs || 0 }}</div><div class="dash-label">Failed Jobs</div></div>
    <div class="dash-card"><div class="dash-val text-cyan">{{ (dashStats?.totalRows || 0) | number }}</div><div class="dash-label">Total Rows Imported</div></div>
    <div class="dash-card"><div class="dash-val text-amber">{{ dashStats?.marketDataCount || 0 | number }}</div><div class="dash-label">Market Data Rows</div></div>
    <div class="dash-card"><div class="dash-val text-purple">{{ dashStats?.databaseSize || 'N/A' }}</div><div class="dash-label">Database Size</div></div>
    <div class="dash-card"><div class="dash-val text-slate" style="font-size:11px;">{{ dashStats?.lastSync || 'Never' }}</div><div class="dash-label">Last Sync</div></div>
  </div>
  }

  <!-- Live Fetch Progress -->
  @if (fetchProgress?.status === 'running') {
    <div class="panel" style="margin-bottom:16px; border-left:4px solid var(--bd-60a5fa, #60a5fa);">
      <div style="padding:14px;">
        <div style="display:flex; justify-content:space-between; align-items:center; gap:12px; flex-wrap:wrap;">
          <div>
            <div style="display:flex; align-items:center; gap:8px;">
              <div class="spinner"></div>
              <span style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Parallel Fetch Engine Running</span>
            </div>
            <div class="subtle" style="margin-top:4px;">{{ fetchProgress.message }}</div>
          </div>
          <div style="display:flex; gap:12px; align-items:center;">
            <span class="text-blue" style="font-weight:900; font-size:20px;">{{ fetchProgress.percentage || 0 }}%</span>
            <span class="subtle">{{ fetchProgress.processed || 0 }}/{{ fetchProgress.total || 0 }} dates</span>
          </div>
        </div>
        <div class="progress-bar" style="margin-top:10px;">
          <div class="progress-fill" [style.width.%]="fetchProgress.percentage || 0" style="transition:width .5s;"></div>
        </div>
        <div style="display:grid; grid-template-columns:repeat(auto-fill, minmax(140px, 1fr)); gap:8px; margin-top:10px;">
          <div class="dash-card"><div class="dash-val text-blue" style="font-size:14px;">{{ fetchProgress.avgDownloadMs || 0 }}ms</div><div class="dash-label">Avg Download</div></div>
          <div class="dash-card"><div class="dash-val text-green" style="font-size:14px;">{{ formatBytes(fetchProgress.totalBytesDownloaded || 0) }}</div><div class="dash-label">Downloaded</div></div>
          <div class="dash-card"><div class="dash-val text-amber" style="font-size:14px;">{{ fetchProgress.dataType || '-' }}</div><div class="dash-label">Data Type</div></div>
          <div class="dash-card"><div class="dash-val text-cyan" style="font-size:14px;">{{ fetchProgress.source || '-' }}</div><div class="dash-label">Source</div></div>
        </div>
      </div>
    </div>
  }

  <!-- Engine Performance Stats -->
  @if (dashStats?.fetchThreadCount && (dwSection === 'overview' || dwSection === 'monitor')) {
    <div style="display:grid; grid-template-columns:repeat(auto-fill, minmax(140px, 1fr)); gap:8px; margin-bottom:16px;">
      <div class="dash-card"><div class="dash-val text-blue" style="font-size:14px;">{{ dashStats.fetchThreadCount }}</div><div class="dash-label">Parallel Threads</div></div>
      <div class="dash-card"><div class="dash-val text-green" style="font-size:14px;">{{ dashStats.avgDownloadMs || 0 }}ms</div><div class="dash-label">Avg Download</div></div>
      <div class="dash-card"><div class="dash-val text-cyan" style="font-size:14px;">{{ dashStats.avgImportMs || 0 }}ms</div><div class="dash-label">Avg Import</div></div>
      <div class="dash-card"><div class="dash-val text-amber" style="font-size:14px;">{{ dashStats.cacheSize || 0 }}</div><div class="dash-label">Cache Entries</div></div>
      <div class="dash-card"><div class="dash-val text-purple" style="font-size:14px;">{{ dashStats.cacheHitRate || '0%' }}</div><div class="dash-label">Cache Hit Rate</div></div>
      <div class="dash-card"><div class="dash-val" style="font-size:14px;" [class]="dashStats.skipExisting ? 'text-green' : 'text-red'">{{ dashStats.skipExisting ? 'ON' : 'OFF' }}</div><div class="dash-label">Skip Existing</div></div>
      <div class="dash-card">
        <button class="btn btn-secondary" (click)="clearFetchCache()" style="font-size:10px; padding:4px 8px;">Clear Cache</button>
        <div class="dash-label" style="margin-top:4px;">API Cache</div>
      </div>
    </div>
  }

  <!-- The "Processing Progress Dashboard" (last 5 fetch logs) was removed on request. Its data is still available: per-job progress is shown in the backfill panel, and the full history lives in the fetch log table further down this screen. loadRecentFetchLogs() is kept because other views call it. -->

  <!-- Fetch Logs Panel -->
  @if (showFetchLogs) {
    <div class="panel" style="margin-bottom:16px;">
      <div style="padding:12px 14px; border-bottom:1px solid var(--border); display:flex; justify-content:space-between; align-items:center;">
        <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Fetch History</div>
        <button class="btn btn-secondary" (click)="loadFetchLogs()" style="padding:4px 10px;">Refresh</button>
      </div>
      <div class="table-wrap">
        <table style="min-width:900px;">
          <thead>
            <tr>
              <th>Date/Time</th><th>Data Type</th><th>Source</th><th>Date Range</th>
              <th>Status</th><th>Rows</th><th>Skipped</th><th>Duration</th><th>Error Code</th><th>Message</th>
            </tr>
          </thead>
          <tbody>
            @for (lg of fetchLogs; track lg.id) {
              <tr>
                <td style="white-space:nowrap;">{{ lg.createdAt }}</td>
                <td>{{ lg.dataType }}</td>
                <td>{{ lg.source }}</td>
                <td style="white-space:nowrap;">{{ lg.fromDate }} → {{ lg.toDate }}</td>
                <td><span class="row-status" [class]="lg.status">{{ lg.status }}</span></td>
                <td style="text-align:right;">{{ lg.rowsImported }}</td>
                <td style="text-align:right;">{{ lg.skippedCount }}</td>
                <td>{{ lg.durationMs > 1000 ? (lg.durationMs / 1000 | number:'1.1-1') + 's' : lg.durationMs + 'ms' }}</td>
                <td><span style="color:var(--tx-f59e0b, #f59e0b); font-family:monospace;">{{ lg.errorCode || '-' }}</span></td>
                <td style="max-width:250px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;">{{ lg.message }}</td>
              </tr>
            }
            @if (fetchLogs.length === 0) {
              <tr><td colspan="10" style="text-align:center; padding:20px; color:var(--text-faint);">No fetch logs yet</td></tr>
            }
          </tbody>
        </table>
      </div>
    </div>
  }

  <!-- ══ Data Warehouse navigation ════════════════════════════════════════════
       Replaces the two-button Technical/Fundamental strip. That strip is NOT gone -
       it still exists below, scoped to the sections that actually fetch, because
       warehouseTab still drives which fetch list the Data Type panel shows and which
       branch loadPreview() takes. This is the section chooser, which is a different
       question from which data category you are fetching. -->
  <!-- ══ Fetch status strip ═══════════════════════════════════════════════════
       Rendered in EVERY section. Progress used to live where each fetch was started - the
       backfill's only in Fetching Monitor, index fetches only in Exchange & Market - so moving
       to another section lost sight of it. Running work always shows here. A finished job shows
       its result for one hour and then leaves; Fetch Status (top right) still has it. -->
  @for (j of stripJobs(); track j.key) {
    <div class="panel" style="margin-bottom:10px; padding:10px 14px;"
         [style.border-left]="'4px solid ' + jobColor(j.status)">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:12px; flex-wrap:wrap;">
        <div style="display:flex; align-items:center; gap:8px; min-width:0;">
          @if (j.running) { <div class="spinner"></div> }
          <strong style="color:var(--tx-ffffff, #fff); font-size:13px;">{{ j.name }}</strong>
          <span style="font-size:11px; font-weight:700; text-transform:capitalize;" [style.color]="jobColor(j.status)">{{ jobStatusText(j.status) }}</span>
          @if (!j.running && j.finishedAtMs) {
            <span class="subtle" style="font-size:11px;">· finished {{ timeAgo(j.finishedAtMs) }}</span>
          }
        </div>
        <div style="display:flex; gap:6px; align-items:center;">
          @if (j.progressLabel) { <strong style="color:var(--tx-ffffff, #fff); font-size:13px;">{{ j.progressLabel }}</strong> }
          @if (j.canOpenDetails) {
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="openJobDetails(j)">Details</button>
          }
          @if (j.section && j.section !== dwSection) {
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="setSection(j.section)">Go to section</button>
          }
          @if (!j.running) {
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="dismissJob(j)"
                    title="Hide this result. It stays available under Fetch Status.">Dismiss</button>
          }
        </div>
      </div>
      @if (j.running) {
        <div class="progress-bar" style="height:6px; margin-top:8px;">
          @if (j.pct !== null) {
            <div class="progress-fill" [style.width.%]="j.pct" style="transition:width .5s;"></div>
          } @else {
            <div class="progress-fill progress-indeterminate" style="width:100%; background:var(--surface-raised);"></div>
          }
        </div>
      }
      @if (j.counts) { <div class="subtle" style="font-size:11px; margin-top:6px;">{{ j.counts }}</div> }
      @if (j.message) {
        <div class="subtle" style="font-size:11px; margin-top:4px; white-space:nowrap; overflow:hidden; text-overflow:ellipsis;"
             [title]="j.message">{{ j.message }}</div>
      }
    </div>
  }

  @if (showStatusPanel) {
    <div class="panel" style="margin-bottom:14px;">
      <div style="padding:12px 14px; border-bottom:1px solid var(--border); display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Fetch Status</div>
          <div class="subtle" style="font-size:11px;">Running work, the latest result of each fetch, and the last few fetch log entries. Read from the server when you press Refresh.</div>
        </div>
        <div style="display:flex; gap:6px;">
          <button class="btn btn-secondary" style="font-size:11px;" (click)="refreshStatusPanel()">Refresh</button>
          <button class="btn btn-secondary" style="font-size:11px;" (click)="showStatusPanel = false">Close</button>
        </div>
      </div>
      <div class="table-wrap">
        <table style="min-width:820px;">
          <thead><tr><th>Fetch</th><th>Status</th><th>Progress / Result</th><th>Started</th><th>Finished</th><th>Message</th><th></th></tr></thead>
          <tbody>
            @for (j of trackedJobs(); track j.key) {
              <tr>
                <td style="font-weight:700; color:var(--tx-ffffff, #fff);">{{ j.name }}</td>
                <td><span style="font-weight:700; text-transform:capitalize;" [style.color]="jobColor(j.status)">{{ jobStatusText(j.status) }}</span></td>
                <td style="font-size:11px;">{{ j.progressLabel || '' }} {{ j.counts || '' }}</td>
                <td style="font-size:11px; white-space:nowrap;">{{ j.startedAt || '-' }}</td>
                <td style="font-size:11px; white-space:nowrap;">{{ j.running ? '-' : (j.finishedAtMs ? timeAgo(j.finishedAtMs) : (j.finishedAt || '-')) }}</td>
                <td style="font-size:11px; max-width:320px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;" [title]="j.message || ''">{{ j.message || '' }}</td>
                <td style="white-space:nowrap;">
                  @if (j.canOpenDetails) {
                    <button class="btn-outline" style="font-size:9px; padding:3px 8px;" (click)="openJobDetails(j)">Details</button>
                  }
                  @if (j.section) {
                    <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;" (click)="openJobSection(j)">Open</button>
                  }
                </td>
              </tr>
            }
            @if (!trackedJobs().length) {
              <tr><td colspan="7" style="text-align:center; padding:16px; color:var(--text-faint);">No fetch has run since this screen was opened, and no backfill is on record.</td></tr>
            }
          </tbody>
        </table>
      </div>
      <div style="padding:10px 14px 4px; font-weight:700; color:var(--text-2); font-size:12px;">Latest fetch log entries</div>
      <div class="table-wrap">
        <table style="min-width:820px;">
          <thead><tr><th>Date/Time</th><th>Data Type</th><th>Source</th><th>Range</th><th>Status</th><th style="text-align:right;">Rows</th><th>Message</th></tr></thead>
          <tbody>
            @for (lg of recentFetchLogs; track lg.id) {
              <tr>
                <td style="font-size:11px; white-space:nowrap;">{{ lg.createdAt }}</td>
                <td style="font-size:11px;">{{ lg.dataType }}</td>
                <td style="font-size:11px;">{{ lg.source }}</td>
                <td style="font-size:11px; white-space:nowrap;">{{ lg.fromDate }} → {{ lg.toDate }}</td>
                <td><span class="row-status" [class]="lg.status">{{ lg.status }}</span></td>
                <td style="text-align:right; font-size:11px;">{{ lg.rowsImported }}</td>
                <td style="font-size:11px; max-width:300px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;" [title]="lg.message || ''">{{ lg.message }}</td>
              </tr>
            }
            @if (!recentFetchLogs.length) {
              <tr><td colspan="7" style="text-align:center; padding:12px; color:var(--text-faint);">No fetch log entries.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </div>
  }

  <!-- Still needed by the fetch panels below, so it is rendered only where it means
       something rather than on every section. -->
  <!-- The Technical / Fundamental fetch strip is gone: the centre chosen above (Technical Data
       Center or Fundamental Data Center) now sets warehouseTab. -->


  @if (dwSection === 'import') {
  <div class="panel">
    <div class="table-wrap">
      <table>
        <thead>
          <tr>
            <th style="width:210px;">Data Type</th>
            <th style="width:210px;">Source</th>
            <th style="width:150px;">From Date</th>
            <th style="width:150px;">To Date</th>
            <th style="width:130px;">Fetch Data</th>
            <th style="width:150px;">Status</th>
            <th style="width:150px;">Format Download</th>
            <th style="width:260px;">Upload Data As Per Format</th>
          </tr>
        </thead>
        <tbody>
          @for (row of filteredRows(); track row.dataType) {
            <tr class="warehouse-row">
              <td>
                <div class="data-type-cell">
                  <div class="data-type-name">{{ row.dataType }}</div>
                </div>
              </td>
              <td class="control-cell">
                <select class="select" [(ngModel)]="selectedSources[row.dataType]" [disabled]="isActivityRunning()">
                  @for (src of row.sources; track src) {
                    <option [ngValue]="src">{{ src }}</option>
                  }
                </select>
                @if (isBroker(row)) {
                  <div style="margin-top:8px;">
                    <select class="select" [(ngModel)]="selectedBrokers[row.dataType]" [disabled]="isActivityRunning() || activeBrokers.length === 0">
                      @if (activeBrokers.length === 0) {
                        <option [ngValue]="null">No verified broker connected</option>
                      } @else {
                        @for (broker of activeBrokers; track broker.id) {
                          <option [ngValue]="broker.id">{{ broker.broker_label }} - {{ broker.client_id }}</option>
                        }
                      }
                    </select>
                    <div class="note" style="margin-top:6px;">
                      Connect and verify broker from Broker menu first.
                    </div>
                  </div>
                }
              </td>
              @if (nseSnapshotNote(row); as note) {
                <!-- NSE serves only the current option chain (NIFTY) and the latest FII/DII day: no dates to pick (Task 4). -->
                <td class="control-cell" colspan="2"><span class="subtle">{{ note }}</span></td>
              } @else {
              <td class="control-cell">
                @if (requiresDate(row)) {
                  <input class="input" type="date" [(ngModel)]="dateForms[row.dataType].fromDate" [disabled]="isActivityRunning()">
                } @else {
                  <span class="subtle">Not required</span>
                }
              </td>
              <td class="control-cell">
                @if (requiresDate(row)) {
                  <input class="input" type="date" [(ngModel)]="dateForms[row.dataType].toDate" [disabled]="isActivityRunning()">
                } @else {
                  <span class="subtle">Not required</span>
                }
              </td>
              }
              <td class="control-cell">
                @if (!isManual(row)) {
                  <button class="btn btn-primary" (click)="fetchData(row)" [disabled]="isActivityRunning()">Fetch</button>
                } @else {
                  <span class="subtle">Manual only</span>
                }
              </td>
              <td class="control-cell">
                <span class="row-status" [ngClass]="rowStatusClass(row)">{{ rowStatus(row) }}</span>
                @if (rowResult(row); as rr) {
                  <div class="row-result">
                    @if (rr.source) { <div class="subtle">{{ rr.source }}</div> }
                    @if (rr.finished) { <div>Rows saved: <strong [style.color]="rowsSavedColor(rr.rowsSaved, rr.status)">{{ rr.rowsSaved | number }}</strong></div> }
                    @if (rr.reason) { <div>{{ rr.reason }}</div> }
                    @if (rr.lastRunAt) { <div class="subtle">Last run {{ rr.lastRunAt }}</div> }
                  </div>
                }
              </td>
              <td class="control-cell">
                @if (isManual(row)) {
                  <button class="btn btn-secondary" (click)="downloadFormat(row)" [disabled]="isActivityRunning()">Download</button>
                } @else {
                  <span class="subtle">Source format</span>
                }
              </td>
              <td class="control-cell">
                @if (isManual(row)) {
                  <input class="file" type="file" multiple
                    accept=".csv,.txt,.zip,.xlsx,.xls,.json,.dat"
                    [disabled]="isActivityRunning()"
                    (change)="manualUpload(row, $event)">
                } @else {
                  <span class="subtle">Select Manual source to upload</span>
                }
              </td>
            </tr>
            <tr class="accepted-detail-row">
              <td colspan="4">
                <div class="accepted-file" [title]="row.acceptedFiles">
                  Accepted file: {{ row.acceptedFiles }}
                </div>
              </td>
              <td colspan="4"></td>
            </tr>
          }
        </tbody>
      </table>
    </div>
  </div>
  }

  <!-- INDEX MEMBERSHIP - which stocks come under which index -->
  @if (dwSection === 'exchange') {
  <div class="panel" style="margin-top:14px; padding:14px;">
    <div style="display:flex; justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:flex-start;">
      <div>
        <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Index Membership</div>
        <p class="subtle" style="line-height:1.6; max-width:940px;">
          Which stocks come under which index, taken from NSE&rsquo;s own published constituent lists.
          A stock can sit in several at once &mdash; NIFTY 500, NIFTY MIDCAP 150 and NIFTY PHARMA together &mdash;
          so each membership is stored as its own row rather than a column per index.
          NSE reviews these twice a year; refresh after a rebalance.
        </p>
      </div>
      <div style="display:flex; gap:8px; flex-wrap:wrap;">
        <button class="btn btn-primary" (click)="refreshIndexMembership()" [disabled]="indexMembershipLoading">
          {{ indexMembershipLoading ? 'Fetching from NSE...' : 'Fetch Index Membership' }}
        </button>
        <button class="btn btn-secondary" (click)="loadIndexMembership()" [disabled]="indexMembershipLoading">Refresh Status</button>
      </div>
    </div>

    <!-- Status strip, same shape as the backfill panel above: the headline numbers on one row
         before any per-item detail. -->
    <div style="margin-top:12px; display:grid; grid-template-columns:repeat(auto-fit,minmax(160px,1fr)); gap:8px;">
      <div class="status-line"><span>Status</span><strong>{{ indexMembershipStatus() }}</strong></div>
      <div class="status-line"><span>Lists Loaded</span><strong>{{ indexMembershipLoaded.length }} / {{ indexMembershipAvailable.length || 24 }}</strong></div>
      <div class="status-line"><span>Memberships</span><strong>{{ indexMembershipTotalStocks() | number }}</strong></div>
      <div class="status-line"><span>Dropped</span><strong>{{ indexMembershipTotalDropped() | number }}</strong></div>
      <div class="status-line"><span>As On</span><strong>{{ indexMembershipAsOn() }}</strong></div>
    </div>

    @if (indexMembershipMessage && isRecent(indexMembershipFinishedAtMs)) {
      <div style="margin-top:10px; font-size:11px;"
           [style.color]="indexMembershipFailed ? 'var(--tx-f87171, #f87171)' : 'var(--tx-34d399, #34d399)'">{{ indexMembershipMessage }}</div>
    }

    @if (indexMembershipLoaded.length > 0) {
      <div style="margin-top:14px;">
        <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
          <div style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:13px;">Index Lists
            <span class="subtle" style="margin-left:8px;">{{ indexMembershipLoaded.length }} of {{ indexMembershipAvailable.length || 24 }} loaded</span>
          </div>
          <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="loadIndexMembership()">Refresh</button>
        </div>
        <div style="display:grid; grid-template-columns:repeat(auto-fill,minmax(220px,1fr)); gap:10px;">
          @for (ix of indexMembershipLoaded; track ix.index_key) {
            <div style="background:var(--surface-sunken); border:1px solid var(--border); border-radius:8px; padding:12px; border-left:3px solid {{ indexBorderColor(ix) }};">
              <div style="display:flex; justify-content:space-between; align-items:center; gap:6px; margin-bottom:6px;">
                <strong style="color:var(--tx-ffffff, #fff); font-size:13px;">{{ ix.index_name }}</strong>
                <span [class]="'badge ' + indexBadgeClass(ix)">{{ ix.stocks > 0 ? 'loaded' : 'empty' }}</span>
              </div>
              <div style="font-size:11px; color:var(--text-muted); margin-bottom:4px;">as on {{ ix.as_on || '-' }}</div>
              <div style="display:grid; grid-template-columns:1fr 1fr; gap:4px; font-size:10px; color:var(--text-muted); margin-top:4px;">
                <div title="Stocks currently in this index.">Stocks: <span style="color:var(--tx-60a5fa, #60a5fa);">{{ ix.stocks }}</span></div>
                <div title="Stocks that were in this index at an earlier refresh and have since dropped out. Kept, not deleted, so a past ranking stays explainable.">Dropped: <span style="color:var(--tx-fbbf24, #fbbf24);">{{ ix.dropped || 0 }}</span></div>
              </div>
            </div>
          }
        </div>
      </div>
    } @else if (!indexMembershipLoading) {
      <div class="subtle" style="margin-top:12px; font-size:11px;">
        Nothing loaded yet. Press <strong>Fetch Index Membership</strong> to pull
        {{ indexMembershipAvailable.length || 24 }} constituent lists from NSE.
      </div>
    }

    <!-- Nifty 500 daily history: what Market Health and the Opportunity Scanner need, which
         constituents do not have it, and one button to fetch exactly those. -->
    <div style="margin-top:14px; padding-top:12px; border-top:1px solid var(--border);">
      <div style="display:flex; justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:flex-end;">
        <div>
          <div style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:12px; margin-bottom:3px;">Nifty 500 Daily History &middot; Market Health</div>
          <p class="subtle" style="line-height:1.6; max-width:820px; margin:0;">
            The Market Health Score is measured on every Nifty 500 constituent and needs
            {{ n500Coverage?.required_sessions || 200 }} daily sessions per stock; it is published once at least
            {{ n500Coverage?.min_coverage_pct || 90 }}% of them have it. Fetch runs the Dhan daily backfill over the
            Nifty 500 only, from {{ n500Coverage?.suggested_from_date || '400 days back' }} to today &mdash;
            months already stored are skipped, so it fills gaps rather than re-downloading.
          </p>
        </div>
        <div style="display:flex; gap:8px; flex-wrap:wrap;">
          <button class="btn btn-primary" (click)="fetchNifty500History()"
                  [disabled]="!n500Coverage?.membership_loaded || isDhanBackfillActive()"
                  [title]="!n500Coverage?.membership_loaded ? 'Fetch Index Membership first - there is no Nifty 500 list yet.' : 'Daily candles for the Nifty 500 constituents, through your verified Dhan connection.'">
            Fetch Nifty 500 Daily History
          </button>
          <button class="btn btn-secondary" (click)="loadNifty500Coverage()" [disabled]="n500CoverageLoading">
            {{ n500CoverageLoading ? 'Checking...' : 'Check Coverage' }}
          </button>
        </div>
      </div>

      @if (n500Coverage; as c) {
        @if (!c.membership_loaded) {
          <div style="margin-top:8px; font-size:11px; color:var(--tx-fbbf24, #fbbf24);">
            Nifty 500 membership is not loaded. Press <strong>Fetch Index Membership</strong> above first.
          </div>
        } @else {
          <div style="margin-top:10px; display:grid; grid-template-columns:repeat(auto-fit,minmax(150px,1fr)); gap:8px;">
            <div class="status-line"><span>Members</span><strong>{{ c.members }}</strong></div>
            <div class="status-line"><span>{{ c.required_sessions }}+ Sessions</span><strong style="color:var(--tx-34d399, #34d399);">{{ c.full_history }} ({{ c.coverage_pct }}%)</strong></div>
            <div class="status-line"><span>Short History</span><strong style="color:var(--tx-fbbf24, #fbbf24);">{{ c.short_history_count }}</strong></div>
            <div class="status-line"><span>No Daily Data</span><strong style="color:var(--tx-f87171, #f87171);">{{ c.no_data_count }}</strong></div>
            <div class="status-line"><span>Behind {{ c.newest_session || '-' }}</span><strong>{{ c.stale_count }}</strong></div>
            <div class="status-line"><span>Market Health</span>
              <strong [style.color]="c.coverage_pct >= c.min_coverage_pct ? 'var(--tx-34d399, #34d399)' : 'var(--tx-f87171, #f87171)'">
                {{ c.coverage_pct >= c.min_coverage_pct ? 'Can be calculated' : 'Not enough data' }}</strong></div>
          </div>
          @if (c.short_history_count || c.no_data_count || c.stale_count) {
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px; margin-top:8px;"
                    (click)="n500CoverageOpen = !n500CoverageOpen">
              {{ n500CoverageOpen ? 'Hide' : 'Show' }} stocks with missing data
            </button>
          }
          @if (n500CoverageOpen) {
            <div style="margin-top:8px; max-height:240px; overflow-y:auto; background:var(--surface-sunken); border:1px solid var(--border);
                        border-radius:8px; padding:10px; font-family:monospace; font-size:10.5px; line-height:1.7;">
              @if (c.no_data?.length) {
                <div style="color:var(--tx-f87171, #f87171);">No daily data ({{ c.no_data.length }}) &mdash; never fetched, or the symbol differs in the candle table:</div>
                <div style="color:var(--text-2); margin-bottom:8px;">{{ c.no_data.join(', ') }}</div>
              }
              @if (c.short_history?.length) {
                <div style="color:var(--tx-fbbf24, #fbbf24);">Fewer than {{ c.required_sessions }} sessions ({{ c.short_history.length }}) &mdash; symbol (sessions stored):</div>
                <div style="color:var(--text-2); margin-bottom:8px;">
                  @for (x of c.short_history; track x.symbol) { <span>{{ x.symbol }} ({{ x.sessions }})&nbsp; </span> }
                </div>
              }
              @if (c.stale?.length) {
                <div style="color:var(--tx-fca5a5, #fca5a5);">Newest candle older than {{ c.newest_session }} ({{ c.stale.length }}) &mdash; symbol (last session):</div>
                <div style="color:var(--text-2);">
                  @for (x of c.stale; track x.symbol) { <span>{{ x.symbol }} ({{ x.last_session }})&nbsp; </span> }
                </div>
              }
            </div>
          }
        }
      } @else if (!n500CoverageLoading) {
        <div class="subtle" style="font-size:11px; margin-top:8px;">Coverage not checked yet.</div>
      }
    </div>

    <!-- Index price history. Separate concern from membership: one is who is in the index,
         the other is what the index did. -->
    <div style="margin-top:14px; padding-top:12px; border-top:1px solid var(--border);">
      <div style="display:flex; justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:flex-end;">
        <div>
          <div style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:12px; margin-bottom:3px;">Index Price History</div>
          <p class="subtle" style="line-height:1.6; max-width:820px; margin:0;">
            Daily open/high/low/close for every NSE index, plus P/E, P/B and dividend yield, from
            NSE&rsquo;s all-index close file &mdash; one request per trading day covers every index
            at once. Market holidays publish no file and are skipped.
          </p>
        </div>
        <div style="display:flex; gap:8px; align-items:flex-end; flex-wrap:wrap;">
          <div>
            <label class="subtle">From</label>
            <input class="input" type="date" style="max-width:150px;" [(ngModel)]="indexHistoryFrom" [disabled]="indexHistoryLoading">
          </div>
          <div>
            <label class="subtle">To</label>
            <input class="input" type="date" style="max-width:150px;" [(ngModel)]="indexHistoryTo" [disabled]="indexHistoryLoading">
          </div>
          <button class="btn btn-primary" (click)="fetchIndexHistory()" [disabled]="indexHistoryLoading">
            {{ indexHistoryLoading ? 'Fetching...' : 'Fetch Index History' }}
          </button>
        </div>
      </div>

      @if (indexHistoryCoverage?.rows) {
        <div style="font-size:11px; color:var(--text-muted); margin-top:8px;">
          Stored: <strong style="color:var(--tx-60a5fa, #60a5fa);">{{ indexHistoryCoverage.rows }}</strong> rows &middot;
          <strong style="color:var(--text);">{{ indexHistoryCoverage.indices }}</strong> indices &middot;
          <strong style="color:var(--text);">{{ indexHistoryCoverage.trading_days }}</strong> trading days
          ({{ indexHistoryCoverage.first_date }} to {{ indexHistoryCoverage.last_date }})
        </div>
      } @else if (!indexHistoryLoading) {
        <div class="subtle" style="font-size:11px; margin-top:8px;">No index history stored yet.</div>
      }
      @if (indexHistoryMessage && isRecent(indexHistoryFinishedAtMs)) {
        <div style="margin-top:8px; font-size:11px;"
             [style.color]="indexHistoryFailed ? 'var(--tx-f87171, #f87171)' : 'var(--tx-34d399, #34d399)'">{{ indexHistoryMessage }}</div>
      }
    </div>

    <!-- Ask about one stock without leaving the screen. -->
    <div style="display:flex; gap:8px; align-items:center; margin-top:12px; flex-wrap:wrap;">
      <input class="input" style="max-width:200px;" placeholder="Symbol, e.g. RELIANCE"
             [(ngModel)]="indexLookupSymbol" (keyup.enter)="lookupIndexesForSymbol()">
      <button class="btn btn-secondary" (click)="lookupIndexesForSymbol()"
              [disabled]="!indexLookupSymbol">Which indices?</button>
      @if (indexLookupDone) {
        @if (indexLookupResult.length > 0) {
          <span style="font-size:11px; color:var(--text-muted);">
            {{ indexLookupSymbol.toUpperCase() }} is in:
            <strong style="color:var(--text);">{{ indexLookupNames }}</strong>
          </span>
        } @else {
          <span style="font-size:11px; color:var(--tx-fbbf24, #fbbf24);">
            {{ indexLookupSymbol.toUpperCase() }} is not in any loaded index.
          </span>
        }
      }
    </div>
  </div>
  }

  @if (dwSection === 'monitor') {
    <!-- Operation Monitor.
         Reads dw_operation, which survives a restart - so an operation killed by a crash
         or a redeploy appears here as INTERRUPTED with its completed work intact, instead
         of vanishing. The Dhan backfill panel below is unchanged and still shows its own
         live detail; this is the cross-cutting history over every data type. -->
    <div class="panel" style="margin-top:14px;">
      <div style="padding:14px; border-bottom:1px solid var(--border); display:flex;
                  justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:center;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Operation Monitor</div>
          <div class="subtle" style="font-size:11px;">
            Every fetch, import and recovery attempt, with what is still outstanding on each.
          </div>
        </div>
        <button class="btn btn-secondary" style="font-size:11px;"
                (click)="loadOperations()" [disabled]="opsLoading">
          {{ opsLoading ? 'Loading...' : 'Refresh' }}
        </button>
      </div>

      <div style="padding:12px 14px; display:flex; gap:4px; flex-wrap:wrap;">
        @for (t of opsTabs; track t.key) {
          <button class="tab-btn" [class.active]="opsTab === t.key"
                  (click)="selectOpsTab(t.key)">
            {{ t.label }}
            @if (opsCountFor(t.key) !== null) {
              <span class="dw-nav-num" style="margin-left:6px;">{{ opsCountFor(t.key) }}</span>
            }
          </button>
        }
      </div>

      @if (opsError) {
        <div class="note note-warn" style="margin:0 14px 14px; font-size:11px;">{{ opsError }}</div>
      } @else if (!opsLoading && !opsRows.length) {
        <!-- An explicit empty state. Nothing is recorded here until the fetchers report
             through the durable model, and saying so beats a blank table, which reads as
             a screen that failed to load. -->
        <div class="note" style="margin:0 14px 14px; font-size:11px; color:var(--text-muted);">
          No operations recorded in this group yet. Operations appear here once a fetch
          reports through the durable operation record; runs started before that is wired
          remain visible in the backfill panel below.
        </div>
      } @else {
        <div class="table-wrap">
          <table style="width:100%; border-collapse:collapse; min-width:1180px;">
            <thead><tr>
              <th>Operation</th><th>Type</th><th>Exchange</th><th>Data Type</th>
              <th>Started</th><th>Ended</th><th>Duration</th>
              <th style="text-align:right;">Saved</th>
              <th style="text-align:right;">Remaining</th>
              <th style="text-align:right;">Failed</th>
              <th>Status</th><th>Action</th>
            </tr></thead>
            <tbody>
              @for (r of opsRows; track r.id) {
                <tr>
                  <td style="font-family:monospace; font-size:10px;">{{ r.operation_code }}</td>
                  <td>
                    {{ r.operation_type }}
                    @if (r.recovery_attempt > 0) {
                      <span class="dw-nav-num" style="margin-left:4px;"
                            title="Recovery attempt {{ r.recovery_attempt }} of an earlier operation">
                        R{{ r.recovery_attempt }}
                      </span>
                    }
                  </td>
                  <td>{{ r.exchange }}</td>
                  <td style="font-size:10px;">{{ r.data_category }} / {{ r.data_type }}</td>
                  <td style="font-size:10px;">{{ r.started_at || '-' }}</td>
                  <td style="font-size:10px;">{{ r.completed_at || r.interrupted_at || '-' }}</td>
                  <td style="font-size:10px;">{{ opDuration(r) }}</td>
                  <td style="text-align:right;">{{ (r.records_saved || 0) | number }}</td>
                  <td style="text-align:right;"
                      [style.color]="opRemaining(r) > 0 ? 'var(--tx-fbbf24, #fbbf24)' : 'var(--text-muted)'">
                    {{ opRemaining(r) | number }}
                  </td>
                  <td style="text-align:right;"
                      [style.color]="(r.records_failed || 0) > 0 ? 'var(--tx-fca5a5, #fca5a5)' : 'var(--text-muted)'">
                    {{ (r.records_failed || 0) | number }}
                  </td>
                  <td><span [class]="opStatusClass(r.status)">{{ r.status }}</span></td>
                  <td style="white-space:nowrap;">
                    <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                            (click)="openOperation(r.id)">Details</button>
                    <!-- Offered only where something is genuinely outstanding, so the button
                         never implies there is work left when there is none. -->
                    @if (opCanRecover(r)) {
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;"
                              (click)="recoverOperation(r, 'REMAINING')" [disabled]="opsBusy"
                              title="Resume from the last checkpoint. Completed records are excluded, so nothing is fetched twice.">
                        Fetch Remaining
                      </button>
                    }
                    @if (opCanRetry(r)) {
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;"
                              (click)="recoverOperation(r, 'RETRY')" [disabled]="opsBusy"
                              title="Retry only the units that failed. Successful records are untouched.">
                        Retry Failed
                      </button>
                    }
                    @if (r.status === 'RUNNING' || r.status === 'QUEUED') {
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;"
                              (click)="stopOperationById(r.id)" [disabled]="opsBusy"
                              title="Stops at the next safe point so no unit is left half-recorded.">
                        Stop
                      </button>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>

        <div class="pager" style="padding:10px 14px;">
          <button class="btn-outline" style="font-size:10px;"
                  [disabled]="opsPage <= 1 || opsLoading"
                  (click)="opsPrevPage()">Previous</button>
          <span style="font-size:11px; color:var(--text-muted); margin:0 10px;">
            Page {{ opsPage }} of {{ opsPageCount() }} &middot; {{ opsTotal | number }} operation(s)
          </span>
          <button class="btn-outline" style="font-size:10px;"
                  [disabled]="opsPage >= opsPageCount() || opsLoading"
                  (click)="opsNextPage()">Next</button>
        </div>
      }
    </div>

    @if (opDetail) {
      <div class="panel" style="margin-top:14px;">
        <div style="padding:14px; border-bottom:1px solid var(--border); display:flex;
                    justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:center;">
          <div style="font-weight:800; color:var(--tx-ffffff, #fff);">
            {{ opDetail.operation_code }}
            <span class="subtle" style="font-weight:400; font-size:11px; margin-left:8px;">
              {{ opDetail.data_category }} / {{ opDetail.data_type }} &middot; {{ opDetail.exchange }}
            </span>
          </div>
          <button class="btn btn-secondary" style="font-size:11px;" (click)="opDetail = null">Close</button>
        </div>

        <div style="padding:14px; display:grid; grid-template-columns:repeat(auto-fit,minmax(150px,1fr)); gap:10px;">
          <div class="dash-card"><div class="dash-val text-blue">{{ opDetail.checkpoints?.total_units | number }}</div><div class="dash-label">Units In Scope</div></div>
          <div class="dash-card"><div class="dash-val text-green">{{ opDetail.checkpoints?.completed_units | number }}</div><div class="dash-label">Completed</div></div>
          <div class="dash-card"><div class="dash-val text-amber">{{ opDetail.checkpoints?.remaining_units | number }}</div><div class="dash-label">Remaining</div></div>
          <div class="dash-card"><div class="dash-val text-red">{{ opDetail.checkpoints?.failed_units | number }}</div><div class="dash-label">Failed Units</div></div>
          <div class="dash-card"><div class="dash-val text-cyan">{{ opDetail.records_saved | number }}</div><div class="dash-label">Records Saved</div></div>
          <div class="dash-card">
            <!-- Stated, not computed. The brief forbids inventing an estimate, so where the
                 backend supplied no workload this says so rather than showing a figure. -->
            <div class="dash-val text-slate" style="font-size:12px;">
              {{ opDetail.progress_determinate ? (opDetail.total_expected | number) : 'Not measured' }}
            </div>
            <div class="dash-label">Expected Records</div>
          </div>
        </div>

        @if (opDetail.status === 'INTERRUPTED' || opDetail.interruption_reason) {
          <div class="note note-warn" style="margin:0 14px 14px; font-size:11px;">
            <strong>Interrupted:</strong> {{ opDetail.interruption_reason }}
            @if (opDetail.interrupted_at) { &middot; {{ opDetail.interrupted_at }} }
            @if (opDetail.interruption_detail) {
              <div style="margin-top:4px;">{{ opDetail.interruption_detail }}</div>
            }
          </div>
        }

        @if (opLineage.length > 1) {
          <div style="padding:0 14px 14px;">
            <div style="font-weight:700; color:var(--text-2); font-size:11px; margin-bottom:6px;">
              Recovery history &mdash; each attempt keeps its own outcome
            </div>
            <div class="table-wrap">
              <table style="width:100%; border-collapse:collapse; font-size:10px;">
                <thead><tr><th>Operation</th><th>Type</th><th>Attempt</th><th>Status</th><th style="text-align:right;">Saved</th></tr></thead>
                <tbody>
                  @for (l of opLineage; track l.id) {
                    <tr>
                      <td style="font-family:monospace;">{{ l.operation_code }}</td>
                      <td>{{ l.operation_type }}</td>
                      <td>{{ l.recovery_attempt }}</td>
                      <td><span [class]="opStatusClass(l.status)">{{ l.status }}</span></td>
                      <td style="text-align:right;">{{ (l.records_saved || 0) | number }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          </div>
        }

        @if (opUnits.length) {
          <div style="padding:0 14px 14px;">
            <div style="font-weight:700; color:var(--text-2); font-size:11px; margin-bottom:6px;">
              Outstanding units ({{ opUnits.length | number }} shown) &mdash; anything not DONE,
              including units left RUNNING by a process that stopped
            </div>
            <div class="table-wrap" style="max-height:320px; overflow:auto;">
              <table style="width:100%; border-collapse:collapse; font-size:10px;">
                <thead><tr>
                  <th>Symbol</th><th>Data Type</th><th>Timeframe</th><th>Window</th>
                  <th>Status</th><th style="text-align:right;">Attempts</th><th>Last Error</th>
                </tr></thead>
                <tbody>
                  @for (u of opUnits; track u.checkpoint_id) {
                    <tr>
                      <td>{{ u.symbol }}</td>
                      <td>{{ u.data_type }}</td>
                      <td>{{ u.timeframe || '-' }}</td>
                      <td>{{ u.chunk_label || (u.from_date ? u.from_date + ' to ' + u.to_date : '-') }}</td>
                      <td><span [class]="opStatusClass(u.status)">{{ u.status }}</span></td>
                      <td style="text-align:right;">{{ u.attempt_count }}</td>
                      <td style="color:var(--tx-fca5a5, #fca5a5);">{{ u.last_error_code || '' }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          </div>
        }
      </div>
    }
  }

  @if (dwSection === 'backfill') {
  @if (centreOverview?.backfill; as bf) {
    <div class="panel" style="margin-top:6px; padding:12px 14px;">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap;">
        <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Current backfill · {{ backfillWord(bf.status) }}</div>
        <button class="btn btn-secondary" (click)="loadCentreOverview(true)">Refresh</button>
      </div>
      @if (bf.pct != null) {
        <div class="progress-bar" style="height:8px; margin-top:8px;"><div class="progress-fill" [style.width.%]="bf.pct"></div></div>
      }
      <div class="dc-grid" style="margin-top:10px;">
        <div class="dash-card"><div class="dash-val text-blue" style="font-size:14px;">{{ activeBrokerName() }}</div><div class="dash-label">Source broker</div></div>
        <div class="dash-card"><div class="dash-val text-cyan">{{ bf.pct != null ? bf.pct + '%' : 'Not measured' }}</div><div class="dash-label">Progress</div></div>
        <div class="dash-card"><div class="dash-val text-green">{{ fmtCount(bf.completed) }}</div><div class="dash-label">Updated stocks</div></div>
        <div class="dash-card" title="Stocks that already held the whole range, so nothing was downloaded for them."><div class="dash-val text-blue">{{ fmtCount(bf.already_complete) }}</div><div class="dash-label">Already complete</div></div>
        <div class="dash-card"><div class="dash-val text-slate">{{ fmtCount(bf.pending) }}</div><div class="dash-label">Pending stocks</div></div>
        <div class="dash-card"><div class="dash-val" [class.text-red]="bf.failed > 0">{{ bf.failed > 0 ? '✕ ' : '' }}{{ fmtCount(bf.failed) }}</div><div class="dash-label">Failed stocks</div></div>
        <div class="dash-card"><div class="dash-val text-amber">{{ fmtCount(bf.skipped) }}</div><div class="dash-label">No data (skipped)</div></div>
        <div class="dash-card"><div class="dash-val text-amber">{{ fmtCount(bf.chunks_failed) }}</div><div class="dash-label">Missing candle chunks</div></div>
        <div class="dash-card"><div class="dash-val text-cyan">{{ fmtCount(bf.candles) }}</div><div class="dash-label">Candles imported</div></div>
        <div class="dash-card" title="From the rate so far: stocks done per minute since the job started."><div class="dash-val text-slate" style="font-size:13px;">{{ backfillEta(bf) }}</div><div class="dash-label">Estimated completion</div></div>
      </div>
      <div class="subtle" style="font-size:11px; margin-top:8px;">Range {{ bf.from || '-' }} to {{ bf.to || '-' }} · started {{ bf.started_at || '-' }}{{ bf.current ? ' · now on ' + bf.current : '' }}</div>
      <div class="subtle" style="font-size:11px; margin-top:4px;">Pause stops after the current stock and keeps everything fetched; Resume continues from there; Start / Restart begins the chosen range again.</div>
    </div>
  }

  <div class="panel" style="margin-top:14px; padding:14px;">
    <div style="display:flex; justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:flex-start;">
      <div>
        <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Historical candle backfill</div>
        <p class="subtle" style="line-height:1.6; max-width:940px;">
          This backfill uses the saved public Dhan Stock List to look up Dhan security IDs before fetching candles.
          Select Dhan exchange, segment, and instrument category, then fetch historical candles for all matching symbols.
        </p>
      </div>
      <button class="btn btn-secondary" (click)="refreshDhanInstruments()" [disabled]="isActivityRunning()">Fetch Public Stock List</button>
    </div>
    <div style="display:grid; grid-template-columns:repeat(auto-fit,minmax(160px,1fr)); gap:10px; margin-top:12px;">
      <div>
        <div style="font-size:11px; color:var(--text-muted); margin-bottom:3px;">Type of Data</div>
        <select class="select" [(ngModel)]="dhanBackfillDataType" (ngModelChange)="onDhanDataTypeChange()">
          @for (dt of enabledDhanDataTypes(); track dt.value) {
            <option [value]="dt.value">{{ dt.value }}</option>
          }
        </select>
        @if (dhanDataTypeMessage) {
          <div style="margin-top:4px; color:var(--tx-fbbf24, #fbbf24); font-size:10px;">{{ dhanDataTypeMessage }}</div>
        }
      </div>
      <div>
        <label class="subtle">Mode</label>
        <select class="select" [(ngModel)]="dhanBackfill.mode" [disabled]="isActivityRunning() || isModePinned()">
          <option value="DAILY">Daily OHLCV</option>
          <option value="INTRADAY">Intraday Candles</option>
        </select>
        @if (isModePinned()) {
          <div style="margin-top:4px; color:var(--text-muted); font-size:10px;">Set by Type of Data.</div>
        }
      </div>
      <div>
        <label class="subtle">Broker Account</label>
        <select class="select" [(ngModel)]="dhanBackfill.brokerCredentialId" [disabled]="isActivityRunning() || activeDhanBrokers.length === 0">
          @if (activeDhanBrokers.length === 0) {
            <option [ngValue]="null">No verified Dhan broker connected</option>
          } @else {
            @for (broker of activeDhanBrokers; track broker.id) {
              <option [ngValue]="broker.id">{{ broker.broker_label }} - {{ broker.client_id }}</option>
            }
          }
        </select>
      </div>
      <div>
        <label class="subtle">Interval</label>
        <select class="select" [(ngModel)]="dhanBackfill.intervalMinutes" [disabled]="isActivityRunning() || dhanBackfill.mode === 'DAILY'">
          <option [ngValue]="1">1 minute</option>
          <option [ngValue]="5">5 minute</option>
          <option [ngValue]="15">15 minute</option>
          <option [ngValue]="25">25 minute</option>
          <option [ngValue]="60">60 minute</option>
        </select>
      </div>
      <div>
        <label class="subtle">From Date</label>
        <input class="input" type="date" [(ngModel)]="dhanBackfill.fromDate" [disabled]="isActivityRunning()">
      </div>
      <div>
        <label class="subtle">To Date</label>
        <input class="input" type="date" [(ngModel)]="dhanBackfill.toDate" [disabled]="isActivityRunning()">
      </div>
      <div>
        <label class="subtle">Exchanges</label>
        <select class="select" [(ngModel)]="dhanBackfill.exchanges" [disabled]="isActivityRunning()">
          @for (option of dhanExchangeOptions; track option.value) {
            <option [ngValue]="option.value">{{ option.label }}</option>
          }
        </select>
      </div>
      <div>
        <label class="subtle">Segments</label>
        <select class="select" [(ngModel)]="dhanBackfill.segments" [disabled]="isActivityRunning()">
          @for (option of dhanSegmentOptions; track option.value) {
            <option [ngValue]="option.value">{{ option.label }}</option>
          }
        </select>
      </div>
      <div>
        <label class="subtle">Instrument Filter</label>
        <select class="select" [(ngModel)]="dhanBackfill.instrumentFilter" [disabled]="isActivityRunning()">
          @for (option of dhanInstrumentOptions; track option.value) {
            <option [ngValue]="option.value">{{ option.label }}</option>
          }
        </select>
      </div>
    </div>
    <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap; margin-top:12px;">
      <div class="subtle">
        Fetch Stock List first, then run backfill. Default selects Dhan instruments where exchange is NSE, segment is NSE_EQ, and instrument is ES.
        @if (dhanSelectionWarning()) {
          <div style="color:var(--tx-fbbf24, #fbbf24); margin-top:6px;">{{ dhanSelectionWarning() }}</div>
        }
      </div>
      <div style="display:flex; gap:8px; flex-wrap:wrap;">
        <button class="btn btn-primary" (click)="startDhanBackfill()" [disabled]="isActivityRunning()"
                title="Begin the chosen range from the start. Candles already stored are skipped, not fetched twice.">▶ Start / Restart</button>
        @if (canResumeBackfill()) {
          <button class="btn btn-primary" (click)="resumeDhanBackfill()" [disabled]="isActivityRunning()" style="background:var(--bg-d97706, #d97706);">⏵ Resume</button>
        }
        <button class="btn btn-secondary" (click)="stopDhanBackfill()" [disabled]="!isDhanBackfillRunning()"
                title="Stop after the current stock. Everything fetched so far is kept, and Resume continues from here.">⏸ Pause</button>
        <button class="btn btn-secondary" (click)="checkBackfillStatus()"
                title="Read the latest backfill job from the server and show its status and monthly batches.">Check Status</button>
        <button class="btn btn-secondary" (click)="loadSkippedStocks()" [disabled]="isDhanBackfillRunning()">View Skipped</button>
        <button class="btn btn-secondary" (click)="downloadDhanBackfillErrorLog()" [disabled]="isDhanBackfillRunning()">Download Error Log</button>
        <button class="btn btn-secondary" (click)="retryFailedDhanBackfill()" [disabled]="isActivityRunning()">Retry Failed & Skipped</button>
        <button class="btn btn-secondary" (click)="cleanDhanBackfill()"
                title="Use when Start Backfill is refused with 'Finish or stop the current activity'. Releases the stuck request. Deletes no history - job records, error logs and skipped symbols are all kept.">Remove Existing Request</button>
      </div>
    </div>
    @if (dhanBackfillJob?.status && dhanBackfillJob.status !== 'idle' && !backfillStatusVisible()) {
      <!-- Finished more than an hour ago: the status is not kept on screen. One line says what
           there is, and Check Status brings the full detail back. -->
      <div class="subtle" style="margin-top:12px; font-size:11px;">
        Last backfill {{ dhanBackfillJob.status }}{{ dhanBackfillJob.completedAt ? ' on ' + dhanBackfillJob.completedAt : '' }}.
        Press <strong style="color:var(--text-2);">Check Status</strong> to view its progress and monthly batches.
      </div>
    }
    @if (dhanBackfillJob?.status && dhanBackfillJob.status !== 'idle' && backfillStatusVisible()) {
      @if (backfillStatusRequested && !isDhanBackfillActive()) {
        <div style="margin-top:12px; text-align:right;">
          <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="backfillStatusRequested = false">Hide Status</button>
        </div>
      }
      <div style="margin-top:12px; display:grid; grid-template-columns:repeat(auto-fit,minmax(160px,1fr)); gap:8px;">
        <div class="status-line"><span>Status</span><strong>{{ dhanBackfillJob.status }}</strong></div>
        <div class="status-line"><span>Progress</span><strong>{{ dhanBackfillProgressPct() }}%</strong></div>
        <div class="status-line"><span>Total Stocks</span><strong>{{ dhanBackfillJob.totalInstruments || 0 }}</strong></div>
        <div class="status-line"><span>Processed Count</span><strong>{{ dhanBackfillJob.processedInstruments || 0 }}</strong></div>
        <div class="status-line"><span>Updated</span><strong>{{ dhanBackfillJob.successfulInstruments || 0 }}</strong></div>
        <div class="status-line"><span>Already Complete</span><strong>{{ dhanBackfillJob.alreadyCompleteInstruments || 0 }}</strong></div>
        <div class="status-line"><span>No Data</span><strong>{{ dhanBackfillJob.skippedInstruments || 0 }}</strong></div>
        <div class="status-line"><span>Failed</span><strong>{{ dhanBackfillJob.failedInstruments || dhanBackfillJob.failedChunks || 0 }}</strong></div>
        <div class="status-line"><span>Chunks</span><strong>{{ dhanBackfillJob.processedChunks || 0 }} / {{ dhanBackfillJob.totalChunks || 0 }}</strong></div>
        <div class="status-line"><span>Candles</span><strong>{{ dhanBackfillJob.importedCandles || 0 }}</strong></div>
        <div class="status-line"><span>Current Symbol</span><strong>{{ dhanBackfillJob.currentSymbol || '-' }}</strong></div>
      </div>
      <p class="subtle" style="margin-top:10px; line-height:1.5;">{{ dhanBackfillJob.message }}</p>
      @if (canResumeBackfill()) {
        <div style="margin-top:10px; padding:8px 12px; background:#3a260830; border:1px solid #78350f60; border-radius:6px; font-size:12px; color:var(--tx-fde68a, #fde68a);">
          This backfill was {{ dhanBackfillJob.status }}. Click <strong>Resume</strong> to continue from where it left off, or <strong>Retry Failed</strong> to re-process only the failed/skipped instruments.
        </div>
      }
    }
    @if (dhanBatches.length > 0 && backfillStatusVisible()) {
      <div style="margin-top:14px;">
        <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:8px;">
          <div style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:13px;">Monthly Batches
            <span class="subtle" style="margin-left:8px;">{{ dhanBatchCompletedCount() }} of {{ dhanBatches.length }} completed</span>
          </div>
          <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="loadDhanBatches()">Refresh</button>
        </div>
        <div style="display:grid; grid-template-columns:repeat(auto-fill,minmax(220px,1fr)); gap:10px;">
          @for (batch of dhanBatches; track batch.id) {
            <div style="background:var(--surface-sunken); border:1px solid var(--border); border-radius:8px; padding:12px; border-left:3px solid {{ batchBorderColor(batch.status) }};">
              <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:6px;">
                <strong style="color:var(--tx-ffffff, #fff); font-size:13px;">{{ batch.monthLabel }}</strong>
                <span [class]="'badge ' + batchBadgeClass(batch.status)">{{ batch.status }}</span>
              </div>
              <div style="font-size:11px; color:var(--text-muted); margin-bottom:4px;">{{ batch.fromDate }} to {{ batch.toDate }}</div>
              @if (batch.status === 'running') {
                <div class="progress-bar" style="height:6px; margin:6px 0;">
                  <div class="progress-fill" [style.width.%]="batchProgressPct(batch)"></div>
                </div>
              }
              <div style="display:grid; grid-template-columns:1fr 1fr; gap:4px; font-size:10px; color:var(--text-muted); margin-top:4px;">
                <div>Processed: <span style="color:var(--tx-ffffff, #fff);">{{ batch.processedInstruments || 0 }}/{{ batch.totalInstruments || 0 }}</span></div>
                <div>Candles: <span style="color:var(--tx-60a5fa, #60a5fa);">{{ batch.importedCandles || 0 }}</span></div>
                <div title="Stocks that returned candles and were saved.">Updated: <span style="color:var(--tx-34d399, #34d399);">{{ batch.successfulInstruments || 0 }}</span></div>
                <div title="Stocks that already held this month in full. Nothing was downloaded.">Already complete: <span style="color:var(--tx-60a5fa, #60a5fa);">{{ batch.alreadyCompleteInstruments || 0 }}</span></div>
                <div title="Stocks the source has no history for in this range. Not an error.">No data: <span style="color:var(--tx-fbbf24, #fbbf24);">{{ batch.skippedInstruments || 0 }}</span></div>
                <div title="Stocks that hit a real error. Use Retry This Batch.">Failed: <span style="color:var(--tx-f87171, #f87171);">{{ batch.failedInstruments || 0 }}</span></div>
              </div>
              @if (batch.status === 'failed' || batch.status === 'partially_completed' || batch.status === 'pending' || batch.status === 'stopped') {
                <button class="btn btn-primary" style="margin-top:8px; padding:4px 10px; font-size:10px; width:100%;" (click)="retryDhanBatch(batch.id)" [disabled]="isDhanBackfillActive()">{{ batch.status === 'pending' ? 'Run This Month' : 'Retry This Batch' }}</button>
              }
            </div>
          }
        </div>
      </div>
    }
    <!-- always rendered: the buttons that load this list live in its own header -->
    @if (true) {
      <div style="margin-top:12px; border:1px solid var(--border); border-radius:6px; overflow:hidden;">
        <div style="padding:10px 14px; background:var(--surface); border-bottom:1px solid var(--border); display:flex; justify-content:space-between; align-items:center;">
          <div style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:13px;">
            Skipped & Failed Stocks
            @if (skippedStocks.length || failedStocks.length) {
              <span class="subtle" style="margin-left:8px;">{{ skippedStocks.length }} skipped, {{ failedStocks.length }} failed</span>
            } @else {
              <span class="subtle" style="margin-left:8px;">nothing loaded yet</span>
            }
          </div>
          <div style="display:flex; gap:6px; align-items:center; flex-wrap:wrap;">
            <button class="btn btn-primary" style="font-size:10px; padding:3px 8px;"
                    (click)="loadSkippedStocks()" [disabled]="isDhanBackfillRunning()"
                    title="Load the stocks the last fetch skipped or failed on.">
              View Failed / Skipped
            </button>
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;"
                    (click)="loadDhanBackfillJob()"
                    title="Re-read the job state from the server. Never disabled - use this if controls look stuck.">
              Refresh Status
            </button>
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;"
                    (click)="downloadSkippedStocks()"
                    title="Download these stocks as a CSV with blank columns for the correct name, ISIN, or security ID.">
              Download List
            </button>
            <label class="btn btn-secondary" style="font-size:10px; padding:3px 8px; cursor:pointer; margin:0;"
                   title="Upload the same CSV once you have filled in the corrected details.">
              Upload Corrections
              <input type="file" accept=".csv,text/csv" hidden (change)="uploadCorrections($event)">
            </label>
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;"
                    (click)="downloadMissingData()"
                    title="Plain comma-separated list of every stock and date the fetch could not store.">
              Missing Data (CSV)
            </button>
            <label class="btn btn-primary" style="font-size:10px; padding:3px 8px; cursor:pointer; margin:0;"
                   title="Upload a symbol/date list and fetch exactly those rows into the database.">
              Upload &amp; Fetch
              <input type="file" accept=".csv,.txt,text/csv,text/plain" hidden (change)="uploadAndFetch($event)">
            </label>
            <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;" (click)="skippedStocks=[]; failedStocks=[]; overrideMessage='';">Close</button>
          </div>
        </div>

        <!-- How this works, plus the quick single-stock path. A stock is usually skipped because
             the broker lists it under a different name; supplying the right one is all it needs. -->
        <div style="padding:8px 14px; background:var(--surface-sunken); border-bottom:1px solid var(--border); font-size:11px; color:var(--text-muted); line-height:1.6;">
          These stocks returned no history from the broker — usually because the broker lists them
          under a different name. Type the correct name, ISIN, or Dhan security ID against a stock
          below and press <strong style="color:var(--text-2);">Save</strong>, or use
          <strong style="color:var(--text-2);">Download List</strong> to fix many at once in a spreadsheet
          and upload it back. Then press <strong style="color:var(--text-2);">Retry Failed &amp; Skipped</strong>
          to fetch them from the broker again.
        </div>
        @if (overrideMessage) {
          <div style="padding:8px 14px; font-size:11px; border-bottom:1px solid var(--border);"
               [style.background]="overrideOk ? 'var(--bg-06281a, #06281a)' : 'var(--bg-3a2608, #3a2608)'"
               [style.color]="overrideOk ? 'var(--tx-86efac, #86efac)' : 'var(--tx-fde68a, #fde68a)'">
            {{ overrideMessage }}
          </div>
        }
        <div style="max-height:280px; overflow-y:auto;">
          <table style="width:100%; min-width:500px;">
            <thead>
              <tr>
                <th style="padding:6px 10px; text-align:left; font-size:11px; color:var(--text-muted); border-bottom:1px solid var(--border);" title="Ticker the fetch asked the broker for.">Symbol</th>
                <th style="padding:6px 10px; text-align:left; font-size:11px; color:var(--text-muted); border-bottom:1px solid var(--border);" title="Company this ticker belongs to, as the broker lists it.">Stock Name</th>
                <th style="padding:6px 10px; text-align:left; font-size:11px; color:var(--text-muted); border-bottom:1px solid var(--border);">Exchange</th>
                <th style="padding:6px 10px; text-align:left; font-size:11px; color:var(--text-muted); border-bottom:1px solid var(--border);">Status</th>
                <th style="padding:6px 10px; text-align:left; font-size:11px; color:var(--text-muted); border-bottom:1px solid var(--border); min-width:280px;" title="What happened and what will fix it.">Reason &amp; Remarks</th>
                <th style="padding:6px 10px; text-align:left; font-size:11px; color:var(--text-muted); border-bottom:1px solid var(--border); min-width:210px;"
                    title="The name the broker knows this stock by. An ISIN or Dhan security ID works too.">Correct name / ISIN / ID</th>
              </tr>
            </thead>
            <tbody>
              @for (s of skippedStocks; track s.symbol) {
                <tr style="border-bottom:1px solid var(--surface-raised);">
                  <td style="padding:5px 10px; font-size:12px; font-weight:700; color:var(--tx-ffffff, #fff); white-space:nowrap;">
                    {{ s.symbol }}
                    @if (s.securityId) {
                      <div style="font-size:9px; color:var(--text-faint); font-weight:400;">ID {{ s.securityId }}</div>
                    }
                  </td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--text-2);">
                    {{ s.stockName }}
                    @if (s.isin) {
                      <div style="font-size:9px; color:var(--text-faint);">ISIN {{ s.isin }}</div>
                    }
                  </td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--text-muted); white-space:nowrap;">{{ s.exchange }}</td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--tx-f59e0b, #f59e0b); white-space:nowrap;">Skipped</td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--text-2); line-height:1.55;">
                    <div style="font-weight:600;">{{ s.reason }}</div>
                    @if (s.remark) {
                      <div style="color:var(--text-muted); margin-top:2px;">{{ s.remark }}</div>
                    }
                    <div style="font-size:9px; color:var(--text-faint); margin-top:2px;">
                      @if (s.dateRange) { <span>Period {{ s.dateRange }}</span> }
                      @if (s.errorCode) { <span> · Code {{ s.errorCode }}</span> }
                    </div>
                  </td>
                  <td style="padding:5px 10px;">{{ '' }}
                    <div style="display:flex; gap:4px; align-items:center;">
                      <input class="input" style="font-size:11px; padding:3px 6px; flex:1; min-width:110px;"
                             [(ngModel)]="correctionInput[s.symbol]"
                             [placeholder]="overrideFor(s.symbol)?.correctedSymbol || 'Correct name / ISIN / ID'">
                      <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;"
                              (click)="saveCorrection(s.symbol)"
                              [disabled]="overrideSaving || !(correctionInput[s.symbol] || '').trim()">Save</button>
                    </div>
                    @if (overrideFor(s.symbol); as ov) {
                      <div style="font-size:9.5px; margin-top:3px;" [style.color]="ov.resolved ? 'var(--tx-34d399, #34d399)' : 'var(--tx-f87171, #f87171)'">
                        {{ ov.resolved ? 'Matched: ' + (ov.matchedName || ov.correctedSymbol) : ov.note }}
                      </div>
                    }
                  </td>
                </tr>
              }
              @for (s of failedStocks; track s.symbol) {
                <tr style="border-bottom:1px solid var(--surface-raised);">
                  <td style="padding:5px 10px; font-size:12px; font-weight:700; color:var(--tx-ffffff, #fff); white-space:nowrap;">
                    {{ s.symbol }}
                    @if (s.securityId) {
                      <div style="font-size:9px; color:var(--text-faint); font-weight:400;">ID {{ s.securityId }}</div>
                    }
                  </td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--text-2);">
                    {{ s.stockName }}
                    @if (s.isin) {
                      <div style="font-size:9px; color:var(--text-faint);">ISIN {{ s.isin }}</div>
                    }
                  </td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--text-muted); white-space:nowrap;">{{ s.exchange }}</td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--tx-ef4444, #ef4444); white-space:nowrap;">Failed</td>
                  <td style="padding:5px 10px; font-size:11px; color:var(--text-2); line-height:1.55;">
                    <div style="font-weight:600;">{{ s.reason }}</div>
                    @if (s.remark) {
                      <div style="color:var(--text-muted); margin-top:2px;">{{ s.remark }}</div>
                    }
                    <div style="font-size:9px; color:var(--text-faint); margin-top:2px;">
                      @if (s.dateRange) { <span>Period {{ s.dateRange }}</span> }
                      @if (s.errorCode) { <span> · Code {{ s.errorCode }}</span> }
                    </div>
                  </td>
                  <td style="padding:5px 10px;">
                    <div style="display:flex; gap:4px; align-items:center;">
                      <input class="input" style="font-size:11px; padding:3px 6px; flex:1; min-width:110px;"
                             [(ngModel)]="correctionInput[s.symbol]"
                             [placeholder]="overrideFor(s.symbol)?.correctedSymbol || 'Correct name / ISIN / ID'">
                      <button class="btn btn-secondary" style="font-size:10px; padding:3px 8px;"
                              (click)="saveCorrection(s.symbol)"
                              [disabled]="overrideSaving || !(correctionInput[s.symbol] || '').trim()">Save</button>
                    </div>
                    @if (overrideFor(s.symbol); as ov) {
                      <div style="font-size:9.5px; margin-top:3px;" [style.color]="ov.resolved ? 'var(--tx-34d399, #34d399)' : 'var(--tx-f87171, #f87171)'">
                        {{ ov.resolved ? 'Matched: ' + (ov.matchedName || ov.correctedSymbol) : ov.note }}
                      </div>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      </div>
    }
  </div>
  }

  @if (dwSection === 'technical') {
  @if (warehouseTab === 'technical') {
  <div class="panel" style="margin-top:14px;">
    <div style="padding:14px; border-bottom:1px solid var(--border); display:flex; justify-content:space-between; gap:12px; flex-wrap:wrap;">
      <div>
        <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Data sets: download, upload and clean</div>
        <p class="subtle">Download any data set as a file, upload a corrected file back, or clean a data set. No size limit.</p>
      </div>
      <div class="subtle">One action per data set</div>
    </div>
    <div class="table-wrap">
      <table style="min-width:1080px;">
        <thead>
          <tr>
            <th style="width:240px;">Data set</th>
            <th>Description</th>
            <th style="width:150px;">Download</th>
            <th style="width:260px;">Upload</th>
            <th style="width:140px;">Clean / Delete</th>
          </tr>
        </thead>
        <tbody>
          @for (table of pagedBackendTables(); track table.key) {
            <tr>
              <td>
                <div style="font-weight:800; color:var(--tx-ffffff, #fff);">{{ dataSetName(table.label) }}</div>
              </td>
              <td><div class="note" style="max-width:none;">{{ table.description }}</div></td>
              <td>
                <button class="btn btn-primary" (click)="downloadBackendTable(table)">Download</button>
              </td>
              <td>
                <input class="file" type="file" multiple
                  accept=".csv,.txt,.zip,.xlsx,.xls,.json,.dat,.sql"
                  [disabled]="isActivityRunning()"
                  (change)="uploadBackendTable(table, $event)">
              </td>
              <td>
                <button class="btn btn-danger" (click)="cleanBackendTable(table)" [disabled]="isActivityRunning()">Clean</button>
              </td>
            </tr>
          }
        </tbody>
      </table>
    </div>
    <div class="pager">
      <div class="subtle">
        Showing {{ backendTablePageStart() }}-{{ backendTablePageEnd() }} of {{ backendTables.length }} tables
      </div>
      <div class="pager-controls">
        <button class="btn btn-secondary" (click)="setBackendTablePage(backendTablePage - 1)" [disabled]="backendTablePage <= 1">Previous</button>
        <span class="subtle">Page {{ backendTablePage }} of {{ backendTableTotalPages() }}</span>
        <button class="btn btn-secondary" (click)="setBackendTablePage(backendTablePage + 1)" [disabled]="backendTablePage >= backendTableTotalPages()">Next</button>
      </div>
    </div>
  </div>
  }
  }

  @if (dwSection === 'fundamental') {
    <div class="panel" style="margin-top:14px; padding:16px;">
      <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:6px;">Fundamental Data Management</div>
      <div class="subtle" style="font-size:12px; line-height:1.7;">Company profile, P&amp;L, balance sheet, cash flow, ratios, quarterly and annual results, shareholding, corporate actions and dividend history. The three existing fundamentals tables are empty and lack a publication date, a consolidated/standalone flag and restatement history, so point-in-time screening is not yet possible &mdash; see DATA-WAREHOUSE-AUDIT.md.</div>
      <div class="note note-warn" style="margin-top:12px; font-size:11px;">
        Not built yet &mdash; scheduled for Phase 6. This section is listed so the navigation is
        complete and honest about what it does not do yet. It deliberately shows no cards or
        tables, because an empty table implies a working screen with no data, and that is a
        different statement from "this is not implemented".
      </div>
    </div>
  }

  <!-- Stock Master Preview - Redesigned -->
  @if (dwSection === 'instruments') {
  <div class="panel" style="margin-top:14px;">
    <div style="padding:14px; border-bottom:1px solid var(--border);">
      <div style="display:flex; justify-content:space-between; align-items:flex-start; gap:12px; flex-wrap:wrap;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:16px; margin-bottom:4px;">Stock Master Preview</div>
          <p class="subtle">Latest uploaded and downloaded stock master records. Auto-refreshes after every fetch or upload.</p>
        </div>
        <div style="display:flex; gap:6px; flex-wrap:wrap; align-items:center;">
          <span class="badge badge-blue" style="font-size:9px;">{{ stockPreviewTotal | number }} total</span>
        </div>
      </div>
    </div>

    <!-- Summary Cards -->
    <div class="sm-stats">
      <div class="sm-stat">
        <div class="sm-stat-val text-blue">{{ smStats?.totalRecords || 0 | number }}</div>
        <div class="sm-stat-label">Total Records</div>
      </div>
      <div class="sm-stat">
        <div class="sm-stat-val text-green">{{ smStats?.importedToday || 0 | number }}</div>
        <div class="sm-stat-label">Imported Today</div>
      </div>
      <div class="sm-stat">
        <div class="sm-stat-val text-red">{{ smStats?.failedRecords || 0 | number }}</div>
        <div class="sm-stat-label">Failed Records</div>
      </div>
      <div class="sm-stat">
        <div class="sm-stat-val text-amber">{{ smStats?.duplicateRecords || 0 | number }}</div>
        <div class="sm-stat-label">Duplicate Records</div>
      </div>
      <div class="sm-stat">
        <div class="sm-stat-val text-slate" style="font-size:11px;">{{ smStats?.lastFetchTime || 'Never' }}</div>
        <div class="sm-stat-label">Last Fetch/Upload</div>
      </div>
      <div class="sm-stat">
        <div class="sm-stat-val text-cyan" style="font-size:13px;">{{ smStats?.lastSource || 'N/A' }}</div>
        <div class="sm-stat-label">Last Source</div>
      </div>
    </div>

    <!-- Quick Action Buttons -->
    <div class="sm-actions">
      <button class="btn btn-primary" (click)="loadStockPreview(); loadSmStats()">Refresh</button>
      <button class="btn btn-secondary" (click)="fetchStockMasterAction()" [disabled]="isActivityRunning()">Fetch Stock Master</button>
      <label class="btn btn-secondary" style="cursor:pointer; position:relative;">
        Upload Stock Master
        <input type="file" accept=".csv,.xlsx,.json" style="position:absolute; inset:0; opacity:0; cursor:pointer;" (change)="uploadStockMasterFile($event)" [disabled]="isActivityRunning()">
      </label>
      <button class="btn btn-secondary" (click)="downloadStockMasterSample()">Download Sample Format</button>
      <button class="btn btn-secondary" (click)="downloadStockMasterPreview()" [disabled]="!stockPreview.length">Download Preview</button>
      <button class="btn btn-secondary" (click)="showSmLogs = !showSmLogs; showSmLogs && loadSmLogs()">{{ showSmLogs ? 'Hide' : 'View' }} Logs</button>
    </div>

    <!-- Success/Error Messages -->
    @if (smSuccessMsg) {
      <div class="sm-success-msg">
        <div style="display:flex; justify-content:space-between; align-items:flex-start;">
          <div>
            <div style="color:var(--tx-34d399, #34d399); font-weight:700; font-size:13px; margin-bottom:4px;">Stock Master updated successfully.</div>
            <div style="color:var(--tx-bbf7d0, #bbf7d0); font-size:12px; line-height:1.6;">{{ smSuccessMsg }}</div>
          </div>
          <button class="btn btn-secondary" style="padding:3px 8px; font-size:10px;" (click)="smSuccessMsg=''">Close</button>
        </div>
      </div>
    }
    @if (smErrorMsg) {
      <div class="sm-error-msg">
        <div style="display:flex; justify-content:space-between; align-items:flex-start;">
          <div>
            <div style="color:var(--tx-f87171, #f87171); font-weight:700; font-size:13px; margin-bottom:4px;">Stock Master Fetch Failed</div>
            <div style="color:var(--tx-fecaca, #fecaca); font-size:12px; line-height:1.6; white-space:pre-line;">{{ smErrorMsg }}</div>
          </div>
          <div style="display:flex; gap:6px;">
            <button class="btn btn-primary" style="padding:4px 10px; font-size:11px;" (click)="fetchStockMasterAction()">Retry</button>
            <button class="btn btn-secondary" style="padding:3px 8px; font-size:10px;" (click)="smErrorMsg=''">Close</button>
          </div>
        </div>
      </div>
    }

    <!-- Fetch Progress -->
    @if (stockPreviewProgressVisible()) {
      <div style="margin:10px 14px; border:1px solid var(--border); border-radius:8px; background:var(--surface-sunken); padding:12px;">
        <div style="display:flex; justify-content:space-between; gap:12px; align-items:center; margin-bottom:8px;">
          <div>
            <div style="font-weight:800; color:var(--tx-ffffff, #fff);">Stock Master Fetch Progress</div>
            <div class="subtle">{{ activeActivity.source || 'Selected Source' }} · {{ currentProgressStep() }}</div>
          </div>
          <strong style="color:var(--tx-ffffff, #fff);">{{ progressLabel() }}</strong>
        </div>
        <div class="progress-bar">
          @if (progressDeterminate()) {
            <div class="progress-fill" [style.width.%]="progressBarWidth()"></div>
          } @else {
            <div class="progress-fill progress-indeterminate" style="width:100%; background:var(--surface-raised);"></div>
          }
        </div>
        <div class="progress-meta">
          <div class="progress-meta-item"><span>Processed</span><strong>{{ progressProcessed() | number }} / {{ progressTotal() | number }} {{ progressUnit() }}</strong></div>
          <div class="progress-meta-item"><span>Saved To</span><strong>{{ dataSetLabel(activeActivity.targetTable || activeActivity.tableName || 'stock_master') }}</strong></div>
          <div class="progress-meta-item"><span>Started</span><strong>{{ activeActivity.startedAt || '-' }}</strong></div>
          <div class="progress-meta-item"><span>Status</span><strong style="text-transform:capitalize;">{{ jobStatusText(activeActivity.status) }}</strong></div>
        </div>
      </div>
    }

    <!-- Logs Panel -->
    @if (showSmLogs) {
      <div style="margin:10px 14px; border:1px solid var(--border); border-radius:8px; overflow:hidden;">
        <div style="padding:10px 14px; background:var(--surface); border-bottom:1px solid var(--border); display:flex; justify-content:space-between; align-items:center;">
          <div style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:13px;">Stock Master Logs</div>
          <button class="btn btn-secondary" style="padding:3px 8px; font-size:10px;" (click)="loadSmLogs()">Refresh</button>
        </div>
        @if (smLogs.length === 0) {
          <div style="padding:20px; text-align:center; color:var(--text-faint); font-size:12px;">No stock master fetch or upload logs found.</div>
        } @else {
          <div style="max-height:300px; overflow-y:auto;">
            <table style="min-width:900px;">
              <thead>
                <tr>
                  <th style="font-size:10px;">Action</th>
                  <th style="font-size:10px;">Source</th>
                  <th style="font-size:10px;">Status</th>
                  <th style="font-size:10px;">Total</th>
                  <th style="font-size:10px;">Imported</th>
                  <th style="font-size:10px;">Failed</th>
                  <th style="font-size:10px;">Skipped</th>
                  <th style="font-size:10px;">Time</th>
                  <th style="font-size:10px;">Error</th>
                </tr>
              </thead>
              <tbody>
                @for (log of smLogs; track log.id) {
                  <tr>
                    <td><span class="badge" [ngClass]="log.actionType === 'Fetched' ? 'badge-blue' : 'badge-green'">{{ log.actionType }}</span></td>
                    <td>{{ log.source || '-' }}</td>
                    <td><span class="badge" [ngClass]="smLogStatusBadge(log.status)">{{ log.status || '-' }}</span></td>
                    <td style="text-align:right;">{{ log.totalRecords || 0 }}</td>
                    <td style="text-align:right;">{{ log.importedRecords || 0 }}</td>
                    <td style="text-align:right;">{{ log.failedRecords || 0 }}</td>
                    <td style="text-align:right;">{{ log.skippedRecords || 0 }}</td>
                    <td style="white-space:nowrap;">{{ log.createdAt || '-' }}</td>
                    <td style="max-width:200px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;">{{ log.errorMessage || '-' }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      </div>
    }

    <!-- Filters -->
    <div class="sm-filters">
      <input class="input" style="min-width:200px;" [(ngModel)]="stockPreviewSearch" (ngModelChange)="stockPreviewPage=0; loadStockPreview()" placeholder="Search symbol, company or ISIN...">
      <select class="select" [(ngModel)]="smFilterSource" (ngModelChange)="stockPreviewPage=0; loadStockPreview()">
        <option value="">All Sources</option>
        <option value="NSE">NSE</option>
        <option value="BSE">BSE</option>
        <option value="DHAN">Dhan</option>
        <option value="MANUAL">Manual</option>
        <option value="BROKER">Broker</option>
      </select>
      <select class="select" [(ngModel)]="smFilterStatus" (ngModelChange)="stockPreviewPage=0; loadStockPreview()">
        <option value="">All Status</option>
        <option value="ACTIVE">Active</option>
        <option value="INACTIVE">Inactive</option>
        <option value="FAILED">Failed</option>
        <option value="DUPLICATE">Duplicate</option>
      </select>
      <select class="select" [(ngModel)]="smFilterExchange" (ngModelChange)="stockPreviewPage=0; loadStockPreview()">
        <option value="">All Exchanges</option>
        <option value="NSE">NSE</option>
        <option value="BSE">BSE</option>
      </select>
      <select class="select" [(ngModel)]="smFilterActionType" (ngModelChange)="stockPreviewPage=0; loadStockPreview()">
        <option value="">All Actions</option>
        <option value="FETCHED">Fetched</option>
        <option value="UPLOADED">Uploaded</option>
      </select>
      <input class="input" type="date" style="min-width:130px;" [(ngModel)]="smFilterDateFrom" (ngModelChange)="stockPreviewPage=0; loadStockPreview()" title="From Date">
      <input class="input" type="date" style="min-width:130px;" [(ngModel)]="smFilterDateTo" (ngModelChange)="stockPreviewPage=0; loadStockPreview()" title="To Date">
      @if (hasSmFilters()) {
        <button class="btn btn-secondary" style="padding:4px 10px; font-size:10px;" (click)="clearSmFilters()">Clear Filters</button>
      }
    </div>

    <!-- Loading State -->
    @if (smLoading) {
      <div style="padding:20px 14px;">
        <div style="color:var(--text-muted); font-size:12px; margin-bottom:12px;">Loading latest stock master records...</div>
        @for (i of [1,2,3,4,5]; track i) {
          <div style="display:flex; gap:12px; padding:8px 0; border-bottom:1px solid var(--border);">
            <div class="sm-skeleton" style="width:60px; height:12px;"></div>
            <div class="sm-skeleton" style="width:90px; height:12px;"></div>
            <div class="sm-skeleton" style="width:180px; height:12px;"></div>
            <div class="sm-skeleton" style="width:50px; height:12px;"></div>
            <div class="sm-skeleton" style="width:120px; height:12px;"></div>
            <div class="sm-skeleton" style="width:100px; height:12px;"></div>
          </div>
        }
      </div>
    }

    <!-- Error State -->
    @if (stockPreviewError && !smLoading) {
      <div class="sm-empty">
        <div class="sm-empty-icon">&#9888;</div>
        <div class="sm-empty-title">Unable to load Stock Master Preview</div>
        <div class="sm-empty-text">{{ stockPreviewError }}</div>
        <button class="btn btn-primary" style="margin-top:14px;" (click)="loadStockPreview()">Retry</button>
      </div>
    }

    <!-- Empty State -->
    @if (!smLoading && !stockPreviewError && stockPreview.length === 0) {
      <div class="sm-empty">
        <div class="sm-empty-icon">&#128203;</div>
        <div class="sm-empty-title">No Stock Master records found</div>
        <div class="sm-empty-text">Fetch stock master data from exchange/API source or upload stock master file manually.</div>
        <div style="display:flex; gap:8px; justify-content:center; margin-top:14px;">
          <button class="btn btn-primary" (click)="fetchStockMasterAction()" [disabled]="isActivityRunning()">Fetch Stock Master</button>
          <label class="btn btn-secondary" style="cursor:pointer; position:relative;">
            Upload File
            <input type="file" accept=".csv,.xlsx,.json" style="position:absolute; inset:0; opacity:0; cursor:pointer;" (change)="uploadStockMasterFile($event)">
          </label>
        </div>
      </div>
    }

    <!-- Data Table -->
    @if (!smLoading && !stockPreviewError && stockPreview.length > 0) {
      <div class="table-wrap">
        <table style="min-width:1400px; white-space:nowrap;">
          <thead>
            <tr>
              <th style="width:140px;">Date & Time</th>
              <th style="width:100px;">Symbol</th>
              <th style="width:180px;">Company Name</th>
              <th style="width:60px;">Exchange</th>
              <th style="width:130px;">ISIN</th>
              <th style="width:110px;">Sector</th>
              <th style="width:110px;">Industry</th>
              <th style="width:60px;">Series</th>
              <th style="width:80px;">Source</th>
              <th style="width:80px;">Action Type</th>
              <th style="width:80px;">Status</th>
              <th>Remarks</th>
            </tr>
          </thead>
          <tbody>
            @for (row of stockPreview; track row.id) {
              <tr>
                <td style="white-space:nowrap; color:var(--text-muted);">{{ row.dateTime || '-' }}</td>
                <td style="font-weight:800; color:var(--tx-ffffff, #fff);">{{ row.symbol || '-' }}</td>
                <td>{{ row.companyName || '-' }}</td>
                <td><span class="badge badge-slate">{{ row.exchange || '-' }}</span></td>
                <td style="font-family:monospace; font-size:11px;">{{ row.isin || '-' }}</td>
                <td>{{ row.sector || '-' }}</td>
                <td>{{ row.industry || '-' }}</td>
                <td>{{ row.series || '-' }}</td>
                <td>{{ row.source || '-' }}</td>
                <td><span class="badge" [ngClass]="row.actionType === 'uploaded' ? 'badge-green' : 'badge-blue'">{{ row.actionType || 'fetched' }}</span></td>
                <td><span class="badge" [ngClass]="smStatusBadge(row.status)">{{ row.status || '-' }}</span></td>
                <td style="max-width:200px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap;">{{ row.remarks || '-' }}</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
      <div style="display:flex; align-items:center; justify-content:space-between; padding:10px 14px; border-top:1px solid var(--border); flex-wrap:wrap; gap:8px;">
        <span style="color:var(--text-muted); font-size:11px;">Showing {{ stockPreviewPage * stockPreviewLimit + 1 }} - {{ stockPreviewPageEnd() }} of {{ stockPreviewTotal | number }} records</span>
        <div style="display:flex; align-items:center; gap:8px;">
          <select class="select" style="width:auto; min-width:80px; padding:4px 6px; font-size:11px;" [(ngModel)]="stockPreviewLimit" (ngModelChange)="stockPreviewPage=0; loadStockPreview()">
            <option [ngValue]="10">10 / page</option>
            <option [ngValue]="25">25 / page</option>
            <option [ngValue]="50">50 / page</option>
            <option [ngValue]="100">100 / page</option>
          </select>
          <button class="btn btn-secondary" (click)="setStockPreviewPage(stockPreviewPage - 1)" [disabled]="stockPreviewPage <= 0" style="padding:5px 10px; font-size:11px;">Previous</button>
          <span style="color:var(--text-2); font-size:11px;">Page {{ stockPreviewPage + 1 }} of {{ stockPreviewTotalPages() }}</span>
          <button class="btn btn-secondary" (click)="setStockPreviewPage(stockPreviewPage + 1)" [disabled]="stockPreviewPage + 1 >= stockPreviewTotalPages()" style="padding:5px 10px; font-size:11px;">Next</button>
        </div>
      </div>
    }
  </div>
  }

  @if (dwSection === 'manual') {
    <!-- Manual Data Management.
         The write path of last resort: a provider gap, a figure that has to be read off a
         filing by eye, or a stored record that is simply wrong. Every change is a proposal
         first, carrying its evidence and its before-image, so that editing the database by
         hand stops being the only option. -->
    <div class="panel" style="margin-top:14px;">
      <div style="padding:14px; border-bottom:1px solid var(--border); display:flex;
                  justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:center;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Manual Data Management</div>
          <div class="subtle" style="font-size:11px;">
            Single entry and bulk upload, with validation, evidence and maker-checker approval.
            Nothing reaches the data until it is approved and applied.
          </div>
        </div>
        <div style="display:flex; gap:8px; flex-wrap:wrap;">
          <button class="btn btn-secondary" style="font-size:11px;"
                  (click)="manualShowForm = !manualShowForm">
            {{ manualShowForm ? 'Hide' : 'New' }} Entry
          </button>
          <button class="btn btn-secondary" style="font-size:11px;"
                  (click)="loadManual()" [disabled]="manualLoading">
            {{ manualLoading ? 'Loading...' : 'Refresh' }}
          </button>
        </div>
      </div>

      <div style="padding:14px; display:grid; grid-template-columns:repeat(auto-fit,minmax(140px,1fr)); gap:10px;">
        <div class="dash-card"><div class="dash-val text-cyan">{{ manualDash?.total_entries || 0 }}</div><div class="dash-label">Total Entries</div></div>
        <div class="dash-card"><div class="dash-val text-amber">{{ manualDash?.pending_approval || 0 }}</div><div class="dash-label">Pending Approval</div></div>
        <div class="dash-card"><div class="dash-val text-green">{{ manualStatusCount('APPROVED') }}</div><div class="dash-label">Approved</div></div>
        <div class="dash-card"><div class="dash-val text-red">{{ manualStatusCount('REJECTED') }}</div><div class="dash-label">Rejected</div></div>
        <div class="dash-card"><div class="dash-val text-blue">{{ manualStatusCount('IMPORTED') }}</div><div class="dash-label">Imported</div></div>
        <div class="dash-card">
          <div class="dash-val text-purple">{{ manualDash?.imported_but_unverified || 0 }}</div>
          <!-- Section 10F: saving manual data does not make it verified. This card exists so
               that distinction is visible rather than assumed. -->
          <div class="dash-label" title="Applied to the data but not independently checked against its source.">
            Awaiting Verification
          </div>
        </div>
      </div>

      @if (manualShowForm) {
        <div style="padding:0 14px 14px;">
          <div class="panel" style="padding:12px; background:var(--surface-sunken);">
            <div style="font-weight:700; color:var(--text-2); font-size:12px; margin-bottom:10px;">
              Manual technical entry &mdash; correct an existing session, or add one that is missing
            </div>
            <div style="display:grid; grid-template-columns:repeat(auto-fit,minmax(150px,1fr)); gap:10px;">
              <label class="mf"><span>Entry kind</span>
                <select [(ngModel)]="manualForm.entryKind">
                  <option value="CORRECTION">Correction (update what is there)</option>
                  <option value="NEW_RECORD">New record (session is missing)</option>
                </select>
              </label>
              <label class="mf"><span>Exchange</span><input [(ngModel)]="manualForm.exchange" placeholder="NSE"></label>
              <label class="mf"><span>Symbol *</span><input [(ngModel)]="manualForm.symbol" placeholder="RELIANCE"></label>
              <label class="mf"><span>Trading date *</span><input [(ngModel)]="manualForm.trade_date" placeholder="2026-11-23"></label>
              <label class="mf"><span>Timeframe *</span>
                <select [(ngModel)]="manualForm.timeframe">
                  <option value="1d">1d (daily)</option>
                  <option value="1w">1w (weekly)</option>
                  <option value="1mo">1mo (monthly)</option>
                </select>
              </label>
              <label class="mf"><span>Open *</span><input [(ngModel)]="manualForm.open"></label>
              <label class="mf"><span>High *</span><input [(ngModel)]="manualForm.high"></label>
              <label class="mf"><span>Low *</span><input [(ngModel)]="manualForm.low"></label>
              <label class="mf"><span>Close *</span><input [(ngModel)]="manualForm.close"></label>
              <label class="mf"><span>Previous close</span><input [(ngModel)]="manualForm.previous_close"></label>
              <label class="mf"><span>Volume</span><input [(ngModel)]="manualForm.volume"></label>
              <label class="mf"><span>VWAP</span><input [(ngModel)]="manualForm.vwap"></label>
              <label class="mf"><span>Source *</span><input [(ngModel)]="manualForm.source" placeholder="NSE bhavcopy"></label>
              <label class="mf"><span>Source type</span>
                <select [(ngModel)]="manualForm.source_type">
                  <option value="EXCHANGE_FILE">Exchange file</option>
                  <option value="BROKER">Broker</option>
                  <option value="ANNUAL_REPORT">Annual report</option>
                  <option value="SCREENSHOT">Screenshot</option>
                  <option value="OTHER">Other</option>
                </select>
              </label>
              <label class="mf" style="grid-column:1 / -1;"><span>Reason for change *</span>
                <input [(ngModel)]="manualForm.reason_for_change"
                       placeholder="Why this record is wrong and what the source says">
              </label>
            </div>
            <div style="display:flex; gap:8px; align-items:center; margin-top:12px; flex-wrap:wrap;">
              <label style="font-size:11px; color:var(--text-2); display:inline-flex; align-items:center; gap:6px;">
                <input type="checkbox" [(ngModel)]="manualForm.requiresMakerChecker">
                Require a second approver
              </label>
              <button class="btn btn-primary" style="font-size:11px;"
                      (click)="saveManualEntry()" [disabled]="manualBusy">
                Validate &amp; Save Draft
              </button>
              <span class="subtle" style="font-size:10px;">
                Saving validates the row and keeps it as a draft. It changes no data.
              </span>
            </div>
            @if (manualFormErrors.length) {
              <div class="note note-warn" style="margin-top:10px; font-size:11px;">
                <div style="font-weight:700; margin-bottom:4px;">This row fails validation:</div>
                <ul style="margin:0; padding-left:18px;">
                  @for (e of manualFormErrors; track e) { <li>{{ e }}</li> }
                </ul>
              </div>
            }
          </div>
        </div>
      }

      <!-- Bulk upload -->
      <div style="padding:0 14px 14px;">
        <div class="panel" style="padding:12px; background:var(--surface-sunken);">
          <div style="font-weight:700; color:var(--text-2); font-size:12px; margin-bottom:8px;">
            Bulk CSV upload
          </div>
          <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap;">
            <select [(ngModel)]="manualUploadCategory" style="font-size:11px;">
              <option value="TECHNICAL">Technical</option>
              <option value="FUNDAMENTAL">Fundamental</option>
            </select>
            <button class="btn btn-secondary" style="font-size:11px;"
                    (click)="downloadManualTemplate()">Download Template</button>
            <input type="file" accept=".csv,text/csv" (change)="onManualFile($event)"
                   style="font-size:11px; color:var(--text-2);">
            <span class="subtle" style="font-size:10px;">
              Every row is validated and kept as a draft with its line number. Nothing is imported.
            </span>
          </div>
          @if (manualUploadPreview) {
            <div style="margin-top:12px;">
              <div style="display:grid; grid-template-columns:repeat(auto-fit,minmax(120px,1fr)); gap:8px;">
                <div class="dash-card"><div class="dash-val text-cyan">{{ manualUploadPreview.total_rows }}</div><div class="dash-label">Rows</div></div>
                <div class="dash-card"><div class="dash-val text-green">{{ manualUploadPreview.valid_rows }}</div><div class="dash-label">Valid</div></div>
                <div class="dash-card"><div class="dash-val text-red">{{ manualUploadPreview.invalid_rows }}</div><div class="dash-label">Invalid</div></div>
                <div class="dash-card"><div class="dash-val text-amber">{{ manualUploadPreview.duplicate_rows }}</div><div class="dash-label">Duplicate In File</div></div>
                <div class="dash-card"><div class="dash-val text-blue">{{ manualUploadPreview.existing_rows }}</div><div class="dash-label">Already Stored</div></div>
                <div class="dash-card"><div class="dash-val text-purple">{{ manualUploadPreview.new_rows }}</div><div class="dash-label">New</div></div>
              </div>
              @if (manualUploadPreview.missing_columns?.length) {
                <div class="note note-warn" style="margin-top:10px; font-size:11px;">
                  Columns missing from the file: {{ manualUploadPreview.missing_columns.join(', ') }}
                </div>
              }
              <!-- Batch actions (Task 6): one step for every valid row of this upload. The server
                   refuses Approve for whoever uploaded or submitted the batch. -->
              <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap; margin-top:10px;">
                <span class="subtle" style="font-size:11px;">Batch {{ manualUploadPreview.batch_code }}{{ manualBatchStatus ? ' · ' + manualBatchStatus : '' }}:</span>
                <button class="btn btn-secondary" style="font-size:11px;" (click)="manualBatchAction('submit')"
                        [disabled]="manualBusy || !manualUploadPreview.valid_rows"
                        title="Submits every valid row; invalid rows stay as drafts.">Submit batch</button>
                <button class="btn btn-secondary" style="font-size:11px;" (click)="manualBatchAction('approve')" [disabled]="manualBusy"
                        title="A second user must approve: the uploader and the submitter are refused by the server.">Approve batch</button>
                <button class="btn btn-secondary" style="font-size:11px;" (click)="manualBatchAction('reject')" [disabled]="manualBusy">Reject batch</button>
                <button class="btn btn-primary" style="font-size:11px;" (click)="manualBatchAction('apply')" [disabled]="manualBusy"
                        title="Writes every approved row and stores the values it overwrote.">Apply batch</button>
              </div>
              @if (manualBatchRefused.length) {
                <div class="note note-warn" style="margin-top:8px; font-size:11px;">
                  @for (x of manualBatchRefused; track $index) { <div>Line {{ x.row_number }} {{ x.symbol }}: {{ x.reason }}</div> }
                </div>
              }
              @if (manualUploadPreview.unknown_columns?.length) {
                <div class="note" style="margin-top:8px; font-size:11px; color:var(--text-muted);">
                  Ignored columns that are not in the template:
                  {{ manualUploadPreview.unknown_columns.join(', ') }}
                </div>
              }
              <!-- Row-level errors naming the line in the user's own file, per section 10D. -->
              <div class="table-wrap" style="margin-top:10px; max-height:280px; overflow:auto;">
                <table style="width:100%; border-collapse:collapse; font-size:10px;">
                  <thead><tr><th>File row</th><th>Symbol</th><th>Entry</th><th>Kind</th><th>Status</th><th>Problems</th></tr></thead>
                  <tbody>
                    @for (r of manualUploadPreview.rows; track r.row_number) {
                      <tr>
                        <td>{{ r.row_number }}</td>
                        <td>{{ r.symbol }}</td>
                        <td style="font-family:monospace;">{{ r.entry_code }}</td>
                        <td>{{ r.entry_kind === 'NEW_RECORD' ? 'New session' : 'Correction' }}</td>
                        <td>
                          <span [class]="r.valid ? 'badge badge-green' : 'badge badge-red'">
                            {{ r.valid ? 'VALID' : 'INVALID' }}
                          </span>
                        </td>
                        <td style="color:var(--tx-fca5a5, #fca5a5);">{{ r.errors || '' }}</td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            </div>
          }
        </div>
      </div>

      <!-- Entry queue -->
      <div style="padding:0 14px 14px;">
        <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap; margin-bottom:8px;">
          <select [(ngModel)]="manualStatusFilter" (ngModelChange)="manualPage = 1; loadManual()" style="font-size:11px;">
            <option value="ALL">All statuses</option>
            <option value="DRAFT">Draft</option>
            <option value="SUBMITTED">Submitted</option>
            <option value="APPROVED">Approved</option>
            <option value="REJECTED">Rejected</option>
            <option value="IMPORTED">Imported</option>
            <option value="REVERSED">Reversed</option>
          </select>
          <input [(ngModel)]="manualSymbolFilter" (keyup.enter)="manualPage = 1; loadManual()"
                 placeholder="Symbol" style="font-size:11px; max-width:140px;">
        </div>

        @if (manualError) {
          <div class="note note-warn" style="font-size:11px;">{{ manualError }}</div>
        } @else if (!manualLoading && !manualRows.length) {
          <div class="note" style="font-size:11px; color:var(--text-muted);">
            No manual entries recorded. Entries appear here as soon as one is saved as a draft.
          </div>
        } @else {
          <div class="table-wrap">
            <table style="width:100%; border-collapse:collapse; min-width:1080px;">
              <thead><tr>
                <th>Entry</th><th>Kind</th><th>Target</th><th>Validation</th><th>Status</th>
                <th>Created By</th><th>Reviewed By</th><th>Action</th>
              </tr></thead>
              <tbody>
                @for (r of manualRows; track r.id) {
                  <tr>
                    <td style="font-family:monospace; font-size:10px;">{{ r.entry_code }}</td>
                    <td style="font-size:10px;">{{ r.entry_kind }}</td>
                    <td style="font-size:10px;">
                      {{ r.symbol }}
                      @if (r.trade_date) { &middot; {{ r.trade_date }} {{ r.timeframe }} }
                      @if (r.period_label) { &middot; {{ r.financial_year }} {{ r.period_label }} }
                    </td>
                    <td>
                      <span [class]="r.validation_status === 'VALID' ? 'badge badge-green' : (r.validation_status === 'INVALID' ? 'badge badge-red' : 'badge badge-slate')"
                            [title]="r.validation_errors || ''">
                        {{ r.validation_status }}
                      </span>
                    </td>
                    <td><span [class]="opStatusClass(r.status)">{{ r.status }}</span></td>
                    <td style="font-size:10px;">{{ r.created_by }}</td>
                    <td style="font-size:10px;">{{ r.reviewed_by || '-' }}</td>
                    <td style="white-space:nowrap;">
                      @if (r.status === 'DRAFT') {
                        <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                                (click)="manualAction(r, 'submit')"
                                [disabled]="manualBusy || r.validation_status === 'INVALID'"
                                [title]="r.validation_status === 'INVALID'
                                  ? 'This row fails validation and cannot be submitted until it is fixed.'
                                  : 'Send for review'">Submit</button>
                      }
                      @if (r.status === 'SUBMITTED' || r.status === 'PENDING_REVIEW') {
                        <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                                (click)="manualAction(r, 'approve')" [disabled]="manualBusy"
                                title="Maker-checker is enforced on the server: the proposer and the submitter cannot approve.">
                          Approve</button>
                        <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;"
                                (click)="manualAction(r, 'reject')" [disabled]="manualBusy">Reject</button>
                      }
                      @if (r.status === 'APPROVED') {
                        <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                                (click)="manualAction(r, 'apply')" [disabled]="manualBusy"
                                title="Writes the change and stores the values it overwrote, so it can be reversed.">
                          Apply</button>
                      }
                      @if (r.status === 'IMPORTED') {
                        <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                                (click)="manualAction(r, 'reverse')" [disabled]="manualBusy"
                                title="Restores exactly the values this entry overwrote.">
                          Reverse</button>
                      }
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <!-- Paging (Task 6, MU-8): the list loaded only the newest 50, so entry 51 could not be reached. -->
          <div class="pager" style="padding:10px 0;">
            <span style="font-size:11px; color:var(--text-muted);">
              {{ manualTotal | number }} entry(ies) · page {{ manualPage }} of {{ manualPages() }}
            </span>
            <div class="pager-controls">
              <button class="btn-outline" style="font-size:10px; padding:3px 8px;" (click)="manualGoTo(manualPage - 1)"
                      [disabled]="manualLoading || manualPage <= 1">Previous</button>
              <button class="btn-outline" style="font-size:10px; padding:3px 8px;" (click)="manualGoTo(manualPage + 1)"
                      [disabled]="manualLoading || manualPage >= manualPages()">Next</button>
            </div>
          </div>
        }
      </div>
    </div>
  }

  @if (dwSection === 'quality') {
    <!-- Data Quality.
         Detectors find and describe; they never repair. A 40% move looks like bad data and
         is sometimes real; a missing session looks like a gap and is sometimes a stock that
         had not listed. Both need a person, so fixing routes to Manual Data Management where
         it gets validation, approval and an audit trail. -->
    <div class="panel" style="margin-top:14px;">
      <div style="padding:14px; border-bottom:1px solid var(--border); display:flex;
                  justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:center;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Data Quality &amp; Validation</div>
          <div class="subtle" style="font-size:11px;">
            Detection only &mdash; a scan reads the data and files issues. It changes nothing.
          </div>
        </div>
        <div style="display:flex; gap:8px; flex-wrap:wrap; align-items:center;">
          <input [(ngModel)]="qualityFrom" placeholder="From date (yyyy-MM-dd)"
                 style="font-size:11px; max-width:150px;">
          <button class="btn btn-primary" style="font-size:11px;"
                  (click)="runQualityScan()" [disabled]="qualityBusy">
            {{ qualityBusy ? 'Scanning...' : 'Run Scan' }}
          </button>
          <button class="btn btn-secondary" style="font-size:11px;"
                  (click)="loadQuality()" [disabled]="qualityLoading">Refresh</button>
        </div>
      </div>

      <!-- "Nothing found" and "nothing has run" look identical on a dashboard and mean
           opposite things, so the screen states which it is. -->
      @if (qualitySummary?.never_scanned) {
        <div class="note note-warn" style="margin:14px; font-size:11px;">
          No scan has ever run, so this register is empty because nothing has looked &mdash;
          not because nothing is wrong. Run a scan to find out which.
        </div>
      } @else if (qualitySummary?.last_scan) {
        <div class="note" style="margin:14px; font-size:11px; color:var(--text-muted);">
          Last scan {{ qualitySummary.last_scan.scan_code }} &middot;
          {{ qualitySummary.last_scan.status }} &middot;
          {{ qualitySummary.last_scan.issues_found }} issue(s) &middot;
          {{ qualitySummary.last_scan.started_at }}
          @if (qualitySummary.last_scan.message) {
            <div style="margin-top:3px;">{{ qualitySummary.last_scan.message }}</div>
          }
        </div>
      }

      <div style="padding:0 14px 14px; display:grid; grid-template-columns:repeat(auto-fit,minmax(130px,1fr)); gap:10px;">
        <div class="dash-card"><div class="dash-val text-red">{{ qualitySev('CRITICAL') }}</div><div class="dash-label">Critical</div></div>
        <div class="dash-card"><div class="dash-val text-amber">{{ qualitySev('HIGH') }}</div><div class="dash-label">High</div></div>
        <div class="dash-card"><div class="dash-val text-cyan">{{ qualitySev('MEDIUM') }}</div><div class="dash-label">Medium</div></div>
        <div class="dash-card"><div class="dash-val text-slate">{{ qualitySev('LOW') }}</div><div class="dash-label">Low</div></div>
        <div class="dash-card"><div class="dash-val text-blue">{{ qualitySummary?.open_total || 0 }}</div><div class="dash-label">Open Total</div></div>
      </div>

      <div style="padding:0 14px 10px; display:flex; gap:8px; flex-wrap:wrap;">
        <select [(ngModel)]="qualityStatusFilter" (ngModelChange)="loadQuality()" style="font-size:11px;">
          <option value="OPEN">Open</option>
          <option value="ACKNOWLEDGED">Acknowledged</option>
          <option value="IN_PROGRESS">In progress</option>
          <option value="RESOLVED">Resolved</option>
          <option value="IGNORED">Ignored</option>
          <option value="ALL">All</option>
        </select>
        <select [(ngModel)]="qualitySeverityFilter" (ngModelChange)="loadQuality()" style="font-size:11px;">
          <option value="ALL">All severities</option>
          <option value="CRITICAL">Critical</option>
          <option value="HIGH">High</option>
          <option value="MEDIUM">Medium</option>
          <option value="LOW">Low</option>
        </select>
        <input [(ngModel)]="qualitySymbolFilter" (keyup.enter)="loadQuality()"
               placeholder="Symbol" style="font-size:11px; max-width:130px;">
      </div>

      @if (qualityError) {
        <div class="note note-warn" style="margin:0 14px 14px; font-size:11px;">{{ qualityError }}</div>
      } @else if (!qualityLoading && !qualityRows.length) {
        <div class="note" style="margin:0 14px 14px; font-size:11px; color:var(--text-muted);">
          No issues in this view.
        </div>
      } @else {
        <div class="table-wrap">
          <table style="width:100%; border-collapse:collapse; min-width:1120px;">
            <thead><tr>
              <th>Issue</th><th>Severity</th><th>Type</th><th>Symbol</th><th>Affected</th>
              <th>Description</th><th>Recommended</th><th>Status</th><th>Action</th>
            </tr></thead>
            <tbody>
              @for (r of qualityRows; track r.id) {
                <tr>
                  <td style="font-family:monospace; font-size:10px;">{{ r.issue_code }}</td>
                  <td><span [class]="qualitySevClass(r.severity)">{{ r.severity }}</span></td>
                  <td style="font-size:10px;">{{ r.issue_type }}</td>
                  <td style="font-size:10px;">{{ r.symbol }}</td>
                  <td style="font-size:10px;">{{ r.affected_date || r.affected_period || '-' }}</td>
                  <td style="font-size:10px; max-width:420px;" [title]="r.detail || ''">
                    {{ r.description }}
                  </td>
                  <td style="font-size:10px;">{{ r.recommended_action }}</td>
                  <td><span [class]="opStatusClass(r.status)">{{ r.status }}</span></td>
                  <td style="white-space:nowrap;">
                    @if (r.status === 'OPEN') {
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                              (click)="triageIssue(r, 'ACKNOWLEDGED')" [disabled]="qualityBusy">Ack</button>
                    }
                    @if (r.status !== 'RESOLVED') {
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;"
                              (click)="triageIssue(r, 'RESOLVED')" [disabled]="qualityBusy"
                              title="Mark fixed. A later scan that still finds it will reopen it automatically.">
                        Resolve</button>
                    }
                    @if (r.status !== 'IGNORED') {
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px; margin-left:4px;"
                              (click)="triageIssue(r, 'IGNORED')" [disabled]="qualityBusy"
                              title="Needs a reason - an issue dismissed without one cannot later be told apart from one nobody looked at.">
                        Ignore</button>
                    }
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        <div class="pager" style="padding:10px 14px;">
          <span style="font-size:11px; color:var(--text-muted);">{{ qualityTotal | number }} issue(s)</span>
        </div>
      }
    </div>
  }

  @if (dwSection === 'cleaning') {
  <div class="panel" style="margin-top:14px; padding:14px;">
    <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Data Cleanup</div>
    <p class="subtle" style="line-height:1.6;">Review data quality and clean duplicate Stock Master records. Cleanup activity is limited to this user screen and shows a clear result after completion.</p>
    <div style="display:grid; grid-template-columns:repeat(auto-fit,minmax(170px,1fr)); gap:10px; margin-top:12px;">
      <div class="status-line"><span>Stock Master</span><strong>{{ cleanupSummary.stockMasterRows || 0 }}</strong></div>
      <div class="status-line"><span>Market Data</span><strong>{{ cleanupSummary.marketDataRows || 0 }}</strong></div>
      <div class="status-line"><span>Blank Symbols</span><strong>{{ cleanupSummary.blankStockSymbols || 0 }}</strong></div>
      <div class="status-line"><span>Duplicate Rows</span><strong>{{ cleanupSummary.duplicateStockMasterRows || 0 }}</strong></div>
      <div class="status-line"><span>Uploads</span><strong>{{ cleanupSummary.uploadHistoryRows || 0 }}</strong></div>
      <div class="status-line"><span>Broker Candles</span><strong>{{ cleanupSummary.brokerCandleRows || 0 }}</strong></div>
      <div class="status-line"><span>Broker Portfolio</span><strong>{{ cleanupSummary.brokerPortfolioRows || 0 }}</strong></div>
      <div class="status-line"><span>Option Chain</span><strong>{{ cleanupSummary.optionChainRows || 0 }}</strong></div>
      <div class="status-line"><span>FII/DII</span><strong>{{ cleanupSummary.fiiDiiRows || 0 }}</strong></div>
      <div class="status-line"><span>Fundamentals</span><strong>{{ cleanupSummary.fundamentalRows || 0 }}</strong></div>
      <div class="status-line"><span>Last Backup</span><strong>{{ cleanupSummary.lastBackup || '-' }}</strong></div>
    </div>
    <div style="display:flex; gap:8px; flex-wrap:wrap; justify-content:flex-end; margin-top:12px;">
      <button class="btn btn-secondary" (click)="loadCleanupSummary()">Refresh Summary</button>
      <button class="btn btn-primary" (click)="cleanupDuplicates()" [disabled]="isActivityRunning()">Clean Stock Master Duplicates</button>
    </div>
  </div>
  }

  <!-- Backup position. Answers the question nobody could answer during either of this
       installation's two data-loss events: is there a recent backup, and has anyone
       proved it restores. -->
  @if (dwSection === 'backup') {
    <div class="panel" style="margin-top:14px; padding:12px 14px;">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Automatic backup schedule</div>
          <div class="subtle" style="font-size:11px;">Backs up stock, F&amp;O and index candles and FII / DII activity. Each backup is checksummed and read back, and appears in the market data backups list under Data Hub, where it can be downloaded or restored.</div>
        </div>
        <button class="btn btn-secondary" (click)="loadSchedule()">Refresh</button>
      </div>
      @if (scheduleMsg) { <div class="subtle" style="margin-top:6px;">{{ scheduleMsg }}</div> }
      <div class="table-wrap" style="margin-top:8px;">
        <table style="min-width:760px;">
          <thead><tr><th>Backup</th><th>On</th><th>When</th><th>Next covers</th><th>Last run</th><th>Result</th></tr></thead>
          <tbody>
            @for (s of schedule; track s.kind) {
              <tr>
                <td style="font-weight:700;">{{ s.kind === 'DAILY' ? 'Daily' : s.kind === 'WEEKLY' ? 'Weekly' : 'Monthly' }}</td>
                <td>
                  <label style="display:flex; align-items:center; gap:6px; cursor:pointer;">
                    <input type="checkbox" [checked]="s.enabled" (change)="toggleSchedule(s, $any($event.target).checked)" [disabled]="scheduleBusy">
                    <span>{{ s.enabled ? '✓ On' : 'Off' }}</span>
                  </label>
                </td>
                <td class="subtle">{{ s.rule }}</td>
                <td style="white-space:nowrap;">{{ s.covers }}</td>
                <td style="white-space:nowrap;">{{ s.last_run_at || 'Never' }}</td>
                <td class="subtle" style="max-width:360px;">{{ s.last_message || '-' }}</td>
              </tr>
            }
            @if (!schedule.length) { <tr><td colspan="6" class="subtle" style="text-align:center; padding:12px;">Schedule not loaded.</td></tr> }
          </tbody>
        </table>
      </div>
      <div class="subtle" style="font-size:11px; margin-top:6px;">Manual backup, download, upload of a backup, the restore point list, restore history and rollback are below and in Data Hub; restore always takes a backup first and needs a second person's approval.</div>
    </div>
  }

  @if (dwSection === 'backup' || dwSection === 'restore') {
    <div class="panel" style="margin-top:14px;">
      <div style="padding:14px; border-bottom:1px solid var(--border); display:flex;
                  justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:center;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Backup Position</div>
          <div class="subtle" style="font-size:11px;">
            Restorable <code>pg_dump</code> archives, held outside the application folder.
          </div>
        </div>
        <button class="btn btn-secondary" style="font-size:11px;"
                (click)="loadBackups()" [disabled]="backupLoading">
          {{ backupLoading ? 'Loading...' : 'Refresh' }}
        </button>
      </div>

      @if (backupError) {
        <div class="note note-warn" style="margin:14px; font-size:11px;">{{ backupError }}</div>
      } @else if (backupCat) {
        <div [class]="backupCat.health === 'HEALTHY' ? 'note' : 'note note-warn'"
             style="margin:14px; font-size:11px;">
          <span [class]="backupHealthClass(backupCat.health)">{{ backupCat.health }}</span>
          <span style="margin-left:8px;">{{ backupCat.health_message }}</span>
        </div>

        <div style="padding:0 14px 14px; display:grid; grid-template-columns:repeat(auto-fit,minmax(135px,1fr)); gap:10px;">
          <div class="dash-card"><div class="dash-val text-cyan">{{ backupCat.dump_count }}</div><div class="dash-label">Archives Held</div></div>
          <div class="dash-card">
            <div class="dash-val text-blue" style="font-size:13px;">
              {{ backupCat.newest_age_hours === null ? 'none' : backupCat.newest_age_hours + 'h' }}
            </div>
            <div class="dash-label">Newest Age</div>
          </div>
          <div class="dash-card"><div class="dash-val text-purple" style="font-size:13px;">{{ backupGb(backupCat.total_dump_bytes) }}</div><div class="dash-label">Total Size</div></div>
          <div class="dash-card"><div class="dash-val text-slate">{{ backupCat.retention_keep }}</div><div class="dash-label">Retention</div></div>
          <div class="dash-card"><div class="dash-val text-amber">{{ backupCat.export_count }}</div><div class="dash-label">CSV Exports</div></div>
        </div>

        <!-- The two kinds are listed apart on purpose: only the .dump archives are proven
             to restore this database, and reaching for a CSV export in a recovery is not
             what it is for. -->
        <div style="padding:0 14px 8px; font-size:10px; color:var(--text-faint);">
          Archives in <code>{{ backupCat.dump_dir }}</code>
          @if (!backupCat.dump_dir_exists) {
            <span style="color:var(--tx-fca5a5, #fca5a5);"> &mdash; this directory does not exist on this machine</span>
          }
        </div>

        @if (backupCat.dumps?.length) {
          <div class="table-wrap">
            <table style="width:100%; border-collapse:collapse; min-width:720px;">
              <thead><tr>
                <th>Archive</th><th>Taken Because</th><th>When</th><th>Age</th>
                <th style="text-align:right;">Size</th><th>Action</th>
              </tr></thead>
              <tbody>
                @for (d of backupCat.dumps; track d.name) {
                  <tr>
                    <td style="font-family:monospace; font-size:10px;">
                      {{ d.name }}
                      @if (d.suspect_small) {
                        <span class="badge badge-red" style="margin-left:6px;"
                              title="Too small to be a real database. Treat as unusable.">SUSPECT</span>
                      }
                    </td>
                    <td><span class="badge badge-slate">{{ d.label }}</span></td>
                    <td style="font-size:10px;">{{ d.modified }}</td>
                    <td style="font-size:10px;">{{ d.age_hours === null ? '-' : d.age_hours + 'h' }}</td>
                    <td style="text-align:right; font-size:10px;">{{ d.size_mb }} MB</td>
                    <td>
                      <button class="btn-outline" style="font-size:9px; padding:3px 8px;"
                              (click)="showRestorePlan(d.name)">Restore Steps</button>
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        } @else {
          <div class="note note-warn" style="margin:0 14px 14px; font-size:11px;">
            No restorable archives found. Run <code>{{ backupCat.backup_command }}</code> now.
          </div>
        }

        <div style="padding:12px 14px; border-top:1px solid var(--border); font-size:11px; color:var(--text-muted);">
          Take a backup: <code>{{ backupCat.backup_command }}</code> &middot;
          Prove one restores: <code>{{ backupCat.verify_command }}</code> &middot;
          Full procedure: <code>{{ backupCat.recovery_doc }}</code>
          <div style="margin-top:6px; font-size:10px;">
            Backups are taken by a scheduled task every six hours, not by this screen. It
            reports the position rather than adding a second way to create one.
          </div>
        </div>
      }
    </div>

    <!-- Restore: instructions, never a button. -->
    @if (dwSection === 'restore' && restorePlan) {
      <div class="panel" style="margin-top:14px; border-color:var(--bd-7f1d1d, #7f1d1d);">
        <div style="padding:14px; border-bottom:1px solid var(--border); display:flex;
                    justify-content:space-between; gap:12px; flex-wrap:wrap; align-items:center;">
          <div>
            <div style="font-weight:800; color:var(--tx-ffffff, #fff);">Restore Procedure</div>
            <div class="subtle" style="font-size:11px;">{{ restorePlan.archive }}</div>
          </div>
          <button class="btn btn-secondary" style="font-size:11px;" (click)="restorePlan = null">Close</button>
        </div>

        <div class="note note-warn" style="margin:14px; font-size:11px;">
          <strong>These commands are not run from here.</strong>
          {{ restorePlan.why_not_executed }}
        </div>
        <div class="note note-warn" style="margin:0 14px 14px; font-size:11px;">
          {{ restorePlan.do_not_hard_kill_postgres }}
        </div>

        @for (st of restorePlan.steps; track st.step) {
          <div style="padding:0 14px 14px;">
            <div style="font-weight:700; color:var(--text); font-size:12px; margin-bottom:4px;">
              {{ st.step }}. {{ st.title }}
            </div>
            <pre style="background:var(--surface-sunken); border:1px solid var(--border); border-radius:4px;
                        padding:8px 10px; font-size:10px; color:var(--tx-bfdbfe, #bfdbfe); overflow-x:auto;
                        white-space:pre-wrap; margin:0 0 4px;">{{ st.command }}</pre>
            <div style="font-size:10px; color:var(--text-muted);">{{ st.why }}</div>
          </div>
        }
      </div>
    } @else if (dwSection === 'restore') {
      <div class="panel" style="margin-top:14px; padding:14px;">
        <div class="subtle" style="font-size:11px;">
          Pick an archive above and choose <strong>Restore Steps</strong> to see the exact
          procedure for it. Restores are deliberately not performed from this screen.
        </div>
      </div>
    }
  }

  @if (dwSection === 'backup' || dwSection === 'restore') {
  <div class="panel" style="margin-top:14px; padding:14px; border-color:var(--bd-7f1d1d, #7f1d1d);">
    <div style="font-weight:800; color:var(--tx-ffffff, #fff); margin-bottom:4px;">Database Backup, Upload and Removal</div>
    <p class="subtle" style="line-height:1.6;">
      Use Backup before risky work. Remove Database Data creates a backup first, then clears application data while keeping login users and backup records so the app can still open.
    </p>
    <div style="display:grid; grid-template-columns:repeat(auto-fit,minmax(240px,1fr)); gap:12px; margin-top:12px;">
      <div>
        <button class="btn btn-primary" (click)="createDatabaseBackup()" [disabled]="isActivityRunning()">Take Backup</button>
        @if (backupResult?.filename) {
          <div class="note" style="margin-top:8px; max-width:none;">Latest backup: {{ backupResult.filename }} ({{ backupResult.fileSizeKb }} KB)</div>
        }
      </div>
      <div>
        <label class="subtle">Upload Backup File</label>
        <input class="file" type="file" accept=".zip,.csv,.sql,.txt" (change)="uploadDatabaseBackup($event)" [disabled]="isActivityRunning()">
        <div class="note" style="margin-top:6px; max-width:none;">Uploaded backup files are stored safely for later restore planning.</div>
      </div>
      <div>
        @if (removalStatus && removalStatus.status !== 'idle') {
          <div style="grid-column:1/-1; margin-bottom:12px; padding:12px 14px; border-radius:6px;
                      border:1px solid var(--border); background:var(--surface-sunken);">
            <div style="display:flex; align-items:center; justify-content:space-between; gap:10px; flex-wrap:wrap; margin-bottom:8px;">
              <span style="font-weight:700; color:var(--tx-ffffff, #fff); font-size:13px;">
                Removing database data — {{ removalStatus.phase }}
              </span>
              <span style="font-size:12px; color:var(--text-muted);">{{ removalStatus.percent || 0 }}%</span>
            </div>
            <div style="height:8px; border-radius:4px; background:var(--surface); overflow:hidden;">
              <div [style.width.%]="removalStatus.percent || 0"
                   [style.background]="removalStatus.status === 'failed' ? 'var(--bg-ef4444, #ef4444)' : (removalStatus.status === 'completed' ? 'var(--bg-22c55e, #22c55e)' : 'var(--bg-3b82f6, #3b82f6)')"
                   style="height:100%; transition:width .3s ease;"></div>
            </div>
            <div style="margin-top:8px; font-size:12px; color:var(--text-2);">{{ removalStatus.message }}</div>
            @if (removalStatus.tablesTotal) {
              <div style="margin-top:4px; font-size:11px; color:var(--text-faint);">
                {{ removalStatus.tablesDone || 0 }} of {{ removalStatus.tablesTotal }} tables cleared
                @if (removalStatus.currentTable) { · currently {{ removalStatus.currentTable }} }
              </div>
            }
          </div>
        }
        <label class="subtle">Type REMOVE DATABASE to enable removal</label>
        <input class="input" [(ngModel)]="databaseConfirmation" placeholder="REMOVE DATABASE">
        <button class="btn btn-danger" style="margin-top:8px;" (click)="removeDatabaseData()" [disabled]="isActivityRunning() || databaseConfirmation !== 'REMOVE DATABASE'">
          Remove Database Data
        </button>
      </div>
    </div>
  </div>
  }

  @if (dwSection === 'maintenance') {
    <div class="panel" style="margin-top:6px; padding:12px 14px;">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Database health</div>
          <div class="subtle" style="font-size:11px;">Super Admin only. Read from the database's own statistics when you open this page.</div>
        </div>
        <div style="display:flex; gap:6px; flex-wrap:wrap;">
          <button class="btn btn-secondary" (click)="loadMaintenance()" [disabled]="maintLoading">{{ maintLoading ? 'Reading…' : 'Refresh' }}</button>
          <button class="btn btn-primary" (click)="optimiseDatabase()" [disabled]="maint?.optimising || maintBusy"
                  title="Reclaims space from deleted rows and refreshes statistics (VACUUM ANALYZE). Readers and writers carry on while it runs.">
            {{ maint?.optimising ? '⟳ Optimising…' : '⚙ Optimise database' }}
          </button>
        </div>
      </div>
      @if (maintMsg) { <div class="subtle" style="margin-top:6px;">{{ maintMsg }}</div> }
      @if (maint) {
        <div class="dc-grid" style="margin-top:10px;">
          <div class="dash-card"><div class="dash-val" [class.text-green]="(maint.health?.score ?? -1) >= 80" [class.text-amber]="(maint.health?.score ?? 100) < 80">{{ maint.health?.score != null ? healthIcon(maint.health.score) + ' ' + maint.health.score + ' / 100' : 'Not measured' }}</div><div class="dash-label">Database health</div></div>
          <div class="dash-card"><div class="dash-val text-purple" style="font-size:14px;">{{ maint.database_size || '-' }}</div><div class="dash-label">Database size</div></div>
          <div class="dash-card"><div class="dash-val text-cyan" style="font-size:14px;">{{ maint.data_size || '-' }} / {{ maint.index_size || '-' }}</div><div class="dash-label">Data / indexes</div></div>
          <div class="dash-card"><div class="dash-val" [class.text-amber]="maint.unused_indexes > 0">{{ maint.unused_indexes }}</div><div class="dash-label">Unused indexes</div></div>
          <div class="dash-card"><div class="dash-val" [class.text-amber]="maint.bloat_areas > 0">{{ maint.bloat_areas }}</div><div class="dash-label">Areas with wasted space</div></div>
          <div class="dash-card"><div class="dash-val text-blue">{{ maint.connections }} / {{ maint.max_connections }}</div><div class="dash-label">Connections in use</div></div>
          <div class="dash-card"><div class="dash-val" [class.text-amber]="maint.longest_query_seconds > 60">{{ maint.longest_query_seconds }} s</div><div class="dash-label">Longest running query</div></div>
          <div class="dash-card"><div class="dash-val text-slate">{{ maint.partitioned_tables }}</div><div class="dash-label">Partitioned areas</div></div>
        </div>
        <div class="subtle" style="font-size:11px; margin-top:8px;">Partition management: {{ maint.partition_note }}</div>
        @if (maint.last_optimise) {
          <div class="subtle" style="font-size:11px; margin-top:4px;">Last optimisation: {{ maint.last_optimise.status === 'DONE' ? '✓ done' : '✕ failed' }} at {{ maint.last_optimise.finished_at }} in {{ maint.last_optimise.seconds }} s. {{ maint.last_optimise.message }}</div>
        }
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">VACUUM status (largest data areas)</div>
        <div class="table-wrap">
          <table style="min-width:760px;">
            <thead><tr><th>Data area</th><th style="text-align:right;">Rows</th><th style="text-align:right;">Deleted copies</th><th style="text-align:right;">Deleted %</th><th>Size</th><th>Last vacuum</th><th>Last statistics</th></tr></thead>
            <tbody>
              @for (a of maint.vacuum; track a.area) {
                <tr>
                  <td style="font-weight:700;">{{ a.area }}</td>
                  <td style="text-align:right;">{{ a.rows | number }}</td>
                  <td style="text-align:right;">{{ a.dead_rows | number }}</td>
                  <td style="text-align:right;" [class.text-amber]="(a.dead_pct || 0) >= 20">{{ a.dead_pct != null ? ((a.dead_pct >= 20 ? '⚠ ' : '') + a.dead_pct + '%') : '-' }}</td>
                  <td>{{ a.size }}</td>
                  <td style="white-space:nowrap;">{{ a.last_vacuum || 'Never' }}</td>
                  <td style="white-space:nowrap;">{{ a.last_analyse || 'Never' }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        <div class="subtle" style="font-size:11px; margin-top:8px;">Duplicate data cleanup and orphan records are under the Cleaning tab of this centre. Index rebuild is not a button: on this server it locks the candle store for minutes, so it is done in a maintenance window from the server console (DATABASE-RECOVERY.md).</div>
      }
    </div>
  }

  @if (dwSection === 'brokers') {
    <div class="panel" style="margin-top:6px; padding:12px 14px;">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Broker data management</div>
          <div class="subtle" style="font-size:11px;">Which broker does what, how healthy each connection is, and what each one has delivered. Choose brokers per role on the Broker screen.</div>
        </div>
        <button class="btn btn-secondary" (click)="loadBrokers()" [disabled]="brokersLoading">{{ brokersLoading ? 'Reading…' : 'Refresh' }}</button>
      </div>
      @if (brokersData) {
        <div class="dc-grid" style="margin-top:10px;">
          <div class="dash-card"><div class="dash-val text-blue" style="font-size:14px;">{{ brokersData.roles?.market_data || 'Not chosen' }}</div><div class="dash-label">Market data broker</div></div>
          <div class="dash-card"><div class="dash-val text-cyan" style="font-size:14px;">{{ brokersData.roles?.backfill || 'Not chosen' }}</div><div class="dash-label">Backfill broker</div></div>
          <div class="dash-card"><div class="dash-val text-purple" style="font-size:14px;">{{ brokersData.roles?.trading || 'Not chosen' }}</div><div class="dash-label">Trading broker</div></div>
          <div class="dash-card"><div class="dash-val text-green">{{ brokersData.connections?.length || 0 }}</div><div class="dash-label">Connected brokers</div></div>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Connected brokers and health</div>
        <div class="table-wrap">
          <table style="min-width:760px;">
            <thead><tr><th>Broker</th><th>Name</th><th>Status</th><th>Login token</th><th>Last checked</th><th>Last check result</th></tr></thead>
            <tbody>
              @for (c of brokersData.connections; track c.id) {
                <tr>
                  <td style="font-weight:700;">{{ c.broker }}</td>
                  <td>{{ c.label || '-' }}</td>
                  <td><span [class]="c.status === 'OK' ? 'text-green' : 'text-amber'">{{ c.status === 'OK' ? '✓ OK' : '⚠ ' + (c.status || 'Unknown') }}</span></td>
                  <td><span [class]="c.token_state === 'EXPIRED' ? 'text-red' : 'text-slate'">{{ c.token_state === 'EXPIRED' ? '✕ Expired ' + c.token_expires_at : c.token_state === 'VALID' ? '✓ Until ' + c.token_expires_at : 'Not recorded' }}</span></td>
                  <td style="white-space:nowrap;">{{ c.last_test_at || 'Never' }}</td>
                  <td class="subtle" style="max-width:320px;">{{ c.last_test_message || '-' }}</td>
                </tr>
              }
              @if (!brokersData.connections?.length) { <tr><td colspan="6" class="subtle" style="text-align:center; padding:12px;">No broker connected.</td></tr> }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Broker-wise records</div>
        <div class="table-wrap">
          <table style="min-width:600px;">
            <thead><tr><th>Broker</th><th style="text-align:right;">Candles</th><th style="text-align:right;">Symbols</th><th>First day</th><th>Last day</th></tr></thead>
            <tbody>
              @for (r of brokersData.records; track r.broker) {
                <tr><td style="font-weight:700;">{{ r.broker }}</td><td style="text-align:right;">{{ r.records | number }}</td><td style="text-align:right;">{{ r.symbols | number }}</td><td>{{ r.first_day }}</td><td>{{ r.last_day }}</td></tr>
              }
              @if (!brokersData.records?.length) { <tr><td colspan="5" class="subtle" style="text-align:center; padding:12px;">No broker data stored.</td></tr> }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">API limits</div>
        <div class="table-wrap">
          <table style="min-width:640px;">
            <thead><tr><th>Broker</th><th>Status</th><th>Login lasts</th><th>Static IP</th><th>History limit</th></tr></thead>
            <tbody>
              @for (l of brokersData.limits; track l.broker) {
                <tr><td style="font-weight:700;">{{ l.broker }}</td><td>{{ l.status }}</td><td>{{ l.token_lifetime || '-' }}</td><td>{{ l.static_ip_rule || '-' }}</td><td class="subtle">{{ l.history_limit || 'Not published' }}</td></tr>
              }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Broker failure log</div>
        <div class="table-wrap">
          <table style="min-width:700px;">
            <thead><tr><th>When</th><th>Broker</th><th>Operation</th><th>Result</th><th>Message</th></tr></thead>
            <tbody>
              @for (f of brokersData.failures; track $index) {
                <tr><td style="white-space:nowrap;">{{ f.at }}</td><td>{{ f.broker }}</td><td>{{ f.operation }}</td><td class="text-red">✕ {{ f.status }}{{ f.response_code ? ' (' + f.response_code + ')' : '' }}</td><td class="subtle" style="max-width:360px;">{{ f.message }}</td></tr>
              }
              @for (s of brokersData.switches; track $index) {
                <tr><td style="white-space:nowrap;">{{ s.at }}</td><td>{{ s.from_broker }} → {{ s.to_broker }}</td><td>{{ s.role }} · {{ s.operation }}</td><td class="text-amber">⇄ Switched</td><td class="subtle">{{ s.reason }}</td></tr>
              }
              @if (!brokersData.failures?.length && !brokersData.switches?.length) { <tr><td colspan="5" class="subtle" style="text-align:center; padding:12px;">✓ No broker failures on record.</td></tr> }
            </tbody>
          </table>
        </div>
      }
    </div>
  }

  @if (dwSection === 'marketcap') {
    <app-market-cap-section></app-market-cap-section>
  }

  @if (dwSection === 'history') {
    <div class="panel" style="margin-top:6px; padding:12px 14px;">
      <div style="display:flex; justify-content:space-between; align-items:center; gap:10px; flex-wrap:wrap;">
        <div>
          <div style="font-weight:800; color:var(--tx-ffffff, #fff); font-size:14px;">Audit and history</div>
          <div class="subtle" style="font-size:11px;">Who changed what and when, read from the audit trail; plus backfill, data job, broker API and error history.</div>
        </div>
        <div style="display:flex; gap:6px; flex-wrap:wrap;">
          @for (f of historyFilters; track f.key) {
            <button class="tab-btn" [class.active]="historyKind === f.key" (click)="loadHistory(f.key)">{{ f.label }}</button>
          }
        </div>
      </div>
      @if (historyLoading) { <div class="subtle" style="margin-top:8px;">Reading…</div> }
      @if (historyData) {
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Who changed what</div>
        <div class="table-wrap">
          <table style="min-width:820px;">
            <thead><tr><th>When</th><th>Who</th><th>Role</th><th>What happened</th><th>On</th></tr></thead>
            <tbody>
              @for (c of historyData.changes; track $index) {
                <tr><td style="white-space:nowrap;">{{ c.at }}</td><td style="font-weight:700;">{{ c.who }}</td><td>{{ c.role || '-' }}</td><td>{{ actionWord(c.action) }}</td><td class="subtle">{{ c.what || '-' }}</td></tr>
              }
              @if (!historyData.changes?.length) { <tr><td colspan="5" class="subtle" style="text-align:center; padding:12px;">Nothing of this kind on record.</td></tr> }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Backfill history</div>
        <div class="table-wrap">
          <table style="min-width:1040px;">
            <thead><tr><th>Started</th><th>Finished</th><th>By</th><th>Status</th><th>Range</th><th style="text-align:right;">Stocks</th><th style="text-align:right;">Updated</th><th style="text-align:right;">Already complete</th><th style="text-align:right;">Failed</th><th style="text-align:right;">No data</th><th style="text-align:right;">Candles</th></tr></thead>
            <tbody>
              @for (b of historyData.backfills; track b.id) {
                <tr><td style="white-space:nowrap;">{{ b.started_at || '-' }}</td><td style="white-space:nowrap;">{{ b.completed_at || '-' }}</td><td style="white-space:nowrap;">{{ b.started_by || 'System' }}</td><td style="white-space:nowrap;">{{ backfillWord(b.status) }}</td><td style="white-space:nowrap;">{{ b.from_date }} to {{ b.to_date }}</td><td style="text-align:right;">{{ b.total_instruments | number }}</td><td style="text-align:right;">{{ b.successful_instruments | number }}</td><td style="text-align:right;">{{ b.already_complete_instruments | number }}</td><td style="text-align:right;">{{ b.failed_instruments | number }}</td><td style="text-align:right;">{{ b.skipped_instruments | number }}</td><td style="text-align:right;">{{ b.imported_candles | number }}</td></tr>
              }
              @if (!historyData.backfills?.length) { <tr><td colspan="10" class="subtle" style="text-align:center; padding:12px;">No backfill on record.</td></tr> }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Data jobs (imported by)</div>
        <div class="table-wrap">
          <table style="min-width:860px;">
            <thead><tr><th>Started</th><th>Finished</th><th>By</th><th>Data</th><th>Kind</th><th>Source</th><th>Status</th><th style="text-align:right;">Saved</th><th style="text-align:right;">Failed</th></tr></thead>
            <tbody>
              @for (o of historyData.operations; track o.code) {
                <tr><td style="white-space:nowrap;">{{ o.started_at || '-' }}</td><td style="white-space:nowrap;">{{ o.completed_at || '-' }}</td><td>{{ o.started_by || 'System' }}</td><td>{{ o.category }} · {{ o.data }}</td><td>{{ o.kind }}</td><td>{{ o.provider || '-' }}</td><td><span [class]="opStatusClass(o.status)">{{ o.status }}</span></td><td style="text-align:right;">{{ o.records_saved | number }}</td><td style="text-align:right;">{{ o.records_failed | number }}</td></tr>
              }
              @if (!historyData.operations?.length) { <tr><td colspan="9" class="subtle" style="text-align:center; padding:12px;">No data job on record.</td></tr> }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Broker API history</div>
        <div class="table-wrap">
          <table style="min-width:720px;">
            <thead><tr><th>When</th><th>Broker</th><th>Operation</th><th>Result</th><th>Message</th></tr></thead>
            <tbody>
              @for (a of historyData.api; track $index) {
                <tr><td style="white-space:nowrap;">{{ a.at }}</td><td>{{ a.broker }}</td><td>{{ a.operation }}</td><td>{{ a.status }}{{ a.response_code ? ' (' + a.response_code + ')' : '' }}</td><td class="subtle" style="max-width:360px;">{{ a.message }}</td></tr>
              }
              @if (!historyData.api?.length) { <tr><td colspan="5" class="subtle" style="text-align:center; padding:12px;">No broker API call on record.</td></tr> }
            </tbody>
          </table>
        </div>
        <div style="font-weight:700; color:var(--text-2); font-size:12px; margin:12px 0 6px;">Error log</div>
        <div class="table-wrap">
          <table style="min-width:720px;">
            <thead><tr><th>When</th><th>Data / stock</th><th>Source</th><th>Code</th><th>Message</th></tr></thead>
            <tbody>
              @for (e of historyData.errors; track $index) {
                <tr><td style="white-space:nowrap;">{{ e.at }}</td><td>{{ e.data }}</td><td>{{ e.source }}</td><td style="font-family:monospace;">{{ e.code || '-' }}</td><td class="subtle" style="max-width:400px;">{{ e.message }}</td></tr>
              }
              @if (!historyData.errors?.length) { <tr><td colspan="5" class="subtle" style="text-align:center; padding:12px;">✓ No errors on record.</td></tr> }
            </tbody>
          </table>
        </div>
      }
    </div>
  }

  @if (shouldShowProgressModal()) {
    <div class="status-backdrop">
      <div class="status-dialog">
        <div style="display:flex; align-items:center; justify-content:space-between; gap:12px;">
          <div class="status-title">{{ activeActivity.activityName || 'Data Import Progress' }}</div>
          @if (activeActivity.status === 'running') { <div class="spinner"></div> }
        </div>
        <div class="progress-grid">
          <div class="progress-ring"
               [style.background]="progressDeterminate()
                   ? 'conic-gradient(var(--bg-60a5fa, #60a5fa) ' + progressBarWidth() + '%, var(--border) ' + progressBarWidth() + '%)'
                   : 'conic-gradient(var(--border) 0%, var(--border) 100%)'">
            <div class="progress-ring-inner">
              <span style="color:var(--tx-ffffff, #fff); font-weight:900;"
                    [style.font-size]="progressDeterminate() ? '20px' : '11px'">{{ progressLabel() }}</span>
            </div>
          </div>
          <div>
            <div class="progress-bar">
              @if (progressDeterminate()) {
                <div class="progress-fill" [style.width.%]="progressBarWidth()"></div>
              } @else {
                <div class="progress-fill progress-indeterminate" style="width:100%; background:var(--surface-raised);"></div>
              }
            </div>
            <div style="color:var(--text-2); font-size:13px; font-weight:800; margin-top:8px;">
              {{ progressProcessed() | number }} / {{ progressTotal() | number }} {{ progressUnit() }} Processed
            </div>
            <!-- Processed counts every stock attempted, so it is always saved + no-data + failed.
                 Without this line the gap between "3,313 processed" and "Success: 2,621" looks
                 like lost data when it is simply stocks the source has no history for. -->
            <!-- Gated on the RUNNING activity, not merely on a Dhan job existing somewhere.
                 Without the second test this strip rendered inside EVERY activity dialog: start an
                 NSE Daily Bhavcopy fetch after a Dhan backfill and the modal showed the backfill's
                 "Saved 3,208 / No data 26" directly beneath its own "0 / 0 Records Processed",
                 which reads as the NSE fetch having already saved 3,208 rows. Two contradictory
                 counters in one dialog, at precisely the moment someone is trying to tell whether
                 data is being stored. -->
            @if (dhanBackfillJob?.processedInstruments
                 && activeActivity?.activityName === DHAN_BACKFILL_ACTIVITY) {
              <div style="display:flex; gap:14px; flex-wrap:wrap; justify-content:center; margin-top:6px; font-size:11px;">
                <span style="color:var(--tx-34d399, #34d399);" title="Stocks that returned candles and were saved to the database.">
                  Updated <strong>{{ (dhanBackfillJob.successfulInstruments || 0) | number }}</strong>
                </span>
                <span style="color:var(--tx-60a5fa, #60a5fa);" title="Stocks that already held this range in full, so nothing was downloaded for them.">
                  Already complete <strong>{{ (dhanBackfillJob.alreadyCompleteInstruments || 0) | number }}</strong>
                </span>
                <span style="color:var(--tx-fbbf24, #fbbf24);" title="Stocks the source has no history for in this date range - delisted, suspended, or listed later. Nothing went wrong and nothing was lost.">
                  No data <strong>{{ (dhanBackfillJob.skippedInstruments || 0) | number }}</strong>
                </span>
                <span [style.color]="(dhanBackfillJob.failedInstruments || 0) > 0 ? 'var(--tx-f87171, #f87171)' : 'var(--text-faint)'"
                      title="Stocks that hit a real error and can be retried.">
                  Failed <strong>{{ (dhanBackfillJob.failedInstruments || 0) | number }}</strong>
                </span>
              </div>
              <div style="color:var(--text-faint); font-size:10px; margin-top:4px;">
                Updated + Already complete + No data + Failed = Processed. Stocks with no history at the source are skipped, not lost.
              </div>
            }
            <div class="progress-meta">
              <div class="progress-meta-item">
                <span style="display:block; color:var(--text-muted); font-size:10px; margin-bottom:4px;">Current Step</span>
                <strong style="display:block; color:var(--tx-ffffff, #fff); font-size:12px; line-height:1.35; word-break:break-word;">{{ currentProgressStep() }}</strong>
              </div>
              <div class="progress-meta-item">
                <span style="display:block; color:var(--text-muted); font-size:10px; margin-bottom:4px;">Estimated Time Remaining</span>
                <strong style="display:block; color:var(--tx-ffffff, #fff); font-size:12px; line-height:1.35; word-break:break-word;">{{ estimatedRemaining() }}</strong>
              </div>
              <div class="progress-meta-item">
                <span style="display:block; color:var(--text-muted); font-size:10px; margin-bottom:4px;">Start Time</span>
                <strong style="display:block; color:var(--tx-ffffff, #fff); font-size:12px; line-height:1.35; word-break:break-word;">{{ activeActivity.startedAt || '-' }}</strong>
              </div>
              <div class="progress-meta-item">
                <span style="display:block; color:var(--text-muted); font-size:10px; margin-bottom:4px;">Status</span>
                <strong style="display:block; color:var(--tx-ffffff, #fff); font-size:12px; line-height:1.35; word-break:break-word; text-transform:capitalize;">{{ jobStatusText(activeActivity.status) }}</strong>
              </div>
            </div>
          </div>
        </div>
        <div class="step-track">
          @for (step of progressSteps(); track step.label) {
            <div class="step-item" [class.done]="step.state === 'done'" [class.running]="step.state === 'running'" [class.failed]="step.state === 'failed'">
              <div class="step-label">{{ step.label }}</div>
            </div>
          }
        </div>

        <!-- Smart Fetch Steps -->
        @if (getSmartSteps().length > 0) {
          <div style="margin-top:12px; background:var(--surface-sunken); border:1px solid var(--border); border-radius:6px; padding:10px;">
            <div style="color:var(--tx-ffffff, #fff); font-size:12px; font-weight:700; margin-bottom:6px;">Execution Steps</div>
            @for (st of getSmartSteps(); track st.step) {
              <div class="smart-step">
                <div class="smart-step-icon">
                  @if (st.status === 'done' || st.status === 'success') { <span style="color:var(--tx-34d399, #34d399);">&#10003;</span> }
                  @else if (st.status === 'failed' || st.status === 'error') { <span style="color:var(--tx-f87171, #f87171);">&#10007;</span> }
                  @else if (st.status === 'skipped') { <span style="color:var(--tx-fbbf24, #fbbf24);">&#8722;</span> }
                  @else if (st.status === 'running') { <span style="color:var(--tx-60a5fa, #60a5fa);">&#9679;</span> }
                  @else { <span style="color:var(--text-faint);">&#9675;</span> }
                </div>
                <div style="flex:1;">
                  <span style="color:var(--text-2); font-weight:600;">{{ st.step || st.label }}</span>
                  @if (st.message) { <span style="color:var(--text-muted); margin-left:6px;">{{ st.message }}</span> }
                </div>
              </div>
            }
          </div>
        }

        <div class="status-line"><span>Data Type</span><strong>{{ activeActivity.dataType || '-' }}</strong></div>
        <div class="status-line"><span>Source</span><strong>{{ activeActivity.source || '-' }}</strong></div>
        @if (activeActivity.targetTable || activeActivity.tableName) {
          <div class="status-line"><span>Saved To</span><strong>{{ dataSetLabel(activeActivity.targetTable || activeActivity.tableName) }}</strong></div>
        }
        <!-- The one number the whole dialog was missing. "Completed" beside "Saved To
             broker_market_candles" says where rows WOULD go, never whether any arrived, and the
             progress line reads "0 / 0 Records Processed" on every path that does not report
             per-record progress. So a run that saved nothing and a run that saved three thousand
             rows looked identical, and the only way to tell them apart was to query the database.
             Zero is shown too, and shown in red: "0 rows saved" is the single most useful thing
             this dialog can say when it is true. -->
        @if (activeActivity.status === 'completed' || activeActivity.status === 'completed_partial'
             || activeActivity.status === 'completed_with_issues' || activeActivity.status === 'no_data'
             || (activeActivity.status === 'failed' && activeActivity.rowsSaved !== undefined)) {
          <div class="status-line">
            <span>Rows Saved</span>
            <strong [style.color]="rowsSavedColor(rowsSaved(), activeActivity?.status)">
              {{ rowsSaved() | number }}
            </strong>
          </div>
        }
        @if (activeActivity.details?.duration) {
          <div class="status-line"><span>Duration</span><strong>{{ activeActivity.details.duration }}</strong></div>
        }

        <!-- Error Code & Resolution -->
        @if (getErrorCode()) {
          <div style="margin-top:12px; display:flex; align-items:center; gap:10px;">
            <span class="error-code-badge">{{ getErrorCode() }}</span>
            <span style="color:var(--text-2); font-size:12px;">{{ getErrorMessage() }}</span>
          </div>
          @if (getResolution()) {
            <div class="resolution-box">
              <div class="resolution-title">Recommended Resolution</div>
              <div class="resolution-text">{{ getResolution() }}</div>
            </div>
          }
        }

        <p class="subtle" style="margin-top:12px; line-height:1.5;">{{ activeActivity.message }}</p>

        @if (getSkippedDates().length > 0) {
          <div style="margin-top:12px; background:var(--bg-1a1a2e, #1a1a2e); border:1px solid var(--bd-3a2a10, #3a2a10); border-radius:6px; padding:10px;">
            <div style="color:var(--tx-fbbf24, #fbbf24); font-size:11px; font-weight:700; margin-bottom:6px;">Skipped Dates ({{ getSkippedDates().length }})</div>
            @for (sk of getSkippedDates(); track sk.date) {
              <div style="display:flex; justify-content:space-between; font-size:11px; padding:3px 0; border-bottom:1px solid var(--border);">
                <span style="color:var(--text-muted);">{{ sk.date }}</span>
                <span style="color:var(--tx-f59e0b, #f59e0b); max-width:280px; text-align:right; word-break:break-word;">{{ sk.reason }}</span>
              </div>
            }
          </div>
        }
        @if (getFetchedDates().length > 0) {
          <div style="margin-top:8px; background:var(--surface-sunken); border:1px solid var(--border); border-radius:6px; padding:10px;">
            <div style="color:var(--tx-34d399, #34d399); font-size:11px; font-weight:700; margin-bottom:6px;">Successfully Fetched ({{ getFetchedDates().length }})</div>
            @for (fd of getFetchedDates(); track fd.date) {
              <div style="display:flex; justify-content:space-between; font-size:11px; padding:3px 0; border-bottom:1px solid var(--border);">
                <span style="color:var(--text-muted);">{{ fd.date }}</span>
                <span style="color:var(--tx-34d399, #34d399);">{{ fd.rowsImported }} rows → {{ dataSetLabel(fd.targetTable) }}</span>
              </div>
            }
          </div>
        }
        <div style="display:flex; justify-content:flex-end; gap:8px; margin-top:16px;">
          @if (activeActivity.status === 'running') {
            <!-- The dialog covers the screen, so without this a long fetch held every section
                 hostage. Minimise keeps it running and polling; the strip under the section tabs
                 carries its progress, and Details there reopens this dialog. -->
            <button class="btn btn-secondary" (click)="minimizeActivity()">Minimise</button>
            <button class="btn btn-danger" (click)="stopActivity()">Stop</button>
          } @else {
            <button class="btn btn-secondary" (click)="clearActivity()">Close</button>
          }
        </div>
      </div>
    </div>
  }
</div>
  `
})
export class DataManagementComponent implements OnInit, OnDestroy {
  loading = signal(true);
  rows: WarehouseRow[] = [];
  backendTables: BackendTable[] = [];
  activeBrokers: any[] = [];
  activeDhanBrokers: any[] = [];
  selectedSources: Record<string, string> = {};
  selectedBrokers: Record<string, number | null> = {};
  dateForms: Record<string, { fromDate: string; toDate: string }> = {};
  /** The one spelling of the Dhan backfill's activity name; the progress strip keys off it. */
  readonly DHAN_BACKFILL_ACTIVITY = 'Dhan historical OHLCV backfill';

  /**
   * The activity the progress dialog and the status strip describe.
   *
   * <p>An accessor so that every one of the many assignments below gets the same stamp: the
   * moment the activity stopped running. That is what "show a finished fetch for one hour" is
   * measured from, and it could not be added at each assignment without missing some.
   */
  private _activeActivity: any = { status: 'idle' };
  get activeActivity(): any { return this._activeActivity; }
  set activeActivity(v: any) {
    let a = v || { status: 'idle' };
    const st = String(a.status || '').toLowerCase();
    if (!st || st === 'idle' || st === 'running' || st === 'queued') {
      if (a.finishedAtMs !== undefined) { a = { ...a }; delete a.finishedAtMs; }
    } else if (a.finishedAtMs === undefined || a.finishedAtMs === null) {
      a = { ...a, finishedAtMs: this.parseIstMs(a.completedAt) ?? Date.now() };
    }
    this._activeActivity = a;
  }
  dependentSections: DependentSection[] = [];
  stockPreview: StockMasterPreviewRow[] = [];
  stockPreviewTotal = 0;
  stockPreviewSearch = '';
  stockPreviewLimit = 10;
  stockPreviewPage = 0;
  stockPreviewError = '';
  smLoading = false;
  smStats: any = null;
  smLogs: any[] = [];
  showSmLogs = false;
  smSuccessMsg = '';
  smErrorMsg = '';
  smFilterSource = '';
  smFilterStatus = '';
  smFilterExchange = '';
  smFilterActionType = '';
  smFilterDateFrom = '';
  smFilterDateTo = '';
  fundamentals: any[] = [];
  fundamentalsTotal = 0;
  fundamentalsPage = 0;
  fundamentalsLimit = 10;
  fundamentalsSearch = '';
  fundamentalsLoading = false;
  skippedStocks: any[] = [];
  /** Corrections the user has typed but not yet saved, keyed by the skipped symbol. */
  correctionInput: Record<string, string> = {};
  symbolOverrides: any[] = [];
  overrideSaving = false;
  overrideMessage = '';
  overrideOk = true;
  failedStocks: any[] = [];
  backendTablePage = 1;
  backendTablePageSize = 10;
  cleanupSummary: any = {};
  backupResult: any = null;
  databaseConfirmation = '';
  dhanBackfillJob: any = { status: 'idle' };
  dhanBatches: any[] = [];
  private dhanBackfillPoller: any = null;
  private dhanInstrumentPoller: any = null;
  dhanBackfill = {
    brokerCredentialId: null as number | null,
    mode: 'DAILY',
    intervalMinutes: 1,
    fromDate: new Date(new Date().setDate(new Date().getDate() - 30)).toISOString().slice(0, 10),
    toDate: new Date().toISOString().slice(0, 10),
    exchanges: 'NSE',
    segments: 'NSE_EQ',
    instrumentFilter: 'ES'
  };
  dhanExchangeOptions = [
    { value: 'NSE', label: 'NSE' },
    { value: 'BSE', label: 'BSE' },
    { value: 'MCX', label: 'MCX' },
    { value: 'NSE,BSE', label: 'NSE + BSE' },
    { value: 'ALL', label: 'All Exchanges' }
  ];
  dhanSegmentOptions = [
    { value: 'NSE_EQ', label: 'NSE Equity' },
    { value: 'BSE_EQ', label: 'BSE Equity' },
    { value: 'NSE_EQ,BSE_EQ', label: 'NSE + BSE Equity' },
    { value: 'NSE_FNO', label: 'NSE F&O' },
    { value: 'BSE_FNO', label: 'BSE F&O' },
    { value: 'MCX_COMM', label: 'MCX Commodity' },
    { value: 'NSE_I', label: 'NSE Index (use with Instrument Filter: Index)' },
    { value: 'BSE_I', label: 'BSE Index (use with Instrument Filter: Index)' },
    { value: 'NSE_I,BSE_I', label: 'NSE + BSE Index (use with Instrument Filter: Index)' },
    { value: 'ALL', label: 'All Segments' }
  ];
  dhanInstrumentOptions = [
    { value: 'ES', label: 'ES - Equity Stock' },
    { value: 'EQUITY', label: 'Equity' },
    { value: 'INDEX', label: 'Index (needs segment NSE Index / BSE Index)' },
    { value: 'FUTIDX', label: 'Futures Index' },
    { value: 'FUTSTK', label: 'Futures Stock' },
    { value: 'OPTIDX', label: 'Options Index' },
    { value: 'OPTSTK', label: 'Options Stock' },
    { value: 'FUT', label: 'All Futures' },
    { value: 'OPT', label: 'All Options' },
    { value: 'ALL', label: 'All Instruments' }
  ];
  dhanBackfillDataType = 'Historical OHLCV';
  /**
   * This panel calls one Dhan endpoint family - historical and intraday candles - so only the
   * three candle types belong in its dropdown. The others were listed as enabled and sent to
   * the server, which ignored the field entirely: picking Holdings and pressing Start Backfill
   * downloaded equity candles instead, with nothing on screen to say so. They are marked
   * unavailable here and rejected server-side, each with the place it is actually fetched from.
   */
  dhanBackfillDataTypes = [
    { value: 'Historical OHLCV', enabled: true },
    { value: 'Intraday OHLCV', enabled: true },
    { value: 'Futures Data', enabled: true },
    { value: 'Instrument Master', enabled: false, reason: 'Use the Fetch Public Stock List button above.' },
    { value: 'Equity LTP', enabled: false, reason: 'Live prices come from the broker live-price feed, not historical candles.' },
    { value: 'Holdings', enabled: false, reason: 'Portfolio snapshot - fetch from the Broker section.' },
    { value: 'Positions', enabled: false, reason: 'Portfolio snapshot - fetch from the Broker section.' },
    { value: 'Orders', enabled: false, reason: 'Portfolio snapshot - fetch from the Broker section.' },
    { value: 'Trades', enabled: false, reason: 'Portfolio snapshot - fetch from the Broker section.' },
    { value: 'Funds / Margin', enabled: false, reason: 'Portfolio snapshot - fetch from the Broker section.' },
    { value: 'Daily Bhavcopy', enabled: false, reason: 'Use manual upload or NSE source.' },
    { value: 'F&O Bhavcopy', enabled: false, reason: 'Use manual upload or NSE source.' },
    { value: 'Option Chain', enabled: false, reason: 'Not available from Dhan API. Use manual upload.' },
    { value: 'Index Data', enabled: false, reason: 'Not available from Dhan API. Use manual upload.' },
    { value: 'Corporate Actions', enabled: false, reason: 'Not available from Dhan API.' },
    { value: 'FII/DII Data', enabled: false, reason: 'Not available from Dhan API. Use manual upload.' },
    { value: 'Delivery Volume', enabled: false, reason: 'Not available from Dhan API. Use manual upload.' },
    { value: 'Fundamentals', enabled: false, reason: 'Not available from Dhan API. Use manual upload.' },
  ];
  /** Type of Data values that fix the candle mode, so Mode cannot contradict the selection. */
  private dhanDataTypeModes: Record<string, string> = {
    'Historical OHLCV': 'DAILY',
    'Intraday OHLCV': 'INTRADAY'
  };
  dhanDataTypeMessage = '';
  private dhanContinuePromptedFor: any = null;
  warehouseTab: 'technical' | 'fundamental' = 'technical';

  /**
   * The 14 Data Warehouse sections.
   *
   * <p>Every existing panel on this page is reachable from here - nothing was removed to
   * make room for the navigation. Sections whose backing work is not built yet say so in
   * their own panel rather than showing an empty table, because an empty table reads as
   * "a working screen with no data", which is a different and misleading statement.
   *
   * <p>The section is kept in the URL fragment so a refresh, a bookmark or a link back from
   * a dashboard card lands on the same place. Operations run on the backend, so changing
   * section never interrupts a fetch.
   */
  readonly dwSections: { key: DwSection; num: number; label: string; hint: string }[] = [
    { key: 'overview',    num: 1,  label: 'Overview',          hint: 'Counts, health and recent activity for the whole warehouse' },
    { key: 'exchange',    num: 2,  label: 'Exchange & Market', hint: 'Exchanges, segments and index membership. NSE today; the model carries exchange on every row' },
    { key: 'instruments', num: 3,  label: 'Instrument Master', hint: 'The tracked universe: stock master preview, stats and import logs' },
    { key: 'technical',   num: 4,  label: 'Technical Data',    hint: 'OHLCV and indicator storage, table by table' },
    { key: 'fundamental', num: 5,  label: 'Fundamental Data',  hint: 'Financials, ratios, shareholding and corporate actions' },
    { key: 'import',      num: 6,  label: 'Import & Sync',     hint: 'Choose a data type and fetch, full or incremental' },
    { key: 'monitor',     num: 7,  label: 'Fetching Monitor',  hint: 'Running, completed, interrupted and failed operations' },
    { key: 'quality',     num: 8,  label: 'Data Quality',      hint: 'Missing, duplicate and invalid records, with a recommended action each' },
    { key: 'manual',      num: 9,  label: 'Manual Data',       hint: 'Manual entry, bulk upload and approved corrections for exceptional cases' },
    { key: 'cleaning',    num: 10, label: 'Cleaning',          hint: 'Duplicate removal and housekeeping that never touches valid history' },
    { key: 'backup',      num: 11, label: 'Backup',            hint: 'Database backup, verification and retention' },
    { key: 'restore',     num: 12, label: 'Restore',           hint: 'Controlled restore, with a pre-restore backup first' },
    { key: 'api',         num: 13, label: 'API & Sources',     hint: 'Providers, credentials and rate limits' },
    { key: 'history',     num: 14, label: 'History & Logs',    hint: 'Audit trail of operations and recovery attempts' },
  ];

  dwSection: DwSection = 'overview';

  // ── Business centres (D:\System Devlopment logic for data wherehouse.txt) ────────────────
  private readonly auth = inject(AuthService);
  readonly superAdmin = this.auth.isSuperAdmin();
  readonly centres: DwCentre[] = [
    { key: 'overview', num: 1, label: 'Data Overview', hint: 'Symbols, records, brokers, missing data, backfill, backups, health and storage at a glance.',
      subs: [{ key: 'overview', label: 'Overview' }] },
    { key: 'technical', num: 2, label: 'Technical Data Center', hint: 'Price candles (intraday, daily, weekly, monthly), options and futures data and indicators: fetch, upload, download, validate and repair.',
      subs: [{ key: 'technical', label: 'Technical data', tab: 'technical' }, { key: 'import', label: 'Broker fetch', tab: 'technical' },
             { key: 'manual', label: 'Manual upload & repair' }, { key: 'instruments', label: 'Instruments' }, { key: 'exchange', label: 'Exchanges & indices' }] },
    { key: 'fundamental', num: 3, label: 'Fundamental Data Center', hint: 'Financial statements, shareholding, FII / DII, corporate actions and dividends: upload, fetch, duplicate check and validation.',
      subs: [{ key: 'fundamental', label: 'Fundamental data', tab: 'fundamental' }, { key: 'import', label: 'Fetch & import', tab: 'fundamental' }] },
    { key: 'ingestion', num: 4, label: 'Data Ingestion Center', hint: 'Every import: running, completed, failed and manual jobs, with progress, records processed and expected completion.',
      subs: [{ key: 'monitor', label: 'Jobs' }] },
    { key: 'backfill', num: 5, label: 'Backfill Center', hint: 'The current backfill: source broker, progress, completed, pending and failed stocks, missing data, estimated completion; pause, resume and restart.',
      subs: [{ key: 'backfill', label: 'Backfill' }] },
    { key: 'quality', num: 6, label: 'Data Quality Center', hint: 'Missing data, duplicates, invalid prices, zero volume and incomplete symbols, with a quality score and a fix for each.',
      subs: [{ key: 'quality', label: 'Quality' }] },
    { key: 'maintenance', num: 7, label: 'Database Maintenance', hint: 'Duplicate cleanup, orphan records, index and VACUUM status, optimisation and database health.', adminOnly: true,
      subs: [{ key: 'maintenance', label: 'Health & optimisation' }, { key: 'cleaning', label: 'Cleaning' }] },
    { key: 'backup', num: 8, label: 'Backup & Restore Center', hint: 'Daily, weekly, monthly and manual backups, restore points, download and upload, restore history and rollback.',
      subs: [{ key: 'backup', label: 'Backup' }, { key: 'restore', label: 'Restore' }] },
    { key: 'brokers', num: 9, label: 'Broker Data Management', hint: 'Connected brokers and their health, API limits, broker-wise records, failure logs, and the market data, backfill and trading broker.',
      subs: [{ key: 'brokers', label: 'Brokers' }] },
    { key: 'audit', num: 10, label: 'Audit & History Center', hint: 'Who changed what and when; imported, deleted and restored by; backfill, API and error history.',
      subs: [{ key: 'history', label: 'Audit & history' }] },
    { key: 'marketcap', num: 11, label: 'Market Capitalisation', hint: 'Market cap of every NSE company from NSE\'s daily file, checked against NSE\'s own figure; six-month ranking with AMFI\'s official category beside ours; backfill and segment switches.',
      subs: [{ key: 'marketcap', label: 'Market cap' }] },
  ];
  dwCentre = 'overview';

  visibleCentres(): DwCentre[] { return this.centres.filter(c => !c.adminOnly || this.superAdmin); }
  currentCentre(): DwCentre | undefined { return this.centres.find(c => c.key === this.dwCentre); }

  setCentre(c: DwCentre): void {
    this.dwCentre = c.key;
    this.setSub(c.subs[0]);
  }

  setSub(s: { key: DwSection; tab?: 'technical' | 'fundamental' }): void {
    if (s.tab) this.warehouseTab = s.tab;
    this.setSection(s.key);
  }

  centreOverview: any = null;
  centreOverviewLoading = false;
  centreOverviewError = '';
  loadCentreOverview(refresh = false): void {
    this.centreOverviewLoading = true;
    this.centreOverviewError = '';
    this.api.get<any>('/data/centre/overview' + (refresh ? '?refresh=true' : '')).subscribe({
      next: r => { this.centreOverview = r.data; this.centreOverviewLoading = false; },
      error: e => { this.centreOverviewLoading = false; this.centreOverviewError = e?.error?.message || 'The overview could not be read.'; },
    });
  }

  maint: any = null;
  maintLoading = false;
  maintBusy = false;
  maintMsg = '';
  private maintPoller: any = null;
  loadMaintenance(): void {
    this.maintLoading = true;
    this.api.get<any>('/data/centre/maintenance').subscribe({
      next: r => {
        this.maint = r.data; this.maintLoading = false;
        if (this.maint?.optimising && !this.maintPoller) this.maintPoller = setInterval(() => this.loadMaintenance(), 10000);
        if (!this.maint?.optimising && this.maintPoller) { clearInterval(this.maintPoller); this.maintPoller = null; }
      },
      error: e => { this.maintLoading = false; this.maintMsg = e?.error?.message || 'Maintenance status could not be read.'; },
    });
  }
  optimiseDatabase(): void {
    if (!confirm('Optimise the database now? It reclaims space from deleted rows and refreshes statistics. The app keeps working while it runs.')) return;
    this.maintBusy = true;
    this.api.post<any>('/data/centre/maintenance/optimise', {}).subscribe({
      next: r => { this.maintBusy = false; this.maintMsg = r.message || 'Started.'; this.loadMaintenance(); },
      error: e => { this.maintBusy = false; this.maintMsg = e?.error?.message || 'Could not start.'; },
    });
  }

  brokersData: any = null;
  brokersLoading = false;
  loadBrokers(): void {
    this.brokersLoading = true;
    this.api.get<any>('/data/centre/brokers').subscribe({
      next: r => { this.brokersData = r.data; this.brokersLoading = false; },
      error: () => { this.brokersLoading = false; },
    });
  }

  schedule: any[] = [];
  scheduleBusy = false;
  scheduleMsg = '';
  loadSchedule(): void {
    this.api.get<any>('/data/centre/backup-schedule').subscribe({
      next: r => this.schedule = r.data || [],
      error: e => this.scheduleMsg = e?.error?.message || 'The schedule could not be read.',
    });
  }
  toggleSchedule(s: any, on: boolean): void {
    this.scheduleBusy = true;
    this.api.put<any>('/data/centre/backup-schedule', { [String(s.kind).toLowerCase()]: on }).subscribe({
      next: r => { this.scheduleBusy = false; this.schedule = r.data || []; this.scheduleMsg = (on ? '✓ ' : '') + (s.kind === 'DAILY' ? 'Daily' : s.kind === 'WEEKLY' ? 'Weekly' : 'Monthly') + ' backup switched ' + (on ? 'on.' : 'off.'); },
      error: e => { this.scheduleBusy = false; this.scheduleMsg = e?.error?.message || 'Could not save.'; this.loadSchedule(); },
    });
  }

  readonly historyFilters = [
    { key: 'ALL', label: 'All changes' }, { key: 'IMPORTED', label: 'Imported' },
    { key: 'DELETED', label: 'Deleted' }, { key: 'RESTORED', label: 'Restored' },
  ];
  historyKind = 'ALL';
  historyData: any = null;
  historyLoading = false;
  loadHistory(kind = this.historyKind): void {
    this.historyKind = kind;
    this.historyLoading = true;
    this.api.get<any>('/data/centre/history?kind=' + encodeURIComponent(kind)).subscribe({
      next: r => { this.historyData = r.data; this.historyLoading = false; },
      error: () => { this.historyLoading = false; },
    });
  }

  fmtCount(v: any): string {
    if (v === null || v === undefined) return 'Not measured';
    const n = Number(v);
    return isFinite(n) ? n.toLocaleString('en-IN') : String(v);
  }
  healthIcon(score: number): string { return score >= 80 ? '✓' : score >= 50 ? '⚠' : '✕'; }
  healthWord(status: string): string {
    return status === 'GOOD' ? '✓ Good' : status === 'WATCH' ? '⚠ Watch' : status === 'ACTION' ? '✕ Needs action' : '– Not measured';
  }
  healthClass(status: string): string {
    return status === 'GOOD' ? 'text-green' : status === 'WATCH' ? 'text-amber' : status === 'ACTION' ? 'text-red' : 'text-slate';
  }
  backfillWord(status: any): string {
    const s = String(status || '').toLowerCase();
    if (!s) return 'Unknown';
    if (s === 'running') return '⟳ Running';
    if (s === 'completed') return '✓ Completed';
    if (s === 'stopped' || s === 'paused') return '⏸ Paused';
    if (s.includes('fail')) return '✕ Failed';
    return s.charAt(0).toUpperCase() + s.slice(1);
  }
  backfillEta(bf: any): string {
    if (String(bf?.status || '').toLowerCase() !== 'running') return bf?.completed_at ? 'Finished ' + String(bf.completed_at).slice(0, 16) : 'Not running';
    const started = Date.parse(String(bf.started_at || '').replace(' ', 'T'));
    if (!isFinite(started) || !bf.processed || !bf.pending) return 'Not enough progress yet';
    const perMs = bf.processed / Math.max(1, Date.now() - started);
    const eta = new Date(Date.now() + bf.pending / perMs);
    return 'About ' + eta.toLocaleString('en-IN', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
  }
  activeBrokerName(): string {
    const id = this.dhanBackfill?.brokerCredentialId;
    const b = (this.activeBrokers || []).find((x: any) => x.id === id) || this.activeBrokers?.[0];
    return b ? (b.broker_name || b.name || 'Broker') + (b.label ? ' · ' + b.label : '') : 'Dhan · not connected now';
  }
  dataSetLabel(table: any): string {
    const t = String(table || '');
    if (!t) return '-';
    const known = (this.backendTables || []).find((x: any) => x.tableName === t);
    if (known?.label) return known.label;
    const s = t.replace(/_/g, ' ').trim();
    return s.charAt(0).toUpperCase() + s.slice(1);
  }
  /** A data set's name without the trailing " Table" the server list carries. */
  dataSetName(label: any): string { return String(label || '').replace(/\s+Table$/i, ''); }
  actionWord(action: any): string {
    const s = String(action || '').replace(/^DATA_HUB_|^DATA_/, '').replace(/_/g, ' ').toLowerCase();
    return s.charAt(0).toUpperCase() + s.slice(1);
  }

  // ── Backup and Restore ────────────────────────────────────────────────────
  backupLoading = false;
  backupError = '';
  backupCat: any = null;
  restorePlan: any = null;

  backupHealthClass(health: string): string {
    switch (String(health || '')) {
      case 'HEALTHY':  return 'badge badge-green';
      case 'WARNING':  return 'badge badge-orange';
      case 'CRITICAL': return 'badge badge-red';
      default:         return 'badge badge-slate';
    }
  }

  backupGb(bytes: number): string {
    const b = Number(bytes || 0);
    if (b <= 0) return '0';
    return b >= 1073741824
      ? (b / 1073741824).toFixed(1) + ' GB'
      : Math.round(b / 1048576) + ' MB';
  }

  loadBackups(): void {
    if (this.backupLoading) return;
    this.backupLoading = true;
    this.backupError = '';
    this.api.get<any>('/data/backup/catalogue').subscribe({
      next: r => {
        this.backupCat = r?.data || null;
        this.backupLoading = false;
      },
      error: e => {
        this.backupLoading = false;
        this.backupCat = null;
        // A blank backup screen is indistinguishable from a healthy one, so say what failed.
        this.backupError = e?.error?.message
          || 'Could not read the backup directory. Check that the drive holding '
           + 'TradeRakshak-Backups is available.';
      },
    });
  }

  showRestorePlan(dumpName: string): void {
    this.api.get<any>('/data/backup/restore-plan', { dump: dumpName }).subscribe({
      next: r => {
        this.restorePlan = r?.data || null;
        // Jump to Restore so the steps are read in the section that owns them.
        if (this.restorePlan) this.setSection('restore');
      },
      error: e => {
        this.backupError = e?.error?.message || 'Could not build the restore procedure.';
      },
    });
  }

  // ── Data Quality ──────────────────────────────────────────────────────────
  qualityBusy = false;
  qualityLoading = false;
  qualityError = '';
  qualityRows: any[] = [];
  qualityTotal = 0;
  qualitySummary: any = null;
  qualityFrom = '';
  qualityStatusFilter = 'OPEN';
  qualitySeverityFilter = 'ALL';
  qualitySymbolFilter = '';

  qualitySev(level: string): number {
    return Number(this.qualitySummary?.open_by_severity?.[level] || 0);
  }

  qualitySevClass(sev: string): string {
    switch (String(sev || '')) {
      case 'CRITICAL': return 'badge badge-red';
      case 'HIGH':     return 'badge badge-orange';
      case 'MEDIUM':   return 'badge badge-yellow';
      default:         return 'badge badge-slate';
    }
  }

  loadQuality(): void {
    if (this.qualityLoading) return;
    this.qualityLoading = true;
    this.qualityError = '';
    const params: Record<string, string> = {
      status: this.qualityStatusFilter,
      severity: this.qualitySeverityFilter,
      size: '100',
    };
    if (this.qualitySymbolFilter.trim()) params['symbol'] = this.qualitySymbolFilter.trim();

    this.api.get<any>('/data/quality/issues', params).subscribe({
      next: r => {
        this.qualityRows = Array.isArray(r?.data?.issues) ? r.data.issues : [];
        this.qualityTotal = Number(r?.data?.total || 0);
        this.qualityLoading = false;
      },
      error: e => {
        this.qualityLoading = false;
        this.qualityRows = [];
        this.qualityError = e?.error?.message
          || 'Could not load quality issues. The register arrives with migration V65, which '
           + 'applies the next time the application starts.';
      },
    });
    this.api.get<any>('/data/quality/summary').subscribe({
      next: r => { this.qualitySummary = r?.data || null; },
      error: () => { this.qualitySummary = null; },
    });
  }

  runQualityScan(): void {
    this.qualityBusy = true;
    const q = this.qualityFrom.trim() ? '?fromDate=' + encodeURIComponent(this.qualityFrom.trim()) : '';
    this.api.post<any>('/data/quality/scan' + q, {}).subscribe({
      next: r => {
        this.qualityBusy = false;
        if (r?.message) alert(r.message);
        this.loadQuality();
      },
      error: e => {
        this.qualityBusy = false;
        this.qualityError = e?.error?.message || 'The scan could not be run.';
      },
    });
  }

  /**
   * Acknowledge, resolve or ignore.
   *
   * <p>Ignoring prompts for a reason and will not proceed without one, matching the server,
   * which refuses it too - an issue dismissed with no reason cannot later be told apart from
   * one nobody looked at.
   */
  triageIssue(row: any, status: 'ACKNOWLEDGED' | 'RESOLVED' | 'IGNORED'): void {
    let note = '';
    if (status === 'IGNORED') {
      note = (prompt('Why is this issue being ignored?\n\n'
                   + 'A reason is required so a later reviewer can tell this was a decision.') || '').trim();
      if (!note) return;
    } else if (status === 'RESOLVED') {
      note = (prompt('Optional note on how this was resolved:') || '').trim();
    }
    this.qualityBusy = true;
    const params = new URLSearchParams({ status });
    if (note) params.set('note', note);
    this.api.post<any>(`/data/quality/issues/${row.id}/triage?${params.toString()}`, {}).subscribe({
      next: () => { this.qualityBusy = false; this.loadQuality(); },
      error: e => {
        this.qualityBusy = false;
        this.qualityError = e?.error?.message || 'Could not update the issue.';
      },
    });
  }

  // ── Manual Data Management ────────────────────────────────────────────────
  manualShowForm = false;
  manualBusy = false;
  manualLoading = false;
  manualError = '';
  manualRows: any[] = [];
  manualTotal = 0;
  /** Entry list paging (Task 6): 1-based, as the server counts. */
  manualPage = 1;
  readonly manualPageSize = 50;
  manualBatchStatus = '';
  manualBatchRefused: any[] = [];

  manualPages(): number {
    return Math.max(1, Math.ceil(this.manualTotal / this.manualPageSize));
  }

  manualGoTo(page: number): void {
    const p = Math.min(Math.max(1, page), this.manualPages());
    if (p === this.manualPage) return;
    this.manualPage = p;
    this.loadManual();
  }

  /** Submit, approve, reject or apply every valid row of the last uploaded batch (Task 6). */
  manualBatchAction(action: 'submit' | 'approve' | 'reject' | 'apply'): void {
    const id = this.manualUploadPreview?.batch_id;
    if (!id) return;
    const url = action === 'submit' ? `/data/manual/batches/${id}/submit`
      : action === 'apply' ? `/data/manual/batches/${id}/apply`
      : `/data/manual/batches/${id}/review?approve=${action === 'approve'}`;
    if (action === 'apply' && !confirm(`Apply every approved row of batch ${this.manualUploadPreview.batch_code}?\n\n`
        + 'New sessions are added and corrections overwrite stored values; the overwritten values are kept, so each row can be reversed.')) return;
    this.manualBusy = true;
    this.manualBatchRefused = [];
    this.api.post<any>(url, {}).subscribe({
      next: r => {
        this.manualBusy = false;
        if (r?.success === false) { this.manualError = r?.message || `Could not ${action} this batch.`; return; }
        this.manualError = '';
        this.manualBatchStatus = r?.data?.status || '';
        this.manualBatchRefused = Array.isArray(r?.data?.refused_rows) ? r.data.refused_rows : [];
        if (r?.message) alert(r.message);
        this.loadManual();
      },
      error: e => {
        this.manualBusy = false;
        // Maker-checker refusals are written for a person: show them as they are.
        this.manualError = e?.error?.message || `Could not ${action} this batch.`;
      },
    });
  }
  manualDash: any = null;
  manualStatusFilter = 'ALL';
  manualSymbolFilter = '';
  manualUploadCategory = 'TECHNICAL';
  manualUploadPreview: any = null;
  manualFormErrors: string[] = [];

  manualForm: any = {
    entryKind: 'CORRECTION',
    dataCategory: 'TECHNICAL',
    dataType: 'DAILY_OHLCV',
    exchange: 'NSE',
    timeframe: '1d',
    source_type: 'EXCHANGE_FILE',
    // Defaults ON: a price correction should need a second approver unless somebody
    // deliberately says otherwise, so forgetting the box errs towards control.
    requiresMakerChecker: true,
  };

  manualStatusCount(status: string): number {
    const by = this.manualDash?.by_status || {};
    return Number(by[status] || 0);
  }

  loadManual(): void {
    if (this.manualLoading) return;
    this.manualLoading = true;
    this.manualError = '';
    const params: Record<string, string> = {
      status: this.manualStatusFilter,
      page: String(this.manualPage),
      size: String(this.manualPageSize),
    };
    if (this.manualSymbolFilter.trim()) params['symbol'] = this.manualSymbolFilter.trim();

    this.api.get<any>('/data/manual/entries', params).subscribe({
      next: r => {
        this.manualRows = Array.isArray(r?.data?.entries) ? r.data.entries : [];
        this.manualTotal = Number(r?.data?.total || 0);
        this.manualLoading = false;
      },
      error: e => {
        this.manualLoading = false;
        this.manualRows = [];
        // Never a blank panel. V64 carries these tables, so say so rather than showing nothing.
        this.manualError = e?.error?.message
          || 'Could not load manual entries. The manual-data tables arrive with migration V64, '
           + 'which applies the next time the application starts.';
      },
    });
    this.api.get<any>('/data/manual/dashboard').subscribe({
      next: r => { this.manualDash = r?.data || null; },
      error: () => { this.manualDash = null; },
    });
  }

  saveManualEntry(): void {
    this.manualBusy = true;
    this.manualFormErrors = [];
    this.api.post<any>('/data/manual/entries', this.manualForm).subscribe({
      next: r => {
        this.manualBusy = false;
        const d = r?.data || {};
        // The row is saved either way - the server keeps an invalid draft with its reasons so
        // it can be fixed, rather than discarding the typing.
        this.manualFormErrors = Array.isArray(d.validation_findings) ? d.validation_findings : [];
        if (d.validation_valid) {
          this.manualShowForm = false;
          this.manualFormErrors = [];
        }
        this.loadManual();
      },
      error: e => {
        this.manualBusy = false;
        this.manualFormErrors = [e?.error?.message || 'Could not save the entry.'];
      },
    });
  }

  /**
   * Submit, approve, reject, apply or reverse.
   *
   * <p>Apply and reverse are confirmed because they are the two that touch stored market data.
   * The confirmation states what will happen rather than asking a bare "are you sure".
   */
  manualAction(row: any, action: 'submit' | 'approve' | 'reject' | 'apply' | 'reverse'): void {
    let url = '';
    let confirmText = '';
    switch (action) {
      case 'submit':  url = `/data/manual/entries/${row.id}/submit`; break;
      case 'approve': url = `/data/manual/entries/${row.id}/review?approve=true`; break;
      case 'reject':  url = `/data/manual/entries/${row.id}/review?approve=false`; break;
      case 'apply':
        url = `/data/manual/entries/${row.id}/apply`;
        confirmText = `Apply ${row.entry_code} to ${row.symbol} ${row.trade_date || ''}?\n\n`
                    + 'The values it overwrites are stored with the entry, so this can be reversed.';
        break;
      case 'reverse':
        url = `/data/manual/entries/${row.id}/reverse`;
        confirmText = `Reverse ${row.entry_code}?\n\n`
                    + 'The record goes back to exactly the values it had before this entry was '
                    + 'applied - including values that were themselves wrong.';
        break;
    }
    if (confirmText && !confirm(confirmText)) return;

    this.manualBusy = true;
    this.api.post<any>(url, {}).subscribe({
      next: r => {
        this.manualBusy = false;
        this.manualError = '';
        if (r?.message) alert(r.message);
        this.loadManual();
      },
      error: e => {
        this.manualBusy = false;
        // Maker-checker refusals arrive here, and their wording is written for a person -
        // show it rather than replacing it with a generic failure.
        this.manualError = e?.error?.message || `Could not ${action} this entry.`;
      },
    });
  }

  /**
   * Fetch the template FROM THE SERVER rather than hardcoding the header here.
   *
   * <p>The parser derives its expected columns from the same constant the endpoint publishes,
   * so a column added on the backend appears in the download automatically. A header typed
   * into the frontend would drift the moment a field was added, and every upload would then
   * fail on a missing column the user could not have known about.
   */
  downloadManualTemplate(): void {
    const category = this.manualUploadCategory;
    // Fetched as text, not through ApiService: that returns typed JSON and this endpoint
    // serves text/csv. The base comes from the environment rather than a hardcoded '/api'
    // so it still resolves if the prefix ever changes.
    this.http.get(`${environment.apiUrl}/data/manual/template?category=${category}`,
                  { responseType: 'text' }).subscribe({
      next: csv => this.saveCsv(csv, `TradeRakshak_Manual_${category}_Template.csv`),
      error: () => {
        this.manualError = 'Could not download the template. Check that you are still signed in.';
      },
    });
  }

  /** Save text as a file, the same way downloadStockMasterSample() does. */
  private saveCsv(csv: string, fileName: string): void {
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = fileName;
    document.body.appendChild(a); a.click();
    URL.revokeObjectURL(url); document.body.removeChild(a);
  }

  onManualFile(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input?.files?.[0];
    if (!file) return;
    const form = new FormData();
    form.append('file', file);
    this.manualBusy = true;
    this.manualUploadPreview = null;
    // ApiService.upload() already handles the base URL and the multipart headers, which is
    // how every other upload on this screen posts.
    const dataType = this.manualUploadCategory === 'FUNDAMENTAL'
      ? 'QUARTERLY_RESULT' : 'DAILY_OHLCV';
    this.api.upload<any>(
      `/data/manual/upload?category=${this.manualUploadCategory}&dataType=${dataType}`,
      form).subscribe({
      next: r => {
        this.manualBusy = false;
        this.manualUploadPreview = r?.data || null;
        this.manualBatchStatus = '';
        this.manualBatchRefused = [];
        // Clear the picker so re-choosing the same file fires change again after a fix.
        input.value = '';
        this.loadManual();
      },
      error: e => {
        this.manualBusy = false;
        input.value = '';
        this.manualError = e?.error?.message || 'Could not read the uploaded file.';
      },
    });
  }

  // ── Operation Monitor ──────────────────────────────────────────────────────
  // Backed by dw_operation / dw_operation_checkpoint, so these survive a restart.
  readonly opsTabs: { key: string; label: string }[] = [
    { key: 'active',      label: 'Active' },
    { key: 'completed',   label: 'Completed' },
    { key: 'interrupted', label: 'Interrupted' },
    { key: 'failed',      label: 'Failed' },
    { key: 'cancelled',   label: 'Cancelled' },
    { key: 'manual',      label: 'Manual' },
    { key: 'all',         label: 'All' },
  ];

  opsTab = 'all';
  opsRows: any[] = [];
  opsCounts: Record<string, number> = {};
  opsTotal = 0;
  opsPage = 1;
  opsSize = 25;
  opsLoading = false;
  opsBusy = false;
  opsError = '';

  opDetail: any = null;
  opUnits: any[] = [];
  opLineage: any[] = [];

  selectOpsTab(key: string): void {
    this.opsTab = key;
    this.opsPage = 1;
    this.loadOperations();
  }

  opsPrevPage(): void { if (this.opsPage > 1) { this.opsPage--; this.loadOperations(); } }
  opsNextPage(): void { if (this.opsPage < this.opsPageCount()) { this.opsPage++; this.loadOperations(); } }

  opsPageCount(): number {
    return Math.max(1, Math.ceil(this.opsTotal / Math.max(1, this.opsSize)));
  }

  loadOperations(): void {
    if (this.opsLoading) return;
    this.opsLoading = true;
    this.opsError = '';
    this.api.get<any>('/data/operations', {
      group: this.opsTab,
      page: String(this.opsPage),
      size: String(this.opsSize),
    }).subscribe({
      next: r => {
        const d = r?.data || {};
        this.opsRows = Array.isArray(d.operations) ? d.operations : [];
        this.opsTotal = Number(d.total || 0);
        this.opsCounts = d.counts || {};
        this.opsLoading = false;
      },
      error: e => {
        this.opsLoading = false;
        this.opsRows = [];
        // Never a blank panel: say what failed so the screen is not just empty.
        this.opsError = e?.error?.message
          || 'Could not load the operation history. The Data Warehouse tables arrive with '
           + 'migration V63, which applies the next time the application starts.';
      },
    });
  }

  /**
   * The badge for a tab, or null when there is no count to show.
   *
   * <p>null rather than 0 for tabs that map to several statuses: showing a confident "0" that
   * was never actually counted is the same class of mistake as a fabricated percentage.
   */
  opsCountFor(key: string): number | null {
    const c = this.opsCounts || {};
    const sum = (...keys: string[]) =>
      keys.reduce((n, k) => n + Number(c[k] || 0), 0);
    switch (key) {
      case 'active':      return sum('RUNNING', 'QUEUED');
      // The L.23 statuses belong to tabs too, or an operation in one of them vanishes from
      // every count while still sitting in the table. NO_DATA_AVAILABLE is finished work -
      // the provider confirmed it holds nothing - so it belongs with completed, not failed.
      case 'completed':   return sum('COMPLETED', 'PARTIALLY_COMPLETED',
                                     'PARTIALLY_UPDATED', 'NO_DATA_AVAILABLE');
      // Retryable work is outstanding work, which is what this tab is for.
      case 'interrupted': return sum('INTERRUPTED', 'RETRY_PENDING');
      case 'failed':      return sum('FAILED');
      case 'cancelled':   return sum('CANCELLED');
      case 'all':         return Object.values(c).reduce((n: number, v: any) => n + Number(v || 0), 0);
      // 'manual' is selected by operation_type, not status, so the status counts cannot
      // answer it. No badge beats a wrong one.
      default:            return null;
    }
  }

  /** Units still outstanding, derived the same way the backend derives it. */
  opRemaining(r: any): number {
    const total = Number(r?.total_instruments || 0);
    const done = Number(r?.successful_instruments || 0);
    return Math.max(0, total - done);
  }

  /**
   * Is there genuinely something left to fetch?
   *
   * <p>A finished-and-complete operation must not offer Fetch Remaining, or the button
   * promises work that does not exist. RUNNING is excluded too: recovering a live operation
   * would put two writers on the same data.
   */
  opCanRecover(r: any): boolean {
    const st = String(r?.status || '');
    if (st === 'RUNNING' || st === 'QUEUED') return false;
    if (st === 'COMPLETED') return false;
    return this.opRemaining(r) > 0
        || st === 'INTERRUPTED' || st === 'PARTIALLY_COMPLETED' || st === 'FAILED';
  }

  opCanRetry(r: any): boolean {
    const st = String(r?.status || '');
    if (st === 'RUNNING' || st === 'QUEUED') return false;
    return Number(r?.failed_instruments || 0) > 0 || Number(r?.records_failed || 0) > 0;
  }

  /**
   * Status pill classes. Returns the base `badge` class too, because [class] replaces the whole
   * class list rather than adding to it - without the base the pill loses its shape entirely.
   *
   * <p>Only COMPLETED and DONE are green. PARTIALLY_COMPLETED is deliberately NOT green: it
   * means work is still outstanding, and colouring it as success is how a half-finished fetch
   * stops being noticed.
   */
  opStatusClass(status: string): string {
    switch (String(status || '')) {
      case 'COMPLETED':
      case 'DONE':                return 'badge badge-green';
      case 'RUNNING':
      case 'QUEUED':              return 'badge badge-blue';
      case 'PARTIALLY_COMPLETED':
      // Work outstanding, by two different routes. Orange for both: amber is this screen's
      // "not finished", and a grey pill would read as nothing to do.
      case 'PARTIALLY_UPDATED':
      case 'RETRY_PENDING':
      case 'PENDING':
      case 'SKIPPED':
      case 'INTERRUPTED':         return 'badge badge-orange';
      // Not an error and not success: the provider confirmed it holds nothing, so there is
      // no action to take and nothing went wrong.
      case 'NO_DATA_AVAILABLE':   return 'badge badge-slate';
      case 'FAILED':              return 'badge badge-red';
      case 'CANCELLED':           return 'badge badge-slate';
      default:                    return 'badge badge-slate';
    }
  }

  /** Wall-clock duration, or a dash where there is nothing to measure between. */
  opDuration(r: any): string {
    const start = r?.started_at ? new Date(String(r.started_at).replace(' ', 'T')).getTime() : NaN;
    const endRaw = r?.completed_at || r?.interrupted_at || r?.last_progress_at;
    const end = endRaw ? new Date(String(endRaw).replace(' ', 'T')).getTime() : Date.now();
    if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) return '-';
    return this.formatDuration(end - start);
  }

  openOperation(id: number): void {
    this.opUnits = [];
    this.opLineage = [];
    this.api.get<any>('/data/operations/' + id).subscribe({
      next: r => {
        this.opDetail = r?.data || null;
        this.opLineage = Array.isArray(this.opDetail?.lineage) ? this.opDetail.lineage : [];
        this.loadOperationUnits(id);
      },
      error: e => {
        this.opsError = e?.error?.message || 'Could not open operation ' + id + '.';
      },
    });
  }

  private loadOperationUnits(id: number): void {
    this.api.get<any>('/data/operations/' + id + '/remaining', { limit: '500' }).subscribe({
      next: r => { this.opUnits = Array.isArray(r?.data?.units) ? r.data.units : []; },
      // Not fatal: the header already showed the summary, so the detail panel stays useful
      // rather than erroring out as a whole.
      error: () => { this.opUnits = []; },
    });
  }

  /**
   * Fetch Remaining Data, or Retry Failed Records.
   *
   * <p>Confirmed first, because it starts real work against a provider. The confirmation
   * states what will be fetched rather than asking a bare "are you sure".
   */
  recoverOperation(r: any, mode: 'REMAINING' | 'RETRY'): void {
    const remaining = this.opRemaining(r);
    const what = mode === 'RETRY'
      ? 'Retry only the failed units of ' + r.operation_code + '?'
      : 'Fetch the ' + remaining + ' outstanding unit(s) of ' + r.operation_code + '?';
    if (!confirm(what + '\n\nAlready-completed records are excluded, so nothing is fetched twice.')) {
      return;
    }
    this.opsBusy = true;
    this.api.post<any>('/data/operations/' + r.id + '/recover?mode=' + mode, {}).subscribe({
      next: res => {
        this.opsBusy = false;
        this.opsError = '';
        // The backend's own message says how many units were carried over - repeating it
        // beats inventing a summary here.
        alert(res?.message || 'Recovery attempt opened.');
        this.loadOperations();
      },
      error: e => {
        this.opsBusy = false;
        this.opsError = e?.error?.message || 'Could not start the recovery attempt.';
      },
    });
  }

  stopOperationById(id: number): void {
    if (!confirm('Stop this operation?\n\nIt stops at the next safe point, and the work '
               + 'already completed is preserved and resumable.')) return;
    this.opsBusy = true;
    this.api.post<any>('/data/operations/' + id + '/stop', {}).subscribe({
      next: res => {
        this.opsBusy = false;
        alert(res?.message || 'Stop requested.');
        this.loadOperations();
      },
      error: e => {
        this.opsBusy = false;
        this.opsError = e?.error?.message || 'Could not request a stop.';
      },
    });
  }


  setSection(key: DwSection): void {
    // Admin-only views fall back to the overview for everyone else.
    if (key === 'maintenance' && !this.superAdmin) key = 'overview';
    // Keep the centre in step: a "Go to section" link from a job lands in the right centre.
    // A view that two centres share (Fetch & import) stays in the current one.
    const cur = this.currentCentre();
    if (!cur || !cur.subs.some(s => s.key === key)) {
      const owner = this.visibleCentres().find(c => c.subs.some(s => s.key === key));
      if (owner) {
        this.dwCentre = owner.key;
        const sub = owner.subs.find(s => s.key === key);
        if (sub?.tab) this.warehouseTab = sub.tab;
      }
    }
    this.dwSection = key;
    if ((key === 'overview' || key === 'backfill') && !this.centreOverviewLoading) this.loadCentreOverview();
    if (key === 'maintenance' && !this.maintLoading) this.loadMaintenance();
    if (key === 'brokers' && !this.brokersLoading) this.loadBrokers();
    if (key === 'backup') this.loadSchedule();
    if (key === 'history' && !this.historyLoading) this.loadHistory();
    // Loaded on demand: the Monitor query is a database read, and fetching it for users who
    // never open the section would cost every page load for nothing.
    if (key === 'monitor' && !this.opsRows.length && !this.opsLoading) {
      this.loadOperations();
    }
    if (key === 'manual' && !this.manualRows.length && !this.manualLoading) {
      this.loadManual();
    }
    if (key === 'quality' && !this.qualityRows.length && !this.qualityLoading) {
      this.loadQuality();
    }
    if ((key === 'backup' || key === 'restore') && !this.backupCat && !this.backupLoading) {
      this.loadBackups();
    }
    // Replace rather than push: the section is a view, not a navigation step, so the
    // browser Back button should leave the Data Warehouse instead of walking back through
    // every section the user clicked.
    try {
      history.replaceState(null, '', location.pathname + location.search + '#' + key);
    } catch { /* a blocked history API must not stop the section from changing */ }
  }

  /** Restore the section from the URL fragment, so a refresh does not throw the user back
   *  to Overview. An unknown fragment falls back to Overview rather than a blank screen. */
  private restoreSectionFromUrl(): void {
    const raw = (location.hash || '').replace(/^#/, '').trim();
    const known = raw && this.visibleCentres().some(c => c.subs.some(s => s.key === raw));
    this.setSection((known ? raw : 'overview') as DwSection);
  }
  showFetchLogs = false;
  fetchLogs: any[] = [];
  recentFetchLogs: any[] = [];
  dashStats: any = null;
  fetchProgress: any = null;
  private fetchProgressPoller: any = null;
  /** Raised whenever polling stops, so an answer still on its way back is ignored. */
  private fetchProgressRun = 0;

  constructor(private api: ApiService, private http: HttpClient) {}

  ngOnInit() {
    // Re-evaluates the one-hour window while the screen sits idle; a timer inside the zone is
    // what makes Angular re-check the strip, so a finished job leaves on time.
    this.clockTimer = setInterval(() => this.nowMs = Date.now(), 60000);
    // Before the first request, so a refresh or a bookmarked #section lands where the
    // user left off instead of snapping back to Overview while data loads.
    this.restoreSectionFromUrl();
    this.api.get<any>('/data').subscribe({
      next: r => {
        this.rows = r.data?.dataTypes || this.defaultRows();
        this.backendTables = r.data?.backendTables || this.defaultBackendTables();
        this.backendTablePage = 1;
        this.dependentSections = r.data?.dependentSections || this.defaultDependentSections();
        this.lastRuns = r.data?.lastRuns || {};
        this.lastCompletedTradingDay = r.data?.lastCompletedTradingDay || '';
        this.activeActivity = { status: 'idle' };
        this.initForms();
        this.loadActiveBrokers();
        this.loadDhanBackfillJob();
        this.loadStockPreview();
        this.loadSmStats();
        this.loadCleanupSummary();
        this.loadDashboardStats();
        this.loadRecentFetchLogs();
        this.loadIndexMembership();
        this.loadIndexHistoryCoverage();
        this.loadNifty500Coverage();
        this.loading.set(false);
      },
      error: () => {
        this.rows = this.defaultRows();
        this.backendTables = this.defaultBackendTables();
        this.backendTablePage = 1;
        this.dependentSections = this.defaultDependentSections();
        this.initForms();
        this.loadActiveBrokers();
        this.loadDhanBackfillJob();
        this.loadStockPreview();
        this.loadSmStats();
        this.loadCleanupSummary();
        this.loadDashboardStats();
        this.loading.set(false);
      }
    });
  }

  ngOnDestroy() {
    if (this.clockTimer) { clearInterval(this.clockTimer); this.clockTimer = null; }
    this.stopDhanBackfillPolling();
    this.stopDhanInstrumentPolling();
    this.stopFetchProgressPolling();
    if (this.maintPoller) { clearInterval(this.maintPoller); this.maintPoller = null; }
  }

  /** From GET /data: the last session that has closed, in IST, skipping weekends and NSE holidays (Task 5). */
  lastCompletedTradingDay = '';

  initForms() {
    // The server's last completed trading day, not today in UTC: during market hours today has
    // no end-of-day file yet, and before 05:30 IST the UTC date is yesterday. If the server could
    // not be reached, the IST calendar date is the fallback.
    const fallback = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' }).format(new Date());
    const day = /^\d{4}-\d{2}-\d{2}$/.test(this.lastCompletedTradingDay) ? this.lastCompletedTradingDay : fallback;
    for (const row of this.rows) {
      this.selectedSources[row.dataType] ||= row.sources[0] || 'Manual';
      this.selectedBrokers[row.dataType] ||= this.activeBrokers[0]?.id || null;
      this.dateForms[row.dataType] ||= { fromDate: day, toDate: day };
    }
  }

  isManual(row: WarehouseRow): boolean {
    return (this.selectedSources[row.dataType] || '').toLowerCase() === 'manual';
  }

  isBroker(row: WarehouseRow): boolean {
    return !this.isStockList(row) && (this.selectedSources[row.dataType] || '').toLowerCase() === 'broker';
  }

  requiresDate(row: WarehouseRow): boolean {
    return !this.isManual(row) && row.dataType.toLowerCase() !== 'stock list' && !this.nseSnapshotNote(row);
  }

  /** NSE Option Chain and FII/DII take no dates: what NSE serves instead (Task 4). */
  nseSnapshotNote(row: WarehouseRow): string {
    if ((this.selectedSources[row.dataType] || '').toUpperCase() !== 'NSE') return '';
    const t = row.dataType.toLowerCase();
    if (t.includes('option')) return 'Current snapshot (NIFTY only)';
    if (t.includes('fii') || t.includes('dii')) return 'Latest day NSE has published';
    return '';
  }

  isActivityRunning(): boolean {
    return this.activeActivity?.status === 'running' || this.isDhanBackfillRunning();
  }

  /** Last result of each Broker fetch row, from GET /data (data_fetch_logs), by data type. */
  lastRuns: Record<string, any> = {};

  /** Screen label for an activity status (Task 1, BF-5). */
  statusLabel(status: any): string {
    const s = String(status || '').toLowerCase();
    switch (s) {
      case 'completed': return 'Completed';
      case 'completed_partial': case 'completed_with_issues': case 'partially_completed': return 'Partial';
      case 'no_data': return 'No data';
      case 'failed': return 'Failed';
      case 'running': return 'Running';
      case 'queued': return 'Queued';
      case 'stopped': case 'cancelled': return 'Stopped';
      default: return 'Ready';
    }
  }

  /** The row's own latest result: the activity just run, else the stored last run. */
  rowResult(row: WarehouseRow): any {
    const a = this.activeActivity;
    if (a?.dataType === row.dataType && a?.status && a.status !== 'idle') {
      const st = String(a.status).toLowerCase();
      const finished = st !== 'running' && st !== 'queued';
      return {
        status: st, source: a.source || '', finished,
        rowsSaved: Number(a.rowsSaved ?? a.rowsImported ?? 0) || 0,
        reason: a.reason || (finished ? a.message : ''),
        lastRunAt: finished ? (a.completedAt || '') : ''
      };
    }
    const r = this.lastRuns?.[row.dataType];
    if (!r) return null;
    return { status: String(r.status || '').toLowerCase(), source: r.source || '', finished: true,
             rowsSaved: Number(r.rowsSaved || 0) || 0, reason: r.reason || '', lastRunAt: String(r.lastRunAt || '').slice(0, 19) };
  }

  rowStatus(row: WarehouseRow): string {
    return this.statusLabel(this.rowResult(row)?.status);
  }

  rowStatusClass(row: WarehouseRow): string {
    return this.rowStatus(row).toLowerCase().replace(' ', '-');
  }

  fetchData(row: WarehouseRow) {
    const form = this.dateForms[row.dataType];
    if (this.isBroker(row) && !this.isStockList(row) && !this.selectedBrokers[row.dataType]) {
      alert('Please connect and verify a broker first, then select it here.');
      return;
    }
    const source = this.selectedSources[row.dataType];
    if (this.isStockList(row)) {
      this.refreshDhanInstruments();
      return;
    }
    this.beginActivity({
      activityName: `Fetch ${row.dataType}`,
      dataType: row.dataType,
      source,
      message: `Fetching ${row.dataType} from ${source}. Saving records to the database when the fetch completes.`
    });
    this.startFetchProgressPolling();
    this.api.post<any>('/data/activity/fetch', {
      dataType: row.dataType,
      source,
      brokerCredentialId: this.isStockList(row) ? null : this.selectedBrokers[row.dataType],
      fromDate: form.fromDate,
      toDate: form.toDate
    }).subscribe({
      next: r => {
        if (r?.success === false) {
          this.endFetchProgress();
          this.activeActivity = {
            ...this.activeActivity,
            status: 'failed',
            message: this.errorMessage({ error: r }, 'Fetch could not be started.'),
            errorCode: r.errorCode || '',
            details: r.data || {}
          };
          return;
        }
        const data = r.data || {};
        this.activeActivity = this.normalizeActivity(data, {
          status: data.status || 'completed',
          activityName: `Fetch ${row.dataType}`,
          dataType: row.dataType,
          source,
          message: data.message || r.message || `${row.dataType} fetch completed and database save finished.`,
          details: {
            steps: data.steps || [],
            fetchedDates: data.fetchedDates || data.details || [],
            skippedDates: data.skippedDates || [],
            errorCode: data.errorCode || '',
            duration: data.duration || '',
            ...data
          }
        });
        this.endFetchProgress();
        // Broker candles run as the Dhan backfill job, in the background. Follow that job, so the
        // screen shows its progress and releases itself when it ends (Task 2).
        if (data.async === true) {
          this.loadDhanBackfillJob();
          return;
        }
        if (this.activeActivity?.status && this.activeActivity.status !== 'running') {
          this.lastRuns = { ...this.lastRuns, [row.dataType]: {
            source, status: this.activeActivity.status, rowsSaved: this.activeActivity.rowsSaved ?? this.activeActivity.rowsImported ?? 0,
            reason: this.activeActivity.reason || this.activeActivity.message || '', lastRunAt: this.activeActivity.completedAt || '' } };
        }
        this.loadCleanupSummary();
        this.loadStockPreview();
        this.loadSmStats();
        this.loadDashboardStats();
      },
      error: e => {
        this.endFetchProgress();
        this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Fetch could not be started.') };
      }
    });
  }

  loadActiveBrokers() {
    this.api.get<any>('/broker/active').subscribe({
      next: r => {
        this.activeBrokers = r.data || [];
        this.activeDhanBrokers = this.activeBrokers.filter(broker =>
          String(broker.broker_name || '').toLowerCase() === 'dhan'
        );
        for (const row of this.rows) {
          this.selectedBrokers[row.dataType] ||= this.activeBrokers[0]?.id || null;
        }
        if (!this.activeDhanBrokers.some(broker => broker.id === this.dhanBackfill.brokerCredentialId)) {
          this.dhanBackfill.brokerCredentialId = this.activeDhanBrokers[0]?.id || null;
        }
      }
    });
  }

  manualUpload(row: WarehouseRow, event: Event) {
    const input = event.target as HTMLInputElement;
    const files = Array.from(input.files || []);
    if (!files.length) return;
    if (files.length > 300) {
      alert('Maximum 300 files can be uploaded at a time.');
      input.value = '';
      return;
    }
    const large = files.find(file => file.size > 2 * 1024 * 1024);
    if (large) {
      alert(`${large.name} is ${(large.size / (1024 * 1024)).toFixed(1)} MB. Each file must be 2 MB or smaller; split it, or upload fewer days per file.`);
      input.value = '';
      return;
    }

    const fd = new FormData();
    fd.append('dataType', row.dataType);
    fd.append('source', 'Manual');
    files.forEach(file => fd.append('files', file));
    this.beginActivity({
      activityName: `Upload ${row.dataType}`,
      dataType: row.dataType,
      source: 'Manual',
      message: `Uploading ${files.length} file(s) and saving parsed records to the database.`
    });
    this.api.upload<any>('/data/activity/manual-upload', fd).subscribe({
      next: r => {
        if (r?.success === false) {
          this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage({ error: r }, 'Upload could not be started.') };
          return;
        }
        this.activeActivity = this.normalizeActivity(r.data, {
          status: 'completed',
          activityName: `Upload ${row.dataType}`,
          dataType: row.dataType,
          source: 'Manual',
          message: `${row.dataType} upload completed and database save finished.`
        });
        input.value = '';
        this.loadCleanupSummary();
        this.loadStockPreview();
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Upload could not be started.') }
    });
  }

  downloadBackendTable(table: BackendTable) {
    this.http.get(`${environment.apiUrl}/data/backend-tables/${table.key}/download`, {
      responseType: 'blob',
      observe: 'response'
    }).subscribe({
      next: response => {
        let filename = `${table.tableName}_download.csv`;
        const contentDisp = response.headers.get('Content-Disposition');
        const match = contentDisp?.match(/filename="?([^"]+)"?/);
        if (match?.[1]) filename = match[1];
        const blob = response.body!;
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        URL.revokeObjectURL(url);
        document.body.removeChild(a);
      },
      error: e => alert(this.errorMessage(e, 'Table download could not be completed.'))
    });
  }

  uploadBackendTable(table: BackendTable, event: Event) {
    const input = event.target as HTMLInputElement;
    const files = Array.from(input.files || []);
    if (!files.length) return;
    const fd = new FormData();
    files.forEach(file => fd.append('files', file));
    this.beginActivity({
      activityName: `Upload ${table.label}`,
      dataType: table.label,
      tableName: table.tableName,
      source: 'Backend Table Upload',
      message: `Uploading ${files.length} file(s) and saving rows into ${table.tableName}.`
    });
    this.api.upload<any>(`/data/backend-tables/${table.key}/upload`, fd).subscribe({
      next: r => {
        if (r?.success === false) {
          this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage({ error: r }, 'Backend table upload could not be started.') };
          return;
        }
        this.activeActivity = this.normalizeActivity(r.data, {
          status: 'completed',
          activityName: `Upload ${table.label}`,
          dataType: table.label,
          tableName: table.tableName,
          source: 'Backend Table Upload',
          message: `${table.tableName} upload completed and database save finished.`
        });
        input.value = '';
        this.loadCleanupSummary();
        this.loadStockPreview();
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Backend table upload could not be started.') }
    });
  }

  cleanBackendTable(table: BackendTable) {
    const ok = confirm(`Clean/Delete all records from ${table.tableName}?\n\nThis removes table data and cannot be undone unless you restore from backup.`);
    if (!ok) return;
    this.beginActivity({
      activityName: `Clean ${table.label}`,
      dataType: table.label,
      tableName: table.tableName,
      source: 'Backend Table Clean',
      message: `Removing records from ${table.tableName}.`
    });
    this.api.post<any>(`/data/backend-tables/${table.key}/clean`, {}).subscribe({
      next: r => {
        this.activeActivity = this.normalizeActivity(r.data, {
          status: 'completed',
          activityName: `Clean ${table.label}`,
          dataType: table.label,
          tableName: table.tableName,
          source: 'Backend Table Clean',
          message: `${table.tableName} cleaned successfully.`
        });
        this.loadCleanupSummary();
        this.loadStockPreview();
        this.loadBackendTables();
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Backend table could not be cleaned.') }
    });
  }

  loadBackendTables() {
    this.api.get<any>('/data/backend-tables').subscribe({
      next: r => {
        this.backendTables = r.data || this.defaultBackendTables();
        if (this.backendTablePage > this.backendTableTotalPages()) {
          this.backendTablePage = this.backendTableTotalPages();
        }
      },
      error: () => this.backendTables = this.defaultBackendTables()
    });
  }

  loadStockPreview() {
    this.stockPreviewError = '';
    this.smLoading = true;
    const params: any = {
      search: this.stockPreviewSearch || '',
      limit: this.stockPreviewLimit,
      page: this.stockPreviewPage
    };
    if (this.smFilterSource) params.source = this.smFilterSource;
    if (this.smFilterStatus) params.status = this.smFilterStatus;
    if (this.smFilterExchange) params.exchange = this.smFilterExchange;
    if (this.smFilterActionType) params.actionType = this.smFilterActionType;
    if (this.smFilterDateFrom) params.dateFrom = this.smFilterDateFrom;
    if (this.smFilterDateTo) params.dateTo = this.smFilterDateTo;
    this.api.get<any>('/data/stock-master/preview', params).subscribe({
      next: r => {
        this.stockPreview = r.data?.rows || [];
        this.stockPreviewTotal = r.data?.totalRows || 0;
        this.smLoading = false;
      },
      error: () => {
        this.stockPreview = [];
        this.stockPreviewTotal = 0;
        this.stockPreviewError = 'Unable to load Stock Master Preview. Please refresh again or check database connection.';
        this.smLoading = false;
      }
    });
  }

  loadSmStats() {
    this.api.get<any>('/data/stock-master/stats').subscribe({
      next: r => this.smStats = r.data || null,
      error: () => this.smStats = null
    });
  }

  loadSmLogs() {
    this.api.get<any>('/data/stock-master/logs', { limit: 20 }).subscribe({
      next: r => this.smLogs = r.data || [],
      error: () => this.smLogs = []
    });
  }

  hasSmFilters(): boolean {
    return !!(this.smFilterSource || this.smFilterStatus || this.smFilterExchange || this.smFilterActionType || this.smFilterDateFrom || this.smFilterDateTo);
  }

  clearSmFilters() {
    this.smFilterSource = '';
    this.smFilterStatus = '';
    this.smFilterExchange = '';
    this.smFilterActionType = '';
    this.smFilterDateFrom = '';
    this.smFilterDateTo = '';
    this.stockPreviewSearch = '';
    this.stockPreviewPage = 0;
    this.loadStockPreview();
  }

  smStatusBadge(status: string): string {
    if (!status) return 'badge-slate';
    const s = status.toLowerCase();
    if (['active','imported','completed'].includes(s)) return 'badge-green';
    if (['processing','pending'].includes(s)) return 'badge-yellow';
    if (['failed','invalid','invalid format','error'].includes(s)) return 'badge-red';
    if (['duplicate','skipped'].includes(s)) return 'badge-orange';
    if (['partially imported','partial'].includes(s)) return 'badge-blue';
    return 'badge-slate';
  }

  smLogStatusBadge(status: string): string {
    if (!status) return 'badge-slate';
    const s = status.toLowerCase();
    if (['completed','success'].includes(s)) return 'badge-green';
    if (['running','processing'].includes(s)) return 'badge-yellow';
    if (['failed','error'].includes(s)) return 'badge-red';
    return 'badge-slate';
  }

  fetchStockMasterAction() {
    const stockListRow = this.rows.find(r => r.dataType.toLowerCase() === 'stock list');
    if (stockListRow) {
      this.refreshDhanInstruments();
    } else {
      this.smErrorMsg = 'No Stock List data type configured. Please use the Dhan backfill section to fetch stock list.';
    }
  }

  uploadStockMasterFile(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    const ext = file.name.split('.').pop()?.toLowerCase() || '';
    if (!['csv', 'xlsx', 'json'].includes(ext)) {
      this.smErrorMsg = 'Invalid file type. Please upload CSV, XLSX, or JSON file.';
      input.value = '';
      return;
    }
    if (file.size > 2 * 1024 * 1024) {
      this.smErrorMsg = 'File size exceeds 2 MB limit. Please upload a smaller file.';
      input.value = '';
      return;
    }
    const fd = new FormData();
    fd.append('dataType', 'Stock List');
    fd.append('source', 'Manual');
    fd.append('files', file);
    this.smErrorMsg = '';
    this.smSuccessMsg = '';
    this.beginActivity({
      activityName: 'Upload Stock Master',
      dataType: 'Stock List',
      source: 'Manual',
      message: `Uploading ${file.name} and saving stock master records.`
    });
    this.api.upload<any>('/data/activity/manual-upload', fd).subscribe({
      next: r => {
        if (r?.success === false) {
          this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage({ error: r }, 'Upload failed.') };
          this.smErrorMsg = r.message || 'Upload failed.';
          return;
        }
        this.activeActivity = this.normalizeActivity(r.data, {
          status: 'completed', activityName: 'Upload Stock Master', dataType: 'Stock List', source: 'Manual',
          message: 'Stock master upload completed.'
        });
        const data = r.data || {};
        this.smSuccessMsg = `Imported: ${data.rowsImported || 0}\nFailed: ${data.filesFailed || 0}\nFiles: ${data.fileCount || 1}`;
        this.loadStockPreview();
        this.loadSmStats();
        this.loadCleanupSummary();
        input.value = '';
      },
      error: e => {
        this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Upload failed.') };
        this.smErrorMsg = this.errorMessage(e, 'Stock master file could not be uploaded.');
        input.value = '';
      }
    });
  }

  downloadStockMasterSample() {
    const csv = 'symbol,company_name,exchange,isin,series,sector,industry\nRELIANCE,Reliance Industries Limited,NSE,INE002A01018,EQ,Energy,Oil Gas & Consumable Fuels\nTCS,Tata Consultancy Services Limited,NSE,INE467B01029,EQ,Information Technology,IT Services\n';
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = 'stock_master_sample_format.csv';
    document.body.appendChild(a); a.click();
    URL.revokeObjectURL(url); document.body.removeChild(a);
  }

  downloadStockMasterPreview() {
    if (!this.stockPreview.length) return;
    const headers = ['Date & Time','Symbol','Company Name','Exchange','ISIN','Sector','Industry','Series','Source','Action Type','Status','Remarks'];
    const rows = this.stockPreview.map(r => [
      r.dateTime || '', r.symbol || '', r.companyName || '', r.exchange || '', r.isin || '',
      r.sector || '', r.industry || '', r.series || '', r.source || '', r.actionType || '',
      r.status || '', r.remarks || ''
    ]);
    const csv = [headers.join(','), ...rows.map(r => r.map(v => `"${String(v).replace(/"/g, '""')}"`).join(','))].join('\n');
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = 'stock_master_preview.csv';
    document.body.appendChild(a); a.click();
    URL.revokeObjectURL(url); document.body.removeChild(a);
  }

  enabledDhanDataTypes() {
    return this.dhanBackfillDataTypes.filter(dt => dt.enabled);
  }

  /** True when Type of Data already decides the candle mode, so Mode cannot contradict it. */
  isModePinned() {
    return !!this.dhanDataTypeModes[this.dhanBackfillDataType];
  }

  loadCleanupSummary() {
    this.api.get<any>('/data/cleanup/summary').subscribe({
      next: r => this.cleanupSummary = r.data || {},
      error: () => this.cleanupSummary = {}
    });
  }

  cleanupDuplicates() {
    if (!confirm('Clean duplicate Stock Master records now?')) return;
    this.api.post<any>('/data/cleanup/stock-master-duplicates', {}).subscribe({
      next: r => {
        this.cleanupSummary = r.data?.summary || this.cleanupSummary;
        this.loadStockPreview();
        alert(r.message || 'Cleanup completed.');
      },
      error: e => alert(e.error?.message || 'Cleanup could not be completed.')
    });
  }

  createDatabaseBackup() {
    this.api.post<any>('/data/database/backup', {}).subscribe({
      next: r => {
        this.backupResult = r.data || null;
        this.loadCleanupSummary();
        alert(r.message || 'Backup completed.');
      },
      error: e => alert(e.error?.message || 'Backup could not be created.')
    });
  }

  uploadDatabaseBackup(event: Event) {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    const fd = new FormData();
    fd.append('file', file);
    this.api.upload<any>('/data/database/backup/upload', fd).subscribe({
      next: r => {
        alert(r.message || 'Backup file uploaded.');
        input.value = '';
        this.loadCleanupSummary();
      },
      error: e => alert(e.error?.message || 'Backup file could not be uploaded.')
    });
  }

  removalStatus: any = null;
  private removalTimer: any = null;

  removeDatabaseData() {
    if (this.databaseConfirmation !== 'REMOVE DATABASE') {
      alert('Type REMOVE DATABASE to confirm.');
      return;
    }
    if (!confirm('This takes a backup first, then clears application data. Continue?')) return;
    this.api.post<any>('/data/database/remove', { confirmation: this.databaseConfirmation }).subscribe({
      next: () => {
        this.databaseConfirmation = '';
        this.removalStatus = { status: 'running', phase: 'Starting', percent: 0,
                               message: 'Starting — a backup is taken before anything is removed.' };
        this.pollRemovalStatus();
      },
      error: e => alert(e.error?.message || 'The database data could not be removed.')
    });
  }

  /** Removal runs in the background, so the screen polls until it finishes. */
  private pollRemovalStatus(): void {
    this.stopRemovalPolling();
    this.removalTimer = setInterval(() => {
      this.api.get<any>('/data/database/remove/status').subscribe({
        next: r => {
          const st = r.data || {};
          this.removalStatus = st;
          if (st.status === 'completed' || st.status === 'failed') {
            this.stopRemovalPolling();
            if (st.status === 'completed') {
              this.backupResult = st.backup || null;
              this.loadCleanupSummary();
              this.loadStockPreview();
            }
            alert(st.message || 'Database removal finished.');
          }
        },
        error: () => this.stopRemovalPolling()
      });
    }, 1000);
  }

  private stopRemovalPolling(): void {
    if (this.removalTimer) { clearInterval(this.removalTimer); this.removalTimer = null; }
  }

  stopActivity() {
    this.api.post<any>('/data/activity/stop', {}).subscribe({
      next: r => {
        this.stopDhanBackfillPolling();
        this.stopDhanInstrumentPolling();
        this.dhanBackfillJob = { ...this.dhanBackfillJob, status: 'stopped', message: r.data?.message || 'Activity stopped by user.' };
        this.activeActivity = r.data || { status: 'stopped' };
      },
      error: () => {
        this.stopDhanBackfillPolling();
        this.stopDhanInstrumentPolling();
        this.dhanBackfillJob = { ...this.dhanBackfillJob, status: 'stopped' };
        this.activeActivity = { ...this.activeActivity, status: 'stopped', message: 'Activity stopped locally.' };
      }
    });
  }

  /**
   * Close the dialog. The result is kept (strip for an hour, Fetch Status after that) rather than
   * wiped to idle, which used to throw away the only record of what the fetch had done.
   */
  clearActivity() {
    if (!this.isActivityRunning()) {
      this.stopDhanBackfillPolling();
      this.stopDhanInstrumentPolling();
    }
    // Kept aside, not on activeActivity: the screen's one-line notices ("nothing to resume",
    // "no skipped stocks") are shown by spreading activeActivity, and a closed dialog's
    // showModal:false carried into them would have hidden every one.
    if (String(this.activeActivity?.status || 'idle') !== 'idle') {
      this.lastActivity = { ...this.activeActivity, showModal: false };
    }
    this.activeActivity = { status: 'idle' };
  }

  /** The last activity whose dialog was closed - still listed in the strip and Fetch Status. */
  lastActivity: any = null;

  /** Hide the dialog while the work carries on; polling is untouched. */
  minimizeActivity() {
    this.activeActivity = { ...this.activeActivity, showModal: false };
  }

  /**
   * Rows actually written by the run now on screen.
   *
   * <p>Every path reports it under a different key - the fetch engine as totalRows, the broker and
   * stock-list paths as rowsImported on the activity - so all of them are checked rather than
   * trusting one. Returns 0 when nothing reported a count, which is the honest answer: the dialog
   * then says "0 rows saved" instead of implying success from a green "Completed" badge.
   */
  /** Green when rows were saved; red only when the run failed or found nothing; plain when already up to date. */
  rowsSavedColor(n: number, status: string | undefined): string {
    if (n > 0) return 'var(--tx-34d399, #34d399)';
    const st = String(status || '').toLowerCase();
    return st === 'completed' ? 'var(--text-muted)' : 'var(--tx-f87171, #f87171)';
  }

  rowsSaved(): number {
    const a = this.activeActivity;
    const d = a?.details;
    const n = a?.rowsImported ?? d?.totalRows ?? d?.rowsImported ?? d?.imported ?? 0;
    return Number(n) || 0;
  }

  getSkippedDates(): any[] {
    const details = this.activeActivity?.details;
    return details?.skippedDates || details?.skipped_dates || [];
  }

  getFetchedDates(): any[] {
    const details = this.activeActivity?.details;
    return details?.details || [];
  }

  refreshDhanInstruments() {
    this.beginActivity({
      activityName: 'Fetch Public Dhan Stock List',
      dataType: 'Stock List',
      source: 'Dhan Public',
      targetTable: 'dhan_instruments / broker_instruments / stock_master',
      currentStep: 'Starting',
      processedRows: 0,
      totalRows: 100,
      message: 'Fetching Dhan public instrument master and saving stock list rows to the database.'
    });
    this.startDhanInstrumentPolling();
    this.api.post<any>('/data/dhan/instruments/refresh', {}).subscribe({
      next: r => {
        this.activeActivity = this.normalizeActivity(r.data, {
          status: r.data?.status || 'running',
          activityName: 'Fetch Public Dhan Stock List',
          dataType: 'Stock List',
          source: 'Dhan Public',
          targetTable: 'dhan_instruments / broker_instruments / stock_master',
          message: r.message || 'Public Dhan stock list refresh completed.'
        });
        if (String(this.activeActivity.status || '').toLowerCase() === 'running') {
          this.startDhanInstrumentPolling();
        } else {
          this.stopDhanInstrumentPolling();
          this.loadCleanupSummary();
          this.loadStockPreview();
          this.loadSmStats();
        }
      },
      error: e => {
        this.stopDhanInstrumentPolling();
        this.activeActivity = { ...this.activeActivity, status: 'failed', message: e.error?.message || 'Public Dhan stock list refresh could not be started.' };
      }
    });
  }

  loadDhanInstrumentRefreshStatus() {
    this.api.get<any>('/data/dhan/instruments/refresh/status').subscribe({
      next: r => {
        const status = r.data || { status: 'idle' };
        if (status.status && status.status !== 'idle') {
          this.activeActivity = this.normalizeActivity(status, {
            activityName: 'Fetch Public Dhan Stock List',
            dataType: 'Stock List',
            source: 'Dhan Public',
            targetTable: 'dhan_instruments / broker_instruments / stock_master',
            message: status.message || 'Fetching Dhan public instrument master.'
          });
        }
        if (['completed', 'failed', 'stopped'].includes(String(status.status || '').toLowerCase())) {
          this.stopDhanInstrumentPolling();
          this.loadCleanupSummary();
          this.loadStockPreview();
          this.loadSmStats();
        }
      },
      error: e => {
        this.stopDhanInstrumentPolling();
        this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Could not read Dhan Stock List fetch progress.') };
      }
    });
  }

  startDhanBackfill(continueOnMissingData = false, override: any = null) {
    if (!this.dhanBackfill.brokerCredentialId) {
      // showModal was false here, so pressing Fetch with no usable broker did nothing at all:
      // no request, no message, no spinner - the screen simply sat there. The cause is almost
      // always an expired Dhan access token, because /broker/active only lists connections with
      // is_verified=1, so an expired one disappears from the dropdown entirely and this guard
      // fires with nothing on screen to explain why.
      this.activeActivity = {
        status: 'failed',
        showModal: true,
        activityName: this.DHAN_BACKFILL_ACTIVITY,
        dataType: 'Dhan Historical Candles',
        source: 'DHAN',
        targetTable: 'broker_market_candles',
        message: 'No verified Dhan connection is available, so nothing was fetched. '
               + 'A Dhan access token lasts about a day and yours has most likely expired - '
               + 'saving the same client ID and API key again will not renew it. '
               + 'Open Broker Connect, use Generate Token with your PIN and TOTP, then Verify. '
               + 'The Stock List is public and does not need this; candle backfill does.'
      };
      return;
    }
    this.dhanContinuePromptedFor = null;
    this.beginActivity({
      activityName: this.DHAN_BACKFILL_ACTIVITY,
      dataType: 'Dhan Historical Candles',
      source: 'DHAN',
      targetTable: 'broker_market_candles',
      message: 'Starting Dhan historical candle backfill and preparing progress tracking.'
    });
    this.api.post<any>('/data/dhan/historical-backfill', {
      ...this.dhanBackfill,
      dataType: this.dhanBackfillDataType,
      continueOnMissingData: true,
      // A caller fetching a fixed selection (the Nifty 500 history) overrides the form here
      // rather than writing into it, so the backfill form keeps what the user set.
      ...(override || {})
    }).subscribe({
      next: r => {
        this.activeActivity = {
          ...this.activeActivity,
          status: 'running',
          activityName: 'Dhan historical OHLCV backfill',
          dataType: 'Dhan Historical Candles',
          source: 'DHAN',
          message: r.data?.message || 'Dhan historical backfill started.'
        };
        this.loadDhanBackfillJob();
      },
      // Deliberately NOT spreading the previous activity. Doing so left the last completed
      // run's totals on screen beside a 0% failure - the modal read "Saved 36,501, No data
      // 4,251, Failed 16" under "Status: Failed", which looks like a run that lost its data
      // rather than one that never started.
      error: e => this.activeActivity = {
        status: 'failed',
        showModal: true,
        activityName: this.DHAN_BACKFILL_ACTIVITY,
        dataType: 'Dhan Historical Candles',
        source: 'DHAN',
        targetTable: 'broker_market_candles',
        message: this.errorMessage(e, 'Dhan historical backfill could not be started.')
      }
    });
  }

  loadDhanBackfillJob() {
    this.api.get<any>('/data/dhan/historical-backfill/latest').subscribe({
      next: r => {
        const wasRunning = this.isDhanBackfillRunning();
        this.dhanBackfillJob = r.data || { status: 'idle' };
        // The coverage panel was loaded once, on opening the screen, so a Nifty 500 fetch that
        // finished while you watched still read "0 of 500" until the page was reloaded. Read it
        // again the moment a run ends.
        if (wasRunning && !this.isDhanBackfillRunning()) this.loadNifty500Coverage();
        // Refreshes the batch rows and re-decides polling once they arrive.
        this.loadDhanBatches();
        this.syncDhanBackfillPolling();
        if (this.isDhanBackfillRunning()) {
          this.activeActivity = {
            status: this.dhanBackfillJob.status,
            showModal: this.activeActivity?.showModal !== false,
            activityName: 'Dhan historical OHLCV backfill',
            dataType: 'Dhan Historical Candles',
            source: 'DHAN',
            startedAt: this.dhanBackfillJob.createdAt || this.activeActivity?.startedAt,
            startedAtMs: this.activeActivity?.startedAtMs,
            completedAt: this.dhanBackfillJob.completedAt || this.activeActivity?.completedAt,
            rowsImported: this.dhanBackfillJob.importedCandles || 0,
            targetTable: 'broker_market_candles / market_data',
            message: this.dhanBackfillJob.message || 'Dhan historical backfill is running.',
            details: this.dhanBackfillJob
          };
        } else {
          if (this.dhanBackfillJob?.status && this.dhanBackfillJob.status !== 'idle') {
            this.activeActivity = {
              status: this.dhanBackfillJob.status,
              showModal: false,
              activityName: 'Dhan historical OHLCV backfill',
              dataType: 'Dhan Historical Candles',
              source: 'DHAN',
              startedAt: this.dhanBackfillJob.createdAt || this.activeActivity?.startedAt,
              completedAt: this.dhanBackfillJob.completedAt || this.activeActivity?.completedAt || new Date().toLocaleString('en-IN'),
              // From the job record, so reopening this screen days later does not count the old
              // job as "just finished". 0 = unknown, treated as long ago.
              finishedAtMs: this.parseIstMs(this.dhanBackfillJob.completedAt)
                         ?? this.parseIstMs(this.dhanBackfillJob.updatedAt) ?? 0,
              rowsImported: this.dhanBackfillJob.importedCandles || 0,
              targetTable: 'broker_market_candles / market_data',
              message: this.dhanBackfillJob.message || 'Dhan historical backfill finished.',
              details: this.dhanBackfillJob
            };
          }
        }
      }
    });
  }

  promptContinueDhanBackfill() {
    this.loadDhanBackfillJob();
  }

  stopDhanBackfill() {
    this.api.post<any>('/data/dhan/historical-backfill/stop', {}).subscribe({
      next: r => {
        this.dhanBackfillJob = r.data || this.dhanBackfillJob;
        this.stopDhanBackfillPolling();
        this.activeActivity = { ...this.activeActivity, status: 'stopped', message: 'Dhan historical backfill stopped by user.' };
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: e.error?.message || 'Dhan historical backfill stop could not be requested.' }
    });
  }

  /**
   * Release a backfill request that can no longer be started.
   *
   * Stop needs a live job. This does not - it also clears the server-side activity flag, which
   * is what refuses a new fetch with "Finish or stop the current activity" long after the job
   * itself is gone. Deletes no history.
   */
  cleanDhanBackfill() {
    if (!confirm('Remove the existing fetch request? This releases a backfill that will not start. No history is deleted - job records, error logs and skipped symbols are kept.')) return;
    this.api.post<any>('/data/dhan/historical-backfill/clean', {}).subscribe({
      next: r => {
        this.stopDhanBackfillPolling();
        this.dhanBackfillJob = r.data?.latestJob || this.dhanBackfillJob;
        this.activeActivity = {
          status: 'idle',
          activityName: 'Dhan historical OHLCV backfill',
          dataType: 'Dhan Historical Candles',
          source: 'DHAN',
          message: r.message || 'Backfill request cleared. You can start a new fetch now.'
        };
        this.loadDhanBackfillJob();
      },
      error: e => this.activeActivity = {
        status: 'failed',
        message: e.error?.message || 'The backfill request could not be cleared.'
      }
    });
  }

  overrideFor(symbol: string): any {
    const key = (symbol || '').trim().toUpperCase();
    return this.symbolOverrides.find(o => (o.originalSymbol || '').trim().toUpperCase() === key) || null;
  }

  loadSymbolOverrides(): void {
    this.api.get<any>('/data/dhan/historical-backfill/symbol-overrides').subscribe({
      next: r => { this.symbolOverrides = r.data || []; },
      error: () => { this.symbolOverrides = []; }
    });
  }

  /** One stock at a time. The server works out whether the text is a name, an ISIN, or an ID. */
  saveCorrection(symbol: string): void {
    const typed = (this.correctionInput[symbol] || '').trim();
    if (!typed) return;
    this.postCorrections([{ originalSymbol: symbol, correctedSymbol: typed }]);
  }

  private postCorrections(entries: any[]): void {
    this.overrideSaving = true;
    this.api.post<any>('/data/dhan/historical-backfill/symbol-overrides', entries).subscribe({
      next: r => {
        this.overrideSaving = false;
        const d = r.data || {};
        this.overrideOk = (d.unresolved || 0) === 0;
        this.overrideMessage = d.message || 'Corrections saved.';
        for (const e of entries) delete this.correctionInput[e.originalSymbol];
        this.loadSymbolOverrides();
      },
      error: e => {
        this.overrideSaving = false;
        this.overrideOk = false;
        this.overrideMessage = this.errorMessage(e, 'The correction could not be saved.');
      }
    });
  }

  /** Plain symbol,from,to,status,reason list - editable in Notepad, re-uploadable as-is. */
  downloadMissingData(): void {
    this.http.get(`${environment.apiUrl}/data/dhan/historical-backfill/missing-data/download`, {
      responseType: 'blob', observe: 'response'
    }).subscribe({
      next: response => {
        let filename = 'missing-data.csv';
        const match = response.headers.get('Content-Disposition')?.match(/filename="?([^"]+)"?/);
        if (match?.[1]) filename = match[1];
        const url = URL.createObjectURL(response.body!);
        const a = document.createElement('a');
        a.href = url; a.download = filename;
        document.body.appendChild(a); a.click();
        URL.revokeObjectURL(url); document.body.removeChild(a);
        this.overrideOk = true;
        this.overrideMessage = 'Downloaded. Edit if you like, then use "Upload & Fetch" to pull those stocks and dates.';
      },
      error: e => {
        this.overrideOk = false;
        this.overrideMessage = this.errorMessage(e, 'Could not download the missing-data list.');
      }
    });
  }

  /** Fetch exactly the stocks and dates in an uploaded list. */
  uploadAndFetch(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    const form = new FormData();
    form.append('file', file);
    this.overrideOk = true;
    this.overrideMessage = `Reading ${file.name}...`;
    this.http.post<any>(`${environment.apiUrl}/data/dhan/historical-backfill/fetch-from-file`, form).subscribe({
      next: r => {
        const d = r.data || {};
        this.overrideOk = true;
        this.overrideMessage = `Fetching ${d.symbols_requested ?? 0} stock(s), ${d.from_date} to ${d.to_date}.`
          + (d.lines_ignored ? ` ${d.lines_ignored} line(s) ignored.` : '');
        this.loadDhanBackfillJob();
      },
      error: e => {
        this.overrideOk = false;
        this.overrideMessage = this.errorMessage(e, 'Could not start the fetch from that file.');
      }
    });
    input.value = '';
  }

  downloadSkippedStocks(): void {
    this.http.get(`${environment.apiUrl}/data/dhan/historical-backfill/skipped-symbols/download`, {
      responseType: 'blob',
      observe: 'response'
    }).subscribe({
      next: response => {
        let filename = 'skipped-stocks.csv';
        const match = response.headers.get('Content-Disposition')?.match(/filename="?([^"]+)"?/);
        if (match?.[1]) filename = match[1];
        const url = URL.createObjectURL(response.body!);
        const a = document.createElement('a');
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        URL.revokeObjectURL(url);
        document.body.removeChild(a);
        this.overrideOk = true;
        this.overrideMessage = 'Downloaded. Fill in the "Corrected Symbol", "Corrected ISIN", or "Corrected Security ID" column, then use Upload Corrections.';
      },
      error: e => {
        this.overrideOk = false;
        this.overrideMessage = this.errorMessage(e, 'The skipped stock list could not be downloaded.');
      }
    });
  }

  uploadCorrections(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    const form = new FormData();
    form.append('file', file);
    this.overrideSaving = true;
    this.http.post<any>(`${environment.apiUrl}/data/dhan/historical-backfill/symbol-overrides/upload`, form).subscribe({
      next: r => {
        this.overrideSaving = false;
        const d = r.data || {};
        this.overrideOk = (d.unresolved || 0) === 0;
        this.overrideMessage = d.message || 'Corrections uploaded.';
        this.loadSymbolOverrides();
        input.value = '';
      },
      error: e => {
        this.overrideSaving = false;
        this.overrideOk = false;
        this.overrideMessage = this.errorMessage(e, 'That file could not be read. Use the CSV from Download List.');
        input.value = '';
      }
    });
  }

  downloadDhanBackfillErrorLog() {
    this.http.get(`${environment.apiUrl}/data/dhan/historical-backfill/errors/download`, {
      responseType: 'blob',
      observe: 'response'
    }).subscribe({
      next: response => {
        let filename = 'Dhan_Historical_Error_Log.csv';
        const contentDisp = response.headers.get('Content-Disposition');
        const match = contentDisp?.match(/filename="?([^"]+)"?/);
        if (match?.[1]) filename = match[1];
        const blob = response.body!;
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        URL.revokeObjectURL(url);
        document.body.removeChild(a);
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Dhan historical error log could not be downloaded.') }
    });
  }

  retryFailedDhanBackfill() {
    this.beginActivity({
      activityName: 'Retry failed Dhan historical symbols',
      dataType: 'Dhan Historical Candles',
      source: 'DHAN',
      targetTable: 'broker_market_candles',
      message: 'Starting retry for failed and skipped Dhan historical symbols.'
    });
    this.api.post<any>('/data/dhan/historical-backfill/retry-failed', {}).subscribe({
      next: r => {
        this.activeActivity = {
          ...this.activeActivity,
          status: 'running',
          message: r.data?.message || 'Retry for failed and skipped Dhan symbols started.'
        };
        this.loadDhanBackfillJob();
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Retry failed Dhan symbols could not be started.') }
    });
  }

  /** The whole-job run. Stop Backfill acts on this, so it stays job-scoped. */
  isDhanBackfillRunning(): boolean {
    return ['queued', 'running'].includes((this.dhanBackfillJob?.status || '').toLowerCase());
  }

  /** A single month started from "Retry This Batch" / "Run This Month". */
  isDhanBatchRunning(): boolean {
    return this.dhanBatches.some(
      b => ['queued', 'running'].includes(String(b?.status || '').toLowerCase()));
  }

  /**
   * Anything at all is fetching, whether that is the whole job or one retried month.
   *
   * Retrying a single batch never puts the parent job back to "running" - it updates only
   * dhan_backfill_batches and starts its own thread. Polling keyed off the job status alone
   * therefore stopped immediately, and the card sat frozen on its first reading: JAN 2026 showed
   * RUNNING 0/1214, Candles 0 for the entire run and never moved, even though the batch finished
   * and imported 24,050 candles. It looked like nothing had been written to the database.
   *
   * The grace window covers the gap between asking for a retry and the worker thread flipping
   * the row to "running" - without it the very next poll would find nothing active and switch
   * polling straight back off.
   */
  isDhanBackfillActive(): boolean {
    if (this.isDhanBackfillRunning() || this.isDhanBatchRunning()) return true;
    return this.dhanRetryRequestedAt > 0
        && (Date.now() - this.dhanRetryRequestedAt) < 60000;
  }

  /** Poll while anything is fetching, and only while it is. */
  private syncDhanBackfillPolling(): void {
    if (this.isDhanBackfillActive()) this.startDhanBackfillPolling();
    else this.stopDhanBackfillPolling();
  }

  dhanBackfillProgressPct(): number {
    const total = Number(this.dhanBackfillJob?.totalChunks || 0);
    const done = Number(this.dhanBackfillJob?.processedChunks || 0);
    if (!total) return 0;
    return Math.min(100, Math.round((done / total) * 100));
  }

  onDhanDataTypeChange() {
    const selected = this.dhanBackfillDataTypes.find(d => d.value === this.dhanBackfillDataType);
    if (selected && !selected.enabled) {
      this.dhanDataTypeMessage = (selected as any).reason || 'This data type is not available from Dhan API. Please use manual upload or another source.';
    } else {
      this.dhanDataTypeMessage = '';
      if (this.dhanBackfillDataType === 'Futures Data') {
        // Futures candles need a futures instrument filter; the server rejects the request
        // otherwise rather than downloading equities under a Futures label.
        this.dhanBackfill.mode = 'DAILY';
        this.dhanBackfill.instrumentFilter = 'FUTSTK';
      } else {
        this.dhanBackfill.mode = this.dhanDataTypeModes[this.dhanBackfillDataType] || 'DAILY';
        // Switching to Futures forces FUTSTK; switching back used to leave it there, so the next
        // equity backfill silently asked NSE_EQ for futures and matched nothing. Only the value
        // this code set is undone - a filter the user chose themselves is left alone.
        if (this.dhanBackfill.instrumentFilter === 'FUTSTK') this.dhanBackfill.instrumentFilter = 'ES';
      }
    }
  }

  /**
   * Segment and Instrument Filter have to agree, and the pairing is not obvious: indices are not
   * in NSE_EQ, they are their own segment. Asking NSE Equity for INDEX matches nothing, which
   * came back as a bare "no symbols matched" only after the request had been sent.
   */
  dhanSelectionWarning(): string {
    const seg = String(this.dhanBackfill?.segments || '');
    const flt = String(this.dhanBackfill?.instrumentFilter || '');
    const segIsIndex = seg.includes('_I') && !seg.includes('_EQ') && !seg.includes('FNO');
    if (flt === 'INDEX' && !segIsIndex && seg !== 'ALL') {
      return 'Indices are not in ' + seg + '. Set Segments to NSE Index (or BSE Index) to fetch '
           + 'NIFTY, BANKNIFTY, INDIA VIX and the rest.';
    }
    if (segIsIndex && flt !== 'INDEX' && flt !== 'ALL') {
      return 'The index segments hold only indices. Set Instrument Filter to Index.';
    }
    if ((flt === 'ES' || flt === 'EQUITY') && segIsIndex) {
      return 'Equities are not in an index segment. Set Segments to NSE Equity.';
    }
    return '';
  }

  // ---- Index membership ----
  indexMembershipLoaded: any[] = [];
  indexMembershipAvailable: any[] = [];
  indexMembershipLoading = false;
  indexMembershipMessage = '';
  indexMembershipFailed = false;
  indexLookupSymbol = '';
  indexLookupResult: any[] = [];
  indexLookupDone = false;

  get indexLookupNames(): string {
    return this.indexLookupResult.map(r => r.index_name).join(', ');
  }

  // ---- Index price history ----
  indexHistoryFrom = '2025-08-01';
  indexHistoryTo = new Date().toISOString().slice(0, 10);
  indexHistoryLoading = false;
  indexHistoryMessage = '';
  indexHistoryFailed = false;
  indexHistoryCoverage: any = null;

  loadIndexHistoryCoverage(): void {
    this.api.get<any>('/data/index-history/coverage').subscribe({
      next: r => this.indexHistoryCoverage = r?.data || null,
      error: () => this.indexHistoryCoverage = null
    });
  }

  /**
   * Roughly 250 requests for a year, so this takes a minute or two by nature. The button says so
   * rather than looking hung, and progress is not lost if it ends early: each day is written as
   * it arrives, and re-running upserts on (symbol, trade_date) rather than duplicating.
   */
  fetchIndexHistory(): void {
    if (!this.indexHistoryFrom || !this.indexHistoryTo) return;
    this.indexHistoryLoading = true;
    this.indexHistoryStartedAtMs = Date.now();
    this.indexHistoryMessage = '';
    this.indexHistoryFailed = false;
    // post() takes only a body, so the range travels on the query string.
    const qs = 'from=' + encodeURIComponent(this.indexHistoryFrom)
             + '&to=' + encodeURIComponent(this.indexHistoryTo);
    this.api.post<any>('/data/index-history/fetch?' + qs, {}).subscribe({
      next: r => {
        this.indexHistoryLoading = false;
        this.indexHistoryFinishedAtMs = Date.now();
        this.indexHistoryFailed = !!(r?.data?.days_failed);
        this.indexHistoryMessage = r?.data?.message || r?.message || 'Index history updated.';
        this.loadIndexHistoryCoverage();
      },
      error: e => {
        this.indexHistoryLoading = false;
        this.indexHistoryFinishedAtMs = Date.now();
        this.indexHistoryFailed = true;
        this.indexHistoryMessage = this.errorMessage(e, 'Could not fetch index history from NSE.');
      }
    });
  }

  /** Headline status, phrased the way the backfill panel phrases its job status. */
  indexMembershipStatus(): string {
    if (this.indexMembershipLoading) return 'running';
    if (this.indexMembershipFailed) return 'partial';
    return this.indexMembershipLoaded.length ? 'completed' : 'idle';
  }

  indexMembershipTotalStocks(): number {
    return this.indexMembershipLoaded.reduce((s, i) => s + (Number(i?.stocks) || 0), 0);
  }

  indexMembershipTotalDropped(): number {
    return this.indexMembershipLoaded.reduce((s, i) => s + (Number(i?.dropped) || 0), 0);
  }

  /** Most recent refresh date across the loaded lists. */
  indexMembershipAsOn(): string {
    const dates = this.indexMembershipLoaded.map(i => String(i?.as_on || '')).filter(d => d);
    return dates.length ? dates.sort().slice(-1)[0] : '-';
  }

  indexBorderColor(ix: any): string {
    return (Number(ix?.stocks) || 0) > 0 ? 'var(--tx-22c55e, #22c55e)' : 'var(--tx-64748b, #64748b)';
  }

  indexBadgeClass(ix: any): string {
    return (Number(ix?.stocks) || 0) > 0 ? 'badge-green' : 'badge-slate';
  }

  loadIndexMembership(): void {
    this.api.get<any>('/data/index-membership').subscribe({
      next: r => {
        this.indexMembershipLoaded = r?.data?.loaded || [];
        this.indexMembershipAvailable = r?.data?.available || [];
      },
      error: () => { this.indexMembershipLoaded = []; this.indexMembershipAvailable = []; }
    });
  }

  /**
   * Pulls every constituent list from NSE. Takes a few seconds - roughly two dozen files, each
   * needing NSE's cookie handshake - so the button reports progress rather than looking dead.
   */
  refreshIndexMembership(): void {
    this.indexMembershipLoading = true;
    this.indexMembershipStartedAtMs = Date.now();
    this.indexMembershipMessage = '';
    this.indexMembershipFailed = false;
    this.api.post<any>('/data/index-membership/refresh', {}).subscribe({
      next: r => {
        this.indexMembershipLoading = false;
        this.indexMembershipFinishedAtMs = Date.now();
        // Partial success is normal: NSE renames a file now and then, and one missing list
        // should read as "23 of 24 loaded", not as a failure of the whole refresh.
        this.indexMembershipFailed = !!(r?.data?.indices_failed);
        this.indexMembershipMessage = r?.data?.message || r?.message || 'Index membership updated.';
        this.loadIndexMembership();
        this.loadNifty500Coverage();
      },
      error: e => {
        this.indexMembershipLoading = false;
        this.indexMembershipFinishedAtMs = Date.now();
        this.indexMembershipFailed = true;
        this.indexMembershipMessage = this.errorMessage(e, 'Could not fetch index membership from NSE.');
      }
    });
  }

  // ── Nifty 500 daily history behind Market Health ────────────────────────────
  n500Coverage: any = null;
  n500CoverageLoading = false;
  n500CoverageOpen = false;

  loadNifty500Coverage(): void {
    this.n500CoverageLoading = true;
    this.api.get<any>('/tracker/market-health/coverage').subscribe({
      next: r => { this.n500Coverage = r?.data || null; this.n500CoverageLoading = false; },
      error: () => { this.n500Coverage = null; this.n500CoverageLoading = false; }
    });
  }

  /** The Dhan daily backfill, over the Nifty 500 constituents and the window the score needs. */
  fetchNifty500History(): void {
    const c = this.n500Coverage || {};
    const today = new Date().toISOString().slice(0, 10);
    this.startDhanBackfill(true, {
      scope: 'NIFTY500',
      mode: 'DAILY',
      dataType: 'Historical OHLCV',
      fromDate: c.suggested_from_date
        || new Date(Date.now() - 400 * 86400000).toISOString().slice(0, 10),
      toDate: c.suggested_to_date || today,
      exchanges: 'NSE',
      segments: 'NSE_EQ',
      instrumentFilter: 'ES'
    });
  }

  lookupIndexesForSymbol(): void {
    const sym = (this.indexLookupSymbol || '').trim();
    if (!sym) return;
    this.api.get<any>('/data/index-membership/symbol', { symbol: sym }).subscribe({
      next: r => { this.indexLookupResult = r?.data || []; this.indexLookupDone = true; },
      error: () => { this.indexLookupResult = []; this.indexLookupDone = true; }
    });
  }

  canResumeBackfill(): boolean {
    const status = (this.dhanBackfillJob?.status || '').toLowerCase();
    return ['stopped', 'failed'].includes(status);
  }

  loadDhanBatches() {
    this.api.get<any>('/data/dhan/historical-backfill/batches').subscribe({
      next: r => {
        this.dhanBatches = (r.data || []).map((b: any) => ({
          id: b.id, monthLabel: b.month_label || b.monthLabel || '-',
          fromDate: b.from_date || b.fromDate, toDate: b.to_date || b.toDate,
          status: b.status || 'pending',
          totalInstruments: b.total_instruments ?? b.totalInstruments ?? 0,
          processedInstruments: b.processed_instruments ?? b.processedInstruments ?? 0,
          importedCandles: b.imported_candles ?? b.importedCandles ?? 0,
          failedInstruments: b.failed_instruments ?? b.failedInstruments ?? 0,
          successfulInstruments: b.successful_instruments ?? b.successfulInstruments ?? 0,
          alreadyCompleteInstruments: b.already_complete_instruments ?? b.alreadyCompleteInstruments ?? 0,
          // The card has always read these three; the mapper never set them, so every batch
          // reported "No data: 0" however many stocks the broker actually had no history for -
          // 194 in JUL 2026, 346 in MAR 2026 - and a failed batch showed no reason.
          skippedInstruments: b.skipped_instruments ?? b.skippedInstruments ?? 0,
          startedAt: b.started_at ?? b.startedAt ?? null,
          completedAt: b.completed_at ?? b.completedAt ?? null,
          errorMessage: b.error_message ?? b.errorMessage ?? null,
        }));
        // A batch retry runs without the parent job leaving "completed", so the decision to keep
        // polling can only be made once the batch rows are in hand.
        this.syncDhanBackfillPolling();
      },
      error: () => this.dhanBatches = []
    });
  }

  /**
   * Continue a stopped or failed backfill over the days it never reached.
   *
   * This used to call retryFailedDhanBackfill(), which only reprocesses symbols that
   * actually errored. A run killed part-way through has no failed symbols - it simply
   * never attempted the remaining months - so Resume reported "No failed, skipped, or
   * unprocessed symbols found" and did nothing, while the help text beside it promised
   * it would continue from where it left off.
   */
  resumeDhanBackfill() {
    const outstanding = this.dhanBatches.filter(b => b.status !== 'completed');
    if (!outstanding.length) {
      // Shown, not just recorded. Pressing Resume and getting no response at all reads as a
      // broken button; "there is nothing left to resume" is a perfectly good answer.
      this.activeActivity = {
        ...this.activeActivity, status: 'idle', showModal: true,
        activityName: 'Dhan historical OHLCV backfill (resume)',
        message: 'Every month in this range is already complete - nothing to resume.' };
      return;
    }
    const from = outstanding.map(b => b.fromDate).filter(Boolean).sort()[0];
    const to = outstanding.map(b => b.toDate).filter(Boolean).sort().slice(-1)[0];
    const job = this.dhanBackfillJob || {};
    // Assigning activeActivity by hand skipped showModal, so a resumed backfill ran with no
    // progress window at all - and because normalizeActivity carries showModal forward from the
    // current activity, every later poll kept it shut too, so it could never appear on its own.
    // beginActivity is what Start uses; it also stamps startedAt/startedAtMs, which the modal
    // needs to show elapsed time.
    this.beginActivity({
      activityName: 'Dhan historical OHLCV backfill (resume)',
      dataType: 'Dhan Historical Candles',
      source: 'DHAN',
      targetTable: 'broker_market_candles',
      message: `Resuming ${from} to ${to} (${outstanding.length} month(s) outstanding).`
    });
    this.api.post<any>('/data/dhan/historical-backfill', {
      ...this.dhanBackfill,
      mode: job.mode || this.dhanBackfill.mode,
      intervalMinutes: job.intervalMinutes || this.dhanBackfill.intervalMinutes,
      fromDate: from,
      toDate: to,
      dataType: this.dhanBackfillDataType,
      continueOnMissingData: true
    }).subscribe({
      next: r => {
        this.activeActivity = { ...this.activeActivity, status: 'running',
          message: r.data?.message || r.message || `Resumed ${from} to ${to}.` };
        this.loadDhanBackfillJob();
        this.loadDhanBatches();
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed',
        showModal: true,
        message: this.errorMessage(e, 'Could not resume the backfill.') }
    });
  }

  /** Set when a single batch is asked to run - see isDhanBackfillActive(). */
  private dhanRetryRequestedAt = 0;

  retryDhanBatch(batchId: number) {
    this.api.post<any>(`/data/dhan/historical-backfill/batches/${batchId}/retry`, {}).subscribe({
      next: r => {
        this.dhanRetryRequestedAt = Date.now();
        this.activeActivity = { ...this.activeActivity, status: 'running', message: r.message || 'Batch retry started.' };
        this.startDhanBackfillPolling();
        this.loadDhanBackfillJob();
      },
      error: e => this.activeActivity = { ...this.activeActivity, status: 'failed', message: this.errorMessage(e, 'Batch retry failed.') }
    });
  }

  dhanBatchCompletedCount(): number {
    return this.dhanBatches.filter(b => b.status === 'completed').length;
  }

  batchProgressPct(batch: any): number {
    const total = Number(batch.totalInstruments || 0);
    const done = Number(batch.processedInstruments || 0);
    if (!total) return 0;
    return Math.min(100, Math.round((done / total) * 100));
  }

  batchBorderColor(status: string): string {
    switch (status) {
      case 'completed': return 'var(--tx-22c55e, #22c55e)';
      case 'running': return 'var(--tx-60a5fa, #60a5fa)';
      case 'failed': return 'var(--tx-ef4444, #ef4444)';
      case 'partially_completed': return 'var(--tx-f59e0b, #f59e0b)';
      default: return 'var(--tx-64748b, #64748b)';
    }
  }

  batchBadgeClass(status: string): string {
    switch (status) {
      case 'completed': return 'badge-green';
      case 'running': return 'badge-blue';
      case 'failed': return 'badge-red';
      case 'partially_completed': return 'badge-orange';
      default: return 'badge-slate';
    }
  }

  loadSkippedStocks() {
    this.loadSymbolOverrides();
    this.api.get<any>('/data/dhan/historical-backfill/skipped').subscribe({
      next: r => {
        this.skippedStocks = r.data?.skipped || [];
        this.failedStocks = r.data?.failed || [];
        // Say something either way. With no rows the panel stays hidden, which used to look
        // like the button had done nothing at all.
        if (!this.skippedStocks.length && !this.failedStocks.length) {
          this.overrideOk = true;
          this.overrideMessage = '';
          this.activeActivity = { ...this.activeActivity, status: 'completed',
            message: 'No skipped or failed stocks on record for the latest fetch.' };
        }
      },
      error: e => {
        this.skippedStocks = [];
        this.failedStocks = [];
        this.activeActivity = { ...this.activeActivity, status: 'failed',
          message: this.errorMessage(e, 'The skipped stock list could not be loaded.') };
      }
    });
  }

  private startDhanBackfillPolling(): void {
    if (this.dhanBackfillPoller) return;
    this.dhanBackfillPoller = setInterval(() => this.loadDhanBackfillJob(), 5000);
  }

  private stopDhanBackfillPolling(): void {
    if (!this.dhanBackfillPoller) return;
    clearInterval(this.dhanBackfillPoller);
    this.dhanBackfillPoller = null;
  }

  private startDhanInstrumentPolling(): void {
    if (this.dhanInstrumentPoller) return;
    this.dhanInstrumentPoller = setInterval(() => this.loadDhanInstrumentRefreshStatus(), 1500);
  }

  private stopDhanInstrumentPolling(): void {
    if (!this.dhanInstrumentPoller) return;
    clearInterval(this.dhanInstrumentPoller);
    this.dhanInstrumentPoller = null;
  }

  beginActivity(activity: any): void {
    this.activeActivity = {
      status: 'running',
      showModal: true,
      startedAt: new Date().toLocaleString('en-IN'),
      startedAtMs: Date.now(),
      ...activity
    };
  }

  normalizeActivity(activity: any, fallback: any): any {
    return {
      ...fallback,
      ...(activity || {}),
      showModal: this.activeActivity?.showModal === true,
      startedAt: (activity || {}).startedAt || fallback.startedAt || this.activeActivity?.startedAt,
      startedAtMs: (activity || {}).startedAtMs || fallback.startedAtMs || this.activeActivity?.startedAtMs,
      completedAt: (activity || {}).completedAt || new Date().toLocaleString('en-IN')
    };
  }

  shouldShowProgressModal(): boolean {
    return !!this.activeActivity?.status &&
      this.activeActivity.status !== 'idle' &&
      this.activeActivity.showModal !== false;
  }

  /**
   * Is the workload actually known?
   *
   * <p>Everything about how progress is DISPLAYED hangs off this. When the backend has not told
   * us a total, there is no percentage to show, and the specification is explicit that the popup
   * must not show fake progress. The UI shows a moving indeterminate bar instead, which says
   * "working, length unknown" - an honest statement - rather than a number that looks measured
   * and is not.
   */
  progressDeterminate(): boolean {
    return this.progressTotalRaw() > 0;
  }

  /**
   * Completion percentage, or -1 when there is nothing to compute it from.
   *
   * <p>This used to return a flat 15 for any running operation with no measurable progress, and
   * progressTotal() used to invent a denominator of 100 when the real total was unknown. Between
   * them a fetch of unknown size displayed a confident "15%" that was not derived from any work
   * at all, and a bar that filled towards a total nobody had measured. Callers must check
   * progressDeterminate() and render an indeterminate bar when this returns -1.
   */
  globalProgressPct(): number {
    const status = String(this.activeActivity?.status || '').toLowerCase();
    // A finished operation is 100% whatever the counters say - the work is over.
    if (status === 'completed' || status === 'completed_partial' || status === 'no_data') return 100;
    if (!this.progressDeterminate()) return -1;
    const pct = this.progressRatioPct();
    if (status === 'failed' || status === 'stopped') return Math.max(0, pct);
    // Never show 100 while still running: the last record is not saved until it is.
    return Math.min(99, pct);
  }

  /** The percentage to paint a bar with, which must be a real number even when unknown. */
  progressBarWidth(): number {
    const pct = this.globalProgressPct();
    return pct < 0 ? 0 : pct;
  }

  /** What to put where a percentage would go when the workload is unknown. */
  progressLabel(): string {
    const pct = this.globalProgressPct();
    return pct < 0 ? 'In progress' : pct + '%';
  }

  progressProcessed(): number {
    const details = this.activeActivity?.details || {};
    return Number(
      details.processedChunks ??
      details.processedInstruments ??
      details.processedRows ??
      this.activeActivity?.processedRows ??
      this.activeActivity?.rowsImported ??
      details.importedCandles ??
      this.activeActivity?.rowsImported ??
      0
    ) || 0;
  }

  progressTotal(): number {
    const details = this.activeActivity?.details || {};
    const total = Number(
      details.totalChunks ??
      details.totalInstruments ??
      details.totalRows ??
      this.activeActivity?.totalRows ??
      this.activeActivity?.totalRows ??
      0
    ) || 0;
    // 0 means "not known", and the UI must say so. The old fallback of 100 turned an unknown
    // workload into a fake denominator, which is what made the percentage above meaningless.
    return total > 0 ? total : 0;
  }

  progressUnit(): string {
    const dataType = String(this.activeActivity?.dataType || '').toLowerCase();
    if (dataType.includes('candle')) return 'Chunks';
    if (dataType.includes('stock list')) return 'Records';
    if (this.activeActivity?.source === 'Manual') return 'Files/Rows';
    return 'Records';
  }

  currentProgressStep(): string {
    const status = String(this.activeActivity?.status || '').toLowerCase();
    const details = this.activeActivity?.details || {};
    if (status === 'completed') return 'Completed';
    if (status === 'completed_partial') return 'Partial';
    if (status === 'no_data') return 'No data';
    if (status === 'failed') return 'Failed';
    if (status === 'stopped') return 'Stopped';
    if (this.activeActivity?.currentStep) return this.activeActivity.currentStep;
    if (details.currentStep) return details.currentStep;
    if (details.currentSymbol) return `Fetching ${details.currentSymbol}`;
    if (this.activeActivity?.source === 'Manual') return 'Validating Uploaded Data';
    if (this.activeActivity?.targetTable || this.activeActivity?.tableName) return 'Saving Records To Database';
    return this.activeActivity?.message || 'Processing Activity';
  }

  /**
   * Time left, from the raw processed/total counts.
   *
   * <p>This used to divide by the *rounded* display percentage. With 3,501 chunks one percent
   * is 35 chunks, so the percentage sat still for roughly a minute while elapsed time kept
   * growing — and (elapsed / pct) * (100 - pct) therefore climbed the whole time, dropping only
   * when the percentage ticked over. The estimate appeared to count upwards. Using the exact
   * counts makes it fall steadily whenever the fetch rate is steady.
   */
  estimatedRemaining(): string {
    const processed = this.progressProcessed();
    const total = this.progressTotalRaw();
    if (total > 0 && processed >= total) return '0 Seconds';
    if (!this.activeActivity?.startedAt) return 'Calculating';
    const started = Number(this.activeActivity.startedAtMs || 0) || new Date(this.activeActivity.startedAt).getTime();
    if (!Number.isFinite(started)) return 'Calculating';
    const elapsed = Date.now() - started;
    if (elapsed <= 0 || processed <= 0 || total <= 0) return 'Calculating';
    const remainingMs = Math.max(0, (elapsed * (total - processed)) / processed);
    return this.formatDuration(remainingMs);
  }

  progressSteps(): { label: string; state: string }[] {
    const status = String(this.activeActivity?.status || '').toLowerCase();
    // -1 means the workload is unknown, not that nothing has happened. Treated as 0 for the
    // step markers so a running operation still shows as started rather than as untouched.
    const pct = Math.max(0, this.globalProgressPct());
    const labels = ['Started', 'Validating', 'Fetching', 'Saving', 'Completed'];
    if (status === 'failed') {
      return labels.map((label, index) => ({ label, state: index <= 2 ? 'failed' : 'pending' }));
    }
    if (status === 'completed' || status === 'completed_partial' || status === 'no_data') {
      return labels.map(label => ({ label, state: 'done' }));
    }
    return labels.map((label, index) => {
      const threshold = index * 25;
      if (pct >= threshold + 25) return { label, state: 'done' };
      if (pct >= threshold || (index === 0 && pct > 0)) return { label, state: 'running' };
      return { label, state: 'pending' };
    });
  }

  private progressRatioPct(): number {
    const total = this.progressTotalRaw();
    const processed = this.progressProcessed();
    if (!total || total <= 0) return 0;
    return Math.max(0, Math.min(100, Math.round((processed / total) * 100)));
  }

  private progressTotalRaw(): number {
    const details = this.activeActivity?.details || {};
    return Number(
      details.totalChunks ??
      details.totalInstruments ??
      details.totalRows ??
      this.activeActivity?.totalRows ??
      this.activeActivity?.totalRows ??
      0
    ) || 0;
  }

  stockPreviewProgressVisible(): boolean {
    const dataType = String(this.activeActivity?.dataType || '').toLowerCase();
    if (!dataType || this.activeActivity?.status === 'idle') return false;
    return dataType.includes('stock list') ||
      dataType.includes('bhavcopy') ||
      dataType.includes('fundamental') ||
      dataType.includes('delivery') ||
      dataType.includes('corporate') ||
      dataType.includes('fii') ||
      dataType.includes('option');
  }

  private formatDuration(ms: number): string {
    const seconds = Math.max(0, Math.round(ms / 1000));
    const minutes = Math.floor(seconds / 60);
    const remSeconds = seconds % 60;
    if (minutes <= 0) return `${remSeconds} Seconds`;
    return `${minutes} Minutes ${remSeconds} Seconds`;
  }

  isStockList(row: WarehouseRow): boolean {
    return row.dataType.toLowerCase() === 'stock list';
  }

  pagedBackendTables(): BackendTable[] {
    const start = (this.backendTablePage - 1) * this.backendTablePageSize;
    return this.backendTables.slice(start, start + this.backendTablePageSize);
  }

  backendTableTotalPages(): number {
    return Math.max(1, Math.ceil(this.backendTables.length / this.backendTablePageSize));
  }

  backendTablePageStart(): number {
    if (this.backendTables.length === 0) return 0;
    return (this.backendTablePage - 1) * this.backendTablePageSize + 1;
  }

  backendTablePageEnd(): number {
    return Math.min(this.backendTablePage * this.backendTablePageSize, this.backendTables.length);
  }

  setBackendTablePage(page: number): void {
    this.backendTablePage = Math.min(Math.max(1, page), this.backendTableTotalPages());
  }

  stockPreviewTotalPages(): number {
    return Math.max(1, Math.ceil(this.stockPreviewTotal / this.stockPreviewLimit));
  }

  stockPreviewPageEnd(): number {
    return Math.min((this.stockPreviewPage + 1) * this.stockPreviewLimit, this.stockPreviewTotal);
  }

  setStockPreviewPage(page: number): void {
    if (page < 0 || page >= this.stockPreviewTotalPages()) return;
    this.stockPreviewPage = page;
    this.loadStockPreview();
  }

  loadFundamentals() {
    this.fundamentalsLoading = true;
    this.api.get<any>('/data/fundamentals/preview', {
      search: this.fundamentalsSearch || '',
      limit: this.fundamentalsLimit,
      page: this.fundamentalsPage
    }).subscribe({
      next: r => {
        this.fundamentals = r.data?.rows || [];
        this.fundamentalsTotal = r.data?.totalRows || 0;
        this.fundamentalsLoading = false;
      },
      error: () => {
        this.fundamentals = [];
        this.fundamentalsTotal = 0;
        this.fundamentalsLoading = false;
      }
    });
  }

  fundamentalsTotalPages(): number {
    return Math.max(1, Math.ceil(this.fundamentalsTotal / this.fundamentalsLimit));
  }

  setFundamentalsPage(page: number): void {
    if (page < 0 || page >= this.fundamentalsTotalPages()) return;
    this.fundamentalsPage = page;
    this.loadFundamentals();
  }

  downloadFundamentals() {
    if (!this.fundamentals.length) return;
    const headers = ['Symbol','Company Name','Sector','Industry','Market Cap','PE Ratio','PB Ratio','EPS','ROE','ROCE','Debt to Equity','Dividend Yield','Book Value','Face Value','52 Week High','52 Week Low','Last Updated'];
    const rows = this.fundamentals.map(f => [
      f.symbol || '', f.companyName || '', f.sector || '', f.industry || '', f.marketCap || '',
      f.peRatio ?? '', f.pbRatio ?? '', f.eps ?? '', f.roe ?? '', f.roce ?? '',
      f.debtToEquity ?? '', f.dividendYield ?? '', f.bookValue ?? '', f.faceValue ?? '',
      f.week52High ?? '', f.week52Low ?? '', f.lastUpdated || ''
    ]);
    const csv = [headers.join(','), ...rows.map(r => r.map((v: any) => `"${String(v).replace(/"/g, '""')}"`).join(','))].join('\n');
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'fundamentals_data.csv';
    document.body.appendChild(a);
    a.click();
    URL.revokeObjectURL(url);
    document.body.removeChild(a);
  }

  filteredRows(): WarehouseRow[] {
    const technicalTypes = ['daily bhavcopy', 'f&o bhavcopy', 'delivery volume', 'option chain', 'stock list'];
    const fundamentalTypes = ['fundamentals', 'corporate actions', 'fii/dii', '52w/ath'];
    return this.rows.filter(row => {
      const dt = row.dataType.toLowerCase();
      if (this.warehouseTab === 'fundamental') {
        return fundamentalTypes.some(f => dt.includes(f));
      }
      return technicalTypes.some(t => dt.includes(t)) || !fundamentalTypes.some(f => dt.includes(f));
    });
  }

  loadDashboardStats() {
    this.api.get<any>('/data/dashboard-stats').subscribe({
      next: r => this.dashStats = r.data || null,
      error: () => this.dashStats = null
    });
  }

  startFetchProgressPolling() {
    this.stopFetchProgressPolling();
    this.pollFetchProgress();
    this.fetchProgressPoller = setInterval(() => this.pollFetchProgress(), 2000);
  }

  /**
   * The fetch has answered, so it is over: stop asking and take the running panel away. Only stopping
   * left the last "running, 24/34 dates" on screen above the finished result until the page was reloaded.
   */
  endFetchProgress() {
    this.stopFetchProgressPolling();
    this.fetchProgress = null;
  }

  stopFetchProgressPolling() {
    this.fetchProgressRun++;
    if (this.fetchProgressPoller) {
      clearInterval(this.fetchProgressPoller);
      this.fetchProgressPoller = null;
    }
  }

  pollFetchProgress() {
    const run = this.fetchProgressRun;
    this.api.get<any>('/data/fetch-progress').subscribe({
      next: r => {
        if (run !== this.fetchProgressRun) return;
        // Not running yet is normal: the first question can reach the server before the fetch does. Keep
        // asking; the fetch's own answer ends the polling (endFetchProgress).
        this.fetchProgress = r.data?.status === 'running' ? r.data : null;
      },
      error: () => { if (run === this.fetchProgressRun) this.endFetchProgress(); }
    });
  }

  clearFetchCache() {
    this.api.post<any>('/data/fetch-cache/clear', {}).subscribe({
      next: () => this.loadDashboardStats(),
      error: () => {}
    });
  }

  formatBytes(bytes: number): string {
    if (bytes < 1024) return bytes + ' B';
    if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
    return (bytes / 1024 / 1024).toFixed(2) + ' MB';
  }

  loadFetchLogs() {
    this.api.get<any>('/data/fetch-logs', { page: 0, size: 50 }).subscribe({
      next: r => this.fetchLogs = r.data?.items || [],
      error: () => this.fetchLogs = []
    });
  }

  // ── Fetch status: strip (every section) + Fetch Status panel (on request) ──────────────────

  /** A finished fetch stays on screen this long, then only Fetch Status shows it. */
  static readonly RECENT_MS = 60 * 60 * 1000;
  nowMs = Date.now();
  private clockTimer: any = null;
  showStatusPanel = false;
  /** Check Status pressed in Fetching Monitor: show the backfill detail whatever its age. */
  backfillStatusRequested = false;
  private dismissedJobs = new Set<string>();
  indexHistoryStartedAtMs = 0;
  indexHistoryFinishedAtMs = 0;
  indexMembershipStartedAtMs = 0;
  indexMembershipFinishedAtMs = 0;

  /** Server timestamps are IST "yyyy-MM-dd HH:mm:ss"; read them as IST whatever the browser zone. */
  parseIstMs(v: any): number | null {
    const t = String(v || '').trim();
    if (!/^\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}/.test(t)) return null;
    const base = t.slice(0, 19).replace(' ', 'T');
    const ms = Date.parse((base.length === 16 ? base + ':00' : base) + '+05:30');
    return isNaN(ms) ? null : ms;
  }

  isRecent(ms: number | null | undefined): boolean {
    return !!ms && (Math.max(this.nowMs, Date.now()) - ms) < DataManagementComponent.RECENT_MS;
  }

  timeAgo(ms: number): string {
    const mins = Math.max(0, Math.round((Date.now() - ms) / 60000));
    if (mins < 1) return 'just now';
    if (mins < 60) return mins + ' min ago';
    const h = Math.floor(mins / 60);
    if (h < 24) return h + ' h ' + (mins % 60) + ' min ago';
    return new Date(ms).toLocaleString('en-IN');
  }

  jobColor(status: string): string {
    const s = String(status || '').toLowerCase();
    if (s === 'running' || s === 'queued') return 'var(--tx-60a5fa, #60a5fa)';
    if (s.startsWith('completed') && s !== 'completed_with_issues' && s !== 'completed_partial') return 'var(--tx-34d399, #34d399)';
    if (s === 'no_data') return 'var(--tx-fbbf24, #fbbf24)';
    if (s === 'failed') return 'var(--tx-f87171, #f87171)';
    return 'var(--tx-fbbf24, #fbbf24)';   // stopped, partial, with issues
  }

  /**
   * Every fetch this screen knows about, newest state first.
   *
   * <p>Built from the state each fetch already keeps, rather than a second record of it, so the
   * strip can never disagree with the dialog or the section that started the work.
   */
  trackedJobs(): any[] {
    const jobs: any[] = [];
    const idleNow = String(this.activeActivity?.status || 'idle') === 'idle';
    const a = idleNow && this.lastActivity ? this.lastActivity : this.activeActivity;
    const st = String(a?.status || '').toLowerCase();
    if (st && st !== 'idle') {
      const running = st === 'running' || st === 'queued' || (this.isDhanBackfillActive()
        && a?.activityName?.startsWith?.('Dhan historical OHLCV backfill'));
      const isBackfill = String(a?.activityName || '').startsWith('Dhan historical OHLCV backfill');
      const det = this.progressDeterminate();
      let counts = '';
      if (isBackfill && this.dhanBackfillJob?.totalInstruments) {
        const j = this.dhanBackfillJob;
        counts = `${(j.processedInstruments || 0).toLocaleString('en-IN')} / ${(j.totalInstruments || 0).toLocaleString('en-IN')} stocks`
               + ` · updated ${(j.successfulInstruments || 0).toLocaleString('en-IN')}`
               + ` · already complete ${(j.alreadyCompleteInstruments || 0).toLocaleString('en-IN')}`
               + ` · no data ${(j.skippedInstruments || 0).toLocaleString('en-IN')}`
               + ` · failed ${(j.failedInstruments || 0).toLocaleString('en-IN')}`
               + ` · ${(j.importedCandles || 0).toLocaleString('en-IN')} candles`;
      } else if (running && det) {
        counts = `${this.progressProcessed().toLocaleString('en-IN')} / ${this.progressTotal().toLocaleString('en-IN')} ${this.progressUnit()}`;
      } else if (!running) {
        // From the record being listed (it may be the closed one), not from activeActivity.
        const saved = Number(a?.rowsImported ?? a?.details?.totalRows ?? a?.details?.rowsImported ?? a?.details?.imported ?? 0) || 0;
        if (saved > 0) counts = `${saved.toLocaleString('en-IN')} rows saved`;
      }
      const pct = running ? (isBackfill && this.dhanBackfillJob?.totalChunks
                              ? this.dhanBackfillProgressPct()
                              : (det ? this.progressBarWidth() : null))
                          : null;
      jobs.push({
        key: 'activity:' + (a.activityName || 'fetch'),
        name: a.activityName || 'Data fetch',
        status: running ? 'running' : st,
        running,
        pct,
        progressLabel: running ? (pct !== null ? pct + '%' : 'In progress') : '',
        counts,
        message: a.message || '',
        startedAt: a.startedAt || '',
        finishedAt: a.completedAt || '',
        finishedAtMs: running ? null : (a.finishedAtMs || null),
        canOpenDetails: true,
        section: isBackfill ? 'backfill' : null
      });
    }
    if (this.indexHistoryLoading || this.indexHistoryFinishedAtMs) {
      const running = this.indexHistoryLoading;
      jobs.push({
        key: 'index-history', name: 'NSE index history (' + this.indexHistoryFrom + ' to ' + this.indexHistoryTo + ')',
        status: running ? 'running' : (this.indexHistoryFailed ? 'completed_with_issues' : 'completed'),
        running, pct: null, progressLabel: running ? 'In progress' : '', counts: '',
        message: running ? 'Downloading one NSE all-index file per trading day.' : this.indexHistoryMessage,
        startedAt: this.indexHistoryStartedAtMs ? new Date(this.indexHistoryStartedAtMs).toLocaleString('en-IN') : '',
        finishedAtMs: running ? null : this.indexHistoryFinishedAtMs,
        canOpenDetails: false, section: 'exchange'
      });
    }
    if (this.indexMembershipLoading || this.indexMembershipFinishedAtMs) {
      const running = this.indexMembershipLoading;
      jobs.push({
        key: 'index-membership', name: 'NSE index membership',
        status: running ? 'running' : (this.indexMembershipFailed ? 'completed_with_issues' : 'completed'),
        running, pct: null, progressLabel: running ? 'In progress' : '', counts: '',
        message: running ? 'Fetching every index constituent list from NSE.' : this.indexMembershipMessage,
        startedAt: this.indexMembershipStartedAtMs ? new Date(this.indexMembershipStartedAtMs).toLocaleString('en-IN') : '',
        finishedAtMs: running ? null : this.indexMembershipFinishedAtMs,
        canOpenDetails: false, section: 'exchange'
      });
    }
    return jobs.sort((x, y) => Number(y.running) - Number(x.running));
  }

  jobStatusText(status: any): string {
    const s = String(status || '').toLowerCase();
    if (s === 'completed_partial' || s === 'completed_with_issues' || s === 'partially_completed') return 'Partly completed';
    return s.replace(/_/g, ' ');
  }

  runningJobs(): any[] {
    return this.trackedJobs().filter(j => j.running);
  }

  /**
   * What the strip shows: running work always, a finished job for one hour unless dismissed.
   * The generic fetch engine already has its own detailed running panel above the tabs, so its
   * running state is not drawn twice.
   */
  stripJobs(): any[] {
    const engineRunning = this.fetchProgress?.status === 'running';
    return this.trackedJobs().filter(j => {
      if (j.running) return !(engineRunning && j.key.startsWith('activity:Fetch '));
      return this.isRecent(j.finishedAtMs) && !this.dismissedJobs.has(j.key + '@' + j.finishedAtMs);
    });
  }

  dismissJob(j: any): void {
    this.dismissedJobs.add(j.key + '@' + j.finishedAtMs);
  }

  openJobDetails(j: any): void {
    if (!j.key.startsWith('activity:')) return;
    const idleNow = String(this.activeActivity?.status || 'idle') === 'idle';
    const src = idleNow && this.lastActivity ? this.lastActivity : this.activeActivity;
    this.activeActivity = { ...src, showModal: true };
  }

  openJobSection(j: any): void {
    if (j.section === 'backfill') this.backfillStatusRequested = true;
    if (j.section) this.setSection(j.section);
  }

  toggleStatusPanel(): void {
    this.showStatusPanel = !this.showStatusPanel;
    if (this.showStatusPanel) this.refreshStatusPanel();
  }

  refreshStatusPanel(): void {
    this.loadDhanBackfillJob();
    this.loadRecentFetchLogs();
  }

  /** When the latest backfill job stopped, from the job record itself. */
  backfillFinishedMs(): number | null {
    return this.parseIstMs(this.dhanBackfillJob?.completedAt) ?? this.parseIstMs(this.dhanBackfillJob?.updatedAt);
  }

  /** Backfill detail in Fetching Monitor: while it runs, for an hour after, or when asked for. */
  backfillStatusVisible(): boolean {
    return this.isDhanBackfillActive() || this.backfillStatusRequested || this.isRecent(this.backfillFinishedMs());
  }

  checkBackfillStatus(): void {
    this.backfillStatusRequested = true;
    this.loadDhanBackfillJob();
  }

  loadRecentFetchLogs() {
    this.api.get<any>('/data/fetch-logs', { page: 0, size: 5 }).subscribe({
      next: r => this.recentFetchLogs = (r.data?.items || []).slice(0, 5),
      error: () => this.recentFetchLogs = []
    });
  }

  getSmartSteps(): any[] {
    const steps = this.activeActivity?.details?.steps || [];
    return steps.map((s: any) => ({
      step: s.name || s.step || s.label || '',
      status: s.status || 'pending',
      message: s.detail || s.message || ''
    }));
  }

  getErrorCode(): string {
    return this.activeActivity?.details?.errorCode || this.activeActivity?.errorCode || '';
  }

  getErrorMessage(): string {
    const code = this.getErrorCode();
    if (!code) return '';
    const messages: Record<string, string> = {
      'DW001': 'Weekend — Exchanges do not publish data on Saturday or Sunday',
      'DW002': 'Market Holiday — No trading session was held on this date',
      'DW003': 'Archive Not Available — Data file not yet published by exchange',
      'DW004': 'Network Error — Unable to reach the exchange server',
      'DW005': 'Request Timeout — Server took too long to respond',
      'DW006': 'Invalid / Corrupt File — Downloaded file is corrupted or empty',
      'DW007': 'CSV Structure Invalid — File format doesn\'t match expected structure',
      'DW008': 'Symbol Mapping Failed — Some symbols could not be mapped',
      'DW009': 'Duplicate Records — Data already exists, skipping duplicates',
      'DW010': 'Database Error — Database write operation failed',
      'DW011': 'API Rate Limited — Exchange API rate limit reached (HTTP 429)',
      'DW012': 'Future Date — Selected date is in the future',
      'DW013': 'Partial Success — Some dates fetched, others unavailable',
      'DW014': 'All Sources Exhausted — All source URLs failed',
      'DW015': 'Market Closed — Today\'s data may not be available yet'
    };
    return messages[code] || 'Unexpected error';
  }

  getResolution(): string {
    const code = this.getErrorCode();
    if (!code) return '';
    const resolutions: Record<string, string> = {
      'DW001': 'Markets are closed on weekends. Select a weekday date range. The fetch engine automatically skips weekends.',
      'DW002': 'This date is a market holiday. The fetch engine will automatically skip holidays and continue to the next trading day.',
      'DW003': 'The data file has not been published yet. Try again after market hours (after 6 PM IST) or select an older date.',
      'DW004': 'Check your internet connection and try again. If using VPN, try disconnecting. The engine will retry automatically.',
      'DW005': 'The server took too long. The engine retries with alternate sources automatically. Wait a minute and retry.',
      'DW006': 'The downloaded file was corrupted. The engine will retry from an alternate source automatically.',
      'DW007': 'The file format may have changed. Try a different source or use Manual upload with the correct format.',
      'DW008': 'Update the Stock Master (fetch Stock List) first to improve symbol coverage.',
      'DW009': 'Existing records are preserved. No action needed — only new data is imported.',
      'DW010': 'Database connection issue. Check that PostgreSQL is running and restart START.bat if needed.',
      'DW011': 'The exchange is rate-limiting requests. The engine waits and retries automatically. Try again after a few minutes.',
      'DW012': 'Future dates cannot have market data. Set the To Date to today or earlier.',
      'DW013': 'Some dates were fetched successfully. The skipped dates are shown below. Retry or use Manual upload for missing dates.',
      'DW014': 'All automatic source URLs failed. Use Manual upload to import the data file directly.',
      'DW015': 'The market may still be open. Today\'s end-of-day data is usually available after 6 PM IST.'
    };
    return resolutions[code] || '';
  }

  errorMessage(error: any, fallback: string): string {
    const body = error?.error;
    if (body?.message) return body.message;
    if (typeof body === 'string') {
      try {
        const parsed = JSON.parse(body);
        if (parsed?.message) return parsed.message;
      } catch {}
      const text = body.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim();
      if (text) return text.length > 180 ? text.slice(0, 180) + '...' : text;
    }
    if (error?.status === 401) return 'Please login again, then retry Fetch.';
    if (error?.status === 403) return 'Your login does not have permission for this Data Warehouse action.';
    if (error?.status === 0) return 'The app server is not reachable. Please restart START.bat and retry.';
    if (error?.message) return `${fallback} ${error.message}`;
    return fallback;
  }

  downloadFormat(row: WarehouseRow) {
    const header = this.templateHeader(row.dataType);
    const csv = `${header}\n`;
    const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${row.dataType.replace(/[^a-z0-9]+/gi, '_')}_format.csv`;
    document.body.appendChild(a);
    a.click();
    URL.revokeObjectURL(url);
    document.body.removeChild(a);
  }

  templateHeader(dataType: string): string {
    const headers: Record<string, string> = {
      'FII/DII Data': 'trade_date,category,buy_value,sell_value,net_value,source',
      'Option Chain': 'trade_date,symbol,expiry,strike,option_type,open_interest,volume,ltp,source',
      'Corporate Actions': 'symbol,action_type,ex_date,record_date,ratio,remarks,source',
      'Fundamentals': 'symbol,quarter,revenue,net_profit,eps,pe,pb,debt_equity,source',
      '52W/ATH/Snapshot': 'symbol,snapshot_date,week_52_high,week_52_low,ath,latest_price,source',
      'F&O Bhavcopy': 'trade_date,symbol,expiry,instrument,open,high,low,close,volume,oi,source',
      'Delivery Volume': 'trade_date,symbol,traded_qty,deliverable_qty,delivery_pct,source',
      'Daily Bhavcopy (OHLCV)': 'trade_date,symbol,open,high,low,close,volume,source',
      'Stock List': 'security_id,exchange,exchange_segment,symbol,trading_symbol,display_name,isin,segment,instrument_type,lot_size,tick_size'
    };
    return headers[dataType] || 'trade_date,symbol,value,source';
  }

  defaultRows(): WarehouseRow[] {
    return [
      { dataType: 'FII/DII Data', sources: ['NSE', 'Broker', 'BSE', 'Manual'], acceptedFiles: 'CSV, XLSX from NSE/BSE or broker FII/DII flow format' },
      { dataType: 'Option Chain', sources: ['NSE', 'Broker', 'Manual'], acceptedFiles: 'CSV, XLSX, JSON option-chain snapshot in NSE or broker format' },
      { dataType: 'Corporate Actions', sources: ['NSE', 'Manual', 'Broker'], acceptedFiles: 'CSV, XLSX corporate-action file with symbol, action, ex-date, record-date' },
      { dataType: 'Fundamentals', sources: ['NSE', 'Broker', 'Quarterly', 'Manual'], acceptedFiles: 'CSV, XLSX quarterly fundamentals in exchange or broker format' },
      { dataType: '52W/ATH/Snapshot', sources: ['Manual', 'Broker'], acceptedFiles: 'CSV, XLSX snapshot with symbol, 52W high/low, ATH and latest price' },
      { dataType: 'F&O Bhavcopy', sources: ['NSE', 'Manual', 'Broker'], acceptedFiles: 'CSV, ZIP, XLSX derivative bhavcopy in exchange or broker format' },
      { dataType: 'Delivery Volume', sources: ['NSE MTO', 'Manual', 'Broker'], acceptedFiles: 'CSV, TXT, ZIP MTO delivery volume file' },
      // Broker first, so it is the preselected source: selectedSources defaults to sources[0].
      // Only this row changes. Broker now runs the real Dhan historical candle backfill for
      // OHLCV, but for every other data type it still answers with holdings and positions, so
      // defaulting those to Broker would hand back the wrong data rather than the right source.
      { dataType: 'Daily Bhavcopy (OHLCV)', sources: ['Broker', 'NSE', 'Manual'], acceptedFiles: 'CSV, ZIP, XLSX daily OHLCV bhavcopy' },
      { dataType: 'Stock List', sources: ['Dhan Public'], acceptedFiles: 'Dhan public detailed instrument CSV with security ID, exchange, segment, symbol, ISIN, expiry, strike, lot size and raw details' }
    ];
  }

  defaultBackendTables(): BackendTable[] {
    return [
      { key: 'master', label: 'Master Table', tableName: 'stock_master', description: 'Stock symbol master and exchange metadata' },
      { key: 'market_data', label: 'Market Data Table', tableName: 'market_data', description: 'Daily OHLCV and market history' },
      { key: 'tracked_stocks', label: 'Tracked Stocks Table', tableName: 'tracked_stocks', description: 'Stock Tracker active uploaded symbols' },
      { key: 'stock_uploads', label: 'Stock Uploads Table', tableName: 'stock_uploads', description: 'Stock Tracker upload audit records' },
      { key: 'tracker_rankings', label: 'Tracker Rankings Table', tableName: 'tracker_rankings', description: 'Top 10 ranking run headers' },
      { key: 'tracker_ranking_items', label: 'Ranking Items Table', tableName: 'tracker_ranking_items', description: 'Top 10 ranking item details' },
      { key: 'positions', label: 'Portfolio Positions Table', tableName: 'positions', description: 'Open and closed portfolio positions' },
      { key: 'trades', label: 'Portfolio Trades Table', tableName: 'trades', description: 'Portfolio buy and sell trade ledger' }
    ];
  }

  defaultDependentSections(): DependentSection[] {
    return [
      { section: 'Backtesting', route: '/backtesting', tables: 'market_data', usage: 'Historical close series for strategy testing' },
      { section: 'Stock Ranking', route: '/ranking', tables: 'stock_master, market_data, sector_data', usage: 'Universe selection and ranking inputs' },
      { section: 'Strategy Builder', route: '/strategy-builder', tables: 'broker_market_candles, scanner_strategies, stock_index_membership, dhan_instruments, watchlist_items', usage: 'Daily candles (weekly/monthly built from them), saved scanner strategies, universes' },
      { section: 'Stock Tracker', route: '/tracker', tables: 'stock_master, market_data, tracked_stocks', usage: 'CMP fallback, 52W/ATH and ranking support' },
      { section: 'Support / Resistance', route: '/sr/indices', tables: 'market_data, index_data', usage: 'Index levels and trend calculations' },
      { section: 'Broker / Trading', route: '/broker, /trading', tables: 'broker_credentials, broker_market_candles, broker_portfolio_snapshots', usage: 'Broker API data and real-trade readiness' }
    ];
  }
}
