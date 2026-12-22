import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/services/auth.service';

/**
 * Two-factor sign-in with an authenticator app (design v5, sections 3 and 5). Required for admins and employees;
 * any other login may turn it on, which also lowers its password minimum from 15 to 8 characters.
 * The secret is shown once, during set-up; backup codes are shown once after it.
 */
@Component({
  selector: 'app-two-factor',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .steps{display:grid;gap:14px;max-width:640px}
    .secret{font-family:var(--font-mono, monospace);font-size:15px;letter-spacing:.12em;word-break:break-all;background:var(--surface-sunken);border:1px dashed var(--border-strong);border-radius:8px;padding:10px 12px;color:var(--text)}
    .codes{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:6px 18px;font-family:var(--font-mono, monospace);font-size:14px;color:var(--text)}
    .field{display:block;font-size:12px;color:var(--text-muted);margin-bottom:4px}
  `],
  template: `
<div class="p-4 sm:p-6">
  <h1 class="text-xl font-bold">Two-factor sign-in</h1>
  <p class="text-sm text-slate-400 mt-1 max-w-2xl">After your password, a 6-digit code from an authenticator app on your phone (Google Authenticator, Microsoft Authenticator, Authy and others). Someone who learns your password still cannot sign in.</p>

  @if (error()) { <p class="mk mk-down mt-3" role="alert" style="white-space:normal">{{ error() }}</p> }
  @if (message()) { <p class="mk mk-up mt-3" role="status" style="white-space:normal">{{ message() }}</p> }

  @if (s(); as v) {
    @if (isSuper) {
      <section class="tcard mt-4" style="max-width:640px" aria-labelledby="mfa-company">
        <div class="tcard-head"><span class="tcard-title" id="mfa-company">Two-factor for everyone (Super Admin)</span>
          <span class="mk" [ngClass]="v.mode === 'OFF' ? 'mk-off' : 'mk-up'">{{ v.mode === 'OFF' ? 'Off' : (v.mode === 'ENFORCE' ? 'Required' : 'Ask') }}</span></div>
        <div class="tcard-body text-sm space-y-2">
          <label class="field" for="mfa-mode">When people sign in</label>
          <select id="mfa-mode" class="select" [(ngModel)]="mode" [disabled]="busy()">
            <option value="OFF">Off: nobody is asked for a code</option>
            <option value="PROMPT">Ask: admins and employees are asked to set it up (required for logins with real orders or broker)</option>
            <option value="ENFORCE">Required: admins and employees must set it up before any other screen</option>
          </select>
          <div><button class="btn-primary text-sm" (click)="saveMode()" [disabled]="busy() || mode === v.mode">Save</button></div>
          <p class="text-slate-400">Logins that already set it up keep it: they are asked for a code again as soon as this is not Off. Every change is in the audit log.</p>
        </div>
      </section>
    }
    @if (v.required && !v.enabled) {
      <div class="tcard mt-4" style="border-color:var(--mk-warn-line);background:var(--mk-warn-soft)"><div class="tcard-body text-sm">
        <b>◆ Required for your login.</b> Admin and employee logins must use two-factor.
        {{ v.mode === 'ENFORCE' || v.blocking ? 'Other screens stay closed until it is set up.' : 'You will be asked at every sign-in until it is set up.' }}
        @if (v.money) { While two-factor is on, logins that can place real orders or connect a broker always need it. }
      </div></div>
    }

    <div class="steps mt-4">
      <section class="tcard">
        <div class="tcard-head"><span class="tcard-title">Status</span>
          <span class="mk" [ngClass]="v.enabled ? 'mk-up' : 'mk-off'">{{ v.enabled ? 'On' : 'Off' }}</span></div>
        <div class="tcard-body text-sm">
          @if (v.enabled) {
            <p>On since {{ v.setup_at || '–' }}. Last used {{ v.last_used || 'not yet' }}. Backup codes left: <b>{{ v.backup_codes_left }}</b>.</p>
            <p class="text-slate-400 mt-1">Password minimum for you: {{ v.password_min_with_mfa }} characters.</p>
          } @else {
            <p>Password minimum without two-factor: {{ v.password_min_without }} characters; {{ v.password_min_with_mfa }} once it is on.</p>
          }
        </div>
      </section>

      @if (!v.enabled && !setup()) {
        <button class="btn-primary text-sm" style="justify-self:start" (click)="begin()" [disabled]="busy()">Set up two-factor</button>
      }

      @if (setup(); as st) {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">1. Add TradeRakshak to the app</span></div>
          <div class="tcard-body text-sm space-y-2">
            <p>In the app choose <b>Add account</b> → <b>Enter a setup key</b>, and type this key (time based, 6 digits, 30 seconds):</p>
            <div class="secret">{{ group(st.secret) }}</div>
            <p class="text-slate-400">On a phone you can tap <a [href]="st.otpauth_uri" class="underline">open in authenticator</a> instead. The key is shown only now.</p>
          </div></section>
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">2. Enter the code the app shows</span></div>
          <div class="tcard-body">
            <form class="flex flex-wrap gap-2 items-end" (ngSubmit)="confirm()">
              <div><label class="field" for="code1">Code</label>
                <input id="code1" name="code" class="input" [(ngModel)]="code" inputmode="numeric" autocomplete="one-time-code" maxlength="6" style="max-width:9rem" required></div>
              <button class="btn-primary text-sm" [disabled]="busy() || code.trim().length !== 6">Turn on</button>
            </form>
          </div></section>
      }

      @if (codes().length) {
        <section class="tcard" style="border-color:var(--mk-warn-line)">
          <div class="tcard-head"><span class="tcard-title">Backup codes — save them now</span></div>
          <div class="tcard-body text-sm space-y-3">
            <p>Each works once if the phone is lost. They are not shown again. Print them or keep them somewhere offline.</p>
            <div class="codes">@for (c of codes(); track c) { <span>{{ c }}</span> }</div>
            <div class="flex gap-2"><button class="btn-secondary text-xs" (click)="copy()">Copy</button><button class="btn-secondary text-xs" (click)="print()">Print</button></div>
          </div>
        </section>
      }

      @if (v.enabled) {
        <section class="tcard"><div class="tcard-head"><span class="tcard-title">New backup codes</span></div>
          <div class="tcard-body">
            <form class="flex flex-wrap gap-2 items-end" (ngSubmit)="regenerate()">
              <div><label class="field" for="code2">Current code from the app</label>
                <input id="code2" name="code2" class="input" [(ngModel)]="code2" inputmode="numeric" maxlength="6" style="max-width:9rem"></div>
              <button class="btn-secondary text-sm" [disabled]="busy() || code2.trim().length !== 6">Make new codes</button>
            </form>
            <p class="text-xs text-slate-400 mt-2">The old codes stop working.</p>
          </div></section>

        @if (v.can_disable) {
          <section class="tcard"><div class="tcard-head"><span class="tcard-title">Turn off</span></div>
            <div class="tcard-body">
              <form class="flex flex-wrap gap-2 items-end" (ngSubmit)="disable()">
                <div><label class="field" for="pw">Password</label><input id="pw" name="pw" type="password" class="input" [(ngModel)]="password" autocomplete="current-password"></div>
                <div><label class="field" for="code3">Code</label><input id="code3" name="code3" class="input" [(ngModel)]="code3" style="max-width:9rem"></div>
                <button class="btn-secondary text-sm" [disabled]="busy() || !password || !code3.trim()">Turn off</button>
              </form>
            </div></section>
        } @else {
          <p class="text-xs text-slate-400">Two-factor cannot be turned off for admin and employee logins. Lost the phone? Use a backup code, or ask another admin to clear it from Accounts.</p>
        }
      }
    </div>
  } @else if (!error()) { <p class="text-sm text-slate-400 mt-4">Loading…</p> }
</div>
  `,
})
export class TwoFactorComponent implements OnInit {
  readonly s = signal<any>(null);
  readonly setup = signal<{ secret: string; otpauth_uri: string } | null>(null);
  readonly codes = signal<string[]>([]);
  readonly error = signal('');
  readonly message = signal('');
  readonly busy = signal(false);
  code = ''; code2 = ''; code3 = ''; password = '';
  /** The company-wide switch, shown to the Super Admin only (the server refuses anyone else). */
  mode = 'OFF';
  get isSuper(): boolean { return this.auth.isSuperAdmin(); }

  constructor(private api: ApiService, private auth: AuthService) {}

  ngOnInit(): void { this.load(); }

  load(): void {
    this.api.get<any>('/security/two-factor').subscribe({
      next: r => { this.s.set(r.data); this.mode = r.data?.mode || 'OFF'; },
      error: e => this.error.set(e.error?.message || 'Could not load two-factor status.'),
    });
  }

  private run(path: string, body: any, done: (d: any, msg: string) => void): void {
    this.busy.set(true); this.error.set(''); this.message.set('');
    this.api.post<any>(path, body).subscribe({
      next: r => { this.busy.set(false); done(r.data, r.message); },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'That did not work. Try again.'); },
    });
  }

  saveMode(): void {
    this.busy.set(true); this.error.set(''); this.message.set('');
    this.api.put<any>('/security/two-factor/mode', { mode: this.mode }).subscribe({
      next: r => { this.busy.set(false); this.message.set(r.message || 'Saved.'); this.load(); },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'That did not work. Try again.'); },
    });
  }

  begin(): void { this.run('/security/two-factor/setup', {}, d => this.setup.set(d)); }

  confirm(): void {
    this.run('/security/two-factor/confirm', { code: this.code.trim() }, (d, msg) => {
      this.codes.set(d.backup_codes || []); this.setup.set(null); this.code = ''; this.message.set(msg);
      const u = this.auth.currentUser();
      if (u) { const next = { ...u, mfaSetupRequired: false }; localStorage.setItem('tr_user', JSON.stringify(next)); this.auth.currentUser.set(next); }
      this.load();
    });
  }

  regenerate(): void {
    this.run('/security/two-factor/backup-codes', { code: this.code2.trim() }, (d, msg) => { this.codes.set(d.backup_codes || []); this.code2 = ''; this.message.set(msg); this.load(); });
  }

  disable(): void {
    if (!confirm('Turn off two-factor? Your password minimum goes back to 15 characters for the next change.')) return;
    this.run('/security/two-factor/disable', { password: this.password, code: this.code3.trim() }, (_d, msg) => { this.password = ''; this.code3 = ''; this.message.set(msg); this.load(); });
  }

  group(s: string): string { return (s || '').replace(/(.{4})/g, '$1 ').trim(); }
  copy(): void { navigator.clipboard?.writeText(this.codes().join('\n')); this.message.set('Copied.'); }
  print(): void {
    const w = window.open('', '_blank', 'width=420,height=520');
    if (!w) return;
    w.document.write('<pre style="font:16px monospace">TradeRakshak backup codes\n\n' + this.codes().join('\n') + '</pre>');
    w.document.close(); w.print();
  }
}
