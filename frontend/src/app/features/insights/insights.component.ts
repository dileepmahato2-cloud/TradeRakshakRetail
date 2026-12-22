import { Component, OnInit } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

type Tab = 'users' | 'risks' | 'support' | 'usage' | 'sales' | 'settings';
interface Panel { kind: 'list' | 'user' | 'thread' | 'demo'; crumbs: string[]; key?: string; param?: string; id?: number; threadKind?: string;
  page?: number; search?: string; sort?: string; dir?: string; data?: any; loading?: boolean; error?: string; hidden?: Set<string>; }

/**
 * Application Insights: how many people use the platform, the risks in running it, reported issues and feedback,
 * usage, enquiries, demos and distributors. Every number is a button that opens exactly the records it counts.
 * The server decides whose records each login may see; this screen only shows what it is given.
 */
@Component({
  selector: 'app-insights',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .grid3{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px}
    .cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(230px,1fr));gap:10px}
    .nums{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px}
    @media (max-width:560px){.grid3{grid-template-columns:1fr}}
    .big{font-size:24px;font-weight:700;line-height:1.2}
    .numbtn{background:none;border:0;padding:0;color:inherit;font:inherit;cursor:pointer;text-align:left}
    .numbtn:hover .big,.numbtn:hover .lnk,.lnk:hover{text-decoration:underline}
    .numbtn:focus-visible,.lnk:focus-visible{outline:2px solid var(--primary);outline-offset:2px;border-radius:4px}
    .lnk{background:none;border:0;padding:0;color:var(--primary-text);font:inherit;cursor:pointer;font-weight:600}
    .tile{padding:12px 14px}
    .cardbtn{cursor:pointer;text-align:left;font:inherit;color:inherit;width:100%}
    .cardbtn:hover .big{text-decoration:underline}
    .cardbtn:focus-visible{outline:2px solid var(--primary);outline-offset:2px}
    .sts{display:flex;flex-wrap:wrap;gap:6px;margin-top:8px}
    .sts .mk{cursor:pointer;font-size:12px}
    .tabs{display:flex;gap:6px;overflow-x:auto;padding-bottom:2px}
    .tabs button{white-space:nowrap}
    .tw{overflow-x:auto}
    table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 10px;border-bottom:1px solid var(--border);vertical-align:top}
    td.wrap{white-space:normal;min-width:220px}
    th button{background:none;border:0;padding:0;font:inherit;font-weight:600;color:inherit;cursor:pointer}
    tbody tr.click{cursor:pointer}
    tbody tr.click:hover{background:rgb(37 99 235 / .07)}
    .seg{font-size:12px;font-weight:700;letter-spacing:.04em;text-transform:uppercase;color:var(--text-muted,var(--tx-94a3b8, #94a3b8));margin:14px 0 6px}
    .panel-bg{position:fixed;inset:0;background:rgb(0 0 0 / .35);z-index:60}
    .panel{position:fixed;top:0;right:0;bottom:0;width:min(1100px,100vw);z-index:61;overflow-y:auto;background:var(--surface,var(--bg-0f172a, #0f172a));border-left:1px solid var(--border);padding:16px}
    .crumbs{display:flex;flex-wrap:wrap;gap:4px;align-items:center;font-size:13px}
    .heat{display:grid;grid-template-columns:42px repeat(24,minmax(22px,1fr));gap:2px;font-size:10px;min-width:640px}
    .heat button{border:1px solid var(--border);border-radius:3px;padding:3px 0;font-size:10px;cursor:pointer;color:inherit}
    .bars{display:flex;align-items:flex-end;gap:2px;height:48px}
    .bars button{flex:1;min-width:3px;max-width:22px;background:var(--primary);opacity:.75;border:0;padding:0;cursor:pointer;border-radius:2px 2px 0 0}
    .bars button:hover,.bars button:focus-visible{opacity:1}
    .msg{border:1px solid var(--border);border-radius:8px;padding:8px 10px}
    .msg.note{border-style:dashed}
    .err{color:var(--tx-dc2626, #DC2626)}
    .chart text{font-size:10px;fill:currentColor;opacity:.7}
    .chart circle{cursor:pointer}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Application Insights</h1>
    <p class="text-sm text-slate-400 mt-1">Who uses TradeRakshak, the risks in running it, and what people report. Click any number to see the records behind it.
      Counts and trends only; personal details are masked. For education and administration — not advice of any kind.</p>
  </div>
  @if (error) { <p class="text-sm err" role="alert">⚠ {{ error }}</p> }

  @if (me) {
    <form class="tcard p-3 flex flex-wrap gap-3 items-end" (ngSubmit)="reload()" aria-label="Filters">
      <label class="text-xs">From<br><input class="input text-sm" type="date" name="from" [(ngModel)]="f.from" [max]="f.to || me.today"></label>
      <label class="text-xs">To<br><input class="input text-sm" type="date" name="to" [(ngModel)]="f.to" [min]="f.from" [max]="me.today"></label>
      <label class="text-xs">View a past date<br><input class="input text-sm" type="date" name="asOf" [(ngModel)]="f.asOf" [max]="me.today" title="Users as they were at the end of this day"></label>
      @if (me.institutes?.length) {
        <label class="text-xs">Institute<br>
          <select class="select text-sm" name="inst" [(ngModel)]="f.institute"><option value="">All I may see</option>
            @for (i of me.institutes; track i.id) { <option [value]="i.id">{{ i.name }}</option> }</select></label>
      }
      <label class="text-xs">Category<br>
        <select class="select text-sm" name="cat" [(ngModel)]="f.category"><option value="">All</option>
          @for (c of catKeys(); track c) { <option [value]="c">{{ me.categories[c] }}</option> }</select></label>
      <label class="text-xs">Status<br>
        <select class="select text-sm" name="st" [(ngModel)]="f.status"><option value="">All</option>
          @for (s of me.statuses; track s) { <option [value]="s">{{ cap(s) }}</option> }</select></label>
      <button type="submit" class="btn-primary">Apply</button>
      <button type="button" class="btn-secondary" (click)="clearFilters()">Clear</button>
      <span class="text-xs muted">Dates: {{ f.from || 'last 30 days' }}{{ f.to ? ' to ' + f.to : '' }}{{ f.asOf ? ' · users as on ' + f.asOf : '' }}</span>
    </form>

    <div class="tabs" role="tablist" aria-label="Insights sections">
      @for (t of tabs(); track t.key) {
        <button type="button" role="tab" [attr.aria-selected]="tab === t.key" [class.btn-primary]="tab === t.key" [class.btn-secondary]="tab !== t.key" (click)="go(t.key)">{{ t.label }}</button>
      }
    </div>
  }

  @if (loading) { <p class="text-sm muted" role="status">◔ Loading…</p> }

  <!-- ── Users ── -->
  @if (tab === 'users' && users) {
    <div class="grid3">
      @for (h of users.headline; track h.key + h.param) {
        <button type="button" class="tcard tile cardbtn" (click)="openList(h.key, h.param, [h.label])">
          <div class="text-xs muted">{{ h.label }}</div><div class="big">{{ h.count | number }}</div>
        </button>
      }
    </div>
    <div class="cards">
      @for (c of users.cards; track c.category) {
        <div class="tcard tile">
          <button type="button" class="numbtn" (click)="openList('u.cat', c.category, [c.label])">
            <div class="text-xs muted">{{ c.label }}</div><div class="big">{{ c.count | number }}</div>
          </button>
          <div class="sts">
            @for (s of me.statuses; track s) {
              <button type="button" class="mk" [ngClass]="statusMark(s)" (click)="openList('u.cat_status', c.category + ':' + s, [c.label, cap(s)])"
                [attr.aria-label]="c.label + ', ' + s + ': ' + c.statuses[s]">{{ cap(s) }} {{ c.statuses[s] }}</button>
            }
          </div>
          @if (c.parts) {
            <div class="mt-2 text-xs space-y-1">
              @for (p of c.parts; track p.category) {
                <div class="flex justify-between gap-2"><span>{{ p.label }}</span>
                  <button type="button" class="lnk" (click)="openList('u.cat', p.category, [c.label, p.label])">{{ p.count | number }}</button></div>
              }
            </div>
          }
        </div>
      }
    </div>
    <div class="nums">
      @for (a of users.activity; track a.key) {
        <button type="button" class="tcard tile cardbtn" (click)="openList(a.key, '', [a.label])">
          <div class="text-xs muted">{{ a.label }}</div><div class="big">{{ a.count | number }}</div>
        </button>
      }
    </div>
    <div class="tcard p-3">
      <div class="text-sm font-semibold">Users over time</div>
      <p class="text-xs muted">Accounts that existed at the end of each {{ trendStep() }}. Click a point to list them.</p>
      @if (users.trend?.length) {
        <svg class="chart w-full" [attr.viewBox]="'0 0 640 180'" role="img" aria-label="Number of users over time">
          <polyline [attr.points]="trendPoints()" fill="none" stroke="var(--primary)" stroke-width="2"></polyline>
          @for (p of trendXY(); track p.date) {
            <circle [attr.cx]="p.x" [attr.cy]="p.y" r="5" fill="var(--primary)" tabindex="0" role="button"
              [attr.aria-label]="p.date + ': ' + p.count + ' users'" (click)="openList('u.until', p.date, ['Users on ' + p.date])" (keyup.enter)="openList('u.until', p.date, ['Users on ' + p.date])">
              <title>{{ p.date }}: {{ p.count }} users</title></circle>
          }
          <text x="4" y="14">{{ trendMax() }}</text><text x="4" y="172">{{ trendMin() }}</text>
          <text x="40" y="178">{{ users.trend[0].date }}</text><text x="560" y="178">{{ users.trend[users.trend.length - 1].date }}</text>
        </svg>
      }
    </div>
  }

  <!-- ── Risks ── -->
  @if (tab === 'risks' && risks) {
    @for (seg of segments(); track seg) {
      <div class="seg">{{ segLabel(seg) }}</div>
      <div class="tcard tw">
        <table>
          <thead><tr><th>What it is</th><th>How many</th><th>Level</th><th>Since</th><th>Owner</th><th>Suggested next step</th></tr></thead>
          <tbody>
            @for (r of risksOf(seg); track r.key) {
              <tr>
                <td class="wrap">{{ r.label }}</td>
                <td>@if (r.status === 'NOT_RECORDED') { <span class="mk mk-info">Not recorded</span> }
                    @else { <button type="button" class="lnk" (click)="openList(r.key, '', [segLabel(seg), r.label])">{{ r.count | number }}</button> }</td>
                <td>@if (r.level) { <span class="mk" [ngClass]="levelMark(r.level)">{{ cap(r.level) }}</span> } @else { <span class="muted">—</span> }</td>
                <td>{{ r.since ? (r.since | date:'d MMM y') : '—' }}</td>
                <td>{{ r.owner }}</td>
                <td class="wrap">{{ r.note || r.next_step }}</td>
              </tr>
            }
          </tbody>
        </table>
      </div>
    }
    <p class="text-xs muted">● Low, ◆ Medium and ▼ High start at the numbers set for each rule on the Settings tab.</p>
  }

  <!-- ── Help and feedback ── -->
  @if (tab === 'support' && support) {
    <div class="nums">
      @for (n of support.numbers; track n.key) {
        <button type="button" class="tcard tile cardbtn" (click)="openList(n.key, '', ['Help and feedback', n.label])">
          <div class="text-xs muted">{{ n.label }}</div><div class="big">{{ n.count | number }}</div></button>
      }
      <button type="button" class="tcard tile cardbtn" (click)="openList('s.replied', '', ['Help and feedback', support.replied.label])">
        <div class="text-xs muted">Average first reply</div><div class="big">{{ hours(support.avg_first_reply_hours) }}</div>
        <div class="text-xs muted">over {{ support.replied.count }} issues</div></button>
      <button type="button" class="tcard tile cardbtn" (click)="openList('s.resolved', '', ['Help and feedback', support.resolved.label])">
        <div class="text-xs muted">Average time to resolve</div><div class="big">{{ hours(support.avg_resolution_hours) }}</div>
        <div class="text-xs muted">over {{ support.resolved.count }} issues</div></button>
      <button type="button" class="tcard tile cardbtn" (click)="openList('f.rated', '', ['Help and feedback', support.rated.label])">
        <div class="text-xs muted">Average rating</div><div class="big">{{ support.rating_avg == null ? '—' : ('★ ' + support.rating_avg + ' / 5') }}</div>
        <div class="text-xs muted">from {{ support.rated.count }} ratings</div></button>
    </div>
    <div class="grid md:grid-cols-2 gap-3">
      @for (g of supportGroups(); track g.title) {
        <div class="tcard tw"><div class="p-3 text-sm font-semibold">{{ g.title }}</div>
          <table><tbody>
            @for (r of g.rows; track r.param) {
              <tr><td>{{ r.label }}</td><td class="text-right"><button type="button" class="lnk" (click)="openList(r.key, r.param, ['Help and feedback', g.title, r.label])">{{ r.count }}</button></td></tr>
            } @empty { <tr><td class="muted">Nothing in these dates.</td></tr> }
          </tbody></table></div>
      }
    </div>
    <p class="text-xs muted">Open an issue or feedback row to read the thread and reply. Assigning, status, priority and merging stay on the Issue desk and Feedback desk, which log every action.</p>
  }

  <!-- ── Usage ── -->
  @if (tab === 'usage' && usage) {
    <div class="nums">
      @for (n of [usage.signins, usage.refused, usage.data_views]; track n.key) {
        <button type="button" class="tcard tile cardbtn" (click)="openList(n.key, '', ['Usage', n.label])"><div class="text-xs muted">{{ n.label }}</div><div class="big">{{ n.count | number }}</div></button>
      }
      @for (n of usage.devices; track n.param) {
        <button type="button" class="tcard tile cardbtn" (click)="openList(n.key, n.param, ['Usage', n.label])"><div class="text-xs muted">{{ n.param === 'mobile' ? '📱' : '💻' }} {{ n.label }}</div><div class="big">{{ n.count | number }}</div></button>
      }
    </div>
    <div class="tcard tw">
      <div class="p-3 text-sm font-semibold">Features, most used first</div>
      <table>
        <thead><tr><th>Feature</th><th>Times used</th><th>Each day (click a bar)</th></tr></thead>
        <tbody>
          @for (ft of featuresSorted(); track ft.param; let i = $index; let last = $last) {
            <tr>
              <td>{{ ft.label }} @if (i === 0 && ft.count > 0) { <span class="mk mk-up">Most used</span> } @if (last) { <span class="mk mk-flat mk-off">Least used</span> }</td>
              <td><button type="button" class="lnk" (click)="openList('g.feature', ft.param, ['Usage', ft.label])">{{ ft.count | number }}</button></td>
              <td style="min-width:220px"><div class="bars" [attr.aria-label]="ft.label + ' by day'">
                @for (d of filled(ft.days, ft.param + ':'); track d.date) {
                  <button type="button" [style.height.%]="barH(d.count, ft.days)" [attr.aria-label]="d.date + ': ' + d.count" [title]="d.date + ': ' + d.count"
                    (click)="openList('g.feature_day', d.param, ['Usage', ft.label, d.date])"></button>
                } @empty { <span class="text-xs muted">No use in these dates.</span> }
              </div></td>
            </tr>
          }
        </tbody>
      </table>
    </div>
    <div class="tcard p-3 tw">
      <div class="text-sm font-semibold">Sign-ins by day and hour (India time)</div>
      <div class="heat mt-2">
        <span></span>@for (h of hoursList; track h) { <span class="text-center">{{ h }}</span> }
        @for (d of daysList; track d.n) {
          <span>{{ d.label }}</span>
          @for (h of hoursList; track h) {
            <button type="button" [style.background]="heatBg(d.n, h)" [attr.aria-label]="d.label + ' ' + h + ':00, ' + heat(d.n, h) + ' sign-ins'"
              (click)="openList('g.heat', d.n + ':' + h, ['Usage', 'Sign-ins', d.label + ' ' + h + ':00'])">{{ heat(d.n, h) || '' }}</button>
          }
        }
      </div>
    </div>
    <div class="grid md:grid-cols-2 gap-3">
      <div class="nums">
        @for (n of usage.telegram; track n.key) {
          <button type="button" class="tcard tile cardbtn" (click)="openList(n.key, '', ['Usage', n.label])"><div class="text-xs muted">{{ n.label }}</div><div class="big">{{ n.count | number }}</div></button>
        }
      </div>
      <div class="tcard tw"><div class="p-3 text-sm font-semibold">Telegram posts by institute</div>
        <table><thead><tr><th>Channel</th><th>All</th><th>● Sent</th><th>✕ Failed</th></tr></thead><tbody>
          @for (r of usage.telegram_by_institute; track r.param) {
            <tr><td>{{ r.label }}</td>
              <td><button type="button" class="lnk" (click)="openList('t.inst', r.param, ['Usage', 'Telegram', r.label])">{{ r.all }}</button></td>
              <td><button type="button" class="lnk" (click)="openList('t.inst_status', r.param + ':SENT', ['Usage', 'Telegram', r.label, 'Sent'])">{{ r.SENT }}</button></td>
              <td><button type="button" class="lnk" (click)="openList('t.inst_status', r.param + ':FAILED', ['Usage', 'Telegram', r.label, 'Failed'])">{{ r.FAILED }}</button></td></tr>
          } @empty { <tr><td colspan="4" class="muted">No Telegram posts in these dates.</td></tr> }
        </tbody></table></div>
    </div>
  }

  <!-- ── Enquiries, demos and distributors ── -->
  @if (tab === 'sales' && sales) {
    <div class="seg">Enquiries</div>
    <div class="nums">
      @for (n of sales.enquiries; track n.key) {
        <button type="button" class="tcard tile cardbtn" (click)="openList(n.key, '', ['Enquiries', n.label])"><div class="text-xs muted">{{ n.label }}</div><div class="big">{{ n.count | number }}</div></button>
      }
      <div class="tcard tile"><div class="text-xs muted">Conversion</div><div class="big">{{ pct(sales.enquiry_conversion_pct) }}</div></div>
    </div>

    <div class="seg">Demos</div>
    @if (!sales.demos?.available) { <p class="text-sm muted">○ Demo booking is not installed on this server yet.</p> }
    @else {
      <div class="nums">
        <button type="button" class="tcard tile cardbtn" (click)="openList('dm.all', '', ['Demos', sales.demos.all.label])"><div class="text-xs muted">Booked (selected dates)</div><div class="big">{{ sales.demos.all.count }}</div></button>
        <button type="button" class="tcard tile cardbtn" (click)="openList('dm.upcoming', '', ['Demos', sales.demos.upcoming.label])"><div class="text-xs muted">◔ Next 7 days</div><div class="big">{{ sales.demos.upcoming.count }}</div></button>
        <button type="button" class="tcard tile cardbtn" (click)="openList('dm_unconfirmed', '', ['Demos', sales.demos.unconfirmed.label])"><div class="text-xs muted">◆ Not confirmed after 1 day</div><div class="big">{{ sales.demos.unconfirmed.count }}</div></button>
        <button type="button" class="tcard tile cardbtn" (click)="openList('dm.converted', '', ['Demos', sales.demos.converted.label])"><div class="text-xs muted">Registered after the demo</div><div class="big">{{ sales.demos.converted.count }}</div><div class="text-xs muted">{{ pct(sales.demos.converted.pct) }} of bookings</div></button>
      </div>
      <div class="grid md:grid-cols-3 gap-3">
        <div class="tcard tw"><div class="p-3 text-sm font-semibold">By status</div><table><tbody>
          @for (s of sales.demos.statuses; track s.param) {
            <tr><td><span class="mk" [ngClass]="demoMark(s.param)">{{ s.label }}</span></td>
              <td><button type="button" class="lnk" (click)="openList('dm.status', s.param, ['Demos', s.label])">{{ s.count }}</button></td><td class="muted">{{ pct(s.pct) }}</td></tr>
          }</tbody></table></div>
        <div class="tcard tw"><div class="p-3 text-sm font-semibold">By mode</div><table><tbody>
          @for (s of sales.demos.modes; track s.param) {
            <tr><td>{{ s.param === 'ONLINE' ? '💻' : '🏫' }} {{ s.label }}</td><td><button type="button" class="lnk" (click)="openList('dm.mode', s.param, ['Demos', s.label])">{{ s.count }}</button></td></tr>
          }</tbody></table></div>
        <div class="tcard tw"><div class="p-3 text-sm font-semibold">By employee</div><table><tbody>
          @for (s of sales.demos.by_assigned; track s.param) {
            <tr><td>{{ s.label }}</td><td><button type="button" class="lnk" (click)="openList('dm.assigned', s.param, ['Demos', s.label])">{{ s.count }}</button></td></tr>
          } @empty { <tr><td class="muted">No demos in these dates.</td></tr> }</tbody></table></div>
      </div>
      <div class="tcard p-3"><div class="text-sm font-semibold">Bookings per day</div>
        <div class="bars mt-2" style="height:70px">
          @for (d of filled(sales.demos.days, ''); track d.date) {
            <button type="button" [style.height.%]="barH(d.count, sales.demos.days)" [attr.aria-label]="d.date + ': ' + d.count" [title]="d.date + ': ' + d.count"
              (click)="openList('dm.day', d.param, ['Demos', d.date])"></button>
          } @empty { <span class="text-xs muted">No bookings in these dates.</span> }
        </div></div>
    }

    <div class="seg">Distributors</div>
    <div class="tcard tw"><table>
      <thead><tr><th>Distributor</th><th>Referred users</th><th>Sales</th><th>Sale amount (₹)</th></tr></thead>
      <tbody>
        @for (d of sales.distributors; track d.id) {
          <tr><td>{{ d.name }}</td>
            <td><button type="button" class="lnk" [disabled]="d.id === 'none'" (click)="openList('d.referrals', d.id, ['Distributors', d.name, 'Referred users'])">{{ d.referrals }}</button></td>
            <td><button type="button" class="lnk" [disabled]="d.id === 'none'" (click)="openList('d.sales', d.id, ['Distributors', d.name, 'Sales'])">{{ d.sales }}</button></td>
            <td>{{ d.amount | number:'1.0-2' }}</td></tr>
        } @empty { <tr><td colspan="4" class="muted">No referrals or sales yet.</td></tr> }
      </tbody></table></div>
  }

  <!-- ── Settings (Super Admin) ── -->
  @if (tab === 'settings' && rules) {
    <p class="text-sm muted">Risk rules: what each row counts over how many days, and where Medium and High start. Only the Super Admin can change them; every change is in the audit log.</p>
    @if (ruleMsg) { <p class="text-sm" role="status">✔ {{ ruleMsg }}</p> }
    <div class="tcard tw"><table>
      <thead><tr><th>Segment</th><th>Rule</th><th>Owner</th><th>Next step</th><th>Days</th><th>Medium from</th><th>High from</th><th>On</th><th></th></tr></thead>
      <tbody>
        @for (r of rules; track r.rule_key) {
          <tr>
            <td>{{ segLabel(r.segment) }}</td>
            <td><input class="input text-sm" style="min-width:240px" [(ngModel)]="r.label" [attr.aria-label]="'Label of ' + r.rule_key" [disabled]="!me.editRules"></td>
            <td><input class="input text-sm" style="width:110px" [(ngModel)]="r.owner" aria-label="Owner" [disabled]="!me.editRules"></td>
            <td><input class="input text-sm" style="min-width:260px" [(ngModel)]="r.next_step" aria-label="Next step" [disabled]="!me.editRules"></td>
            <td>@if (r.param_days != null) { <input class="input text-sm" style="width:70px" type="number" min="1" [(ngModel)]="r.param_days" aria-label="Days" [disabled]="!me.editRules"> } @else { — }</td>
            <td><input class="input text-sm" style="width:70px" type="number" min="1" [(ngModel)]="r.medium_from" aria-label="Medium from" [disabled]="!me.editRules"></td>
            <td><input class="input text-sm" style="width:70px" type="number" min="1" [(ngModel)]="r.high_from" aria-label="High from" [disabled]="!me.editRules"></td>
            <td><input type="checkbox" [(ngModel)]="r.enabled" aria-label="Rule is on" [disabled]="!me.editRules"></td>
            <td>@if (me.editRules) { <button type="button" class="btn-secondary" (click)="saveRule(r)">Save</button> }</td>
          </tr>
        }
      </tbody></table></div>
  }
</div>

<!-- ── Drill-down panel ── -->
@if (stack.length) {
  <div class="panel-bg" (click)="closeAll()"></div>
  <aside class="panel space-y-3" role="dialog" aria-modal="true" [attr.aria-label]="top().crumbs.join(' › ')">
    <div class="flex flex-wrap items-center gap-2">
      <button type="button" class="btn-secondary" (click)="back()">‹ Back</button>
      <nav class="crumbs" aria-label="Breadcrumb">
        <button type="button" class="lnk" (click)="closeAll()">Insights</button>
        @for (c of top().crumbs; track $index; let last = $last) { <span class="muted">›</span> <span [class.font-semibold]="last">{{ c }}</span> }
      </nav>
      <button type="button" class="btn-secondary ml-auto" (click)="closeAll()" aria-label="Close">✕ Close</button>
    </div>
    @if (top().loading) { <p class="text-sm muted" role="status">◔ Loading…</p> }
    @if (top().error) { <p class="text-sm err" role="alert">⚠ {{ top().error }}</p> }

    @if (top().kind === 'list' && top().data; as d) {
      <div class="flex flex-wrap gap-2 items-center">
        <label class="sr-only" for="ls">Search</label>
        <input id="ls" class="input text-sm" placeholder="Search" [(ngModel)]="top().search" (keyup.enter)="top().page = 1; loadTop()">
        <button type="button" class="btn-secondary" (click)="top().page = 1; loadTop()">Search</button>
        <details class="relative"><summary class="btn-secondary cursor-pointer">Columns</summary>
          <div class="tcard p-2 absolute z-10 space-y-1" style="min-width:180px">
            @for (c of d.columns; track c.key) { <label class="flex gap-2 text-sm"><input type="checkbox" [checked]="!top().hidden!.has(c.key)" (change)="toggleCol(c.key)"> {{ c.label }}</label> }
          </div></details>
        @if (me?.export) { <button type="button" class="btn-secondary" (click)="exportCsv()">⬇ CSV</button> }
        <span class="text-sm muted ml-auto">{{ d.total | number }} record(s)</span>
      </div>
      <div class="tcard tw"><table>
        <thead><tr>@for (c of visibleCols(); track c.key) {
          <th><button type="button" (click)="sortBy(c.key)" [attr.aria-label]="'Sort by ' + c.label">{{ c.label }} {{ top().sort === c.key ? (top().dir === 'asc' ? '↑' : '↓') : '' }}</button></th> }</tr></thead>
        <tbody>
          @for (r of d.rows; track $index) {
            <tr [class.click]="rowOpens(r)" [attr.tabindex]="rowOpens(r) ? 0 : null" (click)="openRow(r)" (keyup.enter)="openRow(r)">
              @for (c of visibleCols(); track c.key) {
                <td>@if (c.key === 'status') { <span class="mk" [ngClass]="anyMark(r[c.key])">{{ cap(r[c.key]) }}</span> } @else { {{ show(r[c.key]) }} }</td>
              }
            </tr>
          } @empty { <tr><td [attr.colspan]="visibleCols().length" class="p-4 muted">No records.</td></tr> }
        </tbody></table></div>
      @if (d.total > d.page_size) {
        <div class="flex gap-2 items-center text-sm">
          <button type="button" class="btn-secondary" [disabled]="d.page <= 1" (click)="top().page = d.page - 1; loadTop()">‹ Previous</button>
          <span>Page {{ d.page }} of {{ pages(d) }}</span>
          <button type="button" class="btn-secondary" [disabled]="d.page >= pages(d)" (click)="top().page = d.page + 1; loadTop()">Next ›</button>
        </div>
      }
      @if (d.base === 'users' && !d.open_user) { <p class="text-xs muted">Names show as initials: this login may not open user details.</p> }
    }

    @if (top().kind === 'user' && top().data; as d) {
      <div class="tcard p-3 grid sm:grid-cols-3 gap-2 text-sm">
        <div><span class="muted">Name</span><br><b>{{ d.profile.name }}</b></div>
        <div><span class="muted">User ID</span><br>{{ d.profile.tr_user_id || d.profile.id }}</div>
        <div><span class="muted">Category</span><br>{{ d.profile.role_label }}</div>
        <div><span class="muted">Status</span><br><span class="mk" [ngClass]="statusMark(d.profile.status)">{{ cap(d.profile.status) }}</span> {{ d.profile.status_reason || '' }}</div>
        <div><span class="muted">Institute</span><br>{{ d.profile.institute || '—' }}</div>
        <div><span class="muted">Email</span><br>{{ d.profile.email || '—' }}</div>
        <div><span class="muted">Mobile</span><br>{{ d.profile.mobile || '—' }}</div>
        <div><span class="muted">Joined</span><br>{{ d.profile.joined | date:'d MMM y, HH:mm' }}</div>
        <div><span class="muted">Last sign-in</span><br>{{ d.profile.last_sign_in ? (d.profile.last_sign_in | date:'d MMM y, HH:mm') : 'Never' }}</div>
        <div><span class="muted">Sign-ins / failed</span><br>{{ d.profile.sign_ins }} / {{ d.profile.failed_sign_ins }}</div>
        <div><span class="muted">Two-step sign-in</span><br>{{ d.profile.two_step ? '● On' : '○ Off' }}</div>
        <div><span class="muted">Plan ends</span><br>{{ d.profile.plan_expiry ? (d.profile.plan_expiry | date:'d MMM y') : '—' }}</div>
        <div class="sm:col-span-3"><span class="muted">Under-18 consent</span><br><span class="mk mk-info">{{ d.profile.under_18_consent }}</span></div>
      </div>
      <div class="grid md:grid-cols-2 gap-3">
        <div class="tcard tw"><div class="p-3 text-sm font-semibold">Features used (90 days)</div><table><tbody>
          @for (x of d.features; track x.action) { <tr><td>{{ x.action }}</td><td>{{ x.n }}</td><td class="muted">{{ x.last_at | date:'d MMM' }}</td></tr> }
          @empty { <tr><td class="muted">Nothing recorded.</td></tr> }</tbody></table></div>
        <div class="tcard tw"><div class="p-3 text-sm font-semibold">Recent sign-ins</div><table><tbody>
          @for (x of d.sign_ins; track $index) { <tr><td>{{ x.at | date:'d MMM y, HH:mm' }}</td><td>{{ x.success ? '● Signed in' : '✕ Refused' }}</td><td>{{ x.device }}</td><td class="muted">{{ x.reason || '' }}</td></tr> }
          @empty { <tr><td class="muted">No sign-ins recorded.</td></tr> }</tbody></table></div>
      </div>
      @for (grp of [{t: 'Reported issues', rows: d.issues}, {t: 'Feedback', rows: d.feedback}]; track grp.t) {
        <div class="tcard p-3 space-y-2"><div class="text-sm font-semibold">{{ grp.t }}</div>
          @for (it of grp.rows; track it.id) {
            <div class="msg">
              <div class="flex flex-wrap gap-2 items-center text-sm"><b>{{ it.ref_no }}</b> {{ it.title }} <span class="mk" [ngClass]="anyMark(it.status)">{{ cap(it.status) }}</span>
                @if (it.rating) { <span>★ {{ it.rating }}</span> }
                <button type="button" class="lnk ml-auto" (click)="openThread(it.kind, it.id, [it.ref_no])">Open thread</button></div>
              @for (m of it.replies; track m.id) { <div class="text-xs mt-1" [class.italic]="m.internal">{{ m.internal ? '🔒 Staff note · ' : '' }}<b>{{ m.sender || 'User' }}</b>: {{ m.message }}</div> }
            </div>
          } @empty { <p class="text-sm muted">None.</p> }
        </div>
      }
      <div class="tcard tw"><div class="p-3 text-sm font-semibold">Audit history</div><table><tbody>
        @for (h of d.history; track $index) { <tr><td>{{ h.at | date:'d MMM y, HH:mm' }}</td><td>{{ h.action }}</td><td>{{ h.actor_name }}</td><td class="muted">{{ h.target_name }}</td></tr> }
        @empty { <tr><td class="muted">Nothing recorded.</td></tr> }</tbody></table></div>
    }

    @if (top().kind === 'thread' && top().data; as d) {
      <div class="tcard p-3 text-sm space-y-1">
        <div class="flex flex-wrap gap-2 items-center"><b>{{ d.ticket.ref_no }}</b> {{ d.ticket.title || d.ticket.subject }}
          <span class="mk" [ngClass]="anyMark(d.ticket.status)">{{ cap(d.ticket.status) }}</span>
          @if (d.ticket.priority) { <span class="mk mk-info">{{ d.ticket.priority }}</span> }</div>
        <div class="muted">{{ d.ticket.user_name }} · {{ d.ticket.user_role }} · {{ d.ticket.institute || 'Platform' }} · {{ d.ticket.category || '—' }} · Assigned to {{ d.ticket.assigned_name || 'nobody' }}</div>
        <div class="muted">Created {{ d.ticket.created_at }} · Updated {{ d.ticket.updated_at || '—' }}</div>
        <p class="mt-2">{{ d.ticket.description || d.ticket.message }}</p>
        @if (d.desk_link) { <a class="lnk" [href]="d.desk_link">Assign, change status or priority, merge or close on the desk ›</a> }
      </div>
      <div class="space-y-2">
        @for (m of d.messages; track m.id) {
          <div class="msg text-sm" [class.note]="m.internal"><div class="text-xs muted">{{ m.internal ? '🔒 Staff note (users never see this) · ' : '' }}{{ m.sender || 'User' }} · {{ m.created_at }}</div>{{ m.message }}</div>
        } @empty { <p class="text-sm muted">No replies yet.</p> }
      </div>
      @if (d.may_reply) {
        <div class="tcard p-3 space-y-2">
          <label class="text-sm font-semibold" for="rp">Reply</label>
          <textarea id="rp" class="input w-full text-sm" rows="3" maxlength="5000" [(ngModel)]="replyText"></textarea>
          @if (d.staff) { <label class="text-sm flex gap-2"><input type="checkbox" [(ngModel)]="replyNote"> Staff note (only staff see it)</label> }
          <button type="button" class="btn-primary" [disabled]="!replyText.trim()" (click)="sendReply()">{{ replyNote ? 'Add note' : 'Send reply' }}</button>
          <p class="text-xs muted">The user gets a bell notice and an outbox message for each reply.</p>
        </div>
      }
    }

    @if (top().kind === 'demo' && top().data; as d) {
      <div class="tcard p-3 grid sm:grid-cols-3 gap-2 text-sm">
        <div><span class="muted">Reference</span><br><b>{{ d.booking.ref_no }}</b></div>
        <div><span class="muted">Demo time (IST)</span><br>{{ d.booking.slot_at | date:'EEE d MMM y, HH:mm' }}</div>
        <div><span class="muted">Status</span><br><span class="mk" [ngClass]="demoMark(d.booking.status)">{{ cap(d.booking.status) }}</span></div>
        <div><span class="muted">Name</span><br>{{ d.booking.full_name }}</div>
        <div><span class="muted">Email</span><br>{{ d.booking.email }}</div>
        <div><span class="muted">Mobile</span><br>{{ d.booking.mobile }}</div>
        <div><span class="muted">Mode</span><br>{{ d.booking.mode === 'IN_PERSON' ? 'In person' : 'Online' }}</div>
        <div><span class="muted">Assigned to</span><br>{{ d.booking.assigned || '—' }}</div>
        <div><span class="muted">Reminders</span><br>{{ d.booking.reminder_day_at ? '✔' : '○' }} 1 day · {{ d.booking.reminder_hour_at ? '✔' : '○' }} 1 hour</div>
        <div class="sm:col-span-3"><span class="muted">Outcome note</span><br>{{ d.booking.outcome_note || '—' }}</div>
      </div>
      <div class="tcard tw"><div class="p-3 text-sm font-semibold">Track</div><table><tbody>
        @for (t of d.track; track $index) { <tr><td>{{ t.at | date:'d MMM y, HH:mm' }}</td><td>{{ trackLabel(t.action) }}</td><td>{{ t.by_name }}</td></tr> }
        @empty { <tr><td class="muted">No changes recorded yet.</td></tr> }</tbody></table></div>
    }
  </aside>
}
`
})
export class InsightsComponent implements OnInit {
  me: any;
  tab: Tab = 'users';
  f: any = { from: '', to: '', asOf: '', institute: '', category: '', status: '' };
  users: any; risks: any; support: any; usage: any; sales: any; rules: any[] | null = null;
  loading = false; error = ''; ruleMsg = '';
  stack: Panel[] = [];
  replyText = ''; replyNote = false;
  readonly hoursList = Array.from({ length: 24 }, (_, i) => i);
  readonly daysList = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'].map((label, i) => ({ n: i + 1, label }));
  private heatMap = new Map<string, number>();
  private heatMax = 0;

  constructor(private api: ApiService) {}

  ngOnInit() {
    this.api.get<any>('/insights/me').subscribe({
      next: r => { this.me = r.data; const first = this.tabs()[0]; if (first) this.go(first.key); },
      error: e => this.error = e?.error?.message || 'Application Insights is not available to this login.'
    });
  }

  tabs(): { key: Tab, label: string }[] {
    if (!this.me) return [];
    const s = this.me.sections, out: { key: Tab, label: string }[] = [];
    if (s.users) out.push({ key: 'users', label: 'Users' });
    if (s.risks) out.push({ key: 'risks', label: 'Risks' });
    if (s.support) out.push({ key: 'support', label: 'Help and feedback' });
    if (s.usage) out.push({ key: 'usage', label: 'Usage' });
    if (s.sales) out.push({ key: 'sales', label: 'Enquiries, demos and distributors' });
    if (this.me.editRules || (s.risks && this.me.role === 'ADMIN')) out.push({ key: 'settings', label: 'Settings' });
    return out;
  }

  catKeys() { return Object.keys(this.me?.categories || {}); }

  private params(): Record<string, string> {
    const p: Record<string, string> = {};
    for (const k of ['from', 'to', 'asOf', 'institute', 'category', 'status']) if (this.f[k]) p[k] = String(this.f[k]);
    return p;
  }

  go(t: Tab) { this.tab = t; this.reload(); }
  clearFilters() { this.f = { from: '', to: '', asOf: '', institute: '', category: '', status: '' }; this.reload(); }

  reload() {
    this.error = ''; this.loading = true;
    const path = { users: '/insights/summary', risks: '/insights/risks', support: '/insights/support', usage: '/insights/usage', sales: '/insights/sales', settings: '/insights/rules' }[this.tab];
    this.api.get<any>(path, this.params()).subscribe({
      next: r => {
        this.loading = false;
        if (this.tab === 'users') this.users = r.data;
        if (this.tab === 'risks') this.risks = r.data;
        if (this.tab === 'support') this.support = r.data;
        if (this.tab === 'usage') { this.usage = r.data; this.buildHeat(); }
        if (this.tab === 'sales') this.sales = r.data;
        if (this.tab === 'settings') this.rules = r.data;
      },
      error: e => { this.loading = false; this.error = e?.error?.message || 'Could not load this section.'; }
    });
  }

  // ── Users trend ──
  trendStep() { const t = this.users?.trend || []; if (t.length < 2) return 'day'; const d = (Date.parse(t[1].date) - Date.parse(t[0].date)) / 864e5; return d >= 28 ? 'month' : d >= 7 ? 'week' : 'day'; }
  trendMax() { return Math.max(0, ...(this.users?.trend || []).map((p: any) => p.count)); }
  trendMin() { return Math.min(...(this.users?.trend || [{ count: 0 }]).map((p: any) => p.count)); }
  trendXY() {
    const t = this.users?.trend || [], max = this.trendMax(), min = this.trendMin(), span = Math.max(1, max - min);
    return t.map((p: any, i: number) => ({ ...p, x: 40 + (t.length < 2 ? 280 : i * 580 / (t.length - 1)), y: 160 - (p.count - min) * 140 / span }));
  }
  trendPoints() { return this.trendXY().map((p: any) => p.x + ',' + p.y).join(' '); }

  // ── Risks ──
  segments(): string[] { return [...new Set<string>((this.risks?.risks || []).map((r: any) => r.segment))]; }
  risksOf(s: string) { return (this.risks?.risks || []).filter((r: any) => r.segment === s); }
  segLabel(s: string) { return ({ ACCOUNTS: 'Accounts', INSTITUTES: 'Institutes', RETAIL: 'Retail and Distributor', ACCESS: 'Access control', ALERTS: 'Alerts and data', COMPLIANCE: 'Compliance', SECURITY: 'Security' } as any)[s] || s; }

  // ── Support ──
  supportGroups() {
    const s = this.support;
    return [{ title: 'Issues by screen', rows: s.issues_by_category }, { title: 'Issues by institute', rows: s.issues_by_institute },
            { title: 'Issues by status (all dates)', rows: s.issues_by_status }, { title: 'Feedback by type', rows: s.feedback_by_category },
            { title: 'Feedback by institute', rows: s.feedback_by_institute }];
  }
  hours(h: number | null) { if (h == null) return '—'; return h < 48 ? h + ' h' : (Math.round(h / 2.4) / 10) + ' days'; }

  // ── Usage ──
  featuresSorted() { return [...(this.usage?.features || [])].sort((a: any, b: any) => b.count - a.count); }
  /** Every day of the chosen dates (up to 62), zero where nothing happened, so the bars read as a trend. */
  filled(days: any[], prefix: string): any[] {
    if (!days?.length) return days || [];
    const to = this.f.to || this.me?.today, from = this.f.from || this.shift(to, -29);
    const n = Math.round((Date.parse(to) - Date.parse(from)) / 864e5);
    if (!(n >= 0) || n > 61) return days;
    const by = new Map(days.map((d: any) => [d.date, d]));
    const out: any[] = [];
    for (let i = 0; i <= n; i++) { const d = this.shift(from, i); out.push(by.get(d) || { date: d, count: 0, param: prefix + d }); }
    return out;
  }
  private shift(iso: string, days: number) { const t = new Date(iso + "T00:00:00Z"); t.setUTCDate(t.getUTCDate() + days); return t.toISOString().slice(0, 10); }
  barH(n: number, all: any[]) { const m = Math.max(1, ...all.map(d => d.count)); return n ? Math.max(6, n * 100 / m) : 2; }
  private buildHeat() {
    this.heatMap.clear(); this.heatMax = 0;
    for (const c of this.usage?.heat || []) { this.heatMap.set(c.dow + ':' + c.hour, c.count); this.heatMax = Math.max(this.heatMax, c.count); }
  }
  heat(d: number, h: number) { return this.heatMap.get(d + ':' + h) || 0; }
  heatBg(d: number, h: number) { const n = this.heat(d, h); return n ? `rgb(37 99 235 / ${(0.12 + 0.7 * n / Math.max(1, this.heatMax)).toFixed(2)})` : 'transparent'; }

  pct(v: number | null) { return v == null ? '—' : v + '%'; }

  // ── Marks: colour always paired with an icon and a word ──
  statusMark(s: string) { return ({ active: 'mk-up mk-ok', pending: 'mk-warn', locked: 'mk-down mk-err', inactive: 'mk-flat mk-off', suspended: 'mk-down', deleted: 'mk-flat mk-err' } as any)[s] || 'mk-info'; }
  levelMark(l: string) { return l === 'HIGH' ? 'mk-down' : l === 'MEDIUM' ? 'mk-warn' : 'mk-up mk-ok'; }
  demoMark(s: string) { return s === 'CONFIRMED' || s === 'COMPLETED' ? 'mk-up' : s === 'CANCELLED' ? 'mk-down' : s === 'NO_SHOW' ? 'mk-flat mk-off' : 'mk-warn'; }
  anyMark(v: any) {
    const s = String(v ?? '').toUpperCase();
    if (['ACTIVE', 'SENT', 'RESOLVED', 'CLOSED', 'RELEASED', 'COMPLETED', 'CONFIRMED', 'PAID', 'CONVERTED'].includes(s)) return 'mk-up mk-ok';
    if (['FAILED', 'LOCKED', 'DELETED', 'DECLINED', 'CANCELLED'].includes(s)) return 'mk-down mk-err';
    if (['INACTIVE', 'NO_SHOW'].includes(s)) return 'mk-flat mk-off';
    if (['SUSPENDED'].includes(s)) return 'mk-down';
    return 'mk-warn';
  }
  cap(s: any) { const t = String(s ?? '').replace(/_/g, ' ').toLowerCase(); return t ? t[0].toUpperCase() + t.slice(1) : ''; }
  show(v: any) { if (v == null || v === '') return '—'; if (typeof v === 'string' && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(v)) return v.replace('T', ' ').slice(0, 16); return v; }
  trackLabel(a: string) { return ({ DEMO_BOOKED: 'Booked', DEMO_RESCHEDULED: 'Moved to a new time', DEMO_CANCELLED: 'Cancelled', DEMO_STATUS: 'Status changed', DEMO_ASSIGNED: 'Assigned', DEMO_NOTE: 'Outcome note added', INSIGHTS_DEMO_OPEN: 'Opened in Insights' } as any)[a] || a; }

  // ── Settings ──
  saveRule(r: any) {
    this.ruleMsg = ''; this.error = '';
    this.api.put<any>('/insights/rules/' + encodeURIComponent(r.rule_key), r).subscribe({
      next: () => this.ruleMsg = 'Saved: ' + r.label,
      error: e => this.error = e?.error?.message || 'Could not save the rule.'
    });
  }

  // ── Drill-down panel ──
  top(): Panel { return this.stack[this.stack.length - 1]; }
  private crumbsFor(parts: string[]) { const t = this.tabs().find(x => x.key === this.tab)?.label || ''; return [t, ...parts.filter(p => p && p !== t)]; }

  openList(key: string, param: string, parts: string[]) {
    this.stack.push({ kind: 'list', key, param: param || '', crumbs: this.crumbsFor(parts), page: 1, search: '', sort: '', dir: '', hidden: new Set() });
    this.loadTop();
  }
  openThread(kind: string, id: number, parts: string[]) {
    this.replyText = ''; this.replyNote = false;
    this.stack.push({ kind: 'thread', threadKind: kind.toLowerCase(), id, crumbs: [...(this.top()?.crumbs || this.crumbsFor([])), ...parts] });
    this.loadTop();
  }
  back() { this.stack.pop(); }
  closeAll() { this.stack = []; }

  loadTop() {
    const p = this.top(); if (!p) return;
    p.loading = true; p.error = '';
    let url = '', params: Record<string, string> = {};
    if (p.kind === 'list') {
      url = '/insights/list';
      params = { ...this.params(), key: p.key!, param: p.param || '', page: String(p.page || 1) };
      if (p.search) params['search'] = p.search;
      if (p.sort) { params['sort'] = p.sort; params['dir'] = p.dir || 'desc'; }
    } else if (p.kind === 'user') url = '/insights/user/' + p.id;
    else if (p.kind === 'demo') url = '/insights/demo/' + p.id;
    else url = '/insights/thread/' + p.threadKind + '/' + p.id;
    this.api.get<any>(url, params).subscribe({
      next: r => { p.loading = false; p.data = r.data; },
      error: e => { p.loading = false; p.error = e?.error?.message || 'Not found, or not available to this login.'; }
    });
  }

  visibleCols() { const p = this.top(); return (p.data?.columns || []).filter((c: any) => !p.hidden!.has(c.key)); }
  toggleCol(k: string) { const h = this.top().hidden!; h.has(k) ? h.delete(k) : h.add(k); }
  sortBy(k: string) { const p = this.top(); p.dir = p.sort === k && p.dir === 'asc' ? 'desc' : 'asc'; p.sort = k; p.page = 1; this.loadTop(); }
  pages(d: any) { return Math.max(1, Math.ceil(d.total / d.page_size)); }

  rowOpens(r: any) { const b = this.top().data?.base; return r._user != null || r._demo != null || b === 'tickets' || b === 'feedback'; }
  openRow(r: any) {
    const b = this.top().data?.base;
    if (b === 'tickets' || b === 'feedback') { this.openThread(b === 'tickets' ? 'issue' : 'feedback', r.id, [r.ref || ('#' + r.id)]); return; }
    if (r._demo != null) { this.stack.push({ kind: 'demo', id: r._demo, crumbs: [...this.top().crumbs, r.ref || 'Demo'] }); this.loadTop(); return; }
    if (r._user != null) { this.stack.push({ kind: 'user', id: r._user, crumbs: [...this.top().crumbs, r.name || ('User ' + r._user)] }); this.loadTop(); }
  }

  exportCsv() {
    const p = this.top(), q: Record<string, string> = { ...this.params(), key: p.key!, param: p.param || '' };
    if (p.search) q['search'] = p.search;
    if (p.sort) { q['sort'] = p.sort; q['dir'] = p.dir || 'desc'; }
    q['columns'] = this.visibleCols().map((c: any) => c.key).join(',');
    const qs = Object.entries(q).map(([k, v]) => encodeURIComponent(k) + '=' + encodeURIComponent(v)).join('&');
    this.api.blob('/insights/export?' + qs).subscribe({
      next: b => { const a = document.createElement('a'); a.href = URL.createObjectURL(b); a.download = 'insights-' + p.key + '.csv'; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 2000); },
      error: () => p.error = 'The export is not available to this login.'
    });
  }

  sendReply() {
    const p = this.top();
    this.api.post<any>('/insights/thread/' + p.threadKind + '/' + p.id + '/reply', { body: this.replyText, internal: this.replyNote }).subscribe({
      next: r => { p.data = r.data; this.replyText = ''; this.replyNote = false; },
      error: e => p.error = e?.error?.message || 'The reply was not sent.'
    });
  }
}
