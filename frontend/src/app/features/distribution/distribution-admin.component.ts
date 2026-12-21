import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { StatementViewComponent } from './statement-view.component';

/** Today in the user's own time zone. */
function localDay(offsetDays = 0): string { const d = new Date(); d.setDate(d.getDate() + offsetDays); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); }

/**
 * Distribution (Phase 9, administrators): the network (levels 1 to 3), dated income rules, sales, reversals,
 * other income with a second-person approval, statements and TDS rules, and a calculator that saves nothing.
 */
@Component({
  selector: 'app-distribution-admin',
  standalone: true,
  imports: [CommonModule, FormsModule, StatementViewComponent],
  styles: [`
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border)}
    td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}
    .grid3{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px}
    .grid4{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px}
    @media (max-width:760px){.grid3,.grid4{grid-template-columns:minmax(0,1fr)}}
    label.f{display:block;font-size:13px} label.f .input{margin-top:3px}
    .err{color:var(--tx-dc2626, #DC2626)} .pill{font-size:11px;font-weight:700;padding:2px 8px;border-radius:999px;border:1px solid var(--border)}
    .neg{color:var(--tx-dc2626, #DC2626)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  @if (!stmt()) {
  <div><h1 class="text-xl font-bold">Distribution</h1><p class="text-sm text-slate-400 mt-1">Distributor network, income rules, sales, statements and TDS. Entries and statements are never edited: corrections are reversals.</p></div>
  <div class="flex gap-2 flex-wrap" role="tablist">
    @for (t of tabs; track t.key) { <button role="tab" [attr.aria-selected]="tab === t.key" [class]="tab === t.key ? 'btn-primary' : 'btn-secondary'" (click)="tab = t.key">{{ t.label }}</button> }
  </div>
  @if (msg()) { <p class="text-sm" [class.err]="msg().startsWith('⚠')" role="status">{{ msg() }}</p> }

  @if (d(); as d) {
  @if (tab === 'network') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Add a distributor</h2>
      <div class="grid3 items-end">
        <label class="f">Login *<select class="input" [(ngModel)]="nn.user_id">@for (c of cands(); track c.id) { <option [ngValue]="c.id">{{ c.name }} · {{ c.tr_user_id }} ({{ c.role_code === 'RETAIL' ? 'retail, becomes distributor' : 'distributor' }})</option> }</select></label>
        <label class="f">Upline (empty = level 1)<select class="input" [(ngModel)]="nn.parent_id"><option [ngValue]="null">None: level 1</option>@for (n of uplines(d); track n.id) { <option [ngValue]="n.id">{{ n.name }} · level {{ n.level }}</option> }</select></label>
        <button class="btn-primary" [disabled]="!nn.user_id" (click)="post('/distribution/admin/nodes', nn, 'nn')">Add</button>
      </div>
    </div>
    <div class="tcard tw">
      @if (!d.nodes.length) { <p class="p-4 text-sm muted">No distributors yet.</p> }
      @else { <table><thead><tr><th>Name</th><th>Level</th><th>Upline</th><th>Referral code</th><th>Direct team</th><th class="n">Unstated (₹)</th><th>PAN checked</th><th>Status</th></tr></thead>
        <tbody>@for (n of d.nodes; track n.id) { <tr><td>{{ n.name }} <span class="text-xs muted">{{ n.tr_user_id }}</span></td><td>L{{ n.level }}</td><td>{{ n.parent || '—' }}</td><td><code>{{ n.referral_code }}</code></td><td>{{ n.direct }}</td>
          <td class="n">{{ n.unstated | number:'1.2-2' }}</td>
          <td><label class="text-xs"><input type="checkbox" [checked]="n.pan_verified" (change)="patch(n.id, { pan_verified: $any($event.target).checked })"> {{ n.pan_verified ? 'Yes' : 'No (higher TDS)' }}</label></td>
          <td><select class="input" style="width:auto" [ngModel]="n.status" (ngModelChange)="patch(n.id, { status: $event })"><option value="ACTIVE">Active</option><option value="SUSPENDED">Suspended</option><option value="CLOSED">Closed</option></select></td></tr> }</tbody></table> }
    </div>
  }

  @if (tab === 'rules') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">New income rule</h2>
      <p class="text-xs muted">One rule per product, event and level at any date. A sale pays each level of the seller's chain by its own level's rule; the three percent rules together may not pass 100%.</p>
      <div class="grid4">
        <label class="f">Product code *<input class="input" [(ngModel)]="nr.product_code" placeholder="PLAN_PRO" list="prods"></label>
        <label class="f">Event<select class="input" [(ngModel)]="nr.event"><option value="SALE">Sale</option><option value="RENEWAL">Renewal</option></select></label>
        <label class="f">Level<select class="input" [(ngModel)]="nr.level"><option [ngValue]="1">1</option><option [ngValue]="2">2</option><option [ngValue]="3">3</option></select></label>
        <label class="f">Basis<select class="input" [(ngModel)]="nr.basis"><option value="PERCENT">Percent of sale</option><option value="FIXED">Fixed ₹</option></select></label>
        <label class="f">{{ nr.basis === 'PERCENT' ? 'Percent *' : 'Amount ₹ *' }}<input class="input" type="number" min="0" [(ngModel)]="nr.value"></label>
        <label class="f">Cap ₹ (optional)<input class="input" type="number" min="0" [(ngModel)]="nr.cap_amount"></label>
        <label class="f">Hold days<input class="input" type="number" min="0" max="365" [(ngModel)]="nr.hold_days"></label>
        <label class="f">From *<input class="input" type="date" [(ngModel)]="nr.valid_from"></label>
        <label class="f">To (optional)<input class="input" type="date" [(ngModel)]="nr.valid_to"></label>
        <label class="f">Note<input class="input" [(ngModel)]="nr.note" maxlength="300"></label>
      </div>
      <datalist id="prods">@for (p of d.products; track p) { <option [value]="p"></option> }</datalist>
      <button class="btn-primary" [disabled]="!nr.product_code || !nr.value || !nr.valid_from" (click)="post('/distribution/admin/rules', nr, 'nr')">Add rule</button>
    </div>
    <div class="tcard tw">
      @if (!d.rules.length) { <p class="p-4 text-sm muted">No rules yet.</p> }
      @else { <table><thead><tr><th>Product</th><th>Event</th><th>Level</th><th class="n">Rate</th><th class="n">Cap</th><th>Hold</th><th>From</th><th>To</th><th></th></tr></thead>
        <tbody>@for (r of d.rules; track r.id) { <tr><td>{{ r.product_code }}</td><td>{{ r.event }}</td><td>L{{ r.level }}</td><td class="n">{{ r.basis === 'PERCENT' ? (r.value | number:'1.0-4') + '%' : '₹' + (r.value | number:'1.2-2') }}</td>
          <td class="n">{{ r.cap_amount != null ? '₹' + (r.cap_amount | number:'1.2-2') : '—' }}</td><td>{{ r.hold_days }} d</td><td>{{ r.valid_from }}</td><td>{{ r.valid_to || 'open' }}</td>
          <td>@if (!r.valid_to) { <button class="btn-secondary text-xs" (click)="closeRule('/distribution/admin/rules/' + r.id + '/close')">Close</button> }</td></tr> }</tbody></table> }
    </div>
  }

  @if (tab === 'sales') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Book a sale or renewal</h2>
      <div class="grid4">
        <label class="f">Seller<select class="input" [(ngModel)]="ns.seller_node_id"><option [ngValue]="null">— or give the referral code —</option>@for (n of d.nodes; track n.id) { <option [ngValue]="n.id">{{ n.name }} · L{{ n.level }}</option> }</select></label>
        <label class="f">Referral code<input class="input" [(ngModel)]="ns.referral_code" maxlength="12"></label>
        <label class="f">Product code *<input class="input" [(ngModel)]="ns.product_code" list="prods"></label>
        <label class="f">Event<select class="input" [(ngModel)]="ns.event"><option value="SALE">Sale</option><option value="RENEWAL">Renewal</option></select></label>
        <label class="f">Sale amount ₹ *<input class="input" type="number" min="1" [(ngModel)]="ns.amount"></label>
        <label class="f">Sale date<input class="input" type="date" [(ngModel)]="ns.date" [max]="today"></label>
        <label class="f">Sale reference * (invoice / payment id)<input class="input" [(ngModel)]="ns.sale_ref" maxlength="80"></label>
      </div>
      <div class="flex gap-2 flex-wrap">
        <button class="btn-secondary" [disabled]="!ns.product_code || !ns.amount" (click)="preview(ns)">Preview split</button>
        <button class="btn-primary" [disabled]="!ns.product_code || !ns.amount || !ns.sale_ref || (!ns.seller_node_id && !ns.referral_code)" (click)="post('/distribution/admin/sales', ns, 'ns')">Book</button>
      </div>
      @if (calc(); as c) { <ng-container *ngTemplateOutlet="split; context: { $implicit: c }"></ng-container> }
    </div>
    <div class="tcard tw">
      <h2 class="font-semibold p-3 pb-0">Income entries</h2>
      @if (!d.entries.length) { <p class="p-3 text-sm muted">No entries yet.</p> }
      @else { <table><thead><tr><th>#</th><th>Distributor</th><th>Kind</th><th>Product</th><th>Sale ref</th><th>Seller</th><th class="n">Sale ₹</th><th class="n">Income ₹</th><th>Earned</th><th>Held until</th><th>Statement</th><th></th></tr></thead>
        <tbody>@for (e of d.entries; track e.id) { <tr><td>{{ e.id }}</td><td>{{ e.name }} (L{{ e.level }})</td><td>{{ e.kind }}{{ e.reverses_id ? ' of #' + e.reverses_id : '' }}</td><td>{{ e.product_code || '—' }}</td><td>{{ e.sale_ref || '—' }}</td><td>{{ e.seller || '—' }}</td>
          <td class="n">{{ e.sale_amount != null ? (e.sale_amount | number:'1.2-2') : '—' }}</td><td class="n" [class.neg]="e.amount < 0">{{ e.amount < 0 ? '−' : '' }}{{ abs(e.amount) | number:'1.2-2' }}</td>
          <td>{{ e.earned_on }}</td><td>{{ e.hold_until }}</td><td>{{ e.statement_no || '—' }}</td>
          <td>@if (e.kind !== 'REVERSAL' && !e.reversed_by) { <button class="btn-secondary text-xs" (click)="reverse(e)">Reverse</button> } @else if (e.reversed_by) { <span class="text-xs muted">reversed by #{{ e.reversed_by }}</span> }</td></tr> }</tbody></table> }
    </div>
  }

  @if (tab === 'other') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Other income (needs a second person's approval)</h2>
      <div class="grid3 items-end">
        <label class="f">Distributor *<select class="input" [(ngModel)]="no.node_id">@for (n of d.nodes; track n.id) { <option [ngValue]="n.id">{{ n.name }} · L{{ n.level }}</option> }</select></label>
        <label class="f">Amount ₹ *<input class="input" type="number" min="1" [(ngModel)]="no.amount"></label>
        <label class="f">Reason *<input class="input" [(ngModel)]="no.reason" maxlength="500" placeholder="Contest prize, event fee share…"></label>
      </div>
      <button class="btn-primary" [disabled]="!no.node_id || !no.amount || !no.reason" (click)="post('/distribution/admin/other-income', no, 'no')">Send for approval</button>
    </div>
    <div class="tcard tw">
      @if (!d.other_income.length) { <p class="p-4 text-sm muted">No requests.</p> }
      @else { <table><thead><tr><th>Distributor</th><th class="n">Amount ₹</th><th>Reason</th><th>Asked by</th><th>Status</th><th>Decided by</th><th></th></tr></thead>
        <tbody>@for (o of d.other_income; track o.id) { <tr><td>{{ o.name }}</td><td class="n">{{ o.amount | number:'1.2-2' }}</td><td>{{ o.reason }}</td><td>{{ o.requested_by_name }}</td>
          <td><span class="pill">{{ o.status === 'PENDING' ? '⏳ Pending' : o.status === 'APPROVED' ? '✓ Approved' : '✗ Rejected' }}</span></td><td>{{ o.decided_by_name || '—' }}{{ o.decision_note ? ': ' + o.decision_note : '' }}</td>
          <td class="whitespace-nowrap">@if (o.status === 'PENDING' && d.can_approve) {
            @if (o.requested_by === d.me_id) { <span class="text-xs muted">Another person approves</span> }
            @else { <button class="btn-primary text-xs" (click)="decide(o.id, true)">Approve</button> <button class="btn-secondary text-xs" (click)="decide(o.id, false)">Reject</button> } }</td></tr> }</tbody></table> }
    </div>
  }

  @if (tab === 'statements') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Issue a statement</h2>
      <p class="text-xs muted">Collects every released entry not yet on a statement, up to the period end (leftovers of earlier periods included). TDS uses the rule in force on the period end. Statements cannot be changed afterwards.</p>
      <div class="grid4 items-end">
        <label class="f">Distributor *<select class="input" [(ngModel)]="nst.node_id">@for (n of d.nodes; track n.id) { <option [ngValue]="n.id">{{ n.name }} · L{{ n.level }}</option> }</select></label>
        <label class="f">From *<input class="input" type="date" [(ngModel)]="nst.period_from"></label>
        <label class="f">To *<input class="input" type="date" [(ngModel)]="nst.period_to" [max]="yesterday"></label>
        <button class="btn-primary" [disabled]="!nst.node_id || !nst.period_from || !nst.period_to" (click)="issue()">Issue</button>
      </div>
    </div>
    <div class="tcard tw">
      @if (!d.statements.length) { <p class="p-4 text-sm muted">No statements yet.</p> }
      @else { <table><thead><tr><th>Statement</th><th>Distributor</th><th>Period</th><th>FY</th><th class="n">Gross ₹</th><th class="n">TDS ₹</th><th class="n">Net ₹</th><th>Entries</th><th></th></tr></thead>
        <tbody>@for (s of d.statements; track s.id) { <tr><td>{{ s.statement_no }}</td><td>{{ s.name }}</td><td>{{ s.period_from }} → {{ s.period_to }}</td><td>{{ s.fy }}</td><td class="n">{{ s.gross | number:'1.2-2' }}</td><td class="n">{{ s.tds | number:'1.2-2' }}</td><td class="n">{{ s.net | number:'1.2-2' }}</td><td>{{ s.entry_count }}</td>
          <td><button class="btn-secondary text-xs" (click)="openStmt(s.id)">View / print</button></td></tr> }</tbody></table> }
    </div>
  }

  @if (tab === 'tds') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">New TDS rule</h2>
      <p class="text-xs muted">Enter the section and rates your tax adviser confirms. One rule at a time: close the old one the day before the new one starts. Without a rule in force, statements cannot be issued.</p>
      <div class="grid4">
        <label class="f">Section *<input class="input" [(ngModel)]="nt.section" maxlength="12" placeholder="194H"></label>
        <label class="f">Rate % (PAN checked) *<input class="input" type="number" min="0" max="100" step="0.01" [(ngModel)]="nt.rate_pct"></label>
        <label class="f">Rate % without PAN *<input class="input" type="number" min="0" max="100" step="0.01" [(ngModel)]="nt.rate_no_pan_pct"></label>
        <label class="f">Yearly threshold ₹<input class="input" type="number" min="0" [(ngModel)]="nt.threshold_fy"></label>
        <label class="f">From *<input class="input" type="date" [(ngModel)]="nt.valid_from"></label>
        <label class="f">Note<input class="input" [(ngModel)]="nt.note" maxlength="300"></label>
      </div>
      <button class="btn-primary" [disabled]="!nt.section || nt.rate_pct == null || nt.rate_no_pan_pct == null || !nt.valid_from" (click)="post('/distribution/admin/tds-rules', nt, 'nt')">Add TDS rule</button>
    </div>
    <div class="tcard tw">
      @if (!d.tds_rules.length) { <p class="p-4 text-sm muted">⚠ No TDS rule yet: statements cannot be issued.</p> }
      @else { <table><thead><tr><th>Section</th><th class="n">Rate</th><th class="n">Without PAN</th><th class="n">Yearly threshold ₹</th><th>From</th><th>To</th><th>Note</th><th></th></tr></thead>
        <tbody>@for (t of d.tds_rules; track t.id) { <tr><td>{{ t.section }}</td><td class="n">{{ t.rate_pct }}%</td><td class="n">{{ t.rate_no_pan_pct }}%</td><td class="n">{{ t.threshold_fy | number:'1.2-2' }}</td><td>{{ t.valid_from }}</td><td>{{ t.valid_to || 'open' }}</td><td>{{ t.note }}</td>
          <td>@if (!t.valid_to) { <button class="btn-secondary text-xs" (click)="closeRule('/distribution/admin/tds-rules/' + t.id + '/close')">Close</button> }</td></tr> }</tbody></table> }
    </div>
  }

  @if (tab === 'calc') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Calculator (saves nothing)</h2>
      <div class="grid4">
        <label class="f">Product code *<input class="input" [(ngModel)]="nc.product_code" list="prods"></label>
        <label class="f">Event<select class="input" [(ngModel)]="nc.event"><option value="SALE">Sale</option><option value="RENEWAL">Renewal</option></select></label>
        <label class="f">Sale amount ₹ *<input class="input" type="number" min="1" [(ngModel)]="nc.amount"></label>
        <label class="f">Date<input class="input" type="date" [(ngModel)]="nc.date"></label>
        <label class="f">Seller<select class="input" [(ngModel)]="nc.seller_node_id"><option [ngValue]="null">A seller of level…</option>@for (n of d.nodes; track n.id) { <option [ngValue]="n.id">{{ n.name }} · L{{ n.level }}</option> }</select></label>
        @if (!nc.seller_node_id) { <label class="f">Seller level<select class="input" [(ngModel)]="nc.level"><option [ngValue]="3">3</option><option [ngValue]="2">2</option><option [ngValue]="1">1</option></select></label> }
      </div>
      <button class="btn-primary" [disabled]="!nc.product_code || !nc.amount" (click)="preview(nc)">Calculate</button>
      @if (calc(); as c) { <ng-container *ngTemplateOutlet="split; context: { $implicit: c }"></ng-container> }
    </div>
  }
  }
  } @else {
    <button class="btn-secondary no-print" (click)="stmt.set(null)">‹ Back</button>
    <app-statement-view [s]="stmt()"></app-statement-view>
  }
</div>

<ng-template #split let-c>
  <div class="tw border border-[color:var(--border)] rounded-lg">
    <table><thead><tr><th>Level</th><th>Who</th><th>Rule</th><th class="n">Income ₹</th><th>Released on</th></tr></thead>
      <tbody>@for (r of c.rows; track $index) { <tr><td>L{{ r.level }}</td><td>{{ r.name }}</td>
        <td>@if (r.rule_id) { {{ r.basis === 'PERCENT' ? r.value + '%' : '₹' + r.value }}{{ r.cap != null ? ', cap ₹' + r.cap : '' }}{{ r.capped ? ' (cap applied)' : '' }} } @else { <span class="muted">{{ r.reason }}</span> }</td>
        <td class="n">{{ r.amount != null ? (r.amount | number:'1.2-2') : '—' }}</td><td>{{ r.hold_until || '—' }}</td></tr> }
      <tr><td colspan="3"><b>Total paid out on ₹{{ c.amount | number:'1.2-2' }}</b></td><td class="n"><b>{{ c.total | number:'1.2-2' }}</b></td><td class="text-xs muted">{{ c.note }}</td></tr></tbody></table>
  </div>
</ng-template>`
})
export class DistributionAdminComponent implements OnInit {
  readonly tabs = [{ key: 'network', label: 'Network' }, { key: 'rules', label: 'Income rules' }, { key: 'sales', label: 'Sales & entries' }, { key: 'other', label: 'Other income' },
    { key: 'statements', label: 'Statements' }, { key: 'tds', label: 'TDS' }, { key: 'calc', label: 'Calculator' }];
  tab = 'network';
  d = signal<any>(null); cands = signal<any[]>([]); calc = signal<any>(null); stmt = signal<any>(null); msg = signal('');
  today = localDay(); yesterday = localDay(-1);
  nn: any = { parent_id: null }; nr: any = this.blankRule(); ns: any = this.blankSale(); no: any = {}; nst: any = {}; nt: any = {}; nc: any = { event: 'SALE', level: 3, seller_node_id: null };
  constructor(private api: ApiService) {}
  ngOnInit() { this.load(); }
  blankRule() { return { event: 'SALE', level: 1, basis: 'PERCENT', hold_days: 0, valid_from: localDay() }; }
  blankSale() { return { event: 'SALE', seller_node_id: null, date: localDay() }; }
  abs(n: number) { return Math.abs(n); }
  uplines(d: any) { return (d.nodes || []).filter((n: any) => n.level < 3 && n.status === 'ACTIVE'); }
  private fail = (e: any) => this.msg.set('⚠ ' + (e?.error?.message || 'That did not work.'));
  load() {
    this.api.get<any>('/distribution/admin/overview').subscribe({ next: r => this.d.set(r.data), error: this.fail });
    this.api.get<any>('/distribution/admin/candidates').subscribe({ next: r => this.cands.set(r.data || []) });
  }
  /** reset names the form to clear after success. */
  post(path: string, body: any, reset?: 'nn' | 'nr' | 'ns' | 'no' | 'nt') {
    this.api.post<any>(path, body).subscribe({ next: r => {
      this.msg.set(r.message || 'Saved.');
      if (reset === 'nn') this.nn = { parent_id: null }; else if (reset === 'nr') this.nr = this.blankRule(); else if (reset === 'ns') this.ns = this.blankSale(); else if (reset) (this as any)[reset] = {};
      if (reset !== 'ns') this.calc.set(null);
      this.load(); }, error: this.fail });
  }
  patch(id: number, body: any) { this.api.patch<any>(`/distribution/admin/nodes/${id}`, body).subscribe({ next: r => { this.msg.set(r.message); this.d.set(r.data); }, error: e => { this.fail(e); this.load(); } }); }
  closeRule(path: string) {
    const to = prompt('Last day this rule applies (YYYY-MM-DD):', localDay());
    if (to) this.post(path, { valid_to: to });
  }
  preview(b: any) { this.api.post<any>('/distribution/calculator', b).subscribe({ next: r => this.calc.set(r.data), error: this.fail }); }
  reverse(e: any) {
    const reason = prompt(`Reverse entry #${e.id} (₹${e.amount})? A reversal entry is added; nothing is deleted. Reason:`);
    if (reason) this.post(`/distribution/admin/entries/${e.id}/reverse`, { reason });
  }
  decide(id: number, ok: boolean) {
    const note = ok ? (prompt('Approve. Note (optional):') ?? null) : prompt('Reject. Reason:');
    if (note === null || (!ok && !note)) return;
    this.post(`/distribution/admin/other-income/${id}/${ok ? 'approve' : 'reject'}`, { note });
  }
  issue() { this.api.post<any>('/distribution/admin/statements', this.nst).subscribe({ next: r => { this.msg.set(r.message); this.stmt.set(r.data); this.nst = {}; this.load(); }, error: this.fail }); }
  openStmt(id: number) { this.api.get<any>(`/distribution/admin/statements/${id}`).subscribe({ next: r => this.stmt.set(r.data), error: this.fail }); }
}
