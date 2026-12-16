import { Component, OnDestroy, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Subscription } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { RealtimeService } from '../../core/services/realtime.service';

/** Re-skinned (Phase 5): same call and same refresh as before; the rows are now shown as a table. */
@Component({
  selector: 'app-watchlist',
  standalone: true,
  imports: [CommonModule],
  styles: [`
    .wrap{overflow-x:auto}
    table{width:100%;border-collapse:collapse;min-width:520px}
    th,td{padding:8px 12px;text-align:left;white-space:nowrap;border-bottom:1px solid var(--line, rgba(148,163,184,.18))}
    th{font-size:12px;font-weight:600}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div>
    <h1 class="text-xl font-bold">Watchlist</h1>
    <p class="text-sm text-slate-400 mt-1">Your saved lists of stocks. It refreshes by itself when a list changes.</p>
  </div>
  <div class="tcard wrap">
    @if (loading()) { <p class="p-4 text-sm muted">Loading…</p> }
    @else if (failed()) { <p class="p-4 text-sm muted">⚠ The watchlists could not be loaded. Try again in a moment.</p> }
    @else if (!rows().length) { <p class="p-4 text-sm muted">No watchlists yet.</p> }
    @else {
      <table>
        <thead><tr><th>#</th><th>Name</th><th>Strategy</th><th>Created</th></tr></thead>
        <tbody>
          @for (r of rows(); track r.id) {
            <tr><td>{{ r.id }}</td><td>{{ r.name || '—' }}</td><td>{{ r.strategy_id ?? '—' }}</td><td>{{ r.created_at || '—' }}</td></tr>
          }
        </tbody>
      </table>
    }
  </div>
</div>`
})
export class WatchlistComponent implements OnInit, OnDestroy {
  loading = signal(true); failed = signal(false);
  rows = signal<{ id: any; name: any; strategy_id: any; created_at: any }[]>([]);
  private sub?: Subscription;
  constructor(private api: ApiService, private realtime: RealtimeService) {}
  ngOnInit() {
    this.load();
    this.sub = this.realtime.on('watchlist').subscribe(() => this.load());
  }
  ngOnDestroy() { this.sub?.unsubscribe(); }
  load() {
    this.api.get<any>('/watchlists').subscribe({
      next: r => { const d = r.data || r; this.rows.set((Array.isArray(d) ? d : []).map(WatchlistComponent.row)); this.failed.set(false); this.loading.set(false); },
      error: () => { this.failed.set(true); this.loading.set(false); }
    });
  }
  /** The server sends each row as watchlists' columns in order: id, user_id, institution_id, strategy_id, name, created_at. */
  private static row(x: any) {
    return Array.isArray(x) ? { id: x[0], strategy_id: x[3], name: x[4], created_at: x[5] }
      : { id: x?.id, strategy_id: x?.strategy_id, name: x?.name, created_at: x?.created_at };
  }
}
