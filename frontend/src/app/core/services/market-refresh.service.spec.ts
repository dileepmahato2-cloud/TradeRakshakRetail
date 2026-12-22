import { MarketRefreshService } from './market-refresh.service';

/**
 * The first refresh of a session must land at the open, not a minute into it.
 *
 * <p>A setInterval(60s) created when the page loaded fires 60 seconds after THAT moment, so a
 * page opened at 08:47 first refreshes at 09:15:47 and the session spends its first
 * forty-seven seconds showing yesterday. The open tick is what fixes that, and it is the part
 * of C.5 worth pinning: the interval is obvious, the transition is not.
 */
describe('MarketRefreshService', () => {

  let svc: MarketRefreshService;

  beforeEach(() => { svc = new MarketRefreshService(); });
  afterEach(() => svc.ngOnDestroy());

  it('emits immediately when the market opens', () => {
    const seen: string[] = [];
    svc.ticks.subscribe(t => seen.push(t));

    svc.setMarketStatus('PRE_OPEN');
    expect(seen).withContext('pre-open is not open').toEqual([]);

    svc.setMarketStatus('OPEN');
    expect(seen).withContext('the open itself is the first refresh').toEqual(['open']);
  });

  it('does not re-emit while the status is unchanged', () => {
    const seen: string[] = [];
    svc.ticks.subscribe(t => seen.push(t));
    svc.setMarketStatus('OPEN');
    svc.setMarketStatus('OPEN');
    svc.setMarketStatus('OPEN');
    expect(seen).withContext('screens call this on every load; repeats must be free')
      .toEqual(['open']);
  });

  it('emits once on the close so the screen settles on closing figures', () => {
    const seen: string[] = [];
    svc.ticks.subscribe(t => seen.push(t));
    svc.setMarketStatus('OPEN');
    svc.setMarketStatus('CLOSED');
    expect(seen).toEqual(['open', 'close']);
    expect(svc.isOpen).toBeFalse();
  });

  it('a session that never opens produces no ticks at all', () => {
    const seen: string[] = [];
    svc.ticks.subscribe(t => seen.push(t));
    svc.setMarketStatus('CLOSED');
    svc.setMarketStatus('HOLIDAY');
    expect(seen).withContext('a holiday must not refresh anything').toEqual([]);
  });

  it('reopening after a close emits the open tick again', () => {
    const seen: string[] = [];
    svc.ticks.subscribe(t => seen.push(t));
    svc.setMarketStatus('OPEN');
    svc.setMarketStatus('CLOSED');
    svc.setMarketStatus('OPEN');
    expect(seen).toEqual(['open', 'close', 'open']);
  });

  it('aligns its interval to the wall-clock minute', (done) => {
    // Not a timing assertion - the point is that the first interval tick is scheduled to the
    // next minute boundary rather than 60s from an arbitrary creation moment, so two screens
    // started seconds apart refresh together instead of drifting.
    jasmine.clock().install();
    const base = new Date(2026, 11, 1, 9, 15, 20, 0);   // 09:15:20 - mid-minute on purpose
    jasmine.clock().mockDate(base);

    const seen: string[] = [];
    const s2 = new MarketRefreshService();
    s2.ticks.subscribe(t => seen.push(t));
    s2.setMarketStatus('OPEN');
    expect(seen).toEqual(['open']);

    jasmine.clock().tick(39_000);          // to 09:15:59 - still before the boundary
    expect(seen).withContext('no interval tick before the minute turns').toEqual(['open']);

    jasmine.clock().tick(1_500);           // past 09:16:00
    expect(seen).withContext('the first interval tick lands on the minute')
      .toEqual(['open', 'interval']);

    s2.ngOnDestroy();
    jasmine.clock().uninstall();
    done();
  });

  describe('a hidden tab', () => {
    let hidden = false;
    beforeEach(() => {
      hidden = false;
      spyOnProperty(document, 'hidden', 'get').and.callFake(() => hidden);
      jasmine.clock().install();
      jasmine.clock().mockDate(new Date(2026, 11, 22, 10, 0, 0));
    });
    afterEach(() => jasmine.clock().uninstall());

    it('skips minute ticks while hidden and catches up once when shown again', () => {
      const s2 = new MarketRefreshService();
      const seen: string[] = [];
      s2.ticks.subscribe(t => seen.push(t));
      s2.setMarketStatus('OPEN');
      jasmine.clock().tick(60_000);
      expect(seen).withContext('open, then one minute tick while visible').toEqual(['open', 'interval']);

      hidden = true;
      jasmine.clock().tick(180_000);
      expect(seen.length).withContext('three minutes hidden: no refreshes').toBe(2);

      hidden = false;
      document.dispatchEvent(new Event('visibilitychange'));
      expect(seen).withContext('one catch-up the moment the reader comes back').toEqual(['open', 'interval', 'interval']);
      s2.ngOnDestroy();
    });

    it('does not catch up after the close', () => {
      const s2 = new MarketRefreshService();
      const seen: string[] = [];
      s2.ticks.subscribe(t => seen.push(t));
      s2.setMarketStatus('OPEN');
      hidden = true;
      jasmine.clock().tick(120_000);
      s2.setMarketStatus('CLOSED');
      hidden = false;
      document.dispatchEvent(new Event('visibilitychange'));
      expect(seen).toEqual(['open', 'close']);
      s2.ngOnDestroy();
    });
  });
});
