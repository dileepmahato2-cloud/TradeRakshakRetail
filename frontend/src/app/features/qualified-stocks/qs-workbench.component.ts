import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { AccessService } from '../../core/services/access.service';
import { ApiService } from '../../core/services/api.service';

/** One rule or one bracket of rules, as the server stores it (QswRules on the server). */
interface Val { kind: 'number' | 'column' | 'text'; number?: number | null; column?: string; text?: string; }
interface Rule { type: 'rule'; column: string; op: string; value: Val; value2?: Val; }
interface Group { type: 'group'; op: 'AND' | 'OR'; items: (Rule | Group)[]; }
interface Col { name: string; type: 'number' | 'text'; role?: string; }

const OPS: { code: string; words: string; text?: boolean }[] = [
  { code: 'gt', words: 'is greater than' }, { code: 'lt', words: 'is less than' },
  { code: 'gte', words: 'is greater than or equal to' }, { code: 'lte', words: 'is less than or equal to' },
  { code: 'eq', words: 'equals', text: true }, { code: 'ne', words: 'does not equal', text: true },
  { code: 'between', words: 'is between' }, { code: 'crosses_above', words: 'crosses above' }, { code: 'crosses_below', words: 'crosses below' },
];
const SYMBOL: Record<string, string> = { gt: '>', lt: '<', gte: '>=', lte: '<=', eq: '=', ne: '!=', between: 'between', crosses_above: 'crosses above', crosses_below: 'crosses below' };
const BASE = '/qualified-stocks/workbench';

/**
 * Qualified Stocks: the user's own stock list (upload, table), a no-code strategy with a base filter,
 * its results, CSV export and the Telegram alert. Whose data a login sees is decided on the server;
 * this screen only shows what it is sent, read-only when the server says so.
 */
@Component({
  selector: 'app-qs-workbench',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:flex-end}
    .bar label{font-size:12px;color:var(--text-muted)}
    .bar .input{display:block;margin-top:3px;width:auto;max-width:240px}
    .wrap{overflow:auto;max-height:60vh}
    th,td{white-space:nowrap}
    thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:2}
    th.sort{cursor:pointer;user-select:none}
    .r{text-align:right!important;font-variant-numeric:tabular-nums}
    .muted{color:var(--text-muted);font-size:12.5px}
    .chips{display:flex;flex-wrap:wrap;gap:8px}
    .chip{border:1px solid var(--border);border-radius:8px;padding:6px 11px;background:var(--surface-raised);font-size:12.5px;color:var(--text-2)}
    .chip b{display:block;font-size:17px;color:var(--text);font-variant-numeric:tabular-nums}
    .errs{max-height:220px;overflow:auto;margin:6px 0 0;padding-left:18px;font-size:13px}
    .pager{display:flex;flex-wrap:wrap;gap:6px;align-items:center;justify-content:flex-start;margin-top:10px}
    .pager button{min-width:34px}
    .pg{border:1px solid var(--border-strong);border-radius:7px;padding:5px 10px;font-size:13px;background:var(--surface-raised);color:var(--text-2)}
    .pg.on{background:var(--primary-soft);border-color:var(--primary);color:var(--text);font-weight:700}
    .pg:disabled{opacity:.45}
    .grp{border:1px dashed var(--border-strong);border-radius:10px;padding:10px;margin:6px 0}
    .grp.top{border-style:solid}
    .ghead{display:flex;flex-wrap:wrap;gap:6px;align-items:center;margin-bottom:6px}
    .rule{display:flex;flex-wrap:wrap;gap:6px;align-items:center;padding:6px 0;border-bottom:1px solid var(--border)}
    .rule .input{width:auto;min-width:0;max-width:200px;padding:5px 8px;font-size:13px}
    .rule .num{max-width:120px}
    .join{font-size:11px;font-weight:700;color:var(--text-muted);min-width:34px}
    .ib{border:1px solid var(--border-strong);border-radius:6px;padding:3px 8px;font-size:12.5px;background:var(--surface-raised);color:var(--text-2)}
    .ib:disabled{opacity:.4}
    .seg{display:inline-flex;border:1px solid var(--border-strong);border-radius:7px;overflow:hidden}
    .seg button{padding:4px 10px;font-size:12.5px;font-weight:700;background:var(--surface-raised);color:var(--text-2)}
    .seg button.on{background:var(--primary);color:#fff}
    .english{background:var(--surface-sunken);border-radius:8px;padding:9px 12px;font-size:13.5px;color:var(--text)}
    .slist{display:flex;flex-direction:column;gap:6px;max-height:420px;overflow:auto}
    .sitem{border:1px solid var(--border);border-radius:8px;padding:8px 10px;background:var(--surface-raised)}
    .sitem.on{border-color:var(--primary)}
    .tg{background:var(--bg-e8f1fb, #e8f1fb);color:var(--tx-10202f, #10202f);border-radius:12px;padding:10px 12px;white-space:pre-wrap;font-size:13px;line-height:1.45;max-width:440px;
        font-family:system-ui,-apple-system,'Segoe UI',sans-serif;box-shadow:0 1px 2px rgba(0,0,0,.2)}
    .tgwrap{background:var(--bg-9bb7cf, #9bb7cf);border-radius:12px;padding:12px;display:flex;flex-direction:column;gap:10px;align-items:flex-start;max-height:420px;overflow:auto}
    .layout{display:grid;grid-template-columns:260px minmax(0,1fr);gap:14px}
    @media (max-width: 900px){ .layout{grid-template-columns:1fr} }
    .ok{color:var(--success-text)}.bad{color:var(--danger)}.warn{color:var(--warning-text,var(--tx-b7791f, #b7791f))}
    .colmenu{position:relative;display:inline-block}
    .colpick{position:absolute;z-index:20;right:0;top:110%;background:var(--surface);border:1px solid var(--border-strong);border-radius:8px;padding:8px;
             max-height:280px;overflow:auto;min-width:200px;box-shadow:0 6px 18px rgba(0,0,0,.25)}
    .colpick label{display:flex;gap:7px;align-items:center;font-size:13px;padding:3px 2px;color:var(--text-2)}
    h3{font-weight:800;font-size:15px;color:var(--text)}
  `],
  template: `
<ng-template #groupTpl let-g let-path="path" let-depth="depth" let-base="base">
  <div class="grp" [class.top]="depth === 0">
    <div class="ghead">
      @if (!base) {
        <span class="seg" role="group" aria-label="Join rules with">
          <button type="button" [class.on]="g.op === 'AND'" (click)="g.op = 'AND'" [disabled]="readOnly()">AND</button>
          <button type="button" [class.on]="g.op === 'OR'" (click)="g.op = 'OR'" [disabled]="readOnly()">OR</button>
        </span>
        <span class="muted">{{ depth === 0 ? 'Rules' : 'Bracket' }}: {{ g.op === 'AND' ? 'all must hold' : 'any one may hold' }}</span>
      } @else { <span class="muted">Every condition must hold (AND).</span> }
      @if (!readOnly()) {
        <button type="button" class="ib" (click)="addRule(g)">+ Rule</button>
        @if (!base && depth < 3) { <button type="button" class="ib" (click)="addGroup(g)">+ Bracket ( )</button> }
        @if (depth > 0) { <button type="button" class="ib" (click)="removeAt(path)" aria-label="Remove this bracket">✕ Remove bracket</button> }
      }
    </div>
    @for (it of g.items; track $index; let i = $index; let first = $first; let last = $last) {
      @if (it.type === 'group') {
        <div style="display:flex;gap:6px;align-items:flex-start">
          <span class="join" style="padding-top:12px">{{ first ? '' : g.op }}</span>
          <div style="flex:1;min-width:0">
            <ng-container *ngTemplateOutlet="groupTpl; context: { $implicit: it, path: path.concat([i]), depth: depth + 1, base: base }"></ng-container>
          </div>
          @if (!readOnly()) {
            <span style="display:flex;flex-direction:column;gap:3px;padding-top:10px">
              <button type="button" class="ib" (click)="move(g, i, -1)" [disabled]="first" aria-label="Move up">▲</button>
              <button type="button" class="ib" (click)="move(g, i, 1)" [disabled]="last" aria-label="Move down">▼</button>
            </span>
          }
        </div>
      } @else {
        <div class="rule">
          <span class="join">{{ first ? 'WHERE' : g.op }}</span>
          <select class="input" [(ngModel)]="it.column" (ngModelChange)="fixRule(it)" [disabled]="readOnly()" aria-label="Column">
            <option value="" disabled>Column</option>
            @for (c of ruleColumns(it); track c.name) { <option [value]="c.name">{{ c.name }}</option> }
          </select>
          <select class="input" [(ngModel)]="it.op" (ngModelChange)="fixRule(it)" [disabled]="readOnly()" aria-label="Operator">
            @for (o of opsFor(it); track o.code) { <option [value]="o.code">{{ sym(o.code) }}</option> }
          </select>
          <select class="input" [(ngModel)]="it.value.kind" (ngModelChange)="fixRule(it)" [disabled]="readOnly()" aria-label="Compare with">
            @if (!isText(it)) { <option value="number">Number</option><option value="column">Column</option> }
            @else { <option value="text">Text</option><option value="column">Column</option> }
          </select>
          <ng-container *ngTemplateOutlet="valTpl; context: { $implicit: it.value, rule: it }"></ng-container>
          @if (it.op === 'between') {
            <span class="muted">and</span>
            <ng-container *ngTemplateOutlet="valTpl; context: { $implicit: it.value2, rule: it }"></ng-container>
          }
          @if (!readOnly()) {
            <span style="display:inline-flex;gap:4px;margin-left:auto">
              <button type="button" class="ib" (click)="move(g, i, -1)" [disabled]="first" aria-label="Move rule up" title="Move up">▲</button>
              <button type="button" class="ib" (click)="move(g, i, 1)" [disabled]="last" aria-label="Move rule down" title="Move down">▼</button>
              <button type="button" class="ib" (click)="duplicate(g, i)" aria-label="Duplicate rule" title="Duplicate">⧉ Copy</button>
              <button type="button" class="ib" (click)="g.items.splice(i, 1)" aria-label="Delete rule" title="Delete">✕</button>
            </span>
          }
        </div>
      }
    } @empty { <p class="muted">{{ base ? 'No base filter: every uploaded stock goes on to the strategy.' : 'No rules yet. Add one.' }}</p> }
  </div>
</ng-template>

<ng-template #valTpl let-v let-rule="rule">
  @if (v.kind === 'number') {
    <input class="input num" type="number" step="any" [(ngModel)]="v.number" [disabled]="readOnly()" aria-label="Number" placeholder="Number">
  } @else if (v.kind === 'text') {
    <input class="input" type="text" maxlength="100" [(ngModel)]="v.text" [disabled]="readOnly()" aria-label="Text" placeholder="e.g. Banking">
  } @else {
    <select class="input" [(ngModel)]="v.column" [disabled]="readOnly()" aria-label="Other column">
      <option value="" disabled>Column</option>
      @for (c of sameTypeColumns(rule); track c.name) { <option [value]="c.name">{{ c.name }}</option> }
    </select>
  }
</ng-template>

<section class="mb-6" aria-label="My stock list and strategies">
  <div class="flex flex-wrap items-start gap-3 mb-3">
    <div class="flex-1 min-w-[240px]">
      <h2 class="text-lg font-bold" style="color:var(--text)">My stock list and strategies</h2>
      <p class="text-sm text-slate-400">Upload your own stock list, filter it with rules you build, and see which stocks qualify. This is not a buy or sell call. It is only for education purpose.</p>
    </div>
    @if (ctx()?.broad) {
      <label class="text-xs text-slate-400">Owner
        <select class="input" style="display:block;margin-top:3px;max-width:260px" [(ngModel)]="ownerFilter" (ngModelChange)="reloadLists()" aria-label="Owner">
          <option [ngValue]="null">Everyone I can see</option>
          @for (o of ctx()?.owners || []; track o.id) { <option [ngValue]="o.id">{{ o.name }}{{ o.institute ? ' · ' + o.institute : '' }}</option> }
        </select></label>
    }
  </div>

  @if (error()) { <div class="card mb-3 text-sm text-red-400" role="alert">✕ {{ error() }}</div> }
  @if (notice()) { <div class="card mb-3 text-sm text-green-400" role="status">✓ {{ notice() }}</div> }

  <!-- 1. Upload -->
  <div class="card mb-4">
    <div class="flex flex-wrap gap-2 items-center mb-2">
      <h3 class="flex-1">1. Upload a stock list</h3>
      <button type="button" class="btn-secondary text-sm" (click)="template()">⬇ Download sample template</button>
    </div>
    @if (can('upload')) {
      <div class="bar">
        <label>Excel (.xlsx) or CSV, up to {{ ctx()?.max_mb || 1 }} MB and {{ (ctx()?.max_rows || 10000) | number }} stocks
          <input class="input" type="file" accept=".xlsx,.csv" (change)="pickFile($event)" aria-label="Choose a file"></label>
        <button type="button" class="btn-primary text-sm" (click)="saveUpload()" [disabled]="!file || busy() || !check()?.ok">{{ busy() === 'upload' ? 'Saving…' : 'Save upload' }}</button>
      </div>
      <p class="muted mt-2">Required columns: {{ (ctx()?.required_columns || []).join(', ') }}. Every other column is yours to choose; the table and the rules use whatever columns your file has.</p>
    } @else { <p class="muted">This login cannot upload files.</p> }

    @if (check(); as c) {
      <div class="mt-3">
        <div class="chips mb-2">
          <div class="chip">Rows read<b>{{ c.rows_read | number }}</b></div>
          <div class="chip">Rows {{ c.upload_id ? 'saved' : 'to save' }}<b>{{ c.rows_saved | number }}</b></div>
          <div class="chip">Rows skipped<b>{{ c.rows_skipped | number }}</b></div>
          <div class="chip">Result<b [class.ok]="c.ok" [class.bad]="!c.ok">{{ c.ok ? (c.upload_id ? '✓ Saved' : '✓ Ready to save') : '✕ Not saved' }}</b></div>
        </div>
        @if (c.errors?.length) {
          <div class="text-sm" role="alert"><b class="bad">✕ Fix these and upload again (nothing was saved):</b>
            <ul class="errs bad">@for (e of c.errors; track $index) { <li>{{ e }}</li> }</ul></div>
        }
        @if (c.skipped_rows?.length) { <p class="muted mt-1">⚠ Empty rows skipped: {{ c.skipped_rows.join(', ') }}</p> }
        @if (c.warnings?.length) {
          <div class="mt-1"><p class="text-sm font-semibold">⚠ {{ c.warnings.length }} warning{{ c.warnings.length === 1 ? '' : 's' }} (the file can still be saved):</p>
            <ul class="errs">@for (w of c.warnings; track $index) { <li>{{ w }}</li> }</ul></div>
        }
        @if (c.preview?.length) {
          <p class="muted mt-2 mb-1">Preview: first {{ c.preview.length }} rows</p>
          <div class="wrap" style="max-height:260px"><table class="table-base">
            <thead><tr><th>Row</th>@for (col of c.columns; track col.name) { <th [class.r]="col.type === 'number'">{{ col.name }}</th> }</tr></thead>
            <tbody>@for (r of c.preview; track r._row) {
              <tr><td>{{ r._row }}</td>@for (col of c.columns; track col.name) { <td [class.r]="col.type === 'number'">{{ cell(r[col.name], col) }}</td> }</tr>
            }</tbody>
          </table></div>
        }
      </div>
    }

    <div class="mt-4">
      <div class="bar mb-2">
        <label>Upload history: pick an upload to view
          <select class="input" [(ngModel)]="uploadId" (ngModelChange)="openUpload(1)" aria-label="Upload date" style="max-width:340px">
            @for (u of uploads(); track u.id) { <option [ngValue]="u.id">{{ u.uploaded_at }} · {{ u.file_name }}{{ ctx()?.broad ? ' · ' + u.owner : '' }}</option> }
          </select></label>
        <span class="muted">{{ uploads().length }} upload{{ uploads().length === 1 ? '' : 's' }}</span>
      </div>
      @if (uploads().length) {
        <div class="wrap" style="max-height:220px"><table class="table-base">
          <thead><tr><th>Date (IST)</th><th>File name</th><th>Uploaded by</th>@if (ctx()?.broad) { <th>Owner</th><th>Institute</th> }<th class="r">Rows</th><th class="r">Skipped</th><th></th></tr></thead>
          <tbody>@for (u of uploads(); track u.id) {
            <tr><td>{{ u.uploaded_at }}</td><td>{{ u.file_name }}</td><td>{{ u.uploaded_by }}</td>
              @if (ctx()?.broad) { <td>{{ u.owner }}</td><td>{{ u.institute || 'Retail / platform' }}</td> }
              <td class="r">{{ u.rows_saved | number }}</td><td class="r">{{ u.rows_skipped | number }}</td>
              <td><button type="button" class="ib" (click)="uploadId = u.id; openUpload(1)">{{ uploadId === u.id ? '● Viewing' : 'View' }}</button></td></tr>
          }</tbody>
        </table></div>
      } @else { <p class="muted">No uploads yet.</p> }
    </div>
  </div>

  <!-- 2. Stock table -->
  @if (table(); as t) {
    <div class="card mb-4">
      <div class="flex flex-wrap gap-2 items-center mb-2">
        <h3 class="flex-1">2. Stocks in {{ t.upload.file_name }} <span class="muted">({{ t.upload.uploaded_at }} IST)</span></h3>
      </div>
      @if (!t.upload.mine) {
        <p class="text-sm mb-2" role="note">👁 Viewing <b>{{ t.upload.owner }}</b>'s data{{ t.upload.read_only ? ' (read-only)' : '' }}.</p>
      }
      <div class="bar mb-2">
        <label>Search<input class="input" [(ngModel)]="q" (keyup.enter)="openUpload(1)" placeholder="Any value"></label>
        <button type="button" class="btn-secondary text-sm" (click)="openUpload(1)">Search</button>
        <span class="colmenu">
          <button type="button" class="btn-secondary text-sm" (click)="colMenu.set(!colMenu())" [attr.aria-expanded]="colMenu()">☰ Columns ({{ visibleCols().length }}/{{ t.columns.length }})</button>
          @if (colMenu()) {
            <div class="colpick">
              @for (c of t.columns; track c.name) {
                <label><input type="checkbox" [checked]="!hidden().has(c.name)" (change)="toggleCol(c.name)"> {{ c.name }}</label>
              }
            </div>
          }
        </span>
        <span class="muted">{{ t.total | number }} stock{{ t.total === 1 ? '' : 's' }}</span>
      </div>
      <div class="wrap"><table class="table-base">
        <thead><tr><th>Row</th>
          @for (c of visibleCols(); track c.name) {
            <th class="sort" [class.r]="c.type === 'number'" (click)="sortBy(c.name)" [attr.aria-sort]="sort === c.name ? (dir === 'desc' ? 'descending' : 'ascending') : null">
              {{ c.name }}{{ sort === c.name ? (dir === 'desc' ? ' ▼' : ' ▲') : '' }}</th>
          }
        </tr></thead>
        <tbody>
          @for (r of t.rows; track r._row) {
            <tr><td>{{ r._row }}</td>@for (c of visibleCols(); track c.name) { <td [class.r]="c.type === 'number'">{{ cell(r[c.name], c) }}</td> }</tr>
          } @empty { <tr><td [attr.colspan]="visibleCols().length + 1" class="muted">No stock matches this search.</td></tr> }
        </tbody>
      </table></div>
      <ng-container *ngTemplateOutlet="pagerTpl; context: { page: t.page, pages: t.pages, go: 'table' }"></ng-container>
    </div>
  }

  <ng-template #pagerTpl let-page="page" let-pages="pages" let-go="go">
    <nav class="pager" aria-label="Pages">
      <button type="button" class="pg" (click)="goPage(go, page - 1)" [disabled]="page <= 1">‹ Previous</button>
      @for (p of pageList(page, pages); track $index) {
        @if (p === 0) { <span class="muted">…</span> }
        @else { <button type="button" class="pg" [class.on]="p === page" (click)="goPage(go, p)" [attr.aria-current]="p === page ? 'page' : null">{{ p }}</button> }
      }
      <button type="button" class="pg" (click)="goPage(go, page + 1)" [disabled]="page >= pages">Next ›</button>
      <span class="muted">Page {{ page }} of {{ pages }}</span>
      <label class="muted">Go to <input #jump class="input" type="number" min="1" [max]="pages" style="width:70px;display:inline-block;padding:4px 6px"
        (keyup.enter)="goPage(go, +jump.value)" aria-label="Jump to page"></label>
      <button type="button" class="pg" (click)="goPage(go, +jump.value)">Go</button>
    </nav>
  </ng-template>

  <!-- 3 + 4. Strategy builder with base filter -->
  <div class="card mb-4">
    <h3 class="mb-2">3. Strategy builder</h3>
    <div class="layout">
      <div>
        <div class="flex items-center gap-2 mb-2"><b class="text-sm flex-1" style="color:var(--text)">Saved strategies</b>
          @if (can('strategy_edit')) { <button type="button" class="ib" (click)="newStrategy()">+ New</button> }</div>
        <div class="slist">
          @for (s of strategies(); track s.id) {
            <div class="sitem" [class.on]="edit()?.id === s.id">
              <div class="text-sm font-semibold" style="color:var(--text)">{{ s.name }}</div>
              @if (ctx()?.broad) { <div class="muted">{{ s.owner }}{{ s.institute ? ' · ' + s.institute : '' }}</div> }
              <div class="muted">{{ s.telegram_on ? '📣 Telegram on' : 'Telegram off' }}{{ s.last_run ? ' · ran ' + s.last_run : '' }}{{ s.read_only ? ' · 👁 read-only' : '' }}</div>
              <div class="flex flex-wrap gap-1 mt-1">
                <button type="button" class="ib" (click)="load(s)">Load</button>
                @if (can('strategy_edit')) { <button type="button" class="ib" (click)="cloneIt(s)">Clone</button> }
                @if (can('strategy_edit') && !s.read_only) { <button type="button" class="ib" (click)="remove(s)">Delete</button> }
              </div>
            </div>
          } @empty { <p class="muted">No saved strategies yet.</p> }
        </div>
      </div>

      <div>
        @if (edit(); as e) {
          @if (e.id && !e.mine) { <p class="text-sm mb-2" role="note">👁 <b>{{ e.owner }}</b>'s strategy{{ e.read_only ? ' (read-only)' : '' }}.</p> }
          <div class="bar mb-3">
            <label style="flex:1;min-width:200px">Strategy name<input class="input" style="max-width:none;width:100%" maxlength="80" [(ngModel)]="e.name" [disabled]="readOnly()" placeholder="e.g. Low RSI with high volume"></label>
            <label>Columns from<select class="input" [(ngModel)]="colsFrom" (ngModelChange)="loadColsFrom()" aria-label="Columns from upload">
              @for (u of ownerUploads(); track u.id) { <option [ngValue]="u.id">{{ u.uploaded_at }} · {{ u.file_name }}</option> }
            </select></label>
          </div>
          @if (!cols().length) { <p class="muted mb-2">⚠ Upload a stock file first: the rules use its columns.</p> }

          <h4 class="text-sm font-bold mb-1" style="color:var(--text)">4. Base filter (applied first)</h4>
          <ng-container *ngTemplateOutlet="groupTpl; context: { $implicit: e.base_filter, path: [], depth: 0, base: true }"></ng-container>
          <div class="english mb-3">Base filter: {{ english(e.base_filter) || 'none (every stock)' }}</div>

          <h4 class="text-sm font-bold mb-1" style="color:var(--text)">Strategy rules (applied to stocks that pass the base filter)</h4>
          <ng-container *ngTemplateOutlet="groupTpl; context: { $implicit: e.rules, path: [], depth: 0, base: false }"></ng-container>
          <div class="english mb-3">Reads as: {{ english(e.rules) || '(no rules yet)' }}</div>

          <h4 class="text-sm font-bold mb-1" style="color:var(--text)">6. Telegram alert</h4>
          <div class="flex flex-wrap gap-4 items-center mb-1">
            <label class="text-sm flex gap-2 items-center"><input type="checkbox" [(ngModel)]="e.telegram_on" [disabled]="readOnly() || !can('send_alert')"> Send qualified stocks to Telegram</label>
            <label class="text-sm flex gap-2 items-center"><input type="checkbox" [(ngModel)]="e.post_when_empty" [disabled]="readOnly()"> Post "No stock today" when nothing qualifies</label>
          </div>
          <p class="muted mb-3">
            @if (access(); as a) { <span [class.ok]="a.allowed" [class.bad]="!a.allowed">{{ a.allowed ? '✓' : '✕' }} {{ a.message }}</span> }
            @if (ctx()?.demo) { <br>🧪 Demo mode: posts go to the Outbox with a Telegram-style preview; nothing is sent to Telegram until the Super Admin switches live sending on. }
          </p>

          <div class="flex flex-wrap gap-2">
            @if (!readOnly() && can('strategy_edit')) {
              <button type="button" class="btn-primary text-sm" (click)="saveStrategy(false)" [disabled]="!!busy()">{{ busy() === 'save' ? 'Saving…' : 'Save strategy' }}</button>
              @if (e.id) { <button type="button" class="btn-secondary text-sm" (click)="saveStrategy(true)" [disabled]="!!busy()">Save as new</button> }
            }
            @if (e.id && !readOnly() && can('run')) {
              <button type="button" class="btn-primary text-sm" (click)="runIt()" [disabled]="!!busy() || !cols().length">{{ busy() === 'run' ? 'Running…' : '▶ Run strategy' }}</button>
            }
            @if (!e.id) { <span class="muted" style="align-self:center">Save the strategy, then run it.</span> }
          </div>
        } @else { <p class="muted">Load a saved strategy or start a new one.</p> }
      </div>
    </div>
  </div>

  <!-- 5. Results -->
  @if (run(); as r) {
    <div class="card mb-4">
      <div class="flex flex-wrap gap-2 items-center mb-2">
        <h3 class="flex-1">5. Results: {{ r.strategy }} <span class="muted">(run {{ r.run_at }} IST by {{ r.run_by }} on {{ r.upload.file_name }})</span></h3>
        @if (can('export')) { <button type="button" class="btn-secondary text-sm" (click)="exportCsv(r.run_id)">⬇ Export CSV</button> }
      </div>
      <div class="chips mb-3">
        <div class="chip">Total uploaded<b>{{ r.total | number }}</b></div>
        <div class="chip">After base filter<b>{{ r.after_base | number }}</b></div>
        <div class="chip">Qualified<b>{{ r.qualified | number }}</b></div>
        @if (r.skipped_missing) { <div class="chip">⚠ Skipped: missing data<b>{{ r.skipped_missing | number }}</b></div> }
      </div>
      @if (r.skipped_missing) { <p class="muted text-sm mb-2">⚠ {{ r.skipped_missing | number }} stock{{ r.skipped_missing === 1 ? '' : 's' }} did not qualify because a value a rule needed was empty or not a number.</p> }
      @if (r.no_history) { <p class="muted text-sm mb-2">ⓘ {{ r.no_history | number }} stock{{ r.no_history === 1 ? '' : 's' }} could not be judged on "crosses above / below": it needs the same stock in your previous upload, and there was no value there.</p> }
      @if (r.telegram) { <p class="text-sm mb-2">📣 Telegram: {{ r.telegram }}</p> }
      @if (!r.stocks.length) {
        <p class="text-sm font-semibold" role="status">∅ No stock qualified.</p>
      } @else {
        <div class="wrap"><table class="table-base">
          <thead><tr><th>Row</th>@for (c of r.columns; track c.name) { <th [class.r]="c.type === 'number'">{{ c.name }}</th> }<th>Rules matched</th>@if (canChart) { <th>Chart</th> }</tr></thead>
          <tbody>@for (s of resultPage(); track s._row) {
            <tr><td>{{ s._row }}</td>@for (c of r.columns; track c.name) { <td [class.r]="c.type === 'number'">{{ cell(s[c.name], c) }}</td> }
              <td style="white-space:normal;min-width:260px">@for (m of s._matched; track $index) { <div>✓ {{ m }}</div> }</td>
              @if (canChart) { <td>@if (symbolOf(s, r); as sym) { <a class="btn-secondary" style="padding:3px 8px;font-size:12px;white-space:nowrap" routerLink="/chart" [queryParams]="{ symbol: sym, strategy: r.strategy_id, run: r.run_id }" [title]="'Open ' + sym + ' on the chart with this strategy'">📈 Open chart</a> }</td> }</tr>
          }</tbody>
        </table></div>
        <ng-container *ngTemplateOutlet="pagerTpl; context: { page: resPage(), pages: resPages(), go: 'results' }"></ng-container>
      }

      <div class="mt-4">
        <div class="flex flex-wrap gap-2 items-center mb-2">
          <b class="text-sm flex-1" style="color:var(--text)">Telegram preview</b>
          <button type="button" class="ib" (click)="preview(r.run_id)">{{ tgPreview() ? 'Refresh preview' : 'Show preview' }}</button>
        </div>
        @if (tgPreview(); as p) {
          <p class="muted mb-2">Channel: {{ p.channel }}{{ p.demo ? ' · 🧪 demo (stored in the Outbox, not sent)' : ' · live' }}</p>
          @if (p.texts.length) {
            <div class="tgwrap">@for (t of p.texts; track $index) { <div class="tg">{{ t }}</div> }</div>
          } @else { <p class="muted">Nothing would be posted: no stock qualified and "No stock today" is off.</p> }
        }
      </div>
    </div>
  }

  <!-- Post history -->
  <div class="card mb-4">
    <div class="flex flex-wrap gap-2 items-center mb-2">
      <h3 class="flex-1">Telegram post history</h3>
      <button type="button" class="ib" (click)="loadPosts()">Refresh</button>
    </div>
    @if (posts().length) {
      <div class="wrap" style="max-height:300px"><table class="table-base">
        <thead><tr><th>When</th><th>Post</th>@if (ctx()?.broad) { <th>Owner</th><th>Institute</th> }<th>Channel</th><th>Status</th><th class="r">Tries</th><th>Problem</th></tr></thead>
        <tbody>@for (p of posts(); track p.id) {
          <tr><td>{{ p.created_at }}</td><td>{{ p.subject }}</td>
            @if (ctx()?.broad) { <td>{{ p.owner }}</td><td>{{ p.institute || 'Retail / platform' }}</td> }
            <td>{{ p.telegram_target === 'INSTITUTE' ? 'Institute' : 'Platform' }}</td>
            <td [class.ok]="p.status === 'SENT'" [class.bad]="p.status === 'FAILED'" [class.warn]="p.status === 'RETRYING'">{{ statusWord(p.status, p.demo) }}</td>
            <td class="r">{{ p.attempts }}</td><td style="white-space:normal;min-width:180px">{{ p.error_message || '' }}</td></tr>
        }</tbody>
      </table></div>
    } @else { <p class="muted">No posts yet.</p> }
  </div>
</section>
  `,
})
export class QsWorkbenchComponent implements OnInit {
  private api = inject(ApiService);
  /** "Open chart" on a result row needs the chart and its strategy permission (Chart, phase 5). */
  readonly canChart = inject(AccessService).can('chart.view') && inject(AccessService).can('chart_strategy.view');

  /** The stock symbol of a result row, from the column the upload marked as the symbol. */
  symbolOf(s: any, r: any): string | null {
    const col = (r?.columns || []).find((c: any) => c.role === 'symbol');
    const v = col ? s[col.name] : null;
    return v ? String(v).trim().toUpperCase() : null;
  }

  ctx = signal<any>(null);
  error = signal('');
  notice = signal('');
  busy = signal<'' | 'upload' | 'save' | 'run'>('');
  check = signal<any>(null);
  uploads = signal<any[]>([]);
  table = signal<any>(null);
  strategies = signal<any[]>([]);
  edit = signal<any>(null);
  cols = signal<Col[]>([]);
  run = signal<any>(null);
  resPage = signal(1);
  tgPreview = signal<any>(null);
  posts = signal<any[]>([]);
  hidden = signal<Set<string>>(new Set());
  colMenu = signal(false);

  file: File | null = null;
  ownerFilter: number | null = null;
  uploadId: number | null = null;
  colsFrom: number | null = null;
  q = '';
  sort = '';
  dir: 'asc' | 'desc' = 'asc';

  visibleCols = computed(() => (this.table()?.columns || []).filter((c: Col) => !this.hidden().has(c.name)));
  resPages = computed(() => Math.max(1, Math.ceil((this.run()?.stocks?.length || 0) / 10)));
  resultPage = computed(() => (this.run()?.stocks || []).slice((this.resPage() - 1) * 10, this.resPage() * 10));
  readOnly = computed(() => !!this.edit()?.read_only);
  access = computed(() => this.tgPreview()?.access || this.ctx()?.telegram);

  ngOnInit() {
    this.api.get<any>(BASE + '/context').subscribe({
      next: r => { this.ctx.set(r.data); this.reloadLists(); },
      error: e => this.fail(e),
    });
  }

  can(p: string): boolean { return !!this.ctx()?.can?.[p]; }

  reloadLists() {
    const params: Record<string, string | number> = this.ownerFilter ? { owner: this.ownerFilter } : {};
    this.api.get<any>(BASE + '/uploads', params).subscribe({
      next: r => {
        this.uploads.set(r.data || []);
        if (!this.uploads().some(u => u.id === this.uploadId)) this.uploadId = this.uploads()[0]?.id ?? null;
        if (this.uploadId) this.openUpload(1); else this.table.set(null);
      },
      error: e => this.fail(e),
    });
    this.api.get<any>(BASE + '/strategies', params).subscribe({ next: r => this.strategies.set(r.data || []), error: e => this.fail(e) });
    this.loadPosts();
  }

  loadPosts() {
    this.api.get<any>(BASE + '/posts', this.ownerFilter ? { owner: this.ownerFilter } : {}).subscribe({ next: r => this.posts.set(r.data || []), error: () => {} });
  }

  // ── Upload ──
  template() {
    this.api.blob(BASE + '/template').subscribe({ next: b => this.save(b, 'qualified-stocks-template.xlsx'), error: e => this.fail(e) });
  }

  pickFile(ev: Event) {
    const f = (ev.target as HTMLInputElement).files?.[0] || null;
    this.file = f;
    this.check.set(null);
    if (!f) return;
    const fd = new FormData();
    fd.append('file', f);
    this.clear();
    this.api.upload<any>(BASE + '/uploads/check', fd).subscribe({ next: r => this.check.set(r.data), error: e => this.fail(e) });
  }

  saveUpload() {
    if (!this.file) return;
    const fd = new FormData();
    fd.append('file', this.file);
    this.busy.set('upload');
    this.clear();
    this.api.upload<any>(BASE + '/uploads', fd).subscribe({
      next: r => {
        this.busy.set(''); this.check.set(r.data); this.notice.set(r.message || 'Saved.');
        this.uploadId = r.data?.upload_id; this.file = null; this.reloadLists();
      },
      error: e => { this.busy.set(''); if (e?.error?.data) this.check.set(e.error.data); this.fail(e); },
    });
  }

  openUpload(page: number) {
    if (!this.uploadId) return;
    const params: Record<string, string | number> = { page, size: 10 };
    if (this.q.trim()) params['q'] = this.q.trim();
    if (this.sort) { params['sort'] = this.sort; params['dir'] = this.dir; }
    this.api.get<any>(`${BASE}/uploads/${this.uploadId}/rows`, params).subscribe({
      next: r => {
        this.table.set(r.data);
        if (!this.edit() || !this.edit().id) { this.colsFrom = this.uploadId; this.cols.set(r.data.columns || []); }
      },
      error: e => this.fail(e),
    });
  }

  sortBy(c: string) {
    if (this.sort === c) this.dir = this.dir === 'asc' ? 'desc' : 'asc'; else { this.sort = c; this.dir = 'asc'; }
    this.openUpload(1);
  }

  toggleCol(name: string) {
    const s = new Set(this.hidden());
    s.has(name) ? s.delete(name) : s.add(name);
    this.hidden.set(s);
  }

  goPage(which: string, p: number) {
    if (!p || isNaN(p)) return;
    if (which === 'table') {
      const t = this.table();
      if (t) this.openUpload(Math.max(1, Math.min(p, t.pages)));
    } else this.resPage.set(Math.max(1, Math.min(p, this.resPages())));
  }

  /** 1 … 4 5 [6] 7 8 … 20, with 0 for a gap. */
  pageList(page: number, pages: number): number[] {
    const out: number[] = [];
    for (let p = 1; p <= pages; p++) {
      if (p === 1 || p === pages || Math.abs(p - page) <= 2) out.push(p);
      else if (out[out.length - 1] !== 0) out.push(0);
    }
    return out;
  }

  // ── Strategy ──
  ownerUploads = computed(() => {
    const e = this.edit();
    const owner = e?.owner_id ?? this.ctx()?.me;
    return this.uploads().filter(u => u.owner_id === owner);
  });

  newStrategy() {
    this.edit.set({ id: null, name: '', mine: true, read_only: false, owner_id: this.ctx()?.me, telegram_on: false, post_when_empty: false,
      base_filter: { type: 'group', op: 'AND', items: [] }, rules: { type: 'group', op: 'AND', items: [] } });
    this.pickColsFrom();
    this.run.set(null); this.tgPreview.set(null);
    this.addRule(this.edit().rules);
  }

  load(s: any) {
    this.clear();
    this.api.get<any>(`${BASE}/strategies/${s.id}`).subscribe({
      next: r => {
        const d = r.data;
        this.edit.set({ ...d, base_filter: this.copy(d.base_filter), rules: this.copy(d.rules) });
        this.pickColsFrom();
        this.tgPreview.set(null);
        this.api.get<any>(`${BASE}/strategies/${s.id}/runs`).subscribe({
          next: x => { const last = (x.data || [])[0]; if (last) this.openRun(last.id); else this.run.set(null); },
          error: () => {},
        });
      },
      error: e => this.fail(e),
    });
  }

  private pickColsFrom() {
    const list = this.ownerUploads();
    this.colsFrom = list.some(u => u.id === this.uploadId) ? this.uploadId : list[0]?.id ?? null;
    this.loadColsFrom();
  }

  loadColsFrom() {
    if (!this.colsFrom) { this.cols.set([]); return; }
    this.api.get<any>(`${BASE}/uploads/${this.colsFrom}/rows`, { page: 1, size: 5 }).subscribe({ next: r => this.cols.set(r.data.columns || []), error: () => this.cols.set([]) });
  }

  cloneIt(s: any) {
    this.clear();
    this.api.post<any>(`${BASE}/strategies/${s.id}/clone`, {}).subscribe({
      next: r => { this.notice.set(r.message); this.reloadLists(); this.load(r.data); },
      error: e => this.fail(e),
    });
  }

  remove(s: any) {
    if (!confirm(`Delete the strategy "${s.name}"? Its past results stay in the audit log.`)) return;
    this.clear();
    this.api.delete<any>(`${BASE}/strategies/${s.id}`).subscribe({
      next: r => { this.notice.set(r.message); if (this.edit()?.id === s.id) { this.edit.set(null); this.run.set(null); } this.reloadLists(); },
      error: e => this.fail(e),
    });
  }

  saveStrategy(asNew: boolean) {
    const e = this.edit();
    if (!e) return;
    const body = { name: asNew && e.name === this.strategies().find(s => s.id === e.id)?.name ? e.name + ' (new)' : e.name,
      base_filter: e.base_filter, rules: e.rules, telegram_on: e.telegram_on, post_when_empty: e.post_when_empty };
    this.busy.set('save');
    this.clear();
    const call = e.id && !asNew ? this.api.put<any>(`${BASE}/strategies/${e.id}`, body) : this.api.post<any>(`${BASE}/strategies`, body);
    call.subscribe({
      next: r => { this.busy.set(''); this.notice.set(r.message || 'Saved.'); const d = r.data; this.edit.set({ ...d, base_filter: this.copy(d.base_filter), rules: this.copy(d.rules) }); this.reloadLists(); },
      error: err => { this.busy.set(''); this.fail(err); },
    });
  }

  runIt() {
    const e = this.edit();
    if (!e?.id) return;
    this.busy.set('run');
    this.clear();
    this.api.post<any>(`${BASE}/strategies/${e.id}/run`, { upload_id: this.colsFrom }).subscribe({
      next: r => {
        this.busy.set(''); this.run.set(r.data); this.resPage.set(1); this.tgPreview.set(null);
        const tg = r.data?.telegram_result;
        this.notice.set(`Run done: ${r.data.qualified} of ${r.data.total} qualified.` + (tg ? ' Telegram: ' + tg.message : ''));
        this.reloadLists();
      },
      error: err => { this.busy.set(''); this.fail(err); },
    });
  }

  openRun(id: number) {
    this.api.get<any>(`${BASE}/runs/${id}`).subscribe({ next: r => { this.run.set(r.data); this.resPage.set(1); }, error: () => this.run.set(null) });
  }

  preview(runId: number) {
    this.api.get<any>(`${BASE}/runs/${runId}/telegram-preview`).subscribe({ next: r => this.tgPreview.set(r.data), error: e => this.fail(e) });
  }

  exportCsv(runId: number) {
    this.api.blob(`${BASE}/runs/${runId}/export`).subscribe({ next: b => this.save(b, `qualified-stocks-run-${runId}.csv`), error: e => this.fail(e) });
  }

  // ── Rule editing ──
  addRule(g: Group) {
    const first = this.cols().find(c => c.type === 'number') || this.cols()[0];
    const text = first?.type === 'text';
    g.items.push({ type: 'rule', column: first?.name || '', op: text ? 'eq' : 'gt', value: text ? { kind: 'text', text: '' } : { kind: 'number', number: null } });
  }

  addGroup(g: Group) {
    const sub: Group = { type: 'group', op: g.op === 'AND' ? 'OR' : 'AND', items: [] };
    this.addRule(sub);
    g.items.push(sub);
  }

  removeAt(path: number[]) {
    const e = this.edit();
    let g: Group = e.rules;
    for (let i = 0; i < path.length - 1; i++) g = g.items[path[i]] as Group;
    g.items.splice(path[path.length - 1], 1);
  }

  move(g: Group, i: number, by: number) {
    const j = i + by;
    if (j < 0 || j >= g.items.length) return;
    [g.items[i], g.items[j]] = [g.items[j], g.items[i]];
  }

  duplicate(g: Group, i: number) { g.items.splice(i + 1, 0, this.copy(g.items[i])); }

  colType(name: string): 'number' | 'text' | undefined { return this.cols().find(c => c.name === name)?.type; }
  isText(r: Rule): boolean { return this.colType(r.column) === 'text'; }
  ruleColumns(_r: Rule): Col[] { return this.cols(); }
  sameTypeColumns(r: Rule): Col[] { const t = this.colType(r.column); return this.cols().filter(c => c.name !== r.column && (!t || c.type === t)); }
  opsFor(r: Rule) { return this.isText(r) ? OPS.filter(o => o.text) : OPS; }
  sym(code: string): string { return SYMBOL[code] || code; }

  /** Keeps a rule consistent after its column, operator or value kind changes. */
  fixRule(r: Rule) {
    const text = this.isText(r);
    if (text && !OPS.find(o => o.code === r.op)?.text) r.op = 'eq';
    if (text && r.value.kind === 'number') r.value = { kind: 'text', text: '' };
    if (!text && r.value.kind === 'text') r.value = { kind: 'number', number: null };
    if (r.value.kind === 'column' && !this.sameTypeColumns(r).some(c => c.name === r.value.column)) r.value.column = '';
    if (r.op === 'between') { if (!r.value2) r.value2 = { kind: r.value.kind === 'column' ? 'column' : 'number', number: null, column: '' }; }
    else delete r.value2;
  }

  // ── Plain English (the server writes the same words) ──
  english(g: Group | null, top = true): string {
    if (!g) return '';
    const parts = g.items.map(it => it.type === 'group' ? this.english(it, false) : this.ruleWords(it)).filter(s => !!s);
    if (!parts.length) return '';
    const joined = parts.join(` ${g.op} `);
    return top || parts.length === 1 ? joined : `(${joined})`;
  }

  private ruleWords(r: Rule): string {
    if (!r.column) return '';
    const op = OPS.find(o => o.code === r.op);
    const text = r.value.kind === 'text';
    const words = text ? (r.op === 'eq' ? 'is' : 'is not') : op?.words || r.op;
    let s = `${r.column} ${words} ${this.valWords(r.value)}`;
    if (r.op === 'between' && r.value2) s += ` and ${this.valWords(r.value2)}`;
    return s;
  }

  private valWords(v: Val): string {
    if (v.kind === 'column') return v.column || '?';
    if (v.kind === 'text') return v.text || '?';
    return v.number == null || (v.number as any) === '' ? '?' : Number(v.number).toLocaleString('en-US', { maximumFractionDigits: 4 });
  }

  // ── Helpers ──
  cell(v: any, c: Col): string {
    if (v == null || v === '') return '—';
    if (c.type === 'number' && typeof v === 'number') return v.toLocaleString('en-IN', { maximumFractionDigits: 4 });
    return String(v);
  }

  statusWord(s: string, demo = false): string {
    if (s === 'SENT' && demo) return '◆ Stored (demo, not sent)';
    return s === 'SENT' ? '✓ Sent' : s === 'FAILED' ? '✕ Failed' : s === 'RETRYING' ? '↻ Retrying' : s === 'SENDING' ? '… Sending' : s;
  }

  private copy<T>(x: T): T { return JSON.parse(JSON.stringify(x)); }

  private save(b: Blob, name: string) {
    const a = document.createElement('a');
    a.href = URL.createObjectURL(b);
    a.download = name;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 2000);
  }

  private clear() { this.error.set(''); this.notice.set(''); }

  private fail(e: any) { this.error.set(e?.error?.message || 'Something went wrong. Try again.'); }
}
