import { Component, EventEmitter, Input, OnDestroy, Output, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

type Segment = 'EQUITY' | 'FUTURES' | 'OPTIONS';

/**
 * Record or correct a manual trade: Equity, Futures or Options, Manual (real money) or Paper.
 *
 * The preview under the form is the server's own calculation (the same function that stores the
 * trade), so what you see is what gets saved. The server also re-checks every rule shown here: a
 * request sent straight to the API meets the same validation.
 */
@Component({
  selector: 'app-trade-form',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    :host{display:block}
    .row{display:grid;grid-template-columns:repeat(6,minmax(0,1fr));gap:10px;margin-bottom:10px}
    .row .s2{grid-column:span 2}.row .s3{grid-column:span 3}.row .s6{grid-column:1/-1}
    label{color:var(--text-muted);font-size:10.5px;font-weight:800;display:block;margin-bottom:3px}
    .input{background:var(--bg-deep);border:1px solid var(--border-strong);border-radius:6px;color:var(--tx-ffffff, #fff);padding:8px 9px;font-size:12px;width:100%}
    .input[readonly]{opacity:.75;cursor:default}
    .input.bad{border-color:var(--danger-border, var(--bd-dc2626, #dc2626))}
    .err{color:var(--danger-text, var(--tx-f87171, #f87171));font-size:10.5px;margin-top:3px;line-height:1.35}
    .hint{color:var(--text-faint);font-size:10px;margin-top:3px}
    .tog{display:inline-flex;border:1px solid var(--border-strong);border-radius:8px;overflow:hidden}
    .tog button{border:0;background:var(--surface);color:var(--text-2);padding:7px 14px;font-size:12px;font-weight:800;cursor:pointer}
    .tog button.on{background:var(--primary-soft);color:var(--primary-text)}
    .tog button+button{border-left:1px solid var(--border-strong)}
    .tog button.sell.on{background:var(--danger-soft);color:var(--danger-text)}
    .btn{border:1px solid var(--border-strong);border-radius:7px;padding:8px 13px;font-size:12px;font-weight:800;cursor:pointer;color:var(--text);background:var(--surface-raised)}
    .btn:disabled{opacity:.5;cursor:default}
    .primary{background:var(--bg-2563eb, #2563eb);border-color:var(--bd-2563eb, #2563eb);color:#fff}
    .head{display:flex;flex-wrap:wrap;gap:10px 18px;align-items:flex-end;margin-bottom:12px}
    .pv{background:var(--surface-sunken);border:1px solid var(--border);border-radius:8px;padding:11px 12px;margin-top:4px}
    .pv-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:9px;font-size:11px}
    .pv-l{color:var(--text-faint)} .pv-v{font-weight:800;font-size:14px;color:var(--text);font-variant-numeric:tabular-nums}
    .good{color:var(--tx-5ff5cd, #15803d)} .danger{color:var(--tx-ff6b6b, #dc2626)}
    .sug{position:absolute;z-index:40;top:100%;left:0;right:0;margin-top:3px;background:var(--surface-sunken);border:1px solid var(--border-strong);border-radius:6px;max-height:230px;overflow-y:auto;box-shadow:0 8px 22px rgba(0,0,0,.35)}
    .sug div{padding:6px 9px;cursor:pointer;border-bottom:1px solid var(--surface-raised)}
    .msg{margin-top:12px;border-radius:7px;padding:9px 11px;font-size:11.5px;line-height:1.55}
    @media (max-width:1000px){ .row{grid-template-columns:repeat(3,minmax(0,1fr))} .row .s3{grid-column:span 3} }
    @media (max-width:640px){ .row{grid-template-columns:repeat(2,minmax(0,1fr))} .row .s2,.row .s3{grid-column:span 2} }
  `],
  template: `
<div class="head">
  <div>
    <label>Trade type</label>
    <div class="tog" role="group" aria-label="Trade type">
      <button type="button" [class.on]="f.tradeType === 'MANUAL'" (click)="set('tradeType','MANUAL')" title="A real-money trade you placed with your broker">Manual</button>
      <button type="button" [class.on]="f.tradeType === 'PAPER'" (click)="set('tradeType','PAPER')" title="A simulated trade">Paper</button>
    </div>
  </div>
  <div style="min-width:150px;">
    <label for="tf-seg">Segment</label>
    <select id="tf-seg" class="input" [ngModel]="f.segment" (ngModelChange)="setSegment($event)">
      <option value="EQUITY">Equity</option><option value="FUTURES">Futures</option><option value="OPTIONS">Options</option>
    </select>
  </div>
  <div>
    <label>Side</label>
    <div class="tog" role="group" aria-label="Side">
      <button type="button" [class.on]="f.side === 'BUY'" (click)="set('side','BUY')">Buy</button>
      <button type="button" class="sell" [class.on]="f.side === 'SELL'" (click)="set('side','SELL')">Sell</button>
    </div>
  </div>
  @if (f.segment === 'OPTIONS') {
    <div>
      <label>Option</label>
      <div class="tog" role="group" aria-label="Option type">
        <button type="button" [class.on]="f.optionType === 'CE'" (click)="set('optionType','CE')">CE</button>
        <button type="button" [class.on]="f.optionType === 'PE'" (click)="set('optionType','PE')">PE</button>
      </div>
      @if (show('optionType')) { <div class="err">{{ errs['optionType'] }}</div> }
    </div>
  }
</div>

<div class="row">
  <div class="s2" style="position:relative;">
    <label for="tf-sym">{{ f.segment === 'EQUITY' ? 'Symbol' : 'Underlying' }} *</label>
    <input id="tf-sym" class="input" [class.bad]="show('symbol')" [ngModel]="f.symbol" autocomplete="off"
           (ngModelChange)="onSymbol($event)" (focus)="symFocus = true" (blur)="symBlur()" (keydown)="symKey($event)"
           [placeholder]="f.segment === 'EQUITY' ? 'Type to search, e.g. RELIANCE' : 'e.g. NIFTY, BANKNIFTY, RELIANCE'">
    @if (symFocus && sugs.length) {
      <div class="sug" role="listbox">
        @for (s of sugs; track s.symbol; let i = $index) {
          <div role="option" (mousedown)="pick(s)" [style.background]="i === hi ? 'var(--primary-soft)' : 'transparent'">
            <div style="font-size:12px;font-weight:800;color:var(--text);">{{ s.symbol }}</div>
            <div style="font-size:9.5px;color:var(--text-muted);">{{ s.name }}</div>
          </div>
        }
      </div>
    }
    @if (show('symbol')) { <div class="err">{{ errs['symbol'] }}</div> }
    @if (f.segment !== 'EQUITY' && metaNote) { <div class="hint">{{ metaNote }}</div> }
  </div>

  @if (f.segment === 'EQUITY') {
    <div>
      <label for="tf-qty">Quantity *</label>
      <input id="tf-qty" class="input" [class.bad]="show('quantity')" type="number" min="1" step="1" [ngModel]="f.quantity" (ngModelChange)="set('quantity',$event)">
      @if (show('quantity')) { <div class="err">{{ errs['quantity'] }}</div> }
    </div>
    <div>
      <label for="tf-prod" title="Delivery is held overnight; Intraday is squared off the same day. The charges differ.">Product</label>
      <select id="tf-prod" class="input" [ngModel]="f.productType" (ngModelChange)="set('productType',$event)">
        <option value="DELIVERY">Delivery</option><option value="INTRADAY">Intraday</option>
      </select>
    </div>
  } @else {
    <div>
      <label for="tf-exp">Expiry *</label>
      @if (expiries().length && !customExpiry) {
        <select id="tf-exp" class="input" [class.bad]="show('expiry')" [ngModel]="f.expiry" (ngModelChange)="onExpiry($event)">
          <option value="">Choose…</option>
          @for (e of expiries(); track e) { <option [value]="e">{{ e }}</option> }
          <option value="__other">Other date…</option>
        </select>
      } @else {
        <input id="tf-exp" class="input" [class.bad]="show('expiry')" type="date" [ngModel]="f.expiry" (ngModelChange)="onExpiry($event)">
      }
      @if (show('expiry')) { <div class="err">{{ errs['expiry'] }}</div> }
    </div>
    @if (f.segment === 'OPTIONS') {
      <div>
        <label for="tf-strike">Strike *</label>
        <input id="tf-strike" class="input" [class.bad]="show('strike')" type="number" min="0" step="0.05" list="tf-strikes"
               [ngModel]="f.strike" (ngModelChange)="set('strike',$event)">
        <datalist id="tf-strikes">@for (k of strikes; track k) { <option [value]="k"></option> }</datalist>
        @if (show('strike')) { <div class="err">{{ errs['strike'] }}</div> }
      </div>
    }
    <div>
      <label for="tf-lot">Lot size *</label>
      <input id="tf-lot" class="input" [class.bad]="show('lotSize')" type="number" min="1" step="1" [ngModel]="f.lotSize" (ngModelChange)="set('lotSize',$event)">
      @if (show('lotSize')) { <div class="err">{{ errs['lotSize'] }}</div> }
      @else if (lotFromMaster) { <div class="hint">From the instrument master</div> }
    </div>
    <div>
      <label for="tf-lots">Lots *</label>
      <input id="tf-lots" class="input" [class.bad]="show('lots')" type="number" min="1" step="1" [ngModel]="f.lots" (ngModelChange)="set('lots',$event)">
      @if (show('lots')) { <div class="err">{{ errs['lots'] }}</div> }
    </div>
    <div>
      <label for="tf-q">Quantity</label>
      <input id="tf-q" class="input" readonly tabindex="-1" [value]="qty() || ''" title="Lots × lot size">
    </div>
  }
</div>

<div class="row">
  <div>
    <label for="tf-ed">Entry date *</label>
    <input id="tf-ed" class="input" [class.bad]="show('entryDate')" type="date" [ngModel]="f.entryDate" (ngModelChange)="set('entryDate',$event)">
    @if (show('entryDate')) { <div class="err">{{ errs['entryDate'] }}</div> }
  </div>
  <div>
    <label for="tf-ep">{{ f.segment === 'OPTIONS' ? 'Entry premium' : 'Entry price' }} *</label>
    <input id="tf-ep" class="input" [class.bad]="show('entryPrice')" type="number" min="0" step="0.05" [ngModel]="f.entryPrice" (ngModelChange)="set('entryPrice',$event)">
    @if (show('entryPrice')) { <div class="err">{{ errs['entryPrice'] }}</div> }
  </div>
  <div>
    <label for="tf-xd">Exit date</label>
    <input id="tf-xd" class="input" [class.bad]="show('exitDate')" type="date" [ngModel]="f.exitDate" (ngModelChange)="set('exitDate',$event)">
    @if (show('exitDate')) { <div class="err">{{ errs['exitDate'] }}</div> }
  </div>
  <div>
    <label for="tf-xp" title="Leave blank to keep the position open">{{ f.segment === 'OPTIONS' ? 'Exit premium' : 'Exit price' }}</label>
    <input id="tf-xp" class="input" [class.bad]="show('exitPrice')" type="number" min="0" step="0.05" placeholder="blank = open"
           [ngModel]="f.exitPrice" (ngModelChange)="set('exitPrice',$event)">
    @if (show('exitPrice')) { <div class="err">{{ errs['exitPrice'] }}</div> }
  </div>
  <div>
    <label for="tf-ch" title="Leave blank to calculate brokerage, STT, exchange, SEBI, stamp duty and GST at Dhan's rates. A typed figure is the whole trade's charges.">Charges</label>
    <input id="tf-ch" class="input" [class.bad]="show('charges')" type="number" min="0" step="0.01" placeholder="Auto (Dhan rates)"
           [ngModel]="f.charges" (ngModelChange)="set('charges',$event)">
    @if (show('charges')) { <div class="err">{{ errs['charges'] }}</div> }
  </div>
  <div>
    <label for="tf-tag">Strategy tag</label>
    <input id="tf-tag" class="input" [ngModel]="f.strategyTag" (ngModelChange)="set('strategyTag',$event)" placeholder="e.g. Breakout" maxlength="60">
  </div>
</div>

<div class="row">
  <div>
    <label for="tf-sl">Stop loss</label>
    <input id="tf-sl" class="input" type="number" min="0" step="0.05" [ngModel]="f.stopLoss" (ngModelChange)="set('stopLoss',$event)" placeholder="Optional">
  </div>
  <div>
    <label for="tf-tg">Target</label>
    <input id="tf-tg" class="input" type="number" min="0" step="0.05" [ngModel]="f.targetPrice" (ngModelChange)="set('targetPrice',$event)" placeholder="Optional">
  </div>
  <div>
    <label for="tf-sec">Sector</label>
    <input id="tf-sec" class="input" [ngModel]="f.sector" (ngModelChange)="set('sector',$event)" placeholder="Optional">
  </div>
  <div class="s3">
    <label for="tf-notes">Notes * &mdash; why this trade?</label>
    <input id="tf-notes" class="input" [class.bad]="show('notes')" [ngModel]="f.notes" (ngModelChange)="set('notes',$event)" placeholder="Why the trade was taken">
    @if (show('notes')) { <div class="err">{{ errs['notes'] }}</div> }
  </div>
</div>

<!-- Live preview: the server's own calculation, the same one that stores the trade. -->
<div class="pv" aria-live="polite">
  <div class="pv-grid">
    <div><div class="pv-l">Instrument</div><div class="pv-v" style="font-size:12.5px;">{{ pv?.instrument || '—' }}</div></div>
    <div><div class="pv-l">Quantity</div><div class="pv-v">{{ qty() || '—' }}</div></div>
    <div><div class="pv-l">{{ pv?.investedLabel || 'Invested' }}</div><div class="pv-v">{{ money(pv?.invested) }}</div></div>
    <div><div class="pv-l">Charges {{ pv?.chargesSource === 'USER' ? '(typed)' : '(Dhan rates)' }}</div><div class="pv-v" style="color:var(--tx-fbbf24, #b45309);">{{ money(pv?.charges) }}</div></div>
    @if (pv?.netPnl != null) {
      <div><div class="pv-l">Gross P/L</div><div class="pv-v" [class.good]="pv.grossPnl > 0" [class.danger]="pv.grossPnl < 0">{{ money(pv.grossPnl) }}</div></div>
      <div><div class="pv-l">Net P/L</div><div class="pv-v" [class.good]="pv.netPnl > 0" [class.danger]="pv.netPnl < 0">{{ money(pv.netPnl) }}
        @if (pv.returnPct != null) { <span style="font-size:10px;color:var(--text-faint);">({{ pv.returnPct | number:'1.2-2' }}%)</span> }</div></div>
    } @else {
      <div><div class="pv-l">P/L</div><div class="pv-v" style="font-size:11.5px;color:var(--text-faint);">Shown once an exit price is given</div></div>
    }
  </div>
</div>

@if (msg) {
  <div class="msg" role="status"
       [style.color]="msgOk ? 'var(--tx-5ff5cd, #15803d)' : 'var(--tx-fca5a5, #b91c1c)'"
       [style.background]="msgOk ? 'var(--bg-0b3b37, #ecfdf5)' : 'var(--bg-3b1116, #fef2f2)'">{{ msg }}</div>
}
<div style="display:flex;gap:9px;margin-top:14px;flex-wrap:wrap;">
  <button class="btn primary" type="button" (click)="submit()" [disabled]="saving()">
    {{ saving() ? 'Saving...' : (editId ? 'Save changes' : 'Record trade') }}</button>
  @if (editId) {
    <button class="btn" type="button" (click)="cancel.emit()" [disabled]="saving()">Cancel</button>
  } @else {
    <button class="btn" type="button" (click)="reset()" [disabled]="saving()">Clear</button>
  }
  <span style="font-size:10.5px;color:var(--text-faint);align-self:center;">No broker order is placed. Recording a trade is not an instruction to trade.</span>
</div>
  `
})
export class TradeFormComponent implements OnDestroy {
  /** A row to correct (from All Trades or Open Positions); absent = a new trade. */
  @Input() set trade(t: any) { if (t) this.load(t); }
  @Output() saved = new EventEmitter<string>();
  @Output() cancel = new EventEmitter<void>();

  f: any = this.blank();
  editId: number | null = null;
  errs: Record<string, string> = {};
  touched = new Set<string>();
  submitted = false;
  pv: any = null;
  msg = '';
  msgOk = false;
  saving = signal(false);
  expiries = signal<string[]>([]);
  customExpiry = false;
  strikes: number[] = [];
  lotFromMaster = false;
  metaNote = '';
  private meta: any = null;

  sugs: Array<{ symbol: string; name: string }> = [];
  symFocus = false;
  hi = -1;
  private symTimer: any;
  private pvTimer: any;
  private pvSeq = 0;

  constructor(private api: ApiService) {}

  ngOnDestroy(): void { clearTimeout(this.symTimer); clearTimeout(this.pvTimer); }

  private blank(): any {
    return {
      tradeType: 'MANUAL', segment: 'EQUITY', side: 'BUY', optionType: 'CE', symbol: '', quantity: null,
      productType: 'DELIVERY', expiry: '', strike: null, lotSize: null, lots: 1,
      entryDate: new Date().toISOString().slice(0, 10), entryPrice: null, exitDate: '', exitPrice: null,
      charges: null, strategyTag: '', notes: '', stopLoss: null, targetPrice: null, sector: ''
    };
  }

  reset(): void {
    this.f = this.blank();
    this.editId = null;
    this.errs = {}; this.touched.clear(); this.submitted = false; this.pv = null;
    this.expiries.set([]); this.strikes = []; this.meta = null; this.metaNote = ''; this.lotFromMaster = false;
  }

  private load(t: any): void {
    this.reset();
    this.editId = t.id ?? null;
    const seg: Segment = (t.segment || 'EQUITY').toUpperCase();
    const mode = String(t.tradingMode || t.accountType || '').toUpperCase();
    const day = (v: any) => { const s = String(v || ''); return /^\d{4}-\d{2}-\d{2}/.test(s) ? s.slice(0, 10) : ''; };
    this.f = {
      ...this.blank(),
      tradeType: mode === 'REAL' || mode === 'LIVE' ? 'MANUAL' : 'PAPER',
      segment: seg,
      side: String(t.side || 'LONG').toUpperCase().startsWith('S') ? 'SELL' : 'BUY',
      optionType: (t.instrumentType === 'PE' ? 'PE' : 'CE'),
      symbol: t.symbol || '',
      quantity: seg === 'EQUITY' ? t.quantity : null,
      productType: (t.productType || 'DELIVERY').toUpperCase(),
      expiry: t.expiryDate || '',
      strike: t.strike ?? null,
      lotSize: seg === 'EQUITY' ? null : (t.lotSize || null),
      lots: seg === 'EQUITY' ? 1 : (t.lots || 1),
      entryDate: day(t.entryDate) || day(t.tradeDate) || day(t.signalAt) || day(t.createdAt),
      entryPrice: t.buyPrice ?? null,
      exitDate: Number(t.sellPrice) > 0 ? (day(t.exitDate) || day(t.executedAt)) : '',
      exitPrice: Number(t.sellPrice) > 0 ? t.sellPrice : null,
      charges: t.chargesSource === 'USER' ? (t.charges ?? t.entryCharges ?? null) : null,
      strategyTag: t.strategyTag || '',
      notes: t.notes || t.userRemarks || t.entryRemark || '',
      stopLoss: t.stopLoss || null, targetPrice: t.targetPrice || null, sector: t.sector || ''
    };
    if (seg !== 'EQUITY' && this.f.symbol) this.loadMeta(false);
    this.preview();
  }

  qty(): number {
    if (this.f.segment === 'EQUITY') return Math.max(0, Math.floor(Number(this.f.quantity) || 0));
    return Math.max(0, Math.floor(Number(this.f.lots) || 0)) * Math.max(0, Math.floor(Number(this.f.lotSize) || 0));
  }

  set(k: string, v: any): void {
    this.f[k] = v;
    this.touched.add(k);
    if (k === 'expiry' && this.f.segment === 'OPTIONS') this.loadStrikes();
    this.preview();
  }

  setSegment(s: Segment): void {
    this.f.segment = s;
    this.f.expiry = ''; this.f.strike = null; this.customExpiry = false;
    if (s === 'EQUITY') { this.f.lotSize = null; this.f.lots = 1; this.metaNote = ''; this.expiries.set([]); }
    else if (this.f.symbol) this.loadMeta(true);
    if (s !== 'EQUITY' && this.f.productType === 'DELIVERY') this.f.productType = 'NRML';
    if (s === 'EQUITY' && this.f.productType === 'NRML') this.f.productType = 'DELIVERY';
    this.preview();
  }

  onExpiry(v: string): void {
    if (v === '__other') { this.customExpiry = true; this.f.expiry = ''; return; }
    if (this.meta?.lotSizeByExpiry?.[v]) { this.f.lotSize = this.meta.lotSizeByExpiry[v]; this.lotFromMaster = true; }
    this.set('expiry', v);
  }

  /** Show a field's error once it has been touched, or after a save was attempted. */
  show(k: string): boolean { return !!this.errs[k] && (this.submitted || this.touched.has(k)); }

  // ── Symbol search ────────────────────────────────────────────────────────
  onSymbol(v: string): void {
    this.f.symbol = String(v || '').toUpperCase();
    this.touched.add('symbol');
    this.hi = -1;
    clearTimeout(this.symTimer);
    const q = this.f.symbol.trim();
    if (!q) { this.sugs = []; this.preview(); return; }
    this.symTimer = setTimeout(() => {
      this.api.get<any>('/journal/v2/symbols', { q, limit: 12, segment: this.f.segment }).subscribe({
        next: r => { if (this.f.symbol.trim() === q) this.sugs = r?.data || []; },
        error: () => { this.sugs = []; }
      });
    }, 220);
    this.preview();
  }

  pick(s: { symbol: string }): void {
    this.f.symbol = s.symbol;
    this.sugs = []; this.symFocus = false;
    if (this.f.segment !== 'EQUITY') this.loadMeta(true);
    this.preview();
  }

  symKey(ev: KeyboardEvent): void {
    if (!this.sugs.length) return;
    if (ev.key === 'ArrowDown') { ev.preventDefault(); this.hi = Math.min(this.hi + 1, this.sugs.length - 1); }
    else if (ev.key === 'ArrowUp') { ev.preventDefault(); this.hi = Math.max(this.hi - 1, 0); }
    else if (ev.key === 'Enter' && this.hi >= 0) { ev.preventDefault(); this.pick(this.sugs[this.hi]); }
    else if (ev.key === 'Escape') this.sugs = [];
  }

  symBlur(): void {
    setTimeout(() => {
      this.symFocus = false;
      if (this.f.segment !== 'EQUITY' && this.f.symbol && this.meta?.underlying !== this.f.symbol) this.loadMeta(true);
    }, 150);
  }

  /** Lot size and expiries from the instrument master; typed values still allowed. */
  private loadMeta(fillLot: boolean): void {
    const u = this.f.symbol.trim();
    if (!u) return;
    this.api.get<any>('/journal/v2/fno/meta', { underlying: u }).subscribe({
      next: r => {
        const m = r?.data || {};
        if (this.f.symbol.trim() !== u) return;
        this.meta = m;
        const list: string[] = (this.f.segment === 'FUTURES' ? m.futureExpiries : m.optionExpiries) || [];
        // Recent and upcoming expiries first: a trade being recorded is rarely years old.
        const cutoff = new Date(Date.now() - 400 * 86400000).toISOString().slice(0, 10);
        const shown = list.filter(e => e >= cutoff);
        this.expiries.set(shown);
        this.customExpiry = !!this.f.expiry && !shown.includes(this.f.expiry);
        if (m.found) {
          this.metaNote = '';
          if (fillLot || !this.f.lotSize) {
            this.f.lotSize = (this.f.expiry && m.lotSizeByExpiry?.[this.f.expiry]) || m.lotSize;
            this.lotFromMaster = true;
          }
        } else {
          this.metaNote = 'Not in the instrument master - type the expiry and lot size.';
          this.lotFromMaster = false;
        }
        if (this.f.segment === 'OPTIONS' && this.f.expiry) this.loadStrikes();
        this.preview();
      },
      error: () => { this.metaNote = 'Instrument master unavailable - type the expiry and lot size.'; }
    });
  }

  private loadStrikes(): void {
    if (!this.f.symbol || !this.f.expiry) { this.strikes = []; return; }
    this.api.get<any>('/journal/v2/fno/strikes', { underlying: this.f.symbol, expiry: this.f.expiry }).subscribe({
      next: r => this.strikes = r?.data || [],
      error: () => this.strikes = []
    });
  }

  // ── Preview, validation, save ────────────────────────────────────────────
  private payload(): any {
    const f = this.f;
    return {
      tradeType: f.tradeType, segment: f.segment, side: f.side, symbol: f.symbol,
      optionType: f.segment === 'OPTIONS' ? f.optionType : '',
      quantity: f.segment === 'EQUITY' ? f.quantity : null,
      lots: f.segment === 'EQUITY' ? null : f.lots, lotSize: f.segment === 'EQUITY' ? null : f.lotSize,
      expiry: f.segment === 'EQUITY' ? '' : f.expiry, strike: f.segment === 'OPTIONS' ? f.strike : null,
      productType: f.productType, entryDate: f.entryDate, entryPrice: f.entryPrice,
      exitDate: f.exitDate || '', exitPrice: f.exitPrice === null || f.exitPrice === '' ? '' : f.exitPrice,
      charges: f.charges === null || f.charges === '' ? '' : f.charges,
      strategyTag: f.strategyTag, notes: f.notes, sector: f.sector,
      stopLoss: f.stopLoss || 0, targetPrice: f.targetPrice || 0
    };
  }

  /** Debounced; the newest answer wins. */
  preview(): void {
    clearTimeout(this.pvTimer);
    this.pvTimer = setTimeout(() => {
      const my = ++this.pvSeq;
      this.api.post<any>('/journal/v2/preview', this.payload()).subscribe({
        next: r => {
          if (my !== this.pvSeq) return;
          this.pv = r?.data || null;
          this.errs = { ...(this.pv?.errors || {}) };
          if (!String(this.f.notes || '').trim()) this.errs['notes'] = 'Notes are required - why was this trade taken?';
        },
        error: () => { if (my === this.pvSeq) this.pv = null; }
      });
    }, 250);
  }

  submit(): void {
    if (this.saving()) return;
    this.submitted = true;
    this.msg = '';
    if (!String(this.f.notes || '').trim()) this.errs['notes'] = 'Notes are required - why was this trade taken?';
    const open = Object.keys(this.errs);
    if (open.length) { this.msgOk = false; this.msg = 'Please fix the highlighted fields.'; return; }
    this.saving.set(true);
    const body = this.payload();
    const req = this.editId ? this.api.put<any>(`/journal/v2/${this.editId}`, body) : this.api.post<any>('/journal/v2/manual', body);
    req.subscribe({
      next: r => {
        this.saving.set(false);
        const d = r?.data || {};
        if (d.success === false) { this.msgOk = false; this.msg = d.message || 'Not saved.'; return; }
        const m = d.message || 'Saved.';
        if (!this.editId) { this.reset(); this.msgOk = true; this.msg = m; }
        this.saved.emit(m);
      },
      error: e => {
        this.saving.set(false);
        this.msgOk = false;
        this.msg = e?.error?.message || 'Could not save the trade.';
      }
    });
  }

  money(v: any): string {
    if (v == null || isNaN(Number(v))) return '—';
    const n = Number(v);
    return (n < 0 ? '-₹' : '₹') + Math.abs(n).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  }
}
