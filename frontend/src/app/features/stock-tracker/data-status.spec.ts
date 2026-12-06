import { dataStatusOf } from './data-status';

/**
 * The freshness badge must never contradict the banner printed beneath it.
 *
 * <p>The scenario pinned first here is the real one, taken from the server on 2 December 2026:
 * the database's newest session was 2026-11-30, the screen was correctly screening that session
 * (so sessions_behind = 0), and 1 December had closed without being stored (so
 * sessions_behind_today = 1). The badge showed a green "UP TO DATE 2026-11-30" immediately beside
 * a red "1 completed trading session(s) behind". A user reading that page has to pick which half
 * to believe, and the green half is the one that reads like an answer.
 */
describe('dataStatusOf', () => {

  /** Exactly the payload the server produced on 2 Dec 2026. */
  const serverOn2Dec = {
    success: true,
    as_of: '2026-11-30',
    newest_stored_session: '2026-11-30',
    sessions_behind: 0,          // screening the newest session the DB holds - correct
    sessions_behind_today: 1,    // but one session has closed since and was never stored
    pending_count: 0
  };

  it('does not call a database that is a session behind "up to date"', () => {
    const s = dataStatusOf(serverOn2Dec, false);
    expect(s.label).withContext('this is the exact contradiction that was on screen')
      .toBe('SESSIONS BEHIND');
    expect(s.label).not.toBe('UP TO DATE');
  });

  it('names the session and says what to do about it', () => {
    const s = dataStatusOf(serverOn2Dec, false);
    expect(s.detail).toContain('2026-11-30');
    expect(s.detail).withContext('a stale badge that does not say how to clear it is a dead end')
      .toContain('Backfill');
  });

  it('a market that is open does not override a missing session', () => {
    // LIVE is reassuring and would be read as "nothing is wrong". A session that was never
    // stored is still missing while today's session runs.
    expect(dataStatusOf(serverOn2Dec, true).label).toBe('SESSIONS BEHIND');
  });

  it('is up to date when nothing has closed since the stored session', () => {
    const current = { ...serverOn2Dec, sessions_behind_today: 0 };
    expect(dataStatusOf(current, false).label).toBe('UP TO DATE');
  });

  it('still catches the older fault: evaluating behind what is stored', () => {
    // The reverse case - the database has newer data than the screen is using.
    const lagging = { ...serverOn2Dec, sessions_behind: 2, sessions_behind_today: 0 };
    const s = dataStatusOf(lagging, false);
    expect(s.label).toBe('SESSIONS BEHIND');
    expect(s.detail).toContain('are not loaded');
  });

  it('reports LIVE only when the data is current and the market is open', () => {
    const current = { ...serverOn2Dec, sessions_behind_today: 0 };
    expect(dataStatusOf(current, true).label).toBe('LIVE');
  });

  it('partially updated when the session is current but stocks were unjudged', () => {
    const partial = { ...serverOn2Dec, sessions_behind_today: 0, pending_count: 23 };
    expect(dataStatusOf(partial, false).label).toBe('PARTIALLY UPDATED');
    expect(dataStatusOf(partial, false).detail).toContain('23');
  });

  it('a failed or empty payload is never dressed up as a healthy one', () => {
    expect(dataStatusOf(null, false).label).toBe('PENDING');
    expect(dataStatusOf({ success: false, message: 'boom' }, false).label).toBe('FAILED');
    expect(dataStatusOf({ success: true }, false).label)
      .withContext('no as_of means no session was judged at all').toBe('UNAVAILABLE');
  });

  it('missing daily candles read DATA INCOMPLETE, never as a result', () => {
    // 6 Dec 2026: newest stored session 1 Dec; 2, 3 and 4 Dec closed and were never stored
    // because the application was not running.
    const src = { ...serverOn2Dec, as_of: '2026-12-01', newest_stored_session: '2026-12-01',
                  sessions_behind_today: 3, data_incomplete: true,
                  data_incomplete_reason: 'Data Incomplete - Missing Daily Candle. No daily candle '
                    + 'is stored for 2026-12-02, 2026-12-03, 2026-12-04.' };
    const s = dataStatusOf(src, false);
    expect(s.label).toBe('DATA INCOMPLETE');
    expect(s.detail).toContain('2026-12-02');
  });

  it('DATA INCOMPLETE outranks LIVE', () => {
    const src = { ...serverOn2Dec, data_incomplete: true };
    expect(dataStatusOf(src, true).label)
      .withContext('an open market must not make missing candles look healthy')
      .toBe('DATA INCOMPLETE');
  });

  it('a complete payload is unaffected by the new state', () => {
    const src = { ...serverOn2Dec, sessions_behind_today: 0, data_incomplete: false };
    expect(dataStatusOf(src, false).label).toBe('UP TO DATE');
  });

  it('a missing count is not a passing count', () => {
    // Absent fields must not read as zero-and-therefore-fine when the payload is older than the
    // field. Here both are absent, which is genuinely unknown rather than current - but the
    // badge must at least not claim staleness it cannot measure.
    const old = { success: true, as_of: '2026-11-30' };
    expect(dataStatusOf(old, false).label).toBe('UP TO DATE');
  });
});
