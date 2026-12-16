import { Component, ElementRef, HostListener, OnDestroy, computed, effect, signal, viewChild } from '@angular/core';
import { NgClass } from '@angular/common';
import { PopBoxService, PopJob } from '../core/services/pop-box.service';
import { AuthService } from '../core/services/auth.service';

type Corner = 'tl' | 'tr' | 'bl' | 'br';
const CORNERS: Corner[] = ['br', 'bl', 'tl', 'tr'];
const MARGIN = 12;

/**
 * Floating progress panel for long jobs (design v5 7.5). Drag it by its head anywhere; on release it
 * snaps to the nearest corner. It can shrink to a pill and remembers corner and size per login in this
 * browser. On a phone (640 px and below) it is a bottom sheet above the bottom bar and does not drag.
 * Keyboard: the corner button moves it to the next corner. Status is a word and an icon, never colour alone.
 */
@Component({
  selector: 'app-pop-box',
  standalone: true,
  imports: [NgClass],
  template: `
    @if (pop.jobs().length) {
      <section #box class="popbox" role="region" aria-label="Running jobs"
               [class.is-pill]="pill()" [class.is-dragging]="dragging()" [style]="position()">
        <div class="popbox-head" (pointerdown)="startDrag($event)">
          <span class="popbox-title">
            @if (pill()) { {{ pop.running().length }} running · {{ lowestPercent() }} }
            @else { Jobs ({{ pop.jobs().length }}) }
          </span>
          @if (!pill()) {
            <button type="button" class="popbox-btn" (click)="nextCorner()" [attr.aria-label]="'Move to another corner'" title="Move to another corner">&#8689;</button>
            <button type="button" class="popbox-btn" (click)="pop.clearFinished()" aria-label="Clear finished jobs" title="Clear finished jobs">&#10003;</button>
          }
          <button type="button" class="popbox-btn" (click)="togglePill()" [attr.aria-expanded]="!pill()"
                  [attr.aria-label]="pill() ? 'Show the job list' : 'Shrink to a small pill'">{{ pill() ? '▲' : '▼' }}</button>
        </div>
        @if (!pill()) {
          <div class="popbox-body">
            @for (j of pop.jobs(); track j.id) {
              <div class="popbox-job">
                <div class="popbox-job-head">
                  <span>{{ j.name }}</span>
                  <span class="mk" [ngClass]="chip(j).cls">{{ chip(j).word }}</span>
                </div>
                <div class="popbox-bar" [class.is-warn]="j.status === 'PARTLY_FAILED' || j.status === 'PAUSED'" [class.is-down]="j.status === 'FAILED'"
                     role="progressbar" [attr.aria-valuenow]="j.percent ?? null" aria-valuemin="0" aria-valuemax="100" [attr.aria-label]="j.name">
                  <i [style.width.%]="j.percent ?? 0"></i>
                </div>
                <div class="popbox-meta">
                  <span>{{ j.percent == null ? 'Size not known yet' : j.percent + '%' }}</span>
                  @if (j.total) { <span>{{ j.done ?? 0 }} of {{ j.total }} rows</span> }
                  @if (j.chunk) { <span>Chunk {{ j.chunk }}</span> }
                  @if (j.etaSec != null && j.status === 'RUNNING') { <span>About {{ eta(j.etaSec) }} left</span> }
                </div>
              </div>
            }
          </div>
        }
      </section>
    }
  `,
})
export class PopBoxComponent implements OnDestroy {
  readonly box = viewChild<ElementRef<HTMLElement>>('box');
  readonly corner = signal<Corner>('br');
  readonly pill = signal(false);
  readonly dragging = signal(false);
  private readonly dragAt = signal<{ x: number; y: number } | null>(null);
  private grab = { dx: 0, dy: 0 };
  private loadedFor: string | null = null;

  readonly lowestPercent = computed(() => {
    const p = this.pop.running().map(j => j.percent).filter((x): x is number => x != null);
    return p.length ? Math.min(...p) + '%' : '...';
  });

  /** Inline position: the drag point while dragging, otherwise the chosen corner. Phones override it in CSS. */
  readonly position = computed(() => {
    const at = this.dragAt();
    if (at) return { left: at.x + 'px', top: at.y + 'px', right: 'auto', bottom: 'auto' };
    const c = this.corner(), bottomGap = `calc(var(--bottomnav-h) + ${MARGIN}px)`;
    return {
      left: c.endsWith('l') ? MARGIN + 'px' : 'auto', right: c.endsWith('r') ? MARGIN + 'px' : 'auto',
      top: c.startsWith('t') ? '4.5rem' : 'auto', bottom: c.startsWith('b') ? (this.wide() ? MARGIN + 'px' : bottomGap) : 'auto',
    };
  });

  constructor(public pop: PopBoxService, private auth: AuthService) {
    // Corner and size are remembered per login (design: "remembers its position per user").
    effect(() => {
      const key = this.storageKey();
      if (key === this.loadedFor) return;
      this.loadedFor = key;
      try {
        const saved = key ? JSON.parse(localStorage.getItem(key) || 'null') : null;
        this.corner.set(CORNERS.includes(saved?.corner) ? saved.corner : 'br');
        this.pill.set(!!saved?.pill);
      } catch { this.corner.set('br'); this.pill.set(false); }
    }, { allowSignalWrites: true });
  }

  private storageKey(): string | null {
    const u = this.auth.currentUser() as { id?: number | string; email?: string } | null;
    const who = u?.id ?? u?.email;
    return who == null ? null : `tr.popbox.${who}`;
  }

  private save(): void {
    const key = this.storageKey();
    if (key) localStorage.setItem(key, JSON.stringify({ corner: this.corner(), pill: this.pill() }));
  }

  private wide(): boolean { return typeof window !== 'undefined' && window.innerWidth >= 1024; }
  private phone(): boolean { return typeof window !== 'undefined' && window.matchMedia('(max-width: 640px)').matches; }

  togglePill(): void { this.pill.update(p => !p); this.save(); }

  nextCorner(): void {
    this.corner.set(CORNERS[(CORNERS.indexOf(this.corner()) + 1) % CORNERS.length]);
    this.save();
  }

  startDrag(e: PointerEvent): void {
    const el = this.box()?.nativeElement;
    if (!el || this.phone() || e.button !== 0 || (e.target as HTMLElement).closest('button')) return;
    const r = el.getBoundingClientRect();
    this.grab = { dx: e.clientX - r.left, dy: e.clientY - r.top };
    this.dragAt.set({ x: r.left, y: r.top });
    this.dragging.set(true);
    e.preventDefault();
  }

  @HostListener('document:pointermove', ['$event'])
  onMove(e: PointerEvent): void {
    if (!this.dragging()) return;
    const el = this.box()?.nativeElement;
    const w = el?.offsetWidth ?? 0, h = el?.offsetHeight ?? 0;
    this.dragAt.set({
      x: Math.min(Math.max(0, e.clientX - this.grab.dx), window.innerWidth - w),
      y: Math.min(Math.max(0, e.clientY - this.grab.dy), window.innerHeight - h),
    });
  }

  @HostListener('document:pointerup')
  @HostListener('document:pointercancel')
  onUp(): void {
    if (!this.dragging()) return;
    const el = this.box()?.nativeElement, at = this.dragAt();
    if (el && at) {
      const cx = at.x + el.offsetWidth / 2, cy = at.y + el.offsetHeight / 2;
      this.corner.set(((cy < window.innerHeight / 2 ? 't' : 'b') + (cx < window.innerWidth / 2 ? 'l' : 'r')) as Corner);
      this.save();
    }
    this.dragging.set(false);
    this.dragAt.set(null);
  }

  chip(j: PopJob): { cls: string; word: string } {
    switch (j.status) {
      case 'RUNNING': return { cls: 'mk-info', word: 'Running' };
      case 'QUEUED': return { cls: 'mk-flat', word: 'Queued' };
      case 'PAUSED': return { cls: 'mk-warn', word: 'Paused' };
      case 'PARTLY_FAILED': return { cls: 'mk-warn', word: 'Partly failed' };
      case 'FAILED': return { cls: 'mk-down', word: 'Failed' };
      case 'DONE': return { cls: 'mk-up', word: 'Done' };
      default: return { cls: 'mk-flat', word: 'Cancelled' };
    }
  }

  eta(sec: number): string {
    if (sec < 60) return Math.max(1, Math.round(sec)) + ' s';
    if (sec < 3600) return Math.round(sec / 60) + ' min';
    return Math.floor(sec / 3600) + ' h ' + Math.round((sec % 3600) / 60) + ' min';
  }

  ngOnDestroy(): void { this.dragging.set(false); }
}
