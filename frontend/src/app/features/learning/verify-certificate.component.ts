import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

/**
 * Public certificate check, opened from the QR code on a certificate PDF. Needs no sign-in and shows only
 * the name, course, institute and date, as the server's public check returns them.
 */
@Component({
  selector: 'app-verify-certificate',
  standalone: true,
  imports: [CommonModule, RouterLink],
  template: `
<div class="min-h-screen flex items-center justify-center px-4 py-10">
  <div class="tcard p-6 w-full max-w-md space-y-3">
    <h1 class="text-xl font-bold">Certificate check</h1>
    @if (state() === 'loading') { <p class="text-sm muted">Checking…</p> }
    @if (state() === 'missing') { <p class="text-sm" role="alert">✗ No certificate has this code. Check the link or the code printed on the certificate.</p> }
    @if (c(); as x) {
      @if (x.revoked) { <p class="text-sm" role="alert" style="color:var(--danger)">✗ This certificate was withdrawn by the institute.</p> }
      @else { <p class="text-sm" style="color:var(--success)">✓ This certificate is genuine.</p> }
      <dl class="text-sm space-y-1">
        <div><dt class="muted inline">Name: </dt><dd class="inline font-semibold">{{ x.learner }}</dd></div>
        <div><dt class="muted inline">Course: </dt><dd class="inline">{{ x.title }}</dd></div>
        <div><dt class="muted inline">Institute: </dt><dd class="inline">{{ x.institute || 'TradeRakshak' }}</dd></div>
        <div><dt class="muted inline">Issued: </dt><dd class="inline">{{ x.issued_at | slice:0:10 }}</dd></div>
        <div><dt class="muted inline">Number: </dt><dd class="inline"><code>{{ x.certificate_number }}</code></dd></div>
      </dl>
    }
    <p class="text-xs muted">For education. TradeRakshak is not a SEBI-registered investment adviser. <a routerLink="/login" class="underline">Sign in</a></p>
  </div>
</div>`
})
export class VerifyCertificateComponent implements OnInit {
  readonly c = signal<any>(null);
  readonly state = signal<'loading' | 'ok' | 'missing'>('loading');
  constructor(private route: ActivatedRoute, private api: ApiService) {}
  ngOnInit() {
    const token = this.route.snapshot.paramMap.get('token') || '';
    if (!/^[0-9a-f]{24}$/.test(token)) { this.state.set('missing'); return; }
    this.api.get<any>(`/learning/certificates/verify/${token}`).subscribe({
      next: r => { this.c.set(r.data); this.state.set('ok'); },
      error: () => this.state.set('missing') });
  }
}
