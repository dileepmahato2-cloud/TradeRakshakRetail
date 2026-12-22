import { TestBed, ComponentFixture } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideRouter } from '@angular/router';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MarketCapSectionComponent } from './market-cap-section.component';
import { AuthService } from '../../../core/services/auth.service';
import { inr, inrInt, listParams, selectable, segmentTag, defaultSegment, errorText, McapSegment } from './market-cap.logic';

/** The segments exactly as GET /api/segments returns them on the local database after V143. */
const SEGMENTS: McapSegment[] = [
  { code: 'NSE_CASH', exchange: 'NSE', segment: 'CASH', label: 'NSE · Cash', enabled: true, mcapReader: 'NSE_MCAP_FILE',
    validationSource: 'NSE market-cap file; AMFI list', testPassedAt: null, note: null, mcapActive: true, lastReleased: null },
  { code: 'NSE_FUTURES', exchange: 'NSE', segment: 'FUTURES', label: 'NSE · Futures', enabled: true, mcapReader: null,
    validationSource: null, testPassedAt: null, note: null, mcapActive: false },
  { code: 'MCX_COMMODITY', exchange: 'MCX', segment: 'COMMODITY', label: 'MCX · Commodity', enabled: false, mcapReader: null,
    validationSource: null, testPassedAt: null, note: 'No commodity feed is connected yet.', mcapActive: false },
];

describe('Market cap helpers', () => {
  it('formats rupees in Indian grouping with two decimals', () => {
    expect(inr(1671945.16)).toBe('16,71,945.16');
    expect(inr('134160')).toBe('1,34,160.00');
    expect(inrInt(13532200000)).toBe('13,53,22,00,000');
  });

  it('shows a dash for a missing figure, never zero', () => {
    expect(inr(null)).toBe('–');
    expect(inr(undefined)).toBe('–');
  });

  it('a switched-off segment, or one without a reader, cannot be picked', () => {
    expect(selectable(SEGMENTS[0])).toBeTrue();
    expect(selectable(SEGMENTS[1])).toBeFalse();
    expect(selectable(SEGMENTS[2])).toBeFalse();
    expect(segmentTag(SEGMENTS[2])).toBe('Disabled');
    expect(defaultSegment(SEGMENTS)).toBe('NSE_CASH');
  });

  it('leaves empty filters out of the request', () => {
    expect(listParams({ segment: 'NSE_CASH' })).toEqual({ segment: 'NSE_CASH', sort: 'mcap,desc', page: 0, size: 50 });
  });

  it('shows the server\'s own refusal', () => {
    // Both shapes the server really sends (seen on the local server, 22 Dec 2026).
    expect(errorText({ error: { error: 'E401', message: 'MCX COMMODITY cannot be switched on' } }, 'x')).toBe('E401: MCX COMMODITY cannot be switched on');
    expect(errorText({ error: { success: false, errorCode: 'E402', message: 'NSE_CASH is switched off.' } }, 'x')).toBe('E402: NSE_CASH is switched off.');
    expect(errorText({ status: 0 }, 'x')).toContain('did not answer');
  });
});

describe('MarketCapSectionComponent', () => {
  let fixture: ComponentFixture<MarketCapSectionComponent>;
  let http: HttpTestingController;
  let c: MarketCapSectionComponent;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [MarketCapSectionComponent],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting(),
        { provide: AuthService, useValue: { isSuperAdmin: () => true, isAdmin: () => true } }],
    });
    fixture = TestBed.createComponent(MarketCapSectionComponent);
    c = fixture.componentInstance;
    http = TestBed.inject(HttpTestingController);
    fixture.detectChanges();
    http.expectOne(r => r.url.endsWith('/segments')).flush({ success: true, data: SEGMENTS });
  });

  afterEach(() => http.verify());

  it('greys out a disabled segment with a "Disabled" label and requests no data for it', () => {
    http.expectOne(r => r.url.endsWith('/market-cap')).flush({ success: true, data: { run: null, rows: [], total: 0 } });
    fixture.detectChanges();
    const mcx: HTMLButtonElement = fixture.nativeElement.querySelector('[data-seg="MCX_COMMODITY"]');
    expect(mcx.disabled).toBeTrue();
    expect(mcx.textContent).toContain('Disabled');
    c.pickSegment(SEGMENTS[2]);
    http.expectNone(r => r.url.includes('/market-cap'));
    expect(c.segment).toBe('NSE_CASH');
  });

  it('sends the category filter to the server', () => {
    http.expectOne(r => r.url.endsWith('/market-cap')).flush({ success: true, data: { run: null, rows: [], total: 0 } });
    c.category = 'MID';
    c.categoryType = 'indicative';
    c.loadList(0);
    const req = http.expectOne(r => r.url.endsWith('/market-cap'));
    expect(req.request.params.get('category')).toBe('MID');
    expect(req.request.params.get('categoryType')).toBe('indicative');
    expect(req.request.params.get('segment')).toBe('NSE_CASH');
    req.flush({ success: true, data: { run: null, rows: [], total: 0 } });
  });

  it('shows an error state with the server\'s message and a way to try again', () => {
    http.expectOne(r => r.url.endsWith('/market-cap'))
      .flush({ success: false, errorCode: 'E402', message: 'NSE_CASH is switched off.' }, { status: 400, statusText: 'Bad Request' });
    fixture.detectChanges();
    const text: string = fixture.nativeElement.textContent;
    expect(text).toContain('Could not load market caps.');
    expect(text).toContain('E402: NSE_CASH is switched off.');
    expect(fixture.nativeElement.querySelector('.msg.err button')?.textContent).toContain('Try again');
  });

  it('Backfill asks for the chosen period and lists only days not stored or partly stored', () => {
    http.expectOne(r => r.url.endsWith('/market-cap')).flush({ success: true, data: { run: null, rows: [], total: 0 } });
    c.go('backfill');
    http.expectOne(r => r.url.endsWith('/market-cap/backfill')).flush({ success: true, data: { from: '2026-07-01', to: '2026-12-22', days: [], job: null } });
    c.bfFrom = '2026-12-01'; c.bfTo = '2026-12-05';
    c.showPeriod();
    const req = http.expectOne(r => r.url.endsWith('/market-cap/backfill'));
    expect(req.request.params.get('from')).toBe('2026-12-01');
    expect(req.request.params.get('to')).toBe('2026-12-05');
    // The real state of the local database on 22 Dec 2026: only 4 Dec loaded.
    req.flush({ success: true, data: { from: '2026-12-01', to: '2026-12-05', loaded: 1, missing: 3, failed: 1, job: null, days: [
      { date: '2026-12-01', status: 'MISSING' }, { date: '2026-12-02', status: 'MISSING' },
      { date: '2026-12-03', status: 'FAILED', reason: 'E302: Coverage 99.249% is below 99.5%' },
      { date: '2026-12-04', status: 'LOADED' }, { date: '2026-12-05', status: 'MISSING' }] } });
    fixture.detectChanges();
    expect(c.gaps().map(d => d.date)).toEqual(['2026-12-01', '2026-12-02', '2026-12-03', '2026-12-05']);
    const text: string = fixture.nativeElement.textContent;
    expect(text).toContain('Partly stored');
    expect(text).not.toContain('2026-12-04');
  });

  it('says plainly when nothing has been released yet', () => {
    http.expectOne(r => r.url.endsWith('/market-cap')).flush({ success: true, data: { run: null, rows: [], total: 0 } });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('No released day yet');
  });
});
