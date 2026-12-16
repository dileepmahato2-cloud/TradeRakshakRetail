import { Component, OnDestroy, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { RealtimeService } from '../../core/services/realtime.service';

/** Re-skinned (Phase 5): same call and refresh as before. Rows are shown as a table with every column. */
@Component({
  selector: 'app-screener',
  standalone: true,
  imports: [CommonModule, RouterLink],
  styles: [`
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse}
    th,td{padding:8px 12px;text-align:left;white-space:nowrap;border-bottom:1px solid var(--line, rgba(148,163,184,.18))}
    th{font-size:12px;font-weight:600}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Screener</h1>
    <p class="text-sm text-slate-400 mt-1">Stocks that match the stored screen. For information; not a recommendation.</p>
  </div>
  <div class="tcard wrap">
    @if (loading()) { <p class="p-4 text-sm muted">Loading…</p> }
    @else if (failed()) {
      <p class="p-4 text-sm muted">⚠ No screen results are available here. Build and run a scan in the
        <a routerLink="/strategy-builder" class="underline">Strategy Builder</a> instead.</p>
    }
    @else if (!rows().length) { <p class="p-4 text-sm muted">No stocks match right now.</p> }
    @else {
      <table>
        <thead><tr>@for (c of cols(); track c) { <th>{{ c }}</th> }</tr></thead>
        <tbody>@for (r of rows(); track $index) { <tr>@for (c of cols(); track c) { <td>{{ r[c] ?? '—' }}</td> }</tr> }</tbody>
      </table>
    }
  </div>
</div>`
})
export class ScreenerComponent implements OnInit, OnDestroy {
  loading = signal(true); failed = signal(false);
  rows = signal<any[]>([]); cols = signal<string[]>([]);
  private sub?: Subscription;
  constructor(private api: ApiService, private realtime: RealtimeService) {}
  ngOnInit() {
    this.load();
    this.sub = this.realtime.on('scanner').subscribe(() => this.load());
  }
  ngOnDestroy() { this.sub?.unsubscribe(); }
  load() {
    this.api.get<any>('/screener').subscribe({
      next: r => {
        const d = r.data || r; const list = Array.isArray(d) ? d.filter(x => x && typeof x === 'object' && !Array.isArray(x)) : [];
        this.cols.set(list.length ? Object.keys(list[0]) : []); this.rows.set(list); this.failed.set(false); this.loading.set(false);
      },
      error: () => { this.failed.set(true); this.loading.set(false); }
    });
  }
}
