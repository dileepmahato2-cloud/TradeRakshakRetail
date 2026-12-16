// BacktestRunner (LLD module engine.backtest).
// Runs the six-step loop from the LLD diagram on every trading day, in time order:
//   1. fill queued orders at the open   2. check price exits on high/low
//   3. close the candle (indicators)    4. evaluate exit conditions
//   5. evaluate entry trees, size, queue 6. mark equity to market
// Signals found at the close of day d are filled at the open of the symbol's next bar
// (default "next_open" timing), so no decision uses data that was not yet available.

import type {
  BacktestSettings, Candle, EquityPoint, ExitReason, Metrics, OpenPosition, SignalEvent, SignalKind, Trade, ValidationMessage,
} from '../types/backtest';
import type { Direction, GroupNode, PriceLevel, StrategyDefinition, Timeframe } from '../types/strategy';
import { countEnabled, evaluateGroup, SymbolContext } from '../core/conditions';
import { applySlippage, entrySide, exitSide, legCharges } from '../core/execution';
import { atrSeries, toOHLCV } from '../core/indicators';
import { computeMetrics } from '../core/metrics';
import { DAY_MS, isoToTs, tsToIso, type TradingCalendar } from '../core/timeframes';

export interface BacktestInput {
  definition: StrategyDefinition;
  versionNo: number;
  settings: BacktestSettings;
  /** Candles per symbol, including history before `from` for indicator warm-up. */
  data: Map<string, Candle[]>;
  calendar: TradingCalendar;
  from: string;
  to: string;
  onProgress?: (pct: number) => void;
  /** Called every ~250 days so a caller can yield to the UI thread. */
  yieldFn?: () => Promise<void>;
  isCancelled?: () => boolean;
  /** Keep a log of every signal, fill, rejection and exit (paper trading). */
  collectSignals?: boolean;
  /** Close open positions at the last close (backtests). Paper trading leaves them open. Default true. */
  closeAtEnd?: boolean;
  /** Reuse per-symbol indicator caches across runs on the same data (optimisation). */
  contextCache?: Map<string, SymbolContext>;
}

export interface BacktestOutput {
  trades: Trade[];
  equity: EquityPoint[];
  metrics: Metrics;
  warnings: ValidationMessage[];
  log: string[];
  signals: SignalEvent[];
  openPositions: OpenPosition[];
  pendingOrders: Array<{ symbol: string; direction: Dir; qty: number; signalTs: number }>;
}

type Dir = 'LONG' | 'SHORT';

interface Position {
  symbol: string;
  dir: Dir;
  qty: number;
  rawEntry: number;
  fillEntry: number;
  entryTs: number;
  entryBar: number;
  signalTs: number;
  sl: number | null;
  target: number | null;
  trailActive: boolean;
  trailLevel: number | null;
  entryCharges: number;
  entryValues: Record<string, number | null>;
  lastClose: number;
}

interface PendingEntry {
  symbol: string;
  dir: Dir;
  qty: number;
  signalTs: number;
  signalClose: number;
  atr: number | null;
  reserved: number;
  values: Record<string, number | null>;
}

interface PendingExit { reason: ExitReason; values: Record<string, number | null> }

const r2 = (x: number) => Math.round(x * 100) / 100;

function levelPrice(level: PriceLevel | null, ref: number, atr: number | null, dir: Dir, kind: 'sl' | 'target'): number | null {
  if (!level) return null;
  const sign = (dir === 'LONG') === (kind === 'target') ? 1 : -1;
  if (level.type === 'price') return level.value;
  if (level.type === 'pct') return ref * (1 + (sign * level.value) / 100);
  if (atr === null) return null;
  return ref + sign * level.value * atr;
}

export async function runBacktest(input: BacktestInput): Promise<BacktestOutput> {
  const { definition: def, settings: s, calendar } = input;
  const baseTf: Timeframe = def.setup.timeframe;
  const log: string[] = [];
  const warnings: ValidationMessage[] = [];
  const wantsLong = def.setup.direction !== 'SHORT' && countEnabled(def.entry.long) > 0;
  const wantsShort = def.setup.direction !== 'LONG' && countEnabled(def.entry.short) > 0;
  const entrySlip = Math.min(s.slippagePct, def.entry.maxSlippagePct);

  const symbols = [...input.data.keys()].sort();
  const ctx = new Map<string, SymbolContext>();
  const atr14 = new Map<string, number[]>();
  const barIndex = new Map<string, Map<number, number>>();
  for (const sym of symbols) {
    const candles = input.data.get(sym) ?? [];
    const cacheKey = `${sym}|${baseTf}|${candles.length}`;
    let cx = input.contextCache?.get(cacheKey);
    if (!cx) { cx = new SymbolContext(sym, candles, baseTf, calendar); input.contextCache?.set(cacheKey, cx); }
    ctx.set(sym, cx);
    atr14.set(sym, atrSeries(toOHLCV(candles), 14));
    barIndex.set(sym, new Map(candles.map((c, i) => [c.t, i])));
  }

  // Timeline = every bar timestamp of any symbol inside the range (trading days for Daily,
  // week-end days for Weekly). Calendar holidays never appear because no bar exists for them.
  const lo = isoToTs(input.from);
  const hi = isoToTs(input.to);
  const daySet = new Set<number>();
  for (const candles of input.data.values()) for (const c of candles) if (c.t >= lo && c.t <= hi) daySet.add(c.t);
  const days = [...daySet].sort((a, b) => a - b);
  const fromTs = days[0] ?? 0;
  const toTs = days[days.length - 1] ?? 0;

  let cash = s.capital;
  const positions = new Map<string, Position>();
  const pendingEntries = new Map<string, PendingEntry>();
  const pendingExits = new Map<string, PendingExit>();
  const trades: Trade[] = [];
  const equity: EquityPoint[] = [];
  let peak = s.capital;
  let tradeSeq = 0;
  let rejected = 0;
  let cancelled = 0;
  let ambiguous = 0;
  const closeAtEnd = input.closeAtEnd !== false;
  const signals: SignalEvent[] = [];
  const sig = (ts: number, symbol: string, direction: Dir, kind: SignalKind, price: number | null, qty: number | null, note: string,
    values: Record<string, number | null> = {}) => {
    if (input.collectSignals) signals.push({ ts, symbol, direction, kind, price: price === null ? null : r2(price), qty, note, values });
  };

  const positionValue = (p: Position, price: number) =>
    p.dir === 'LONG' ? p.qty * price : p.qty * (2 * p.fillEntry - price);
  const currentEquity = () => {
    let eq = cash;
    for (const p of positions.values()) eq += positionValue(p, p.lastClose);
    for (const pe of pendingEntries.values()) eq += pe.reserved;
    return eq;
  };

  const closePosition = (p: Position, rawExit: number, slip: number, ts: number, bar: number, reason: ExitReason,
    values: Record<string, number | null>, isAmbiguous = false) => {
    const side = exitSide(p.dir);
    const fill = applySlippage(rawExit, side, slip);
    const exitCharges = legCharges(side, fill, p.qty, s.charges).total;
    cash += positionValue(p, fill) - exitCharges;
    const sign = p.dir === 'LONG' ? 1 : -1;
    const gross = (rawExit - p.rawEntry) * p.qty * sign;
    const net = (fill - p.fillEntry) * p.qty * sign - p.entryCharges - exitCharges;
    const slippageCost = (Math.abs(p.fillEntry - p.rawEntry) + Math.abs(fill - rawExit)) * p.qty;
    const flag = isAmbiguous && s.sameCandleRule === 'flag';
    if (isAmbiguous) ambiguous++;
    trades.push({
      id: `T${String(++tradeSeq).padStart(5, '0')}`,
      symbol: p.symbol,
      direction: p.dir,
      versionNo: input.versionNo,
      signalTs: p.signalTs,
      entryTs: p.entryTs,
      entryPrice: r2(p.fillEntry),
      exitTs: ts,
      exitPrice: r2(fill),
      qty: p.qty,
      initialSl: p.sl === null ? null : r2(p.sl),
      initialTarget: p.target === null ? null : r2(p.target),
      exitReason: reason,
      holdingBars: bar - p.entryBar,
      holdingDays: Math.round((ts - p.entryTs) / DAY_MS),
      grossPnl: r2(gross),
      charges: r2(p.entryCharges + exitCharges),
      slippageCost: r2(slippageCost),
      netPnl: r2(net),
      returnPct: ((net) / (p.fillEntry * p.qty)) * 100,
      entryValues: p.entryValues,
      exitValues: values,
      timeframe: baseTf,
      ambiguous: flag,
    });
    positions.delete(p.symbol);
    sig(ts, p.symbol, p.dir, 'EXIT', fill, p.qty, `${reason.replace(/_/g, ' ').toLowerCase()} · net ${r2(net)}`, values);
  };

  const openPosition = (pe: PendingEntry, rawPrice: number, slip: number, ts: number, bar: number, atr: number | null): boolean => {
    const side = entrySide(pe.dir);
    const fill = applySlippage(rawPrice, side, slip);
    let qty = pe.qty;
    const chargesFor = (q: number) => legCharges(side, fill, q, s.charges).total;
    const available = cash + pe.reserved;
    while (qty > 0 && fill * qty + chargesFor(qty) > available) qty--;
    cash += pe.reserved;
    if (qty < 1) {
      rejected++;
      log.push(`${tsToIso(ts)} ${pe.symbol}: entry rejected, insufficient capital at fill.`);
      sig(ts, pe.symbol, pe.dir, 'REJECTED', rawPrice, null, 'insufficient capital at fill');
      return false;
    }
    const entryCharges = chargesFor(qty);
    cash -= fill * qty + entryCharges;
    positions.set(pe.symbol, {
      symbol: pe.symbol, dir: pe.dir, qty, rawEntry: rawPrice, fillEntry: fill, entryTs: ts, entryBar: bar,
      signalTs: pe.signalTs,
      sl: levelPrice(def.exit.stopLoss, fill, atr, pe.dir, 'sl'),
      target: levelPrice(def.exit.target, fill, atr, pe.dir, 'target'),
      trailActive: false, trailLevel: null, entryCharges, entryValues: pe.values, lastClose: rawPrice,
    });
    sig(ts, pe.symbol, pe.dir, 'ENTRY_FILLED', fill, qty, `${def.entry.orderType} fill`, pe.values);
    return true;
  };

  const sizeOrder = (dir: Dir, ref: number, atr: number | null): number => {
    const base = s.compounding ? currentEquity() : s.capital;
    let qty: number;
    switch (s.sizing.method) {
      case 'fixed_qty': qty = Math.floor(s.sizing.value); break;
      case 'fixed_amount': qty = Math.floor(s.sizing.value / ref); break;
      case 'pct_capital': qty = Math.floor((base * s.sizing.value) / 100 / ref); break;
      case 'risk_pct': {
        const sl = levelPrice(def.exit.stopLoss, ref, atr, dir, 'sl');
        const dist = sl === null ? 0 : Math.abs(ref - sl);
        qty = dist > 0 ? Math.floor((base * s.sizing.value) / 100 / dist) : 0;
        break;
      }
      default: qty = 0;
    }
    const capByAlloc = Math.floor((base * s.maxAllocPct) / 100 / ref);
    return Math.max(0, Math.min(qty, capByAlloc));
  };

  const groupFor = (dir: Dir): GroupNode => (dir === 'LONG' ? def.entry.long : def.entry.short);
  const exitGroupFor = (dir: Dir): GroupNode => (dir === 'LONG' ? def.exit.indicatorExitLong : def.exit.indicatorExitShort);

  for (let d = 0; d < days.length; d++) {
    if (input.isCancelled?.()) throw new Error('Backtest cancelled');
    const ts = days[d];
    const isLastDay = d === days.length - 1;
    const finalClose = isLastDay && closeAtEnd;
    const exitedToday = new Set<string>();

    for (const sym of symbols) {
      const i = barIndex.get(sym)!.get(ts);
      if (i === undefined) continue; // no bar for this symbol today (not listed / data gap)
      const c = input.data.get(sym)![i];
      const atr = atr14.get(sym)![i - 1] ?? null; // ATR known at the previous close
      const atrKnown = Number.isFinite(atr) ? atr : null;

      // ---- Step 1: fill queued orders at the open
      const px = pendingExits.get(sym);
      const pos0 = positions.get(sym);
      if (px && pos0) {
        closePosition(pos0, c.o, s.slippagePct, ts, i, px.reason, px.values);
        exitedToday.add(sym);
      }
      pendingExits.delete(sym);

      const pe = pendingEntries.get(sym);
      if (pe) {
        pendingEntries.delete(sym);
        const long = pe.dir === 'LONG';
        let raw: number | null = null;
        let slip = entrySlip;
        if (def.entry.orderType === 'market') raw = c.o;
        else if (def.entry.orderType === 'limit') {
          const lim = pe.signalClose * (1 + ((long ? -1 : 1) * def.entry.orderOffsetPct) / 100);
          slip = 0;
          if (long ? c.o <= lim : c.o >= lim) raw = c.o;
          else if (long ? c.l <= lim : c.h >= lim) raw = lim;
        } else {
          const stp = pe.signalClose * (1 + ((long ? 1 : -1) * def.entry.orderOffsetPct) / 100);
          if (long ? c.o >= stp : c.o <= stp) raw = c.o;
          else if (long ? c.h >= stp : c.l <= stp) raw = stp;
        }
        if (raw === null) {
          cash += pe.reserved;
          cancelled++;
          log.push(`${tsToIso(ts)} ${sym}: ${def.entry.orderType} order not triggered, cancelled.`);
          sig(ts, sym, pe.dir, 'CANCELLED', null, pe.qty, `${def.entry.orderType} order not triggered`);
        } else {
          openPosition(pe, raw, slip, ts, i, pe.atr);
        }
      }

      // ---- Step 2: price exits on the candle's high and low
      const pos = positions.get(sym);
      if (pos) {
        const long = pos.dir === 'LONG';
        const stop = pos.trailLevel !== null
          ? (pos.sl === null ? pos.trailLevel : long ? Math.max(pos.sl, pos.trailLevel) : Math.min(pos.sl, pos.trailLevel))
          : pos.sl;
        const stopReason: ExitReason = pos.trailLevel !== null && (pos.sl === null || stop === pos.trailLevel) ? 'TRAILING_STOP' : 'STOP_LOSS';
        const enteredToday = pos.entryTs === ts;
        const vals = { Open: c.o, High: c.h, Low: c.l, Stop: stop, Target: pos.target };
        if (!enteredToday && stop !== null && (long ? c.o <= stop : c.o >= stop)) {
          closePosition(pos, c.o, s.slippagePct, ts, i, stopReason, vals); // gapped through the stop
        } else if (!enteredToday && pos.target !== null && (long ? c.o >= pos.target : c.o <= pos.target)) {
          closePosition(pos, c.o, 0, ts, i, 'TARGET', vals);
        } else {
          const slHit = stop !== null && (long ? c.l <= stop : c.h >= stop);
          const tgHit = pos.target !== null && (long ? c.h >= pos.target : c.l <= pos.target);
          if (slHit) closePosition(pos, stop!, s.slippagePct, ts, i, stopReason, vals, tgHit);
          else if (tgHit) closePosition(pos, pos.target!, 0, ts, i, 'TARGET', vals);
        }
        if (!positions.has(sym)) exitedToday.add(sym);
        // Trailing level moves only after today's checks, so it applies from the next bar.
        const still = positions.get(sym);
        const tr = def.exit.trailing;
        if (still && tr) {
          const fav = long ? c.h : c.l;
          if (!still.trailActive && (long ? fav >= still.fillEntry * (1 + tr.activateAfterPct / 100) : fav <= still.fillEntry * (1 - tr.activateAfterPct / 100))) {
            still.trailActive = true;
          }
          if (still.trailActive) {
            const curAtr = atr14.get(sym)![i];
            const dist = tr.type === 'pct' ? fav * (tr.value / 100) : Number.isFinite(curAtr) ? tr.value * curAtr : null;
            if (dist !== null) {
              const lvl = long ? fav - dist : fav + dist;
              still.trailLevel = still.trailLevel === null ? lvl : long ? Math.max(still.trailLevel, lvl) : Math.min(still.trailLevel, lvl);
            }
          }
        }
      }

      // ---- Step 3: candle t closes (indicator series are causal and cached in the context)
      const cx = ctx.get(sym)!;
      const open = positions.get(sym);
      if (open) open.lastClose = c.c;

      // ---- Step 4: exit conditions at the close
      if (open) {
        const held = i - open.entryBar;
        let reason: ExitReason | null = null;
        let values: Record<string, number | null> = {};
        const exitGroup = exitGroupFor(open.dir);
        if (countEnabled(exitGroup) > 0) {
          const r = evaluateGroup(exitGroup, cx, i);
          if (r.result) { reason = 'INDICATOR_EXIT'; values = r.values; }
        }
        if (!reason && def.exit.oppositeSignal && def.setup.direction === 'BOTH') {
          const opp: Dir = open.dir === 'LONG' ? 'SHORT' : 'LONG';
          if (countEnabled(groupFor(opp)) > 0) {
            const r = evaluateGroup(groupFor(opp), cx, i);
            if (r.result) { reason = 'OPPOSITE_SIGNAL'; values = r.values; }
          }
        }
        if (reason) {
          if (def.entry.timing === 'next_open' && !finalClose) {
            pendingExits.set(sym, { reason, values });
            sig(ts, sym, open.dir, 'EXIT_SIGNAL', c.c, open.qty, `${reason.replace(/_/g, ' ').toLowerCase()} – exit at next open`, values);
          }
          else { closePosition(open, c.c, s.slippagePct, ts, i, reason, values); exitedToday.add(sym); }
        } else if (def.exit.maxHoldBars && held >= def.exit.maxHoldBars) {
          closePosition(open, c.c, s.slippagePct, ts, i, 'MAX_HOLD', { 'Bars held': held, Close: c.c });
          exitedToday.add(sym);
        }
      }

      // ---- Step 5: entry signals at the close
      if (finalClose || positions.has(sym) || pendingEntries.has(sym)) continue;
      if (exitedToday.has(sym) && def.entry.reentry === 'once_per_day') continue;
      if (exitedToday.has(sym)) continue; // never re-enter on the bar that closed the previous trade
      const longSig = wantsLong ? evaluateGroup(def.entry.long, cx, i) : null;
      const shortSig = wantsShort ? evaluateGroup(def.entry.short, cx, i) : null;
      const lOk = !!longSig?.result;
      const sOk = !!shortSig?.result;
      if (!lOk && !sOk) continue;
      if (lOk && sOk) { log.push(`${tsToIso(ts)} ${sym}: long and short signals together, both skipped.`); continue; }
      const dir: Dir = lOk ? 'LONG' : 'SHORT';
      const values = (lOk ? longSig : shortSig)!.values;
      if (positions.size + pendingEntries.size >= s.maxOpenPositions) {
        rejected++;
        log.push(`${tsToIso(ts)} ${sym}: ${dir.toLowerCase()} signal skipped, max open positions (${s.maxOpenPositions}) reached.`);
        sig(ts, sym, dir, 'REJECTED', c.c, null, `max open positions (${s.maxOpenPositions}) reached`, values);
        continue;
      }
      const atrNow = atr14.get(sym)![i];
      const atrSignal = Number.isFinite(atrNow) ? atrNow : atrKnown;
      let qty = sizeOrder(dir, c.c, atrSignal);
      const est = (q: number) => applySlippage(c.c, entrySide(dir), entrySlip) * q * 1.002; // small buffer for charges
      while (qty > 0 && est(qty) > cash) qty--;
      if (qty < 1) {
        rejected++;
        log.push(`${tsToIso(ts)} ${sym}: ${dir.toLowerCase()} signal rejected, position size below 1 share.`);
        sig(ts, sym, dir, 'REJECTED', c.c, null, 'position size below 1 share', values);
        continue;
      }
      const order: PendingEntry = { symbol: sym, dir, qty, signalTs: ts, signalClose: c.c, atr: atrSignal, reserved: 0, values };
      if (def.entry.timing === 'signal_close') {
        openPosition(order, c.c, entrySlip, ts, i, atrSignal);
        const p = positions.get(sym);
        if (p) p.lastClose = c.c;
      } else {
        order.reserved = est(qty);
        cash -= order.reserved;
        pendingEntries.set(sym, order);
        sig(ts, sym, dir, 'ENTRY_SIGNAL', c.c, qty, `${dir === 'LONG' ? 'buy' : 'sell short'} at next open`, values);
      }
    }

    // End of test: close everything still open at the last close.
    if (finalClose) {
      for (const p of [...positions.values()]) {
        const i = barIndex.get(p.symbol)!.get(ts) ?? -1;
        closePosition(p, p.lastClose, s.slippagePct, ts, i >= 0 ? i : p.entryBar, 'END_OF_TEST', { Close: p.lastClose });
      }
      for (const pe of pendingEntries.values()) cash += pe.reserved;
      pendingEntries.clear();
    }

    // ---- Step 6: mark to market at the close
    const eq = currentEquity();
    peak = Math.max(peak, eq);
    equity.push({ t: ts, equity: eq, drawdownPct: peak > 0 ? ((peak - eq) / peak) * 100 : 0, openPositions: positions.size });

    if (d % 50 === 0) input.onProgress?.(Math.round((d / days.length) * 100));
    if (d % 250 === 249 && input.yieldFn) await input.yieldFn();
  }
  input.onProgress?.(100);

  const metrics = computeMetrics(trades, equity, s.capital, fromTs, toTs);
  if (trades.length > 0 && trades.length < 30) {
    warnings.push({ code: 'V08', level: 'warning', message: `Only ${trades.length} trades – results may not be statistically reliable.` });
  }
  if (trades.length === 0) {
    warnings.push({ code: 'V22', level: 'warning', message: 'No trades: the entry conditions were never met in this period.' });
  }
  if (ambiguous > 0 && s.sameCandleRule === 'flag') {
    warnings.push({ code: 'V09', level: 'warning', message: `${ambiguous} trade${ambiguous > 1 ? 's' : ''} hit stop-loss and target in the same candle; stop-loss was assumed first.` });
  }
  if (rejected > 0) log.unshift(`${rejected} signal(s) rejected by capital or position limits.`);
  if (cancelled > 0) log.unshift(`${cancelled} limit/stop order(s) not triggered and cancelled.`);
  const openPositions: OpenPosition[] = [...positions.values()].map((p) => ({
    symbol: p.symbol, direction: p.dir, qty: p.qty, entryPrice: r2(p.fillEntry), entryTs: p.entryTs, lastClose: p.lastClose,
    unrealized: r2((p.lastClose - p.fillEntry) * p.qty * (p.dir === 'LONG' ? 1 : -1) - p.entryCharges),
    stop: p.trailLevel ?? p.sl, target: p.target,
  }));
  const pendingOrders = [...pendingEntries.values()].map((o) => ({ symbol: o.symbol, direction: o.dir, qty: o.qty, signalTs: o.signalTs }));
  return { trades, equity, metrics, warnings, log, signals, openPositions, pendingOrders };
}

export const directionAllows = (d: Direction, dir: Dir) => d === 'BOTH' || d === dir;
