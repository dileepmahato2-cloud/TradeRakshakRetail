/**
 * What state a section's data is actually in, as a pure function of the payload.
 *
 * <p>Lifted out of StockTrackerComponent so it can be tested without a browser, a TestBed or a
 * running backend. It has now been wrong twice in a way that only showed up on screen, and both
 * times the fault was a rule nobody could exercise in isolation:
 *
 * <ul>
 *   <li>it read only {@code sessions_behind}, so on 2 Dec 2026 the page carried a green
 *       "UP TO DATE 2026-11-30" chip an inch from a red "1 completed trading session(s) behind"
 *       banner - two statements, opposite meanings, and the green one is the one that gets
 *       believed;</li>
 *   <li>before that it reported UP TO DATE purely because no newer session had been loaded,
 *       which is the one thing the spec says it must never do.</li>
 * </ul>
 *
 * <p>Every answer is derived from figures the payload already carries, so the badge cannot
 * disagree with the table beneath it. Nothing here is a separate flag that could go stale.
 */
export interface DataStatus {
  label: string;
  color: string;
  detail: string;
}

/** The two different "behind" counts, and why both matter. */
export function dataStatusOf(src: any, marketOpen: boolean): DataStatus {
  if (!src) {
    return { label: 'PENDING', color: 'var(--tx-94a3b8, #94a3b8)', detail: 'Not loaded yet' };
  }
  if (src.success === false) {
    return { label: 'FAILED', color: 'var(--tx-f87171, #f87171)',
             detail: src.message || 'The section could not be built' };
  }
  if (!src.as_of) {
    return { label: 'UNAVAILABLE', color: 'var(--tx-f87171, #f87171)',
             detail: 'No session with usable data' };
  }

  // Missing data outranks every result state. The server checks, before stating a result,
  // whether every trading day before today has a stored daily candle and whether the newest one
  // covers the tracked universe. When it does not, nothing the section shows - least of all
  // "0 qualified" - is a verdict on the market, and the badge must say so first.
  if (src.data_incomplete === true) {
    return { label: 'DATA INCOMPLETE', color: 'var(--tx-f87171, #f87171)',
             detail: src.data_incomplete_reason || 'Data Incomplete - Missing Daily Candle.' };
  }

  // sessions_behind is how far the EVALUATED session sits behind the newest one STORED. It is 0
  // whenever the screen is using the freshest row the database holds - which it almost always
  // is, including when the database itself is a session out of date.
  //
  // sessions_behind_today is how many trading sessions have CLOSED since that newest stored one.
  // That is the figure that says data is MISSING, and it is the one the banner under the badge
  // has always used. Counting only the first is what produced the contradiction above.
  //
  // Either being non-zero means a stock that crossed since cannot appear here, which is the only
  // thing the badge needs to convey.
  const behindStored = Number(src.sessions_behind ?? 0);
  const behindToday = Number(src.sessions_behind_today ?? 0);
  const behind = Math.max(behindStored, behindToday);
  const pending = Number(src.pending_count ?? 0);

  // Stale beats everything else worth saying. A section one or more completed sessions behind
  // cannot show a stock that crossed since, whatever its other figures look like.
  if (behind > 0) {
    return { label: 'SESSIONS BEHIND', color: 'var(--tx-fbbf24, #fbbf24)',
             detail: behindToday > 0
               ? behindToday + ' trading session(s) have closed since ' + src.newest_stored_session
                 + ', the newest session in the database. Backfill to bring this current.'
               : behindStored + ' completed session(s) newer than ' + src.as_of
                 + ' are not loaded' };
  }
  // Judged on what is there, but not on everything. Distinct from SESSIONS BEHIND: the session is
  // current, some stocks within it could not be measured.
  if (pending > 0) {
    return { label: 'PARTIALLY UPDATED', color: 'var(--tx-fbbf24, #fbbf24)',
             detail: pending + ' stock(s) could not be judged for want of data' };
  }
  if (marketOpen) {
    return { label: 'LIVE', color: 'var(--tx-22c55e, #22c55e)',
             detail: 'Market open - prices move and the list can change until the cut-off' };
  }
  return { label: 'UP TO DATE', color: 'var(--tx-34d399, #34d399)',
           detail: 'Screened on ' + src.as_of + ', the newest completed session' };
}
