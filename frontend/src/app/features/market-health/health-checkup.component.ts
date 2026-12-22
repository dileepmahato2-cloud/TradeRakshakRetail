import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';
import { AccessService } from '../../core/services/access.service';
import { MarketIntelComponent } from '../market-intel/market-intel.component';

const ZONE: Record<string, string> = { EXTREME_FEAR: 'Extreme Fear', FEAR: 'Fear', GREED: 'Greed', EXTREME_GREED: 'Extreme Greed' };
const ZONE_TONE: Record<string, string> = { EXTREME_FEAR: 'down', FEAR: 'warn', GREED: 'up', EXTREME_GREED: 'up' };
const STAGE: Record<string, string> = { LEADING: 'Leading', WEAKENING: 'Weakening', EMERGING: 'Emerging', LAGGING: 'Lagging' };
const CATEGORY: Record<string, string> = { BROAD: 'Broad market', SECTORAL: 'Sectoral', STRATEGY: 'Strategy', THEMATIC: 'Thematic', FIXED_INCOME: 'Fixed income' };

/**
 * Home's Market Health Checkup section (Prompt 4, Part A). Three cards from the server, then the market
 * breadth blocks moved here from the old Market Health page. A card whose inputs are not stored says
 * what is missing; it never shows an invented figure.
 */
@Component({
  selector: 'app-health-checkup',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink, MarketIntelComponent],
  styles: [`
    :host{display:block}
    .g3{display:grid;gap:14px;grid-template-columns:repeat(auto-fit,minmax(min(100%,320px),1fr))}
    .card{border:1px solid var(--border);border-radius:14px;background:var(--surface);padding:14px 16px;min-width:0}
    .ttl{font-weight:700;font-size:14px;display:flex;justify-content:space-between;gap:8px;align-items:baseline;flex-wrap:wrap}
    .muted{color:var(--text-muted)} .faint{color:var(--text-faint)}
    .up{color:var(--mk-up-text)} .down{color:var(--mk-down-text)} .warn{color:var(--mk-warn-text)}
    .big{font-size:30px;font-weight:800;line-height:1.1}
    .row{display:flex;justify-content:space-between;gap:10px;padding:6px 0;border-bottom:1px solid var(--border);font-size:13px}
    .row:last-child{border-bottom:0}
    .num{font-variant-numeric:tabular-nums;white-space:nowrap}
    .week{display:flex;gap:6px;flex-wrap:wrap;margin-top:8px}
    .day{flex:1 1 52px;border:1px solid var(--border);border-radius:8px;padding:4px 6px;text-align:center;font-size:11px}
    .seg{display:inline-flex;border:1px solid var(--border);border-radius:8px;overflow:hidden}
    .seg button{padding:4px 10px;font-size:12px;background:none;color:var(--text-muted)}
    .seg button[aria-pressed="true"]{background:var(--primary);color:#fff}
    .pick{position:relative}
    .list{position:absolute;z-index:20;left:0;right:0;top:100%;max-height:300px;overflow:auto;background:var(--surface);border:1px solid var(--border);border-radius:8px;margin-top:4px;box-shadow:0 8px 24px rgba(0,0,0,.25)}
    .list .grp{font-size:10px;text-transform:uppercase;letter-spacing:.04em;color:var(--text-faint);padding:6px 10px 2px}
    .list button{display:flex;justify-content:space-between;width:100%;text-align:left;padding:6px 10px;font-size:13px;background:none;color:var(--text)}
    .list button:hover,.list button:focus-visible{background:var(--surface-2, rgba(127,127,127,.12))}
    .note{font-size:12px;color:var(--text-muted);line-height:1.55}
    .bar{height:6px;border-radius:3px;background:var(--border);overflow:hidden}
    .bar i{display:block;height:100%;background:var(--primary)}
  `],
  template: `
<!-- What is not available: one line per measure, with the days stored, the days needed and the file to load. -->
<ng-template #missingTpl let-list>
  @for (m of list || []; track m.name) {
    <div class="row"><span>{{ m.name }}<span class="block text-xs muted">{{ m.file }}{{ m.gap ? ' · not stored for ' + m.gap : '' }}</span></span>
      <span class="num down">{{ m.need === 1 ? 'Not loaded' : m.stored + ' of ' + m.need + ' days' }}</span></div>
  }
  @if (canLoad()) { <a routerLink="/data-warehouse/market-data" class="text-xs underline mt-2 inline-block">Load this data in Data Warehouse</a> }
  @else { <p class="note mt-2">An administrator can load it in Data Warehouse → Market Data Upload &amp; Backfill.</p> }
</ng-template>
<ng-template #calcNow>
  @if (canLoad()) {
    <button type="button" class="btn-secondary text-xs mt-2" (click)="calculate()" [disabled]="calculating()">{{ calculating() ? 'Calculating…' : 'Calculate now' }}</button>
    @if (calcError()) { <p class="note mt-1 down" role="alert">{{ calcError() }}</p> }
  }
</ng-template>
<section aria-labelledby="mhc-title">
  <div class="flex flex-wrap items-end justify-between gap-2 mb-3">
    <h2 id="mhc-title" class="text-lg font-bold m-0">Market Health Checkup</h2>
    <span class="text-xs muted">For education only. Not a recommendation to buy or sell.</span>
  </div>

  <div class="g3">
    <!-- Health Score -->
    <div class="card" aria-live="polite">
      <div class="ttl"><span>Health Score</span>
        @if (hs()?.tradeDate) { <span class="text-xs muted">{{ hs().tradeDate }}{{ hs().provisional ? ' · provisional' : '' }}</span> }
      </div>
      @if (hsError()) {
        <p class="note mt-2">Unavailable: {{ hsError() }}</p>
      } @else {
      @if (hs(); as h) {
        @if (h.status === 'OK') {
          <div class="flex items-center gap-4 mt-2 flex-wrap">
            <svg viewBox="0 0 200 112" width="170" role="img" [attr.aria-label]="'Health Score ' + h.score + ' of 100, ' + zone(h.zone)">
              <path d="M 20 100 A 80 80 0 0 1 180 100" fill="none" stroke="var(--border)" stroke-width="14"/>
              <path [attr.d]="arc(0, h.score)" fill="none" [attr.stroke]="toneVar(h.zone)" stroke-width="14"/>
              <line x1="100" y1="100" [attr.x2]="needle(h.needleAngle).x" [attr.y2]="needle(h.needleAngle).y" stroke="var(--text)" stroke-width="3" stroke-linecap="round"/>
              <circle cx="100" cy="100" r="5" fill="var(--text)"/>
            </svg>
            <div>
              <div class="big num">{{ h.score | number:'1.1-1' }}</div>
              <div class="font-bold" [ngClass]="tone(h.zone)">{{ zone(h.zone) }}</div>
              @if (h.change != null) {
                <div class="text-xs num" [ngClass]="h.change > 0 ? 'up' : h.change < 0 ? 'down' : 'muted'">
                  {{ h.change > 0 ? '▲ +' : h.change < 0 ? '▼ ' : '■ ' }}{{ h.change | number:'1.1-1' }} since {{ h.previous?.tradeDate }}</div>
              }
              @if (h.cameFrom && h.cameFrom !== h.zone) { <div class="text-xs muted">Came from {{ zone(h.cameFrom) }}</div> }
            </div>
          </div>
          @if (week().length) {
            <div class="week" aria-label="Last five sessions">
              @for (d of week(); track d.date) {
                <div class="day"><div class="faint">{{ d.date.slice(5) }}</div><b class="num" [ngClass]="tone(d.zone)">{{ d.score }}</b></div>
              }
            </div>
          }
          <details class="mt-2">
            <summary class="text-xs muted" style="cursor:pointer">The six measures</summary>
            @for (c of h.components; track c.code) {
              @if (c.code !== 'VIX' && c.code !== 'SKEW') {
                <div class="row"><span>{{ c.name }}</span>
                  <span class="num" [ngClass]="tone(c.zone)">{{ c.score == null ? 'Not available' : (c.score | number:'1.1-1') }}</span></div>
              }
            }
            <p class="note mt-1">Each measure is compared with its own last 45 sessions and scored 0 to 100; the Health Score is their average.
              Gold demand uses the GOLDBEES gold ETF close from NSE's delivery file.</p>
          </details>
        } @else {
          @if (h.status === 'NOT_CALCULATED') {
            <p class="note mt-2">The data is stored up to {{ h.latestInput }}, but the Health Score has not been calculated since it was loaded. It is calculated each weekday evening after 20:50 IST.</p>
            <ng-container *ngTemplateOutlet="calcNow" />
          } @else {
            <p class="note mt-2">The Health Score cannot be calculated yet. It compares each measure with its own past days, and this data is not available:</p>
            <ng-container *ngTemplateOutlet="missingTpl; context: { $implicit: h.missing }" />
          }
        }
      } @else { <p class="note mt-2">Loading…</p> }
      }
    </div>

    <!-- Support and resistance -->
    <div class="card">
      <div class="ttl"><span>Support and resistance</span>
        <div class="seg" role="group" aria-label="Market">
          @for (g of groups; track g) {
            <button type="button" [attr.aria-pressed]="group() === g" (click)="group.set(g)">{{ g === 'GLOBAL' ? 'Global' : g }}</button>
          }
        </div>
      </div>
      @if (group() !== 'NSE') {
        <p class="note mt-3">No data source configured yet.</p>
      } @else {
        <div class="pick mt-2">
          <input class="input w-full" type="search" [ngModel]="query()" (ngModelChange)="query.set($event); listOpen.set(true)" (focus)="listOpen.set(true)"
                 (keydown.escape)="listOpen.set(false)" [placeholder]="current()?.name || 'Search an NSE index'" aria-label="Search an NSE index" autocomplete="off">
          @if (listOpen()) {
            <div class="list" role="listbox">
              @for (g of grouped(); track g.cat) {
                <div class="grp">{{ g.cat }}</div>
                @for (i of g.items; track i.code) {
                  <button type="button" role="option" (click)="choose(i)"><span>{{ i.name }}</span><span class="faint num">{{ i.bars }} days</span></button>
                }
              }
              @if (!grouped().length) { <div class="note" style="padding:8px 10px">No index matches.</div> }
            </div>
          }
        </div>
        @if (lvError()) { <p class="note mt-2">Unavailable: {{ lvError() }}</p> }
        @else {
        @if (lv(); as l) {
          <div class="text-xs muted mt-2">{{ l.instrument?.name }}@if (l.asOf) { · close {{ l.close | number:'1.2-2' }} on {{ l.asOf }} }</div>
          @if (l.status !== 'OK' && l.status !== 'BELOW_STANDARD') {
            <p class="note mt-2">{{ l.message }}</p>
            @if (l.status === 'NOT_STORED') { <ng-container *ngTemplateOutlet="calcNow" /> }
            @if ((l.status === 'TOO_FEW_BARS' || l.status === 'TOO_LITTLE_HISTORY') && canLoad()) {
              <a routerLink="/data-warehouse/market-data" class="text-xs underline mt-2 inline-block">Load index closes in Data Warehouse</a>
            }
          } @else {
            @if (l.status === 'BELOW_STANDARD') { <p class="note mt-1 warn">▲ {{ l.message }}</p> }
            @if (l.pooled) { <p class="note mt-1">Fewer than 250 days stored: hold rates come from all NSE indices together.</p> }
            <div class="text-xs font-bold mt-2 down">Resistance</div>
            @for (x of reversed(l.resistance); track x.rank) {
              <div class="row"><span class="num">{{ x.price | number:'1.2-2' }} <span class="faint">({{ x.distancePct > 0 ? '+' : '' }}{{ x.distancePct }}%)</span></span>
                <span class="muted num" [title]="x.kind + ' · ' + x.touches + ' touches'">held {{ pct(x.holdRate) }} of {{ x.tests }} tests</span></div>
            }
            @if (l.notes?.resistanceShortfall) { <p class="note">{{ l.notes.resistanceShortfall }}</p> }
            <div class="text-xs font-bold mt-2 up">Support</div>
            @for (x of l.support; track x.rank) {
              <div class="row"><span class="num">{{ x.price | number:'1.2-2' }} <span class="faint">({{ x.distancePct }}%)</span></span>
                <span class="muted num" [title]="x.kind + ' · ' + x.touches + ' touches'">held {{ pct(x.holdRate) }} of {{ x.tests }} tests</span></div>
            }
            @if (l.notes?.supportShortfall) { <p class="note">{{ l.notes.supportShortfall }}</p> }
            @if (l.status === 'OK') { <p class="note mt-2">Only levels that held at least 70% of at least 30 past tests are shown. Past holds do not promise future ones.</p> }
            @else { <p class="note mt-2">Each rate comes from at least 30 past tests. Past holds do not promise future ones.</p> }
          }
        } @else if (!instruments().length && instLoaded()) {
          <p class="note mt-2">No NSE index history is stored yet. An administrator can load it from Data Warehouse → Market Data Upload &amp; Backfill.</p>
        }
        }
      }
    </div>

    <!-- Sector Strength teaser -->
    <div class="card">
      <div class="ttl"><span>Sector Strength</span>
        @if (sectors()?.run_date) { <span class="text-xs muted">as of {{ sectors().run_date }}</span> }
      </div>
      @if (secError()) { <p class="note mt-2">Unavailable: {{ secError() }}</p> }
      @else {
      @if (sectors(); as s) {
        @if (s.sectors?.length) {
          @for (x of s.sectors.slice(0, 3); track x.sector) {
            <div class="row"><span>#{{ x.rank_week }} {{ x.sector }}</span><span class="num" [ngClass]="stageTone(x.stage)">{{ stage(x.stage) }} · {{ x.score_week_shown }}</span></div>
          }
          <a routerLink="/sector-strength" class="text-xs underline mt-2 inline-block">All {{ s.sectors.length }} industries</a>
        } @else {
          <p class="note mt-2">{{ s.message || 'Sector Strength has not run yet.' }}</p>
          @if (s.missing?.length) { <ng-container *ngTemplateOutlet="missingTpl; context: { $implicit: s.missing }" /> }
          @else if (!s.run_date) { <ng-container *ngTemplateOutlet="calcNow" /> }
        }
        <p class="note mt-2">{{ s.disclaimer }}</p>
      } @else { <p class="note mt-2">Loading…</p> }
      }
    </div>
  </div>

  <div class="mt-5">
    <app-market-intel [embedded]="true"></app-market-intel>
  </div>
</section>
  `,
})
export class HealthCheckupComponent implements OnInit {
  readonly groups = ['NSE', 'MCX', 'GLOBAL'];
  readonly group = signal('NSE');
  readonly hs = signal<any>(null);
  readonly hsError = signal('');
  readonly week = signal<any[]>([]);
  readonly instruments = signal<any[]>([]);
  readonly instLoaded = signal(false);
  readonly current = signal<any>(null);
  readonly query = signal('');
  readonly listOpen = signal(false);
  readonly lv = signal<any>(null);
  readonly lvError = signal('');
  readonly sectors = signal<any>(null);
  readonly secError = signal('');

  readonly grouped = computed(() => {
    const q = this.query().trim().toLowerCase();
    const items = this.instruments().filter(i => !q || i.name.toLowerCase().includes(q) || i.code.toLowerCase().includes(q));
    const by = new Map<string, any[]>();
    for (const i of items) {
      const c = CATEGORY[i.category] || i.category;
      if (!by.has(c)) by.set(c, []);
      by.get(c)!.push(i);
    }
    return [...by.entries()].map(([cat, items]) => ({ cat, items }));
  });

  private readonly access = inject(AccessService);
  readonly calculating = signal(false);
  readonly calcError = signal('');

  constructor(private api: ApiService) {}

  canLoad(): boolean { return this.access.can('data_warehouse.edit'); }

  /** Runs the evening calculation now (levels, Sector Strength, Health Score), then reads the cards again. */
  calculate(): void {
    if (this.calculating()) return;
    this.calculating.set(true); this.calcError.set('');
    this.api.post<any>('/admin/sectors/recalculate', {}).subscribe({
      next: () => { this.calculating.set(false); this.ngOnInit(); },
      error: e => { this.calculating.set(false); this.calcError.set(e?.error?.message || 'The calculation failed.'); },
    });
  }

  ngOnInit(): void {
    this.api.get<any>('/v1/health-score/current').subscribe({
      next: r => this.hs.set(r.data), error: e => this.hsError.set(e?.error?.message || 'the Health Score could not be loaded.') });
    this.api.get<any>('/v1/health-score/week').subscribe({ next: r => this.week.set([...(r.data || [])].reverse()), error: () => {} });
    this.api.get<any>('/v1/sectors/outlook').subscribe({
      next: r => this.sectors.set(r.data), error: e => this.secError.set(e?.error?.message || 'Sector Strength could not be loaded.') });
    this.api.get<any>('/v1/levels/instruments').subscribe({
      next: r => {
        const list = r.data?.NSE || [];
        this.instruments.set(list);
        this.instLoaded.set(true);
        const first = list.find((i: any) => i.code === 'NIFTY50') || list.find((i: any) => /^nifty 50$/i.test(i.name)) || list[0];
        if (first) this.choose(first);
      },
      error: e => { this.instLoaded.set(true); this.lvError.set(e?.error?.message || 'the index list could not be loaded.'); },
    });
  }

  choose(i: any): void {
    this.current.set(i); this.query.set(''); this.listOpen.set(false); this.lvError.set('');
    this.api.get<any>('/v1/levels/' + encodeURIComponent(i.code)).subscribe({
      next: r => this.lv.set(r.data), error: e => { this.lv.set(null); this.lvError.set(e?.error?.message || 'levels could not be loaded.'); } });
  }

  zone(z: string): string { return ZONE[z] || z || ''; }
  tone(z: string): string { return ZONE_TONE[z] || 'muted'; }
  toneVar(z: string): string { const t = this.tone(z); return t === 'up' ? 'var(--mk-up)' : t === 'down' ? 'var(--mk-down)' : 'var(--mk-warn)'; }
  stage(s: string): string { return STAGE[s] || s; }
  stageTone(s: string): string { return s === 'LEADING' ? 'up' : s === 'LAGGING' ? 'down' : s === 'WEAKENING' ? 'warn' : ''; }
  pct(x: number): string { return Math.round(x * 100) + '%'; }
  reversed(a: any[]): any[] { return [...(a || [])].reverse(); }

  /** The needle: angle in degrees, −90 (0) to +90 (100), from the server. */
  needle(angle: number): { x: number; y: number } {
    const r = (angle - 90) * Math.PI / 180;
    return { x: 100 + 68 * Math.cos(r), y: 100 + 68 * Math.sin(r) };
  }
  arc(from: number, to: number): string {
    const p = (v: number) => { const a = Math.PI * (1 - v / 100); return { x: 100 + 80 * Math.cos(a), y: 100 - 80 * Math.sin(a) }; };
    const a = p(from), b = p(Math.max(from, Math.min(100, to ?? 0)));
    return `M ${a.x} ${a.y} A 80 80 0 0 1 ${b.x} ${b.y}`;
  }
}
