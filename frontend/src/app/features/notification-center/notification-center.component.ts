import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { Router } from '@angular/router';
import { ApiService } from '../../core/services/api.service';

/** Phase 6 notification centre: this login's own notices, newest first, 20 a page. */
@Component({
  selector: 'app-notification-center',
  standalone: true,
  imports: [CommonModule],
  styles: [`
    .row{display:flex;gap:12px;align-items:flex-start;padding:12px 14px;border-bottom:1px solid var(--border)}
    .row:last-child{border-bottom:0}
    .row.unread{background:rgb(37 99 235 / .06)}
    .dot{flex:0 0 auto;margin-top:3px;font-size:11px;font-weight:700;padding:1px 7px;border-radius:999px;border:1px solid var(--border);white-space:nowrap}
    .dot.new{background:#2563EB;color:#fff;border-color:#2563EB}
    .body{flex:1;min-width:0}
    .subject{font-weight:600;font-size:14px}
    .msg{font-size:13px;margin-top:2px;overflow-wrap:anywhere}
    .when{font-size:12px;white-space:nowrap}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4 max-w-4xl">
  <div class="flex flex-wrap justify-between gap-2 items-end">
    <div>
      <h1 class="text-xl font-bold">Notifications</h1>
      <p class="text-sm text-slate-400 mt-1">Replies, status changes and alerts about your requests. {{ data()?.unread || 0 }} unread.</p>
    </div>
    <div class="flex gap-2">
      <button class="btn-secondary" (click)="toggleUnread()" [attr.aria-pressed]="unreadOnly">{{ unreadOnly ? 'Show all' : 'Unread only' }}</button>
      <button class="btn-secondary" (click)="readAll()" [disabled]="!data()?.unread">Mark all read</button>
    </div>
  </div>
  <div class="tcard">
    @if (loading()) { <p class="p-4 text-sm muted">Loading…</p> }
    @else if (!data()?.rows?.length) { <p class="p-4 text-sm muted">{{ unreadOnly ? 'Nothing unread.' : 'No notifications yet.' }}</p> }
    @else {
      @for (n of data()!.rows; track n.id) {
        <div class="row" [class.unread]="!n.read_at">
          <span class="dot" [class.new]="!n.read_at">{{ n.read_at ? 'Read' : 'New' }}</span>
          <div class="body">
            <div class="subject">{{ n.subject }}</div>
            @if (n.message) { <div class="msg muted">{{ n.message }}</div> }
            <div class="flex flex-wrap gap-3 mt-2">
              @if (n.link) { <button class="btn-link text-sm underline" (click)="open(n)">Open</button> }
              @if (!n.read_at) { <button class="btn-link text-sm underline" (click)="read(n)">Mark read</button> }
            </div>
          </div>
          <span class="when muted">{{ n.created_at }}</span>
        </div>
      }
    }
  </div>
  @if ((data()?.total || 0) > (data()?.page_size || 20)) {
    <div class="flex items-center gap-2 justify-end">
      <button class="btn-secondary" [disabled]="page <= 1" (click)="go(page - 1)">‹ Previous</button>
      <span class="text-sm muted">Page {{ page }} of {{ pages() }}</span>
      <button class="btn-secondary" [disabled]="page >= pages()" (click)="go(page + 1)">Next ›</button>
    </div>
  }
</div>`
})
export class NotificationCenterComponent implements OnInit {
  data = signal<any>(null); loading = signal(true);
  page = 1; unreadOnly = false;
  constructor(private api: ApiService, private router: Router) {}
  ngOnInit() { this.load(); }
  pages() { const d = this.data(); return d ? Math.max(1, Math.ceil(d.total / d.page_size)) : 1; }
  load() {
    this.loading.set(true);
    this.api.get<any>(`/notification-center?page=${this.page}&unread=${this.unreadOnly}`).subscribe({
      next: r => { this.data.set(r.data); this.loading.set(false); }, error: () => this.loading.set(false) });
  }
  go(p: number) { this.page = p; this.load(); }
  toggleUnread() { this.unreadOnly = !this.unreadOnly; this.page = 1; this.load(); }
  read(n: any) { this.api.post<any>(`/notification-center/${n.id}/read`, {}).subscribe(() => this.load()); }
  readAll() { this.api.post<any>('/notification-center/read-all', {}).subscribe(() => this.load()); }
  open(n: any) {
    if (!n.read_at) this.api.post<any>(`/notification-center/${n.id}/read`, {}).subscribe();
    // Links are this app's own addresses, stored by the server.
    if (typeof n.link === 'string' && n.link.startsWith('/')) this.router.navigateByUrl(n.link);
  }
}
