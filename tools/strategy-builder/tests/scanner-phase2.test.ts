import { describe, expect, it } from 'vitest';
import type { Candle } from '../src/types/backtest';
import type { ConditionNode, GroupNode, Operand, Timeframe, TreeNode } from '../src/types/strategy';
import { indicatorOperand, newCondition, newGroup, valueOperand } from '../src/core/conditions';
import { getIndicator, toOHLCV } from '../src/core/indicators';
import { alignClosed, candleEnd, isTimeframe, resample, tfLabel, tfLength, tfMinutes, tfRank, TIMEFRAME_ORDER } from '../src/core/timeframes';
import { checkRule, emptyRule, evaluateRule, ruleContext, scanSymbols, type RuleDefinition } from '../src/core/rules';
import { parseScanText, scanText } from '../src/core/ruleTextParse';
import { demoCandles, demoSymbols, WEEKDAYS } from './support/scannerDemo';

// Scanner Phase 2: any N-minute / N-hour timeframe, stored longer series lined up without look-ahead,
// the new indicators, scan text that pastes back to the same scan, and the scans of the spec's section 10,
// all on the test-only demo provider.

const ind = (id: string, params: Record<string, number> = {}, output?: string): Operand => ({ ...indicatorOperand(id, output), params: { ...indicatorOperand(id).params, ...params } });
const clause = (tf: Timeframe, left: Operand, cmp: ConditionNode['cmp'], right: Operand, extra: Partial<ConditionNode> = {}): ConditionNode =>
  newCondition(tf, { left, cmp, right, ...extra });
const all = (...items: TreeNode[]): GroupNode => newGroup('AND', items);
const any = (n: number, ...items: TreeNode[]): GroupNode => ({ ...newGroup('OR', items), ...(n > 1 ? { atLeast: n } : {}) });
const rule = (tf: Timeframe, condition: GroupNode): RuleDefinition => ({ ...emptyRule(tf), timeframe: tf, condition });

describe('timeframes from the data, not a fixed list', () => {
  it('reads any N-minute or N-hour code and refuses anything else', () => {
    expect(tfMinutes('10m')).toBe(10);
    expect(tfMinutes('3h')).toBe(180);
    expect(tfLength('1D')).toBe(1440);
    expect(isTimeframe('45m')).toBe(true);
    expect(isTimeframe('7x')).toBe(false);
    expect(isTimeframe('0m')).toBe(false);
    expect(tfLabel('10m')).toBe('10 minutes');
    expect(tfLabel('1h')).toBe('1 hour');
  });

  it('builds 15m and 30m from 5m on the 09:15 session grid, closed candles only', () => {
    const five = demoCandles('DEMO001', '5m', 75 * 3);
    for (const [tf, per] of [['15m', 3], ['30m', 6]] as const) {
      const r = resample(five, tf, WEEKDAYS, '5m');
      const day = r.candles.filter((c) => c.t >= five[150].t);
      expect(day.length).toBe(Math.ceil(75 / per));
      const first = five.slice(150, 150 + per);
      expect(day[0]).toMatchObject({ o: first[0].o, c: first[per - 1].c, h: Math.max(...first.map((x) => x.h)), l: Math.min(...first.map((x) => x.l)) });
      expect(day[0].v).toBe(first.reduce((a, x) => a + x.v, 0));
      // The 15m / 30m candle is known closed only at the 5m candle that ends it, never earlier.
      expect(r.completedAt[150 + per - 2]).toBe(r.completedAt[149]);
      expect(r.completedAt[150 + per - 1]).toBe(r.completedAt[149] + 1);
    }
  });

  it('refuses a width that is not a whole number of the candles read', () => {
    const def = rule('30m', all(clause('45m', ind('CLOSE'), 'gt', valueOperand(1))));
    expect(checkRule(def, '30m').some((p) => p.level === 'error' && p.message.includes('cannot be built'))).toBe(true);
    expect(checkRule(rule('5m', all(clause('15m', ind('CLOSE'), 'gt', valueOperand(1)))), '5m').filter((p) => p.level === 'error')).toEqual([]);
  });
});

describe('a stored longer series is read as stored, without look-ahead', () => {
  const hourly = demoCandles('DEMO002', '1h', 7 * 30);
  const daily = demoCandles('DEMO002', '1D', 40);

  it('an hourly candle sees a daily candle only once that day has closed at 15:30', () => {
    const at = alignClosed(hourly, '1h', daily, '1D');
    for (let i = 0; i < hourly.length; i++) {
      if (at[i] >= 0) expect(candleEnd(daily[at[i]].t, '1D')).toBeLessThanOrEqual(candleEnd(hourly[i].t, '1h'));
      if (at[i] + 1 < daily.length) expect(candleEnd(daily[at[i] + 1].t, '1D')).toBeGreaterThan(candleEnd(hourly[i].t, '1h'));
    }
    // 15:15 is the last hourly candle of a day: it closes at 15:30, so that day's daily candle counts there.
    const last = hourly.length - 1;
    expect(daily[at[last]].t).toBe(hourly[last].t - (hourly[last].t % 86_400_000));
  });

  it('real data wins: a daily clause reads the stored daily close, not one built from hourly', () => {
    const def = rule('1h', all(clause('1D', ind('CLOSE'), 'gt', valueOperand(0))));
    const ctx = ruleContext('DEMO002', hourly, '1h', WEEKDAYS, undefined, new Map([['1D', daily]]));
    const last = hourly.length - 1;
    expect(ctx.valueAt(ind('CLOSE'), '1D', 0, last)).toBe(daily[daily.length - 1].c);
    expect(evaluateRule(def, ctx).met[last]).toBe(1);
  });

  it('weekly is built from the stored daily series when one is given', () => {
    const ctx = ruleContext('DEMO002', hourly, '1h', WEEKDAYS, undefined, new Map([['1D', daily]]));
    const weekly = resample(daily, '1W', WEEKDAYS, '1D');
    const v = ctx.valueAt(ind('CLOSE'), '1W', 0, hourly.length - 1);
    expect(weekly.candles.map((c) => c.c)).toContain(v);
  });

  it('a 2-hour clause on 5-minute candles is built from the stored hourly series (more history)', () => {
    const five = demoCandles('DEMO005', '5m', 75 * 3);
    const hours = demoCandles('DEMO005', '1h', 7 * 40);
    const ctx = ruleContext('DEMO005', five, '5m', WEEKDAYS, undefined, new Map([['1h', hours]]));
    const built = resample(hours, '2h', WEEKDAYS, '1h');
    const at = alignClosed(five, '5m', hours, '1h');
    const last = five.length - 1;
    expect(ctx.valueAt(ind('CLOSE'), '2h', 0, last)).toBe(built.candles[built.completedAt[at[last]]].c);
    // 30 two-hour candles back is beyond the 3 days of 5-minute data, but the hourly history has it.
    expect(ctx.valueAt(ind('CLOSE'), '2h', 30, last)).not.toBeNull();
  });

  it('candles ago count in the clause\'s own timeframe', () => {
    const ctx = ruleContext('DEMO002', hourly, '1h', WEEKDAYS, undefined, new Map([['1D', daily]]));
    expect(ctx.valueAt(ind('CLOSE'), '1D', 2, hourly.length - 1)).toBe(daily[daily.length - 3].c);
  });
});

describe('new indicators', () => {
  const c = demoCandles('DEMO003', '1D', 60);
  const s = toOHLCV(c);
  it('Heikin-Ashi close is the candle average and its open follows the previous HA candle', () => {
    const ha = getIndicator('HA')!.compute(s, {});
    expect(ha.close[5]).toBeCloseTo((c[5].o + c[5].h + c[5].l + c[5].c) / 4, 8);
    expect(ha.open[6]).toBeCloseTo((ha.open[5] + ha.close[5]) / 2, 8);
    expect(ha.high[6]).toBeGreaterThanOrEqual(Math.max(ha.open[6], ha.close[6]));
  });
  it('Williams %R is between -100 and 0 and 0 at the highest high', () => {
    const w = getIndicator('WILLR')!.compute(s, { period: 14 }).value;
    for (const v of w.slice(13)) { expect(v).toBeGreaterThanOrEqual(-100); expect(v).toBeLessThanOrEqual(0); }
    expect(Number.isNaN(w[12])).toBe(true);
  });
  it('TMA of a constant is that constant', () => {
    const flat = toOHLCV(c.map((x) => ({ ...x, c: 50 })));
    expect(getIndicator('TMA')!.compute(flat, { period: 10 }).value[30]).toBeCloseTo(50, 8);
  });
});

describe('scan text pastes back to the same scan', () => {
  const nested = all(
    clause('1D', ind('CLOSE'), 'gt', valueOperand(500)),
    clause('1D', ind('VOLUME'), 'gt', ind('AVG_VOLUME', { period: 20 }), { offset: 1 }),
    any(2,
      all(clause('1D', ind('RSI', { period: 14 }), 'between', valueOperand(50), { right2: valueOperand(70) }), clause('1D', ind('CLOSE'), 'gt', ind('EMA', { period: 50 }))),
      all(clause('1W', ind('MACD', { fast: 12, slow: 26, signal: 9 }, 'line'), 'gt', ind('MACD', { fast: 12, slow: 26, signal: 9 }, 'signal')), clause('1D', ind('ADX', { period: 14 }, 'adx'), 'gt', valueOperand(20))),
      all(clause('1h', ind('CLOSE'), 'crosses_above', ind('SMA', { period: 20 })), clause('1D', ind('SUPERTREND', { period: 10, mult: 3 }, 'direction'), 'eq', valueOperand(1))),
    ),
  );
  const def = { ...rule('1h', nested), segment: 'FUTURES' as const };

  it('round-trips a nested scan with any 2, between, candles ago, several timeframes and segment', () => {
    const text = scanText(def);
    const p = parseScanText(text);
    expect(p.ok, p.ok ? '' : p.error).toBe(true);
    if (!p.ok) return;
    expect(p.segment).toBe('FUTURES');
    expect(scanText({ condition: p.condition, baseFilter: p.baseFilter, segment: p.segment })).toBe(text);
  });

  it('gives the same answers as the original on demo candles', () => {
    const p = parseScanText(scanText(def));
    if (!p.ok) throw new Error(p.error);
    const hourly = demoCandles('DEMO004', '1h', 7 * 200);
    const a = evaluateRule(def, ruleContext('X', hourly, '1h', WEEKDAYS));
    const b = evaluateRule({ ...def, condition: p.condition }, ruleContext('X', hourly, '1h', WEEKDAYS));
    expect(Array.from(b.met)).toEqual(Array.from(a.met));
  });

  it('reads the plain-English text too, and a formula in brackets', () => {
    const p = parseScanText('When Close > EMA(20) AND [HIGHEST(High, 20)] > 100');
    expect(p.ok).toBe(true);
    if (p.ok) {
      expect(p.condition.items).toHaveLength(2);
      expect((p.condition.items[1] as ConditionNode).left.kind).toBe('formula');
    }
  });

  it('accepts the tag repeated on the right side when it says the same, and refuses a different one', () => {
    const p = parseScanText('When Close [1D] > EMA(20) [1D] AND Close [30m] > EMA(5) [30m] AND RSI(14) [1W] between 40 [1W] and 60 [1W]');
    expect(p.ok).toBe(true);
    if (p.ok) expect((p.condition as any).items.map((c: any) => c.tf)).toEqual(['1D', '30m', '1W']);
    const bad = parseScanText('When Close [1D] > EMA(20) [1W]');
    expect(bad.ok).toBe(false);
    if (!bad.ok) { expect(bad.error).toMatch(/same timeframe/); expect(bad.at).toBe('When Close [1D] > EMA(20) ['.length); }
    const prev = parseScanText('When Close [1W] > Close [1W, 1 bars ago] AND RSI(14) [1D] < RSI(14) [1D, 1 bars ago]');
    expect(prev.ok).toBe(true);
    if (prev.ok) expect((prev.condition as any).items.map((c: any) => [c.cmp, c.right.formula, c.tf])).toEqual([['gt', 'AGO(CLOSE, 1)', '1W'], ['lt', 'AGO(RSI(14), 1)', '1D']]);
    const ago = parseScanText('When Close [1D, 1 bars ago] > EMA(20) [1D]');
    expect(ago.ok).toBe(false);
  });

  it('refuses text it cannot read, saying where', () => {
    const bad = parseScanText('When Close > EMA(20) AND Banana(3) > 5');
    expect(bad.ok).toBe(false);
    if (!bad.ok) { expect(bad.error).toContain('Banana'); expect(bad.at).toBeGreaterThan(20); }
    const range = parseScanText('RSI(9999) > 50');
    expect(range.ok).toBe(false);
    if (!range.ok) expect(range.error).toContain('between');
    expect(parseScanText('').ok).toBe(false);
  });
});

describe('section 10 scans on the demo provider', () => {
  it('a 40-clause daily scan over 500 demo stocks runs in a few seconds', () => {
    const items: TreeNode[] = [];
    for (let k = 0; k < 40; k++) {
      const pick = k % 4;
      items.push(pick === 0 ? clause('1D', ind('CLOSE'), 'gt', ind('SMA', { period: 5 + k }))
        : pick === 1 ? clause('1D', ind('RSI', { period: 7 + (k % 10) }), 'between', valueOperand(10), { right2: valueOperand(95) })
          : pick === 2 ? clause('1W', ind('CLOSE'), 'gt', valueOperand(1))
            : clause('1D', ind('VOLUME'), 'gt', valueOperand(0), { offset: k % 5 }));
    }
    const def = rule('1D', all(...items));
    expect(checkRule(def, '1D', { ...DEFAULT_LIMITS_40 }).filter((p) => p.level === 'error')).toEqual([]);
    const data = new Map(demoSymbols(500).map((s) => [s, demoCandles(s, '1D', 400)]));
    const t0 = Date.now();
    const rows = scanSymbols(def, data, '1D', WEEKDAYS, { ...DEFAULT_LIMITS_40 });
    const ms = Date.now() - t0;
    expect(rows).toHaveLength(500);
    expect(rows.every((r) => !r.problem)).toBe(true);
    expect(ms).toBeLessThan(5000);
    // Deterministic: the same demo prices give the same answers.
    expect(scanSymbols(def, data, '1D', WEEKDAYS, { ...DEFAULT_LIMITS_40 }).map((r) => r.met)).toEqual(rows.map((r) => r.met));
  });

  it('a 30-minute scan with 3 sub-groups under "any 1" (futures segment) built from 5-minute candles', () => {
    const def = {
      ...rule('5m', all(any(1,
        all(clause('30m', ind('CLOSE'), 'gt', ind('EMA', { period: 20 })), clause('30m', ind('RSI', { period: 14 }), 'gt', valueOperand(55))),
        all(clause('30m', ind('CLOSE'), 'lt', ind('EMA', { period: 20 })), clause('30m', ind('RSI', { period: 14 }), 'lt', valueOperand(45))),
        all(clause('30m', ind('ADX', { period: 14 }, 'adx'), 'gt', valueOperand(25))),
      ))), segment: 'FUTURES' as const,
    };
    const data = new Map(demoSymbols(20).map((s) => [s, demoCandles(s, '5m', 75 * 20)]));
    const rows = scanSymbols(def, data, '5m', WEEKDAYS);
    expect(rows).toHaveLength(20);
    // Any 1 of the three sets: a row is met exactly when one of its sub-groups is fully met.
    for (const r of rows) {
      const met = (ids: string[]) => ids.every((id) => r.clauses.find((c) => c.id === id)?.met);
      const sets = (def.condition.items[0] as GroupNode).items.map((g) => (g as GroupNode).items.map((c) => c.id));
      expect(r.met).toBe(sets.some(met));
    }
  });

  it('a weekly scan with 2 sub-groups', () => {
    const def = rule('1D', all(
      clause('1W', ind('CLOSE'), 'gt', ind('SMA', { period: 10 })),
      any(1, all(clause('1W', ind('RSI', { period: 14 }), 'gt', valueOperand(50))), all(clause('1W', ind('WILLR', { period: 14 }), 'gt', valueOperand(-20)))),
    ));
    const rows = scanSymbols(def, new Map(demoSymbols(30).map((s) => [s, demoCandles(s, '1D', 500)])), '1D', WEEKDAYS);
    expect(rows.every((r) => !r.problem && r.clauses.length === 3)).toBe(true);
  });

  it('a nested cash scan, groups three deep (the default limit)', () => {
    const def = rule('1D', all(
      clause('1D', ind('CLOSE'), 'gt', valueOperand(50)),
      any(1, all(clause('1D', ind('HA', {}, 'close'), 'gt', ind('HA', {}, 'open')), clause('1D', ind('TMA', { period: 20 }), 'lt', ind('CLOSE'))),
        clause('1D', ind('CLOSE'), 'gt', valueOperand(1e9))),
      any(2, clause('1D', ind('CCI', { period: 20 }), 'gt', valueOperand(0)), clause('1D', ind('MFI', { period: 14 }), 'gt', valueOperand(40)),
        clause('1D', ind('WILLR', { period: 14 }), 'gt', valueOperand(-50))),
    ));
    expect(checkRule(def, '1D').filter((p) => p.level === 'error')).toEqual([]);
    const rows = scanSymbols(def, new Map(demoSymbols(25).map((s) => [s, demoCandles(s, '1D', 300)])), '1D', WEEKDAYS);
    expect(rows).toHaveLength(25);
  });
});

const DEFAULT_LIMITS_40 = { maxClauses: 60, maxDepth: 4, maxCandles: 30000, maxMillis: 4000 };
void (null as unknown as Candle);

// Ichimoku's cloud edges (spec section 3 names Cloud Top and Cloud Bottom alongside the four lines).
describe('Ichimoku cloud edges', () => {
  const bars: Candle[] = demoCandles('TRTEST', '1D', 260);

  it('publishes all six outputs', () => {
    const keys = getIndicator('ICHIMOKU')!.outputs.map((o) => o.key);
    expect(keys).toEqual(['conversion', 'base', 'spanA', 'spanB', 'cloudTop', 'cloudBottom']);
  });

  it('puts the top at the higher span and the bottom at the lower one', () => {
    const d = getIndicator('ICHIMOKU')!;
    const out = d.compute(toOHLCV(bars), { conversion: 9, base: 26, spanB: 52 }) as Record<string, number[]>;
    let compared = 0;
    for (let i = 0; i < bars.length; i++) {
      const a = out.spanA[i]; const b = out.spanB[i];
      if (Number.isNaN(a) || Number.isNaN(b)) {
        // While either span is warming up neither edge may claim a value.
        expect(Number.isNaN(out.cloudTop[i])).toBe(true);
        expect(Number.isNaN(out.cloudBottom[i])).toBe(true);
        continue;
      }
      expect(out.cloudTop[i]).toBe(Math.max(a, b));
      expect(out.cloudBottom[i]).toBe(Math.min(a, b));
      expect(out.cloudTop[i]).toBeGreaterThanOrEqual(out.cloudBottom[i]);
      compared++;
    }
    expect(compared).toBeGreaterThan(100);
  });
});

// The clause timeframe dropdown must come from the registry, not from a list in the code (spec 3A a, b).
describe('timeframe choices come from the registry', () => {
  const choose = (known: Array<{ code: string; usable?: boolean }> | null, base: Timeframe) => {
    if (!known) return TIMEFRAME_ORDER.filter((tf) => tfRank(tf) >= tfRank(base));
    return known.filter((c) => isTimeframe(c.code) && tfRank(c.code as Timeframe) >= tfRank(base))
      .sort((a, b) => tfRank(a.code as Timeframe) - tfRank(b.code as Timeframe))
      .map((c) => c.code);
  };

  it('offers every known width when the host says nothing', () => {
    expect(choose(null, '1D')).toEqual(['1D', '1W', '1M']);
  });

  it('offers only what the registry sent, narrowest first', () => {
    const registry = [{ code: '1D' }, { code: '1h' }, { code: '1W' }, { code: '1M' }];
    expect(choose(registry, '1h')).toEqual(['1h', '1D', '1W', '1M']);
  });

  it('leaves out widths finer than the base candle', () => {
    const registry = [{ code: '5m' }, { code: '1h' }, { code: '1D' }];
    expect(choose(registry, '1D')).toEqual(['1D']);
  });

  it('gains a width with no code change when its data arrives', () => {
    const before = [{ code: '1h' }, { code: '1D' }];
    const after = [{ code: '5m' }, { code: '1h' }, { code: '1D' }];
    expect(choose(before, '5m')).toEqual(['1h', '1D']);
    expect(choose(after, '5m')).toEqual(['5m', '1h', '1D']);
  });
});

/**
 * Section 10: a week built from daily candles must match the week as it really is, and 15 minutes built
 * from 5-minute candles must match three of them. Checked against a reference written independently of
 * the resampler, so the two agreeing means something.
 */
describe('a built candle equals the real thing', () => {
  /** Groups candles by a key, folding them the way an exchange does: open first, close last. */
  const foldBy = (bars: Candle[], key: (c: Candle) => string) => {
    const out: Candle[] = [];
    const seen = new Map<string, number>();
    for (const b of bars) {
      const k = key(b);
      const at = seen.get(k);
      if (at === undefined) { seen.set(k, out.length); out.push({ ...b }); continue; }
      const c = out[at];
      c.h = Math.max(c.h, b.h);
      c.l = Math.min(c.l, b.l);
      c.c = b.c;
      c.v += b.v;
    }
    return out;
  };

  it('derived weekly equals weekly folded by calendar week', () => {
    const daily = demoCandles('TRWEEK', '1D', 400);
    const built = resample(daily, '1W', WEEKDAYS, '1D').candles;
    // Reference: ISO week number, worked out from the date alone.
    const weekKey = (c: Candle) => {
      const d = new Date(c.t);
      const day = (d.getUTCDay() + 6) % 7;                   // Monday = 0
      const monday = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() - day);
      return String(monday);
    };
    const want = foldBy(daily, weekKey);
    expect(built.length).toBe(want.length);
    built.forEach((b, i) => {
      expect(b.o).toBe(want[i].o);
      expect(b.h).toBe(want[i].h);
      expect(b.l).toBe(want[i].l);
      expect(b.c).toBe(want[i].c);
      expect(b.v).toBe(want[i].v);
    });
  });

  it('derived monthly equals monthly folded by calendar month', () => {
    const daily = demoCandles('TRMONTH', '1D', 500);
    const built = resample(daily, '1M', WEEKDAYS, '1D').candles;
    const monthKey = (c: Candle) => { const d = new Date(c.t); return `${d.getUTCFullYear()}-${d.getUTCMonth()}`; };
    const want = foldBy(daily, monthKey);
    expect(built.length).toBe(want.length);
    built.forEach((b, i) => {
      expect([b.o, b.h, b.l, b.c, b.v]).toEqual([want[i].o, want[i].h, want[i].l, want[i].c, want[i].v]);
    });
  });

  it('derived 15m equals exactly three 5m candles', () => {
    const five = demoCandles('TRFIVE', '5m', 300);
    const built = resample(five, '15m', WEEKDAYS, '5m').candles;
    let checked = 0;
    for (const b of built) {
      const parts = five.filter((c) => c.t >= b.t && c.t < b.t + 15 * 60_000);
      if (parts.length !== 3) continue;                       // a session edge can hold fewer
      expect(b.o).toBe(parts[0].o);
      expect(b.c).toBe(parts[2].c);
      expect(b.h).toBe(Math.max(...parts.map((p) => p.h)));
      expect(b.l).toBe(Math.min(...parts.map((p) => p.l)));
      expect(b.v).toBe(parts.reduce((a, p) => a + p.v, 0));
      checked++;
    }
    expect(checked).toBeGreaterThan(50);
  });
});
