// Strategy and backtest-settings validation (spec Section 10.1).
// Errors block save / run; warnings are shown but allow them.

import type { BacktestSettings, ValidationMessage } from '../types/backtest';
import { comparatorMeta } from '../types/catalog';
import type { GroupNode, Operand, StrategyDefinition, StrategyMeta, TreeNode } from '../types/strategy';
import { countConditions, countEnabled, groupDepth, operandLabel, sameOperand } from './conditions';
import { parseFormula } from './formula';
import { getIndicator } from './indicators';
import { isIntraday, tfRank, TIMEFRAME_LABEL } from './timeframes';

export const LIMITS = { maxConditionsPerGroup: 20, maxConditionsTotal: 50, maxDepth: 3, nameMin: 3, nameMax: 80, descMax: 500 };

const err = (code: string, message: string, path?: string): ValidationMessage => ({ code, level: 'error', message, path });
const warn = (code: string, message: string, path?: string): ValidationMessage => ({ code, level: 'warning', message, path });

function validateOperand(op: Operand | undefined, path: string, baseIntraday: boolean, out: ValidationMessage[]) {
  if (!op) { out.push(err('V01', 'Select an indicator, operator and value to complete this condition.', path)); return; }
  if (op.kind === 'value') {
    if (op.value === undefined || !Number.isFinite(op.value)) out.push(err('V01', 'Enter a number to complete this condition.', path));
    return;
  }
  if (op.kind === 'formula') {
    const f = parseFormula(op.formula ?? '');
    if (!f.ok) { out.push(err('V26', `Formula: ${f.error}.`, path)); return; }
    f.refs.forEach((r) => validateOperand(r, path, baseIntraday, out));
    return;
  }
  const d = getIndicator(op.id);
  if (!d) { out.push(err('V01', 'Select an indicator or price field.', path)); return; }
  for (const p of d.params) {
    const v = op.params?.[p.key];
    if (v === undefined || !Number.isFinite(v) || v < p.min || v > p.max) {
      out.push(err('V02', `${d.short} ${p.label.toLowerCase()} must be between ${p.min} and ${p.max}.`, path));
    }
  }
  if (d.intradayOnly && !baseIntraday) out.push(err('V12', `${d.short} needs an intraday timeframe.`, path));
}

export function validateTree(g: GroupNode, def: StrategyDefinition, path: string, out: ValidationMessage[], required: boolean) {
  const baseTf = def.setup.timeframe;
  const baseIntraday = isIntraday(baseTf);
  if (required && countEnabled(g) === 0) {
    out.push(err('V04', 'Add at least one condition here.', path));
  }
  if (groupDepth(g) > LIMITS.maxDepth) out.push(err('V14', `Groups can be nested at most ${LIMITS.maxDepth} levels deep.`, path));
  const visit = (n: TreeNode, p: string) => {
    if (n.type === 'group') {
      if (n.items.length > LIMITS.maxConditionsPerGroup) out.push(err('V14', `A group can hold at most ${LIMITS.maxConditionsPerGroup} items.`, p));
      if (n.enabled && n.items.length === 0 && p !== path) out.push(err('V04', 'This group has no conditions. Add one or delete the group.', p));
      n.items.forEach((it) => visit(it, `${p}/${it.id}`));
      return;
    }
    if (!n.enabled) return;
    const m = comparatorMeta(n.cmp);
    validateOperand(n.left, p, baseIntraday, out);
    if (m.needsRight) validateOperand(n.right, p, baseIntraday, out);
    if (m.needsRight2) validateOperand(n.right2, p, baseIntraday, out);
    if (m.needsN && (!n.n || n.n < 1 || n.n > 50)) out.push(err('V02', 'Bar count must be between 1 and 50.', p));
    if (m.needsRight && n.left?.kind === 'value' && n.right?.kind === 'value') {
      out.push(err('V18', 'Compare at least one indicator or price field, not two numbers.', p));
    }
    if (m.needsRight && !m.needsRight2 && sameOperand(n.left, n.right)) {
      out.push(err('V25', `Both sides are ${operandLabel(n.left)}, so this can never be true. Change a period or pick another indicator on one side.`, p));
    }
    if (tfRank(n.tf) < tfRank(baseTf)) {
      out.push(err('V03', `Condition timeframe cannot be lower than the strategy timeframe (${TIMEFRAME_LABEL[baseTf]}).`, p));
    }
    if (n.candle === 'current' && n.tf !== baseTf) {
      out.push(err('V11', 'Current (live) candle is only available on the strategy timeframe.', p));
    }
    if (n.offset < 0 || n.offset > 50) out.push(err('V02', 'Offset must be between 0 and 50 bars.', p));
    if (n.cmp === 'between' && n.right.kind === 'value' && n.right2?.kind === 'value'
      && (n.right.value ?? 0) > (n.right2.value ?? 0)) {
      out.push(warn('V15', `Lower bound ${operandLabel(n.right)} is above upper bound ${operandLabel(n.right2)}; they will be swapped.`, p));
    }
  };
  g.items.forEach((it) => visit(it, `${path}/${it.id}`));
}

export function validateMeta(meta: StrategyMeta): ValidationMessage[] {
  const out: ValidationMessage[] = [];
  const name = meta.name.trim();
  if (name.length < LIMITS.nameMin || name.length > LIMITS.nameMax) {
    out.push(err('V13', `Strategy name must be ${LIMITS.nameMin}–${LIMITS.nameMax} characters.`, 'meta.name'));
  }
  if (meta.description.length > LIMITS.descMax) out.push(err('V13', `Description can be at most ${LIMITS.descMax} characters.`, 'meta.description'));
  return out;
}

export function validateDefinition(def: StrategyDefinition): ValidationMessage[] {
  const out: ValidationMessage[] = [];
  const { setup, entry, exit } = def;
  const intradayTf = isIntraday(setup.timeframe);
  const wantsLong = setup.direction !== 'SHORT';
  const wantsShort = setup.direction !== 'LONG';

  if ((setup.universe === 'WATCHLIST' || setup.universe === 'SINGLE') && setup.symbols.length === 0) {
    out.push(err('V16', 'Pick at least one symbol for this universe.', 'setup.symbols'));
  }
  if (setup.segment === 'NSE_FO' && !['FNO', 'WATCHLIST', 'SINGLE'].includes(setup.universe)) {
    out.push(err('V24', 'For NSE F&O choose the F&O stocks universe, a watchlist or a single symbol.', 'setup.universe'));
  }
  if (setup.segment === 'MCX') out.push(err('V24', 'Commodity (MCX) data is not connected yet.', 'setup.segment'));
  if (setup.style === 'INTRADAY' && !intradayTf) out.push(err('V17', 'Intraday strategies need a timeframe below 1 day.', 'setup.timeframe'));
  if (setup.style === 'LONG_TERM' && intradayTf) out.push(err('V17', 'Long-term strategies need a Daily or higher timeframe.', 'setup.timeframe'));
  const cashSegment = setup.segment === 'NSE_EQ' || setup.segment === 'BSE_EQ';
  if (wantsShort && cashSegment && setup.style !== 'INTRADAY') {
    out.push(err('V06', 'Short trades are not allowed for overnight cash-equity positions. Use Intraday style or the F&O segment.', 'setup.direction'));
  }

  if (wantsLong) validateTree(entry.long, def, 'entry.long', out, true);
  if (wantsShort) validateTree(entry.short, def, 'entry.short', out, true);
  validateTree(exit.indicatorExitLong, def, 'exit.indicatorExitLong', out, false);
  validateTree(exit.indicatorExitShort, def, 'exit.indicatorExitShort', out, false);

  const total = countConditions(entry.long) + countConditions(entry.short)
    + countConditions(exit.indicatorExitLong) + countConditions(exit.indicatorExitShort);
  if (total > LIMITS.maxConditionsTotal) out.push(err('V14', `A strategy can hold at most ${LIMITS.maxConditionsTotal} conditions (now ${total}).`));

  const hasIndicatorExit = (wantsLong && countEnabled(exit.indicatorExitLong) > 0) || (wantsShort && countEnabled(exit.indicatorExitShort) > 0);
  const hasExit = !!exit.stopLoss || !!exit.trailing || hasIndicatorExit || exit.oppositeSignal || !!exit.maxHoldBars || !!exit.timeExit;
  if (!hasExit) out.push(err('V05', 'Add a stop-loss or an exit condition before saving.', 'exit'));
  const positive = (v: number | undefined) => v !== undefined && Number.isFinite(v) && v > 0;
  if (exit.stopLoss && !positive(exit.stopLoss.value)) out.push(err('V02', 'Stop-loss must be greater than 0.', 'exit.stopLoss'));
  if (exit.target && !positive(exit.target.value)) out.push(err('V02', 'Target must be greater than 0.', 'exit.target'));
  if (exit.stopLoss?.type === 'pct' && exit.stopLoss.value >= 100) out.push(err('V02', 'Stop-loss % must be below 100.', 'exit.stopLoss'));
  if (exit.trailing && !positive(exit.trailing.value)) out.push(err('V02', 'Trailing distance must be greater than 0.', 'exit.trailing'));
  if (exit.maxHoldBars !== null && (exit.maxHoldBars < 1 || exit.maxHoldBars > 5000)) out.push(err('V02', 'Max holding period must be 1–5000 bars.', 'exit.maxHoldBars'));
  if (entry.maxSlippagePct < 0 || entry.maxSlippagePct > 2) out.push(err('V02', 'Max entry slippage must be 0–2%.', 'entry.maxSlippagePct'));
  if (entry.orderType !== 'market' && (entry.orderOffsetPct <= 0 || entry.orderOffsetPct > 10)) {
    out.push(err('V02', 'Limit/stop distance must be between 0 and 10%.', 'entry.orderOffsetPct'));
  }
  if (exit.oppositeSignal && setup.direction !== 'BOTH') {
    out.push(warn('V19', 'Opposite-signal exit only has an effect when Direction is Both.', 'exit.oppositeSignal'));
  }
  return out;
}

export function validateSettings(s: BacktestSettings, def: StrategyDefinition): ValidationMessage[] {
  const out: ValidationMessage[] = [];
  if (!(s.capital >= 10_000 && s.capital <= 100_000_000)) out.push(err('V20', 'Initial capital must be between ₹10,000 and ₹10,00,00,000.', 'capital'));
  if (!(s.sizing.value > 0)) out.push(err('V20', 'Position size must be greater than 0.', 'sizing'));
  if ((s.sizing.method === 'pct_capital' || s.sizing.method === 'risk_pct') && s.sizing.value > 100) out.push(err('V20', 'Percentage sizing must be at most 100%.', 'sizing'));
  if (s.sizing.method === 'risk_pct' && !def.exit.stopLoss) out.push(err('V20', 'Risk-based sizing needs a stop-loss in the exit rules.', 'sizing'));
  if (!(s.maxOpenPositions >= 1 && s.maxOpenPositions <= 50)) out.push(err('V20', 'Max open positions must be 1–50.', 'maxOpenPositions'));
  if (!(s.maxAllocPct > 0 && s.maxAllocPct <= 100)) out.push(err('V20', 'Max allocation per instrument must be 1–100%.', 'maxAllocPct'));
  if (!(s.slippagePct >= 0 && s.slippagePct <= 2)) out.push(err('V20', 'Slippage must be 0–2% per side.', 'slippagePct'));
  if (s.range === 'CUSTOM') {
    if (!s.from || !s.to) out.push(err('V20', 'Pick a custom start and end date.', 'range'));
    else if (s.from >= s.to) out.push(err('V20', 'Start date must be before end date.', 'range'));
  }
  if (tfRank(s.timeframe) !== tfRank(def.setup.timeframe)) {
    out.push(warn('V21', 'Backtest timeframe differs from the strategy timeframe; the strategy timeframe is used.', 'timeframe'));
  }
  return out;
}

export const hasErrors = (msgs: ValidationMessage[]) => msgs.some((m) => m.level === 'error');
