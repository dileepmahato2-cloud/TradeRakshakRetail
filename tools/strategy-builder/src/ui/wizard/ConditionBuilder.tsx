// Condition builder (spec Section 4.2): operand pickers, comparators, nested AND/OR groups,
// reorder / duplicate / enable / delete, inline validation and a live logic preview.
//
// Two presentations share this one component. The backtest wizard shows every clause as an open form,
// as it always has. A Scanner rule shows each clause as a sentence of chips that opens on a tap, which
// is how a scan of forty filters stays readable on a phone (spec sections 2 and 5).

import { createContext, Fragment, useContext, useMemo, useRef, useState, type ReactNode } from 'react';
import type { ValidationMessage } from '../../types/backtest';
import { COMPARATORS, comparatorMeta, type IndicatorMeta } from '../../types/catalog';
import type { ConditionNode, GroupNode, Join, Operand, Timeframe, TreeNode } from '../../types/strategy';
import {
  addChild, anyN, canMoveInto, conditionText, countConditions, crossPartner, CROSSOVER_TEMPLATES, duplicateNode, expressionText,
  indicatorOperand, isMixed, joinsOf, matchCount, moveNode, moveNodeTo, multText, newCondition, newGroup, operandLabel, removeNode, segmentsOf,
  setAllJoins, setJoin, setMatch, suggestRight, trimAtLeast, updateNode, valueOperand,
} from '../../core/conditions';
import { FORMULA_EXAMPLES, FORMULA_MAX_LENGTH, parseFormula } from '../../core/formula';
import { defaultParams } from '../../core/indicators';
import { RULE_COMPARATORS } from '../../core/ruleCatalog';
import { clauseScanText } from '../../core/ruleTextParse';
import { isIntraday, isTimeframe, TIMEFRAME_LABEL, TIMEFRAME_ORDER, tfRank } from '../../core/timeframes';
import { LIMITS } from '../../core/validation';
import { useApp } from '../../store/app';
import { anchoredPosition } from '../components/common';
import { Icon } from '../components/Icon';
import { SimpleConditionRow } from './SimpleRow';

/** Which screen is using the builder: the backtest wizard, or a Scanner / Chart / alert rule. */
export type BuilderModeName = 'strategy' | 'rule';
export const BuilderMode = createContext<BuilderModeName>('strategy');

/** Which market a rule is read in. Kept on the rule itself, so one place decides it. */
export type RuleSegment = 'CASH' | 'FUTURES';

// ------------------------------------------------------------------ host hooks

/**
 * Hands the host a piece of the scan as text, for the clipboard.
 *
 * <p>Through the host rather than straight to navigator.clipboard, so the page can say "Copied" the same
 * way its own Copy as text does, and so a page that cannot write to the clipboard shows no button.
 */
export const CopyTextCtx = createContext<((text: string) => void) | null>(null);

/** Asks the host to judge one filter or bracket on a single stock and show the two sides. */
export const DebugCtx = createContext<((node: TreeNode) => void) | null>(null);

/** The simplified Strategy Builder page: each condition is one line with icon buttons, as its design draws it. */
export const SimpleCtx = createContext(false);

/**
 * The widths this login may use, as the host read them from the timeframe registry.
 *
 * <p>Null means nobody told us, so every width the engine knows is offered - the backtest wizard and the
 * Chart work that way. The Scanner passes the real list, so a width with no candles behind it is never a
 * silent dead end: it is shown greyed with the reason, or left out entirely (spec 3A b).
 */
export interface TimeframeChoice {
  code: string;
  label?: string;
  usable?: boolean;
  note?: string;
  first?: string | null;
  last?: string | null;
}

export const TimeframesCtx = createContext<TimeframeChoice[] | null>(null);

/** The markets a scan may be run in, as the server reports them. Null means offer both. */
export interface SegmentChoice { code: string; label?: string; usable?: boolean; note?: string }
export const SegmentsCtx = createContext<SegmentChoice[] | null>(null);

const DEFAULT_SEGMENTS: SegmentChoice[] = [{ code: 'CASH', label: 'cash' }, { code: 'FUTURES', label: 'futures' }];

interface TfOption { tf: Timeframe; label: string; usable: boolean; note?: string; range?: string }

/** Widths offerable at or above the base candle, narrowest first, each saying whether it may be picked. */
function useTimeframeChoices(base: Timeframe): TfOption[] {
  const known = useContext(TimeframesCtx);
  if (!known) {
    return TIMEFRAME_ORDER.filter((tf) => tfRank(tf) >= tfRank(base))
      .map((tf) => ({ tf, label: TIMEFRAME_LABEL[tf], usable: true }));
  }
  const seen = new Set<string>();
  return known
    .filter((c) => isTimeframe(c.code) && tfRank(c.code as Timeframe) >= tfRank(base) && !seen.has(c.code) && seen.add(c.code))
    .sort((a, b) => tfRank(a.code as Timeframe) - tfRank(b.code as Timeframe))
    .map((c) => ({
      tf: c.code as Timeframe,
      label: c.label || TIMEFRAME_LABEL[c.code as Timeframe] || c.code,
      usable: c.usable !== false,
      note: c.note,
      range: c.first && c.last ? `${c.first} to ${c.last}` : undefined,
    }));
}

/** Copies this filter or bracket as text, in the form Paste scan text reads back. */
function CopyTextButton({ text, what }: { text: () => string; what: string }) {
  const onCopy = useContext(CopyTextCtx);
  if (!onCopy) return null;
  return (
    <button type="button" className="btn btn-ghost btn-icon btn-sm" aria-label={`Copy this ${what} as text`}
      title={`Copy this ${what} as text`} onClick={() => onCopy(text())}>⧉</button>
  );
}

/** Judges this filter or bracket on one stock, when the host offers it. */
function DebugButton({ node, what }: { node: TreeNode; what: string }) {
  const onDebug = useContext(DebugCtx);
  if (!onDebug) return null;
  return (
    <button type="button" className="btn btn-ghost btn-sm" aria-label={`Test this ${what} on one stock`}
      title={`Test this ${what} on one stock`} onClick={() => onDebug(node)}>Test</button>
  );
}

// ------------------------------------------------------------------ drag and drop

/**
 * Dragging a filter or bracket to another place in the tree.
 *
 * <p>Plain HTML drag and drop, the way the rest of the app does it, rather than a library. Dragging never
 * reaches a keyboard or a touch screen, so the up and down buttons stay and do the same job.
 */
interface DragState {
  id: string | null;
  over: string | null;
  start: (id: string) => void;
  end: () => void;
  enter: (id: string | null) => void;
  drop: (groupId: string, index: number) => void;
}

const DragCtx = createContext<DragState | null>(null);

function useDragProps(id: string, groupId: string, index: number) {
  const drag = useContext(DragCtx);
  if (!drag) return {};
  return {
    draggable: true,
    'data-dragging': drag.id === id ? '' : undefined,
    'data-drop-over': drag.over === id && drag.id !== id ? '' : undefined,
    onDragStart: (e: React.DragEvent) => { e.stopPropagation(); e.dataTransfer.effectAllowed = 'move'; drag.start(id); },
    onDragEnd: () => drag.end(),
    onDragOver: (e: React.DragEvent) => { e.preventDefault(); e.stopPropagation(); drag.enter(id); },
    onDragLeave: () => { if (drag.over === id) drag.enter(null); },
    onDrop: (e: React.DragEvent) => { e.preventDefault(); e.stopPropagation(); drag.drop(groupId, index); },
  };
}

/** The handle that says a row can be dragged. Hidden from readers: the buttons beside it do the same. */
function Grip() {
  const drag = useContext(DragCtx);
  if (!drag) return null;
  return <span className="drag-grip" aria-hidden title="Drag to move">⠿</span>;
}

// ------------------------------------------------------------------ indicator picker

function IndicatorPicker({ operand, onPick, baseTf, label }: { operand: Operand; onPick: (id: string) => void; baseTf: Timeframe; label: string }) {
  const catalog = useApp((s) => s.catalog);
  const [open, setOpen] = useState(false);
  const [q, setQ] = useState('');
  const [active, setActive] = useState(0);
  const btn = useRef<HTMLButtonElement>(null);
  const meta = catalog.find((c) => c.id === operand.id);
  const intraday = isIntraday(baseTf);

  const filtered = useMemo(() => {
    const t = q.trim().toLowerCase();
    return catalog.filter((c) => !t || c.name.toLowerCase().includes(t) || c.short.toLowerCase().includes(t) || c.category.toLowerCase().includes(t));
  }, [catalog, q]);
  const groups = useMemo(() => {
    const m = new Map<string, IndicatorMeta[]>();
    for (const c of filtered) m.set(c.category, [...(m.get(c.category) ?? []), c]);
    return [...m.entries()];
  }, [filtered]);
  const flat = groups.flatMap(([, items]) => items);

  const choose = (c: IndicatorMeta) => {
    if (c.intradayOnly && !intraday) return;
    onPick(c.id);
    setOpen(false);
    setQ('');
    btn.current?.focus();
  };

  const pos = open ? anchoredPosition(btn.current) : { top: 0, left: 0 };
  return (
    <>
      <button ref={btn} type="button" className="operand-btn" aria-haspopup="listbox" aria-expanded={open} aria-label={`${label}: ${meta?.name ?? 'choose indicator'}`}
        onClick={() => { setOpen(true); setActive(0); }}>
        {meta ? meta.short : 'Choose…'} <Icon name="chevronDown" size={13} />
      </button>
      {open && (
        <>
          <div className="backdrop-clear" onMouseDown={() => setOpen(false)} />
          <div className="popover" style={{ top: pos.top, left: pos.left }}>
            <div className="popover-search">
              <input className="input" autoFocus placeholder="Search indicators and price fields" value={q} aria-label="Search indicators"
                onChange={(e) => { setQ(e.target.value); setActive(0); }}
                onKeyDown={(e) => {
                  if (e.key === 'ArrowDown') { e.preventDefault(); setActive((a) => Math.min(flat.length - 1, a + 1)); }
                  if (e.key === 'ArrowUp') { e.preventDefault(); setActive((a) => Math.max(0, a - 1)); }
                  if (e.key === 'Enter' && flat[active]) { e.preventDefault(); choose(flat[active]); }
                  if (e.key === 'Escape') setOpen(false);
                }} />
            </div>
            <div className="popover-list" role="listbox">
              {!flat.length && <div className="empty"><p>No match for “{q}”.</p></div>}
              {groups.map(([cat, items]) => (
                <Fragment key={cat}>
                  <div className="popover-cat">{cat}</div>
                  {items.map((c) => {
                    const idx = flat.indexOf(c);
                    const disabled = c.intradayOnly && !intraday;
                    return (
                      <button key={c.id} type="button" role="option" aria-selected={c.id === operand.id} disabled={disabled}
                        className={`popover-item${idx === active ? ' active' : ''}`} onMouseEnter={() => setActive(idx)} onClick={() => choose(c)}>
                        <span className="t">{c.name} <span className="muted small">{c.short !== c.name ? c.short : ''}</span></span>
                        <span className="d">{disabled ? 'Needs an intraday strategy timeframe' : c.description}</span>
                      </button>
                    );
                  })}
                </Fragment>
              ))}
            </div>
          </div>
        </>
      )}
    </>
  );
}

// ------------------------------------------------------------------ operand editor

export function FormulaInput({ operand, onChange, label }: { operand: Operand; onChange: (o: Operand) => void; label: string }) {
  const f = parseFormula(operand.formula ?? '');
  return (
    <span className="formula">
      <input className={`input input-sm mono${f.ok ? '' : ' invalid'}`} value={operand.formula ?? ''} maxLength={FORMULA_MAX_LENGTH}
        placeholder="(Close - EMA(20)) / ATR(14)" aria-label={`${label} formula`} aria-invalid={!f.ok || undefined} spellCheck={false}
        onChange={(e) => onChange({ kind: 'formula', formula: e.target.value })} />
      <span className={`formula-status small ${f.ok ? 'muted' : 'neg'}`}>
        {f.ok ? <>Reads as <code>{f.text}</code></> : f.error}
      </span>
    </span>
  );
}

/**
 * The timeframe one side of a clause is read on.
 *
 * <p>The specification writes a clause as
 * "[timeframe] indicator [operator] [Number | another [timeframe] indicator]", so the width comes
 * first - before the indicator, not after it. The model and the engine have read a side's own
 * timeframe since each side was allowed to name one; this is the control that was missing, which is
 * why a clause still appeared to carry a single width.
 *
 * <p>Left on "Same as clause" the side follows the clause's timeframe, so every scan saved before
 * this control existed reads exactly as it did.
 */
function SideTimeframe({ label, baseTf, value, onChange }: {
  label: string; baseTf: Timeframe; value?: Timeframe; onChange: (tf: Timeframe | undefined) => void;
}) {
  const timeframes = useTimeframeChoices(baseTf);
  return (
    <select className="select select-sm side-tf" style={{ width: 'auto' }}
      aria-label={`${label} timeframe`} value={value ?? ''}
      onChange={(e) => onChange(e.target.value === '' ? undefined : (e.target.value as Timeframe))}>
      <option value="">Same as clause</option>
      {/* Only widths the registry reports; one with no candles is greyed and says so. */}
      {timeframes.map((t) => (
        <option key={t.tf} value={t.tf} disabled={!t.usable}>
          {t.label}{t.usable ? '' : ` – ${t.note ?? 'No data loaded yet'}`}
        </option>
      ))}
    </select>
  );
}

/**
 * A side's own "N days ago" and multiplier (Close 1 day ago × 1.05). Scans only: both are written into
 * the side, and a side without them is stored exactly as before, with neither key.
 */
function SideExtras({ operand, onChange, label, baseTf }: { operand: Operand; onChange: (o: Operand) => void; label: string; baseTf: Timeframe }) {
  if (operand.kind === 'value') return null;
  const tf = operand.tf ?? baseTf;
  const unit = tf === '1W' ? 'weeks' : tf === '1M' ? 'months' : tf === '1D' ? 'days' : 'candles';
  const ago = operand.offset ?? 0;
  const mult = operand.multiplier ?? 1;
  const badMult = !(Number.isFinite(mult) && mult > 0 && mult <= 1000);
  const without = (o: Operand, key: 'offset' | 'multiplier') => { const c = { ...o }; delete c[key]; return c; };
  return (
    <span className="row side-extras" style={{ gap: 6 }}>
      <label className="param" title={`Read this side this many ${unit} before the clause's candle`}>
        <input type="number" min={0} max={365} step={1} value={ago} aria-label={`${label} ${unit} ago`}
          onChange={(e) => {
            const n = Math.max(0, Math.min(365, Math.floor(Number(e.target.value) || 0)));
            onChange(n === 0 ? without(operand, 'offset') : { ...operand, offset: n });
          }} /> {unit} ago
      </label>
      <label className="param" title="Multiply this side, e.g. × 1.05 for 5% above">×
        <input type="number" inputMode="decimal" min={0.0001} max={1000} step="any" value={Number.isNaN(mult) ? '' : mult}
          className={badMult ? 'invalid' : ''} aria-invalid={badMult || undefined} aria-label={`${label} multiplier`}
          onChange={(e) => {
            const v = e.target.value === '' ? NaN : Number(e.target.value);
            onChange(v === 1 ? without(operand, 'multiplier') : { ...operand, multiplier: v });
          }} />
      </label>
    </span>
  );
}

function OperandEditor({ operand, onChange, baseTf, allowValue, label, suggested }: {
  operand: Operand; onChange: (o: Operand) => void; baseTf: Timeframe; allowValue: boolean; label: string; suggested?: Operand | null;
}) {
  const mode = useContext(BuilderMode);
  const meta = useApp((s) => s.catalog.find((c) => c.id === operand.id));
  const switchKind = (k: string) => {
    if (k === 'value') onChange(suggested?.kind === 'value' ? suggested : valueOperand(50));
    else if (k === 'formula') onChange({ kind: 'formula', formula: FORMULA_EXAMPLES[0] });
    else onChange(suggested?.kind === 'indicator' ? suggested : indicatorOperand('CLOSE'));
  };
  return (
    <span className="row" style={{ gap: 6 }}>
      {operand.kind !== 'value' && (
        <SideTimeframe label={label} baseTf={baseTf} value={operand.tf}
          onChange={(tf) => onChange({ ...operand, tf })} />
      )}
      <span className="operand">
        <select className="operand-kind" aria-label={`${label} type`} value={operand.kind} onChange={(e) => switchKind(e.target.value)}>
          <option value="indicator">Indicator</option>
          {allowValue && <option value="value">Value</option>}
          <option value="formula">Formula</option>
        </select>
        {operand.kind === 'value' ? (
          <input className="input" type="number" inputMode="decimal" step="any" aria-label={`${label} value`}
            value={operand.value === undefined || Number.isNaN(operand.value) ? '' : operand.value}
            onChange={(e) => onChange({ ...operand, value: e.target.value === '' ? NaN : Number(e.target.value) })} />
        ) : operand.kind === 'indicator' ? (
          <IndicatorPicker operand={operand} baseTf={baseTf} label={label}
            onPick={(id) => onChange(indicatorOperand(id))} />
        ) : null}
      </span>
      {operand.kind === 'formula' && <FormulaInput operand={operand} onChange={onChange} label={label} />}
      {operand.kind === 'indicator' && meta && meta.outputs.length > 1 && (
        <select className="select select-sm" style={{ width: 'auto' }} aria-label={`${label} output`} value={operand.output}
          onChange={(e) => onChange({ ...operand, output: e.target.value })}>
          {meta.outputs.map((o) => <option key={o.key} value={o.key}>{o.label}</option>)}
        </select>
      )}
      {operand.kind === 'indicator' && meta && meta.params.length > 0 && (
        <span className="params">
          {meta.params.map((p) => {
            const v = operand.params?.[p.key] ?? defaultParams(meta.id)[p.key];
            const bad = !Number.isFinite(v) || v < p.min || v > p.max;
            return (
              <label key={p.key} className="param" title={`${p.label}: ${p.min}–${p.max}`}>
                {p.label}
                <input type="number" inputMode="decimal" step={p.step} min={p.min} max={p.max} className={bad ? 'invalid' : ''}
                  value={Number.isNaN(v) ? '' : v} aria-label={`${meta.short} ${p.label}`} aria-invalid={bad || undefined}
                  onChange={(e) => onChange({ ...operand, params: { ...(operand.params ?? {}), [p.key]: e.target.value === '' ? NaN : Number(e.target.value) } })} />
              </label>
            );
          })}
        </span>
      )}
      {mode === 'rule' && <SideExtras operand={operand} onChange={onChange} label={label} baseTf={baseTf} />}
    </span>
  );
}

/** A side as its chip reads: the indicator, then its own days ago and multiplier when it has them. */
function sideChipText(op: Operand | undefined, clauseTf: Timeframe): string {
  if (!op) return '?';
  const tf = op.tf ?? clauseTf;
  const unit = tf === '1W' ? 'week' : tf === '1M' ? 'month' : tf === '1D' ? 'day' : 'candle';
  const ago = op.offset && op.offset > 0 ? ` · ${op.offset} ${unit}${op.offset > 1 ? 's' : ''} ago` : '';
  return operandLabel(op) + ago + multText(op);
}

// ------------------------------------------------------------------ condition row

/**
 * One clause as a sentence of chips: when, what, the test, and what it is tested against.
 *
 * <p>Every chip carries its own wording as well as its colour, since colour alone would say nothing to
 * someone who cannot tell these four apart (spec section 5).
 */
function ChipSentence({ node, onOpen }: { node: ConditionNode; onOpen: () => void }) {
  const m = comparatorMeta(node.cmp);
  const when: string[] = [TIMEFRAME_LABEL[node.tf] ?? node.tf];
  if (node.offset > 0) when.push(`${node.offset} candle${node.offset > 1 ? 's' : ''} ago`);
  else when.push(node.candle === 'current' ? 'live candle' : 'latest closed');

  const right = m.needsN
    ? [{ kind: 'val', text: `${node.n ?? 3} candles` }]
    : m.needsRight2
      ? [{ kind: 'val', text: sideChipText(node.right, node.tf) }, { kind: 'op', text: 'and' }, { kind: 'val', text: sideChipText(node.right2, node.tf) }]
      : m.needsRight
        ? [{ kind: node.right?.kind === 'value' ? 'val' : 'ind', text: sideChipText(node.right, node.tf) }]
        : [];

  const chip = (kind: string, label: string, text: string, key: string) => (
    <button key={key} type="button" className={`rchip rchip-${kind}`} onClick={onOpen}
      aria-label={`${label}: ${text}. Edit this filter`}><small>{label}</small>{text}</button>
  );

  return (
    <div className="chip-sentence">
      {chip('tf', 'When', when.join(' · '), 'tf')}
      {chip('ind', 'Value', sideChipText(node.left, node.tf), 'left')}
      {chip('op', 'Is', m.label, 'cmp')}
      {right.map((r, i) => chip(r.kind, r.kind === 'val' ? 'Number' : 'Value', r.text, `r${i}`))}
    </div>
  );
}

interface RowProps {
  node: ConditionNode;
  baseTf: Timeframe;
  groupId: string;
  index: number;
  siblings: number;
  messages: ValidationMessage[];
  onChange: (n: ConditionNode) => void;
  onAction: (a: 'up' | 'down' | 'dup' | 'del') => void;
}

function ConditionRow({ node, baseTf, groupId, index, siblings, messages, onChange, onAction }: RowProps) {
  const mode = useContext(BuilderMode);
  const dragProps = useDragProps(node.id, groupId, index);
  // The wizard keeps its form open as it always was; a scan rule reads as chips until it is tapped.
  const [editing, setEditing] = useState(false);
  const chips = mode === 'rule' && !editing;
  const comparators = mode === 'rule' ? COMPARATORS.filter((c) => RULE_COMPARATORS.includes(c.id)) : COMPARATORS;
  const timeframes = useTimeframeChoices(baseTf);
  const m = comparatorMeta(node.cmp);
  const errors = messages.filter((x) => x.level === 'error');
  const warns = messages.filter((x) => x.level === 'warning');
  const set = (patch: Partial<ConditionNode>) => onChange({ ...node, ...patch });
  const isCross = node.cmp === 'crosses_above' || node.cmp === 'crosses_below';
  const chosen = timeframes.find((t) => t.tf === node.tf);
  return (
    <div className={`cond${chips ? ' chips' : ''}${errors.length ? ' invalid' : ''}${node.enabled ? '' : ' disabled'}`}
      aria-label={`Condition: ${conditionText(node, baseTf)}`} {...dragProps}>
      <div>
        {chips && <ChipSentence node={node} onOpen={() => setEditing(true)} />}
        <div className="cond-meta" hidden={chips}>
          <select className="select select-sm" style={{ width: 'auto' }} aria-label="Condition timeframe" value={node.tf}
            onChange={(e) => { const tf = e.target.value as Timeframe; set({ tf, candle: tf === baseTf ? node.candle : 'completed' }); }}>
            {/* Only widths the registry reports; one with no candles is greyed and says so, never a dead end. */}
            {timeframes.map((t) => (
              <option key={t.tf} value={t.tf} disabled={!t.usable}>
                {t.label}{t.tf === baseTf ? (mode === 'rule' ? ' (same as the chart)' : ' (strategy)') : ''}{t.usable ? '' : ` – ${t.note ?? 'No data loaded yet'}`}
              </option>
            ))}
          </select>
          {chosen?.range && <span className="small muted" title="Candles stored for this width">{chosen.range}</span>}
          {mode === 'rule' ? (
            // Rules judge closed candles only: "latest" is the latest CLOSED candle.
            <span className="row" style={{ gap: 6 }}>
              <select className="select select-sm" style={{ width: 'auto' }} aria-label="Which candle" value={node.offset > 0 ? 'ago' : 'latest'}
                onChange={(e) => set({ offset: e.target.value === 'latest' ? 0 : Math.max(1, node.offset), candle: 'completed' })}>
                <option value="latest">Latest closed candle</option>
                <option value="ago">n candles ago</option>
              </select>
              {node.offset > 0 && (
                <label className="param">
                  <input type="number" min={1} max={365} value={node.offset} aria-label="Candles ago"
                    onChange={(e) => set({ offset: Math.max(1, Math.min(365, Math.floor(Number(e.target.value) || 1))) })} /> candles ago
                </label>
              )}
            </span>
          ) : (
            <>
              <select className="select select-sm" style={{ width: 'auto' }} aria-label="Candle reference" value={node.candle}
                onChange={(e) => set({ candle: e.target.value as ConditionNode['candle'] })}>
                <option value="completed">Completed candle</option>
                {/* On daily and weekly candles this would be the same candle; it returns with intraday data. */}
                <option value="current" disabled={!isIntraday(baseTf) || node.tf !== baseTf}>Current candle (live) – intraday only</option>
              </select>
              <label className="param">Offset
                <input type="number" min={0} max={50} value={node.offset} aria-label="Bars back"
                  onChange={(e) => set({ offset: Math.max(0, Math.floor(Number(e.target.value) || 0)) })} /> bars back
              </label>
            </>
          )}
        </div>
        <div className="cond-main" hidden={chips}>
          <OperandEditor label="Left operand" operand={node.left} baseTf={baseTf} allowValue={false}
            onChange={(left) => set({ left, right: suggestRight(left, node.right, node.cmp) ?? node.right })} />
          <select className="cmp-select" aria-label="Operator" value={node.cmp}
            onChange={(e) => {
              const cmp = e.target.value as ConditionNode['cmp'];
              const meta = comparatorMeta(cmp);
              set({
                cmp, right: suggestRight(node.left, node.right, cmp) ?? node.right,
                right2: meta.needsRight2 ? node.right2 ?? valueOperand(70) : undefined, n: meta.needsN ? node.n ?? 3 : undefined,
              });
            }}>
            {comparators.map((c) => <option key={c.id} value={c.id}>{c.symbol.length <= 2 ? `${c.symbol}  ${c.label}` : c.label}</option>)}
          </select>
          {m.needsRight && <OperandEditor label="Right operand" operand={node.right} baseTf={baseTf} allowValue suggested={crossPartner(node.left)} onChange={(right) => set({ right })} />}
          {m.needsRight2 && <><span className="muted">and</span><OperandEditor label="Upper bound" operand={node.right2 ?? valueOperand(70)} baseTf={baseTf} allowValue onChange={(right2) => set({ right2 })} /></>}
          {m.needsN && (
            <label className="param">for
              <input type="number" min={1} max={50} value={node.n ?? 3} aria-label="Number of bars" onChange={(e) => set({ n: Number(e.target.value) })} /> bars
            </label>
          )}
        </div>
      </div>
      <div className="cond-actions">
        <Grip />
        {mode === 'rule' && (
          <button className="btn btn-ghost btn-icon btn-sm" onClick={() => setEditing(!editing)}
            aria-expanded={editing} aria-label={editing ? 'Close this filter' : 'Edit this filter'}
            title={editing ? 'Done' : 'Edit'}>{editing ? '✓' : '✎'}</button>
        )}
        <CopyTextButton text={() => clauseScanText(node)} what="filter" />
        <DebugButton node={node} what="filter" />
        <button className="btn btn-ghost btn-icon btn-sm" disabled={index === 0} onClick={() => onAction('up')} aria-label="Move condition up"><Icon name="up" size={14} /></button>
        <button className="btn btn-ghost btn-icon btn-sm" disabled={index === siblings - 1} onClick={() => onAction('down')} aria-label="Move condition down"><Icon name="down" size={14} /></button>
        <button className="btn btn-ghost btn-icon btn-sm" onClick={() => onAction('dup')} aria-label="Duplicate condition"><Icon name="copy" size={14} /></button>
        <button className="btn btn-ghost btn-icon btn-sm" onClick={() => set({ enabled: !node.enabled })} aria-label={node.enabled ? 'Disable condition' : 'Enable condition'} aria-pressed={!node.enabled}>
          <Icon name={node.enabled ? 'eye' : 'eyeOff'} size={14} />
        </button>
        <button className="btn btn-ghost btn-icon btn-sm" onClick={() => onAction('del')} aria-label="Delete condition"><Icon name="trash" size={14} /></button>
      </div>
      {isCross && !errors.length && !chips && (
        <div className="cond-help">
          {mode === 'rule' ? 'Is met' : 'Fires'} only on the candle where {operandLabel(node.left)} moves from {node.cmp === 'crosses_above' ? 'at or below' : 'at or above'} {operandLabel(node.right)} on
          the previous candle to {node.cmp === 'crosses_above' ? 'above' : 'below'} it. Staying {node.cmp === 'crosses_above' ? 'above' : 'below'} afterwards {mode === 'rule' ? 'is not met again' : 'does not fire again'}.
        </div>
      )}
      {errors.length > 0 && <div className="cond-errors">{[...new Set(errors.map((e) => e.message))].map((t) => <span key={t}>{t}</span>)}</div>}
      {warns.length > 0 && <div className="cond-warn">{warns.map((w) => w.message).join(' ')}</div>}
    </div>
  );
}

// ------------------------------------------------------------------ connectors

/** The AND / OR switch shown between two rows. Each one can be set on its own. */
function Connector({ value, onChange, index }: { value: Join; onChange: (j: Join) => void; index: number }) {
  return (
    <div className={`connector ${value === 'OR' ? 'or' : 'and'}`}>
      <div className="seg" role="radiogroup" aria-label={`Connector before item ${index + 1}`}>
        {(['AND', 'OR'] as const).map((j) => (
          <button key={j} type="button" role="radio" aria-checked={value === j} className={value === j ? 'on' : ''}
            title={j === 'AND' ? 'Both sides must be true' : 'Either side is enough'} onClick={() => onChange(j)}>{j}</button>
        ))}
      </div>
      <span className="connector-hint">{value === 'AND' ? 'and also' : 'or instead'}</span>
    </div>
  );
}

function JoinAll({ group, root, setRoot }: { group: GroupNode; root: GroupNode; setRoot: (g: GroupNode) => void }) {
  const mixed = isMixed(group);
  const enabled = group.items.filter((x) => x.enabled).length;
  if (enabled < 2) return null;
  const all = joinsOf(group).slice(1);
  const uniform: Join | null = mixed ? null : all[0] ?? group.op;
  return (
    <span className="row" style={{ gap: 6 }}>
      <span className="small muted">Join all with</span>
      <span className="btn-group" role="group" aria-label="Set every connector in this group">
        <button type="button" className="btn btn-sm" aria-pressed={uniform === 'AND'} onClick={() => setRoot(setAllJoins(root, group.id, 'AND'))}>AND</button>
        <button type="button" className="btn btn-sm" aria-pressed={uniform === 'OR'} onClick={() => setRoot(setAllJoins(root, group.id, 'OR'))}>OR</button>
      </span>
      {mixed && <span className="badge or">Mixed</span>}
    </span>
  );
}

/**
 * "Passes all | any N of the below filters" - the sentence a Scanner group opens with (spec section 2).
 *
 * <p>"all" joins every filter with AND. "any N" joins them with OR and remembers how many must hold, so
 * the wording and the judging can never drift apart.
 */
function MatchMode({ group, root, setRoot, nested }: { group: GroupNode; root: GroupNode; setRoot: (g: GroupNode) => void; nested?: boolean }) {
  const enabled = group.items.filter((x) => x.enabled).length;
  const need = matchCount(group);
  // "ALL of" / "ANY of" (any 1), and "ANY 2 of" ... when more than one must hold. The words under the
  // choice say what it means, so the choice and the judging cannot read differently.
  const hint = need === 0 ? 'every condition below must be true'
    : need === 1 ? 'at least one condition below must be true' : `at least ${need} conditions below must be true`;
  return (
    <span className="row" style={{ gap: 6 }}>
      <select className="select select-sm" style={{ width: 'auto', fontWeight: 700 }} aria-label="How many conditions must be true" value={need}
        onChange={(e) => setRoot(setMatch(root, group.id, Number(e.target.value)))}>
        <option value={0}>ALL of</option>
        {Array.from({ length: Math.max(0, enabled - 1) }, (_, i) => i + 1).map((n) => (
          <option key={n} value={n}>{n === 1 ? 'ANY of' : `ANY ${n} of`}</option>
        ))}
      </select>
      <span className="small muted">{nested ? 'group – ' : ''}{hint}</span>
    </span>
  );
}

// ------------------------------------------------------------------ group

interface GroupProps {
  group: GroupNode;
  root: GroupNode;
  depth: number;
  baseTf: Timeframe;
  messagesFor: (id: string) => ValidationMessage[];
  setRoot: (g: GroupNode) => void;
  index?: number;
  siblings?: number;
  parentId?: string;
  segment?: RuleSegment;
  onSegment?: (s: RuleSegment) => void;
}

function GroupEditor({ group, root, depth, baseTf, messagesFor, setRoot, index = 0, siblings = 1, parentId, segment, onSegment }: GroupProps) {
  const mode = useContext(BuilderMode);
  const simple = useContext(SimpleCtx);
  const segments = useContext(SegmentsCtx) ?? DEFAULT_SEGMENTS;
  const nested = depth > 1;
  const [open, setOpen] = useState(true);
  const dragProps = useDragProps(group.id, parentId ?? group.id, index);
  const ownErrors = nested ? messagesFor(group.id) : [];
  const joins = joinsOf(group);
  const mixed = isMixed(group);
  /** Every change trims a stale "any N": deleting filters must not leave "any 3 of 2". */
  const commit = (g: GroupNode) => setRoot(updateNode(g, group.id, (n) => trimAtLeast(n as GroupNode)));
  const action = (id: string, a: 'up' | 'down' | 'dup' | 'del') => {
    if (a === 'up') setRoot(moveNode(root, id, -1));
    if (a === 'down') setRoot(moveNode(root, id, 1));
    if (a === 'dup') setRoot(duplicateNode(root, id));
    if (a === 'del') commit(removeNode(root, id));
  };
  const full = group.items.length >= LIMITS.maxConditionsPerGroup;
  const hidden = countConditions(group);
  const head = nested || group.items.length > 1 || !!onSegment;
  if (simple) return <SimpleGroup {...{ group, root, depth, baseTf, messagesFor, setRoot, index, siblings, commit, action, full, hidden, open, setOpen, nested, ownErrors }} />;
  return (
    <div className={`group${nested ? ' nested bracket' : ''}${group.enabled ? '' : ' disabled'}`} role="group"
      aria-label={nested ? 'Bracket group' : 'Conditions'} {...(nested ? dragProps : {})}>
      {head && (
        <div className="group-head">
          <button type="button" className="btn btn-ghost btn-icon btn-sm" aria-expanded={open}
            aria-label={open ? 'Collapse these filters' : 'Expand these filters'} onClick={() => setOpen(!open)}>{open ? '▾' : '▸'}</button>
          {nested && <span className="bracket-label" aria-hidden>( … )</span>}
          {nested && mode !== 'rule' && <strong className="small">Bracket</strong>}
          {mode === 'rule' ? <MatchMode group={group} root={root} setRoot={setRoot} nested={nested} /> : <JoinAll group={group} root={root} setRoot={setRoot} />}
          {onSegment && (
            <span className="row" style={{ gap: 6 }}>
              <span className="small">in</span>
              {/* Only markets a scan can really be run in; one that cannot says why, rather than failing at Run Scan. */}
              <select className="select select-sm" style={{ width: 'auto' }} aria-label="Segment" value={segment ?? 'CASH'}
                onChange={(e) => onSegment(e.target.value as RuleSegment)}>
                {segments.map((sg) => (
                  <option key={sg.code} value={sg.code} disabled={sg.usable === false && sg.code !== (segment ?? 'CASH')}>
                    {sg.label ?? sg.code.toLowerCase()}{sg.usable === false ? ` – ${sg.note ?? 'Not available'}` : ''}
                  </option>
                ))}
              </select>
              <span className="small">segment:</span>
            </span>
          )}
          {!open && <span className="small muted">{hidden} filter{hidden === 1 ? '' : 's'} hidden</span>}
          <span className="row" style={{ marginLeft: 'auto', gap: 2 }}>
            <Grip />
            <CopyTextButton text={() => expressionText(group, baseTf, true)} what={nested ? 'bracket' : 'scan'} />
            <DebugButton node={group} what={nested ? 'bracket' : 'scan'} />
            {nested && <>
              <button className="btn btn-ghost btn-icon btn-sm" disabled={index === 0} onClick={() => action(group.id, 'up')} aria-label="Move bracket up"><Icon name="up" size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" disabled={index === siblings - 1} onClick={() => action(group.id, 'down')} aria-label="Move bracket down"><Icon name="down" size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" onClick={() => action(group.id, 'dup')} aria-label="Duplicate bracket"><Icon name="copy" size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" aria-pressed={!group.enabled} aria-label={group.enabled ? 'Disable bracket' : 'Enable bracket'}
                onClick={() => setRoot(updateNode(root, group.id, (n) => ({ ...n, enabled: !n.enabled })))}><Icon name={group.enabled ? 'eye' : 'eyeOff'} size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" onClick={() => action(group.id, 'del')} aria-label="Delete bracket"><Icon name="trash" size={14} /></button>
            </>}
          </span>
        </div>
      )}
      {open && mixed && !anyN(group) && (
        <div className="mixed-note">
          <Icon name="info" size={14} />
          <span>AND is applied before OR, so {nested ? 'this bracket' : 'this'} reads as: <code>{expressionText(group, baseTf, true)}</code>. Use a bracket to change the order.</span>
        </div>
      )}
      {open && (
        <div className="group-body">
          {group.items.length === 0 && <div className="small muted" style={{ padding: '4px 2px' }}>No conditions yet. Add one below.</div>}
          {group.items.map((it: TreeNode, i) => (
            <Fragment key={it.id}>
              {i > 0 && !anyN(group) && <Connector index={i} value={joins[i]} onChange={(j) => setRoot(setJoin(root, group.id, i, j))} />}
              {it.type === 'group' ? (
                <GroupEditor group={it} root={root} depth={depth + 1} baseTf={baseTf} messagesFor={messagesFor} setRoot={setRoot}
                  index={i} siblings={group.items.length} parentId={group.id} />
              ) : (
                <ConditionRow node={it} baseTf={baseTf} groupId={group.id} index={i} siblings={group.items.length} messages={messagesFor(it.id)}
                  onChange={(n) => commit(updateNode(root, it.id, () => n))} onAction={(a) => action(it.id, a)} />
              )}
            </Fragment>
          ))}
          {ownErrors.length > 0 && <div className="cond-errors">{ownErrors.map((e) => <span key={e.message}>{e.message}</span>)}</div>}
          <div className="add-row">
            <button className="btn btn-sm" disabled={full} onClick={() => setRoot(addChild(root, group.id, newCondition(baseTf)))}>
              <Icon name="plus" size={14} />Condition</button>
            {/* A scan's group starts as "ALL of" with one condition; ANY of is one choice away in its header. */}
            {depth < LIMITS.maxDepth && mode === 'rule' && (
              <button className="btn btn-sm" disabled={full} title="Add a group: ALL of or ANY of its own conditions"
                onClick={() => setRoot(addChild(root, group.id, newGroup('AND', [newCondition(baseTf)])))}>
                <Icon name="plus" size={14} />Group</button>
            )}
            {depth < LIMITS.maxDepth && mode !== 'rule' && (
              <button className="btn btn-sm" disabled={full} title="Add a bracket to combine conditions, e.g. (A OR B)"
                onClick={() => {
                  const b = newGroup('OR', [newCondition(baseTf), newCondition(baseTf, { left: indicatorOperand('CLOSE'), cmp: 'gt', right: { ...indicatorOperand('EMA'), params: { period: 20 } } })]);
                  setRoot(addChild(root, group.id, b));
                }}><Icon name="group" size={14} />Bracket ( )</button>
            )}
            <select className="select select-sm quick-add" value="" aria-label="Add a crossover condition" disabled={full}
              onChange={(e) => {
                const t = CROSSOVER_TEMPLATES.find((x) => x.key === e.target.value);
                if (t) setRoot(addChild(root, group.id, t.build(baseTf)));
              }}>
              <option value="">+ Add crossover…</option>
              {CROSSOVER_TEMPLATES.map((t) => <option key={t.key} value={t.key}>{t.label}</option>)}
            </select>
          </div>
        </div>
      )}
    </div>
  );
}

// ------------------------------------------------------------------ simplified page group

/**
 * A group on the simplified page: a collapse arrow, an "ALL of" / "ANY of" pill and the sentence under it,
 * then its rows indented behind a coloured edge. The rows are one line each (SimpleRow.tsx).
 */
function SimpleGroup({ group, root, depth, baseTf, messagesFor, setRoot, index, siblings, commit, action, full, hidden, open, setOpen, nested, ownErrors }: {
  group: GroupNode; root: GroupNode; depth: number; baseTf: Timeframe; messagesFor: (id: string) => ValidationMessage[]; setRoot: (g: GroupNode) => void;
  index: number; siblings: number; commit: (g: GroupNode) => void; action: (id: string, a: 'up' | 'down' | 'dup' | 'del') => void;
  full: boolean; hidden: number; open: boolean; setOpen: (b: boolean) => void; nested: boolean; ownErrors: ValidationMessage[];
}) {
  const need = matchCount(group);
  const enabled = group.items.filter((x) => x.enabled).length;
  const hint = need === 0 ? 'every condition below must be true'
    : need === 1 ? 'at least one condition below must be true' : `at least ${need} conditions below must be true`;
  const mixed = isMixed(group) && !anyN(group);
  const body = (
    <>
      {mixed && (
        <div className="mixed-note">
          <Icon name="info" size={14} />
          <span>This group mixes AND and OR from an older version: <code>{expressionText(group, baseTf, true)}</code>. Pick ALL of or ANY of to make it one or the other.</span>
        </div>
      )}
      {group.items.length === 0 && <div className="small muted" style={{ padding: '4px 2px' }}>No conditions yet. Add one below.</div>}
      {group.items.map((it: TreeNode, i) => it.type === 'group' ? (
        <GroupEditor key={it.id} group={it} root={root} depth={depth + 1} baseTf={baseTf} messagesFor={messagesFor} setRoot={setRoot}
          index={i} siblings={group.items.length} parentId={group.id} />
      ) : (
        <SimpleConditionRow key={it.id} node={it} depthTone="" messages={messagesFor(it.id)}
          onChange={(n) => commit(updateNode(root, it.id, () => n))} onAction={(a) => action(it.id, a)} />
      ))}
      {ownErrors.length > 0 && <div className="cond-errors">{ownErrors.map((e) => <span key={e.message}>{e.message}</span>)}</div>}
      <div className="sr-add">
        <button type="button" className="btn btn-sm" disabled={full} onClick={() => setRoot(addChild(root, group.id, newCondition(baseTf)))}>
          <Icon name="plus" size={14} />Condition</button>
        {depth < LIMITS.maxDepth && (
          <button type="button" className="btn btn-sm" disabled={full} title="Add a group: ALL of or ANY of its own conditions"
            onClick={() => setRoot(addChild(root, group.id, newGroup('AND', [newCondition(baseTf)])))}>
            <Icon name="plus" size={14} />Group</button>
        )}
      </div>
    </>
  );
  if (!nested) return <div className="sr-root" role="group" aria-label="Conditions">{body}</div>;
  return (
    <div className={`sr-group${group.enabled ? '' : ' off'}`} role="group" aria-label="Group">
      <div className="sr-ghead">
        <button type="button" className="sr-ic" aria-expanded={open} aria-label={open ? 'Collapse this group' : 'Expand this group'}
          onClick={() => setOpen(!open)}>{open ? '▾' : '▸'}</button>
        <select className={`sr-pill${need === 0 ? '' : ' any'}`} aria-label="How many conditions must be true" value={need}
          onChange={(e) => setRoot(setMatch(root, group.id, Number(e.target.value)))}>
          <option value={0}>ALL of</option>
          {Array.from({ length: Math.max(0, enabled - 1) }, (_, i) => i + 1).map((n) => <option key={n} value={n}>{n === 1 ? 'ANY of' : `ANY ${n} of`}</option>)}
        </select>
        <span className="sr-ghint">group · {open ? hint : `${hidden} condition${hidden === 1 ? '' : 's'} hidden`}</span>
        <span className="sr-actions">
          <label className="sr-switch" title={group.enabled ? 'On: this group is used' : 'Off: kept but not used'}>
            <input type="checkbox" role="switch" checked={group.enabled} aria-label={group.enabled ? 'Switch this group off' : 'Switch this group on'}
              onChange={() => setRoot(updateNode(root, group.id, (n) => ({ ...n, enabled: !n.enabled })))} />
            <span aria-hidden />
          </label>
          <SimpleTest node={group} />
          <button type="button" className="sr-ic" disabled={index === 0} onClick={() => action(group.id, 'up')} title="Move up" aria-label="Move this group up"><Icon name="up" size={15} /></button>
          <button type="button" className="sr-ic" disabled={index === siblings - 1} onClick={() => action(group.id, 'down')} title="Move down" aria-label="Move this group down"><Icon name="down" size={15} /></button>
          <button type="button" className="sr-ic" onClick={() => action(group.id, 'dup')} title="Duplicate" aria-label="Duplicate this group"><Icon name="copy" size={15} /></button>
          <button type="button" className="sr-ic danger" onClick={() => action(group.id, 'del')} title="Delete" aria-label="Delete this group"><Icon name="trash" size={15} /></button>
        </span>
      </div>
      {open && <div className="sr-gbody">{body}</div>}
    </div>
  );
}

function SimpleTest({ node }: { node: TreeNode }) {
  const onDebug = useContext(DebugCtx);
  if (!onDebug) return null;
  return <button type="button" className="sr-test" title="Test this group on one stock" onClick={() => onDebug(node)}>Test</button>;
}

// ------------------------------------------------------------------ logic preview

function renderExpr(g: GroupNode, baseTf: Timeframe, top: boolean): ReactNode {
  const need = anyN(g);
  const item = (it: TreeNode) => (it.type === 'group' ? renderExpr(it, baseTf, false) : <span>{conditionText(it, baseTf)}</span>);
  if (need) {
    const items = g.items.filter((it) => it.enabled);
    if (!items.length) return null;
    return (
      <>
        <span className="op-or">at least {need} of </span>
        <span className="paren">(</span>
        {items.map((it, i) => <Fragment key={it.id}>{i > 0 && <span className="muted">; </span>}{item(it)}</Fragment>)}
        <span className="paren">)</span>
      </>
    );
  }
  const segs = segmentsOf(g);
  if (!segs.length) return null;
  const count = segs.reduce((a, s) => a + s.length, 0);
  const body = segs.map((seg, si) => {
    const inner = seg.map((it, k) => (
      <Fragment key={it.id}>{k > 0 && <span className="op-and"> AND </span>}{item(it)}</Fragment>
    ));
    return (
      <Fragment key={seg[0].id}>
        {si > 0 && <span className="op-or"> OR </span>}
        {seg.length > 1 && segs.length > 1 ? <><span className="paren">(</span>{inner}<span className="paren">)</span></> : inner}
      </Fragment>
    );
  });
  return !top && count > 1 ? <><span className="paren">(</span>{body}<span className="paren">)</span></> : body;
}

export function LogicPreview({ group, baseTf, emptyText = 'No conditions yet.' }: { group: GroupNode; baseTf: Timeframe; emptyText?: string }) {
  const content = renderExpr(group, baseTf, true);
  return (
    <div className={`expr${content ? '' : ' empty'}`} aria-label="Generated logic expression" aria-live="polite">
      {content ?? emptyText}
    </div>
  );
}

/** Plain-language reading of the top level: which conditions must hold together, and which are alternatives. */
export function ReadsAs({ group, baseTf, verb }: { group: GroupNode; baseTf: Timeframe; verb: string }) {
  const text = (it: TreeNode) => (it.type === 'group' ? expressionText(it, baseTf, true) : conditionText(it, baseTf));
  const list = (seg: TreeNode[]) => <ul>{seg.map((it) => <li key={it.id}><code>{text(it)}</code>{it.type === 'group' && <span className="muted small"> (bracket)</span>}</li>)}</ul>;
  const need = anyN(group);
  if (need) {
    const items = group.items.filter((it) => it.enabled);
    if (!items.length) return null;
    return (
      <div className="reads-as">
        <strong>{verb} when AT LEAST {need} of these {items.length} filters are true:</strong>
        {list(items)}
      </div>
    );
  }
  const segs = segmentsOf(group);
  if (!segs.length) return null;
  return (
    <div className="reads-as">
      {segs.length === 1 ? (
        <><strong>{verb} when {segs[0].length > 1 ? 'ALL of these are true:' : 'this is true:'}</strong>{list(segs[0])}</>
      ) : (
        <>
          <strong>{verb} when ANY ONE of these {segs.length} options is true:</strong>
          <ol>{segs.map((seg, i) => <li key={seg[0].id}><span className="small muted">Option {i + 1}{seg.length > 1 ? ' – all of:' : ''}</span>{list(seg)}</li>)}</ol>
        </>
      )}
    </div>
  );
}

// ------------------------------------------------------------------ public component

export function ConditionBuilder({ root, onChange, baseTf, messages, pathPrefix, title, description, verb = 'Signal', segment, onSegment }: {
  root: GroupNode; onChange: (g: GroupNode) => void; baseTf: Timeframe; messages: ValidationMessage[]; pathPrefix: string;
  title: string; description?: string; verb?: string; segment?: RuleSegment; onSegment?: (s: RuleSegment) => void;
}) {
  const messagesFor = (id: string) => messages.filter((m) => m.path?.startsWith(pathPrefix) && m.path.endsWith(`/${id}`));
  const rootErrors = messages.filter((m) => m.path === pathPrefix);
  const [drag, setDrag] = useState<{ id: string | null; over: string | null }>({ id: null, over: null });
  const dragState: DragState = {
    id: drag.id,
    over: drag.over,
    start: (id) => setDrag({ id, over: null }),
    end: () => setDrag({ id: null, over: null }),
    enter: (over) => setDrag((d) => (d.over === over ? d : { ...d, over })),
    drop: (groupId, index) => {
      const id = drag.id;
      setDrag({ id: null, over: null });
      if (!id) return;
      if (!canMoveInto(root, id, groupId, LIMITS.maxDepth)) return;
      const moved = moveNodeTo(root, id, groupId, index, LIMITS.maxDepth);
      if (moved === root) return;
      // Both ends may have changed size, so a stale "any N" on either is trimmed back.
      onChange(updateNode(moved, groupId, (n) => trimAtLeast(n as GroupNode)));
    },
  };
  if (useContext(SimpleCtx)) {
    return (
      <DragCtx.Provider value={dragState}>
        {rootErrors.length > 0 && <div className="cond-errors" style={{ fontSize: 13 }}>{rootErrors.map((e) => <span key={e.message}>{e.message}</span>)}</div>}
        <GroupEditor group={root} root={root} depth={1} baseTf={baseTf} messagesFor={messagesFor} setRoot={onChange} />
      </DragCtx.Provider>
    );
  }
  return (
    <DragCtx.Provider value={dragState}>
      <div className="stack">
        <div>
          <h3>{title}</h3>
          {description && <p className="small muted" style={{ marginTop: 2 }}>{description}</p>}
        </div>
        <div className="andor-help small">
          <span><span className="pill and">AND</span> both sides must be true</span>
          <span><span className="pill or">OR</span> either side is enough</span>
          <span><span className="pill">( )</span> bracket conditions to decide the order</span>
        </div>
        {rootErrors.length > 0 && <div className="cond-errors" style={{ fontSize: 13 }}>{rootErrors.map((e) => <span key={e.message}>{e.message}</span>)}</div>}
        <GroupEditor group={root} root={root} depth={1} baseTf={baseTf} messagesFor={messagesFor} setRoot={onChange} segment={segment} onSegment={onSegment} />
        <div className="stack-sm">
          <div className="label">Logic preview</div>
          <LogicPreview group={root} baseTf={baseTf} />
          <ReadsAs group={root} baseTf={baseTf} verb={verb} />
        </div>
      </div>
    </DragCtx.Provider>
  );
}
