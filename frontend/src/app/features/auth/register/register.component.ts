import { Component, OnDestroy, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService } from '../../../core/services/api.service';
import { EMAIL_RE, cleanMobile, deviceId, errText, mobileOk, passwordProblem, strength } from '../signup-shared';

type Step = 'kind' | 'details' | 'verify' | 'password' | 'done';

/**
 * Registration from the sign-in page, Retail and Distributor only: name, email, mobile and two ticked
 * boxes; a code to the email and one to the mobile; then a password. The server decides everything
 * again; the checks here only say early what is wrong.
 */
@Component({
  selector: 'app-register',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    .kind{display:block;border:1px solid var(--border-strong);border-radius:10px;padding:12px 14px;background:var(--surface-raised);cursor:pointer}
    .kind.on{border-color:var(--primary);background:var(--primary-soft)}
    .kind:focus-within{outline:2px solid var(--primary);outline-offset:2px}
    .ferr{color:var(--danger,var(--tx-f87171, #f87171));font-size:12px;margin-top:4px}
    .bar{height:6px;border-radius:4px;background:var(--border-strong);overflow:hidden}
    .bar>span{display:block;height:100%;transition:width .2s}
    .demo-note{border:1px dashed var(--warning,var(--bd-f59e0b, #f59e0b));border-radius:8px;padding:8px 10px;font-size:12px}
    .steps{display:flex;gap:6px;margin-bottom:18px}
    .steps span{flex:1;height:4px;border-radius:3px;background:var(--border-strong)}
    .steps span.on{background:var(--primary)}
  `],
  template: `
<div class="min-h-screen flex items-center justify-center px-4 py-10">
  <div class="w-full max-w-md">
    <div class="text-center mb-6">
      <div class="flex justify-center mb-4"><span class="brand-mark !w-10 !h-10 !rounded-xl" aria-hidden="true">
          <svg viewBox="0 0 24 24" class="w-[22px] h-[22px]">
            <path d="M12 2.5l7.5 2.8v5.6c0 4.7-3.2 8.8-7.5 10.3-4.3-1.5-7.5-5.6-7.5-10.3V5.3z" fill="rgba(7,11,21,.22)" stroke="#1a1204" stroke-width="1.6" stroke-linejoin="round"/>
            <path d="M8 13.6l2.7-2.7 1.9 1.9 3.5-4" fill="none" stroke="#1a1204" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
        </span></div>
      <h1 class="text-3xl font-bold text-gold">TradeRakshak™</h1>
      <p class="text-slate-400 text-sm mt-1">Create your account</p>
    </div>

    <div class="auth-card p-6 sm:p-8">
      <div class="steps" aria-hidden="true">
        @for (s of stepList; track s; let i = $index) { <span [class.on]="i <= stepIndex()"></span> }
      </div>
      <p class="sr-only" aria-live="polite">Step {{ stepIndex() + 1 }} of {{ stepList.length }}</p>

      @if (error()) {
        <div role="alert" class="bg-red-900/40 border border-red-700 text-red-300 rounded-lg px-4 py-3 mb-4 text-sm">⚠ {{ error() }}</div>
      }
      @if (info()) {
        <div role="status" class="bg-blue-900/30 border border-blue-700 text-blue-200 rounded-lg px-4 py-3 mb-4 text-sm">ℹ {{ info() }}</div>
      }

      @if (open() === false) {
        <div class="rounded-lg border border-slate-700 px-4 py-3 text-sm text-slate-300">
          New registrations are closed. You can still <a routerLink="/book-demo" class="text-blue-400 underline">book a demo</a>.
        </div>
      } @else if (open()) {

      @switch (step()) {
        @case ('kind') {
          <h2 class="text-xl font-semibold text-white mb-4">I am a</h2>
          <fieldset>
            <legend class="sr-only">Choose who you are</legend>
            <div class="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <label class="kind" [class.on]="f.kind === 'RETAIL'">
                <input type="radio" name="kind" class="sr-only" value="RETAIL" [(ngModel)]="f.kind">
                <span class="block font-semibold text-[color:var(--text)]">{{ f.kind === 'RETAIL' ? '● ' : '○ ' }}Retail</span>
                <span class="block text-xs text-slate-400 mt-1">An individual learning on my own</span>
              </label>
              <label class="kind" [class.on]="f.kind === 'DISTRIBUTOR'">
                <input type="radio" name="kind" class="sr-only" value="DISTRIBUTOR" [(ngModel)]="f.kind">
                <span class="block font-semibold text-[color:var(--text)]">{{ f.kind === 'DISTRIBUTOR' ? '● ' : '○ ' }}Distributor</span>
                <span class="block text-xs text-slate-400 mt-1">I want to refer TradeRakshak (needs approval)</span>
              </label>
            </div>
          </fieldset>
          <p class="text-xs text-slate-400 mt-3">Training institutes join through an enquiry: please <a routerLink="/book-demo" class="text-blue-400 underline">book a demo</a>.</p>
          <button type="button" class="btn-primary w-full py-2.5 mt-5" [disabled]="!f.kind" (click)="go('details')">Next</button>
        }

        @case ('details') {
          <h2 class="text-xl font-semibold text-white mb-4">Your details <span class="text-sm text-slate-400 font-normal">({{ f.kind === 'RETAIL' ? 'Retail' : 'Distributor' }})</span></h2>
          <form (ngSubmit)="start()" novalidate class="space-y-4">
            <div>
              <label for="r-name" class="block text-sm text-slate-400 mb-1">Full name <span aria-hidden="true">*</span></label>
              <input id="r-name" name="name" class="input auth-input" [(ngModel)]="f.name" (blur)="check('name')" autocomplete="name" maxlength="100"
                     required [attr.aria-invalid]="!!errs['name']" [attr.aria-describedby]="errs['name'] ? 'e-name' : null">
              @if (errs['name']) { <p id="e-name" class="ferr">⚠ {{ errs['name'] }}</p> }
            </div>
            <div>
              <label for="r-email" class="block text-sm text-slate-400 mb-1">Email <span aria-hidden="true">*</span></label>
              <input id="r-email" name="email" type="email" class="input auth-input" [(ngModel)]="f.email" (blur)="check('email')" autocomplete="email"
                     autocapitalize="none" spellcheck="false" required [attr.aria-invalid]="!!errs['email']" [attr.aria-describedby]="errs['email'] ? 'e-email' : null">
              @if (errs['email']) { <p id="e-email" class="ferr">⚠ {{ errs['email'] }}</p> }
            </div>
            <div>
              <label for="r-mobile" class="block text-sm text-slate-400 mb-1">Mobile (10 digits, India) <span aria-hidden="true">*</span></label>
              <input id="r-mobile" name="mobile" type="tel" inputmode="numeric" class="input auth-input" [(ngModel)]="f.mobile" (blur)="check('mobile')"
                     autocomplete="tel-national" maxlength="14" placeholder="98xxxxxx10" required
                     [attr.aria-invalid]="!!errs['mobile']" [attr.aria-describedby]="errs['mobile'] ? 'e-mobile' : null">
              @if (errs['mobile']) { <p id="e-mobile" class="ferr">⚠ {{ errs['mobile'] }}</p> }
            </div>
            <div>
              <label class="flex items-start gap-3 cursor-pointer">
                <input type="checkbox" name="adult" class="mt-0.5 accent-gold" [(ngModel)]="f.adult" (change)="check('adult')"
                       [attr.aria-invalid]="!!errs['adult']" [attr.aria-describedby]="errs['adult'] ? 'e-adult' : null" aria-labelledby="l-adult">
                <span id="l-adult" class="text-sm text-slate-300">I declare that I am 18 years of age or older.</span>
              </label>
              @if (errs['adult']) { <p id="e-adult" class="ferr">⚠ {{ errs['adult'] }}</p> }
            </div>
            <div>
              <label class="flex items-start gap-3 cursor-pointer">
                <input type="checkbox" name="terms" class="mt-0.5 accent-gold" [(ngModel)]="f.terms" (change)="check('terms')"
                       [attr.aria-invalid]="!!errs['terms']" [attr.aria-describedby]="errs['terms'] ? 'e-terms' : null" aria-labelledby="l-terms">
                <span id="l-terms" class="text-sm text-slate-300">I accept the
                  <button type="button" class="text-blue-400 underline" (click)="showTerms.set(!showTerms())" [attr.aria-expanded]="showTerms()">terms</button>
                  and the
                  <button type="button" class="text-blue-400 underline" (click)="showTerms.set(!showTerms())" [attr.aria-expanded]="showTerms()">privacy notice</button>.</span>
              </label>
              @if (errs['terms']) { <p id="e-terms" class="ferr">⚠ {{ errs['terms'] }}</p> }
              @if (showTerms()) {
                <div class="mt-2 rounded-lg border border-slate-700 p-3 text-xs text-slate-400 space-y-2" role="region" aria-label="Terms and privacy notice">
                  <p><strong>Terms.</strong> TradeRakshak is a technology and education platform. It is not a SEBI-registered investment adviser or research analyst
                    and gives no advice on what to trade. You are responsible for your own decisions. One account per person; keep your password private.</p>
                  <p><strong>Privacy.</strong> We ask for your name, email and mobile only: to verify that they are yours, to create your account, to let you sign in,
                    and to send you account and service messages. We do not sell them. You can ask us to correct or delete them.</p>
                </div>
              }
            </div>

            <div>
              <label for="r-bot" class="block text-sm text-slate-400 mb-1">Check: {{ challenge()?.question || '…' }} <span aria-hidden="true">*</span></label>
              <input id="r-bot" name="bot" class="input auth-input" inputmode="numeric" [(ngModel)]="f.challengeAnswer" required maxlength="3" autocomplete="off">
              <!-- Left empty by people; filled by some robots. -->
              <input type="text" name="website" [(ngModel)]="f.website" tabindex="-1" autocomplete="off" aria-hidden="true" class="hidden">
            </div>

            <div class="flex gap-3">
              <button type="button" class="btn-secondary flex-1" (click)="go('kind')">Back</button>
              <button type="submit" class="btn-primary flex-[2] py-2.5" [disabled]="loading()">@if (loading()) { Sending codes… } @else { Send codes }</button>
            </div>
          </form>
        }

        @case ('verify') {
          <h2 class="text-xl font-semibold text-white mb-2">Verify your email and mobile</h2>
          <p class="text-sm text-slate-400 mb-4">Enter the 6-digit code sent to {{ sent()?.email }} and the one sent to {{ sent()?.mobile }}. Codes are valid for 10 minutes.</p>
          @if (demoCodes(); as d) {
            <div class="demo-note mb-4" role="note">
              <strong>◆ Demo OTP (demo mode only — removed in production):</strong>
              email {{ d.email || '—' }} · mobile {{ d.mobile || '—' }}. Also in the Outbox.
            </div>
          }
          @for (c of channels; track c.key) {
            <form (ngSubmit)="verify(c.key)" class="mb-4" novalidate>
              <label [for]="'otp-' + c.key" class="block text-sm text-slate-400 mb-1">{{ c.label }} code</label>
              @if (verified()[c.key]) {
                <p class="text-sm text-green-400">✔ {{ c.label }} verified</p>
              } @else {
                <div class="flex gap-2">
                  <input [id]="'otp-' + c.key" [name]="'otp-' + c.key" class="input auth-input flex-1 tracking-[.3em]" inputmode="numeric" maxlength="6"
                         autocomplete="one-time-code" [(ngModel)]="codes[c.key]" [attr.aria-describedby]="codeErr()[c.key] ? 'ce-' + c.key : null">
                  <button type="submit" class="btn-primary px-4" [disabled]="loading() || (codes[c.key] || '').length !== 6">Verify</button>
                </div>
                @if (codeErr()[c.key]) { <p [id]="'ce-' + c.key" class="ferr">⚠ {{ codeErr()[c.key] }}</p> }
                <button type="button" class="text-xs text-blue-400 underline mt-1 disabled:no-underline disabled:text-slate-500"
                        [disabled]="wait()[c.key] > 0 || loading()" (click)="resend(c.key)">
                  {{ wait()[c.key] > 0 ? 'Send a new code in ' + wait()[c.key] + ' s' : 'Send a new code' }}
                </button>
              }
            </form>
          }
          <button type="button" class="btn-secondary w-full text-sm" (click)="restart()">Start again</button>
        }

        @case ('password') {
          <h2 class="text-xl font-semibold text-white mb-2">Set your password</h2>
          <p class="text-sm text-slate-300 mb-4">Your user ID is <strong class="text-gold">{{ userCode() }}</strong>. You will sign in with this ID, your email or your mobile, and this password.</p>
          <form (ngSubmit)="complete()" novalidate class="space-y-3">
            <div>
              <label for="r-pass" class="block text-sm text-slate-400 mb-1">Password</label>
              <div class="flex gap-2">
                <input id="r-pass" name="password" [type]="showPass() ? 'text' : 'password'" class="input auth-input flex-1" [(ngModel)]="password"
                       autocomplete="new-password" maxlength="128" aria-describedby="pass-rules pass-strength">
                <button type="button" class="btn-secondary px-3 text-sm" (click)="showPass.set(!showPass())" [attr.aria-pressed]="showPass()">{{ showPass() ? 'Hide' : 'Show' }}</button>
              </div>
              <div class="bar mt-2" aria-hidden="true"><span [style.width.%]="strengthOf().score * 25" [style.background]="barColour()"></span></div>
              <p id="pass-strength" class="text-xs mt-1" aria-live="polite">Strength: {{ strengthOf().word }}</p>
              <p id="pass-rules" class="text-xs text-slate-400">At least 8 characters, with an upper-case letter, a lower-case letter and a number.</p>
              @if (errs['password']) { <p class="ferr">⚠ {{ errs['password'] }}</p> }
            </div>
            <div>
              <label for="r-pass2" class="block text-sm text-slate-400 mb-1">Type it again</label>
              <input id="r-pass2" name="password2" [type]="showPass() ? 'text' : 'password'" class="input auth-input" [(ngModel)]="password2" autocomplete="new-password">
            </div>
            <button type="submit" class="btn-primary w-full py-2.5" [disabled]="loading()">@if (loading()) { Saving… } @else { Create account }</button>
          </form>
        }

        @case ('done') {
          @if (result()?.status === 'PENDING') {
            <h2 class="text-xl font-semibold text-white mb-2">◆ Application received</h2>
            <p class="text-sm text-slate-300">Your application is received. Reference: <strong class="text-gold">{{ result()?.reference }}</strong>.</p>
            <p class="text-sm text-slate-400 mt-2">Our team will review it. We will tell you by email and SMS. Your user ID will be <strong>{{ result()?.userCode }}</strong>.</p>
            <a routerLink="/login" class="btn-secondary w-full mt-5 inline-block text-center">Back to sign in</a>
          } @else {
            <h2 class="text-xl font-semibold text-white mb-2">✔ Your account is ready</h2>
            <p class="text-sm text-slate-300">Your user ID is <strong class="text-gold text-lg">{{ result()?.userCode }}</strong>. We have also sent it by email and SMS.</p>
            <a routerLink="/login" class="btn-primary w-full mt-5 inline-block text-center py-2.5">Sign in</a>
          }
        }
      }
      }

      <div class="mt-6 pt-4 border-t border-slate-800 text-xs text-slate-500 space-y-2">
        <p><strong>Why we ask:</strong> your email and mobile are used only to verify they are yours, to let you sign in and to send account messages. Nothing else is collected.</p>
        <p>TradeRakshak is for education only. It does not give buy or sell advice.</p>
        <p class="text-center text-sm">Already registered? <a routerLink="/login" class="text-blue-400 hover:underline">Sign in</a></p>
      </div>
    </div>
  </div>
</div>
  `
})
export class RegisterComponent implements OnDestroy {
  readonly stepList: Step[] = ['kind', 'details', 'verify', 'password', 'done'];
  readonly channels = [{ key: 'EMAIL', label: 'Email' }, { key: 'SMS', label: 'Mobile' }] as const;

  f = { kind: '', name: '', email: '', mobile: '', adult: false, terms: false, challengeAnswer: '', website: '' };
  errs: Record<string, string> = {};
  codes: Record<string, string> = { EMAIL: '', SMS: '' };
  password = '';
  password2 = '';

  open = signal<boolean | null>(null);
  step = signal<Step>('kind');
  loading = signal(false);
  error = signal('');
  info = signal('');
  showTerms = signal(false);
  showPass = signal(false);
  challenge = signal<{ question: string; token: string } | null>(null);
  sent = signal<{ email: string; mobile: string } | null>(null);
  demoCodes = signal<{ email?: string; mobile?: string } | null>(null);
  verified = signal<Record<string, boolean>>({ EMAIL: false, SMS: false });
  codeErr = signal<Record<string, string>>({});
  wait = signal<Record<string, number>>({ EMAIL: 0, SMS: 0 });
  userCode = signal('');
  result = signal<any>(null);

  private token = '';
  private ref = '';
  private timer: any;

  constructor(private api: ApiService, private router: Router, route: ActivatedRoute) {
    this.api.get<any>('/auth/signup/options').subscribe({
      next: r => { this.open.set(!!r.data?.open); if (r.data?.open) this.newChallenge(); },
      error: () => this.open.set(false),
    });
    const ref = route.snapshot.queryParamMap.get('ref');
    if (ref && /^[A-Za-z0-9]{4,20}$/.test(ref)) this.ref = ref.toUpperCase();
    this.timer = setInterval(() => {
      const w = { ...this.wait() };
      let changed = false;
      for (const k of Object.keys(w)) if (w[k] > 0) { w[k]--; changed = true; }
      if (changed) this.wait.set(w);
    }, 1000);
  }

  ngOnDestroy() { clearInterval(this.timer); }

  stepIndex() { return this.stepList.indexOf(this.step()); }
  strengthOf() { return strength(this.password); }
  barColour() { return ['var(--bg-ef4444, #ef4444)', 'var(--bg-ef4444, #ef4444)', 'var(--bg-f59e0b, #f59e0b)', 'var(--bg-22c55e, #22c55e)', 'var(--bg-16a34a, #16a34a)'][this.strengthOf().score]; }

  go(s: Step) { this.error.set(''); this.info.set(''); this.step.set(s); }

  newChallenge() {
    this.f.challengeAnswer = '';
    this.api.get<any>('/auth/challenge').subscribe({ next: r => this.challenge.set(r.data), error: () => {} });
  }

  /** The same rules as the server, said next to the field. */
  check(field: string): boolean {
    let m = '';
    if (field === 'name' && !this.f.name.trim()) m = 'Enter your full name.';
    if (field === 'email' && !EMAIL_RE.test(this.f.email.trim())) m = 'Enter a valid email address.';
    if (field === 'mobile' && !mobileOk(this.f.mobile)) m = 'Enter a valid 10-digit Indian mobile number.';
    if (field === 'adult' && !this.f.adult) m = 'You must be 18 or older to register.';
    if (field === 'terms' && !this.f.terms) m = 'Please accept the terms and the privacy notice.';
    this.errs = { ...this.errs, [field]: m };
    if (!m) delete this.errs[field];
    return !m;
  }

  start() {
    const ok = ['name', 'email', 'mobile', 'adult', 'terms'].map(k => this.check(k)).every(Boolean);
    if (!ok) { this.error.set('Please correct the marked fields.'); return; }
    if (!this.f.challengeAnswer.trim()) { this.error.set('Please answer the check question.'); return; }
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/signup/start', {
      kind: this.f.kind, name: this.f.name.trim(), email: this.f.email.trim(), mobile: cleanMobile(this.f.mobile),
      adult: this.f.adult, terms: this.f.terms, deviceId: deviceId(), ref: this.ref || null,
      challengeToken: this.challenge()?.token, challengeAnswer: this.f.challengeAnswer.trim(), website: this.f.website,
    }).subscribe({
      next: r => {
        const d = r.data;
        this.token = d.token;
        this.sent.set({ email: d.email, mobile: d.mobile });
        this.demoCodes.set(d.demoCodes || null);
        this.verified.set({ EMAIL: false, SMS: false });
        this.codes = { EMAIL: '', SMS: '' };
        this.wait.set({ EMAIL: d.resendAfter || 30, SMS: d.resendAfter || 30 });
        this.loading.set(false);
        this.go('verify');
        this.info.set(d.message);
      },
      error: e => {
        this.loading.set(false);
        if (e.error?.fieldErrors) this.errs = { ...e.error.fieldErrors };
        this.error.set(errText(e));
        this.newChallenge();
      },
    });
  }

  verify(ch: 'EMAIL' | 'SMS') {
    this.loading.set(true);
    this.codeErr.set({ ...this.codeErr(), [ch]: '' });
    this.api.post<any>('/auth/signup/verify', { token: this.token, channel: ch, code: this.codes[ch] }).subscribe({
      next: r => {
        this.loading.set(false);
        this.verified.set({ EMAIL: !!r.data.emailVerified, SMS: !!r.data.mobileVerified });
        if (r.data.userCode) { this.userCode.set(r.data.userCode); this.go('password'); }
      },
      error: e => {
        this.loading.set(false);
        const code = e.error?.error || e.error?.errorCode || '';
        if (code === 'OTP-TOO_MANY' || code === 'REG-RESTART') { this.restart(); this.error.set(errText(e)); return; }
        this.codeErr.set({ ...this.codeErr(), [ch]: errText(e) });
      },
    });
  }

  resend(ch: 'EMAIL' | 'SMS') {
    this.loading.set(true);
    this.api.post<any>('/auth/signup/resend', { token: this.token, channel: ch }).subscribe({
      next: r => {
        this.loading.set(false);
        this.info.set(r.data.message);
        this.wait.set({ ...this.wait(), [ch]: r.data.resendAfter || 30 });
        if (r.data.demoCodes) this.demoCodes.set({ ...(this.demoCodes() || {}), ...r.data.demoCodes });
        this.codes[ch] = '';
      },
      error: e => { this.loading.set(false); this.codeErr.set({ ...this.codeErr(), [ch]: errText(e) }); },
    });
  }

  complete() {
    const p = passwordProblem(this.password);
    if (p) { this.errs = { password: p }; return; }
    if (this.password !== this.password2) { this.errs = { password: 'The two passwords are not the same.' }; return; }
    this.errs = {};
    this.loading.set(true); this.error.set('');
    this.api.post<any>('/auth/signup/complete', { token: this.token, password: this.password }).subscribe({
      next: r => { this.loading.set(false); this.password = this.password2 = ''; this.result.set(r.data); this.go('done'); },
      error: e => {
        this.loading.set(false);
        if (e.error?.fieldErrors) this.errs = { ...e.error.fieldErrors };
        this.error.set(errText(e));
      },
    });
  }

  restart() {
    this.token = '';
    this.demoCodes.set(null);
    this.codeErr.set({});
    this.newChallenge();
    this.go('details');
  }
}
