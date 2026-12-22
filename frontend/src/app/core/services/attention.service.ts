import { Injectable, inject, signal } from '@angular/core';
import { ApiService } from './api.service';

export interface AttentionAlert {
  id: number;
  symbol: string;
  name: string;
  rule_key: string;
  rule_name: string;
  value_text: string;
  session_date: string;
  severity: 'INFO' | 'WARNING' | 'CRITICAL';
  basis: string;
}

/** This reader's open Attention findings, shared by the pop-up and the count in the top bar. */
@Injectable({ providedIn: 'root' })
export class AttentionService {
  private api = inject(ApiService);
  readonly items = signal<AttentionAlert[]>([]);
  readonly open = signal(false);
  private userId: number | string | null = null;

  /** Reads the findings; opens the pop-up when one of them has not been put in front of this reader today. */
  load(userId: number | string | null): void {
    if (userId !== this.userId) { this.userId = userId; this.items.set([]); this.open.set(false); }
    if (userId == null) return;
    this.api.get<any>('/attention/mine').subscribe({
      next: r => {
        if (this.userId !== userId) return;
        const list: AttentionAlert[] = (r.data?.items || []).filter((a: any) => a && a.symbol);
        this.items.set(list);
        if (list.some(a => !this.shown().includes(a.id))) this.show();
      },
      // The reader carries on working; the next read tries again.
      error: () => {},
    });
  }

  /** Opens the pop-up, from the top bar or because something is new, and remembers what it showed. */
  show(): void {
    if (!this.items().length) return;
    this.open.set(true);
    try { localStorage.setItem(this.key(), JSON.stringify({ day: this.today(), ids: this.items().map(a => a.id) })); } catch { /* storage blocked */ }
  }

  private key(): string { return 'tr.attention.shown.' + this.userId; }
  private today(): string { return new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' }); }

  private shown(): number[] {
    try {
      const s = JSON.parse(localStorage.getItem(this.key()) || 'null');
      return s && s.day === this.today() && Array.isArray(s.ids) ? s.ids : [];
    } catch { return []; }
  }
}
