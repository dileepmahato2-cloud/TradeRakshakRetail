import { Component, Input } from '@angular/core';
import { CommonModule } from '@angular/common';

/** A printable income statement (shared by the admin and distributor screens). */
@Component({
  selector: 'app-statement-view',
  standalone: true,
  imports: [CommonModule],
  styles: [`
    .st{max-width:820px;margin:12px auto 0;padding:24px;border:1px solid var(--border-strong)}
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:6px 8px;border-bottom:1px solid var(--border)} td.n,th.n{text-align:right;font-variant-numeric:tabular-nums}
    .neg{color:var(--tx-dc2626, #DC2626)}
    @media print { :host ::ng-deep .no-print{display:none !important} }
  `],
  template: `
@if (s) {
  <div class="flex no-print mt-2"><button class="btn-primary" (click)="print()">Print</button></div>
  <div class="st space-y-3 text-sm">
    <div class="flex flex-wrap justify-between gap-2">
      <div><div class="text-lg font-bold">Income statement {{ s.statement_no }}</div><div class="muted">FY {{ s.fy }} · {{ s.period_from }} to {{ s.period_to }}</div></div>
      <div class="text-right"><div class="font-semibold">{{ s.name }}</div><div class="muted">{{ s.tr_user_id }} · Level {{ s.level }} · Code {{ s.referral_code }}</div></div>
    </div>
    <div class="tw"><table><thead><tr><th>#</th><th>Kind</th><th>Product</th><th>Sale ref</th><th>Seller</th><th class="n">Sale ₹</th><th class="n">Income ₹</th><th>Earned</th></tr></thead>
      <tbody>@for (e of s.entries; track e.id) { <tr><td>{{ e.id }}</td><td>{{ e.kind }}{{ e.reverses_id ? ' of #' + e.reverses_id : '' }}</td><td>{{ e.product_code || '—' }}</td><td>{{ e.sale_ref || e.note || '—' }}</td><td>{{ e.seller || '—' }}</td>
        <td class="n">{{ e.sale_amount != null ? (e.sale_amount | number:'1.2-2') : '—' }}</td><td class="n" [class.neg]="e.amount < 0">{{ e.amount < 0 ? '−' : '' }}{{ abs(e.amount) | number:'1.2-2' }}</td><td>{{ e.earned_on }}</td></tr> }</tbody></table></div>
    <table style="max-width:360px;margin-left:auto">
      <tr><td>Gross income</td><td class="n">₹{{ s.gross | number:'1.2-2' }}</td></tr>
      <tr><td>TDS u/s {{ s.section }} at {{ s.tds_rate_pct }}% on ₹{{ s.tds_base | number:'1.2-2' }}</td><td class="n">− ₹{{ s.tds | number:'1.2-2' }}</td></tr>
      <tr><td><b>Net payable</b></td><td class="n"><b>₹{{ s.net | number:'1.2-2' }}</b></td></tr>
    </table>
    <p class="text-xs muted">Issued {{ s.created_at | date:'d MMM y, HH:mm' }} by {{ s.issued_by }}. A statement is never changed: a correction appears as a reversal in a later statement. Income from distributing plans and courses; it is not investment advice.</p>
  </div>
}`
})
export class StatementViewComponent {
  @Input() s: any;
  abs(n: number) { return Math.abs(n); }
  print() { window.print(); }
}
