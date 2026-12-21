import { Component, OnDestroy, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { ApiService } from '../../core/services/api.service';
import { environment } from '../../../environments/environment';

/**
 * My Learning (Phase 7): the student's courses, lessons, timed tests, live classes, certificates and facilitator
 * comments. Lessons are links and text; TradeRakshak does not stream video. The timer is shown here but kept by the server.
 */
@Component({
  selector: 'app-my-learning',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .cards{display:grid;grid-template-columns:repeat(auto-fill,minmax(260px,1fr));gap:12px}
    .card{padding:14px 16px;cursor:pointer}
    .bar{height:8px;border-radius:999px;background:var(--border);overflow:hidden}
    .bar>span{display:block;height:100%;background:var(--primary)}
    .les{display:flex;gap:10px;align-items:flex-start;padding:10px 0;border-bottom:1px solid var(--border)}
    .les:last-child{border-bottom:0}
    .done{font-size:11.5px;font-weight:700;padding:2px 8px;border-radius:999px;white-space:nowrap;border:1px solid var(--border)}
    .done.y{background:var(--bg-0f766e, #0F766E);color:#fff;border-color:var(--bd-0f766e, #0F766E)}
    .err{color:var(--tx-dc2626, #DC2626)}.okc{color:var(--tx-0f766e, #0F766E)}
    .timer{font-variant-numeric:tabular-nums;font-weight:700}
    .q{padding:12px 0;border-bottom:1px solid var(--border)}
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border)}
    .cert{max-width:760px;margin:0 auto;padding:40px 32px;text-align:center;border:3px double var(--border-strong)}
    @media print { .no-print{display:none !important} .cert{border-color:var(--bd-000000, #000)} }
  `],
  template: `
<div class="p-4 sm:p-6 space-y-5">
  @if (view === 'home') {
    <div><h1 class="text-xl font-bold">My Learning</h1><p class="text-sm text-slate-400 mt-1">Your courses, classes and certificates.</p></div>
    @if (error()) { <p class="text-sm err" role="alert">⚠ {{ error() }}</p> }
    @if (home(); as h) {
      @if (!h.courses.length) { <div class="tcard p-4 text-sm muted">No courses yet. Your institute adds you to a batch, and its course appears here.</div> }
      <div class="cards">
        @for (c of h.courses; track c.id) {
          <div class="tcard card" tabindex="0" role="button" (click)="open(c.id)" (keydown.enter)="open(c.id)">
            <div class="font-semibold">{{ c.title }}</div>
            <div class="text-xs muted mt-1">{{ c.level }}{{ c.batch ? ' · ' + c.batch : '' }}</div>
            <div class="bar mt-3" role="progressbar" [attr.aria-valuenow]="pct(c)" aria-valuemin="0" aria-valuemax="100"><span [style.width.%]="pct(c)"></span></div>
            <div class="text-xs mt-1">{{ c.done }} of {{ c.lessons }} lessons · {{ pct(c) }}%{{ c.certificate ? ' · ✓ Certificate' : '' }}</div>
          </div>
        }
      </div>
      <div class="tcard p-4">
        <h2 class="font-semibold mb-2">Live classes</h2>
        @if (!h.classes.length) { <p class="text-sm muted">No classes scheduled.</p> }
        <div class="tw">@if (h.classes.length) { <table><thead><tr><th>When</th><th>Class</th><th>Batch</th><th>Join</th><th>Recording</th></tr></thead>
          <tbody>@for (k of h.classes; track k.id) { <tr><td>{{ k.scheduled_at }}</td><td>{{ k.title }}</td><td>{{ k.batch }}</td>
            <td><a [href]="k.join_url" target="_blank" rel="noopener noreferrer" class="underline">{{ k.platform === 'ZOOM' ? 'Zoom' : k.platform === 'MEET' ? 'Google Meet' : 'Join' }} ↗</a></td>
            <td>@if (k.recording_url) { <a [href]="k.recording_url" target="_blank" rel="noopener noreferrer" class="underline">Watch ↗</a> } @else { — }</td></tr> }</tbody></table> }</div>
      </div>
      <div class="tcard p-4">
        <h2 class="font-semibold mb-2">Certificates</h2>
        @if (!h.certificates.length) { <p class="text-sm muted">Finish every lesson and pass every test of a course to get its certificate.</p> }
        @for (c of h.certificates; track c.id) { <div class="flex flex-wrap gap-3 items-center py-1"><span>✓ {{ c.title }}</span><span class="text-xs muted">{{ c.certificate_number }} · {{ c.issued_at }}</span><button class="btn-secondary text-xs" (click)="showCert(c.id)">View / print</button></div> }
      </div>
      @if (h.comments.length) {
        <div class="tcard p-4">
          <h2 class="font-semibold mb-2">Comments on your journal</h2>
          @for (m of h.comments; track m.id) { <div class="py-2 border-b border-[color:var(--border)] last:border-0"><div class="text-xs muted">{{ m.author }} · {{ m.created_at | date:'d MMM, HH:mm' }}{{ m.journal_id ? ' · on entry #' + m.journal_id : '' }}</div><div class="text-sm whitespace-pre-wrap">{{ m.body }}</div></div> }
        </div>
      }
    }
  }

  @if (view === 'course' && course(); as c) {
    <button class="btn-secondary no-print" (click)="back()">‹ My Learning</button>
    <div><h1 class="text-xl font-bold">{{ c.course.title }}</h1><p class="text-sm text-slate-400 mt-1 whitespace-pre-wrap">{{ c.course.description }}</p></div>
    @if (msg()) { <p class="text-sm" role="status">{{ msg() }}</p> }
    @if (c.certificate) { <div class="tcard p-3 okc text-sm">✓ Course complete. Certificate {{ c.certificate.certificate_number }} <button class="btn-secondary text-xs ml-2" (click)="showCert(c.certificate.id)">View / print</button></div> }
    @for (m of c.modules; track m.id) {
      <div class="tcard p-4">
        <h2 class="font-semibold">{{ m.title }}</h2>
        @if (m.description) { <p class="text-sm muted">{{ m.description }}</p> }
        @for (l of m.lessons; track l.id) {
          <div class="les">
            <span class="done" [class.y]="l.completed">{{ l.completed ? '✓ Done' : 'To do' }}</span>
            <div class="flex-1 min-w-0">
              <button class="font-medium text-left underline-offset-2 hover:underline" (click)="lesson = lesson?.id === l.id ? null : l">{{ l.title }}</button>
              <span class="text-xs muted"> · {{ l.content_type === 'VIDEO' ? 'Video' : l.content_type === 'PDF' ? 'PDF' : l.content_type === 'IMAGE' ? 'Image' : 'Reading' }}{{ l.duration_minutes ? ' · ' + l.duration_minutes + ' min' : '' }}</span>
              @if (lesson?.id === l.id) {
                <div class="mt-2 space-y-2">
                  @if (l.content_text) { <div class="text-sm whitespace-pre-wrap">{{ l.content_text }}</div> }
                  @if (l.content_url) { <a [href]="l.content_url" target="_blank" rel="noopener noreferrer" class="btn-secondary text-xs">{{ l.content_type === 'VIDEO' ? 'Open the video' : 'Open the link' }} ↗</a> }
                  @if (l.pdf_url) { <a [href]="l.pdf_url" target="_blank" rel="noopener noreferrer" class="btn-secondary text-xs ml-2">Open the PDF ↗</a> }
                  @if (!l.completed) { <div><button class="btn-primary text-xs" (click)="complete(l.id)">Mark as done</button></div> }
                </div>
              }
            </div>
          </div>
        }
      </div>
    }
    @if (c.tests.length) {
      <div class="tcard p-4">
        <h2 class="font-semibold mb-2">Tests</h2>
        <div class="tw"><table><thead><tr><th>Test</th><th>Time</th><th>Pass mark</th><th>Attempts</th><th>Best</th><th></th></tr></thead>
        <tbody>@for (t of c.tests; track t.id) { <tr><td>{{ t.title }}</td><td>{{ t.time_limit_mins }} min</td><td>{{ t.pass_score }}%</td><td>{{ t.attempts }} of {{ t.max_attempts }}</td>
          <td>{{ t.best != null ? t.best + '%' : '—' }} {{ t.passed ? '✓ Passed' : '' }}</td>
          <td>@if (t.attempts < t.max_attempts) { <button class="btn-primary text-xs" (click)="start(t.id)">{{ t.attempts ? 'Try again' : 'Start' }}</button> }</td></tr> }</tbody></table></div>
      </div>
    }
  }

  @if (view === 'test' && test(); as t) {
    <div class="flex flex-wrap items-center justify-between gap-2 sticky top-0 py-2 z-10" style="background:var(--surface)">
      <h1 class="text-lg font-bold">{{ t.title }}</h1>
      <span class="timer" [class.err]="left() < 60" role="timer" aria-live="off">⏱ {{ clock() }}</span>
    </div>
    @for (q of t.questions; track q.id; let i = $index) {
      <fieldset class="q">
        <legend class="font-medium">{{ i + 1 }}. {{ q.question_text }} <span class="text-xs muted">({{ q.marks }} mark{{ q.marks > 1 ? 's' : '' }})</span></legend>
        @if (q.chart_symbol) { <p class="text-xs muted">Chart: {{ q.chart_symbol }} (stored prices, read at your data cut-off)</p> }
        @for (o of q.options; track $index; let j = $index) {
          <label class="block text-sm py-1"><input type="radio" [name]="'q' + q.id" [value]="j" [(ngModel)]="answers[q.id]"> {{ o }}</label>
        }
      </fieldset>
    }
    <button class="btn-primary" [disabled]="busy()" (click)="submit()">Submit answers</button>
  }

  @if (view === 'result' && result(); as r) {
    <div class="tcard p-4 space-y-2">
      <h1 class="text-lg font-bold">{{ r.passed ? '✓ Passed' : '✗ Not passed' }}</h1>
      <p class="text-sm">Score {{ r.score }} of {{ r.max }} ({{ r.pct }}%). Pass mark {{ r.pass_score }}%.</p>
      @if (r.late) { <p class="text-sm err">⚠ The time ran out before the answers arrived, so this attempt scores 0.</p> }
      @if (r.certificate) { <p class="text-sm okc">✓ Course complete: certificate {{ r.certificate.certificate_number }} issued.</p> }
    </div>
    @for (q of r.review; track q.id; let i = $index) {
      <div class="q">
        <div class="font-medium">{{ i + 1 }}. {{ q.question_text }} <span [class]="q.correct ? 'okc' : 'err'">{{ q.correct ? '✓ Right' : '✗ Wrong' }}</span></div>
        @if (q.correct_answer != null) { <div class="text-sm">Answer: {{ q.options[q.correct_answer] }}</div> }
        @if (q.explanation) { <div class="text-sm muted">{{ q.explanation }}</div> }
      </div>
    }
    <button class="btn-secondary" (click)="open(courseId)">Back to the course</button>
  }

  @if (view === 'cert' && cert(); as c) {
    <div class="flex gap-2 no-print"><button class="btn-secondary" (click)="back()">‹ Back</button><button class="btn-secondary" (click)="pdf()">⤓ Download PDF</button><button class="btn-primary" (click)="print()">Print</button></div>
    <div class="cert space-y-4">
      <div class="text-sm uppercase tracking-widest muted">Certificate of completion</div>
      <div class="text-lg">{{ c.institute }}</div>
      <div class="text-3xl font-bold">{{ c.learner }}</div>
      <div>has completed the course</div>
      <div class="text-2xl font-semibold">{{ c.title }}</div>
      <div class="text-sm">Issued {{ c.issued_at }}{{ c.final_score != null ? ' · Average test score ' + (c.final_score | number:'1.0-1') + '%' : '' }}</div>
      <div class="text-xs muted">Certificate {{ c.certificate_number }} · Verification code {{ c.verification_token }}</div>
      <div class="text-xs muted">An educational course certificate. It is not a SEBI registration or a licence to give investment advice.</div>
    </div>
  }
</div>`
})
export class MyLearningComponent implements OnInit, OnDestroy {
  view: 'home' | 'course' | 'test' | 'result' | 'cert' = 'home';
  home = signal<any>(null); course = signal<any>(null); test = signal<any>(null); result = signal<any>(null); cert = signal<any>(null);
  error = signal(''); msg = signal(''); busy = signal(false); left = signal(0);
  lesson: any = null; answers: Record<string, number> = {}; courseId = 0;
  private timer?: ReturnType<typeof setInterval>; private deadline = 0; private prev: 'home' | 'course' = 'home';
  certId = 0;
  constructor(private api: ApiService, private http: HttpClient) {}
  ngOnInit() { this.loadHome(); }
  ngOnDestroy() { this.stopTimer(); }
  loadHome() { this.api.get<any>('/learning/my').subscribe({ next: r => this.home.set(r.data), error: e => this.error.set(e?.error?.message || 'Your courses could not be loaded.') }); }
  pct(c: any) { return c.lessons ? Math.round(c.done * 100 / c.lessons) : 0; }
  back() { this.view = this.prev; this.prev === 'home' ? this.loadHome() : this.open(this.courseId); }
  open(id: number) {
    this.courseId = id; this.msg.set(''); this.stopTimer();
    this.api.get<any>(`/learning/my/courses/${id}`).subscribe({ next: r => { this.course.set(r.data); this.view = 'course'; this.prev = 'home'; }, error: e => this.error.set(e?.error?.message || 'That course is not open to you.') });
  }
  complete(id: number) {
    this.api.post<any>(`/learning/my/lessons/${id}/complete`, {}).subscribe({ next: r => { this.course.set(r.data); this.lesson = null; this.msg.set(r.data.certificate ? 'Course complete: your certificate is ready.' : 'Marked done.'); } });
  }
  start(id: number) {
    this.api.post<any>(`/learning/my/tests/${id}/start`, {}).subscribe({
      next: r => { this.test.set(r.data); this.answers = {}; this.view = 'test'; this.deadline = Date.now() + r.data.seconds * 1000; this.tick(); this.timer = setInterval(() => this.tick(), 1000); },
      error: e => this.msg.set('⚠ ' + (e?.error?.message || 'The test could not start.')) });
  }
  private tick() { const s = Math.max(0, Math.round((this.deadline - Date.now()) / 1000)); this.left.set(s); if (s === 0) { this.stopTimer(); this.submit(); } }
  private stopTimer() { if (this.timer) { clearInterval(this.timer); this.timer = undefined; } }
  clock() { const s = this.left(); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; }
  submit() {
    const t = this.test(); if (!t || this.busy()) return;
    this.busy.set(true); this.stopTimer();
    this.api.post<any>(`/learning/my/attempts/${t.attempt_id}/submit`, { answers: this.answers }).subscribe({
      next: r => { this.busy.set(false); this.result.set(r.data); this.view = 'result'; },
      error: e => { this.busy.set(false); this.msg.set('⚠ ' + (e?.error?.message || 'The answers could not be sent.')); this.open(this.courseId); } });
  }
  showCert(id: number) {
    this.prev = this.view === 'course' ? 'course' : 'home';
    this.api.get<any>(`/learning/certificates/${id}`).subscribe({ next: r => { this.cert.set(r.data); this.certId = id; this.view = 'cert'; } });
  }
  print() { window.print(); }
  /** The PDF needs the sign-in header, so it is fetched and saved rather than opened as a plain link. */
  pdf() {
    const id = this.certId; if (!id) return;
    this.http.get(`${environment.apiUrl}/learning/certificates/${id}/pdf`, { responseType: 'blob' }).subscribe({
      next: b => { const a = document.createElement('a'); a.href = URL.createObjectURL(b); a.download = `certificate-${id}.pdf`; a.click(); URL.revokeObjectURL(a.href); },
      error: () => alert('The PDF could not be made. Try Print instead.') });
  }
}
