import { Component, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../../../core/services/auth.service';

@Component({
  selector: 'app-register',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink],
  template: `
<div class="min-h-screen flex items-center justify-center px-4 py-10">
  <div class="w-full max-w-md">
    <div class="text-center mb-8">
      <div class="flex justify-center mb-4"><span class="brand-mark !w-10 !h-10 !rounded-xl" aria-hidden="true">
          <svg viewBox="0 0 24 24" class="w-[22px] h-[22px]">
            <path d="M12 2.5l7.5 2.8v5.6c0 4.7-3.2 8.8-7.5 10.3-4.3-1.5-7.5-5.6-7.5-10.3V5.3z" fill="rgba(7,11,21,.22)" stroke="#1a1204" stroke-width="1.6" stroke-linejoin="round"/>
            <path d="M8 13.6l2.7-2.7 1.9 1.9 3.5-4" fill="none" stroke="#1a1204" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
        </span></div>
      <h1 class="text-3xl font-bold text-gold">TradeRakshak™</h1>
      <p class="text-slate-400 text-sm mt-1">Free Trial — PAN Registration</p>
    </div>

    <div class="auth-card p-6 sm:p-8">
      <h2 class="text-xl font-semibold text-white mb-6">Create Account</h2>

      @if (error()) {
        <div class="bg-red-900/40 border border-red-700 text-red-300 rounded-lg px-4 py-3 mb-4 text-sm">{{ error() }}</div>
      }
      @if (success()) {
        <div class="bg-green-900/40 border border-green-700 text-green-300 rounded-lg px-4 py-3 mb-4 text-sm">{{ success() }}</div>
      }

      @if (open() === false) {
        <div class="rounded-lg border border-slate-700 px-4 py-3 text-sm text-slate-300">
          New registrations are closed. Please ask the administrator to create your login.
        </div>
      } @else if (open()) {
      <form (ngSubmit)="onRegister()">
        <div class="grid grid-cols-2 gap-4 mb-4">
          <div class="col-span-2">
            <label class="block text-sm text-slate-400 mb-1">Full Name *</label>
            <input type="text" [(ngModel)]="form.name" name="name" required
              class="input auth-input" />
          </div>
          <div class="col-span-2">
            <label class="block text-sm text-slate-400 mb-1">Email *</label>
            <input type="email" [(ngModel)]="form.email" name="email" required
              class="input auth-input" />
          </div>
          <div>
            <label class="block text-sm text-slate-400 mb-1">Mobile</label>
            <input type="tel" [(ngModel)]="form.mobile" name="mobile"
              class="input auth-input" />
          </div>
          <div>
            <label class="block text-sm text-slate-400 mb-1">PAN *</label>
            <input type="text" [(ngModel)]="form.pan" name="pan" required maxlength="10"
              class="input auth-input uppercase"
              placeholder="ABCDE1234F" />
          </div>
          <div class="col-span-2">
            <label class="block text-sm text-slate-400 mb-1">Password *</label>
            <input type="password" [(ngModel)]="form.password" name="password" required minlength="8"
              class="input auth-input" />
          </div>
          <div class="col-span-2">
            <label class="block text-sm text-slate-400 mb-1" for="ref">Referral code (optional)</label>
            <input id="ref" type="text" [(ngModel)]="form.referralCode" name="referralCode" maxlength="20"
              class="input auth-input uppercase" placeholder="From the person who introduced you" />
          </div>
        </div>

        <div class="mb-6">
          <label class="flex items-start gap-3 cursor-pointer">
            <input type="checkbox" [(ngModel)]="form.consent" name="consent" class="mt-0.5 accent-gold" />
            <span class="text-xs text-slate-400 leading-relaxed">
              I confirm that TradeRakshak™ is <strong class="text-gold">NOT a SEBI-registered Investment Advisor</strong>.
              I will not treat any content as investment advice.
            </span>
          </label>
        </div>

        <button type="submit" [disabled]="loading() || !form.consent"
          class="btn-primary w-full py-2.5 text-[15px]">
          @if (loading()) { Registering… } @else { Register Free }
        </button>
      </form>
      }

      <p class="text-center text-sm text-slate-500 mt-4">
        Already registered? <a routerLink="/login" class="text-blue-400 hover:underline">Sign in</a>
      </p>
    </div>
  </div>
</div>
  `
})
export class RegisterComponent {
  form = { name: '', email: '', mobile: '', pan: '', password: '', consent: false, referralCode: '' };
  loading = signal(false);
  error   = signal('');
  success = signal('');

  /** null while the server is being asked. */
  open    = signal<boolean | null>(null);

  constructor(private auth: AuthService, private router: Router, route: ActivatedRoute) {
    this.auth.registrationOpen().subscribe(open => this.open.set(open));
    // A distributor's sign-up link carries the code: /register?ref=ABC123
    const ref = route.snapshot.queryParamMap.get('ref');
    if (ref && /^[A-Za-z0-9]{4,20}$/.test(ref)) this.form.referralCode = ref.toUpperCase();
  }

  onRegister() {
    this.loading.set(true); this.error.set(''); this.success.set('');
    this.auth.register({ ...this.form, pan: this.form.pan.toUpperCase(), referralCode: this.form.referralCode.trim().toUpperCase() || null }).subscribe({
      next: res => {
        this.success.set('Registration successful! Redirecting…');
        setTimeout(() => this.router.navigate(['/']), 1500);
      },
      error: err => { this.error.set(err.error?.message || 'Registration failed.'); this.loading.set(false); }
    });
  }
}
