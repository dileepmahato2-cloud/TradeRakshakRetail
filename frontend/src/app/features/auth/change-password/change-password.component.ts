import { Component, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../../../core/services/auth.service';

/** Your own password. The first page after signing in with a temporary one. */
@Component({
  selector: 'app-change-password',
  standalone: true,
  imports: [FormsModule],
  template: `
<div class="flex justify-center px-4 py-10">
  <div class="w-full max-w-md auth-card p-6 sm:p-8">
    <h1 class="text-xl font-semibold text-[color:var(--text)] mb-2">{{ due ? 'Choose your own password' : 'Change password' }}</h1>
    <p class="text-sm text-slate-400 mb-6">
      @if (due) { The password you signed in with was given to you by someone else. Choose one only you know to continue. }
      @else { You stay signed in here. Every other browser signed in with this login is signed out. }
    </p>

    @if (error()) { <div class="bg-red-900/40 border border-red-700 text-red-300 rounded-lg px-4 py-3 mb-4 text-sm" role="alert">{{ error() }}</div> }
    @if (done()) { <div class="mb-4 text-sm text-green-400" role="status">Your password is changed.</div> }

    <form (ngSubmit)="save()">
      @for (f of fields; track f.key) {
        <div class="mb-4">
          <label class="block text-sm text-slate-400 mb-1" [for]="f.key">{{ f.label }}</label>
          <input type="password" class="input auth-input" [id]="f.key" [name]="f.key" [(ngModel)]="form[f.key]" required [attr.autocomplete]="f.auto">
        </div>
      }
      <p class="text-xs text-slate-500 mb-5">At least 8 characters.</p>
      <div class="flex gap-3">
        <button type="submit" class="btn-primary flex-1 py-2.5" [disabled]="busy()">{{ busy() ? 'Saving…' : 'Save password' }}</button>
        @if (due) { <button type="button" class="btn-secondary" (click)="auth.logout()">Sign out</button> }
      </div>
    </form>
  </div>
</div>`
})
export class ChangePasswordComponent {
  readonly fields = [
    { key: 'current', label: 'Current password', auto: 'current-password' },
    { key: 'wanted',  label: 'New password',     auto: 'new-password' },
    { key: 'again',   label: 'New password again', auto: 'new-password' },
  ];
  form: Record<string, string> = { current: '', wanted: '', again: '' };
  readonly due: boolean;
  busy  = signal(false);
  error = signal('');
  done  = signal(false);

  constructor(public auth: AuthService, private router: Router) { this.due = auth.passwordDue(); }

  save() {
    this.done.set(false);
    const { current, wanted, again } = this.form;
    if (!current || !wanted) return this.error.set('Fill in the current and the new password.');
    if (wanted !== again) return this.error.set('The two new passwords are not the same.');
    this.error.set(''); this.busy.set(true);
    this.auth.changePassword(current, wanted).subscribe({
      next: () => {
        this.busy.set(false);
        this.form = { current: '', wanted: '', again: '' };
        if (this.due) this.router.navigate(['/']); else this.done.set(true);
      },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'The server did not answer. Try again.'); }
    });
  }
}
