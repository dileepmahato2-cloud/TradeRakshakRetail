import { Component, OnDestroy, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Subject, Subscription, debounceTime, switchMap } from 'rxjs';
import { ApiService } from '../../core/services/api.service';

/**
 * Telegram alerts (Super Admin only). Settings, the five actions, a Telegram-style preview and the post
 * history. Everything is decided and stored by the server: this screen never sees the bot token after it
 * is saved (only its last four characters), and the message text comes from the server's formatter, so
 * the preview is exactly what is posted.
 */
@Component({
  selector: 'app-telegram-alerts',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .layout{display:grid;grid-template-columns:minmax(0,1.1fr) minmax(0,.9fr);gap:12px;align-items:start}
    @media(max-width:1023.98px){.layout{grid-template-columns:minmax(0,1fr)}}
    .chip{display:inline-flex;align-items:center;gap:6px;padding:3px 10px;border-radius:999px;border:1px solid var(--border-strong);font-size:12px;font-weight:700;white-space:nowrap}
    .chip.ok{color:var(--success-text);border-color:var(--success-border);background:var(--success-soft)}
    .chip.bad{color:var(--danger-text);border-color:var(--danger-border);background:var(--danger-soft)}
    .chip.off{color:var(--text-muted)}
    .fields{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
    .fields .full{grid-column:1/-1}
    @media(max-width:639.98px){.fields{grid-template-columns:minmax(0,1fr)}}
    .switches{display:flex;flex-direction:column;gap:6px;margin:10px 0}
    .sw{display:flex;align-items:center;gap:8px;font-size:13px;cursor:pointer}
    .sw input{width:16px;height:16px}
    .actions{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
    .help{font-size:12px;color:var(--text-muted);line-height:1.55;margin:0;padding-left:18px;list-style:decimal}
    .tabs{display:flex;gap:6px;flex-wrap:wrap}
    .tab{border:1px solid var(--border);background:var(--surface-raised);color:var(--text-2);border-radius:6px;padding:4px 10px;font-size:12px;font-weight:600;cursor:pointer}
    .tab.on{background:var(--primary);border-color:var(--primary);color:#fff}
    .chat{background:var(--surface-sunken);border:1px solid var(--border);border-radius:10px;padding:10px;display:flex;flex-direction:column;gap:8px;max-height:560px;overflow-y:auto}
    .bubble{align-self:flex-start;max-width:100%;background:var(--surface-raised);border:1px solid var(--border-strong);border-radius:12px 12px 12px 4px;padding:8px 10px;font-size:13px;line-height:1.45;white-space:pre-wrap;word-break:break-word;color:var(--text)}
    .bubble .from{display:block;font-size:12px;font-weight:700;color:var(--primary-text);margin-bottom:2px}
    .demo-tag{display:inline-flex;gap:5px;align-items:center;font-size:11px;font-weight:700;color:var(--warning-text);border:1px dashed var(--warning-border);border-radius:6px;padding:2px 8px}
    .st{font-weight:700;white-space:nowrap}
    .st.sent{color:var(--success-text)} .st.failed{color:var(--danger-text)} .st.retrying{color:var(--warning-text)}
    td.msg{max-width:420px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    tr.pick{cursor:pointer}
    th,td{white-space:nowrap}
  `],
  template: `
<div class="p-4 sm:p-6 max-w-[1320px] mx-auto">
  <div class="flex items-center justify-between gap-3 flex-wrap mb-1">
    <h1>Telegram alerts</h1>
    @if (s(); as st) {
      <span class="chip" [class.ok]="st.status === 'CONNECTED'" [class.bad]="st.status === 'LAST_FAILED'" [class.off]="st.status === 'NOT_CONNECTED'">
        {{ st.status === 'CONNECTED' ? '● Connected' : st.status === 'LAST_FAILED' ? '✕ Last post failed' : '○ Not connected' }}
      </span>
    }
  </div>
  <p class="text-sm mb-3" style="color:var(--text-muted)">Posts the RSI 45 list frozen at 15:15 (Stock Upload, "Heading into tomorrow &mdash; Provisional") to one Telegram channel or group, and a weekly report on Friday at 8 PM IST. For education only &mdash; never a recommendation.</p>

  @if (s(); as st) {
    <div class="card mb-3 text-sm" [style.border-color]="st.live_on ? 'var(--success)' : 'var(--warning-border)'">
      <div class="flex flex-wrap gap-3 items-center">
        <span class="flex-1" style="min-width:240px">
          @if (st.live_on) { ● <b>Live sending is on.</b> Posts go to Telegram through the Bot API. }
          @else { ◆ <b>Demo mode.</b> Nothing is sent to Telegram. Every button builds the real message, shows it in the preview and stores it in the outbox (Post history below). This is why no alert reached Telegram so far. }
        </span>
        <button class="btn-outline" type="button" (click)="setLive(!st.live_on)" [disabled]="busy()">{{ st.live_on ? '◆ Switch back to demo' : '● Switch live sending on' }}</button>
      </div>
      @if (!st.live_on) { <p class="mt-1" style="color:var(--text-muted)">Before switching on: save the bot token and chat ID, add the bot to the channel as an admin, and check that this server can open https://api.telegram.org.</p> }
    </div>
  }
  @if (error()) { <div class="card mb-3" style="border-color:var(--danger)">✕ {{ error() }}</div> }
  @if (msg()) { <div class="card mb-3" style="border-color:var(--success)">✓ {{ msg() }}</div> }

  @if (s(); as st) {
    <div class="layout mb-3">
      <!-- Settings -->
      <div class="card">
        <div class="card-header">Connection</div>
        <ol class="help mb-3">
          <li>In Telegram, open <b>&#64;BotFather</b>, send <b>/newbot</b> and copy the bot token it gives you.</li>
          <li>Add the bot to your channel or group as an <b>admin</b> allowed to post messages.</li>
          <li>Paste the token and the chat ID here (a channel or group ID starts with -100, or use &#64;channelname), then Save and send a test message.</li>
        </ol>
        <div class="fields">
          <div class="full"><label class="label" for="tg-token">Bot token</label>
            <input id="tg-token" class="input" type="password" autocomplete="off" [(ngModel)]="f.bot_token"
                   [placeholder]="st.token_saved ? 'Saved ' + st.token_hint + ' — paste a new token to replace it' : '123456789:AAH...'"></div>
          <div><label class="label" for="tg-link">Channel or group link</label>
            <input id="tg-link" class="input" [(ngModel)]="f.channel_link" placeholder="https://t.me/yourchannel"></div>
          <div><label class="label" for="tg-chat">Chat ID</label>
            <input id="tg-chat" class="input" [(ngModel)]="f.chat_id" placeholder="-1001234567890 or @yourchannel"></div>
          <div class="full"><label class="label" for="tg-note">Opening note (first line of every message)</label>
            <textarea id="tg-note" class="input" rows="2" maxlength="400" [(ngModel)]="f.opening_note" (ngModelChange)="notes$.next()"></textarea>
            <button type="button" class="btn-outline mt-1" (click)="f.opening_note = st.default_note; notes$.next()">Use the default note</button></div>
        </div>
        <div class="switches">
          <label class="sw"><input type="checkbox" [(ngModel)]="f.daily_on"> Daily alert ({{ st.daily_time }} IST on trading days)</label>
          <label class="sw"><input type="checkbox" [(ngModel)]="f.weekly_on"> Weekly report ({{ st.weekly_time }} IST)</label>
          <label class="sw"><input type="checkbox" [(ngModel)]="f.post_when_empty"> Post when no stock qualifies ("No stock today")</label>
        </div>
        @if (st.lag_days > 0) {
          <p class="text-sm mb-2" style="color:var(--warning-text)">◷ Price-data lag is on ({{ st.lag_days }} days): the daily alert posts the list of {{ st.lag_as_of }}, with that day's prices and times.</p>
        }
        <div class="actions">
          <button class="btn-primary" type="button" [disabled]="busy()" (click)="save()">✓ Save</button>
          <button class="btn-secondary" type="button" [disabled]="busy() || st.status === 'NOT_CONNECTED'" (click)="test()">➤ Send test message</button>
          <button class="btn-secondary" type="button" [disabled]="busy() || st.status === 'NOT_CONNECTED'" (click)="run('run-daily')">▶ Run daily alert now</button>
          <button class="btn-secondary" type="button" [disabled]="busy() || st.status === 'NOT_CONNECTED'" (click)="run('run-weekly')">▶ Run weekly report now</button>
          <button class="btn-danger" type="button" [disabled]="busy() || st.status === 'NOT_CONNECTED'" (click)="disconnect()">✕ Disconnect</button>
        </div>
        @if (st.demo) {
          <label class="sw mt-2" style="color:var(--text-muted)"><input type="checkbox" [(ngModel)]="simulateFailure"> Demo: make the next test message fail (to see the 3 retries and the Super Admin notice)</label>
        }
      </div>

      <!-- Preview -->
      <div class="card">
        <div class="card-header">
          <span>Preview in Telegram</span>
          <div class="tabs">
            @for (k of kinds; track k.id) {
              <button type="button" class="tab" [class.on]="kind === k.id && !picked()" (click)="kind = k.id; picked.set(null); notes$.next()">{{ k.label }}</button>
            }
          </div>
        </div>
        @if (picked(); as p) {
          <p class="text-sm mb-2" style="color:var(--text-muted)">Post #{{ p.id }} &middot; {{ typeLabel(p.notification_type) }} &middot; <span class="st" [class]="statusClass(p.status)">{{ statusWord(p.status) }}</span>
            <button type="button" class="btn-outline" style="margin-left:6px" (click)="picked.set(null)">Back to preview</button></p>
        } @else {
          <p class="mb-2"><span class="demo-tag">◆ Demo data &mdash; sample stocks, not market data</span></p>
        }
        <div class="chat" aria-live="polite">
          @for (t of shown(); track $index) {
            <div class="bubble"><span class="from">TradeRakshak bot</span>{{ t }}</div>
          }
        </div>
      </div>
    </div>

    <!-- Institute channels: Qualified Stocks alerts of institute users go only to their own institute's channel -->
    <div class="card mb-4" style="padding:0">
      <div class="card-header" style="padding:12px 12px 0"><span>Institute channels</span></div>
      <p class="text-sm px-3 pt-2" style="color:var(--text-muted)">A student's, facilitator's or institute admin's strategy alert (Qualified Stocks) goes only to their own institute's channel, never to the platform channel or another institute's. Retail logins post to the platform channel above. Tokens are stored encrypted and never shown.</p>
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>Institute</th><th>Bot</th><th>Chat ID</th><th>Link</th><th>New bot token</th><th></th></tr></thead>
        <tbody>
          @for (c of st.institute_channels || []; track c.institution_id) {
            <tr>
              <td>{{ c.name }}</td>
              <td>{{ c.token_hint ? '● ' + c.token_hint : '○ not set' }}</td>
              <td><input class="input" style="min-width:150px" [(ngModel)]="chan(c).chat_id" placeholder="-100… or @channel" [attr.aria-label]="'Chat ID of ' + c.name"></td>
              <td><input class="input" style="min-width:170px" [(ngModel)]="chan(c).channel_link" placeholder="https://t.me/…" [attr.aria-label]="'Link of ' + c.name"></td>
              <td><input class="input" type="password" autocomplete="off" style="min-width:170px" [(ngModel)]="chan(c).bot_token" [placeholder]="c.token_hint ? 'Leave empty to keep' : 'Paste from BotFather'" [attr.aria-label]="'Bot token of ' + c.name"></td>
              <td style="white-space:nowrap">
                <button class="btn-primary" type="button" (click)="saveChannel(c)" [disabled]="busy()">Save</button>
                @if (c.token_hint) { <button class="btn-outline" type="button" (click)="removeChannel(c)" [disabled]="busy()">Remove</button> }
              </td>
            </tr>
          }
          @if (!(st.institute_channels || []).length) { <tr><td colspan="6" style="color:var(--text-muted)">○ No institutes yet.</td></tr> }
        </tbody>
      </table></div>
    </div>

    <!-- Post history (the outbox) -->
    <div class="card" style="padding:0">
      <div class="card-header" style="padding:12px 12px 0">
        <span>Post history</span>
        <button class="btn-outline" type="button" (click)="load()">↻ Refresh</button>
      </div>
      <div class="overflow-x-auto"><table class="table-base">
        <thead><tr><th>Time (IST)</th><th>Type</th><th>Status</th><th>Tries</th><th>Message</th><th>Note</th></tr></thead>
        <tbody>
          @for (h of st.history || []; track h.id) {
            <tr class="pick" (click)="picked.set(h)" title="Show this message in the preview">
              <td>{{ h.created_at }}</td>
              <td>{{ typeLabel(h.notification_type) }}</td>
              <td><span class="st" [class]="statusClass(h.status)">{{ h.status === 'SENT' && h.demo ? '◆ stored (demo, not sent)' : statusWord(h.status) }}</span></td>
              <td>{{ h.attempts }}</td>
              <td class="msg">{{ firstLines(h.message) }}</td>
              <td style="color:var(--text-muted)">{{ h.status === 'RETRYING' && h.next_attempt_at ? 'next try ' + (h.next_attempt_at | date:'HH:mm:ss') : (h.error_message || '') }}</td>
            </tr>
          }
          @if (!(st.history || []).length) { <tr><td colspan="6" style="color:var(--text-muted)">○ Nothing posted yet.</td></tr> }
        </tbody>
      </table></div>
    </div>
  } @else if (!error()) {
    <div class="card text-sm" style="color:var(--text-muted)">Loading…</div>
  }
</div>
  `
})
export class TelegramAlertsComponent implements OnInit, OnDestroy {
  s = signal<any>(null);
  busy = signal(false);
  error = signal('');
  msg = signal('');
  preview = signal<string[]>([]);
  picked = signal<any>(null);
  f: any = { bot_token: '', channel_link: '', chat_id: '', opening_note: '', daily_on: false, weekly_on: false, post_when_empty: false };
  simulateFailure = false;
  kind = 'daily';
  kinds = [{ id: 'daily', label: 'Daily' }, { id: 'weekly', label: 'Weekly' }, { id: 'test', label: 'Test' }];
  notes$ = new Subject<void>();
  private sub?: Subscription;
  private timer?: any;

  constructor(private api: ApiService) {}

  ngOnInit() {
    this.sub = this.notes$.pipe(debounceTime(250),
      switchMap(() => this.api.post<any>('/admin/telegram-alerts/preview', { opening_note: this.f.opening_note, kind: this.kind })))
      .subscribe({ next: r => this.preview.set(r?.data?.texts || []), error: () => {} });
    this.load(true);
    // Retries happen on the server every 30 s; keep the history current while one is pending.
    this.timer = setInterval(() => { if ((this.s()?.history || []).some((h: any) => h.status === 'RETRYING' || h.status === 'SENDING')) this.load(); }, 15000);
  }

  ngOnDestroy() { this.sub?.unsubscribe(); clearInterval(this.timer); }

  load(fill = false) {
    this.api.get<any>('/admin/telegram-alerts').subscribe({
      next: r => {
        this.s.set(r.data);
        if (fill) this.fill(r.data);
        const p = this.picked();
        if (p) this.picked.set((r.data.history || []).find((h: any) => h.id === p.id) || p);
      },
      error: e => this.error.set(e?.error?.message || 'Telegram alerts could not be loaded.')
    });
  }

  private fill(d: any) {
    this.f = { bot_token: '', channel_link: d.channel_link || '', chat_id: d.chat_id || '', opening_note: d.opening_note || d.default_note,
               daily_on: !!d.daily_on, weekly_on: !!d.weekly_on, post_when_empty: !!d.post_when_empty };
    this.notes$.next();
  }

  shown(): string[] {
    const p = this.picked();
    return p ? [p.message || ''] : this.preview();
  }

  save() {
    this.act(this.api.put<any>('/admin/telegram-alerts', this.f), r => { this.f.bot_token = ''; this.s.set({ ...this.s(), ...r.data }); this.load(true); });
  }

  test() {
    const fail = this.simulateFailure;
    this.act(this.api.post<any>('/admin/telegram-alerts/test', { simulate_failure: fail }), () => { this.simulateFailure = false; this.showNewest(); });
  }

  run(what: 'run-daily' | 'run-weekly') {
    this.act(this.api.post<any>('/admin/telegram-alerts/' + what, {}), r => { if (r?.data?.posted) this.showNewest(); else this.load(); });
  }

  setLive(on: boolean) {
    if (on && !confirm('Switch live sending on? From now on every post (daily alert, weekly report, strategy alerts) is sent to Telegram for real.')) return;
    this.act(this.api.put<any>('/admin/telegram-alerts/live', { on }), r => this.s.set({ ...this.s(), ...r.data }));
  }

  private chans: Record<number, any> = {};
  chan(c: any) {
    return this.chans[c.institution_id] ||= { chat_id: c.chat_id || '', channel_link: c.channel_link || '', bot_token: '' };
  }

  saveChannel(c: any) {
    this.act(this.api.put<any>('/admin/telegram-alerts/institute-channels/' + c.institution_id, this.chan(c)), r => {
      delete this.chans[c.institution_id];
      this.s.set({ ...this.s(), institute_channels: r.data.institute_channels });
    });
  }

  removeChannel(c: any) {
    if (!confirm('Remove the Telegram channel of ' + c.name + '? Its strategy alerts stop until a new one is saved.')) return;
    this.act(this.api.delete<any>('/admin/telegram-alerts/institute-channels/' + c.institution_id), r => {
      delete this.chans[c.institution_id];
      this.s.set({ ...this.s(), institute_channels: r.data.institute_channels });
    });
  }

  disconnect() {
    if (!confirm('Disconnect Telegram? The bot token is deleted and the daily alert and weekly report are switched off.')) return;
    this.act(this.api.post<any>('/admin/telegram-alerts/disconnect', {}), () => this.load(true));
  }

  /** After a post, show what was stored in the outbox in the preview. */
  private showNewest() {
    this.api.get<any>('/admin/telegram-alerts').subscribe({
      next: r => { this.s.set(r.data); const h = (r.data.history || [])[0]; if (h) this.picked.set(h); }
    });
  }

  private act(o: any, after?: (r: any) => void) {
    this.busy.set(true); this.error.set(''); this.msg.set('');
    o.subscribe({
      next: (r: any) => { this.busy.set(false); this.msg.set(r.message || 'Done.'); after?.(r); },
      error: (e: any) => { this.busy.set(false); this.error.set(e?.error?.message || 'Not done.'); this.load(); }
    });
  }

  typeLabel(t: string) { return ({ TELEGRAM_TEST: 'Test', TELEGRAM_DAILY: 'Daily', TELEGRAM_WEEKLY: 'Weekly', QS_STRATEGY: 'Strategy' } as any)[t] || t; }
  statusWord(s: string) { return ({ SENT: '✓ sent', FAILED: '✕ failed', RETRYING: '↻ retrying', SENDING: '… sending' } as any)[s] || s; }
  statusClass(s: string) { return 'st ' + (({ SENT: 'sent', FAILED: 'failed', RETRYING: 'retrying' } as any)[s] || ''); }
  firstLines(m: string) { return (m || '').split('\n').filter(x => x.trim()).slice(1, 3).join(' · '); }
}
