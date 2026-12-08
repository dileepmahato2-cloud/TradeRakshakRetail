import { Component, HostListener, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

interface BrokerMeta {
  id: string;
  name: string;
  description: string;
  required_fields: string[];
  oauth_url: string | null;
  requires_daily_token: boolean;
  docs_url: string;
}

interface MyBroker {
  id: number;
  broker_name: string;
  broker_label: string;
  client_id: string;
  api_key: string;
  api_secret: string;
  access_token?: string | null;
  has_totp_secret?: boolean;
  has_dhan_pin?: boolean;
  has_api_secret?: boolean;
  is_active: number;
  is_verified: number;
  read_only: number;
  last_verified: string;
  verification_msg: string;
  token_expiry: string;
  auth_expired?: boolean;
  requires_reauth?: boolean;
  auth_status?: string;
  broker_meta: BrokerMeta;
  created_at?: string;
  updated_at?: string;
}

interface BrokerForm {
  brokerName: string;
  clientId: string;
  apiKey: string;
  apiSecret: string;
  accessToken: string;
  /** Stored, encrypted. For Dhan the server derives the current code from it at Authenticate. */
  totpSecret: string;
  /** Dhan only: the code on the authenticator right now. Used once at Authenticate, never stored. */
  currentTotp: string;
  dhanPin: string;
  redirectUri: string;
  readOnly: boolean;
}

type RoleKey = 'TRADING' | 'MARKET_DATA' | 'BACKFILL';
type RoleField = 'tradingBroker' | 'marketDataBroker' | 'backfillBroker';
type BrokerStatus = 'Not Connected' | 'Saved' | 'Verified' | 'Expired';

/** The three jobs a broker can do. Labels are the ones the Broker Roles section always used. */
const ACTIVITIES: { key: RoleKey; field: RoleField; label: string; hint: string; short: string }[] = [
  { key: 'TRADING',     field: 'tradingBroker',    label: 'Trading Broker',     hint: 'buy and sell orders, holdings, positions', short: 'Trading' },
  { key: 'MARKET_DATA', field: 'marketDataBroker', label: 'Market Data Broker', hint: 'live prices, OHLC, volume',               short: 'Market Data' },
  { key: 'BACKFILL',    field: 'backfillBroker',   label: 'Backfill Broker',    hint: 'historical candles',                      short: 'Backfill' }
];

@Component({
  selector: 'app-broker',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    :host{display:block}.page{min-height:100vh;background:var(--bg-deep);color:var(--text);padding:22px}
    .hero{background:linear-gradient(120deg,var(--surface-raised),var(--bg-0d2e37, #0d2e37));border:1px solid var(--border-strong);border-top:3px solid var(--bd-16d6a4, #16d6a4);border-radius:8px;padding:22px 24px;margin-bottom:16px}
    .eyebrow{color:var(--tx-5ff5cd, #5ff5cd);font-size:11px;font-weight:800;letter-spacing:.08em;text-transform:uppercase}
    h1{color:var(--tx-ffffff, #fff);font-size:28px;font-weight:800;margin:5px 0 8px}h2{color:var(--tx-ffffff, #fff);font-size:17px;font-weight:800;margin:0}
    h3{color:var(--tx-ffffff, #fff);font-size:14px;font-weight:800;margin:0}
    .subtle{color:var(--text-muted);font-size:13px;line-height:1.45}.stats{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin-top:16px}
    .stat{background:var(--bga-0f172a-72, rgba(15,23,42,.72));border:1px solid var(--border-strong);border-radius:7px;padding:12px;min-height:62px}
    .label{color:var(--text-muted);font-size:11px;font-weight:800}.value{color:var(--tx-ffffff, #fff);font-size:16px;font-weight:800;overflow-wrap:anywhere}
    .section{background:var(--surface-sunken);border:1px solid var(--border);border-top:2px solid var(--bd-2563eb, #2563eb);border-radius:7px;padding:18px;margin-bottom:16px}
    .section-header{display:flex;align-items:center;justify-content:space-between;gap:12px;border-bottom:1px solid var(--border);padding-bottom:12px;margin-bottom:16px}
    .chips{display:flex;flex-wrap:wrap;gap:5px}.chip{display:inline-flex;align-items:center;gap:4px;border:1px solid var(--border-strong);color:var(--tx-9dc6ff, #9dc6ff);background:var(--surface-sunken);border-radius:999px;padding:3px 8px;font-size:10px;font-weight:700;white-space:nowrap}
    .ok{border-color:var(--bd-127a54, #127a54);color:var(--tx-5ff5cd, #5ff5cd);background:var(--bg-0b2a26, #0b2a26)}.warn{border-color:var(--bd-9b6b10, #9b6b10);color:var(--tx-f8d26a, #f8d26a);background:var(--bg-2d2109, #2d2109)}.danger{border-color:var(--bd-a53b45, #a53b45);color:var(--tx-ff9292, #ff9292);background:var(--bg-311015, #311015)}.info{border-color:var(--bd-1d4ed8, #1d4ed8);color:var(--tx-93c5fd, #93c5fd);background:var(--bg-0b1a3a, #0b1a3a)}
    .panel-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px}.field{display:flex;flex-direction:column;gap:5px;min-width:0}.full{grid-column:1/-1}
    .input{background:var(--bg-deep);border:1px solid var(--border-strong);border-radius:6px;color:var(--tx-ffffff, #fff);padding:10px 11px;font-size:13px;width:100%;min-height:40px}.input:focus{outline:none;border-color:var(--bd-3b82f6, #3b82f6)}
    .input-wrap{position:relative;display:flex}.input-wrap .input{padding-right:62px}
    .eye{position:absolute;right:6px;top:50%;transform:translateY(-50%);background:var(--surface-raised);border:1px solid var(--border-strong);color:var(--tx-cbd5e1, #cbd5e1);border-radius:5px;font-size:10px;font-weight:800;padding:4px 8px;cursor:pointer}
    .req{color:var(--tx-f87171, #f87171)}
    .hint{color:var(--tx-7187a8, #7187a8);font-size:10px;line-height:1.35}.notice{display:flex;gap:9px;padding:11px 12px;border-radius:7px;font-size:12px;line-height:1.45;border:1px solid var(--border-strong);background:var(--surface-sunken);color:var(--tx-b9d5ff, #b9d5ff)}
    .notice.success{border-color:var(--bd-15803d, #15803d);background:var(--bg-0d2b1d, #0d2b1d);color:var(--tx-86efac, #86efac)}.actions{display:flex;justify-content:flex-end;align-items:center;gap:8px;flex-wrap:wrap;margin-top:14px}
    button{font-family:inherit}.btn{border:1px solid var(--border-strong);border-radius:7px;padding:9px 14px;font-size:12px;font-weight:800;cursor:pointer;color:var(--text);background:var(--surface-raised)}.btn:disabled{opacity:.55;cursor:not-allowed}
    .primary{background:var(--bg-2563eb, #2563eb);border-color:var(--bd-2563eb, #2563eb);color:#fff}.green{background:var(--bg-0f7a52, #0f7a52);border-color:var(--bd-10b981, #10b981);color:#fff}.red{background:var(--bg-b91c1c, #b91c1c);border-color:var(--bd-ef4444, #ef4444);color:#fff}.ghost{background:var(--surface-sunken)}
    .sm{padding:5px 9px;font-size:11px}
    .spin{width:13px;height:13px;display:inline-block;border:2px solid #ffffff59;border-top-color:var(--bd-ffffff, #fff);border-radius:50%;animation:spin .7s linear infinite;vertical-align:-2px}@keyframes spin{to{transform:rotate(360deg)}}

    /* Filters */
    .filters{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px}
    .dd{position:relative}
    .dd-btn{width:100%;display:flex;align-items:center;justify-content:space-between;gap:8px;text-align:left;background:var(--bg-deep);border:1px solid var(--border-strong);border-radius:6px;color:var(--tx-ffffff, #fff);padding:9px 11px;min-height:42px;font-size:13px;cursor:pointer}
    .dd-btn:disabled{opacity:.6;cursor:not-allowed}.dd-btn .caret{color:var(--text-muted);font-size:10px}
    .dd-btn .placeholder{color:var(--text-muted)}
    .dd-menu{position:absolute;z-index:30;left:0;right:0;top:calc(100% + 4px);background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:7px;box-shadow:0 12px 30px rgba(0,0,0,.45);padding:4px;max-height:340px;overflow:auto}
    .dd-item{width:100%;display:flex;align-items:center;justify-content:space-between;gap:10px;background:transparent;border:0;border-radius:5px;color:var(--tx-e2e8f0, #e2e8f0);padding:9px 10px;font-size:13px;cursor:pointer;text-align:left}
    .dd-item:hover:not(:disabled){background:var(--surface)}.dd-item.active{background:var(--surface);box-shadow:inset 3px 0 0 #16d6a4}
    .dd-item:disabled{cursor:not-allowed;opacity:.45}
    .dd-item .sub{display:block;color:var(--text-muted);font-size:10.5px;margin-top:2px}
    .check{width:15px;height:15px;border:1.5px solid var(--border-strong);border-radius:3px;display:inline-flex;align-items:center;justify-content:center;font-size:11px;flex:0 0 auto}
    .check.on{background:var(--bg-16d6a4, #16d6a4);border-color:var(--bd-16d6a4, #16d6a4);color:var(--tx-04221a, #04221a)}
    .roles-now{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:10px;font-size:11px;color:var(--text-muted)}

    /* Failover */
    .fo-list{display:flex;flex-wrap:wrap;gap:6px;margin-top:6px;min-height:28px}
    .fo-chip{display:inline-flex;align-items:center;gap:6px;border:1px solid var(--bd-1d4ed8, #1d4ed8);background:var(--bg-0b1a3a, #0b1a3a);color:var(--tx-bfdbfe, #bfdbfe);border-radius:6px;padding:4px 8px;font-size:11px;font-weight:700;cursor:grab;user-select:none}
    .fo-chip.dragging{opacity:.4}.fo-chip .n{color:var(--tx-60a5fa, #60a5fa)}.fo-chip button{background:none;border:0;color:var(--tx-93c5fd, #93c5fd);cursor:pointer;font-size:12px;padding:0 2px}
    .fo-sugg{background:none;border:1px dashed var(--border-strong);color:var(--tx-9dc6ff, #9dc6ff);border-radius:6px;padding:4px 8px;font-size:11px;font-weight:700;cursor:pointer}

    /* Auth form */
    .auth{margin-top:16px;border:1px solid var(--border-strong);border-radius:8px;padding:16px;background:var(--bga-020617-35, rgba(2,6,23,.35))}
    .note{border:1px solid var(--bd-1e3a8a, #1e3a8a);background:var(--bg-0b1730, #0b1730);border-radius:7px;padding:12px 14px;margin:12px 0 14px;font-size:12px;line-height:1.5;color:var(--tx-c7dafc, #c7dafc)}
    .note .note-title{font-size:10.5px;font-weight:800;letter-spacing:.08em;text-transform:uppercase;color:var(--tx-93c5fd, #93c5fd);margin-bottom:4px}
    .note .row{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-top:6px}
    .note code{background:var(--bg-deep);border:1px solid var(--border);border-radius:4px;padding:1px 6px;font-size:11px;color:var(--tx-e2e8f0, #e2e8f0);overflow-wrap:anywhere}

    /* Saved connections: a grid, not a table, so a row can become a card on a phone. */
    .conn{border:1px solid var(--border);border-radius:7px;overflow:hidden}
    .conn-row{display:grid;grid-template-columns:minmax(0,1.25fr) minmax(0,1fr) minmax(0,1.5fr) minmax(0,.75fr) minmax(0,1fr) minmax(0,1.35fr) minmax(0,1.7fr);gap:10px;align-items:center;padding:10px 12px;border-bottom:1px solid var(--border);font-size:12px}
    .conn-row:last-child{border-bottom:0}
    .conn-head{background:var(--surface);color:var(--tx-c8d8ef, #c8d8ef);font-size:10.5px;font-weight:800;text-transform:uppercase;letter-spacing:.04em}
    .conn-head .cell{white-space:normal}
    .cell{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    .cell.wrap{white-space:normal}
    .cell .small{display:block;color:var(--text-muted);font-size:10.5px;overflow:hidden;text-overflow:ellipsis}
    .cell-actions{display:flex;gap:5px;flex-wrap:wrap;overflow:visible}
    .conn-row.editing{background:rgba(22,214,164,.06);box-shadow:inset 3px 0 0 #16d6a4}

    @media(max-width:1100px){.stats{grid-template-columns:repeat(2,minmax(0,1fr))}}
    @media(max-width:720px){
      .page{padding:14px}.stats,.panel-grid,.filters{grid-template-columns:1fr}
      .conn{border:0;display:flex;flex-direction:column;gap:10px}
      .conn-head{display:none}
      .conn-row{grid-template-columns:1fr;gap:7px;border:1px solid var(--border);border-radius:8px;background:var(--surface-sunken)}
      .conn-row:last-child{border-bottom:1px solid var(--border)}
      .cell{white-space:normal;display:flex;gap:10px;align-items:baseline}
      .cell::before{content:attr(data-label);flex:0 0 104px;color:var(--text-muted);font-size:10px;font-weight:800;text-transform:uppercase}
      .cell-actions::before{display:none}
    }
  `],
  template: `
<div class="page">
  <section class="hero">
    <div class="eyebrow">Broker Auth</div>
    <h1>Broker Connect</h1>
    <p class="subtle">
      Pick a broker and what it should do, enter the details that broker asks for, then Authenticate.
      Keep Read-Only mode enabled until you are ready for real orders.
    </p>
    <div class="stats">
      <div class="stat"><div class="label">Supported Brokers</div><div class="value">{{ supportedBrokers.length }}</div></div>
      <div class="stat"><div class="label">Saved Connections</div><div class="value">{{ myBrokers.length }}</div></div>
      <div class="stat"><div class="label">Verified</div><div class="value">{{ verifiedCount }}</div></div>
      <div class="stat"><div class="label">Selected Broker</div><div class="value">{{ selectedBrokerMeta?.name || '-' }}</div></div>
    </div>
  </section>

  <div class="notice warn" style="margin-bottom:16px;">
    <span>!</span>
    <span>
      Broker connection can enable real money trading. TradeRakshak is not a SEBI registered advisor.
      Use Read-Only mode for data-only access unless you fully understand the risk.
    </span>
  </div>
  @if (pageError() && !selectedBrokerMeta) {
    <div class="notice danger" style="margin-bottom:16px;"><span>x</span><span>{{ pageError() }}</span></div>
  }
  @if (pageSuccess() && !selectedBrokerMeta) {
    <div class="notice success" style="margin-bottom:16px;"><span>ok</span><span>{{ pageSuccess() }}</span></div>
  }

  <!-- Broker Roles: choose a broker, choose what it does, then its authentication form opens. -->
  <section class="section" id="broker-roles">
    <div class="section-header">
      <div>
        <h2>Broker Roles</h2>
        <p class="subtle">Choose a broker and the activity it should handle. Each activity works on its own, and one broker can take more than one.</p>
      </div>
      <button class="btn ghost" (click)="reload()">Refresh</button>
    </div>

    <div class="filters">
      <!-- Filter 1: Broker -->
      <div class="field">
        <label class="label">Broker</label>
        <div class="dd" (click)="$event.stopPropagation()">
          <button type="button" class="dd-btn" (click)="toggleMenu('broker')" [attr.aria-expanded]="openMenu === 'broker'">
            @if (selectedBrokerMeta) {
              <span style="display:flex;align-items:center;gap:8px;min-width:0;">
                <span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">{{ selectedBrokerMeta.name }}</span>
                <span [class]="'chip ' + statusClass(statusOf(selectedBrokerMeta.id))">{{ statusOf(selectedBrokerMeta.id) }}</span>
              </span>
            } @else {
              <span class="placeholder">Select a broker</span>
            }
            <span class="caret">&#9662;</span>
          </button>
          @if (openMenu === 'broker') {
            <div class="dd-menu" role="listbox">
              @for (b of supportedBrokers; track b.id) {
                <button type="button" class="dd-item" [class.active]="b.id === selectedBrokerId" (click)="chooseBroker(b.id)">
                  <span style="min-width:0;">
                    {{ b.name }}
                    @if (!activitiesFor(b.id).length) { <span class="sub">No working adapter yet - login can be saved, no activity</span> }
                    @else { <span class="sub">{{ activityShortList(b.id) }}</span> }
                  </span>
                  <span [class]="'chip ' + statusClass(statusOf(b.id))">{{ statusOf(b.id) }}</span>
                </button>
              }
              @if (!supportedBrokers.length) { <div class="hint" style="padding:10px;">The broker list could not be loaded from the server.</div> }
            </div>
          }
        </div>
      </div>

      <!-- Filter 2: Activity (one broker may take several) -->
      <div class="field">
        <label class="label">Activity</label>
        <div class="dd" (click)="$event.stopPropagation()">
          <button type="button" class="dd-btn" (click)="toggleMenu('activity')" [disabled]="!selectedBrokerId"
                  [attr.aria-expanded]="openMenu === 'activity'">
            @if (selectedActivities.size) {
              <span style="overflow:hidden;text-overflow:ellipsis;white-space:nowrap;">{{ selectedActivityLabel() }}</span>
            } @else {
              <span class="placeholder">{{ !selectedBrokerId ? 'Select a broker first' : (activitiesFor(selectedBrokerId).length ? 'Select one or more activities' : 'No activity available for this broker') }}</span>
            }
            <span class="caret">&#9662;</span>
          </button>
          @if (openMenu === 'activity') {
            <div class="dd-menu" role="listbox" aria-multiselectable="true">
              @for (a of activities; track a.key) {
                @let can = supports(selectedBrokerId, a.key);
                @let held = holds(selectedBrokerId, a.key);
                <button type="button" class="dd-item" [disabled]="!can || held" (click)="toggleActivity(a.key)"
                        [title]="!can ? (selectedBrokerMeta?.name + ' does not support ' + a.label + ' in this application yet.')
                                : held ? 'Already assigned to this broker. To move it, assign it to another broker.' : ''">
                  <span style="display:flex;gap:10px;align-items:flex-start;min-width:0;">
                    <span class="check" [class.on]="selectedActivities.has(a.key)">{{ selectedActivities.has(a.key) ? '✓' : '' }}</span>
                    <span style="min-width:0;">{{ a.label }}<span class="sub">{{ a.hint }}</span></span>
                  </span>
                  @if (!can) { <span class="chip">Not supported</span> }
                  @else if (held) { <span class="chip ok">Current</span> }
                  @else if (brokerFor(a.key)) { <span class="chip">now {{ brokerName(brokerFor(a.key)) }}</span> }
                </button>
              }
            </div>
          }
        </div>
      </div>

      <!-- Failover order: its own field, saved on its own. -->
      <div class="field full">
        <label class="label">Failover order <span class="subtle" style="font-weight:600;">(backups for live data and backfill, comma separated)</span></label>
        <input class="input" [(ngModel)]="failoverText" (ngModelChange)="onFailoverText($event)" placeholder="e.g. zerodha, upstox" />
        <div class="fo-list" (dragover)="$event.preventDefault()">
          @for (k of failoverList; track k; let i = $index) {
            <span class="fo-chip" draggable="true" [class.dragging]="dragIndex === i"
                  (dragstart)="dragIndex = i" (dragend)="dragIndex = null"
                  (dragover)="$event.preventDefault()" (drop)="dropFailover(i)"
                  title="Drag to change the order">
              <span class="n">{{ i + 1 }}</span>{{ brokerName(k) }}
              <button type="button" (click)="removeFailover(i)" title="Remove">&times;</button>
            </span>
          }
          @for (k of failoverSuggestions(); track k) {
            <button type="button" class="fo-sugg" (click)="addFailover(k)" title="Saved connection with a live data or backfill adapter">+ {{ brokerName(k) }}</button>
          }
          @if (!failoverList.length && !failoverSuggestions().length) {
            <span class="hint">No other connected broker can back up live data or backfill yet.</span>
          }
        </div>
        <div style="display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin-top:6px;">
          <button class="btn ghost sm" type="button" (click)="saveFailoverOnly()" [disabled]="rolesSaving">{{ rolesSaving ? 'Saving...' : 'Save failover order' }}</button>
          <span class="hint">Drag to reorder, or type it. Orders never fail over: a timed-out order may already have been accepted, and re-sending it elsewhere would open the position twice.</span>
        </div>
      </div>
    </div>

    <div class="roles-now">
      <span>Now:</span>
      @for (a of activities; track a.key) {
        <span class="chip info">{{ a.short }} &rarr; {{ brokerName(brokerFor(a.key)) || '-' }}</span>
      }
      @if (rolesMessage) { <span [style.color]="rolesError ? 'var(--tx-f87171, #f87171)' : 'var(--tx-86efac, #86efac)'">{{ rolesMessage }}</span> }
    </div>

    <!-- Required Authentication Details: once a broker and its activity are chosen. -->
    @if (selectedBrokerMeta && (selectedActivities.size || !activitiesFor(selectedBrokerId).length)) {
      <div class="auth">
        <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;">
          <div>
            <div class="eyebrow">Required Authentication Details</div>
            <h3>{{ selectedBrokerMeta.name }}
              @if (selectedActivities.size) { <span class="subtle" style="font-size:12px;font-weight:600;"> &middot; {{ selectedActivityLabel() }}</span> }
            </h3>
          </div>
          <span [class]="'chip ' + statusClass(statusOf(selectedBrokerId))">{{ statusOf(selectedBrokerId) }}</span>
        </div>

        <div class="note">
          <div class="note-title">Note</div>
          <div>{{ selectedBrokerMeta.description }}
            @if (selectedBrokerMeta.docs_url) {
              <a [href]="selectedBrokerMeta.docs_url" target="_blank" rel="noopener" style="color:var(--tx-93c5fd, #93c5fd);font-weight:800;margin-left:6px;">API docs</a>
            }
          </div>
          <div class="row">
            @if (selectedBrokerMeta.requires_daily_token) {
              <span class="chip warn">Daily Token</span>
              <span>The access token expires every day; enter a fresh one (or re-authenticate) each trading morning.</span>
            } @else {
              <span class="chip ok">No daily token entry</span>
              <span>{{ isDhanSelected() ? 'The access token is generated from your PIN and TOTP when you press Authenticate.' : 'The token does not need to be typed in every day.' }}</span>
            }
          </div>
          @if (selectedBrokerMeta.oauth_url) {
            <div class="row"><span class="chip info">Redirect URI</span>
              <span>Log in at <code>{{ selectedBrokerMeta.oauth_url }}</code> and use the same redirect URI that is registered in your broker app.</span>
            </div>
          }
          @if (!activitiesFor(selectedBrokerId).length) {
            <div class="row"><span class="chip">No working adapter yet</span>
              <span>The login can be saved, but this broker cannot take an activity until the application supports it.</span>
            </div>
          }
        </div>

        <div class="panel-grid">
          <div class="field">
            <label class="label">Client ID / User Name <span class="req">*</span></label>
            <input class="input" [(ngModel)]="form.clientId" (ngModelChange)="autoSaveField()" [placeholder]="clientIdPlaceholder()" autocomplete="off" />
            <div class="hint">The login ID, client code or user name issued by {{ selectedBrokerMeta.name }}.
              @if (selectedConnection && autoSaveLabel()) {
                <span [style.color]="autoSaveState === 'error' ? 'var(--tx-ef4444, #ef4444)' : 'var(--tx-22c55e, #22c55e)'"> &middot; {{ autoSaveLabel() }}</span>
              }
            </div>
          </div>

          @if (needsField('api_key')) {
            <div class="field">
              <label class="label">API Key <span class="req">*</span></label>
              <input class="input" [(ngModel)]="form.apiKey" placeholder="Enter API key" autocomplete="off" />
              <div class="hint">From the broker developer portal or API settings page.</div>
            </div>
          }

          @if (needsField('api_secret')) {
            <div class="field">
              <label class="label">API Secret <span class="req">*</span></label>
              <div class="input-wrap">
                <input class="input" [(ngModel)]="form.apiSecret" [type]="reveal.apiSecret ? 'text' : 'password'"
                       [placeholder]="selectedConnection?.has_api_secret ? 'Saved (hidden) - leave blank to keep' : 'Enter API secret'" autocomplete="new-password" />
                <button type="button" class="eye" (click)="reveal.apiSecret = !reveal.apiSecret">{{ reveal.apiSecret ? 'Hide' : 'Show' }}</button>
              </div>
            </div>
          }

          @if (showAccessTokenField()) {
            <div class="field">
              <label class="label">Access Token</label>
              <div class="input-wrap">
                <input class="input" [(ngModel)]="form.accessToken" [type]="reveal.accessToken ? 'text' : 'password'"
                       [placeholder]="selectedConnection?.access_token ? 'Saved (hidden) - leave blank to keep' : 'Enter access / session token'" autocomplete="new-password" />
                <button type="button" class="eye" (click)="reveal.accessToken = !reveal.accessToken">{{ reveal.accessToken ? 'Hide' : 'Show' }}</button>
              </div>
              <div class="hint">Needed to connect. Paste today's token, then Authenticate.</div>
            </div>
          }

          @if (isDhanSelected()) {
            <div class="field">
              <label class="label">Dhan PIN <span class="req">*</span></label>
              <div class="input-wrap">
                <input class="input" [(ngModel)]="form.dhanPin" (ngModelChange)="autoSaveField()" [type]="reveal.dhanPin ? 'text' : 'password'"
                       [placeholder]="selectedConnection?.has_dhan_pin ? 'Saved (hidden) - leave blank to keep' : 'Enter Dhan PIN'" autocomplete="new-password" />
                <button type="button" class="eye" (click)="reveal.dhanPin = !reveal.dhanPin">{{ reveal.dhanPin ? 'Hide' : 'Show' }}</button>
              </div>
              <div class="hint" style="display:flex;align-items:center;gap:8px;flex-wrap:wrap;">
                <label style="display:flex;align-items:center;gap:5px;cursor:pointer;">
                  <input type="checkbox" [(ngModel)]="rememberPin" (ngModelChange)="autoSaveField()" /> Remember this PIN
                </label>
                <span>{{ rememberPin ? 'Stored encrypted so you do not retype it each time.' : 'Used once to generate the token, then discarded.' }}</span>
              </div>
            </div>
            <div class="field">
              <label class="label">Current TOTP <span class="subtle" style="font-size:11px;">(optional)</span></label>
              <div class="input-wrap">
                <input class="input" [(ngModel)]="form.currentTotp" [type]="reveal.currentTotp ? 'text' : 'password'" placeholder="6-digit code from your authenticator" inputmode="numeric" autocomplete="one-time-code" />
                <button type="button" class="eye" (click)="reveal.currentTotp = !reveal.currentTotp">{{ reveal.currentTotp ? 'Hide' : 'Show' }}</button>
              </div>
              <div class="hint">The 6-digit code on your authenticator. Used once by Authenticate. Leave blank when the TOTP Secret is saved - the code is generated from it.</div>
            </div>
          }

          @if (needsField('totp_secret')) {
            <div class="field">
              <label class="label">TOTP Secret @if (totpIsRequired()) { <span class="req">*</span> }</label>
              <div class="input-wrap">
                <input class="input" [(ngModel)]="form.totpSecret" [type]="reveal.totpSecret ? 'text' : 'password'"
                       [placeholder]="selectedConnection?.has_totp_secret ? 'Saved (hidden) - leave blank to keep' : 'Enter TOTP secret (the key behind the QR code)'" autocomplete="new-password" />
                <button type="button" class="eye" (click)="reveal.totpSecret = !reveal.totpSecret">{{ reveal.totpSecret ? 'Hide' : 'Show' }}</button>
              </div>
              <div class="hint">The long key (letters A-Z and digits 2-7) shown as text with the QR code when TOTP is set up in Dhan - not the 6-digit code. Stored encrypted.</div>
            </div>
          }

          @if (selectedBrokerMeta.oauth_url) {
            <div class="field full">
              <label class="label">Redirect URI</label>
              <input class="input" [(ngModel)]="form.redirectUri" placeholder="Redirect URL configured in your broker app" autocomplete="off" />
            </div>
          }

          <div class="field full">
            <label class="label">Trading Permission</label>
            <select class="input" [(ngModel)]="form.readOnly">
              <option [ngValue]="true">Read-Only: data access only</option>
              <option [ngValue]="false">Trading Enabled: can place real orders</option>
            </select>
          </div>
        </div>

        @if (!form.readOnly) {
          <div class="notice danger" style="margin-top:12px;">
            <span>!</span><span>Trading Enabled can send real buy and sell orders to the broker account. Real money can be used.</span>
          </div>
        }
        @if (selectedConnection?.verification_msg) {
          <div class="notice" style="margin-top:12px;"><span>i</span><span>Last check: {{ selectedConnection?.verification_msg }}</span></div>
        }
        @if (selectedConnection && needsReauth(selectedConnection)) {
          <div class="notice danger" style="margin-top:12px;">
            <span>!</span>
            <span>Authentication has expired or is not verified yet.
              {{ isDhanSelected() ? 'Press Authenticate to generate a new token from the saved PIN and TOTP Secret (or a current TOTP).' : 'Enter a fresh access token, then Authenticate.' }}</span>
          </div>
        }
        @if (pageError()) {
          <div class="notice danger" style="margin-top:12px;"><span>x</span><span>{{ pageError() }}</span></div>
        }
        @if (pageSuccess()) {
          <div class="notice success" style="margin-top:12px;"><span>ok</span><span>{{ pageSuccess() }}</span></div>
        }

        <div class="actions">
          <button class="btn ghost" type="button" (click)="resetSelectedForm()">Clear</button>
          <button class="btn green" type="button" (click)="verifySelected()" [disabled]="verifyingId() !== null || saving() || rolesSaving"
                  title="Saves anything typed above, then connects to the broker">
            @if (selectedConnection && verifyingId() === selectedConnection.id) { <span class="spin"></span> Authenticating }
            @else { Authenticate }
          </button>
          <button class="btn primary" type="button" (click)="saveAll()" [disabled]="saving() || rolesSaving">
            @if (saving() || rolesSaving) { <span class="spin"></span> Saving } @else { Save }
          </button>
        </div>
      </div>
    } @else if (selectedBrokerMeta) {
      <div class="notice" style="margin-top:14px;">Choose an activity for {{ selectedBrokerMeta.name }} to open its authentication details.</div>
    } @else {
      <div class="notice" style="margin-top:14px;">Select a broker, then its activity, to enter the authentication details that broker needs.</div>
    }
  </section>

  <section class="section">
    <div class="section-header">
      <div>
        <h2>Saved Broker Connections</h2>
        <p class="subtle">Available to the rest of the application after verification.</p>
      </div>
    </div>

    @if (myBrokers.length === 0) {
      <div class="notice">No broker connections saved yet.</div>
    } @else {
      <div class="conn" role="table">
        <div class="conn-row conn-head" role="row">
          <div class="cell">Broker</div><div class="cell">Client ID</div><div class="cell">Roles</div>
          <div class="cell">Failover Priority</div><div class="cell">Status</div>
          <div class="cell">Token Expiry / Last Verified</div><div class="cell">Actions</div>
        </div>
        @for (b of myBrokers; track b.id) {
          <div class="conn-row" role="row" [class.editing]="b.broker_name === selectedBrokerId">
            <div class="cell" data-label="Broker" [title]="b.broker_label">
              <strong style="color:var(--tx-ffffff, #fff);">{{ b.broker_label }}</strong>
            </div>
            <div class="cell" data-label="Client ID" [title]="b.client_id || ''">{{ b.client_id || '-' }}</div>
            <div class="cell wrap" data-label="Roles">
              <span class="chips">
                @for (a of activities; track a.key) {
                  @if (holds(b.broker_name, a.key)) { <span class="chip info">{{ a.short }}</span> }
                }
                @if (!heldActivities(b.broker_name).length) { <span class="subtle" style="font-size:11px;">-</span> }
              </span>
            </div>
            <div class="cell" data-label="Failover">{{ failoverRank(b.broker_name) }}</div>
            <div class="cell wrap" data-label="Status">
              <span class="chips">
                <span [class]="'chip ' + statusClass(statusOf(b.broker_name))">{{ statusOf(b.broker_name) }}</span>
                <span [class]="Number(b.read_only) ? 'chip' : 'chip danger'">{{ Number(b.read_only) ? 'Read-Only' : 'Trading' }}</span>
                @if (!Number(b.is_active)) { <span class="chip danger">Disabled</span> }
              </span>
            </div>
            <div class="cell" data-label="Expiry / Verified" [title]="b.verification_msg || ''">
              {{ formatStamp(b.token_expiry) || '-' }}
              <span class="small">verified {{ formatStamp(b.last_verified) || 'never' }}</span>
            </div>
            <div class="cell cell-actions" data-label="Actions">
              <button class="btn ghost sm" (click)="editBroker(b)">Edit</button>
              <button class="btn green sm" (click)="b.broker_name === selectedBrokerId ? verifySelected() : verifyBroker(b)" [disabled]="verifyingId() !== null">
                @if (verifyingId() === b.id) { <span class="spin"></span> } @else { Authenticate }
              </button>
              <button class="btn ghost sm" (click)="toggleActive(b)" [title]="Number(b.is_active) ? 'Stop the application using this login' : 'Use this login again'">{{ Number(b.is_active) ? 'Disable' : 'Enable' }}</button>
              <button class="btn red sm" (click)="deleteBroker(b)">Delete</button>
            </div>
          </div>
        }
      </div>
    }
  </section>
</div>
  `
})
export class BrokerComponent implements OnInit {
  readonly Number = Number;
  readonly activities = ACTIVITIES;

  saving = signal(false);
  verifyingId = signal<number | null>(null);
  pageError = signal('');
  pageSuccess = signal('');
  reveal = { apiSecret: false, accessToken: false, dhanPin: false, currentTotp: false, totpSecret: false };

  myBrokers: MyBroker[] = [];
  supportedBrokers: BrokerMeta[] = [];
  selectedBrokerId = '';
  selectedActivities = new Set<RoleKey>();
  openMenu: 'broker' | 'activity' | null = null;

  form: BrokerForm = this.emptyForm();

  /** Brokers with a working adapter and the roles each can take (GET /broker/providers). */
  providers: { key: string; name: string; roles: string[] }[] = [];
  roles: Record<RoleField, string> = { tradingBroker: 'dhan', marketDataBroker: 'dhan', backfillBroker: 'dhan' };
  failoverList: string[] = [];
  /** The order the server holds; the Saved Connections column shows this, not unsaved edits. */
  savedFailover: string[] = [];
  failoverText = '';
  dragIndex: number | null = null;
  rolesSaving = false;
  rolesMessage = '';
  rolesError = false;

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    this.loadSupportedBrokers();
    this.loadMyBrokers();
    this.loadRoles();
  }

  @HostListener('document:click')
  closeMenus(): void { this.openMenu = null; }

  toggleMenu(which: 'broker' | 'activity'): void {
    this.openMenu = this.openMenu === which ? null : which;
  }

  // ── Roles and failover ─────────────────────────────────────────────────────

  loadRoles(): void {
    this.api.get<any>('/broker/providers').subscribe({
      next: r => { this.providers = r?.data || []; },
      error: () => { this.providers = []; }
    });
    this.api.get<any>('/broker/preferences').subscribe({
      next: r => {
        const p = r?.data || {};
        this.roles = {
          tradingBroker: p.tradingBroker || 'dhan',
          marketDataBroker: p.marketDataBroker || 'dhan',
          backfillBroker: p.backfillBroker || 'dhan'
        };
        this.savedFailover = (p.failoverOrder || []).map((x: string) => String(x).toLowerCase());
        this.failoverList = [...this.savedFailover];
        this.failoverText = this.failoverList.join(', ');
      }
    });
  }

  /** Activities the broker's adapter can take; none when it has no adapter. */
  activitiesFor(brokerId: string): RoleKey[] {
    const p = this.providers.find(x => x.key === brokerId);
    return ACTIVITIES.filter(a => (p?.roles || []).includes(a.key)).map(a => a.key);
  }

  supports(brokerId: string, role: RoleKey): boolean { return this.activitiesFor(brokerId).includes(role); }

  brokerFor(role: RoleKey): string {
    const a = ACTIVITIES.find(x => x.key === role)!;
    return this.roles[a.field];
  }

  holds(brokerId: string, role: RoleKey): boolean { return !!brokerId && this.brokerFor(role) === brokerId; }

  heldActivities(brokerId: string): RoleKey[] { return ACTIVITIES.filter(a => this.holds(brokerId, a.key)).map(a => a.key); }

  activityShortList(brokerId: string): string {
    return this.activitiesFor(brokerId).map(k => ACTIVITIES.find(a => a.key === k)!.short).join(' / ');
  }

  selectedActivityLabel(): string {
    return ACTIVITIES.filter(a => this.selectedActivities.has(a.key)).map(a => a.label).join(', ');
  }

  toggleActivity(role: RoleKey): void {
    if (!this.supports(this.selectedBrokerId, role) || this.holds(this.selectedBrokerId, role)) return;
    const next = new Set(this.selectedActivities);
    if (next.has(role)) next.delete(role); else next.add(role);
    this.selectedActivities = next;
  }

  brokerName(key: string): string {
    if (!key) return '';
    return this.supportedBrokers.find(b => b.id === key)?.name
      || this.providers.find(p => p.key === key)?.name || key;
  }

  failoverRank(brokerId: string): string {
    const i = this.savedFailover.indexOf(brokerId);
    return i < 0 ? '-' : '#' + (i + 1);
  }

  /** Active saved connections whose adapter can back up live data or backfill, not already listed. */
  failoverSuggestions(): string[] {
    return this.myBrokers
      .filter(b => Number(b.is_active) === 1)
      .map(b => b.broker_name)
      .filter((k, i, all) => all.indexOf(k) === i)
      .filter(k => !this.failoverList.includes(k))
      // A backup must be able to stand in for a primary it is not already.
      .filter(k => (['MARKET_DATA', 'BACKFILL'] as RoleKey[]).some(r => this.supports(k, r) && !this.holds(k, r)))
      .sort((a, b) => (this.statusOf(a) === 'Verified' ? 0 : 1) - (this.statusOf(b) === 'Verified' ? 0 : 1));
  }

  onFailoverText(text: string): void {
    this.failoverList = String(text || '').split(/[,\s]+/).map(x => x.trim().toLowerCase())
      .filter((x, i, all) => !!x && all.indexOf(x) === i);
  }

  private syncFailoverText(): void { this.failoverText = this.failoverList.join(', '); }

  addFailover(k: string): void { this.failoverList = [...this.failoverList, k]; this.syncFailoverText(); }

  removeFailover(i: number): void { this.failoverList = this.failoverList.filter((_, j) => j !== i); this.syncFailoverText(); }

  dropFailover(target: number): void {
    const from = this.dragIndex;
    this.dragIndex = null;
    if (from == null || from === target) return;
    const list = [...this.failoverList];
    const [moved] = list.splice(from, 1);
    list.splice(target, 0, moved);
    this.failoverList = list;
    this.syncFailoverText();
  }

  /** The existing PUT /broker/preferences: roles and failover order, validated by the server. */
  private putPreferences(roles: Record<RoleField, string>, done?: (ok: boolean) => void): void {
    this.rolesSaving = true;
    this.rolesMessage = '';
    this.rolesError = false;
    this.api.put<any>('/broker/preferences', { ...roles, failoverOrder: this.failoverList }).subscribe({
      next: () => {
        this.rolesSaving = false;
        this.rolesMessage = 'Roles saved. New orders, live data and backfills use these brokers.';
        this.loadRoles();
        done?.(true);
      },
      error: e => {
        this.rolesSaving = false;
        this.rolesError = true;
        this.rolesMessage = e?.error?.message || 'Could not save broker roles.';
        done?.(false);
      }
    });
  }

  saveFailoverOnly(): void { this.putPreferences({ ...this.roles }); }

  private rolesWithSelection(): Record<RoleField, string> {
    const next = { ...this.roles };
    for (const a of ACTIVITIES) if (this.selectedActivities.has(a.key)) next[a.field] = this.selectedBrokerId;
    return next;
  }

  private rolesChanged(next: Record<RoleField, string>): boolean {
    return ACTIVITIES.some(a => next[a.field] !== this.roles[a.field]);
  }

  // ── Broker selection ───────────────────────────────────────────────────────

  get selectedBrokerMeta(): BrokerMeta | undefined {
    return this.supportedBrokers.find(b => b.id === this.selectedBrokerId);
  }

  get selectedConnection(): MyBroker | undefined {
    return this.connectionFor(this.selectedBrokerId);
  }

  get verifiedCount(): number {
    return this.myBrokers.filter(b => this.statusOf(b.broker_name) === 'Verified').length;
  }

  statusOf(brokerId: string): BrokerStatus {
    const c = this.connectionFor(brokerId);
    if (!c) return 'Not Connected';
    if (this.isAuthExpired(c) || c.auth_status === 'expired') return 'Expired';
    if (Number(c.is_verified) === 1) return 'Verified';
    return 'Saved';
  }

  statusClass(s: BrokerStatus): string {
    return s === 'Verified' ? 'ok' : s === 'Expired' ? 'danger' : s === 'Saved' ? 'warn' : '';
  }

  chooseBroker(brokerId: string): void {
    this.openMenu = null;
    if (brokerId === this.selectedBrokerId) return;
    this.selectedBrokerId = brokerId;
    // The activities it already holds come pre-ticked; the rest are the user's choice.
    this.selectedActivities = new Set(this.heldActivities(brokerId));
    this.populateForm(brokerId);
    this.clearMessage();
  }

  editBroker(broker: MyBroker): void {
    this.selectedBrokerId = '';
    this.chooseBroker(broker.broker_name);
    this.setSuccess(`${broker.broker_label} is ready to edit.`);
    setTimeout(() => document.getElementById('broker-roles')?.scrollIntoView({ behavior: 'smooth', block: 'start' }));
  }

  reload(): void {
    this.loadSupportedBrokers();
    this.loadMyBrokers();
    this.loadRoles();
    this.setSuccess('Broker details refreshed.');
  }

  loadSupportedBrokers(): void {
    this.api.get<any>('/broker/list').subscribe({
      next: r => {
        this.supportedBrokers = r?.data || [];
        if (!this.supportedBrokers.length) this.setError('The broker list was not returned by the server.');
        this.ensureSelection();
      },
      error: () => {
        this.supportedBrokers = [];
        this.setError('The broker list could not be loaded from the server.');
      }
    });
  }

  loadMyBrokers(after?: () => void): void {
    this.api.get<any>('/broker/my').subscribe({
      next: r => {
        this.myBrokers = r?.data || [];
        this.ensureSelection();
        if (this.selectedBrokerId) this.populateForm(this.selectedBrokerId, true);
        after?.();
      },
      error: () => this.setError('Could not load your saved broker connections.')
    });
  }

  // ── Save / Authenticate (existing APIs) ──────────────────────────────────────────

  /** Remembering the PIN is opt-in: it is stored encrypted, same as the other secrets. */
  rememberPin = true;
  autoSaveState: 'idle' | 'saving' | 'saved' | 'error' = 'idle';
  private autoSaveTimer: any = null;

  /**
   * Saves Client ID and PIN shortly after typing stops, so they survive a reload without
   * having to press Save. Only for an already-saved connection; a new one goes through Save.
   */
  autoSaveField(): void {
    if (!this.selectedConnection || !this.form.brokerName) return;
    if (this.autoSaveTimer) clearTimeout(this.autoSaveTimer);
    this.autoSaveTimer = setTimeout(() => this.runAutoSave(), 1200);
  }

  private runAutoSave(): void {
    if (this.saving()) return;
    this.autoSaveState = 'saving';
    this.api.post<any>('/broker/save', {
      brokerName: this.form.brokerName,
      clientId: this.form.clientId,
      apiKey: this.form.apiKey,
      apiSecret: '',
      accessToken: '',
      totpSecret: '',
      dhanPin: this.rememberPin ? (this.form.dhanPin || '') : '',
      redirectUri: this.form.redirectUri,
      readOnly: this.form.readOnly
    }).subscribe({
      next: r => {
        this.autoSaveState = r.success === false ? 'error' : 'saved';
        if (this.autoSaveState === 'saved') setTimeout(() => { this.autoSaveState = 'idle'; }, 2500);
      },
      error: () => { this.autoSaveState = 'error'; }
    });
  }

  autoSaveLabel(): string {
    switch (this.autoSaveState) {
      case 'saving': return 'Saving...';
      case 'saved':  return 'Saved';
      case 'error':  return 'Not saved - press Save';
      default:       return '';
    }
  }

  /** Anything typed that /broker/save would store. */
  private credentialsTyped(): boolean {
    const f = this.form, c = this.selectedConnection;
    if (!c) return true;
    return f.clientId !== (c.client_id || '') || f.apiKey !== (c.api_key || '') || !!f.apiSecret.trim()
      || !!f.accessToken.trim() || !!f.totpSecret.trim() || !!f.dhanPin.trim() || !!f.redirectUri.trim()
      || f.readOnly !== (Number(c.read_only) === 1);
  }

  /**
   * Save: the login through the existing POST /broker/save (secrets left blank keep what is
   * stored), then the chosen activities through PUT /broker/preferences. Connecting is Authenticate's
   * job, so a Dhan TOTP is not spent by Save. `then` runs once everything is stored and the
   * saved connection has been re-read; Authenticate uses it to save typed details before connecting.
   */
  saveAll(then?: () => void): void {
    if (this.saving() || this.rolesSaving) return;
    if (!then) {
      const totpProblem = this.checkTotpSecret();
      if (totpProblem) { this.setError(totpProblem); return; }
    }
    const nextRoles = this.rolesWithSelection();
    const saveLogin = this.credentialsTyped();
    if (!saveLogin && !this.rolesChanged(nextRoles)) {
      this.setSuccess('Nothing has changed.');
      return;
    }
    if (saveLogin) {
      const validation = this.validateForm();
      if (validation) { this.setError(validation); return; }
    }
    const afterLogin = () => {
      if (!this.rolesChanged(nextRoles)) { this.saving.set(false); then?.(); return; }
      this.putPreferences(nextRoles, ok => {
        this.saving.set(false);
        if (ok) {
          this.setSuccess((saveLogin ? 'Login and roles saved. ' : 'Roles saved. ')
            + (then || this.statusOf(this.selectedBrokerId) === 'Verified' ? '' : 'Press Authenticate to connect.'));
          then?.();
        } else this.setError(this.rolesMessage);
      });
    };
    this.saving.set(true);
    this.clearMessage();
    if (!saveLogin) { afterLogin(); return; }
    this.api.post<any>('/broker/save', {
      brokerName: this.form.brokerName,
      clientId: this.form.clientId,
      apiKey: this.form.apiKey,
      apiSecret: this.isDhanSelected() ? '' : this.form.apiSecret,
      accessToken: this.isDhanSelected() ? '' : this.form.accessToken,
      totpSecret: this.form.totpSecret,
      dhanPin: this.rememberPin ? (this.form.dhanPin || '') : '',
      redirectUri: this.form.redirectUri,
      readOnly: this.form.readOnly
    }).subscribe({
      next: r => {
        if (r.success === false) {
          this.saving.set(false);
          this.setError(r.message || 'Broker credentials could not be saved.');
          return;
        }
        this.setSuccess(then
          ? (this.isDhanSelected() ? 'Dhan details saved. Generating token now.' : 'Broker credentials saved. Connecting with broker API now.')
          : 'Saved. Press Authenticate to connect.');
        this.form.apiSecret = ''; this.form.accessToken = ''; this.form.totpSecret = '';
        this.loadMyBrokers(afterLogin);
      },
      error: e => {
        this.saving.set(false);
        this.setError(this.apiError(e, 'Broker credentials could not be saved.'));
      }
    });
  }

  /**
   * Authenticate what is on the screen: details typed but not saved yet (a new TOTP Secret, a
   * changed Client ID, a first-time connection) are saved first, then the token is generated.
   */
  verifySelected(): void {
    if (this.saving() || this.rolesSaving || this.verifyingId() !== null) return;
    const totpProblem = this.checkTotpSecret();
    if (totpProblem) { this.setError(totpProblem); return; }
    if (this.credentialsTyped()) {
      this.saveAll(() => {
        const saved = this.selectedConnection;
        if (saved) this.verifyBroker(saved);
        else this.setError('The connection was not found after saving. Press Refresh and try again.');
      });
      return;
    }
    const c = this.selectedConnection;
    if (!c) { this.setError('Fill in the details above, then Authenticate.'); return; }
    this.verifyBroker(c);
  }

  private generateDhanToken(broker: MyBroker): void {
    this.api.post<any>(`/broker/dhan/generate-token/${broker.id}`, {
      pin: this.form.dhanPin,
      totp: this.form.currentTotp
    }).subscribe({
      next: r => {
        this.verifyingId.set(null);
        if (r.success === false || r.data?.verified === false) {
          this.setError(r.message || 'Dhan could not connect. Please check Client ID, PIN, and TOTP.');
        } else {
          this.setSuccess('Dhan connected. Token generated automatically.');
          if (!this.rememberPin) this.form.dhanPin = '';
          this.form.currentTotp = '';
        }
        this.loadMyBrokers();
      },
      error: e => {
        this.verifyingId.set(null);
        this.setError(this.apiError(e, 'Dhan could not connect. Please check Client ID, PIN, and TOTP.'));
        this.loadMyBrokers();
      }
    });
  }

  verifyBroker(broker: MyBroker): void {
    if (this.verifyingId() !== null || this.saving()) return; // one verify/connect at a time
    if (this.selectedBrokerId !== broker.broker_name) this.chooseBroker(broker.broker_name);
    if (broker.broker_name === 'dhan') {
      if (!this.form.dhanPin.trim() && !broker.has_dhan_pin) {
        this.setError('Enter the Dhan PIN (or save it with Remember this PIN), then Authenticate.');
        return;
      }
      if (!this.form.currentTotp.trim() && !broker.has_totp_secret) {
        this.setError('Enter the current TOTP, or the TOTP Secret, then Authenticate.');
        return;
      }
      this.verifyingId.set(broker.id);
      this.clearMessage();
      this.generateDhanToken(broker);
      return;
    }
    if (this.needsReauth(broker) && broker.broker_meta?.required_fields?.includes('access_token') && !broker.access_token) {
      this.setError(`Enter a fresh access token for ${broker.broker_label}, then Authenticate.`);
      return;
    }
    this.verifyingId.set(broker.id);
    this.clearMessage();
    this.api.post<any>(`/broker/verify/${broker.id}`, {}).subscribe({
      next: r => {
        this.verifyingId.set(null);
        if (r.success === false || r.data?.verified === false || r.data?.requiresReauth) {
          this.setError(r.message || `${broker.broker_label} authentication needs renewal. Update the token and Authenticate again.`);
        } else {
          this.setSuccess(r.message || `${broker.broker_label} connected successfully.`);
        }
        this.loadMyBrokers();
      },
      error: e => {
        this.verifyingId.set(null);
        this.setError(e.error?.message || `${broker.broker_label} verification failed.`);
      }
    });
  }

  /** Guards a double-click, which would otherwise toggle twice and land back where it started. */
  togglingId: number | null = null;

  toggleActive(broker: MyBroker): void {
    if (this.togglingId !== null) return;
    this.togglingId = broker.id;
    this.api.put<any>(`/broker/${broker.id}/toggle`, {}).subscribe({
      next: r => { this.togglingId = null; this.setSuccess(r.message || 'Broker status updated.'); this.loadMyBrokers(); },
      error: e => { this.togglingId = null; this.setError(e.error?.message || 'Broker status could not be changed.'); }
    });
  }

  deleteBroker(broker: MyBroker): void {
    if (!confirm(`Remove ${broker.broker_label} credentials? This cannot be undone.`)) return;
    this.api.delete<any>(`/broker/${broker.id}`).subscribe({
      next: r => {
        this.setSuccess(r.message || 'Broker connection deleted.');
        if (this.selectedBrokerId === broker.broker_name) this.form = this.emptyFormFor(broker.broker_name);
        this.loadMyBrokers();
      },
      error: e => this.setError(e.error?.message || 'Broker connection could not be deleted.')
    });
  }

  resetSelectedForm(): void {
    this.form = this.emptyFormFor(this.selectedBrokerId);
    this.reveal = { apiSecret: false, accessToken: false, dhanPin: false, currentTotp: false, totpSecret: false };
    this.clearMessage();
  }

  // ── Helpers ────────────────────────────────────────────────────────────────

  connectionFor(brokerId: string): MyBroker | undefined {
    return this.myBrokers.find(b => b.broker_name === brokerId);
  }

  needsField(field: string): boolean {
    return this.selectedBrokerMeta?.required_fields?.includes(field) ?? false;
  }

  isDhanSelected(): boolean { return this.selectedBrokerId === 'dhan'; }

  showAccessTokenField(): boolean { return this.needsField('access_token') && !this.isDhanSelected(); }

  isAuthExpired(broker: MyBroker | undefined): boolean {
    if (!broker) return false;
    if (broker.auth_expired === true) return true;
    const expiry = (broker.token_expiry || '').trim();
    if (!expiry) return false;
    const time = Date.parse(expiry.replace(' ', 'T'));
    return Number.isFinite(time) && time < Date.now();
  }

  needsReauth(broker: MyBroker | undefined): boolean {
    if (!broker) return false;
    return broker.requires_reauth === true || this.isAuthExpired(broker) || Number(broker.is_verified) !== 1;
  }

  totpIsRequired(): boolean {
    return this.selectedBrokerId === 'dhan' || this.selectedBrokerId === 'angel' || this.selectedBrokerId === 'shoonya';
  }

  /** "2026-12-07T10:39:15.692" / "2026-12-06 10:39:15" -> "07-Dec 10:39". */
  formatStamp(v: string | null | undefined): string {
    const s = String(v || '').trim();
    const m = s.match(/^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})/);
    if (!m) return s;
    const mon = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'][+m[2] - 1];
    return `${m[3]}-${mon} ${m[4]}:${m[5]}`;
  }

  clientIdPlaceholder(): string {
    const placeholders: Record<string, string> = {
      zerodha: 'Example: AB1234', upstox: 'Example: client12345', angel: 'Example: A123456',
      fyers: 'Example: XY12345', dhan: 'Example: 1000000001', shoonya: 'Example: FA12345',
      kotak: 'Example: 12345678', icici: 'Example: abc123'
    };
    return placeholders[this.selectedBrokerId] || 'Enter broker user name or client ID';
  }

  private ensureSelection(): void {
    if (this.selectedBrokerId && this.supportedBrokers.length
        && !this.supportedBrokers.some(b => b.id === this.selectedBrokerId)) {
      this.selectedBrokerId = '';
      this.selectedActivities = new Set();
      this.form = this.emptyForm();
    }
  }

  /** Saved values pre-filled; secrets are never sent back, their fields say "Saved (hidden)". */
  private populateForm(brokerId: string, keepTyped = false): void {
    const saved = this.connectionFor(brokerId);
    if (keepTyped && this.form.brokerName === brokerId) {
      if (saved) { this.form.clientId = this.form.clientId || saved.client_id || ''; }
      return;
    }
    if (saved) {
      this.form = {
        ...this.emptyFormFor(saved.broker_name),
        clientId: saved.client_id || '',
        apiKey: saved.api_key || '',
        readOnly: Number(saved.read_only) === 1
      };
      return;
    }
    this.form = this.emptyFormFor(brokerId);
  }

  /**
   * The TOTP Secret is the long base32 key behind the QR code; the server makes the 6-digit codes
   * from it. A 6-digit code typed there is the Current TOTP instead: it is moved across and used
   * once, never stored as the key (a stored code makes every later code wrong: "Invalid TOTP").
   */
  private checkTotpSecret(): string {
    const raw = (this.form.totpSecret || '').replace(/[\s-]+/g, '').toUpperCase();
    if (!raw) { this.form.totpSecret = ''; return ''; }
    if (/^\d{6}$/.test(raw)) {
      this.form.currentTotp = raw;
      this.form.totpSecret = '';
      return '';
    }
    if (!/^[A-Z2-7]{16,}=*$/.test(raw)) {
      return 'The TOTP Secret is the long key (letters A-Z and digits 2-7, usually 32 characters) shown with the QR code '
        + 'when TOTP is set up in Dhan - not the 6-digit code. Put a 6-digit code in Current TOTP.';
    }
    this.form.totpSecret = raw;
    return '';
  }

  /** The existing rules, now with Dhan's TOTP Secret as its own field. */
  private validateForm(): string {
    if (!this.selectedBrokerMeta || !this.form.brokerName) return 'Select a broker name first.';
    if (!this.form.clientId.trim()) return 'Client ID / User Name is required.';
    const c = this.selectedConnection;
    if (this.isDhanSelected()) {
      if (!c && !this.form.dhanPin.trim()) return 'Dhan PIN is required.';
      if (!c && !this.form.totpSecret.trim() && !this.form.currentTotp.trim()) return 'TOTP Secret is required.';
      return '';
    }
    if (this.needsField('api_key') && !this.form.apiKey.trim()) return 'API Key is required.';
    if (this.needsField('api_secret') && !c?.has_api_secret && !c && !this.form.apiSecret.trim()) {
      return 'API Secret is required for this broker.';
    }
    if (this.needsField('totp_secret') && this.totpIsRequired() && !c?.has_totp_secret && !this.form.totpSecret.trim()) {
      return 'TOTP Secret is required for this broker.';
    }
    return '';
  }

  private setError(message: string): void { this.pageSuccess.set(''); this.pageError.set(message); }

  private setSuccess(message: string): void { this.pageError.set(''); this.pageSuccess.set(message); }

  private clearMessage(): void { this.pageError.set(''); this.pageSuccess.set(''); }

  private emptyFormFor(brokerName: string): BrokerForm { return { ...this.emptyForm(), brokerName }; }

  private emptyForm(): BrokerForm {
    return { brokerName: '', clientId: '', apiKey: '', apiSecret: '', accessToken: '', totpSecret: '',
             currentTotp: '', dhanPin: '', redirectUri: '', readOnly: true };
  }

  private apiError(error: any, fallback: string): string {
    const message = error?.error?.message || error?.message || '';
    if (message) return message;
    if (error?.status === 401 || error?.status === 403) return 'Login session expired. Please log in again, then connect.';
    if (error?.status === 0) return 'Server connection failed. Please make sure TradeRakshak is running, then try again.';
    return fallback;
  }
}
