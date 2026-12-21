import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { StatementViewComponent } from './statement-view.component';

/** My Network & Income (Phase 9): the distributor's own code, team, income entries, statements and a split preview. */
@Component({
  selector: 'app-my-income',
  standalone: true,
  imports: [CommonModule, FormsModule, StatementViewComponent],
  styles: [`
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border)} td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}
    .kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
    @media (max-width:760px){.kpis{grid-template-columns:repeat(2,minmax(0,1fr))}}
    .grid4{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px}
    @media (max-width:760px){.grid4{grid-template-columns:minmax(0,1fr)}}
    label.f{display:block;font-size:13px} label.f .input{margin-top:3px}
    .err{color:var(--tx-dc2626, #DC2626)} .neg{color:var(--tx-dc2626, #DC2626)} .pill{font-size:11px;font-weight:700;padding:2px 8px;border-radius:999px;border:1px solid var(--border)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  @if (!stmt()) {
  <div><h1 class="text-xl font-bold">My Network &amp; Income</h1><p class="text-sm text-slate-400 mt-1">Your referral code, your team and what you have earned.</p></div>
  @if (msg()) { <p class="text-sm" [class.err]="msg().startsWith('⚠')" role="status">{{ msg() }}</p> }
  @if (d(); as d) {
    @if (!d.node) { <div class="tcard p-4 text-sm">You are not in the distributor network yet. The TradeRakshak team adds you and gives you a referral code.</div> }
    @else {
      <div class="kpis">
        <div class="tcard p-3"><div class="text-xs muted">Referral code</div><div class="text-lg font-bold"><code>{{ d.node.referral_code }}</code></div>
          <div class="text-xs mt-1" style="overflow-wrap:anywhere">Sign-up link: <code>{{ link(d.node.referral_code) }}</code>
            <button class="btn-link underline ml-1" type="button" (click)="copy(link(d.node.referral_code))">{{ copied ? '✓ Copied' : 'Copy' }}</button></div>
          <div class="text-xs muted">People who sign up with your code are yours; their payments book your income automatically.</div><div class="text-xs muted">Level {{ d.node.level }}{{ d.node.upline ? ' · upline ' + d.node.upline : '' }}{{ d.node.status !== 'ACTIVE' ? ' · ⚠ ' + d.node.status : '' }}</div></div>
        <div class="tcard p-3"><div class="text-xs muted">⏳ Held</div><div class="text-lg font-bold">₹{{ d.totals.held | number:'1.2-2' }}</div><div class="text-xs muted">waiting for the hold period</div></div>
        <div class="tcard p-3"><div class="text-xs muted">✓ Released, not yet stated</div><div class="text-lg font-bold">₹{{ d.totals.released | number:'1.2-2' }}</div><div class="text-xs muted">goes on your next statement</div></div>
        <div class="tcard p-3"><div class="text-xs muted">On statements</div><div class="text-lg font-bold">₹{{ d.totals.stated | number:'1.2-2' }}</div><div class="text-xs muted">gross, before TDS</div></div>
      </div>
      @if (!d.node.pan_verified) { <p class="text-xs">⚠ Your PAN is not checked yet, so TDS is deducted at the higher rate. Ask the TradeRakshak team to check it.</p> }
      <div class="tcard tw">
        <h2 class="font-semibold p-3 pb-0">My team</h2>
        @if (!d.team.length) { <p class="p-3 text-sm muted">No one in your team yet.</p> }
        @else { <table><thead><tr><th>Name</th><th>Level</th><th>Their team</th><th>Status</th><th>Joined</th></tr></thead>
          <tbody>@for (t of d.team; track t.id) { <tr><td>{{ t.name }}</td><td>L{{ t.level }}</td><td>{{ t.team }}</td><td>{{ t.status }}</td><td>{{ t.created_at | date:'d MMM y' }}</td></tr> }</tbody></table> }
      </div>
      <div class="tcard tw">
        <h2 class="font-semibold p-3 pb-0">Income</h2>
        @if (!d.entries.length) { <p class="p-3 text-sm muted">No income yet.</p> }
        @else { <table><thead><tr><th>Earned</th><th>Kind</th><th>Product</th><th>Sale ref</th><th class="n">Sale ₹</th><th class="n">Income ₹</th><th>State</th><th>Statement</th></tr></thead>
          <tbody>@for (e of d.entries; track e.id) { <tr><td>{{ e.earned_on }}</td><td>{{ e.kind }}{{ e.reverses_id ? ' (correction)' : '' }}</td><td>{{ e.product_code || '—' }}</td><td>{{ e.sale_ref || e.note || '—' }}</td>
            <td class="n">{{ e.sale_amount != null ? (e.sale_amount | number:'1.2-2') : '—' }}</td><td class="n" [class.neg]="e.amount < 0">{{ e.amount < 0 ? '−' : '' }}{{ abs(e.amount) | number:'1.2-2' }}</td>
            <td><span class="pill">{{ e.state === 'HELD' ? '⏳ Held to ' + e.hold_until : e.state === 'RELEASED' ? '✓ Released' : '▣ Stated' }}</span></td><td>{{ e.statement_no || '—' }}</td></tr> }</tbody></table> }
      </div>
      <div class="tcard tw">
        <h2 class="font-semibold p-3 pb-0">Statements</h2>
        @if (!d.statements.length) { <p class="p-3 text-sm muted">No statements yet.</p> }
        @else { <table><thead><tr><th>Statement</th><th>Period</th><th class="n">Gross ₹</th><th class="n">TDS ₹</th><th class="n">Net ₹</th><th></th></tr></thead>
          <tbody>@for (s of d.statements; track s.id) { <tr><td>{{ s.statement_no }}</td><td>{{ s.period_from }} → {{ s.period_to }}</td><td class="n">{{ s.gross | number:'1.2-2' }}</td><td class="n">{{ s.tds | number:'1.2-2' }}</td><td class="n">{{ s.net | number:'1.2-2' }}</td>
            <td><button class="btn-secondary text-xs" (click)="open(s.id)">View / print</button></td></tr> }</tbody></table> }
      </div>
      <div class="tcard p-4 space-y-3">
        <h2 class="font-semibold">What would a sale pay?</h2>
        <div class="grid4 items-end">
          <label class="f">Product<select class="input" [(ngModel)]="c.product_code">@for (p of d.products; track p) { <option [value]="p">{{ p }}</option> }</select></label>
          <label class="f">Event<select class="input" [(ngModel)]="c.event"><option value="SALE">Sale</option><option value="RENEWAL">Renewal</option></select></label>
          <label class="f">Sale amount ₹<input class="input" type="number" min="1" [(ngModel)]="c.amount"></label>
          <button class="btn-primary" [disabled]="!c.product_code || !c.amount" (click)="calc()">Calculate</button>
        </div>
        @if (res(); as r) {
          <div class="tw"><table><thead><tr><th>Level</th><th>Who</th><th class="n">Income ₹</th><th>Released on</th></tr></thead>
            <tbody>@for (x of r.rows; track $index) { <tr><td>L{{ x.level }}</td><td>{{ x.name }}</td><td class="n">{{ x.amount != null ? (x.amount | number:'1.2-2') : '—' }}</td><td>{{ x.hold_until || x.reason }}</td></tr> }</tbody></table></div>
          <p class="text-xs muted">{{ r.note }} Figures follow today's rules.</p>
        }
      </div>
    }
  }
  } @else {
    <button class="btn-secondary no-print" (click)="stmt.set(null)">‹ Back</button>
    <app-statement-view [s]="stmt()"></app-statement-view>
  }
</div>`
})
export class MyIncomeComponent implements OnInit {
  copied = false;
  link(code: string): string { return `${location.origin}/register?ref=${encodeURIComponent(code)}`; }
  copy(text: string): void { navigator.clipboard?.writeText(text).then(() => { this.copied = true; setTimeout(() => this.copied = false, 2000); }); }
  d = signal<any>(null); res = signal<any>(null); stmt = signal<any>(null); msg = signal('');
  c: any = { event: 'SALE' };
  constructor(private api: ApiService) {}
  abs(n: number) { return Math.abs(n); }
  ngOnInit() { this.api.get<any>('/distribution/me').subscribe({ next: r => { this.d.set(r.data); this.c.product_code = r.data?.products?.[0]; }, error: e => this.msg.set('⚠ ' + (e?.error?.message || 'Could not load.')) }); }
  calc() { this.api.post<any>('/distribution/calculator', this.c).subscribe({ next: r => this.res.set(r.data), error: e => this.msg.set('⚠ ' + (e?.error?.message || 'Could not calculate.')) }); }
  open(id: number) { this.api.get<any>(`/distribution/me/statements/${id}`).subscribe({ next: r => this.stmt.set(r.data) }); }
}
