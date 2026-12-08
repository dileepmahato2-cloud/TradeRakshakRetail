import { Component, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../../../core/services/auth.service';

@Component({
  selector: 'app-login',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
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
        <span class="text-xl font-bold tracking-[-0.02em] text-[color:var(--text)]">TradeRakshak<span class="text-gold">™</span></span>
      </div>
      <h2 class="text-[2.6rem] leading-[1.1] font-bold tracking-[-0.035em] text-[color:var(--text)]">
        Protecting Capital.<br><span class="auth-hero-accent">Powering Decisions.</span>
      </h2>
      <ul class="mt-10 space-y-5">
        <li class="auth-feature">
          <span class="auth-feature-ico"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 17l6-6 4 4 8-8M15 7h6v6"/></svg></span>
          <span><strong>Live market qualification</strong><br>Price, volume, RSI and stochastic rules evaluated on live data through the session.</span>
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
      <h1 class="text-3xl font-bold text-gold">TradeRakshak™</h1>
      <p class="text-slate-400 text-sm mt-1">Protecting Capital. Powering Decisions.</p>
    </div>

    <div class="auth-card p-6 sm:p-8">
      <h2 class="text-xl font-semibold text-white mb-6">Sign In</h2>

      @if (error()) {
        <div class="bg-red-900/40 border border-red-700 text-red-300 rounded-lg px-4 py-3 mb-4 text-sm">
          {{ error() }}
        </div>
      }

      <form (ngSubmit)="onLogin()" #loginForm="ngForm">
        <div class="mb-4">
          <label class="block text-sm text-slate-400 mb-1">Email</label>
          <input type="email" name="email" [(ngModel)]="email" required
            class="input auth-input"
            placeholder="you@example.com" />
        </div>

        <div class="mb-4">
          <label class="block text-sm text-slate-400 mb-1">Password</label>
          <input type="password" name="password" [(ngModel)]="password" required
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

      <p class="text-center text-sm text-slate-500 mt-4">
        New user? <a routerLink="/register" class="text-blue-400 hover:underline">Register with PAN</a>
      </p>
    </div>

    <!-- SEBI disclaimer footer -->
    <p class="text-center text-xs text-slate-600 mt-6 px-4 leading-relaxed">
      ⚠ TradeRakshak™ is NOT a SEBI-registered Research Analyst or Investment Advisor.
      For educational use only.
    </p>
  </div>
  </div>
</div>
  `
})
export class LoginComponent {
  email    = '';
  password = '';
  consent  = false;
  loading  = signal(false);
  error    = signal('');

  constructor(private auth: AuthService, private router: Router) {}

  onLogin() {
    if (!this.consent) {
      this.error.set('Please accept the SEBI declaration to continue.');
      return;
    }
    this.loading.set(true);
    this.error.set('');
    this.auth.login(this.email, this.password, this.consent).subscribe({
      next: () => this.router.navigate(['/stock-tracker']),
      error: err => {
        this.error.set(err.error?.message || 'Login failed. Please try again.');
        this.loading.set(false);
      }
    });
  }
}
