import { Injectable, computed, signal } from '@angular/core';

/** One long-running job shown in the pop box (design v5 7.5). Screens push and update these; nothing is fetched here. */
export interface PopJob {
  id: string;
  name: string;
  status: 'QUEUED' | 'RUNNING' | 'PAUSED' | 'PARTLY_FAILED' | 'FAILED' | 'DONE' | 'CANCELLED';
  /** 0-100, or null while the size is not known yet. */
  percent: number | null;
  done?: number;
  total?: number;
  chunk?: string;
  /** Seconds left, or null when unknown. */
  etaSec?: number | null;
}

/** The jobs the floating pop box lists. Finished jobs stay until the user closes them. */
@Injectable({ providedIn: 'root' })
export class PopBoxService {
  private readonly list = signal<PopJob[]>([]);
  readonly jobs = this.list.asReadonly();
  readonly running = computed(() => this.list().filter(j => j.status === 'RUNNING' || j.status === 'QUEUED' || j.status === 'PAUSED'));

  upsert(job: PopJob): void {
    this.list.update(all => {
      const i = all.findIndex(j => j.id === job.id);
      if (i < 0) return [...all, job];
      const next = all.slice();
      next[i] = { ...all[i], ...job };
      return next;
    });
  }

  remove(id: string): void { this.list.update(all => all.filter(j => j.id !== id)); }

  /** Clears finished, failed and cancelled jobs; running ones stay. */
  clearFinished(): void { this.list.update(all => all.filter(j => ['QUEUED', 'RUNNING', 'PAUSED'].includes(j.status))); }
}
