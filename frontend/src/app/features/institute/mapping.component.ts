import { Component, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { AccessService } from '../../core/services/access.service';
import { ApiService } from '../../core/services/api.service';
import { PEOPLE_STYLES } from './shared';

/** Which facilitator looks after which student, for many students at once, and how that changed. */
@Component({
  selector: 'app-mapping',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [PEOPLE_STYLES],
  template: `
<div class="p-4 sm:p-6">
  <p class="text-sm text-slate-400 mb-4">A student belongs to one facilitator at a time. The facilitator sees the student and their sign-ins, nothing else.</p>
  <div class="tabs" role="tablist">
    <button class="tab" role="tab" [class.on]="tab() === 'students'" (click)="open('students')">Students</button>
    <button class="tab" role="tab" [class.on]="tab() === 'history'" (click)="open('history')">History</button>
  </div>
  @if (error()) { <div class="card mb-4 text-sm text-red-400" role="alert">{{ error() }}</div> }
  @if (message()) { <div class="card mb-4 text-sm text-green-400" role="status">{{ message() }}</div> }

  <form class="card mb-4 bar" (ngSubmit)="load(0)">
    <label>Search<input class="input" name="search" [(ngModel)]="search" [placeholder]="tab() === 'history' ? 'Student or facilitator' : 'Name, email, username or mobile'"></label>
    @if (tab() === 'students') {
      <label>Facilitator<select class="input" name="fac" [(ngModel)]="facilitator" (ngModelChange)="load(0)"><option value="">All</option><option value="none">Not assigned ({{ unassigned() }})</option>
        @for (f of facilitators(); track f.id) { <option [value]="f.id">{{ f.name }} ({{ f.students }})</option> }</select></label>
    }
    <button type="submit" class="btn-primary text-sm" [disabled]="busy()">Show</button>
  </form>

  @if (tab() === 'students') {
    <div class="card">
      @if (access.can('mapping.edit')) {
        <div class="bar mb-3" style="align-items:center">
          <span class="text-sm">{{ picked().size }} chosen</span>
          <select class="input" style="margin-top:0" [(ngModel)]="target" aria-label="Give the chosen students to">
            <option value="">Give to...</option>
            @for (f of facilitators(); track f.id) { @if (f.active) { <option [value]="f.id">{{ f.name }}</option> } }
            <option value="none">Nobody (take away)</option>
          </select>
          <button class="btn-primary text-sm" (click)="assign()" [disabled]="busy() || !picked().size || !target">Save</button>
        </div>
      }
      <div class="wrap"><table class="table-base">
        <thead><tr>@if (access.can('mapping.edit')) { <th><input type="checkbox" [checked]="allPicked()" (change)="pickAll()" aria-label="Choose everyone on this page"></th> }
          <th>Student</th><th>Email</th><th>Status</th><th>Facilitator</th><th>Assigned on</th></tr></thead>
        <tbody>
          @for (r of rows(); track r.id) {
            <tr>@if (access.can('mapping.edit')) { <td><input type="checkbox" [checked]="picked().has(r.id)" (change)="pick(r.id)" [attr.aria-label]="'Choose ' + r.name"></td> }
              <td>{{ r.name }}</td><td>{{ r.email }}</td><td><span class="badge" [ngClass]="r.active ? 'badge-green' : 'badge-red'">{{ r.active ? 'Active' : 'Not active' }}</span></td>
              <td>{{ r.facilitator || 'Not assigned' }}</td><td>{{ r.assigned_at || '-' }}</td></tr>
          }
          @if (!rows().length) { <tr><td colspan="6"><span class="empty off">{{ busy() ? 'Loading...' : search || facilitator ? 'Nobody matches this choice.' : 'No students yet.' }}</span></td></tr> }
        </tbody>
      </table></div>
      <ng-container *ngTemplateOutlet="pager"></ng-container>
    </div>
  } @else {
    <div class="card">
      <div class="wrap"><table class="table-base">
        <thead><tr><th>When (IST)</th><th>Student</th><th>Email</th><th>From</th><th>To</th><th>Changed by</th></tr></thead>
        <tbody>
          @for (r of rows(); track r.id) { <tr><td>{{ r.at }}</td><td>{{ r.student }}</td><td>{{ r.email }}</td><td>{{ r.from_name }}</td><td>{{ r.to_name }}</td><td>{{ r.changed_by || '-' }}</td></tr> }
          @if (!rows().length) { <tr><td colspan="6"><span class="empty off">{{ busy() ? 'Loading...' : 'No changes yet.' }}</span></td></tr> }
        </tbody>
      </table></div>
      <ng-container *ngTemplateOutlet="pager"></ng-container>
    </div>
  }
  <ng-template #pager>
    <div class="bar mt-3" style="align-items:center">
      <span class="text-sm flex-1">{{ total() ? first() + ' to ' + last() + ' of ' + total() : '' }}</span>
      <button class="btn-secondary text-sm" (click)="load(page() - 1)" [disabled]="busy() || page() === 0">Previous</button>
      <button class="btn-secondary text-sm" (click)="load(page() + 1)" [disabled]="busy() || last() >= total()">Next</button>
    </div>
  </ng-template>
</div>`
})
export class MappingComponent implements OnInit {
  tab = signal('students');
  rows = signal<any[]>([]);
  facilitators = signal<any[]>([]);
  unassigned = signal(0);
  picked = signal<Set<number>>(new Set());
  total = signal(0);
  page = signal(0);
  size = signal(50);
  busy = signal(false);
  error = signal('');
  message = signal('');
  search = ''; facilitator = ''; target = '';

  first = computed(() => this.page() * this.size() + 1);
  last = computed(() => Math.min(this.total(), (this.page() + 1) * this.size()));
  allPicked = computed(() => this.rows().length > 0 && this.rows().every(r => this.picked().has(r.id)));

  constructor(private api: ApiService, public access: AccessService) {}

  ngOnInit() { this.load(0); }

  open(tab: string) { if (this.tab() === tab) return; this.tab.set(tab); this.rows.set([]); this.search = ''; this.load(0); }

  load(page: number, message = '') {
    const tab = this.tab(), q: Record<string, string | number> = { page };
    if (this.search.trim()) q['search'] = this.search.trim();
    if (tab === 'students' && this.facilitator) q['facilitator'] = this.facilitator;
    this.busy.set(true); this.error.set(''); this.message.set(message); this.picked.set(new Set());
    this.api.get<any>('/institute/mapping' + (tab === 'history' ? '/history' : ''), q).subscribe({
      next: r => {
        if (tab !== this.tab()) return;
        const d = r.data || {};
        this.rows.set(d.rows || []); this.total.set(d.total || 0); this.size.set(d.page_size || 50); this.page.set(page); this.busy.set(false);
        if (tab === 'students') { this.facilitators.set(d.facilitators || []); this.unassigned.set(d.unassigned || 0); }
      },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'The server did not answer. Try again.'); }
    });
  }

  pick(id: number) { const s = new Set(this.picked()); if (!s.delete(id)) s.add(id); this.picked.set(s); }
  pickAll() { this.picked.set(this.allPicked() ? new Set() : new Set(this.rows().map(r => r.id))); }

  assign() {
    this.busy.set(true); this.error.set('');
    this.api.put<any>('/institute/mapping', { studentIds: [...this.picked()], facilitatorId: this.target === 'none' ? null : Number(this.target) }).subscribe({
      next: r => { const n = r.data || 0; this.target = ''; this.load(this.page(), n ? `${n} ${n === 1 ? 'student' : 'students'} changed.` : 'They already were with this facilitator.'); },
      error: e => { this.busy.set(false); this.error.set(e.error?.message || 'Not saved. Try again.'); }
    });
  }
}
