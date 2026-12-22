import { Subject } from 'rxjs';
import { DataManagementComponent } from './data-management.component';

/** The running panel must go when the fetch ends; it used to stay at "24/34 dates" above the finished result. */
describe('Data Warehouse fetch progress', () => {
  let answers: Subject<any>[];
  let c: any;

  beforeEach(() => {
    answers = [];
    c = Object.create(DataManagementComponent.prototype);
    c.fetchProgress = null; c.fetchProgressPoller = null; c.fetchProgressRun = 0;
    c.api = { get: () => { const s = new Subject<any>(); answers.push(s); return s; } };
    c.loadDashboardStats = () => {};
  });
  afterEach(() => c.stopFetchProgressPolling());

  it('removes the panel when the fetch ends and ignores a late running answer', () => {
    c.startFetchProgressPolling();
    answers[0].next({ data: { status: 'running', processed: 24, total: 34 } });
    expect(c.fetchProgress.processed).toBe(24);
    c.pollFetchProgress();
    c.endFetchProgress();
    expect(c.fetchProgress).toBeNull();
    answers[1].next({ data: { status: 'running', processed: 25, total: 34 } });
    expect(c.fetchProgress).toBeNull();
    expect(c.fetchProgressPoller).toBeNull();
  });

  it('keeps asking when the first answer comes before the fetch has started', () => {
    c.startFetchProgressPolling();
    answers[0].next({ data: { status: 'completed', processed: 5, total: 5 } });
    expect(c.fetchProgress).toBeNull();
    expect(c.fetchProgressPoller).not.toBeNull();
    c.pollFetchProgress();
    answers[1].next({ data: { status: 'running', processed: 3, total: 34 } });
    expect(c.fetchProgress.processed).toBe(3);
  });

  it('names a partly finished job in plain words', () => {
    expect(c.jobStatusText('completed_partial')).toBe('Partly completed');
    expect(c.jobStatusText('completed')).toBe('completed');
  });
});
