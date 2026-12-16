// Condition builder (spec Section 4.2): operand pickers, comparators, nested AND/OR groups,
// reorder / duplicate / enable / delete, inline validation and a live logic preview.

import { Fragment, useMemo, useRef, useState, type ReactNode } from 'react';
import type { ValidationMessage } from '../../types/backtest';
import { COMPARATORS, comparatorMeta, type IndicatorMeta } from '../../types/catalog';
import type { ConditionNode, GroupNode, Join, Operand, Timeframe, TreeNode } from '../../types/strategy';
import {
  addChild, conditionText, crossPartner, CROSSOVER_TEMPLATES, duplicateNode, expressionText, indicatorOperand, isMixed, joinsOf,
  moveNode, newCondition, newGroup, operandLabel, removeNode, segmentsOf, setAllJoins, setJoin, suggestRight, updateNode, valueOperand,
} from '../../core/conditions';
import { FORMULA_EXAMPLES, FORMULA_MAX_LENGTH, parseFormula } from '../../core/formula';
import { defaultParams } from '../../core/indicators';
import { isIntraday, TIMEFRAME_LABEL, TIMEFRAME_ORDER, tfRank } from '../../core/timeframes';
import { LIMITS } from '../../core/validation';
import { useApp } from '../../store/app';
import { anchoredPosition } from '../components/common';
import { Icon } from '../components/Icon';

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

function FormulaInput({ operand, onChange, label }: { operand: Operand; onChange: (o: Operand) => void; label: string }) {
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

function OperandEditor({ operand, onChange, baseTf, allowValue, label, suggested }: {
  operand: Operand; onChange: (o: Operand) => void; baseTf: Timeframe; allowValue: boolean; label: string; suggested?: Operand | null;
}) {
  const meta = useApp((s) => s.catalog.find((c) => c.id === operand.id));
  const switchKind = (k: string) => {
    if (k === 'value') onChange(suggested?.kind === 'value' ? suggested : valueOperand(50));
    else if (k === 'formula') onChange({ kind: 'formula', formula: FORMULA_EXAMPLES[0] });
    else onChange(suggested?.kind === 'indicator' ? suggested : indicatorOperand('CLOSE'));
  };
  return (
    <span className="row" style={{ gap: 6 }}>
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
    </span>
  );
}

// ------------------------------------------------------------------ condition row

const AVAILABLE_TF = (base: Timeframe) => TIMEFRAME_ORDER.filter((tf) => tfRank(tf) >= tfRank(base));

interface RowProps {
  node: ConditionNode;
  baseTf: Timeframe;
  index: number;
  siblings: number;
  messages: ValidationMessage[];
  onChange: (n: ConditionNode) => void;
  onAction: (a: 'up' | 'down' | 'dup' | 'del') => void;
}

function ConditionRow({ node, baseTf, index, siblings, messages, onChange, onAction }: RowProps) {
  const m = comparatorMeta(node.cmp);
  const errors = messages.filter((x) => x.level === 'error');
  const warns = messages.filter((x) => x.level === 'warning');
  const set = (patch: Partial<ConditionNode>) => onChange({ ...node, ...patch });
  const isCross = node.cmp === 'crosses_above' || node.cmp === 'crosses_below';
  return (
    <div className={`cond${errors.length ? ' invalid' : ''}${node.enabled ? '' : ' disabled'}`} aria-label={`Condition: ${conditionText(node, baseTf)}`}>
      <div>
        <div className="cond-main">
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
            {COMPARATORS.map((c) => <option key={c.id} value={c.id}>{c.symbol.length <= 2 ? `${c.symbol}  ${c.label}` : c.label}</option>)}
          </select>
          {m.needsRight && <OperandEditor label="Right operand" operand={node.right} baseTf={baseTf} allowValue suggested={crossPartner(node.left)} onChange={(right) => set({ right })} />}
          {m.needsRight2 && <><span className="muted">and</span><OperandEditor label="Upper bound" operand={node.right2 ?? valueOperand(70)} baseTf={baseTf} allowValue onChange={(right2) => set({ right2 })} /></>}
          {m.needsN && (
            <label className="param">for
              <input type="number" min={1} max={50} value={node.n ?? 3} aria-label="Number of bars" onChange={(e) => set({ n: Number(e.target.value) })} /> bars
            </label>
          )}
        </div>
        <div className="cond-meta">
          <select className="select select-sm" style={{ width: 'auto' }} aria-label="Condition timeframe" value={node.tf}
            onChange={(e) => { const tf = e.target.value as Timeframe; set({ tf, candle: tf === baseTf ? node.candle : 'completed' }); }}>
            {AVAILABLE_TF(baseTf).map((tf) => <option key={tf} value={tf}>{TIMEFRAME_LABEL[tf]}{tf === baseTf ? ' (strategy)' : ''}</option>)}
          </select>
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
        </div>
      </div>
      <div className="cond-actions">
        <button className="btn btn-ghost btn-icon btn-sm" disabled={index === 0} onClick={() => onAction('up')} aria-label="Move condition up"><Icon name="up" size={14} /></button>
        <button className="btn btn-ghost btn-icon btn-sm" disabled={index === siblings - 1} onClick={() => onAction('down')} aria-label="Move condition down"><Icon name="down" size={14} /></button>
        <button className="btn btn-ghost btn-icon btn-sm" onClick={() => onAction('dup')} aria-label="Duplicate condition"><Icon name="copy" size={14} /></button>
        <button className="btn btn-ghost btn-icon btn-sm" onClick={() => set({ enabled: !node.enabled })} aria-label={node.enabled ? 'Disable condition' : 'Enable condition'} aria-pressed={!node.enabled}>
          <Icon name={node.enabled ? 'eye' : 'eyeOff'} size={14} />
        </button>
        <button className="btn btn-ghost btn-icon btn-sm" onClick={() => onAction('del')} aria-label="Delete condition"><Icon name="trash" size={14} /></button>
      </div>
      {isCross && !errors.length && (
        <div className="cond-help">
          Fires only on the candle where {operandLabel(node.left)} moves from {node.cmp === 'crosses_above' ? 'at or below' : 'at or above'} {operandLabel(node.right)} on
          the previous candle to {node.cmp === 'crosses_above' ? 'above' : 'below'} it. Staying {node.cmp === 'crosses_above' ? 'above' : 'below'} afterwards does not fire again.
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
}

function GroupEditor({ group, root, depth, baseTf, messagesFor, setRoot, index = 0, siblings = 1 }: GroupProps) {
  const nested = depth > 1;
  const ownErrors = nested ? messagesFor(group.id) : [];
  const joins = joinsOf(group);
  const mixed = isMixed(group);
  const action = (id: string, a: 'up' | 'down' | 'dup' | 'del') => {
    if (a === 'up') setRoot(moveNode(root, id, -1));
    if (a === 'down') setRoot(moveNode(root, id, 1));
    if (a === 'dup') setRoot(duplicateNode(root, id));
    if (a === 'del') setRoot(removeNode(root, id));
  };
  const full = group.items.length >= LIMITS.maxConditionsPerGroup;
  return (
    <div className={`group${nested ? ' nested bracket' : ''}${group.enabled ? '' : ' disabled'}`} role="group"
      aria-label={nested ? 'Bracket group' : 'Conditions'}>
      {(nested || group.items.length > 1) && (
        <div className="group-head">
          {nested && <span className="bracket-label" aria-hidden>( … )</span>}
          {nested && <strong className="small">Bracket</strong>}
          <JoinAll group={group} root={root} setRoot={setRoot} />
          {nested && (
            <span className="row" style={{ marginLeft: 'auto', gap: 2 }}>
              <button className="btn btn-ghost btn-icon btn-sm" disabled={index === 0} onClick={() => action(group.id, 'up')} aria-label="Move bracket up"><Icon name="up" size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" disabled={index === siblings - 1} onClick={() => action(group.id, 'down')} aria-label="Move bracket down"><Icon name="down" size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" onClick={() => action(group.id, 'dup')} aria-label="Duplicate bracket"><Icon name="copy" size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" aria-pressed={!group.enabled} aria-label={group.enabled ? 'Disable bracket' : 'Enable bracket'}
                onClick={() => setRoot(updateNode(root, group.id, (n) => ({ ...n, enabled: !n.enabled })))}><Icon name={group.enabled ? 'eye' : 'eyeOff'} size={14} /></button>
              <button className="btn btn-ghost btn-icon btn-sm" onClick={() => action(group.id, 'del')} aria-label="Delete bracket"><Icon name="trash" size={14} /></button>
            </span>
          )}
        </div>
      )}
      {mixed && (
        <div className="mixed-note">
          <Icon name="info" size={14} />
          <span>AND is applied before OR, so {nested ? 'this bracket' : 'this'} reads as: <code>{expressionText(group, baseTf, true)}</code>. Use a bracket to change the order.</span>
        </div>
      )}
      <div className="group-body">
        {group.items.length === 0 && <div className="small muted" style={{ padding: '4px 2px' }}>No conditions yet. Add one below.</div>}
        {group.items.map((it: TreeNode, i) => (
          <Fragment key={it.id}>
            {i > 0 && <Connector index={i} value={joins[i]} onChange={(j) => setRoot(setJoin(root, group.id, i, j))} />}
            {it.type === 'group' ? (
              <GroupEditor group={it} root={root} depth={depth + 1} baseTf={baseTf} messagesFor={messagesFor} setRoot={setRoot} index={i} siblings={group.items.length} />
            ) : (
              <ConditionRow node={it} baseTf={baseTf} index={i} siblings={group.items.length} messages={messagesFor(it.id)}
                onChange={(n) => setRoot(updateNode(root, it.id, () => n))} onAction={(a) => action(it.id, a)} />
            )}
          </Fragment>
        ))}
        {ownErrors.length > 0 && <div className="cond-errors">{ownErrors.map((e) => <span key={e.message}>{e.message}</span>)}</div>}
        <div className="add-row">
          <button className="btn btn-sm" disabled={full} onClick={() => setRoot(addChild(root, group.id, newCondition(baseTf)))}>
            <Icon name="plus" size={14} />Condition</button>
          {depth < LIMITS.maxDepth && (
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
    </div>
  );
}

// ------------------------------------------------------------------ logic preview

function renderExpr(g: GroupNode, baseTf: Timeframe, top: boolean): ReactNode {
  const segs = segmentsOf(g);
  if (!segs.length) return null;
  const item = (it: TreeNode) => (it.type === 'group' ? renderExpr(it, baseTf, false) : <span>{conditionText(it, baseTf)}</span>);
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
  const segs = segmentsOf(group);
  if (!segs.length) return null;
  const text = (it: TreeNode) => (it.type === 'group' ? expressionText(it, baseTf, true) : conditionText(it, baseTf));
  const list = (seg: TreeNode[]) => <ul>{seg.map((it) => <li key={it.id}><code>{text(it)}</code>{it.type === 'group' && <span className="muted small"> (bracket)</span>}</li>)}</ul>;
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

export function ConditionBuilder({ root, onChange, baseTf, messages, pathPrefix, title, description, verb = 'Signal' }: {
  root: GroupNode; onChange: (g: GroupNode) => void; baseTf: Timeframe; messages: ValidationMessage[]; pathPrefix: string;
  title: string; description?: string; verb?: string;
}) {
  const messagesFor = (id: string) => messages.filter((m) => m.path?.startsWith(pathPrefix) && m.path.endsWith(`/${id}`));
  const rootErrors = messages.filter((m) => m.path === pathPrefix);
  return (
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
      <GroupEditor group={root} root={root} depth={1} baseTf={baseTf} messagesFor={messagesFor} setRoot={onChange} />
      <div className="stack-sm">
        <div className="label">Logic preview</div>
        <LogicPreview group={root} baseTf={baseTf} />
        <ReadsAs group={root} baseTf={baseTf} verb={verb} />
      </div>
    </div>
  );
}
