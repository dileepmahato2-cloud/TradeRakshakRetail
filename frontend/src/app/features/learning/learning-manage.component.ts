import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

/**
 * Courses & Batches (Phase 7): an Institute Admin manages the whole institute; a Facilitator their own courses and
 * the batches they teach (the server decides). Lessons are text or https links; live classes hold a Zoom/Meet link.
 */
@Component({
  selector: 'app-learning-manage',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    .tw{overflow-x:auto} table{width:100%;border-collapse:collapse;font-size:13px;white-space:nowrap}
    th,td{text-align:left;padding:7px 9px;border-bottom:1px solid var(--border)}
    tbody tr.sel{background:rgb(37 99 235 / .07)}
    .grid2{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px}
    .grid3{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px}
    @media (max-width:640px){.grid2,.grid3{grid-template-columns:1fr}}
    label.f{display:block;font-size:13px}
    label.f input,label.f select,label.f textarea{width:100%;margin-top:3px}
    .err{color:var(--tx-dc2626, #DC2626)}
    .pill{font-size:11px;font-weight:700;padding:2px 8px;border-radius:999px;border:1px solid var(--border)}
    .pill.pub{background:var(--bg-0f766e, #0F766E);color:#fff;border-color:var(--bd-0f766e, #0F766E)}
  `],
  template: `
<div class="p-4 sm:p-6 space-y-4">
  <div><h1 class="text-xl font-bold">Courses &amp; Batches</h1><p class="text-sm text-slate-400 mt-1">Build courses, run batches and follow each student's progress.</p></div>
  <div class="flex gap-2 flex-wrap" role="tablist">
    @for (t of tabs; track t.key) { <button role="tab" [attr.aria-selected]="tab === t.key" [class]="tab === t.key ? 'btn-primary' : 'btn-secondary'" (click)="tab = t.key; sel = null">{{ t.label }}</button> }
  </div>
  @if (msg()) { <p class="text-sm" [class.err]="msg().startsWith('⚠')" role="status">{{ msg() }}</p> }

  @if (ov(); as o) {
  @if (tab === 'courses') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">New course</h2>
      <div class="grid3">
        <label class="f">Title *<input class="input" [(ngModel)]="nc.title" maxlength="160"></label>
        <label class="f">Level<select class="input" [(ngModel)]="nc.level"><option>Beginner</option><option>Intermediate</option><option>Advanced</option></select></label>
        <label class="f">Pass mark for tests (%)<input class="input" type="number" min="1" max="100" [(ngModel)]="nc.min_pass_score"></label>
      </div>
      <label class="f">Description<textarea class="input" rows="2" [(ngModel)]="nc.description" maxlength="4000"></textarea></label>
      <label class="text-sm"><input type="checkbox" [(ngModel)]="nc.is_paid"> Paid (only enrolled students can open it)</label>
      <div><button class="btn-primary" [disabled]="!nc.title" (click)="createCourse()">Create course</button></div>
    </div>
    <div class="tcard tw">
      @if (!o.courses.length) { <p class="p-4 text-sm muted">No courses yet.</p> }
      @else { <table><thead><tr><th>Course</th><th>Status</th><th>Lessons</th><th>Tests</th><th>Learners</th><th>Author</th><th></th></tr></thead>
        <tbody>@for (c of o.courses; track c.id) { <tr [class.sel]="sel === c.id"><td>{{ c.title }}</td><td><span class="pill" [class.pub]="c.status === 'published'">{{ c.status === 'published' ? '● Published' : 'Draft' }}</span></td>
          <td>{{ c.lessons }}</td><td>{{ c.tests }}</td><td>{{ c.learners }}</td><td>{{ c.author }}</td><td><button class="btn-secondary text-xs" (click)="openCourse(c.id)">Edit</button></td></tr> }</tbody></table> }
    </div>
    @if (course(); as c) {
      <div class="tcard p-4 space-y-4">
        <div class="flex flex-wrap items-center gap-2">
          <h2 class="font-semibold text-lg">{{ c.course.title }}</h2>
          <span class="pill" [class.pub]="c.course.status === 'published'">{{ c.course.status === 'published' ? '● Published' : 'Draft' }}</span>
          @if (c.course.status !== 'published') { <button class="btn-primary text-xs" (click)="act('/learning/manage/courses/' + c.course.id + '/publish')">Publish</button> }
          @else { <button class="btn-secondary text-xs" (click)="act('/learning/manage/courses/' + c.course.id + '/unpublish')">Back to draft</button> }
        </div>
        <div class="space-y-2">
          <h3 class="font-semibold">Modules and lessons</h3>
          @for (m of c.modules; track m.id) {
            <div class="border border-[color:var(--border)] rounded-lg p-3">
              <div class="flex items-center gap-2"><b>{{ m.title }}</b>@if (!m.lessons.length) { <button class="btn-secondary text-xs" (click)="del('/learning/manage/courses/' + c.course.id + '/modules/' + m.id)">Remove</button> }</div>
              @for (l of m.lessons; track l.id) {
                <div class="flex flex-wrap items-center gap-2 text-sm py-1"><span>{{ l.status === 'published' ? '●' : '○' }} {{ l.title }}</span><span class="text-xs muted">{{ l.content_type }}</span>
                  <button class="btn-secondary text-xs" (click)="editLesson(l, m.id)">Edit</button><button class="btn-secondary text-xs" (click)="del('/learning/manage/courses/' + c.course.id + '/lessons/' + l.id)">Remove</button></div>
              }
            </div>
          }
          <div class="flex gap-2 items-end flex-wrap"><label class="f">New module<input class="input" [(ngModel)]="newModule" maxlength="160"></label><button class="btn-secondary" [disabled]="!newModule" (click)="addModule()">Add module</button></div>
        </div>
        @if (c.modules.length) {
          <div class="border border-[color:var(--border)] rounded-lg p-3 space-y-2">
            <h3 class="font-semibold">{{ ls.id ? 'Edit lesson' : 'New lesson' }}</h3>
            <div class="grid3">
              <label class="f">Module *<select class="input" [(ngModel)]="ls.topic_id">@for (m of c.modules; track m.id) { <option [ngValue]="m.id">{{ m.title }}</option> }</select></label>
              <label class="f">Title *<input class="input" [(ngModel)]="ls.title" maxlength="160"></label>
              <label class="f">Type<select class="input" [(ngModel)]="ls.content_type"><option value="TEXT">Text</option><option value="VIDEO">Video link</option><option value="PDF">PDF link</option><option value="IMAGE">Image link</option></select></label>
            </div>
            @if (ls.content_type === 'VIDEO' || ls.content_type === 'IMAGE') { <label class="f">Link (https://) *<input class="input" [(ngModel)]="ls.content_url"></label> }
            @if (ls.content_type === 'PDF') { <label class="f">PDF link (https://) *<input class="input" [(ngModel)]="ls.pdf_url"></label> }
            <label class="f">Text{{ ls.content_type === 'TEXT' ? ' *' : '' }}<textarea class="input" rows="4" [(ngModel)]="ls.content_text" maxlength="20000"></textarea></label>
            <div class="grid3">
              <label class="f">Minutes<input class="input" type="number" min="0" [(ngModel)]="ls.duration_minutes"></label>
              <label class="f">Order<input class="input" type="number" [(ngModel)]="ls.display_order"></label>
              <label class="text-sm self-end"><input type="checkbox" [(ngModel)]="ls.published"> Published</label>
            </div>
            <div class="flex gap-2"><button class="btn-primary" (click)="saveLesson()">{{ ls.id ? 'Save lesson' : 'Add lesson' }}</button>@if (ls.id) { <button class="btn-secondary" (click)="resetLesson()">Cancel</button> }</div>
          </div>
        }
        <div class="space-y-2">
          <h3 class="font-semibold">Tests</h3>
          @for (t of c.tests; track t.id) {
            <div class="border border-[color:var(--border)] rounded-lg p-3 space-y-2">
              <div class="flex flex-wrap items-center gap-2"><b>{{ t.title }}</b><span class="text-xs muted">{{ t.time_limit_mins }} min · pass {{ t.pass_score }}% · {{ t.max_attempts }} attempts · {{ t.questions }} questions</span>
                <span class="pill" [class.pub]="t.status === 'published'">{{ t.status === 'published' ? '● Published' : 'Draft' }}</span>
                <button class="btn-secondary text-xs" (click)="publishTest(t, t.status !== 'published')">{{ t.status === 'published' ? 'Unpublish' : 'Publish' }}</button></div>
              @for (q of t.items; track q.id; let i = $index) { <div class="text-sm flex gap-2 items-start"><span>{{ i + 1 }}. {{ q.question_text }}</span><button class="btn-secondary text-xs" (click)="del('/learning/manage/courses/' + c.course.id + '/questions/' + q.id)">Remove</button></div> }
              <details><summary class="text-sm cursor-pointer">Add a question</summary>
                <div class="space-y-2 mt-2">
                  <label class="f">Question *<textarea class="input" rows="2" [(ngModel)]="qd.question_text"></textarea></label>
                  @for (o of qd.options; track $index; let j = $index) { <label class="text-sm flex gap-2 items-center"><input type="radio" name="correct{{ t.id }}" [value]="j" [(ngModel)]="qd.correct" [attr.aria-label]="'Option ' + (j + 1) + ' is correct'"><input class="input flex-1" [(ngModel)]="qd.options[j]" [placeholder]="'Option ' + (j + 1)"></label> }
                  <div class="grid3"><label class="f">Marks<input class="input" type="number" min="1" max="10" [(ngModel)]="qd.marks"></label><label class="f">Chart symbol (optional)<input class="input" [(ngModel)]="qd.chart_symbol" maxlength="30"></label></div>
                  <label class="f">Explanation<input class="input" [(ngModel)]="qd.explanation"></label>
                  <button class="btn-primary text-xs" (click)="addQuestion(t.id)">Add question</button>
                </div></details>
            </div>
          }
          <div class="grid3 items-end"><label class="f">New test<input class="input" [(ngModel)]="nt.title" maxlength="160"></label><label class="f">Minutes<input class="input" type="number" min="1" [(ngModel)]="nt.time_limit_mins"></label><label class="f">Attempts<input class="input" type="number" min="1" max="10" [(ngModel)]="nt.max_attempts"></label></div>
          <button class="btn-secondary" [disabled]="!nt.title" (click)="addTest()">Add test</button>
        </div>
      </div>
    }
  }

  @if (tab === 'batches') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">New batch</h2>
      <div class="grid3">
        <label class="f">Name *<input class="input" [(ngModel)]="nb.name" maxlength="120"></label>
        <label class="f">Course *<select class="input" [(ngModel)]="nb.course_id">@for (c of o.courses; track c.id) { <option [ngValue]="c.id">{{ c.title }}</option> }</select></label>
        @if (o.institute_admin) { <label class="f">Facilitator<select class="input" [(ngModel)]="nb.trainer_id">@for (f of o.facilitators; track f.id) { <option [ngValue]="f.id">{{ f.name }}</option> }</select></label> }
        <label class="f">Start *<input class="input" type="date" [(ngModel)]="nb.start_date"></label>
        <label class="f">End *<input class="input" type="date" [(ngModel)]="nb.end_date"></label>
        <label class="f">Seats<input class="input" type="number" min="1" [(ngModel)]="nb.max_seats"></label>
        <label class="f">Mode<select class="input" [(ngModel)]="nb.mode"><option>ONLINE</option><option>OFFLINE</option><option>HYBRID</option></select></label>
        <label class="f">Fee (₹, for records)<input class="input" type="number" min="0" [(ngModel)]="nb.fee"></label>
      </div>
      <button class="btn-primary" [disabled]="!nb.name || !nb.course_id || !nb.start_date || !nb.end_date" (click)="createBatch()">Create batch</button>
    </div>
    <div class="tcard tw">
      @if (!o.batches.length) { <p class="p-4 text-sm muted">No batches yet.</p> }
      @else { <table><thead><tr><th>Batch</th><th>Code</th><th>Course</th><th>Facilitator</th><th>Dates</th><th>Seats</th><th></th></tr></thead>
        <tbody>@for (b of o.batches; track b.id) { <tr [class.sel]="sel === b.id"><td>{{ b.name }}</td><td>{{ b.batch_code }}</td><td>{{ b.course }}</td><td>{{ b.trainer }}</td><td>{{ b.start_date || '—' }} → {{ b.end_date || '—' }}</td>
          <td>{{ b.enrolled }} / {{ b.max_seats }}</td><td><button class="btn-secondary text-xs" (click)="openBatch(b.id)">Students &amp; progress</button></td></tr> }</tbody></table> }
    </div>
    @if (bs(); as s) {
      <div class="tcard p-4 space-y-3">
        <h2 class="font-semibold">Students</h2>
        <div class="flex flex-wrap gap-2 items-end">
          <label class="f min-w-[240px]">Add students<select class="input" multiple size="5" [(ngModel)]="pick">@for (a of s.available; track a.id) { <option [ngValue]="a.id">{{ a.name }} · {{ a.tr_user_id }}</option> }</select></label>
          <button class="btn-primary" [disabled]="!pick.length" (click)="enrol()">Enrol selected</button>
        </div>
        @if (pr(); as p) {
          <div class="tw"><table><thead><tr><th>Student</th><th>Lessons</th><th>Best test</th><th>Attempts</th><th>Certificate</th><th>Paper trades</th><th>Closed P/L (recorded)</th><th></th></tr></thead>
            <tbody>@for (r of p.rows; track r.id) { <tr><td>{{ r.name }} <span class="text-xs muted">{{ r.tr_user_id }}</span></td><td>{{ r.lessons_done }} / {{ p.lessons_total }}</td>
              <td>{{ r.best_score != null ? r.best_score + '%' : '—' }}</td><td>{{ r.attempts }}</td><td>{{ r.certificate ? '✓ ' + r.certificate : '—' }}</td>
              <td>{{ r.paper_trades }} ({{ r.paper_closed }} closed)</td><td>{{ r.paper_pnl != null ? (r.paper_pnl | number:'1.2-2') : '—' }}</td>
              <td class="whitespace-nowrap"><button class="btn-secondary text-xs" (click)="openJournal(r.id)">Journal</button> <button class="btn-secondary text-xs" (click)="unenrol(r.id)">Remove</button></td></tr> }</tbody></table></div>
        }
      </div>
    }
    @if (jr(); as j) {
      <div class="tcard p-4 space-y-3">
        <h2 class="font-semibold">{{ j.student.name }}: trade journal (read-only)</h2>
        <div class="tw">@if (!j.entries.length) { <p class="text-sm muted">No journal entries yet.</p> } @else { <table><thead><tr><th>#</th><th>Date</th><th>Symbol</th><th>Type</th><th>Mode</th><th>Qty</th><th>Buy</th><th>Sell</th><th>Net P/L</th><th>Outcome</th><th>Remarks</th><th></th></tr></thead>
          <tbody>@for (e of j.entries; track e.id) { <tr><td>{{ e.id }}</td><td>{{ e.created_at }}</td><td>{{ e.symbol }}</td><td>{{ e.trade_type }}</td><td>{{ e.trading_mode }}</td><td>{{ e.quantity }}</td><td>{{ e.buy_price }}</td><td>{{ e.sell_price }}</td>
            <td>{{ e.net_profit_loss }}</td><td>{{ e.outcome }}</td><td>{{ e.user_remarks }}</td><td><button class="btn-secondary text-xs" (click)="commentOn = e.id">Comment</button></td></tr> }</tbody></table> }</div>
        <label class="f">Comment {{ commentOn ? 'on entry #' + commentOn : 'on the journal' }}<textarea class="input" rows="2" [(ngModel)]="commentText" maxlength="2000"></textarea></label>
        <div class="flex gap-2"><button class="btn-primary" [disabled]="!commentText.trim()" (click)="sendComment()">Add comment</button>@if (commentOn) { <button class="btn-secondary" (click)="commentOn = null">On the whole journal</button> }</div>
        @for (m of j.comments; track m.id) { <div class="text-sm border-t border-[color:var(--border)] pt-2"><span class="text-xs muted">{{ m.author }} · {{ m.created_at | date:'d MMM, HH:mm' }}{{ m.journal_id ? ' · #' + m.journal_id : '' }}</span><div class="whitespace-pre-wrap">{{ m.body }}</div></div> }
      </div>
    }
  }

  @if (tab === 'classes') {
    <div class="tcard p-4 space-y-3">
      <h2 class="font-semibold">New live class</h2>
      <div class="grid3">
        <label class="f">Batch *<select class="input" [(ngModel)]="lc.batch_id">@for (b of o.batches; track b.id) { <option [ngValue]="b.id">{{ b.name }}</option> }</select></label>
        <label class="f">Title *<input class="input" [(ngModel)]="lc.title" maxlength="160"></label>
        <label class="f">Date and time *<input class="input" type="datetime-local" [(ngModel)]="lc.scheduled_at"></label>
        <label class="f">Minutes<input class="input" type="number" min="15" [(ngModel)]="lc.duration_minutes"></label>
        <label class="f">Zoom or Meet link *<input class="input" [(ngModel)]="lc.join_url" placeholder="https://"></label>
        <label class="f">Recording link (after the class)<input class="input" [(ngModel)]="lc.recording_url" placeholder="https://"></label>
      </div>
      <p class="text-xs muted">TradeRakshak does not host the class: students open your Zoom or Google Meet link.</p>
      <button class="btn-primary" [disabled]="!lc.batch_id || !lc.title || !lc.join_url || !lc.scheduled_at" (click)="saveClass()">{{ lc.id ? 'Save class' : 'Add class' }}</button>
    </div>
    <div class="tcard tw">
      @if (!o.live_classes.length) { <p class="p-4 text-sm muted">No classes yet.</p> }
      @else { <table><thead><tr><th>When</th><th>Class</th><th>Batch</th><th>Link</th><th>Recording</th><th>Status</th><th></th></tr></thead>
        <tbody>@for (k of o.live_classes; track k.id) { <tr><td>{{ k.scheduled_at }}</td><td>{{ k.title }}</td><td>{{ k.batch }}</td><td><a [href]="k.join_url" target="_blank" rel="noopener noreferrer" class="underline">{{ k.platform }} ↗</a></td>
          <td>{{ k.recording_url ? '✓ added' : '—' }}</td><td>{{ k.status }}</td><td><button class="btn-secondary text-xs" (click)="editClass(k)">Edit</button></td></tr> }</tbody></table> }
    </div>
  }
  }
</div>`
})
export class LearningManageComponent implements OnInit {
  readonly tabs = [{ key: 'courses', label: 'Courses' }, { key: 'batches', label: 'Batches' }, { key: 'classes', label: 'Live classes' }];
  tab = 'courses'; sel: number | null = null;
  ov = signal<any>(null); course = signal<any>(null); bs = signal<any>(null); pr = signal<any>(null); jr = signal<any>(null); msg = signal('');
  nc: any = { level: 'Beginner', min_pass_score: 60, is_paid: false }; newModule = ''; ls: any = {}; nt: any = { time_limit_mins: 20, max_attempts: 3 };
  qd: any = this.blankQ(); nb: any = { max_seats: 30, mode: 'ONLINE' }; lc: any = { duration_minutes: 60 }; pick: number[] = []; batchId = 0;
  commentOn: number | null = null; commentText = ''; studentId = 0;
  constructor(private api: ApiService) {}
  ngOnInit() { this.load(); this.resetLesson(); }
  private ok(r: any) { this.msg.set(r?.message || 'Saved.'); }
  private fail = (e: any) => this.msg.set('⚠ ' + (e?.error?.message || 'That did not work.'));
  load() { this.api.get<any>('/learning/manage/overview').subscribe({ next: r => this.ov.set(r.data), error: this.fail }); }
  createCourse() { this.api.post<any>('/learning/manage/courses', this.nc).subscribe({ next: r => { this.ok(r); this.nc = { level: 'Beginner', min_pass_score: 60, is_paid: false }; this.course.set(r.data); this.sel = r.data.course.id; this.resetLesson(); this.load(); }, error: this.fail }); }
  openCourse(id: number) { this.sel = id; this.api.get<any>(`/learning/manage/courses/${id}`).subscribe({ next: r => { this.course.set(r.data); this.resetLesson(); }, error: this.fail }); }
  private cid() { return this.course()?.course?.id; }
  private after(r: any) { this.ok(r); this.course.set(r.data); this.load(); }
  act(path: string) { this.api.post<any>(path, {}).subscribe({ next: r => this.after(r), error: this.fail }); }
  del(path: string) { this.api.delete<any>(path).subscribe({ next: r => this.after(r), error: this.fail }); }
  addModule() { this.api.post<any>(`/learning/manage/courses/${this.cid()}/modules`, { title: this.newModule, display_order: (this.course()?.modules?.length || 0) + 1 }).subscribe({ next: r => { this.newModule = ''; this.after(r); this.resetLesson(); }, error: this.fail }); }
  resetLesson() { const m = this.course()?.modules; this.ls = { topic_id: m?.length ? m[m.length - 1].id : null, content_type: 'TEXT', published: true, display_order: 0, duration_minutes: 0 }; }
  editLesson(l: any, topic: number) { this.ls = { ...l, topic_id: topic, published: l.status === 'published' }; }
  saveLesson() {
    const path = `/learning/manage/courses/${this.cid()}/lessons` + (this.ls.id ? '/' + this.ls.id : '');
    (this.ls.id ? this.api.put<any>(path, this.ls) : this.api.post<any>(path, this.ls)).subscribe({ next: r => { this.after(r); this.resetLesson(); }, error: this.fail });
  }
  addTest() { this.api.post<any>(`/learning/manage/courses/${this.cid()}/tests`, { ...this.nt, pass_score: this.course()?.course?.min_pass_score }).subscribe({ next: r => { this.nt = { time_limit_mins: 20, max_attempts: 3 }; this.after(r); }, error: this.fail }); }
  publishTest(t: any, on: boolean) { this.api.put<any>(`/learning/manage/courses/${this.cid()}/tests/${t.id}`, { ...t, published: on, show_answers: t.show_answers === 1 }).subscribe({ next: r => this.after(r), error: this.fail }); }
  blankQ() { return { question_text: '', options: ['', '', '', ''], correct: 0, marks: 1, explanation: '', chart_symbol: '' }; }
  addQuestion(tid: number) { this.api.post<any>(`/learning/manage/courses/${this.cid()}/tests/${tid}/questions`, this.qd).subscribe({ next: r => { this.qd = this.blankQ(); this.after(r); }, error: this.fail }); }
  createBatch() { this.api.post<any>('/learning/manage/batches', this.nb).subscribe({ next: r => { this.ok(r); this.ov.set(r.data); this.nb = { max_seats: 30, mode: 'ONLINE' }; }, error: this.fail }); }
  openBatch(id: number) {
    this.sel = id; this.batchId = id; this.jr.set(null);
    this.api.get<any>(`/learning/manage/batches/${id}/students`).subscribe({ next: r => this.bs.set(r.data), error: this.fail });
    this.api.get<any>(`/learning/manage/batches/${id}/progress`).subscribe({ next: r => this.pr.set(r.data) });
  }
  enrol() { this.api.post<any>(`/learning/manage/batches/${this.batchId}/students`, { user_ids: this.pick }).subscribe({ next: r => { this.ok(r); this.pick = []; this.openBatch(this.batchId); this.load(); }, error: this.fail }); }
  unenrol(sid: number) { this.api.delete<any>(`/learning/manage/batches/${this.batchId}/students/${sid}`).subscribe({ next: r => { this.ok(r); this.openBatch(this.batchId); this.load(); }, error: this.fail }); }
  openJournal(sid: number) { this.studentId = sid; this.commentOn = null; this.api.get<any>(`/learning/manage/journal/${sid}`).subscribe({ next: r => this.jr.set(r.data), error: this.fail }); }
  sendComment() { this.api.post<any>(`/learning/manage/journal/${this.studentId}/comments`, { body: this.commentText, journal_id: this.commentOn }).subscribe({ next: r => { this.ok(r); this.commentText = ''; this.jr.set(r.data); }, error: this.fail }); }
  editClass(k: any) { this.lc = { ...k, scheduled_at: String(k.scheduled_at || '').replace(' ', 'T').slice(0, 16) }; }
  saveClass() {
    const path = '/learning/manage/live-classes' + (this.lc.id ? '/' + this.lc.id : '');
    (this.lc.id ? this.api.put<any>(path, this.lc) : this.api.post<any>(path, this.lc)).subscribe({ next: r => { this.ok(r); this.ov.set(r.data); this.lc = { duration_minutes: 60 }; }, error: this.fail });
  }
}
