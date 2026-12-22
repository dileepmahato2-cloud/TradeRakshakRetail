import { BrandService } from '../../../core/services/brand.service';
import { Component, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../../../core/services/auth.service';

@Component({
  selector: 'app-login',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  styles: [`
    .login-type{display:block;border:1px solid var(--border-strong);border-radius:10px;padding:10px 12px;background:var(--surface-raised);cursor:pointer}
    .login-type.on{border-color:var(--primary);background:var(--primary-soft)}
    .login-type:focus-within{outline:2px solid var(--primary);outline-offset:2px}
    .login-type.off{opacity:.5;cursor:not-allowed}
  `],
  template: `
<div class="min-h-screen flex items-center justify-center px-4 py-10">
  <div class="w-full max-w-5xl grid lg:grid-cols-[1.05fr_1fr] gap-10 lg:gap-16 items-center">

    <!-- Brand panel (lg and up). Describes modules the app actually has - no figures, no claims. -->
    <section class="hidden lg:block">
      <div class="flex items-center gap-3 mb-8">
        <span class="brand-mark !w-10 !h-10 !rounded-xl" aria-hidden="true">
          <svg viewBox="0 0 24 24" class="w-[22px] h-[22px]">
            <path d="M12 2.5l7.5 2.8v5.6c0 4.7-3.2 8.8-7.5 10.3-4.3-1.5-7.5-5.6-7.5-10.3V5.3z" fill="rgba(7,11,21,.22)" stroke="#1a1204" stroke-width="1.6" stroke-linejoin="round"/>
            <path d="M8 13.6l2.7-2.7 1.9 1.9 3.5-4" fill="none" stroke="#1a1204" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
        </span>
        @if (instBrand(); as b) { <span class="text-xl font-bold tracking-[-0.02em] text-[color:var(--text)]">{{ b.displayName }}</span> }
        @else { <span class="text-xl font-bold tracking-[-0.02em] text-[color:var(--text)]">TradeRakshak<span class="text-gold">™</span></span> }
      </div>
      @if (instBrand(); as b) {
        @if (brands.logoUrl(b.logoLight)) { <img [src]="brands.logoUrl(b.logoLight)" alt="" class="h-16 mb-6 object-contain"> }
        @if (b.loginHeading) { <h2 class="text-[2.2rem] leading-[1.1] font-bold tracking-[-0.03em] text-[color:var(--text)]">{{ b.loginHeading }}</h2> }
        @if (b.loginText) { <p class="mt-4 text-slate-400">{{ b.loginText }}</p> }
        @if (b.supportEmail || b.supportPhone) { <p class="mt-6 text-sm text-slate-400">Help: {{ b.supportEmail }}{{ b.supportEmail && b.supportPhone ? ' · ' : '' }}{{ b.supportPhone }}</p> }
        @if (b.termsUrl || b.privacyUrl) { <p class="mt-2 text-sm">@if (b.termsUrl) { <a [href]="b.termsUrl" target="_blank" rel="noopener noreferrer" class="underline">Terms</a> } @if (b.privacyUrl) { <a [href]="b.privacyUrl" target="_blank" rel="noopener noreferrer" class="underline ml-3">Privacy</a> }</p> }
        @if (b.poweredBy) { <p class="mt-8 text-xs text-slate-500">Powered by TradeRakshak</p> }
      } @else {
      <h2 class="text-[2.6rem] leading-[1.1] font-bold tracking-[-0.035em] text-[color:var(--text)]">
        Protecting Capital.<br><span class="auth-hero-accent">Powering Decisions.</span>
      </h2>
      <ul class="mt-10 space-y-5">
        <li class="auth-feature">
          <span class="auth-feature-ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 17l6-6 4 4 8-8M15 7h6v6"/></svg></span>
          <span><strong>Live market qualification</strong><br>Stocks are checked against live market data through the session.</span>
        </li>
        <li class="auth-feature">
          <span class="auth-feature-ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20V10M10 20V4M16 20v-7M22 20H2"/></svg></span>
          <span><strong>Relative-strength ranking</strong><br>Qualified stocks ordered against the Nifty 500.</span>
        </li>
        <li class="auth-feature">
          <span class="auth-feature-ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M13 3L4 14h7l-1 7 9-11h-7z"/></svg></span>
          <span><strong>Strategy, execution and review</strong><br>Strategy builder and tester, auto buy &amp; sell, trade journal and P&amp;L in one place.</span>
        </li>
      </ul>
      }
    </section>

  <div class="w-full max-w-md mx-auto">
    <!-- Logo -->
    <div class="text-center mb-8 lg:hidden">
      <div class="flex justify-center mb-4"><span class="brand-mark !w-10 !h-10 !rounded-xl" aria-hidden="true">
          <svg viewBox="0 0 24 24" class="w-[22px] h-[22px]">
            <path d="M12 2.5l7.5 2.8v5.6c0 4.7-3.2 8.8-7.5 10.3-4.3-1.5-7.5-5.6-7.5-10.3V5.3z" fill="rgba(7,11,21,.22)" stroke="#1a1204" stroke-width="1.6" stroke-linejoin="round"/>
            <path d="M8 13.6l2.7-2.7 1.9 1.9 3.5-4" fill="none" stroke="#1a1204" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
        </span></div>
      <h1 class="text-3xl font-bold text-gold">{{ instBrand()?.displayName || 'TradeRakshak™' }}</h1>
      <p class="text-slate-400 text-sm mt-1">{{ instBrand() ? (instBrand()!.tagline || '') : 'Protecting Capital. Powering Decisions.' }}</p>
    </div>

    <div class="auth-card p-6 sm:p-8">
      <h2 class="text-xl font-semibold text-white mb-6">Sign In</h2>

      @if (error()) {
        <div class="bg-red-900/40 border border-red-700 text-red-300 rounded-lg px-4 py-3 mb-4 text-sm">
          {{ error() }}
        </div>
      }

      @if (ticket()) {
        <form (ngSubmit)="onCode()" class="space-y-4">
          <p class="text-sm text-slate-400">Enter the 6-digit code from your authenticator app. Lost the phone? Enter one of your backup codes.</p>
          <div>
            <label class="block text-sm text-slate-400 mb-1" for="mfa-code">Code</label>
            <input id="mfa-code" name="code" class="input auth-input" [(ngModel)]="code" required autocomplete="one-time-code"
                   inputmode="text" autocapitalize="characters" spellcheck="false" placeholder="123456" autofocus />
          </div>
          <button type="submit" class="btn-primary w-full py-2.5 text-[15px]" [disabled]="loading() || !code.trim()">
            @if (loading()) { Checking… } @else { Verify and sign in }
          </button>
          <button type="button" class="btn-secondary w-full text-sm" (click)="cancelCode()">Back</button>
        </form>
      } @else {
      <form (ngSubmit)="onLogin()" #loginForm="ngForm">
        <fieldset class="mb-5">
          <legend class="block text-sm text-slate-400 mb-2">Login type</legend>
          <div class="grid grid-cols-2 gap-2.5">
            @for (t of types; track t.key) {
              <label class="login-type" [class.on]="type === t.key" [class.off]="t.soon">
                <input type="radio" name="loginType" class="sr-only" [value]="t.key" [checked]="type === t.key" (change)="type = t.key" [disabled]="t.soon">
                <span class="block text-sm font-semibold text-[color:var(--text)]">{{ t.label }}</span>
                <span class="block text-[11.5px] leading-4 text-slate-400 mt-0.5">{{ t.note }}</span>
              </label>
            }
          </div>
        </fieldset>

        <div class="mb-4">
          <label class="block text-sm text-slate-400 mb-1" for="login-name">Email, user ID or mobile</label>
          <input type="text" id="login-name" name="email" [(ngModel)]="email" required
            autocomplete="username" autocapitalize="none" spellcheck="false"
            class="input auth-input"
            placeholder="you@example.com" />
        </div>

        <div class="mb-4">
          <label class="block text-sm text-slate-400 mb-1" for="login-password">Password</label>
          <input type="password" id="login-password" name="password" autocomplete="current-password" [(ngModel)]="password" required
            class="input auth-input"
            placeholder="••••••••" />
        </div>

        <!-- R3: SEBI consent mandatory on every login -->
        <div class="mb-6">
          <label class="flex items-start gap-3 cursor-pointer">
            <input type="checkbox" name="consent" [(ngModel)]="consent"
              class="mt-0.5 accent-gold" />
            <span class="text-xs text-slate-400 leading-relaxed">
              I acknowledge that TradeRakshak™ is a Technology Tools Platform and
              <strong class="text-gold">NOT a SEBI-registered Investment Advisor</strong>.
              All content is for educational purposes only.
            </span>
          </label>
        </div>

        <button type="submit" [disabled]="loading() || !consent"
          class="btn-primary w-full py-2.5 text-[15px]">
          @if (loading()) { Signing in… } @else { Sign In }
        </button>
      </form>
      }

      <div class="mt-4 grid gap-2" [class.grid-cols-2]="canRegister()">
        @if (canRegister()) {
          <a routerLink="/register" class="btn-secondary text-center text-sm py-2">Register</a>
        }
        <a routerLink="/book-demo" class="btn-secondary text-center text-sm py-2">Book a demo</a>
      </div>
      @if (!canRegister()) {
        <p class="text-center text-xs text-slate-500 mt-2">Need a login? Please ask your administrator.</p>
      }
    </div>

    <!-- SEBI disclaimer footer -->
    <p class="text-center text-xs text-slate-500 mt-6 px-4 leading-relaxed">
      ⚠ TradeRakshak™ is NOT a SEBI-registered Research Analyst or Investment Advisor.
      For educational use only.
    </p>
  </div>
  </div>
</div>
  `
})
export class LoginComponent {
  /** The server checks the choice against the account, and says the same as for a wrong password. */
  readonly types = [
    { key: 'ADMIN',       label: 'Admin',              note: 'Platform team', soon: false },
    { key: 'RETAIL',      label: 'Retail',             note: 'Individual users', soon: false },
    { key: 'INSTITUTE',   label: 'Training Institute', note: 'Institutes, facilitators, students', soon: false },
    { key: 'DISTRIBUTOR', label: 'Distributor',        note: 'Distributor network', soon: false },
  ];
  type     = this.lastType();
  email    = '';
  password = '';
  consent  = false;
  loading  = signal(false);
  error    = signal('');
  canRegister = signal(false);
  /** Set after a right password on a login with two-factor on. */
  ticket = signal('');
  code = '';

  instBrand() { const b = this.brands.brand(); return b && b.institute ? b : null; }

  constructor(private auth: AuthService, private router: Router, public brands: BrandService) {
    this.brands.loadPublic();
    this.auth.registrationOpen().subscribe(open => this.canRegister.set(open));
  }

  private lastType(): string {
    try { const t = localStorage.getItem('tr_login_type'); if (t === 'ADMIN' || t === 'RETAIL' || t === 'INSTITUTE' || t === 'DISTRIBUTOR') return t; } catch { /* private window */ }
    return 'RETAIL';
  }

  onCode() {
    this.loading.set(true);
    this.error.set('');
    this.auth.verifyMfa(this.ticket(), this.code.trim()).subscribe({
      next: res => this.landed(res.data),
      error: err => {
        const expired = err.error?.errorCode === 'MFA-003';
        this.error.set(err.error?.message || 'That code is not right.');
        if (expired) this.cancelCode();
        this.loading.set(false);
      },
    });
  }

  cancelCode() { this.ticket.set(''); this.code = ''; }

  /** Admins and employees without two-factor go to its set-up first. */
  private landed(u: { mfaSetupRequired?: boolean } | null | undefined) {
    this.router.navigate([u?.mfaSetupRequired ? '/two-factor' : '/']);
  }

  onLogin() {
    if (!this.consent) {
      this.error.set('Please accept the SEBI declaration to continue.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.auth.login(this.email.trim(), this.password, this.consent, this.type).subscribe({
      next: res => {
        try { localStorage.setItem('tr_login_type', this.type); } catch { /* private window */ }
        if (res.data?.mfaRequired && res.data.mfaTicket) {
          this.password = '';
          this.ticket.set(res.data.mfaTicket);
          this.loading.set(false);
          return;
        }
        this.landed(res.data);
      },
      error: err => {
        this.error.set(err.error?.message || 'Login failed. Please try again.');
        this.loading.set(false);
      }
    });
  }
}
