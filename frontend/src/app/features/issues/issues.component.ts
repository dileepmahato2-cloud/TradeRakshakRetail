import { Component, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../../core/services/api.service';

@Component({
  selector: 'app-issues',
  standalone: true,
  imports: [CommonModule, FormsModule],
  styles: [`
    :host { display:block; min-height:100vh; background:var(--bg); color:var(--text); }
    .page { padding:20px; }
    .alert { border:1px solid var(--bd-9a6a19, #9a6a19); background:var(--border); color:var(--tx-fbbf24, #fbbf24); border-radius:6px; padding:12px 16px; margin-bottom:18px; }
    .title { font-size:28px; font-weight:900; color:var(--tx-ffffff, #fff); margin:0 0 18px; }
    .info { border:1px solid var(--bd-1d5a9e, #1d5a9e); background:var(--primary-soft); color:var(--tx-5fb0ff, #5fb0ff); padding:12px 16px; border-radius:7px; margin-bottom:20px; }
    .grid { display:grid; grid-template-columns:minmax(320px, 1fr) minmax(320px, 1fr); gap:20px; }
    .card { background:var(--card-bg); border:1px solid var(--border); border-radius:var(--radius-lg); box-shadow:var(--shadow-card); padding:24px; min-height:430px; }
    .card-title { color:var(--tx-2f8dff, #2f8dff); font-size:22px; font-weight:800; margin-bottom:16px; }
    label { display:block; color:var(--text-muted); font-size:14px; margin:12px 0 6px; }
    select, textarea { width:100%; background:var(--surface-sunken); border:1px solid var(--primary-soft-border); color:var(--tx-ffffff, #fff); border-radius:6px; padding:11px 12px; font-size:15px; }
    textarea { min-height:110px; resize:vertical; }
    .row { display:grid; grid-template-columns:1fr 1fr; gap:14px; }
    .btn { border:0; border-radius:7px; padding:12px 18px; font-weight:800; cursor:pointer; margin-top:14px; }
    .btn-submit { background:var(--bg-dc2626, #dc2626); color:#fff; }
    .btn-submit:disabled { opacity:.5; cursor:not-allowed; }
    table { width:100%; border-collapse:collapse; overflow:hidden; border-radius:7px; }
    th { background:var(--primary-soft-border); color:var(--tx-58a6ff, #58a6ff); text-align:left; padding:12px; font-size:12px; text-transform:uppercase; }
    td { padding:12px; border-bottom:1px solid var(--border); vertical-align:top; font-size:13px; }
    .badge { border-radius:6px; padding:5px 10px; font-weight:800; font-size:12px; display:inline-block; }
    .medium { background:var(--bg-3b2d10, #3b2d10); color:var(--tx-fbbf24, #fbbf24); border:1px solid var(--bd-a87513, #a87513); }
    .high { background:var(--bg-3b1010, #3b1010); color:var(--tx-ff8f8f, #ff8f8f); border:1px solid var(--bd-dc2626, #dc2626); }
    .low { background:var(--bg-0e3b2d, #0e3b2d); color:var(--tx-5eead4, #5eead4); border:1px solid var(--bd-17806c, #17806c); }
    .status { background:var(--primary-soft); color:var(--tx-5fb0ff, #5fb0ff); border:1px solid var(--bd-1c64b7, #1c64b7); }
    .empty { border:1px solid var(--border); border-radius:7px; color:var(--text-muted); padding:18px; }
    @media (max-width: 900px) { .grid, .row { grid-template-columns:1fr; } .card { min-height:auto; } }
  `],
  template: `
<div class="page">
  <div class="alert">Market closed - last data: {{ today }}</div>
  <h1 class="title">Raise an Issue</h1>
  <div class="info">Use this to report bugs, data errors, or any problems. Issues are logged and tracked for resolution.</div>

  @if (loading()) {
    <div class="empty">Loading issue page...</div>
  } @else {
    <div class="grid">
      <section class="card">
        <div class="card-title">Report New Issue</div>
        <div class="row">
          <div>
            <label>Module</label>
            <select [(ngModel)]="form.module">
              @for (module of modules; track module) { <option [ngValue]="module">{{ module }}</option> }
            </select>
          </div>
          <div>
            <label>Issue Type</label>
            <select [(ngModel)]="form.issueType">
              @for (type of issueTypes; track type) { <option [ngValue]="type">{{ type }}</option> }
            </select>
          </div>
        </div>

        <label>Description</label>
        <textarea [(ngModel)]="form.description" placeholder="Describe the issue in detail. Include steps to reproduce if possible."></textarea>

        <label>Severity</label>
        <select [(ngModel)]="form.severity">
          @for (severity of severities; track severity) { <option [ngValue]="severity">{{ severity }}</option> }
        </select>

        <button class="btn btn-submit" (click)="submit()" [disabled]="saving || !form.description.trim()">
          {{ saving ? 'Submitting...' : 'Submit Issue' }}
        </button>
      </section>

      <section class="card">
        <div class="card-title">My Issues</div>
        @if (issues.length === 0) {
          <div class="empty">No issues submitted yet.</div>
        } @else {
          <div style="overflow-x:auto;">
            <table>
              <thead>
                <tr>
                  <th>Module</th>
                  <th>Type</th>
                  <th>Description</th>
                  <th>Severity</th>
                  <th>Status</th>
                  <th>Date</th>
                </tr>
              </thead>
              <tbody>
                @for (issue of issues; track issue.id) {
                  <tr>
                    <td>{{ issue.module || '-' }}</td>
                    <td>{{ issue.issueType || '-' }}</td>
                    <td>{{ issue.description || '-' }}</td>
                    <td><span class="badge" [ngClass]="severityClass(issue.severity)">{{ issue.severity || 'Medium' }}</span></td>
                    <td><span class="badge status">{{ issue.status || 'Open' }}</span></td>
                    <td>{{ shortDate(issue.createdAt) }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      </section>
    </div>
  }
</div>
  `
})
export class IssuesComponent implements OnInit {
  loading = signal(true);
  saving = false;
  today = new Date().toISOString().slice(0, 10);
  modules: string[] = [];
  issueTypes: string[] = [];
  severities: string[] = [];
  issues: any[] = [];
  form = { module: 'Strategy Builder', issueType: 'Bug', description: '', severity: 'Medium' };

  constructor(private api: ApiService) {}

  ngOnInit() {
    this.load();
  }

  load() {
    this.api.get<any>('/issues').subscribe({
      next: r => {
        const data = r.data || {};
        this.modules = data.modules || ['Strategy Builder', 'Backtesting', 'Paper Trading', 'Trade Journal', 'Market Data', 'Data Warehouse', 'Broker API', 'Login/Auth', 'Other'];
        this.issueTypes = data.issueTypes || ['Bug', 'Data Error', 'Performance', 'UI Problem', 'Feature Request', 'Other'];
        this.severities = data.severities || ['High', 'Medium', 'Low'];
        this.issues = data.issues || [];
        this.form.module ||= this.modules[0];
        this.form.issueType ||= this.issueTypes[0];
        this.loading.set(false);
      },
      error: () => this.loading.set(false)
    });
  }

  submit() {
    this.saving = true;
    this.api.post<any>('/issues', this.form).subscribe({
      next: r => {
        this.issues = r.data?.issues || this.issues;
        this.form.description = '';
        this.saving = false;
      },
      error: e => {
        alert(e.error?.message || 'Issue could not be submitted.');
        this.saving = false;
      }
    });
  }

  severityClass(value: string): string {
    const v = (value || '').toLowerCase();
    if (v === 'high') return 'high';
    if (v === 'low') return 'low';
    return 'medium';
  }

  shortDate(value: string): string {
    return value ? String(value).slice(0, 10) : '-';
  }
}
