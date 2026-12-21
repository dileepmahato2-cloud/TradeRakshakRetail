import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

/** Today in the user's own time zone (toISOString would give the UTC date, a day behind in India before 05:30). */
function localDay(): string { const d = new Date(); d.setMinutes(d.getMinutes() - d.getTimezoneOffset()); return d.toISOString().slice(0, 10); }

/** Fee Records (Phase 7): manual entries with receipt numbers; no payment gateway. Wrong entries are voided with a reason. */
@Component({
  selector: 'app-fee-records',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border)}
    .grid3{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px}
    @media (max-width:640px){.grid3{grid-template-columns:1fr}}
    label.f{display:block;font-size:13px} label.f input,label.f select{width:100%;margin-top:3px}
    .err{color:var(--tx-dc2626, #DC2626)} .void{text-decoration:line-through;opacity:.7}
    .rc{max-width:560px;margin:0 auto;padding:28px;border:1px solid var(--border-strong)}
    @media print { .no-print{display:none !important} }
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  @if (!rc()) {
  <div><h1 class="text-xl font-bold">Fee Records</h1><p class="text-sm text-slate-400 mt-1">Record fees received by cash, bank, UPI or cheque, and print receipts. Online payment is not built yet.</p></div>
  @if (msg()) { <p class="text-sm" [class.err]="msg().startsWith('⚠')" role="status">{{ msg() }}</p> }
  @if (d(); as d) {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">Record a payment</h2>
      <div class="grid3">
        <label class="f">Student *<select class="input" [(ngModel)]="f.student_id">@for (s of d.students; track s.id) { <option [ngValue]="s.id">{{ s.name }} · {{ s.tr_user_id }}</option> }</select></label>
        <label class="f">Batch<select class="input" [(ngModel)]="f.batch_id" (ngModelChange)="fillFee($event)"><option [ngValue]="null">—</option>@for (b of d.batches; track b.id) { <option [ngValue]="b.id">{{ b.name }}</option> }</select></label>
        <label class="f">Amount received (₹) *<input class="input" type="number" min="1" [(ngModel)]="f.amount"></label>
        <label class="f">Total fee (₹)<input class="input" type="number" min="0" [(ngModel)]="f.fee_due"></label>
        <label class="f">Mode *<select class="input" [(ngModel)]="f.mode">@for (m of d.modes; track m) { <option [value]="m">{{ m }}</option> }</select></label>
        <label class="f">Date *<input class="input" type="date" [(ngModel)]="f.date" [max]="today"></label>
        <label class="f">Reference (UTR, cheque no.)<input class="input" [(ngModel)]="f.reference" maxlength="80"></label>
        <label class="f">Fee type<input class="input" [(ngModel)]="f.fee_type" maxlength="60" placeholder="Course fee, instalment 1…"></label>
        <label class="f">Notes<input class="input" [(ngModel)]="f.notes" maxlength="500"></label>
      </div>
      <button class="btn-primary" [disabled]="!f.student_id || !f.amount || !f.mode" (click)="save()">Record and make receipt</button>
    </div>
    <div class="flex flex-wrap gap-2 items-end">
      <label class="f">Student<select class="input" [(ngModel)]="fs" (ngModelChange)="load()"><option [ngValue]="null">All</option>@for (s of d.students; track s.id) { <option [ngValue]="s.id">{{ s.name }}</option> }</select></label>
      <label class="f">Batch<select class="input" [(ngModel)]="fb" (ngModelChange)="load()"><option [ngValue]="null">All</option>@for (b of d.batches; track b.id) { <option [ngValue]="b.id">{{ b.name }}</option> }</select></label>
      <button class="btn-secondary" (click)="exportCsv()">Export CSV</button>
    </div>
    <div class="tcard tw">
      <h2 class="font-semibold p-3 pb-0">Balances</h2>
      @if (!d.balances.length) { <p class="p-3 text-sm muted">No payments recorded.</p> }
      @else { <table><thead><tr><th>Student</th><th>Batch</th><th>Paid</th><th>Total fee</th><th>Balance</th></tr></thead>
        <tbody>@for (b of d.balances; track $index) { <tr><td>{{ b.student }}</td><td>{{ b.batch || '—' }}</td><td>₹{{ b.paid | number:'1.2-2' }}</td><td>{{ b.fee_due != null ? '₹' + (b.fee_due | number:'1.2-2') : '—' }}</td>
          <td>{{ b.fee_due != null ? '₹' + ((b.fee_due - b.paid) | number:'1.2-2') : '—' }}</td></tr> }</tbody></table> }
    </div>
    <div class="tcard tw">
      <h2 class="font-semibold p-3 pb-0">Payments</h2>
      @if (!d.rows.length) { <p class="p-3 text-sm muted">No payments recorded.</p> }
      @else { <table><thead><tr><th>Receipt</th><th>Date</th><th>Student</th><th>Batch</th><th>Amount</th><th>Mode</th><th>Reference</th><th>Status</th><th></th></tr></thead>
        <tbody>@for (r of d.rows; track r.id) { <tr [class.void]="r.is_void"><td>{{ r.receipt_no }}</td><td>{{ r.payment_date }}</td><td>{{ r.student }}</td><td>{{ r.batch || '—' }}</td><td>₹{{ r.amount | number:'1.2-2' }}</td><td>{{ r.payment_mode }}</td><td>{{ r.payment_ref }}</td>
          <td>{{ r.is_void ? '✗ Void: ' + r.void_reason : '✓ Valid' }}</td>
          <td class="whitespace-nowrap"><button class="btn-secondary text-xs" (click)="open(r.id)">Receipt</button> @if (!r.is_void) { <button class="btn-secondary text-xs" (click)="voidIt(r)">Void</button> }</td></tr> }</tbody></table> }
    </div>
  }
  } @else {
    @if (rc(); as r) {
      <div class="flex gap-2 no-print"><button class="btn-secondary" (click)="rc.set(null)">‹ Back</button><button class="btn-primary" (click)="print()">Print</button></div>
      <div class="rc space-y-2 text-sm">
        <div class="text-lg font-bold">{{ r.institute }}</div>
        @if (r.address) { <div class="muted">{{ r.address }}</div> }
        @if (r.gst_number) { <div class="muted">GSTIN {{ r.gst_number }}</div> }
        <div class="text-base font-semibold mt-3">Fee receipt {{ r.receipt_no }}{{ r.is_void ? ' — VOID' : '' }}</div>
        <div>Date: {{ r.payment_date }}</div>
        <div>Received from: {{ r.student }} ({{ r.tr_user_id }})</div>
        @if (r.batch) { <div>Batch: {{ r.batch }}</div> }
        <div>Amount: <b>₹{{ r.amount | number:'1.2-2' }}</b> by {{ r.payment_mode }}{{ r.payment_ref ? ' · ref ' + r.payment_ref : '' }}</div>
        @if (r.fee_type) { <div>For: {{ r.fee_type }}</div> }
        @if (r.fee_due != null) { <div>Total fee ₹{{ r.fee_due | number:'1.2-2' }} · paid to date ₹{{ r.paid_to_date | number:'1.2-2' }} · balance ₹{{ r.balance | number:'1.2-2' }}</div> }
        @if (r.is_void) { <div class="err">Voided: {{ r.void_reason }}</div> }
        <div class="muted mt-4">Recorded by {{ r.recorded_by }}. This receipt records a payment made outside TradeRakshak.</div>
      </div>
    }
  }
</div>`
})
export class FeeRecordsComponent implements OnInit {
  d = signal<any>(null); rc = signal<any>(null); msg = signal('');
  today = localDay();
  f: any = this.blank(); fs: number | null = null; fb: number | null = null;
  constructor(private api: ApiService) {}
  ngOnInit() { this.load(); }
  blank() { return { student_id: null, batch_id: null, amount: null, fee_due: null, mode: 'UPI', date: localDay(), reference: '', fee_type: '', notes: '' }; }
  private q() { const p: string[] = []; if (this.fs) p.push('student=' + this.fs); if (this.fb) p.push('batch=' + this.fb); return p.length ? '?' + p.join('&') : ''; }
  load() { this.api.get<any>('/learning/fees' + this.q()).subscribe({ next: r => this.d.set(r.data), error: e => this.msg.set('⚠ ' + (e?.error?.message || 'Could not load.')) }); }
  fillFee(id: number | null) { const b = (this.d()?.batches || []).find((x: any) => x.id === id); if (b?.fee && !this.f.fee_due) this.f.fee_due = b.fee; }
  save() { this.api.post<any>('/learning/fees', this.f).subscribe({ next: r => { this.msg.set(r.message); this.f = this.blank(); this.rc.set(r.data); this.load(); }, error: e => this.msg.set('⚠ ' + (e?.error?.message || 'Not recorded.')) }); }
  open(id: number) { this.api.get<any>(`/learning/fees/${id}`).subscribe({ next: r => this.rc.set(r.data) }); }
  voidIt(r: any) {
    const reason = prompt(`Void receipt ${r.receipt_no}? Give the reason (it stays on the record):`);
    if (!reason) return;
    this.api.post<any>(`/learning/fees/${r.id}/void`, { reason }).subscribe({ next: x => { this.msg.set(x.message); this.load(); }, error: e => this.msg.set('⚠ ' + (e?.error?.message || 'Not voided.')) });
  }
  exportCsv() { this.api.blob('/learning/fees/export' + this.q()).subscribe(b => { const a = document.createElement('a'); a.href = URL.createObjectURL(b); a.download = 'fee-records.csv'; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 5000); }); }
  print() { window.print(); }
}
