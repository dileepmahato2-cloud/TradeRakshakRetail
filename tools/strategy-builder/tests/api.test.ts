import { describe, expect, it } from 'vitest';
import { api, ApiError } from '../src/api/client';
import { events } from '../src/api/events';
import { defaultDefinition, defaultSettings } from '../src/core/defaults';
import { useTestServer } from './support/server';

useTestServer();

const meta = (name: string) => ({ name, description: '', tags: [] });

describe('API client (spec Section 8 contract)', () => {
  it('creates versions only when the definition changes and links runs to the exact version', async () => {
    const def = defaultDefinition();
    const s = await api.strategies.create(meta('API test strategy'), def, { asDraft: false });
    expect(s.currentVersionNo).toBe(1);
    const same = await api.strategies.saveVersion(s.id, meta('API test strategy'), def, 'no change');
    expect(same.created).toBe(false);
    const changed = { ...def, exit: { ...def.exit, maxHoldBars: 7 } };
    const v2 = await api.strategies.saveVersion(s.id, meta('API test strategy'), changed, 'max hold 7');
    expect(v2.version.versionNo).toBe(2);

    const done = new Promise<string>((resolve) => events.on((e) => { if (e.type === 'run.completed') resolve(e.run.id); }));
    const run = await api.backtests.start(s.id, { ...defaultSettings(def), range: '3M' });
    expect(run.versionNo).toBe(2);
    expect(run.snapshotId).toContain('demo-1D');
    const id = await done;
    const full = await api.backtests.get(id);
    expect(full.status).toBe('COMPLETED');
    expect(full.trades.every((t) => t.versionNo === 2)).toBe(true);
    const { strategy } = await api.strategies.get(s.id);
    expect(strategy.status).toBe('BACKTESTED');
  }, 30000);

  it('rejects invalid strategies with validation details and duplicate names', async () => {
    const bad = defaultDefinition();
    bad.exit = { ...bad.exit, stopLoss: null, maxHoldBars: null };
    await expect(api.strategies.create(meta('Invalid one'), bad, { asDraft: false })).rejects.toBeInstanceOf(ApiError);
    const draft = await api.strategies.create(meta('Invalid one'), bad, { asDraft: true });
    expect(draft.status).toBe('DRAFT');
    await expect(api.strategies.create(meta('invalid ONE'), defaultDefinition(), { asDraft: false })).rejects.toThrow(/already have/);
  });

  it('blocks a backtest when the timeframe has no data coverage', async () => {
    const def = defaultDefinition();
    def.setup.style = 'INTRADAY';
    def.setup.timeframe = '15m';
    def.entry.long.items.forEach((n) => { if (n.type === 'condition') n.tf = '15m'; });
    const s = await api.strategies.create(meta('Intraday no data'), def, { asDraft: false });
    await expect(api.backtests.start(s.id, defaultSettings(def))).rejects.toThrow(/No historical data/);
  });

  it('only deletes drafts or archived strategies', async () => {
    const s = await api.strategies.create(meta('Delete me'), defaultDefinition(), { asDraft: false });
    await expect(api.strategies.remove(s.id)).rejects.toThrow(/Archive/);
    await api.strategies.setArchived(s.id, true);
    await api.strategies.remove(s.id);
    await expect(api.strategies.get(s.id)).rejects.toThrow(/not found/);
  });
});
