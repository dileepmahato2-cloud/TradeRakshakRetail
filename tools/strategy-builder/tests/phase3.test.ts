import { describe, expect, it } from 'vitest';
import { api } from '../src/api/client';
import { events } from '../src/api/events';
import { optimize } from '../src/api/optimize';
import { paper } from '../src/api/paper';
import { defaultDefinition, defaultSettings } from '../src/core/defaults';
import { applyValues, combinationCount, defaultRange, listTunables, validateConfig } from '../src/engine/optimize';
import { setOutage, useTestServer } from './support/server';

useTestServer();

const meta = (name: string) => ({ name, description: '', tags: [] });
const waitFor = <T,>(pred: (e: Parameters<Parameters<typeof events.on>[0]>[0]) => T | undefined) =>
  new Promise<T>((resolve) => { const off = events.on((e) => { const r = pred(e); if (r !== undefined) { off(); resolve(r); } }); });

describe('optimisation (spec 14)', () => {
  it('lists tunables and applies values without touching the original', () => {
    const def = defaultDefinition();
    const t = listTunables(def);
    const rsi = t.find((x) => x.label.startsWith('RSI(14) period'))!;
    expect(rsi.current).toBe(14);
    expect(t.some((x) => x.key === 'exit.stopLoss.value')).toBe(true);
    const changed = applyValues(def, { [rsi.key]: 21, 'exit.stopLoss.value': 3 });
    expect(JSON.stringify(changed)).toContain('"period":21');
    expect(changed.exit.stopLoss!.value).toBe(3);
    expect(def.exit.stopLoss!.value).toBe(2);
    expect(combinationCount([defaultRange(rsi), { key: 'exit.stopLoss.value', from: 1, to: 3, step: 0.5 }])).toBe(25);
    expect(validateConfig({ ranges: [{ key: rsi.key, from: 2, to: 200, step: 1 }], mode: 'split', splitPct: 70, windows: 3, rankBy: 'score', minTrades: 10 }, t)[0]).toMatch(/at most 25 values|above the limit/);
  });

  it('runs IS/OOS and walk-forward jobs, flags rows and saves a variant as a new strategy', async () => {
    const def = defaultDefinition();
    const s = await api.strategies.create(meta('Opt test'), def, { asDraft: false });
    const { tunables } = await optimize.tunables(s.id);
    const sl = tunables.find((x) => x.key === 'exit.stopLoss.value')!;
    const settings = { ...defaultSettings(def), range: '2Y' as const };
    const cfg = { ranges: [{ key: sl.key, from: 1, to: 3, step: 1 }], mode: 'split' as const, splitPct: 70, windows: 3, rankBy: 'score' as const, minTrades: 10 };
    const done = waitFor((e) => (e.type === 'opt.completed' || e.type === 'opt.failed' ? e.job : undefined));
    await optimize.start(s.id, cfg, settings);
    const job = await optimize.get((await done).id); // the event is a summary; the screen asks for the results
    expect(job.status).toBe('COMPLETED');
    expect(job.result!.combos).toHaveLength(3);
    expect(job.result!.combos.filter((c) => c.isOriginal)).toHaveLength(1);
    expect(job.result!.oosRange.from > job.result!.isRange.to).toBe(true);

    const wfDone = waitFor((e) => (e.type === 'opt.completed' || e.type === 'opt.failed' ? e.job : undefined));
    await optimize.start(s.id, { ...cfg, mode: 'walkforward', windows: 3 }, settings);
    const wf = await wfDone;
    expect(wf.result!.windows).toHaveLength(3);
    expect(wf.result!.windows.every((w) => w.testFrom > w.trainTo)).toBe(true);

    const variant = await optimize.saveVariant(job.id, { [sl.key]: 3 });
    expect(variant.id).not.toBe(s.id);
    const { version } = await api.strategies.get(variant.id);
    expect(version!.definition.exit.stopLoss!.value).toBe(3);
    const { version: orig } = await api.strategies.get(s.id);
    expect(orig!.definition.exit.stopLoss!.value).toBe(2);
  }, 60000);
});

describe('paper trading (spec 16)', () => {
  it('needs a backtest, steps candle by candle, logs signals and pauses on a stale feed', async () => {
    const def = defaultDefinition();
    const s = await api.strategies.create(meta('Paper test'), def, { asDraft: false });
    await expect(paper.start((await api.strategies.get(s.id)).strategy)).rejects.toThrow(/backtest/);
    const done = waitFor((e) => (e.type === 'run.completed' ? e.run : undefined));
    await api.backtests.start(s.id, { ...defaultSettings(def), range: '3M' });
    await done;
    const sess = await paper.start((await api.strategies.get(s.id)).strategy);
    expect((await api.strategies.get(s.id)).strategy.status).toBe('PAPER');
    await new Promise((r) => setTimeout(r, 1500));
    let cur = await paper.get(sess.id);
    expect(cur.candlesProcessed).toBeGreaterThan(5);
    expect(cur.signals.length).toBeGreaterThan(0);
    expect(cur.equity.length).toBe(cur.candlesProcessed);
    expect(cur.expectation?.metrics.trades).toBeGreaterThan(0);
    await setOutage(sess.id, true);
    await new Promise((r) => setTimeout(r, 400));
    cur = await paper.get(sess.id);
    expect(cur.status).toBe('PAUSED');
    expect(cur.feed.state).toBe('stale');
    await paper.stop(sess);
    expect((await api.strategies.get(s.id)).strategy.status).toBe('BACKTESTED');
  }, 60000);
});
