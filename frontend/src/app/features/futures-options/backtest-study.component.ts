import { Component, OnDestroy, OnInit, signal, computed } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

interface Tf {
  key: string; label: string; available: boolean; reason: string | null;
  firstDate: string | null; lastDate: string | null; sessions: number; minBars: number;
  stretches: { from: string; to: string; sessions: number }[];
}

interface Param {
  key: string; label: string; group: string; type: string;
  defaultValue: string; min: number | null; max: number | null; help: string | null;
}

interface Rule {
  side: string; left: string; operator: string; right: string;
  level: number | null; guard: number | null; group: number; anyOf: boolean;
  enabled: boolean; label: string;
}

interface Combo {
  combinationId: number; openRule: string; closeRule: string;
  totalTrades: number; winningTrades: number; losingTrades: number; winRatePct: number | null;
  grossProfit: number; grossLoss: number; netProfit: number;
  avgProfitPerWin: number | null; avgLossPerLoss: number | null; profitFactor: number | null;
  riskReward: number | null; maxDrawdown: number; avgHoldingBars: number | null;
  avgHoldingDays: number | null; maxConsecWins: number; maxConsecLosses: number;
  totalCharges: number; inSampleNet: number | null; inSampleTrades: number | null;
  outSampleNet: number | null; outSampleTrades: number | null;
}

/**
 * Future & Option > F&O Volume > Backtesting study.
 *
 * A second tab beside the live scan, which is untouched. It screens F&O stocks on the same volume
 * conditions the live scan applies, computes Stochastic RSI over stored history, and walks every
 * opening-rule x closing-rule pair to report which held up.
 *
 * Vocabulary here is deliberately neutral - Opening rules, Closing rules, Protective level,
 * Objective level - because the platform's standing rule forbids the trading words on any screen.
 * The study does exactly what the brief describes; only the labels differ.
 *
 * Nothing on this screen holds a default of its own. The parameter catalogue arrives from
 * /fno/backtest/meta, so a parameter added on the server appears here without touching this file.
 */
@Component({
  selector: 'app-backtest-study',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    :host{display:block;padding:16px}
    .note{font-size:12px;color:var(--text-muted);background:var(--surface-2,#0f172a);
          border:1px solid var(--border);border-radius:8px;padding:10px 12px;margin-bottom:12px}
    .tabs{display:flex;gap:6px;margin-bottom:14px;flex-wrap:wrap}
    .tabs a,.tabs button{padding:7px 14px;border-radius:8px;border:1px solid var(--border);
          background:var(--surface);color:var(--text);font-size:13px;font-weight:600;cursor:pointer;
          text-decoration:none}
    .tabs .on{background:var(--primary,#2563eb);border-color:var(--primary,#2563eb);color:#fff}
    .grid{display:grid;gap:12px;grid-template-columns:repeat(auto-fit,minmax(260px,1fr));margin-bottom:12px}
    .box{background:var(--surface);border:1px solid var(--border);border-radius:10px;padding:12px}
    .box h3{margin:0 0 10px;font-size:13px;font-weight:800;color:var(--text);
            text-transform:uppercase;letter-spacing:.04em}
    .row{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:7px}
    .row label{font-size:12px;color:var(--text-muted);flex:1}
    .row input,.row select{width:130px;padding:5px 7px;font-size:12px;border-radius:6px;
            border:1px solid var(--border);background:var(--surface-2,#0f172a);color:var(--text)}
    .row input[type=checkbox],.row input[type=radio]{width:auto}
    .rules{max-height:260px;overflow:auto}
    .rule{display:flex;align-items:center;gap:8px;font-size:12px;padding:4px 0;color:var(--text)}
    .rule input{flex:none}
    .acts{display:flex;gap:8px;flex-wrap:wrap;margin:12px 0}
    .fault{font-size:12px;color:var(--danger-text,#fca5a5);background:var(--danger-bg,#7f1d1d33);
           border:1px solid var(--danger-border,#991b1b);border-radius:8px;padding:9px 12px;margin-bottom:10px}
    .bar{height:7px;background:var(--surface-2,#0f172a);border-radius:4px;overflow:hidden;margin:8px 0}
    .bar > i{display:block;height:100%;background:var(--primary,#2563eb);transition:width .3s}
    .scroll{overflow-x:auto}
    table{border-collapse:collapse;font-size:12px;white-space:nowrap;width:100%}
    th,td{padding:6px 9px;border-bottom:1px solid var(--border);text-align:right}
    th:first-child,td:first-child,th:nth-child(2),td:nth-child(2){text-align:left}
    th{font-weight:700;color:var(--text-muted);position:sticky;top:0;background:var(--surface)}
    tbody tr{cursor:pointer}
    tbody tr.sel{background:var(--primary-soft,#1e3a8a44)}
    .thin{color:var(--warning-text,#fbbf24)}
    .pos{color:var(--success-text,#34d399)}
    .neg{color:var(--danger-text,#f87171)}
    .hm{border-collapse:separate;border-spacing:3px}
    .hm td{border:0;border-radius:6px;text-align:center;min-width:84px;cursor:pointer;padding:9px 6px}
    .hm th{position:static;background:transparent;text-align:center;font-size:11px}
    .muted{color:var(--text-muted);font-size:12px}
    h2{font-size:18px;font-weight:800;margin:0 0 4px;color:var(--text)}
  `],
  template: `
    <h2>Backtesting study</h2>
    <div class="note">
      This is not a buy or sell call. It is only for education purpose.
      @if (universeNote()) { <div style="margin-top:6px">{{ universeNote() }}</div> }
    </div>

    <nav class="tabs" aria-label="F&O Volume sections">
      <a routerLink="/futures-options">Live scan</a>
      <button type="button" class="on" aria-current="page">Backtesting study</button>
    </nav>

    @if (loading()) { <p class="muted">Loading…</p> }
    @if (loadError()) { <div class="fault" role="alert">{{ loadError() }}</div> }

    @if (!loading() && !loadError()) {
      <div class="grid">
        <div class="box">
          <h3>Universe</h3>
          <div class="row"><label>Stocks in F&amp;O</label><span>{{ universe().length }}</span></div>
          <div class="row">
            <label for="bt-mode">Use</label>
            <select id="bt-mode" [(ngModel)]="universeMode">
              <option value="ALL">All F&amp;O stocks</option>
              <option value="PICK">Selected stocks</option>
            </select>
          </div>
          @if (universeMode === 'PICK') {
            <input style="width:100%;margin-bottom:6px" placeholder="Search symbol"
                   [(ngModel)]="symbolFilter" aria-label="Search symbol" />
            <div class="acts">
              <button type="button" class="btn btn-secondary" (click)="selectAll(true)">Select all</button>
              <button type="button" class="btn btn-secondary" (click)="selectAll(false)">Clear</button>
            </div>
            <div class="rules">
              @for (u of filteredUniverse(); track u.symbol) {
                <label class="rule">
                  <input type="checkbox" [checked]="picked.has(u.symbol)" (change)="toggleSymbol(u.symbol)" />
                  {{ u.symbol }} <span class="muted">{{ u.sector }}</span>
                </label>
              }
            </div>
            <div class="muted">{{ picked.size }} chosen</div>
          }
        </div>

        <div class="box">
          <h3>Period</h3>
          <div class="row"><label for="bt-from">From</label><input id="bt-from" type="date" [(ngModel)]="from" /></div>
          <div class="row"><label for="bt-to">To</label><input id="bt-to" type="date" [(ngModel)]="to" /></div>
          <div class="muted">{{ periodHint() }}</div>
        </div>

        <div class="box">
          <h3>Timeframe</h3>
          @for (t of timeframes(); track t.key) {
            <div class="row">
              <label [attr.for]="'tf-' + t.key">
                <input [id]="'tf-' + t.key" type="radio" name="tf" [value]="t.key"
                       [(ngModel)]="timeframe" [disabled]="!t.available" />
                {{ t.label }}
              </label>
              @if (t.available) {
                <span class="muted">{{ t.sessions }} sessions</span>
              } @else {
                <span class="muted" [title]="t.reason || ''">no data</span>
              }
            </div>
          }
          @if (selectedTf(); as t) {
            @if (t.available && t.stretches.length > 1) {
              <div class="fault" style="margin-top:8px">
                {{ t.label }} history comes in {{ t.stretches.length }} stretches with gaps between
                them. A range spanning a gap is refused, because the indicator would be computed
                across the missing months. Intact stretches:
                @for (s of t.stretches; track s.from) {
                  <div>{{ s.from }} to {{ s.to }} — {{ s.sessions }} sessions</div>
                }
              </div>
            }
          }
        </div>
      </div>

      <div class="grid">
        @for (g of groups; track g.key) {
          <div class="box">
            <h3>{{ g.label }}</h3>
            @for (p of paramsOf(g.key); track p.key) {
              <div class="row">
                <label [attr.for]="'p-' + p.key" [title]="p.help || ''">{{ p.label }}</label>
                @switch (p.type) {
                  @case ('BOOLEAN') {
                    <input [id]="'p-' + p.key" type="checkbox"
                           [checked]="values[p.key] === 'true'" (change)="setFlag(p.key, $event)" />
                  }
                  @case ('OP') {
                    <select [id]="'p-' + p.key" [(ngModel)]="values[p.key]">
                      @for (o of operators(); track o) { <option [value]="o">{{ opLabel(o) }}</option> }
                    </select>
                  }
                  @case ('REF') {
                    <select [id]="'p-' + p.key" [(ngModel)]="values[p.key]">
                      @for (o of priceRefs(); track o) { <option [value]="o">{{ refLabel(o) }}</option> }
                    </select>
                  }
                  @case ('SIZING') {
                    <select [id]="'p-' + p.key" [(ngModel)]="values[p.key]">
                      <option value="PCT_OF_CAPITAL">Percentage of capital</option>
                      <option value="FIXED_QTY">Fixed quantity</option>
                    </select>
                  }
                  @default {
                    <input [id]="'p-' + p.key" type="text" [(ngModel)]="values[p.key]" />
                  }
                }
              </div>
            }
          </div>
        }
      </div>

      <div class="grid">
        <div class="box">
          <h3>Opening rules</h3>
          <div class="acts">
            <button type="button" class="btn btn-secondary" (click)="tickAll('open', true)">All</button>
            <button type="button" class="btn btn-secondary" (click)="tickAll('open', false)">None</button>
          </div>
          <div class="rules">
            @for (r of openRules(); track $index) {
              <label class="rule">
                <input type="checkbox" [checked]="r.enabled" (change)="tick('open', $index, $event)" />
                {{ r.label }}
              </label>
            }
          </div>
        </div>

        <div class="box">
          <h3>Closing rules</h3>
          <div class="acts">
            <button type="button" class="btn btn-secondary" (click)="tickAll('close', true)">All</button>
            <button type="button" class="btn btn-secondary" (click)="tickAll('close', false)">None</button>
          </div>
          <div class="rules">
            @for (r of closeRules(); track $index) {
              <label class="rule">
                <input type="checkbox" [checked]="r.enabled" (change)="tick('close', $index, $event)" />
                {{ r.label }}
              </label>
            }
          </div>
          <div class="muted">
            The protective and objective levels, maximum holding and session close-out are under
            Closing and risk, and act before these.
          </div>
        </div>
      </div>

      @if (fault()) { <div class="fault" role="alert">{{ fault() }}</div> }

      <div class="acts">
        <button type="button" class="btn btn-secondary" (click)="estimate()" [disabled]="busy()">
          What would this cost?
        </button>
        <button type="button" class="btn btn-primary" (click)="run()" [disabled]="busy() || running()">
          Run the study
        </button>
        @if (running()) {
          <button type="button" class="btn btn-danger" (click)="stop()">Stop</button>
        }
        <button type="button" class="btn btn-secondary" (click)="resetDefaults()">Reset to defaults</button>
        <button type="button" class="btn btn-secondary" (click)="saveConfig()">Save configuration</button>
      </div>

      @if (estimateText()) { <div class="note">{{ estimateText() }}</div> }

      @if (status(); as st) {
        <div class="box" style="margin-bottom:12px">
          <div class="row">
            <label>{{ st.configName }} — {{ st.status }}</label>
            <span class="muted">{{ st.symbolsEvaluated }} of {{ st.symbolsRequested }} stocks</span>
          </div>
          <div class="bar" role="progressbar" [attr.aria-valuenow]="st.percent"
               aria-valuemin="0" aria-valuemax="100">
            <i [style.width.%]="st.percent"></i>
          </div>
          <div class="muted" aria-live="polite">
            {{ st.combinations }} rule pairs · {{ st.sessionsInRange }} sessions ·
            no data {{ st.symbolsNoData }} · warm-up short {{ st.symbolsWarmupShort }}
            @if (st.message) { · {{ st.message }} }
          </div>
        </div>
      }

      @if (combos().length) {
        <div class="box" style="margin-bottom:12px">
          <h3>Opening rule against closing rule</h3>
          <div class="row">
            <label for="bt-metric">Shade by</label>
            <select id="bt-metric" [(ngModel)]="heatMetric" (change)="loadHeatmap()">
              <option value="netProfit">Net result</option>
              <option value="winRate">Win rate</option>
              <option value="profitFactor">Profit factor</option>
              <option value="drawdown">Largest fall</option>
            </select>
          </div>
          <div class="scroll">
            <table class="hm">
              <thead>
                <tr><th scope="col"></th>@for (c of heatCloses(); track c) { <th scope="col">{{ c }}</th> }</tr>
              </thead>
              <tbody>
                @for (o of heatOpens(); track o) {
                  <tr>
                    <th scope="row" style="text-align:left">{{ o }}</th>
                    @for (c of heatCloses(); track c) {
                      <td [style.background]="cellColour(o, c)" [title]="cellTitle(o, c)"
                          (click)="pickCell(o, c)">
                        {{ cellText(o, c) }}
                        <div class="muted" style="font-size:10px">{{ cellTrades(o, c) }} trades</div>
                      </td>
                    }
                  </tr>
                }
              </tbody>
            </table>
          </div>
          <div class="muted" style="margin-top:6px">
            A cell with fewer than {{ thinBelow() }} trades is left unshaded whatever its value, so a
            striking figure from a handful of trades cannot catch the eye before its sample size does.
          </div>
        </div>

        <div class="box" style="margin-bottom:12px">
          <h3>Every pair, ranked</h3>
          <div class="row">
            <label for="bt-sort">Order by</label>
            <select id="bt-sort" [(ngModel)]="sortBy" (change)="loadCombos()">
              <option value="netProfit">Net result</option>
              <option value="winRate">Win rate</option>
              <option value="profitFactor">Profit factor</option>
              <option value="drawdown">Smallest fall</option>
              <option value="riskReward">Average gain against average loss</option>
              <option value="trades">Most trades</option>
            </select>
          </div>
          <div class="row">
            <label for="bt-min">Leave out pairs under this many trades</label>
            <input id="bt-min" type="number" min="0" [(ngModel)]="minTrades" (change)="loadCombos()" />
          </div>
          @if (spread(); as sp) {
            @if (sp.count) {
              <div class="muted" style="margin-bottom:8px">
                Across {{ sp.count }} pairs the best is {{ sp.best }} and the middle one {{ sp.median }}.
                A best far above the middle is usually this sample speaking rather than the setting.
              </div>
            }
          }
          <div class="scroll">
            <table>
              <thead><tr>
                <th scope="col">Opening</th><th scope="col">Closing</th><th scope="col">Trades</th>
                <th scope="col">Won</th><th scope="col">Lost</th><th scope="col">Win %</th>
                <th scope="col">Gross gain</th><th scope="col">Gross loss</th><th scope="col">Net</th>
                <th scope="col">Avg gain</th><th scope="col">Avg loss</th><th scope="col">Profit factor</th>
                <th scope="col">Gain/loss</th><th scope="col">Largest fall</th><th scope="col">Bars held</th>
                <th scope="col">Days held</th><th scope="col">Best run</th><th scope="col">Worst run</th>
                <th scope="col">Charges</th><th scope="col">First half</th><th scope="col">Second half</th>
              </tr></thead>
              <tbody>
                @for (c of combos(); track c.combinationId) {
                  <tr [class.sel]="selected()?.combinationId === c.combinationId" (click)="select(c)">
                    <td>{{ c.openRule }}</td>
                    <td>{{ c.closeRule }}</td>
                    <td [class.thin]="c.totalTrades < thinBelow()">{{ c.totalTrades }}</td>
                    <td>{{ c.winningTrades }}</td>
                    <td>{{ c.losingTrades }}</td>
                    <td>{{ c.winRatePct ?? '—' }}</td>
                    <td>{{ c.grossProfit | number:'1.0-0' }}</td>
                    <td>{{ c.grossLoss | number:'1.0-0' }}</td>
                    <td [class.pos]="c.netProfit > 0" [class.neg]="c.netProfit < 0">
                      {{ c.netProfit | number:'1.0-0' }}
                    </td>
                    <td>{{ c.avgProfitPerWin ?? '—' }}</td>
                    <td>{{ c.avgLossPerLoss ?? '—' }}</td>
                    <td>{{ c.profitFactor ?? '—' }}</td>
                    <td>{{ c.riskReward ?? '—' }}</td>
                    <td>{{ c.maxDrawdown | number:'1.0-0' }}</td>
                    <td>{{ c.avgHoldingBars ?? '—' }}</td>
                    <td>{{ c.avgHoldingDays ?? '—' }}</td>
                    <td>{{ c.maxConsecWins }}</td>
                    <td>{{ c.maxConsecLosses }}</td>
                    <td>{{ c.totalCharges | number:'1.0-0' }}</td>
                    <td>{{ c.inSampleNet ?? '—' }} ({{ c.inSampleTrades ?? 0 }})</td>
                    <td>{{ c.outSampleNet ?? '—' }} ({{ c.outSampleTrades ?? 0 }})</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        </div>
      }

      @if (selected(); as sel) {
        <div class="box">
          <h3>{{ sel.openRule }} → {{ sel.closeRule }}</h3>
          <div class="acts">
            <a class="btn btn-secondary" [href]="exportUrl(sel)" download>Download CSV</a>
          </div>
          @if (curve().length) {
            <svg viewBox="0 0 720 160" width="100%" height="160" role="img"
                 [attr.aria-label]="curveSummary()">
              <line x1="0" [attr.y1]="zeroY()" x2="720" [attr.y2]="zeroY()"
                    stroke="var(--border)" stroke-dasharray="3 3" />
              <polyline [attr.points]="curvePoints()" fill="none"
                        stroke="var(--primary,#2563eb)" stroke-width="2" />
            </svg>
            <div class="muted">{{ curveSummary() }}</div>
          }
          <div class="scroll">
            <table>
              <thead><tr>
                <th scope="col">Symbol</th><th scope="col">Qualified</th><th scope="col">Opened</th>
                <th scope="col">Time</th><th scope="col">Price</th><th scope="col">%K</th><th scope="col">%D</th>
                <th scope="col">Closed</th><th scope="col">Time</th><th scope="col">Price</th>
                <th scope="col">%K</th><th scope="col">%D</th><th scope="col">Closed by</th>
                <th scope="col">Bars</th><th scope="col">Days</th><th scope="col">Quantity</th>
                <th scope="col">Gross</th><th scope="col">Charges</th><th scope="col">Net</th>
                <th scope="col">Result</th>
              </tr></thead>
              <tbody>
                @for (t of trades(); track $index) {
                  <tr>
                    <td>{{ t.symbol }}</td>
                    <td>{{ t.qualifyingDate }}</td>
                    <td>{{ t.openDate }}</td>
                    <td>{{ t.openTime || '—' }}</td>
                    <td>{{ t.openPrice }}</td>
                    <td>{{ num(t.openK) }}</td>
                    <td>{{ num(t.openD) }}</td>
                    <td>{{ t.closeDate }}</td>
                    <td>{{ t.closeTime || '—' }}</td>
                    <td>{{ t.closePrice }}</td>
                    <td>{{ num(t.closeK) }}</td>
                    <td>{{ num(t.closeD) }}</td>
                    <td>{{ closedBy(t.closeRule) }}</td>
                    <td>{{ t.holdingBars }}</td>
                    <td>{{ t.holdingDays }}</td>
                    <td>{{ t.quantity }}</td>
                    <td>{{ t.grossPnl | number:'1.0-0' }}</td>
                    <td>{{ t.charges | number:'1.0-0' }}</td>
                    <td [class.pos]="t.netPnl > 0" [class.neg]="t.netPnl < 0">
                      {{ t.netPnl | number:'1.0-0' }}
                    </td>
                    <td>{{ t.outcome === 'WIN' ? 'Condition met' : t.outcome === 'LOSS' ? 'Condition not met' : 'Flat' }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        </div>
      }
    }
  `,
})
export class BacktestStudyComponent implements OnInit, OnDestroy {

  readonly groups = [
    { key: 'SCREEN', label: 'Screening' },
    { key: 'INDICATOR', label: 'Indicator' },
    { key: 'CAPITAL', label: 'Capital and sizing' },
    { key: 'RISK', label: 'Closing and risk' },
  ];

  loading = signal(true);
  loadError = signal<string | null>(null);
  busy = signal(false);
  fault = signal<string | null>(null);
  estimateText = signal<string | null>(null);

  universe = signal<{ symbol: string; sector: string }[]>([]);
  universeNote = signal<string>('');
  timeframes = signal<Tf[]>([]);
  params = signal<Param[]>([]);
  operators = signal<string[]>([]);
  priceRefs = signal<string[]>([]);
  openRules = signal<Rule[]>([]);
  closeRules = signal<Rule[]>([]);

  values: Record<string, string> = {};
  universeMode = 'ALL';
  symbolFilter = '';
  picked = new Set<string>();
  timeframe = 'DAILY';
  from = '';
  to = '';
  sortBy = 'netProfit';
  heatMetric = 'netProfit';
  minTrades = 0;

  runId = signal<number | null>(null);
  status = signal<any>(null);
  combos = signal<Combo[]>([]);
  spread = signal<any>(null);
  thinBelow = signal(30);
  selected = signal<Combo | null>(null);
  trades = signal<any[]>([]);
  curve = signal<{ date: string; equity: number; drawdown: number }[]>([]);
  heat = signal<any>(null);

  private poll: any = null;

  running = computed(() => {
    const st = this.status();
    return !!st && (st.status === 'RUNNING' || st.status === 'QUEUED');
  });

  selectedTf = computed(() => this.timeframes().find(t => t.key === this.timeframe) ?? null);

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    this.api.get<any>('/fno/backtest/meta').subscribe({
      next: r => {
        const d = r?.data ?? r;
        this.universe.set(d?.universe || []);
        this.universeNote.set(d?.universeNote || '');
        this.timeframes.set(d?.timeframes || []);
        this.params.set(d?.params || []);
        this.operators.set(d?.operators || []);
        this.priceRefs.set(d?.priceReferences || []);
        this.openRules.set((d?.defaultOpenRules || []).map((x: Rule) => ({ ...x })));
        this.closeRules.set((d?.defaultCloseRules || []).map((x: Rule) => ({ ...x })));
        for (const p of d?.params || []) this.values[p.key] = p.defaultValue;
        this.pickFirstUsableRange();
        this.loading.set(false);
      },
      error: e => {
        this.loadError.set(e?.error?.message || 'The study could not be loaded.');
        this.loading.set(false);
      },
    });
  }

  ngOnDestroy(): void { this.stopPolling(); }

  /**
   * Opens on a range that actually holds data: the longest intact stretch of the chosen timeframe,
   * less its warm-up. Defaulting to "a year back from today" would land inside the hourly gap and
   * greet the reader with a refusal they did nothing to earn.
   */
  private pickFirstUsableRange(): void {
    const tf = this.timeframes().find(t => t.key === this.timeframe && t.available)
            ?? this.timeframes().find(t => t.available);
    if (!tf) return;
    this.timeframe = tf.key;
    const longest = [...(tf.stretches || [])].sort((a, b) => b.sessions - a.sessions)[0];
    if (!longest) return;
    const start = new Date(longest.from);
    start.setDate(start.getDate() + Math.ceil(tf.minBars / (tf.key === 'DAILY' ? 1 : 7)) + 5);
    const end = new Date(longest.to);
    if (start < end) {
      this.from = start.toISOString().slice(0, 10);
      this.to = end.toISOString().slice(0, 10);
    }
  }

  periodHint(): string {
    const tf = this.selectedTf();
    if (!tf) return '';
    if (!tf.available) return tf.reason || 'No stored candles.';
    return `Stored ${tf.label.toLowerCase()} history runs ${tf.firstDate} to ${tf.lastDate}.`;
  }

  paramsOf(group: string): Param[] { return this.params().filter(p => p.group === group); }

  filteredUniverse(): { symbol: string; sector: string }[] {
    const q = this.symbolFilter.trim().toUpperCase();
    const all = this.universe();
    return q ? all.filter(u => u.symbol.includes(q)) : all;
  }

  toggleSymbol(s: string): void {
    if (this.picked.has(s)) this.picked.delete(s); else this.picked.add(s);
  }

  selectAll(on: boolean): void {
    if (!on) { this.picked.clear(); return; }
    for (const u of this.filteredUniverse()) this.picked.add(u.symbol);
  }

  tick(side: 'open' | 'close', index: number, e: Event): void {
    const on = (e.target as HTMLInputElement).checked;
    const sig = side === 'open' ? this.openRules : this.closeRules;
    sig.set(sig().map((r, i) => (i === index ? { ...r, enabled: on } : r)));
  }

  tickAll(side: 'open' | 'close', on: boolean): void {
    const sig = side === 'open' ? this.openRules : this.closeRules;
    sig.set(sig().map(r => ({ ...r, enabled: on })));
  }

  setFlag(key: string, e: Event): void {
    this.values[key] = (e.target as HTMLInputElement).checked ? 'true' : 'false';
  }

  opLabel(o: string): string {
    return ({ GT: 'greater than', GTE: 'at least', LT: 'less than', LTE: 'at most',
              EQ: 'equal to', NEQ: 'not equal to' } as Record<string, string>)[o] || o;
  }

  refLabel(o: string): string {
    return ({ PREV_CLOSE: 'previous close', PREV_OPEN: 'previous open', PREV_HIGH: 'previous high',
              PREV_LOW: 'previous low', SESSION_OPEN: 'this session\u2019s open' } as Record<string, string>)[o] || o;
  }

  /** The closing reason in the screen's own words. */
  closedBy(code: string): string {
    return ({ PROTECTIVE: 'Protective level', OBJECTIVE: 'Objective level',
              INDICATOR: 'Closing rule', MAX_HOLD: 'Held long enough',
              SESSION_CLOSE: 'Session close', RANGE_END: 'Data ran out' } as Record<string, string>)[code] || code;
  }

  num(v: any): string { return v === null || v === undefined ? '\u2014' : Number(v).toFixed(1); }

  private body(): any {
    return {
      name: 'Unsaved study',
      params: { ...this.values, timeframe: this.timeframe },
      from: this.from,
      to: this.to,
      symbols: this.universeMode === 'PICK' ? [...this.picked] : [],
      openRules: this.openRules().filter(r => r.enabled),
      closeRules: this.closeRules().filter(r => r.enabled),
    };
  }

  estimate(): void {
    this.busy.set(true);
    this.fault.set(null);
    this.estimateText.set(null);
    this.api.post<any>('/fno/backtest/estimate', this.body()).subscribe({
      next: r => {
        const d = r?.data ?? r;
        this.busy.set(false);
        if (!d?.ok) { this.fault.set(d?.fault || 'That cannot be run.'); return; }
        this.estimateText.set(
          `${d.combinations} rule pairs over ${d.symbols} stocks and ${d.sessions} sessions — `
          + `${d.units} passes, within the limit of ${d.cap}.`);
      },
      error: e => {
        this.busy.set(false);
        this.fault.set(e?.error?.message || 'That could not be estimated.');
      },
    });
  }

  run(): void {
    this.busy.set(true);
    this.fault.set(null);
    this.combos.set([]);
    this.selected.set(null);
    this.trades.set([]);
    this.curve.set([]);
    this.api.post<any>('/fno/backtest/runs', this.body()).subscribe({
      next: r => {
        const d = r?.data ?? r;
        this.busy.set(false);
        if (!d?.runId) { this.fault.set(d?.fault || 'The study could not be started.'); return; }
        this.runId.set(d.runId);
        this.startPolling();
      },
      error: e => {
        this.busy.set(false);
        this.fault.set(e?.error?.message || 'The study could not be started.');
      },
    });
  }

  stop(): void {
    const id = this.runId();
    if (!id) return;
    this.api.post<any>(`/fno/backtest/runs/${id}/stop`, {}).subscribe({ next: () => {}, error: () => {} });
  }

  private startPolling(): void {
    this.stopPolling();
    this.poll = setInterval(() => this.refreshStatus(), 1500);
    this.refreshStatus();
  }

  private stopPolling(): void {
    if (this.poll) { clearInterval(this.poll); this.poll = null; }
  }

  private refreshStatus(): void {
    const id = this.runId();
    if (!id) return;
    this.api.get<any>(`/fno/backtest/runs/${id}`).subscribe({
      next: r => {
        const d = r?.data ?? r;
        this.status.set(d);
        if (d && d.status !== 'RUNNING' && d.status !== 'QUEUED') {
          this.stopPolling();
          this.loadCombos();
          this.loadHeatmap();
        }
      },
      error: () => this.stopPolling(),
    });
  }

  loadCombos(): void {
    const id = this.runId();
    if (!id) return;
    this.api.get<any>(
      `/fno/backtest/runs/${id}/combinations?sortBy=${this.sortBy}&minTrades=${this.minTrades}`
    ).subscribe({
      next: r => {
        const d = r?.data ?? r;
        this.combos.set(d?.combinations || []);
        this.spread.set(d?.spread || null);
        this.thinBelow.set(d?.thinSampleBelow ?? 30);
      },
      error: () => {},
    });
  }

  loadHeatmap(): void {
    const id = this.runId();
    if (!id) return;
    this.api.get<any>(`/fno/backtest/runs/${id}/heatmap?metric=${this.heatMetric}`)
      .subscribe({ next: r => this.heat.set(r?.data ?? r), error: () => {} });
  }

  heatOpens(): string[] { return this.heat()?.openRules || []; }
  heatCloses(): string[] { return this.heat()?.closeRules || []; }

  private cell(o: string, c: string): any {
    return (this.heat()?.cells || []).find((x: any) => x.open === o && x.close === c) || null;
  }

  cellText(o: string, c: string): string {
    const v = this.cell(o, c)?.value;
    if (v === null || v === undefined) return '\u2014';
    if (this.heatMetric === 'winRate') return `${Number(v).toFixed(0)}%`;
    if (this.heatMetric === 'profitFactor') return Number(v).toFixed(2);
    return Math.round(Number(v)).toLocaleString();
  }

  cellTrades(o: string, c: string): number { return this.cell(o, c)?.trades ?? 0; }

  cellTitle(o: string, c: string): string {
    const cell = this.cell(o, c);
    if (!cell) return '';
    const thin = cell.trades < this.thinBelow() ? ' — too few trades to read as a result' : '';
    return `${o} → ${c}: ${this.cellText(o, c)} over ${cell.trades} trades${thin}`;
  }

  /**
   * Shading. A cell with too few trades stays unshaded whatever its value, so a striking figure
   * drawn from a handful of trades cannot catch the eye before its sample size does.
   */
  cellColour(o: string, c: string): string {
    const blank = 'var(--surface-2,#0f172a)';
    const cell = this.cell(o, c);
    if (!cell || cell.value === null || cell.value === undefined) return blank;
    if (cell.trades < this.thinBelow()) return blank;
    const vals = (this.heat()?.cells || [])
      .filter((x: any) => x.value !== null && x.value !== undefined && x.trades >= this.thinBelow())
      .map((x: any) => Number(x.value));
    if (!vals.length) return blank;
    const lo = Math.min(...vals), hi = Math.max(...vals);
    if (hi === lo) return blank;
    let t = (Number(cell.value) - lo) / (hi - lo);
    if (this.heatMetric === 'drawdown') t = 1 - t;          // a smaller fall is the better end
    return `hsl(${Math.round(t * 130)} 60% 28%)`;
  }

  pickCell(o: string, c: string): void {
    const id = this.cell(o, c)?.combinationId;
    const combo = this.combos().find(x => x.combinationId === id);
    if (combo) this.select(combo);
  }

  select(c: Combo): void {
    this.selected.set(c);
    const id = this.runId();
    if (!id) return;
    this.api.get<any>(`/fno/backtest/runs/${id}/combinations/${c.combinationId}/trades?limit=2000`)
      .subscribe({ next: r => this.trades.set((r?.data ?? r) || []), error: () => this.trades.set([]) });
    this.api.get<any>(`/fno/backtest/runs/${id}/combinations/${c.combinationId}/curve`)
      .subscribe({ next: r => this.curve.set(((r?.data ?? r)?.points) || []), error: () => this.curve.set([]) });
  }

  curvePoints(): string {
    const pts = this.curve();
    if (!pts.length) return '';
    const eq = pts.map(p => p.equity);
    const lo = Math.min(0, ...eq), hi = Math.max(0, ...eq);
    const span = hi - lo || 1;
    return pts.map((p, i) => {
      const x = pts.length === 1 ? 0 : (i / (pts.length - 1)) * 720;
      const y = 150 - ((p.equity - lo) / span) * 140;
      return `${x.toFixed(1)},${y.toFixed(1)}`;
    }).join(' ');
  }

  zeroY(): number {
    const eq = this.curve().map(p => p.equity);
    if (!eq.length) return 150;
    const lo = Math.min(0, ...eq), hi = Math.max(0, ...eq);
    const span = hi - lo || 1;
    return 150 - ((0 - lo) / span) * 140;
  }

  /** The curve in words, for a reader who cannot see it. */
  curveSummary(): string {
    const pts = this.curve();
    if (!pts.length) return 'No closed positions.';
    const last = pts[pts.length - 1];
    const worst = Math.min(...pts.map(p => p.drawdown));
    return `${pts.length} closed positions, ending at ${Math.round(last.equity).toLocaleString()} `
         + `with a largest fall of ${Math.round(Math.abs(worst)).toLocaleString()} along the way.`;
  }

  exportUrl(c: Combo): string {
    return `/api/fno/backtest/runs/${this.runId()}/combinations/${c.combinationId}/export.csv`;
  }

  resetDefaults(): void {
    for (const p of this.params()) this.values[p.key] = p.defaultValue;
    this.openRules.set(this.openRules().map(r => ({ ...r, enabled: true })));
    this.closeRules.set(this.closeRules().map(r => ({ ...r, enabled: true })));
    this.universeMode = 'ALL';
    this.picked.clear();
    this.pickFirstUsableRange();
  }

  saveConfig(): void {
    const name = (window.prompt('Name for this configuration') || '').trim();
    if (!name) return;
    this.api.post<any>('/fno/backtest/configs', {
      name,
      params: { ...this.values, timeframe: this.timeframe },
      rules: [...this.openRules(), ...this.closeRules()],
    }).subscribe({
      next: () => this.estimateText.set(`Saved as “${name}”.`),
      error: e => this.fault.set(e?.error?.message || 'It could not be saved.'),
    });
  }
}
