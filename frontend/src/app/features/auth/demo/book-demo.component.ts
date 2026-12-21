import { Component, OnDestroy, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../../core/services/api.service';
import { EMAIL_RE, cleanMobile, deviceId, errText, mobileOk } from '../signup-shared';

interface Day { date: string; label: string; slots: { at: string; label: string }[]; }

/**
 * Book a demo from the sign-in page: details, a free slot (next 14 days, Monday to Saturday, India
 * time), a code to the email or mobile, then a reference and a calendar file. Manage booking moves or
 * cancels it with the reference and a new code.
 */
@Component({
  selector: 'app-book-demo',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    .tab{flex:1;padding:8px;border-radius:8px;border:1px solid var(--border-strong);font-size:14px}
    .tab.on{border-color:var(--primary);background:var(--primary-soft);font-weight:600}
    .opt{position:relative;display:block;border:1px solid var(--border-strong);border-radius:8px;padding:8px 10px;cursor:pointer;text-align:center;font-size:13px;background:var(--surface-raised)}
    .opt.on{border-color:var(--primary);background:var(--primary-soft);font-weight:600}
    .opt:focus-within{outline:2px solid var(--primary);outline-offset:2px}
    .ferr{color:var(--danger,var(--tx-f87171, #f87171));font-size:12px;margin-top:4px}
    fieldset{min-width:0;max-width:100%}   /* a fieldset otherwise grows to its widest child and the day strip spills out */
    .days{display:flex;gap:6px;overflow-x:auto;padding-bottom:4px;max-width:100%}
    .days .opt{min-width:84px;flex:0 0 auto}
    .demo-note{border:1px dashed var(--warning,var(--bd-f59e0b, #f59e0b));border-radius:8px;padding:8px 10px;font-size:12px}
  `],
  template: `
<div class="min-h-screen flex items-center justify-center px-4 py-10">
  <div class="w-full max-w-lg">
    <div class="text-center mb-6">
      <h1 class="text-3xl font-bold text-gold">TradeRakshak™</h1>
      <p class="text-slate-400 text-sm mt-1">Book a demo</p>
    </div>

    <div class="auth-card p-6 sm:p-8">
      <div class="flex gap-2 mb-5" role="tablist" aria-label="Demo">
        <button type="button" role="tab" class="tab" [class.on]="tab() === 'book'" [attr.aria-selected]="tab() === 'book'" (click)="switchTab('book')">Book a demo</button>
        <button type="button" role="tab" class="tab" [class.on]="tab() === 'manage'" [attr.aria-selected]="tab() === 'manage'" (click)="switchTab('manage')">Manage booking</button>
      </div>

      @if (error()) { <div role="alert" class="bg-red-900/40 border border-red-700 text-red-300 rounded-lg px-4 py-3 mb-4 text-sm">⚠ {{ error() }}</div> }
      @if (info()) { <div role="status" class="bg-blue-900/30 border border-blue-700 text-blue-200 rounded-lg px-4 py-3 mb-4 text-sm">ℹ {{ info() }}</div> }
      @if (demoCode()) {
        <div class="demo-note mb-4" role="note"><strong>◆ Demo OTP (demo mode only — removed in production):</strong> {{ demoCode() }}. Also in the Outbox.</div>
      }

      <!-- ── Book ── -->
      @if (tab() === 'book') {
        @if (step() === 'form') {
          <form (ngSubmit)="start()" novalidate class="space-y-4">
            <div>
              <label for="d-name" class="block text-sm text-slate-400 mb-1">Name <span aria-hidden="true">*</span></label>
              <input id="d-name" name="name" class="input auth-input" [(ngModel)]="f.name" (blur)="check('name')" autocomplete="name" maxlength="100"
                     [attr.aria-invalid]="!!errs['name']" [attr.aria-describedby]="errs['name'] ? 'de-name' : null">
              @if (errs['name']) { <p id="de-name" class="ferr">⚠ {{ errs['name'] }}</p> }
            </div>
            <div class="grid sm:grid-cols-2 gap-4">
              <div>
                <label for="d-email" class="block text-sm text-slate-400 mb-1">Email <span aria-hidden="true">*</span></label>
                <input id="d-email" name="email" type="email" class="input auth-input" [(ngModel)]="f.email" (blur)="check('email')" autocomplete="email"
                       autocapitalize="none" [attr.aria-invalid]="!!errs['email']" [attr.aria-describedby]="errs['email'] ? 'de-email' : null">
                @if (errs['email']) { <p id="de-email" class="ferr">⚠ {{ errs['email'] }}</p> }
              </div>
              <div>
                <label for="d-mobile" class="block text-sm text-slate-400 mb-1">Mobile (10 digits) <span aria-hidden="true">*</span></label>
                <input id="d-mobile" name="mobile" type="tel" inputmode="numeric" maxlength="14" class="input auth-input" [(ngModel)]="f.mobile" (blur)="check('mobile')"
                       autocomplete="tel-national" [attr.aria-invalid]="!!errs['mobile']" [attr.aria-describedby]="errs['mobile'] ? 'de-mobile' : null">
                @if (errs['mobile']) { <p id="de-mobile" class="ferr">⚠ {{ errs['mobile'] }}</p> }
              </div>
            </div>
            <fieldset>
              <legend class="block text-sm text-slate-400 mb-1">Preferred mode <span aria-hidden="true">*</span></legend>
              <div class="grid grid-cols-2 gap-2">
                @for (m of modes; track m.key) {
                  <label class="opt" [class.on]="f.mode === m.key"><input type="radio" name="mode" class="sr-only" [value]="m.key" [(ngModel)]="f.mode">{{ f.mode === m.key ? '● ' : '○ ' }}{{ m.label }}</label>
                }
              </div>
              @if (errs['mode']) { <p class="ferr">⚠ {{ errs['mode'] }}</p> }
            </fieldset>
            <ng-container *ngTemplateOutlet="slotPicker"></ng-container>
            <fieldset>
              <legend class="block text-sm text-slate-400 mb-1">Send the code to</legend>
              <div class="grid grid-cols-2 gap-2">
                <label class="opt" [class.on]="f.channel === 'EMAIL'"><input type="radio" name="channel" class="sr-only" value="EMAIL" [(ngModel)]="f.channel">{{ f.channel === 'EMAIL' ? '● ' : '○ ' }}Email</label>
                <label class="opt" [class.on]="f.channel === 'SMS'"><input type="radio" name="channel" class="sr-only" value="SMS" [(ngModel)]="f.channel">{{ f.channel === 'SMS' ? '● ' : '○ ' }}Mobile</label>
              </div>
            </fieldset>
            <ng-container *ngTemplateOutlet="botCheck"></ng-container>
            <button type="submit" class="btn-primary w-full py-2.5" [disabled]="loading()">@if (loading()) { Sending code… } @else { Send code }</button>
          </form>
        }
        @if (step() === 'code') {
          <ng-container *ngTemplateOutlet="codeForm; context: { action: 'confirm', label: 'Confirm booking' }"></ng-container>
        }
        @if (step() === 'done' && booking(); as b) {
          <ng-container *ngTemplateOutlet="bookingView; context: { b: b, title: '✔ Your demo is booked' }"></ng-container>
          <a routerLink="/login" class="btn-secondary w-full mt-3 inline-block text-center">Back to sign in</a>
        }
      }

      <!-- ── Manage ── -->
      @if (tab() === 'manage') {
        @if (step() === 'form') {
          <form (ngSubmit)="manageStart()" novalidate class="space-y-4">
            <div>
              <label for="m-ref" class="block text-sm text-slate-400 mb-1">Booking reference</label>
              <input id="m-ref" name="ref" class="input auth-input uppercase" [(ngModel)]="m.ref" placeholder="DEMO-123456" autocomplete="off">
            </div>
            <div>
              <label for="m-contact" class="block text-sm text-slate-400 mb-1">Email or mobile you booked with</label>
              <input id="m-contact" name="contact" class="input auth-input" [(ngModel)]="m.contact" autocapitalize="none" autocomplete="email">
            </div>
            <ng-container *ngTemplateOutlet="botCheck"></ng-container>
            <button type="submit" class="btn-primary w-full py-2.5" [disabled]="loading() || !m.ref.trim() || !m.contact.trim()">Send code</button>
          </form>
        }
        @if (step() === 'code') {
          <ng-container *ngTemplateOutlet="codeForm; context: { action: 'manage', label: 'Open booking' }"></ng-container>
        }
        @if (step() === 'done' && booking(); as b) {
          <ng-container *ngTemplateOutlet="bookingView; context: { b: b, title: 'Your booking' }"></ng-container>
          @if (b.status === 'REQUESTED' || b.status === 'CONFIRMED') {
            <h3 class="text-sm font-semibold text-white mt-5 mb-2">Move to another time</h3>
            <ng-container *ngTemplateOutlet="slotPicker"></ng-container>
            <div class="flex flex-col sm:flex-row gap-3 mt-4">
              <button type="button" class="btn-primary flex-1" [disabled]="loading() || !f.slot" (click)="reschedule()">Move booking</button>
              <button type="button" class="btn-secondary flex-1" [disabled]="loading()" (click)="cancel()">✕ Cancel booking</button>
            </div>
          }
        }
      }

      <!-- ── Pieces ── -->
      <ng-template #slotPicker>
        <fieldset>
          <legend class="block text-sm text-slate-400 mb-1">Day and time (India time) <span aria-hidden="true">*</span></legend>
          @if (!days().length) {
            <p class="text-sm text-slate-400">No free times in the next 14 days. Please check again later.</p>
          } @else {
            <div class="days" role="radiogroup" aria-label="Day">
              @for (d of days(); track d.date) {
                <label class="opt" [class.on]="day() === d.date"><input type="radio" name="day" class="sr-only" [value]="d.date" [checked]="day() === d.date" (change)="pickDay(d.date)">{{ d.label }}</label>
              }
            </div>
            @if (slotsOfDay().length) {
              <div class="grid grid-cols-2 sm:grid-cols-4 gap-2 mt-2" role="radiogroup" aria-label="Time">
                @for (s of slotsOfDay(); track s.at) {
                  <label class="opt" [class.on]="f.slot === s.at"><input type="radio" name="slot" class="sr-only" [value]="s.at" [(ngModel)]="f.slot">{{ f.slot === s.at ? '● ' : '' }}{{ s.label }}</label>
                }
              </div>
            }
          }
          @if (errs['slot']) { <p class="ferr">⚠ {{ errs['slot'] }}</p> }
        </fieldset>
      </ng-template>

      <ng-template #botCheck>
        <div>
          <label for="d-bot" class="block text-sm text-slate-400 mb-1">Check: {{ challenge()?.question || '…' }} <span aria-hidden="true">*</span></label>
          <input id="d-bot" name="bot" class="input auth-input" inputmode="numeric" maxlength="3" autocomplete="off" [(ngModel)]="answer">
          <input type="text" name="website" [(ngModel)]="website" tabindex="-1" autocomplete="off" aria-hidden="true" class="hidden">
        </div>
      </ng-template>

      <ng-template #codeForm let-action="action" let-label="label">
        <form (ngSubmit)="action === 'confirm' ? confirm() : manageVerify()" novalidate>
          <p class="text-sm text-slate-400 mb-3">Enter the 6-digit code sent to {{ sentTo() }}. It is valid for 10 minutes.</p>
          <label for="d-otp" class="block text-sm text-slate-400 mb-1">Code</label>
          <input id="d-otp" name="otp" class="input auth-input tracking-[.3em]" inputmode="numeric" maxlength="6" autocomplete="one-time-code" [(ngModel)]="code">
          <button type="submit" class="btn-primary w-full py-2.5 mt-3" [disabled]="loading() || code.length !== 6">{{ label }}</button>
          <div class="flex justify-between mt-3 text-xs">
            <button type="button" class="text-blue-400 underline disabled:no-underline disabled:text-slate-500" [disabled]="wait() > 0 || loading()" (click)="resend()">
              {{ wait() > 0 ? 'Send a new code in ' + wait() + ' s' : 'Send a new code' }}</button>
            <button type="button" class="text-slate-400 underline" (click)="reset()">Start again</button>
          </div>
        </form>
      </ng-template>

      <ng-template #bookingView let-b="b" let-title="title">
        <h2 class="text-xl font-semibold text-white mb-3">{{ title }}</h2>
        <dl class="text-sm grid grid-cols-[auto_1fr] gap-x-4 gap-y-1">
          <dt class="text-slate-400">Reference</dt><dd class="text-gold font-semibold">{{ b.reference }}</dd>
          <dt class="text-slate-400">When</dt><dd>{{ b.slotLabel }}</dd>
          <dt class="text-slate-400">Mode</dt><dd>{{ b.mode === 'IN_PERSON' ? 'In person' : 'Online' }}</dd>
          <dt class="text-slate-400">Status</dt><dd>{{ statusText(b.status) }}</dd>
        </dl>
        @if (b.ics) {
          <p class="text-xs text-slate-400 mt-3">We sent the details to {{ b.email }} and {{ b.mobile }}. A reminder goes one day and one hour before.</p>
          <button type="button" class="btn-secondary w-full mt-3" (click)="downloadIcs(b)">⤓ Add to calendar (.ics)</button>
        }
      </ng-template>

      <div class="mt-6 pt-4 border-t border-slate-800 text-xs text-slate-500 space-y-2">
        <p><strong>Why we ask:</strong> your name, email and mobile are used only to confirm the demo, send you its details and reminders, and contact you about it. Nothing else is collected.</p>
        <p>TradeRakshak is for education only. It does not give buy or sell advice.</p>
        <p class="text-center text-sm"><a routerLink="/login" class="text-blue-400 hover:underline">Back to sign in</a></p>
      </div>
    </div>
  </div>
</div>
  `
})
export class BookDemoComponent implements OnDestroy {
  readonly modes = [{ key: 'ONLINE', label: 'Online' }, { key: 'IN_PERSON', label: 'In person' }];
  f = { name: '', email: '', mobile: '', mode: 'ONLINE', slot: '', channel: 'EMAIL' };
  m = { ref: '', contact: '' };
  errs: Record<string, string> = {};
  answer = '';
  website = '';
  code = '';

  tab = signal<'book' | 'manage'>('book');
  step = signal<'form' | 'code' | 'done'>('form');
  loading = signal(false);
  error = signal('');
  info = signal('');
  days = signal<Day[]>([]);
  day = signal('');
  challenge = signal<{ question: string; token: string } | null>(null);
  demoCode = signal('');
  sentTo = signal('');
  wait = signal(0);
  booking = signal<any>(null);

  private token = '';
  private timer: any;

  constructor(private api: ApiService) {
    this.loadSlots();
    this.newChallenge();
    this.timer = setInterval(() => { if (this.wait() > 0) this.wait.set(this.wait() - 1); }, 1000);
  }

  ngOnDestroy() { clearInterval(this.timer); }

  statusText(s: string) {
    return ({ REQUESTED: '◆ Requested', CONFIRMED: '✔ Confirmed', COMPLETED: '✔ Completed', NO_SHOW: '○ No-show', CANCELLED: '✕ Cancelled' } as any)[s] || s;
  }

  slotsOfDay() { return this.days().find(d => d.date === this.day())?.slots || []; }
  pickDay(d: string) { this.day.set(d); this.f.slot = ''; }

  loadSlots(list?: Day[]) {
    const apply = (l: Day[]) => {
      this.days.set(l || []);
      if (!l?.some(d => d.date === this.day())) this.day.set(l?.[0]?.date || '');
      if (!l?.some(d => d.slots.some(s => s.at === this.f.slot))) this.f.slot = '';
    };
    if (list) { apply(list); return; }
    this.api.get<any>('/auth/demo/slots').subscribe({ next: r => apply(r.data), error: () => {} });
  }

  newChallenge() {
    this.answer = '';
    this.api.get<any>('/auth/challenge').subscribe({ next: r => this.challenge.set(r.data), error: () => {} });
  }

  switchTab(t: 'book' | 'manage') { this.tab.set(t); this.reset(); }

  reset() {
    this.step.set('form'); this.error.set(''); this.info.set(''); this.demoCode.set(''); this.code = ''; this.token = '';
    this.booking.set(null); this.errs = {}; this.f.slot = '';
    this.newChallenge(); this.loadSlots();
  }

  check(field: string): boolean {
    let msg = '';
    if (field === 'name' && !this.f.name.trim()) msg = 'Enter your name.';
    if (field === 'email' && !EMAIL_RE.test(this.f.email.trim())) msg = 'Enter a valid email address.';
    if (field === 'mobile' && !mobileOk(this.f.mobile)) msg = 'Enter a valid 10-digit Indian mobile number.';
    if (field === 'slot' && !this.f.slot) msg = 'Choose a time.';
    if (field === 'mode' && !this.f.mode) msg = 'Choose Online or In person.';
    this.errs = { ...this.errs, [field]: msg };
    if (!msg) delete this.errs[field];
    return !msg;
  }

  private failed(e: any) {
    this.loading.set(false);
    if (e.error?.fieldErrors) this.errs = { ...e.error.fieldErrors };
    this.error.set(errText(e));
    const code = e.error?.error || '';
    if (code === 'DEMO-TAKEN' || e.error?.fieldErrors?.slot) this.loadSlots();
    if (code === 'OTP-TOO_MANY' || code === 'DEMO-RESTART') { const msg = errText(e); this.reset(); this.error.set(msg); }
    else if (this.step() === 'form') this.newChallenge();
  }

  private codeSent(d: any) {
    this.token = d.token || this.token;
    this.sentTo.set(d.sentTo || 'your contact');
    this.demoCode.set(d.demoCode || '');
    this.wait.set(d.resendAfter || 30);
    this.code = '';
    this.loading.set(false);
    this.step.set('code');
    if (d.message) this.info.set(d.message);
  }

  start() {
    const ok = ['name', 'email', 'mobile', 'mode', 'slot'].map(k => this.check(k)).every(Boolean);
    if (!ok) { this.error.set('Please correct the marked fields.'); return; }
    if (!this.answer.trim()) { this.error.set('Please answer the check question.'); return; }
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/demo/start', {
      name: this.f.name.trim(), email: this.f.email.trim(), mobile: cleanMobile(this.f.mobile), mode: this.f.mode, slot: this.f.slot,
      channel: this.f.channel, deviceId: deviceId(), challengeToken: this.challenge()?.token, challengeAnswer: this.answer.trim(), website: this.website,
    }).subscribe({ next: r => this.codeSent(r.data), error: e => this.failed(e) });
  }

  resend() {
    this.loading.set(true);
    this.api.post<any>('/auth/demo/resend', { token: this.token }).subscribe({ next: r => this.codeSent(r.data), error: e => this.failed(e) });
  }

  confirm() {
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/demo/confirm', { token: this.token, code: this.code }).subscribe({
      next: r => { this.loading.set(false); this.info.set(''); this.demoCode.set(''); this.booking.set(r.data); this.step.set('done'); },
      error: e => this.failed(e),
    });
  }

  manageStart() {
    if (!this.answer.trim()) { this.error.set('Please answer the check question.'); return; }
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/demo/manage/start', {
      ref: this.m.ref.trim(), contact: this.m.contact.trim(), challengeToken: this.challenge()?.token, challengeAnswer: this.answer.trim(), website: this.website,
    }).subscribe({ next: r => this.codeSent(r.data), error: e => this.failed(e) });
  }

  manageVerify() {
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/demo/manage/verify', { token: this.token, code: this.code }).subscribe({
      next: r => { this.loading.set(false); this.info.set(''); this.demoCode.set(''); this.booking.set(r.data); this.loadSlots(r.data.slots); this.step.set('done'); },
      error: e => this.failed(e),
    });
  }

  reschedule() {
    if (!this.check('slot')) return;
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/demo/manage/reschedule', { token: this.token, slot: this.f.slot }).subscribe({
      next: r => { this.loading.set(false); this.booking.set(r.data); this.info.set('Your demo has moved. We have sent the new time.'); this.loadSlots(); },
      error: e => this.failed(e),
    });
  }

  cancel() {
    if (!confirm('Cancel this demo booking?')) return;
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/demo/manage/cancel', { token: this.token }).subscribe({
      next: r => { this.loading.set(false); this.booking.set(r.data); this.info.set('Your demo is cancelled.'); },
      error: e => this.failed(e),
    });
  }

  downloadIcs(b: any) {
    const url = URL.createObjectURL(new Blob([b.ics], { type: 'text/calendar;charset=utf-8' }));
    const a = document.createElement('a');
    a.href = url; a.download = `${b.reference}.ics`;
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
