// A stand-in for the server: the module's former in-memory implementation on synthetic prices, behind
// the same addresses. Tests only; nothing here is in the app.

import { POLL, startWatching } from '../../src/api/activity';
import { config } from '../../src/api/config';
import { setRequest, type RequestFn } from '../../src/api/http';
import { DATA_END, DATA_SOURCE, DATA_START, SYMBOLS } from './demoData';
import { api, ApiError, PLAN_LIMITS } from './mock/client';
import { optimize } from './mock/optimize';
import { paper } from './mock/paper';

const withPaper = async <T extends { id: string }>(s: T) =>
  ({ ...s, paper: paper.eligibility((await api.strategies.get(s.id)).strategy) });
const versionOwner = async (versionId: string) => (await api.strategies.list()).find((s) => s.currentVersionId === versionId)?.id ?? '';
const sessionOf = async (versionId: string) => (await paper.list()).find((x) => x.versionId === versionId && x.status !== 'STOPPED')?.id ?? '';

type Handler = (m: string[], b: any) => Promise<unknown> | unknown;
const routes: Array<[string, RegExp, Handler]> = [
  ['GET', /^\/config$/, () => ({ limits: PLAN_LIMITS, data: { start: DATA_START, end: DATA_END, source: DATA_SOURCE }, universes: [], engineVersion: 'test' })],
  ['GET', /^\/catalog\/indicators$/, () => api.catalog.indicators()],
  ['GET', /^\/data\/symbols/, () => SYMBOLS.map(({ symbol, name }) => ({ symbol, name }))],
  ['POST', /^\/data\/coverage$/, (_m, b) => api.data.coverage(b.definition.setup, b.settings, b.definition)],
  ['POST', /^\/strategies\/validate$/, (_m, b) => api.strategies.validate(b.meta, b.definition)],
  ['GET', /^\/strategies$/, async () => Promise.all((await api.strategies.list()).map(withPaper))],
  ['POST', /^\/strategies$/, async (_m, b) => withPaper(await api.strategies.create(b.meta, b.definition, b))],
  ['GET', /^\/strategies\/([^/]+)$/, async (m) => { const r = await api.strategies.get(m[1]); return { ...r, strategy: await withPaper(r.strategy) }; }],
  ['PUT', /^\/strategies\/([^/]+)$/, (m, b) => api.strategies.saveVersion(m[1], b.meta, b.definition, b.changeNote)],
  ['PUT', /^\/strategies\/([^/]+)\/draft$/, (m, b) => api.strategies.saveDraft(m[1], b.meta, b.definition)],
  ['POST', /^\/strategies\/([^/]+)\/duplicate$/, (m) => api.strategies.duplicate(m[1])],
  ['PUT', /^\/strategies\/([^/]+)\/archived$/, (m, b) => api.strategies.setArchived(m[1], b.archived)],
  ['DELETE', /^\/strategies\/([^/]+)$/, (m) => api.strategies.remove(m[1])],
  ['GET', /^\/strategies\/([^/]+)\/tunables$/, (m) => optimize.tunables(m[1])],
  ['POST', /^\/backtests$/, (_m, b) => api.backtests.start(b.strategyId, b.settings)],
  ['GET', /^\/backtests$/, () => api.backtests.list()],
  ['GET', /^\/backtests\/([^/]+)$/, (m) => api.backtests.get(m[1])],
  ['POST', /^\/optimizations$/, (_m, b) => optimize.start(b.strategyId, b.config, b.settings)],
  ['GET', /^\/optimizations\/([^/]+)$/, (m) => optimize.get(m[1])],
  ['POST', /^\/optimizations\/([^/]+)\/variants$/, (m, b) => optimize.saveVariant(m[1], b.values)],
  ['POST', /^\/paper\/([^/]+)\/start$/, async (m) => paper.start(await versionOwner(m[1]), { replayDays: 30, speedMs: 30 })],
  ['POST', /^\/paper\/([^/]+)\/stop$/, async (m) => { const s = await sessionOf(m[1]); await paper.stop(s); return paper.get(s); }],
  ['GET', /^\/paper\/sessions$/, () => paper.list()],
  ['GET', /^\/paper\/sessions\/([^/]+)$/, (m) => paper.get(m[1])],
  ['GET', /^\/activity/, async () => {
    const [runs, jobs, sessions] = [await api.backtests.list(), await optimize.list(), await paper.list()];
    return { now: new Date().toISOString(), runs, jobs, sessions, activeSessions: sessions.filter((x) => x.status !== 'STOPPED').length };
  }],
];

const server: RequestFn = async (method, path, body) => {
  for (const [m, re, handle] of routes) {
    const hit = m === method ? re.exec(path) : null;
    if (!hit) continue;
    try {
      const out = await handle(hit, body === undefined ? undefined : JSON.parse(JSON.stringify(body)));
      return out === undefined ? null : JSON.parse(JSON.stringify(out));
    } catch (e) {
      if (e instanceof ApiError) throw { status: e.status, message: e.message, details: e.details };
      throw e;
    }
  }
  throw { status: 404, message: `No such address: ${method} ${path}` };
};

export function useTestServer(): void {
  setRequest(server);
  POLL.jobsMs = 40;
  POLL.paperMs = 60;
  Object.assign(config.data, { start: DATA_START, end: DATA_END });
  startWatching();
}

/** The feed stops or starts sending candles. */
export const setOutage = (sessionId: string, on: boolean) => paper.setOutage(sessionId, on);
