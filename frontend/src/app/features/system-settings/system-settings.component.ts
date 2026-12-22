import { Component, OnInit } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';

interface Setting {
  id: number;
  category: string;
  setting_key: string;
  setting_name: string;
  setting_value: string;
  data_type: string;
  default_value: string;
  min_value: string;
  max_value: string;
  description: string;
  is_editable: number;
  display_order: number;
  config_version: number;
  updated_at: string;
  editing?: boolean;
  editValue?: string;
}

interface AuditEntry {
  setting_key: string;
  category: string;
  old_value: string;
  new_value: string;
  changed_by: number;
  changed_by_name: string;
  ip_address: string;
  browser: string;
  reason: string;
  config_version: number;
  created_at: string;
}

@Component({
  selector: 'app-system-settings',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
<div class="p-4 md:p-6 space-y-4">
  <div class="flex items-center justify-between flex-wrap gap-2">
    <div>
      <h1 class="text-xl font-bold text-white">System Settings</h1>
      <p class="text-xs text-slate-400 mt-1">Centralized Configuration Management Engine &middot; v{{ configVersion }}</p>
    </div>
    <div class="flex gap-2 flex-wrap">
      <button (click)="refreshCache()" class="btn-sm bg-blue-600 hover:bg-blue-500">Refresh Cache</button>
      <button (click)="exportSettings()" class="btn-sm bg-green-700 hover:bg-green-600">Export</button>
      <label class="btn-sm bg-amber-700 hover:bg-amber-600 cursor-pointer">
        Import <input type="file" accept=".json" (change)="importFile($event)" class="hidden" />
      </label>
      @if (auth.isSuperAdmin()) {
        <button (click)="confirmResetAll()" class="btn-sm bg-red-600 hover:bg-red-500">Reset All</button>
      }
    </div>
  </div>

  @if (statusMsg) {
    <div class="px-3 py-2 rounded text-sm" [class]="statusType === 'success' ? 'bg-green-900/50 text-green-300 border border-green-700' : 'bg-red-900/50 text-red-300 border border-red-700'">
      {{ statusMsg }}
    </div>
  }

  <!-- Sub-menu tabs -->
  <div class="flex flex-wrap gap-1 border-b border-slate-700 pb-2">
    <button (click)="activeTab = 'settings'" [class.active-tab]="activeTab === 'settings'" class="tab-btn">Settings</button>
    <button (click)="activeTab = 'features'" [class.active-tab]="activeTab === 'features'" class="tab-btn">Feature Toggles</button>
    <button (click)="activeTab = 'markets'; loadMarkets()" [class.active-tab]="activeTab === 'markets'" class="tab-btn">Markets &amp; Segments</button>
    <button (click)="activeTab = 'attention'; loadAlertRules()" [class.active-tab]="activeTab === 'attention'" class="tab-btn">Attention Alerts</button>
    <button (click)="activeTab = 'audit'; loadAuditLog()" [class.active-tab]="activeTab === 'audit'" class="tab-btn">Audit Logs</button>
  </div>

  <!-- SETTINGS TAB -->
  @if (activeTab === 'settings') {
    <div class="flex flex-wrap gap-1 mb-3">
      <button (click)="selectedCategory = ''" [class.active-cat]="selectedCategory === ''" class="cat-btn">All</button>
      @for (cat of categories; track cat) {
        <button (click)="selectedCategory = cat" [class.active-cat]="selectedCategory === cat" class="cat-btn">
          {{ formatCategory(cat) }}
        </button>
      }
    </div>

    <div class="space-y-3">
      @for (cat of displayCategories; track cat) {
        <div class="panel">
          <div class="panel-header flex items-center justify-between">
            <span>{{ formatCategory(cat) }}</span>
            <div class="flex gap-2">
              <span class="text-xs text-slate-400">{{ getSettingsForCategory(cat).length }} settings</span>
              <button (click)="resetCategory(cat)" class="text-xs text-yellow-400 hover:text-yellow-300">Reset</button>
            </div>
          </div>
          <div class="overflow-x-auto">
            <table class="w-full text-xs">
              <thead>
                <tr class="text-slate-400 border-b border-slate-700">
                  <th class="text-left py-2 px-2 w-1/4">Setting</th>
                  <th class="text-left py-2 px-2 w-1/5">Value</th>
                  <th class="text-left py-2 px-2 w-1/12">Type</th>
                  <th class="text-left py-2 px-2 w-1/6">Range</th>
                  <th class="text-left py-2 px-2">Description</th>
                  <th class="text-center py-2 px-2 w-20">Action</th>
                </tr>
              </thead>
              <tbody>
                @for (s of getSettingsForCategory(cat); track s.setting_key) {
                  <tr class="border-b border-slate-800 hover:bg-slate-800/30">
                    <td class="py-2 px-2">
                      <div class="text-slate-200 font-medium">{{ s.setting_name }}</div>
                      <div class="text-slate-500 text-[10px] font-mono">{{ s.setting_key }}</div>
                    </td>
                    <td class="py-2 px-2">
                      @if (s.editing) {
                        @if (s.data_type === 'BOOLEAN') {
                          <select [(ngModel)]="s.editValue" class="input-sm w-full">
                            <option value="true">true</option>
                            <option value="false">false</option>
                          </select>
                        } @else {
                          <input [(ngModel)]="s.editValue" class="input-sm w-full"
                                 [type]="s.data_type === 'INTEGER' || s.data_type === 'DOUBLE' ? 'number' : 'text'"
                                 [step]="s.data_type === 'DOUBLE' ? '0.1' : '1'" />
                        }
                      } @else {
                        <span class="font-mono" [class]="s.setting_value !== s.default_value ? 'text-yellow-300' : 'text-slate-300'">
                          {{ s.setting_value }}
                        </span>
                        @if (s.setting_value !== s.default_value) {
                          <span class="text-[9px] text-slate-500 ml-1">(default: {{ s.default_value }})</span>
                        }
                      }
                    </td>
                    <td class="py-2 px-2 text-slate-500">{{ s.data_type }}</td>
                    <td class="py-2 px-2 text-slate-500">
                      @if (s.min_value || s.max_value) {
                        {{ s.min_value ?? '' }} – {{ s.max_value ?? '' }}
                      }
                    </td>
                    <td class="py-2 px-2 text-slate-500">{{ s.description }}</td>
                    <td class="py-2 px-2 text-center">
                      @if (s.is_editable) {
                        @if (s.editing) {
                          <div class="flex gap-1 justify-center">
                            <button (click)="saveSetting(s)" class="text-green-400 hover:text-green-300 text-xs">Save</button>
                            <button (click)="s.editing = false" class="text-slate-400 hover:text-slate-300 text-xs">Cancel</button>
                          </div>
                        } @else {
                          <button (click)="startEdit(s)" class="text-blue-400 hover:text-blue-300 text-xs">Edit</button>
                        }
                      } @else {
                        <span class="text-slate-500 text-[10px]">Locked</span>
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

  <!-- FEATURE TOGGLES TAB -->
  @if (activeTab === 'features') {
    <div class="panel">
      <div class="panel-header">Feature Toggles</div>
      <div class="overflow-x-auto">
        <table class="w-full text-xs">
          <thead>
            <tr class="text-slate-400 border-b border-slate-700">
              <th class="text-left py-2 px-3">Feature</th>
              <th class="text-center py-2 px-3 w-28">Status</th>
              <th class="text-center py-2 px-3 w-28">Action</th>
            </tr>
          </thead>
          <tbody>
            @for (ft of featureToggles; track ft.key) {
              <tr class="border-b border-slate-800">
                <td class="py-2 px-3 text-slate-200">{{ ft.label }}</td>
                <td class="py-2 px-3 text-center">
                  <span class="px-2 py-0.5 rounded text-[10px] font-bold"
                        [class]="ft.enabled ? 'bg-green-900/60 text-green-300' : 'bg-red-900/60 text-red-300'">
                    {{ ft.enabled ? 'ENABLED' : 'DISABLED' }}
                  </span>
                </td>
                <td class="py-2 px-3 text-center">
                  <button (click)="toggleFeature(ft)" class="text-xs"
                          [class]="ft.enabled ? 'text-red-400 hover:text-red-300' : 'text-green-400 hover:text-green-300'">
                    {{ ft.enabled ? 'Disable' : 'Enable' }}
                  </button>
                </td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    </div>
  }

  <!-- AUDIT LOG TAB -->
  <!-- MARKETS AND SEGMENTS TAB (V134). Which markets this platform works in. A disabled market is
       listed with its reason, never hidden, so it is clear WHY it cannot be used. -->
  @if (activeTab === 'markets') {
    <div class="space-y-4">
      <p class="text-xs text-slate-400">
        Which exchanges and segments this platform works in. Switching a market off removes it from
        the screener everywhere at once; it changes no calculation and no stored data.
        @if (!auth.isSuperAdmin()) { <b>You can see these but not change them.</b> }
      </p>

      @if (marketsLoading) { <div class="text-xs text-slate-500">Loading…</div> }
      @else if (marketsError) { <div class="text-xs" style="color:var(--danger-text)">{{ marketsError }}</div> }
      @else {
        @for (ex of exchanges; track ex.code) {
          <div class="rounded border border-slate-700 p-3" style="background:var(--surface)">
            <div class="flex items-center justify-between flex-wrap gap-2">
              <div>
                <span class="text-sm font-bold" style="color:var(--text)">{{ ex.code }}</span>
                <span class="text-xs text-slate-400 ml-2">{{ ex.name }}</span>
                <span class="text-[10px] text-slate-500 ml-2">{{ ex.country }} · {{ ex.currency }} · {{ ex.timezone }}</span>
              </div>
              <div class="flex items-center gap-2">
                <span class="text-[10px] px-2 py-0.5 rounded"
                      [style.background]="ex.is_enabled ? 'var(--success-soft, rgba(52,211,153,.15))' : 'var(--surface-raised)'"
                      [style.color]="ex.is_enabled ? 'var(--success-text)' : 'var(--text-muted)'">
                  {{ ex.is_enabled ? 'In use' : 'Not in use' }}
                </span>
                @if (auth.isSuperAdmin()) {
                  <button class="btn-sm" [class]="ex.is_enabled ? 'bg-red-600 hover:bg-red-500' : 'bg-green-700 hover:bg-green-600'"
                          [disabled]="marketsSaving" (click)="setExchange(ex)">
                    {{ ex.is_enabled ? 'Switch off' : 'Switch on' }}
                  </button>
                }
              </div>
            </div>
            @if (ex.note) { <div class="text-[11px] mt-1" style="color:var(--text-muted)">{{ ex.note }}</div> }

            <div class="mt-2 overflow-x-auto">
              <table class="w-full text-xs" style="min-width:560px">
                <thead><tr class="text-left" style="color:var(--text-muted)">
                  <th class="py-1 pr-3">Segment</th><th class="py-1 pr-3">In use</th>
                  <th class="py-1 pr-3">Scans can run</th><th class="py-1 pr-3">Session</th>
                  <th class="py-1 pr-3">F&amp;O</th><th class="py-1">Note</th>
                </tr></thead>
                <tbody>
                  @for (sg of segmentsOf(ex.code); track sg.code) {
                    <tr class="border-t border-slate-800">
                      <td class="py-1.5 pr-3 font-medium" style="color:var(--text)">{{ sg.label || sg.code }}</td>
                      <td class="py-1.5 pr-3">
                        @if (auth.isSuperAdmin()) {
                          <input type="checkbox" [checked]="sg.is_enabled" [disabled]="marketsSaving"
                                 (change)="setSegment(ex.code, sg, 'enabled', $event)"
                                 [attr.aria-label]="sg.code + ' in use'">
                        } @else { {{ sg.is_enabled ? 'Yes' : 'No' }} }
                      </td>
                      <td class="py-1.5 pr-3">
                        @if (auth.isSuperAdmin()) {
                          <input type="checkbox" [checked]="sg.scans_ready" [disabled]="marketsSaving || !sg.is_enabled"
                                 (change)="setSegment(ex.code, sg, 'scansReady', $event)"
                                 [attr.aria-label]="sg.code + ' scans can run'">
                        } @else { {{ sg.scans_ready ? 'Yes' : 'No' }} }
                      </td>
                      <td class="py-1.5 pr-3" style="color:var(--text-muted)">{{ sg.session_open }}–{{ sg.session_close }}</td>
                      <td class="py-1.5 pr-3" style="color:var(--text-muted)">{{ sg.supports_fno ? 'Yes' : 'No' }}</td>
                      <td class="py-1.5" style="color:var(--text-muted)">{{ sg.note || '—' }}</td>
                    </tr>
                  }
                  @if (!segmentsOf(ex.code).length) {
                    <tr><td colspan="6" class="py-2 text-center text-slate-500">No segment is configured for this market.</td></tr>
                  }
                </tbody>
              </table>
            </div>
          </div>
        }
      }
    </div>
  }

  @if (activeTab === 'attention') {
    <div class="space-y-4">
      <p class="text-xs text-slate-400">
        What the platform looks for in each reader's holdings, and tells them about after they sign
        in. Readers are shown the finding only - the stock, the figure and the date. The thresholds
        and look-backs on this page never reach a browser other than a Super Admin's.
        @if (!auth.isSuperAdmin()) { <b>You can see these but not change them.</b> }
      </p>

      @if (alertRulesLoading) { <div class="text-xs text-slate-500">Loading…</div> }
      @if (alertRulesError) { <div class="mk mk-down" role="alert" style="white-space:normal">{{ alertRulesError }}</div> }

      @for (r of alertRules; track r.rule_key) {
        <div class="panel">
          <div class="panel-header flex items-center justify-between flex-wrap gap-2">
            <span>{{ r.rule_name }}</span>
            <span class="text-xs text-slate-400">version {{ r.version }} · changed {{ r.updated_at }}</span>
          </div>
          <div class="p-3 grid gap-3" style="grid-template-columns:repeat(auto-fit,minmax(170px,1fr))">
            <label class="text-xs">
              <span class="block text-slate-400 mb-1">Switched on</span>
              <select class="input" [(ngModel)]="r.enabled" [disabled]="!auth.isSuperAdmin()">
                <option [ngValue]="true">Yes</option><option [ngValue]="false">No</option>
              </select>
            </label>
            <label class="text-xs">
              <span class="block text-slate-400 mb-1">How it is shown</span>
              <select class="input" [(ngModel)]="r.severity" [disabled]="!auth.isSuperAdmin()">
                <option value="INFO">For information</option>
                <option value="WARNING">Worth a look</option>
                <option value="CRITICAL">Needs attention</option>
              </select>
            </label>
            @if (r.rule_key !== 'CONSECUTIVE_LOSSES') {
              <label class="text-xs">
                <span class="block text-slate-400 mb-1">Threshold, per cent</span>
                <input class="input" type="number" step="0.01" [(ngModel)]="r.threshold_pct" [disabled]="!auth.isSuperAdmin()">
              </label>
              <label class="text-xs">
                <span class="block text-slate-400 mb-1">Trading sessions looked back</span>
                <input class="input" type="number" step="1" min="1" [(ngModel)]="r.period_days" [disabled]="!auth.isSuperAdmin()">
              </label>
            } @else {
              <label class="text-xs">
                <span class="block text-slate-400 mb-1">How many in a row</span>
                <input class="input" type="number" step="1" min="2" [(ngModel)]="r.loss_count" [disabled]="!auth.isSuperAdmin()">
              </label>
              <label class="text-xs">
                <span class="block text-slate-400 mb-1">Counted from</span>
                <select class="input" [(ngModel)]="r.basis" [disabled]="!auth.isSuperAdmin()">
                  <option value="CLOSES">Lower closes</option>
                  <option value="TRADES">Closed trades that lost</option>
                </select>
              </label>
            }
            <label class="text-xs">
              <span class="block text-slate-400 mb-1">Which stocks</span>
              <select class="input" [(ngModel)]="r.scope" [disabled]="!auth.isSuperAdmin()">
                <option value="HOLDINGS">The reader's holdings (broker and open journal trades)</option>
                <option value="UPLOADED">The reader's uploaded stocks</option>
                <option value="WATCHLIST">The reader's watchlist</option>
                <option value="LIST">A fixed list</option>
              </select>
            </label>
            @if (r.scope === 'LIST') {
              <label class="text-xs" style="grid-column:1/-1">
                <span class="block text-slate-400 mb-1">The list, separated by commas</span>
                <input class="input" [(ngModel)]="r.scope_list" [disabled]="!auth.isSuperAdmin()" placeholder="RELIANCE, TCS, INFY">
              </label>
            }
            <label class="text-xs">
              <span class="block text-slate-400 mb-1">Which roles are told</span>
              <input class="input" [(ngModel)]="r.audience_roles" [disabled]="!auth.isSuperAdmin()" placeholder="* for every role">
            </label>
            <label class="text-xs">
              <span class="block text-slate-400 mb-1">After the close</span>
              <select class="input" [(ngModel)]="r.run_eod" [disabled]="!auth.isSuperAdmin()">
                <option [ngValue]="true">Yes</option><option [ngValue]="false">No</option>
              </select>
            </label>
            <label class="text-xs">
              <span class="block text-slate-400 mb-1">Every hour while the market is open</span>
              <select class="input" [(ngModel)]="r.run_hourly" [disabled]="!auth.isSuperAdmin()">
                <option [ngValue]="true">Yes</option><option [ngValue]="false">No</option>
              </select>
            </label>
            <label class="text-xs" style="grid-column:1/-1">
              <span class="block text-slate-400 mb-1">What the reader is told, above the figure</span>
              <input class="input" [(ngModel)]="r.message" [disabled]="!auth.isSuperAdmin()" maxlength="200">
            </label>
          </div>
          @if (auth.isSuperAdmin()) {
            <div class="p-3 pt-0 flex flex-wrap gap-2 items-center">
              <button type="button" class="btn-primary" (click)="saveAlertRule(r)" [disabled]="alertSaving">Save</button>
              <button type="button" class="btn-ghost" (click)="loadAlertHistory(r.rule_key)">Past versions</button>
              <span class="text-xs text-slate-400">A change takes effect at the next run; nothing is redeployed.</span>
            </div>
            @if (alertHistoryFor === r.rule_key) {
              <div class="p-3 pt-0">
                @if (!alertHistory.length) { <p class="text-xs text-slate-500">No earlier version is kept yet.</p> }
                @for (h of alertHistory; track h.version) {
                  <div class="flex flex-wrap gap-2 items-center text-xs py-1" style="border-top:1px solid var(--border)">
                    <span>version {{ h.version }}</span>
                    <span class="text-slate-400">{{ h.changed_at }}</span>
                    <span class="text-slate-400">by {{ h.changed_by_name || h.changed_by || 'unknown' }}</span>
                    <button type="button" class="btn-ghost" (click)="rollbackAlertRule(r.rule_key, h.version)" [disabled]="alertSaving">Put this back</button>
                  </div>
                }
              </div>
            }
          }
        </div>
      }

      @if (auth.isSuperAdmin() && alertRules.length) {
        <div class="flex flex-wrap gap-2 items-center">
          <button type="button" class="btn-ghost" (click)="runAlertsNow()" [disabled]="alertSaving">Evaluate now</button>
          @if (alertRunMessage) { <span class="text-xs text-slate-400">{{ alertRunMessage }}</span> }
        </div>
      }
    </div>
  }

  @if (activeTab === 'audit') {
    <div class="panel">
      <div class="panel-header flex items-center justify-between">
        <span>Configuration Audit Log</span>
        <div class="flex gap-2 items-center">
          <input [(ngModel)]="auditFilter" placeholder="Filter by key..." class="input-sm w-40" />
          <button (click)="loadAuditLog()" class="text-xs text-blue-400 hover:text-blue-300">Refresh</button>
        </div>
      </div>
      <div class="overflow-x-auto max-h-[500px] overflow-y-auto">
        <table class="w-full text-xs">
          <thead class="sticky top-0 bg-[color:var(--surface)]">
            <tr class="text-slate-400 border-b border-slate-700">
              <th class="text-left py-2 px-2">Date</th>
              <th class="text-left py-2 px-2">Setting</th>
              <th class="text-left py-2 px-2">Old Value</th>
              <th class="text-left py-2 px-2">New Value</th>
              <th class="text-left py-2 px-2">Changed By</th>
              <th class="text-left py-2 px-2">Reason</th>
              <th class="text-left py-2 px-2">IP</th>
              <th class="text-center py-2 px-2">Version</th>
            </tr>
          </thead>
          <tbody>
            @for (a of filteredAuditLog; track $index) {
              <tr class="border-b border-slate-800 hover:bg-slate-800/30">
                <td class="py-1.5 px-2 text-slate-400 whitespace-nowrap">{{ a.created_at }}</td>
                <td class="py-1.5 px-2 text-slate-200 font-mono">{{ a.setting_key }}</td>
                <td class="py-1.5 px-2 text-red-400 font-mono">{{ a.old_value }}</td>
                <td class="py-1.5 px-2 text-green-400 font-mono">{{ a.new_value }}</td>
                <td class="py-1.5 px-2 text-slate-300">{{ a.changed_by_name }}</td>
                <td class="py-1.5 px-2 text-slate-500">{{ a.reason }}</td>
                <td class="py-1.5 px-2 text-slate-500 font-mono">{{ a.ip_address }}</td>
                <td class="py-1.5 px-2 text-center text-slate-400">v{{ a.config_version }}</td>
              </tr>
            }
            @if (filteredAuditLog.length === 0) {
              <tr><td colspan="8" class="py-4 text-center text-slate-500">No audit log entries found.</td></tr>
            }
          </tbody>
        </table>
      </div>
    </div>
  }
</div>
  `,
  styles: [`
    :host { display: block; }
    .btn-sm { @apply px-3 py-1.5 rounded text-xs font-medium text-white transition-colors; }
    .tab-btn { @apply px-3 py-1.5 rounded-t text-xs text-slate-400 hover:text-white transition-colors; }
    .tab-btn.active-tab { @apply text-[color:var(--text)] bg-[color:var(--primary-soft)] border-b-2 border-blue-400; }
    .cat-btn { @apply px-2 py-1 rounded text-[10px] text-slate-400 hover:text-white bg-[color:var(--surface)] border border-slate-700 transition-colors; }
    .cat-btn.active-cat { @apply text-white bg-blue-600 border-blue-500; }
    .panel { @apply bg-[color:var(--surface)] border border-[color:var(--border)] rounded-lg overflow-hidden; }
    .panel-header { @apply px-3 py-2 bg-[color:var(--primary-soft)] text-sm font-semibold text-slate-200 border-b border-[color:var(--border)]; }
    .input-sm { @apply px-2 py-1 rounded bg-[color:var(--bg)] border border-slate-600 text-white text-xs focus:border-blue-400 focus:outline-none; }
  `]
})
export class SystemSettingsComponent implements OnInit {
  activeTab = 'settings';
  settings: Setting[] = [];
  categories: string[] = [];
  selectedCategory = '';
  configVersion = 0;
  statusMsg = '';
  statusType = 'success';
  featureToggles: { key: string; label: string; enabled: boolean }[] = [];
  auditLog: AuditEntry[] = [];
  auditFilter = '';

  /** Markets and segments (V134). Read for any administrator; only a Super Admin may change them. */
  exchanges: any[] = [];
  marketSegments: any[] = [];
  marketsLoading = false;
  marketsSaving = false;
  marketsError = '';
  // ── Attention Alerts (phase 3C) ────────────────────────────────────────────
  alertRules: any[] = [];
  alertRulesLoading = false;
  alertRulesError = '';
  alertSaving = false;
  alertHistory: any[] = [];
  alertHistoryFor = '';
  alertRunMessage = '';


  constructor(private api: ApiService, public auth: AuthService) {}
  loadAlertRules(): void {
    this.alertRulesLoading = true;
    this.alertRulesError = '';
    this.alertHistoryFor = '';
    this.api.get<any>('/attention/rules').subscribe({
      next: r => {
        this.alertRules = (r?.data ?? r ?? []) as any[];
        this.alertRulesLoading = false;
      },
      error: e => {
        this.alertRulesError = e?.error?.message
          || 'The alert rules could not be read. The rule table may not have been created yet.';
        this.alertRulesLoading = false;
      },
    });
  }

  saveAlertRule(r: any): void {
    this.alertSaving = true;
    this.alertRulesError = '';
    this.alertRunMessage = '';
    // Sent as written: the server validates each field and refuses the whole change if one is
    // wrong, so a bad threshold cannot be half-saved.
    this.api.put<any>(`/attention/rules/${r.rule_key}`, {
      enabled: r.enabled, severity: r.severity,
      thresholdPct: r.threshold_pct === null || r.threshold_pct === undefined ? null : String(r.threshold_pct),
      periodDays: r.period_days === null || r.period_days === undefined ? null : String(r.period_days),
      lossCount: r.loss_count === null || r.loss_count === undefined ? null : String(r.loss_count),
      basis: r.basis, scope: r.scope, scopeList: r.scope_list,
      audienceRoles: r.audience_roles, message: r.message,
      showThreshold: r.show_threshold, runEod: r.run_eod, runHourly: r.run_hourly,
    }).subscribe({
      next: res => {
        this.alertSaving = false;
        const saved = res?.data;
        if (saved) Object.assign(r, saved);
        this.alertRunMessage = 'Saved. It applies from the next run.';
      },
      error: e => {
        this.alertSaving = false;
        this.alertRulesError = e?.error?.message || 'That change was refused. Check the figures and try again.';
      },
    });
  }

  loadAlertHistory(key: string): void {
    if (this.alertHistoryFor === key) { this.alertHistoryFor = ''; return; }
    this.alertHistoryFor = key;
    this.alertHistory = [];
    this.api.get<any>(`/attention/rules/${key}/history`).subscribe({
      next: r => { this.alertHistory = (r?.data ?? r ?? []) as any[]; },
      error: e => { this.alertRulesError = e?.error?.message || 'The past versions could not be read.'; },
    });
  }

  rollbackAlertRule(key: string, version: number): void {
    this.alertSaving = true;
    this.api.post<any>(`/attention/rules/${key}/rollback`, { version }).subscribe({
      next: () => { this.alertSaving = false; this.alertRunMessage = 'Put back. It applies from the next run.'; this.loadAlertRules(); },
      error: e => { this.alertSaving = false; this.alertRulesError = e?.error?.message || 'That version could not be put back.'; },
    });
  }

  runAlertsNow(): void {
    this.alertSaving = true;
    this.alertRunMessage = '';
    this.api.post<any>('/attention/run', {}).subscribe({
      next: r => {
        this.alertSaving = false;
        const n = r?.data ?? 0;
        this.alertRunMessage = n === 0
          ? 'Evaluated: nothing met any rule for the last completed session.'
          : `Evaluated: ${n} finding${n === 1 ? '' : 's'} recorded.`;
      },
      error: e => { this.alertSaving = false; this.alertRulesError = e?.error?.message || 'That run could not be started.'; },
    });
  }


  loadMarkets(): void {
    this.marketsLoading = true;
    this.marketsError = '';
    this.api.get<any>('/platform/markets').subscribe({
      next: r => {
        const d = r?.data ?? r ?? {};
        this.exchanges = d.exchanges || [];
        this.marketSegments = d.segments || [];
        this.marketsLoading = false;
      },
      error: e => {
        // Say what went wrong rather than showing an empty screen that looks like "no markets".
        this.marketsError = e?.error?.message || 'The markets could not be read. The configuration tables may not have been created yet.';
        this.marketsLoading = false;
      },
    });
  }

  segmentsOf(exchange: string): any[] {
    return this.marketSegments.filter(s => s.exchange_code === exchange);
  }

  setExchange(ex: any): void {
    const turningOff = !!ex.is_enabled;
    if (turningOff && !confirm(`Switch ${ex.code} off? It will stop being offered in the screener for everyone.`)) return;
    this.marketsSaving = true;
    this.api.put<any>(`/platform/markets/${ex.code}`, { enabled: !ex.is_enabled }).subscribe({
      next: () => { this.marketsSaving = false; this.showStatus(`${ex.code} saved.`, 'success'); this.loadMarkets(); },
      error: e => { this.marketsSaving = false; this.showStatus(e?.error?.message || 'Could not save.', 'error'); },
    });
  }

  setSegment(exchange: string, sg: any, field: 'enabled' | 'scansReady', event: Event): void {
    const on = (event.target as HTMLInputElement).checked;
    this.marketsSaving = true;
    this.api.put<any>(`/platform/markets/${exchange}/segments/${sg.code}`, { [field]: on }).subscribe({
      next: () => { this.marketsSaving = false; this.showStatus(`${exchange} ${sg.code} saved.`, 'success'); this.loadMarkets(); },
      error: e => {
        this.marketsSaving = false;
        this.showStatus(e?.error?.message || 'Could not save.', 'error');
        this.loadMarkets();   // put the checkbox back to what the server actually holds
      },
    });
  }

  ngOnInit(): void {
    this.loadSettings();
  }

  loadSettings(): void {
    this.api.get<any>('/admin/config/settings').subscribe({
      next: (res) => {
        if (res?.data) {
          this.settings = res.data.settings || [];
          this.categories = res.data.categories || [];
          this.configVersion = res.data.config_version || 0;
          this.buildFeatureToggles();
        }
      },
      error: () => this.showStatus('Failed to load settings', 'error')
    });
  }

  get displayCategories(): string[] {
    if (this.selectedCategory) return [this.selectedCategory];
    return this.categories;
  }

  getSettingsForCategory(category: string): Setting[] {
    return this.settings.filter(s => s.category === category);
  }

  formatCategory(cat: string): string {
    return cat.replace(/_/g, ' ').replace(/\b\w/g, c => c.toUpperCase());
  }

  startEdit(s: Setting): void {
    s.editing = true;
    s.editValue = s.setting_value;
  }

  saveSetting(s: Setting): void {
    if (s.editValue === s.setting_value) { s.editing = false; return; }
    const reason = prompt('Reason for change (optional):') || 'Admin update';
    this.api.put<any>(`/admin/config/settings/${s.setting_key}`, { value: s.editValue, reason }).subscribe({
      next: (res) => {
        if (res?.success) {
          s.setting_value = s.editValue!;
          s.editing = false;
          this.configVersion++;
          this.showStatus(`${s.setting_name} updated successfully.`, 'success');
        } else {
          this.showStatus(res?.message || 'Update failed', 'error');
        }
      },
      error: (err) => this.showStatus(err?.error?.message || 'Update failed', 'error')
    });
  }

  buildFeatureToggles(): void {
    this.featureToggles = this.settings
      .filter(s => s.category === 'FEATURE_TOGGLE')
      .map(s => ({
        key: s.setting_key,
        label: s.setting_name,
        enabled: s.setting_value === 'true' || s.setting_value === '1'
      }));
  }

  toggleFeature(ft: { key: string; label: string; enabled: boolean }): void {
    const newVal = ft.enabled ? 'false' : 'true';
    this.api.put<any>(`/admin/config/settings/${ft.key}`, { value: newVal, reason: 'Feature toggle' }).subscribe({
      next: (res) => {
        if (res?.success) {
          ft.enabled = !ft.enabled;
          const s = this.settings.find(x => x.setting_key === ft.key);
          if (s) s.setting_value = newVal;
          this.showStatus(`${ft.label} ${ft.enabled ? 'enabled' : 'disabled'}`, 'success');
        }
      },
      error: () => this.showStatus('Toggle failed', 'error')
    });
  }

  refreshCache(): void {
    this.api.post<any>('/admin/config/cache/refresh', {}).subscribe({
      next: (res) => {
        this.showStatus('Cache refreshed — ' + (res?.data?.cache_size || 0) + ' settings loaded', 'success');
        this.loadSettings();
      },
      error: () => this.showStatus('Cache refresh failed', 'error')
    });
  }

  exportSettings(): void {
    this.api.get<any>('/admin/config/export').subscribe({
      next: (res) => {
        if (res?.data) {
          const blob = new Blob([JSON.stringify(res.data, null, 2)], { type: 'application/json' });
          const url = URL.createObjectURL(blob);
          const a = document.createElement('a');
          a.href = url;
          a.download = `traderakshak_config_${new Date().toISOString().slice(0, 10)}.json`;
          a.click();
          URL.revokeObjectURL(url);
          this.showStatus('Settings exported', 'success');
        }
      },
      error: () => this.showStatus('Export failed', 'error')
    });
  }

  importFile(event: Event): void {
    const input = event.target as HTMLInputElement;
    if (!input.files?.length) return;
    const reader = new FileReader();
    reader.onload = () => {
      try {
        const settings = JSON.parse(reader.result as string);
        if (!confirm(`Import ${Array.isArray(settings) ? settings.length : 0} settings? This will overwrite current values.`)) return;
        this.api.post<any>('/admin/config/import', { settings }).subscribe({
          next: (res) => {
            this.showStatus('Imported ' + (res?.data?.imported_count || 0) + ' settings', 'success');
            this.loadSettings();
          },
          error: () => this.showStatus('Import failed', 'error')
        });
      } catch (e) {
        this.showStatus('Invalid JSON file', 'error');
      }
    };
    reader.readAsText(input.files[0]);
    input.value = '';
  }

  resetCategory(category: string): void {
    if (!confirm(`Reset all "${this.formatCategory(category)}" settings to defaults?`)) return;
    this.api.post<any>(`/admin/config/settings/reset/category/${category}`, {}).subscribe({
      next: (res) => {
        this.showStatus('Reset ' + (res?.data?.reset_count || 0) + ' settings to defaults', 'success');
        this.loadSettings();
      },
      error: () => this.showStatus('Reset failed', 'error')
    });
  }

  confirmResetAll(): void {
    if (!confirm('⚠ RESET ALL SETTINGS to defaults? This action cannot be undone.')) return;
    if (!confirm('Are you absolutely sure? Type context will be lost.')) return;
    this.api.post<any>('/admin/config/settings/reset/all', {}).subscribe({
      next: (res) => {
        this.showStatus('Reset ' + (res?.data?.reset_count || 0) + ' settings to defaults', 'success');
        this.loadSettings();
      },
      error: () => this.showStatus('Reset all failed', 'error')
    });
  }

  loadAuditLog(): void {
    this.api.get<any>('/admin/config/audit-log', { limit: 200 }).subscribe({
      next: (res) => { this.auditLog = res?.data || []; },
      error: () => { this.auditLog = []; }
    });
  }

  get filteredAuditLog(): AuditEntry[] {
    if (!this.auditFilter) return this.auditLog;
    const f = this.auditFilter.toLowerCase();
    return this.auditLog.filter(a =>
      a.setting_key?.toLowerCase().includes(f) ||
      a.category?.toLowerCase().includes(f) ||
      a.changed_by_name?.toLowerCase().includes(f)
    );
  }

  showStatus(msg: string, type: 'success' | 'error'): void {
    this.statusMsg = msg;
    this.statusType = type;
    setTimeout(() => this.statusMsg = '', 5000);
  }
}
