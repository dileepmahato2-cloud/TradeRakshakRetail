// The simplified Strategy Builder's condition row: one line, as the design draws it.
//
//   [Daily ▾] [EMA ▾] of [Close ▾] [20]  [Crossed above ▾]  [Weekly ▾] [SMA ▾] of [Close ▾] [50] × [1.05]   ● Test ×L ×R ⧉ 🗑
//
// It edits the same ConditionNode every other screen edits, so a rule written here reads and scores the same
// on the Chart and in alerts. "N days ago" sits in the timeframe box (a side's own candles back), "1 day ago
// Close" is the previous close, and a multiplier is a side's own number. Nothing here is new to the engine.

import { useContext, useEffect, useState } from 'react';
import type { ValidationMessage } from '../../types/backtest';
import type { Comparator, ConditionNode, Operand, Timeframe } from '../../types/strategy';
import { comparatorMeta } from '../../types/catalog';
import { conditionText, valueOperand } from '../../core/conditions';
import { defaultParams, getIndicator, INDICATORS } from '../../core/indicators';
import { TIMEFRAME_LABEL, tfRank } from '../../core/timeframes';
import { Icon } from '../components/Icon';
import { DebugCtx, FormulaInput, TimeframesCtx } from './ConditionBuilder';

/** The design's list, in its order. `*` keeps whichever output ("of High", "of Close") the side already has. */
const ENTRIES: Array<{ label: string; id: string; output?: string }> = [
  { label: 'Open', id: 'OPEN' }, { label: 'High', id: 'HIGH' }, { label: 'Low', id: 'LOW' }, { label: 'Close', id: 'CLOSE' },
  { label: '1 day ago Close', id: 'PREV_CLOSE' }, { label: 'Volume', id: 'VOLUME' }, { label: 'Change %', id: 'CHANGE_PCT' },
  { label: 'EMA', id: 'EMA', output: '*' }, { label: 'SMA', id: 'SMA', output: '*' }, { label: 'WMA', id: 'WMA', output: '*' }, { label: 'TMA', id: 'TMA', output: '*' },
  { label: 'RSI', id: 'RSI' }, { label: 'StochRSI', id: 'STOCHRSI', output: 'k' }, { label: 'StochRSI %D', id: 'STOCHRSI', output: 'd' },
  { label: 'MACD Line', id: 'MACD', output: 'line' }, { label: 'MACD Signal', id: 'MACD', output: 'signal' }, { label: 'MACD Histogram', id: 'MACD', output: 'hist' },
  { label: 'ADX', id: 'ADX', output: 'adx' }, { label: 'ADX DI Positive', id: 'ADX', output: 'plusDi' }, { label: 'ADX DI Negative', id: 'ADX', output: 'minusDi' },
  { label: 'Parabolic SAR', id: 'PSAR' }, { label: 'Williams %R', id: 'WILLR' }, { label: 'CCI', id: 'CCI' }, { label: 'MFI', id: 'MFI' },
  { label: 'Aroon Up', id: 'AROON', output: 'up' }, { label: 'Aroon Down', id: 'AROON', output: 'down' },
  { label: 'Slow Stochastic %K', id: 'STOCH', output: 'k' }, { label: 'Slow Stochastic %D', id: 'STOCH', output: 'd' },
  { label: 'Fast Stochastic %K', id: 'STOCH_FAST', output: 'k' }, { label: 'Fast Stochastic %D', id: 'STOCH_FAST', output: 'd' },
  { label: 'Upper Bollinger Band', id: 'BB', output: 'upper' }, { label: 'Lower Bollinger Band', id: 'BB', output: 'lower' },
  { label: 'Ichimoku Conversion Line', id: 'ICHIMOKU', output: 'conversion' }, { label: 'Ichimoku Base Line', id: 'ICHIMOKU', output: 'base' },
  { label: 'Ichimoku Span A', id: 'ICHIMOKU', output: 'spanA' }, { label: 'Ichimoku Span B', id: 'ICHIMOKU', output: 'spanB' },
  { label: 'Ichimoku Cloud Top', id: 'ICHIMOKU', output: 'cloudTop' }, { label: 'Ichimoku Cloud Bottom', id: 'ICHIMOKU', output: 'cloudBottom' },
  { label: 'Max', id: 'MAX_N', output: '*' }, { label: 'Min', id: 'MIN_N', output: '*' },
];

/** Every other reading the engine has, so an older rule always shows what it uses and nothing is lost. */
const MORE: Array<{ label: string; id: string; output?: string }> = INDICATORS.flatMap((d) =>
  d.outputs.map((o) => ({ label: d.outputs.length > 1 ? `${d.name} – ${o.label}` : d.name, id: d.id, output: d.outputs.length > 1 ? o.key : undefined })),
).filter((e) => !ENTRIES.some((x) => x.id === e.id && (x.output === '*' || (x.output ?? undefined) === e.output || (!x.output && !e.output))));

/** The comparisons the design offers, in its order. */
const CMPS: Array<{ id: Comparator; label: string }> = [
  { id: 'crosses_above', label: 'Crossed above' }, { id: 'crosses_below', label: 'Crossed below' },
  { id: 'gt', label: 'Greater than' }, { id: 'gte', label: 'Greater than or equal to' },
  { id: 'lt', label: 'Less than' }, { id: 'lte', label: 'Less than or equal to' }, { id: 'eq', label: 'Equal to' },
];

const AGO = [1, 2, 3, 5, 6, 10, 20, 30];

const keyOf = (e: { id: string; output?: string }) => `${e.id}:${e.output ?? ''}`;

/** Which entry a side shows. */
function entryKey(op: Operand): string {
  if (op.kind === 'value') return 'NUMBER';
  if (op.kind === 'formula') return 'FORMULA';
  const d = getIndicator(op.id);
  const star = ENTRIES.find((e) => e.id === op.id && e.output === '*');
  if (star) return keyOf(star);
  const out = d && d.outputs.length > 1 ? op.output ?? d.outputs[0].key : undefined;
  const hit = [...ENTRIES, ...MORE].find((e) => e.id === op.id && (e.output ?? undefined) === out);
  return hit ? keyOf(hit) : `${op.id}:${out ?? ''}`;
}

/** The side a picked entry becomes: same timeframe, days back and multiplier; fresh settings. */
function fromEntry(key: string, prev: Operand): Operand {
  const keep = { tf: prev.tf, offset: prev.offset, multiplier: prev.multiplier };
  const clean = (o: Operand): Operand => {
    const x: Operand = { ...o, ...keep };
    (['tf', 'offset', 'multiplier'] as const).forEach((k) => { if (x[k] === undefined) delete x[k]; });
    return x;
  };
  if (key === 'NUMBER') return clean(valueOperand(prev.kind === 'value' ? prev.value ?? 0 : 0));
  const [id, output] = key.split(':');
  const d = getIndicator(id);
  if (!d) return prev;
  const out = output === '*' ? (prev.id === id ? prev.output : d.outputs[0].key) : output || d.outputs[0].key;
  return clean({ kind: 'indicator', id, output: out, params: prev.id === id && prev.params ? prev.params : defaultParams(id) });
}

/** The timeframes this login may pick, from the registry when the page sent it. */
function useTfs(): Array<{ tf: Timeframe; label: string; usable: boolean; note?: string }> {
  const known = useContext(TimeframesCtx);
  if (!known) return (['1D', '1W', '1M'] as Timeframe[]).map((tf) => ({ tf, label: TIMEFRAME_LABEL[tf], usable: true }));
  const seen = new Set<string>();
  return known.filter((c) => !seen.has(c.code) && seen.add(c.code))
    .sort((a, b) => tfRank(a.code as Timeframe) - tfRank(b.code as Timeframe))
    .map((c) => ({ tf: c.code as Timeframe, label: c.label || TIMEFRAME_LABEL[c.code as Timeframe] || c.code, usable: c.usable !== false, note: c.note }));
}

const unit = (tf: Timeframe) => (tf === '1W' ? 'week' : tf === '1M' ? 'month' : tf === '1D' ? 'day' : 'candle');
const agoText = (tf: Timeframe, n: number) => `${n} ${unit(tf)}${n === 1 ? '' : 's'} ago`;
/** Colour family of a timeframe box: daily green, weekly purple, monthly blue, days back amber, intraday grey. */
const tfTone = (tf: Timeframe, ago: number) => (ago > 0 ? 'ago' : tf === '1D' ? 'd' : tf === '1W' ? 'w' : tf === '1M' ? 'm' : 'i');

/** "Daily", "Weekly", … and "1 day ago" … "30 days ago" in one box, as the design has it. */
function TfBox({ tf, ago, onChange, label }: { tf: Timeframe; ago: number; onChange: (tf: Timeframe, ago: number) => void; label: string }) {
  const tfs = useTfs();
  const value = `${tf}|${ago}`;
  const agoList = tf === '1D' || !tfs.some((t) => t.tf === tf) ? AGO : [];
  const listed = tfs.some((t) => t.tf === tf && ago === 0) || (tf === '1D' && AGO.includes(ago));
  return (
    <select className={`sr-sel sr-tf tone-${tfTone(tf, ago)}`} aria-label={label} value={value}
      onChange={(e) => { const [t, n] = e.target.value.split('|'); onChange(t as Timeframe, Number(n)); }}>
      {tfs.map((t) => <option key={t.tf} value={`${t.tf}|0`} disabled={!t.usable}>{t.label}{t.usable ? '' : ` – ${t.note ?? 'no data'}`}</option>)}
      {agoList.map((n) => <option key={`ago${n}`} value={`1D|${n}`}>{agoText('1D', n)}</option>)}
      {!listed && <option value={value}>{ago > 0 ? `${TIMEFRAME_LABEL[tf] ?? tf} · ${agoText(tf, ago)}` : TIMEFRAME_LABEL[tf] ?? tf}</option>}
    </select>
  );
}

/** The settings box: the indicator's numbers in order, comma separated, as the design writes "26, 12, 9". */
function ParamsBox({ op, onChange }: { op: Operand; onChange: (o: Operand) => void }) {
  const d = getIndicator(op.id);
  const ps = d?.params ?? [];
  const text = ps.map((p) => op.params?.[p.key] ?? p.default).join(', ');
  const [draft, setDraft] = useState(text);
  const [bad, setBad] = useState(false);
  useEffect(() => { setDraft(text); setBad(false); }, [text]);
  if (!d || !ps.length) return null;
  const commit = (v: string) => {
    const nums = v.split(/[\s,]+/).filter(Boolean).map(Number);
    const ok = nums.length === ps.length && nums.every((n, i) => Number.isFinite(n) && n >= ps[i].min && n <= ps[i].max);
    setBad(!ok);
    if (ok) onChange({ ...op, params: Object.fromEntries(ps.map((p, i) => [p.key, nums[i]])) });
  };
  const names = ps.map((p) => `${p.label} (${p.min}–${p.max})`).join(', ');
  return (
    <input className={`sr-in sr-params${bad ? ' bad' : ''}`} aria-label={`Settings: ${names}`} title={`Settings: ${names}`} value={draft}
      size={Math.max(2, draft.length)} onChange={(e) => { setDraft(e.target.value); commit(e.target.value); }}
      onBlur={() => { if (bad) { setDraft(text); setBad(false); } }} />
  );
}

/** A number box that keeps what is typed while it is not yet a number. */
function NumBox({ value, onChange, label, cls = '' }: { value: number | undefined; onChange: (n: number) => void; label: string; cls?: string }) {
  const [draft, setDraft] = useState(value === undefined ? '' : String(value));
  useEffect(() => { if (Number(draft) !== value) setDraft(value === undefined ? '' : String(value)); }, [value]); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <input className={`sr-in sr-num ${cls}`} inputMode="decimal" aria-label={label} value={draft} size={Math.max(2, draft.length)}
      onChange={(e) => { setDraft(e.target.value); const n = Number(e.target.value); if (e.target.value.trim() !== '' && Number.isFinite(n)) onChange(n); }} />
  );
}

/** One side: its indicator, "of" price, settings and number; the timeframe box is drawn by the row. */
function SideBody({ op, onChange, allowNumber, label }: { op: Operand; onChange: (o: Operand) => void; allowNumber: boolean; label: string }) {
  if (op.kind === 'formula') return <FormulaInput operand={op} onChange={onChange} label={`${label} formula`} />;
  const d = op.kind === 'indicator' ? getIndicator(op.id) : undefined;
  const k = entryKey(op);
  const known = k === 'NUMBER' || [...ENTRIES, ...MORE].some((e) => keyOf(e) === k);
  const ofPick = d && (d.sourceOutputs || d.id === 'MAX_N' || d.id === 'MIN_N');
  return (
    <>
      <select className="sr-sel sr-ind" aria-label={`${label} indicator`} value={k} onChange={(e) => onChange(fromEntry(e.target.value, op))}>
        {ENTRIES.map((e) => <option key={keyOf(e)} value={keyOf(e)}>{e.label}</option>)}
        <option value="MCAP" disabled>Market Cap – needs market-cap figures (not loaded)</option>
        {allowNumber && <option value="NUMBER">Number</option>}
        <optgroup label="More">{MORE.map((e) => <option key={keyOf(e)} value={keyOf(e)}>{e.label}</option>)}</optgroup>
        {!known && <option value={k}>{d?.name ?? op.id}</option>}
      </select>
      {ofPick && d && (
        <>
          <span className="sr-of">of</span>
          <select className="sr-sel" aria-label={`${label}: of which price`} value={op.output ?? d.outputs[0].key}
            onChange={(e) => onChange({ ...op, output: e.target.value })}>
            {d.outputs.map((o) => <option key={o.key} value={o.key}>{o.label.replace(/^of /, '')}</option>)}
          </select>
        </>
      )}
      {op.kind === 'indicator' && <ParamsBox op={op} onChange={onChange} />}
      {op.kind === 'value' && <NumBox value={op.value} label={`${label} number`} onChange={(n) => onChange({ ...op, value: n })} />}
    </>
  );
}

/** "× Number [1.05]" after a side that has a multiplier. */
function Mult({ op, onChange, label }: { op: Operand; onChange: (o: Operand) => void; label: string }) {
  if (op.multiplier === undefined) return null;
  return (
    <>
      <span className="sr-x" aria-hidden>×</span>
      <span className="sr-chip">Number</span>
      <NumBox value={op.multiplier} label={`${label} multiplier`} onChange={(n) => onChange({ ...op, multiplier: n })} />
    </>
  );
}

const withSide = (op: Operand, patch: { tf?: Timeframe; offset?: number }): Operand => {
  const x: Operand = { ...op, ...patch };
  if (!x.offset) delete x.offset;
  if (x.tf === undefined) delete x.tf;
  return x;
};

export interface SimpleRowProps {
  node: ConditionNode;
  depthTone: string;
  messages: ValidationMessage[];
  onChange: (n: ConditionNode) => void;
  onAction: (a: 'up' | 'down' | 'dup' | 'del') => void;
}

export function SimpleConditionRow({ node, messages, onChange, onAction }: SimpleRowProps) {
  const onDebug = useContext(DebugCtx);
  const set = (patch: Partial<ConditionNode>) => onChange({ ...node, ...patch });
  const m = comparatorMeta(node.cmp);
  const leftAgo = node.left.offset ?? 0;
  const rightTf = node.right.tf ?? node.tf;
  const rightAgo = node.right.offset ?? 0;
  const errors = messages.filter((x) => x.level === 'error');
  const toggleMult = (side: 'left' | 'right') => {
    const op = node[side];
    const next = { ...op };
    if (op.multiplier === undefined) next.multiplier = 1.05; else delete next.multiplier;
    set({ [side]: next } as Partial<ConditionNode>);
  };
  const cmpKnown = CMPS.some((c) => c.id === node.cmp);
  return (
    <div className={`sr-row tone-${tfTone(node.tf, leftAgo)}${node.enabled ? '' : ' off'}${errors.length ? ' invalid' : ''}`}
      aria-label={`Condition: ${conditionText(node, node.tf)}`}>
      <div className="sr-main">
        {node.left.kind === 'value'
          ? <span className="sr-chip muted">No timeframe</span>
          : <TfBox label="Left timeframe" tf={node.tf} ago={leftAgo}
              onChange={(tf, ago) => set({ tf, candle: 'completed', left: withSide(node.left, { offset: ago }) })} />}
        <SideBody label="Left" op={node.left} allowNumber={false} onChange={(left) => set({ left })} />
        <Mult label="Left" op={node.left} onChange={(left) => set({ left })} />
        {node.offset > 0 && <span className="sr-chip" title="The whole condition is read this many candles back">whole condition {node.offset} candle{node.offset === 1 ? '' : 's'} ago</span>}
        <select className="sr-sel sr-cmp" aria-label="Comparison" value={node.cmp}
          onChange={(e) => {
            const cmp = e.target.value as Comparator;
            const meta = comparatorMeta(cmp);
            set({ cmp, right2: meta.needsRight2 ? node.right2 ?? valueOperand(70) : undefined, n: meta.needsN ? node.n ?? 3 : undefined });
          }}>
          {CMPS.map((c) => <option key={c.id} value={c.id}>{c.label}</option>)}
          {!cmpKnown && <option value={node.cmp}>{m.label}</option>}
        </select>
        {m.needsRight && (
          <>
            {node.right.kind === 'value'
              ? <span className="sr-chip muted">No timeframe</span>
              : <TfBox label="Right timeframe" tf={rightTf} ago={rightAgo}
                  onChange={(tf, ago) => set({ right: withSide(node.right, { tf: tf === node.tf ? undefined : tf, offset: ago }) })} />}
            <SideBody label="Right" op={node.right} allowNumber onChange={(right) => set({ right })} />
            <Mult label="Right" op={node.right} onChange={(right) => set({ right })} />
          </>
        )}
        {m.needsRight2 && <><span className="sr-of">and</span><NumBox label="Upper bound" value={node.right2?.value} onChange={(n) => set({ right2: valueOperand(n) })} /></>}
        {m.needsN && <><span className="sr-of">for</span><NumBox label="Number of candles" value={node.n ?? 3} onChange={(n) => set({ n: Math.max(1, Math.min(50, Math.round(n))) })} /><span className="sr-of">candles</span></>}
      </div>
      <div className="sr-actions">
        <label className="sr-switch" title={node.enabled ? 'On: this condition is used' : 'Off: kept but not used'}>
          <input type="checkbox" role="switch" checked={node.enabled} aria-checked={node.enabled}
            aria-label={node.enabled ? 'Switch this condition off' : 'Switch this condition on'} onChange={() => set({ enabled: !node.enabled })} />
          <span aria-hidden />
        </label>
        {onDebug && (
          <button type="button" className="sr-test" title="Test this condition on one stock" onClick={() => onDebug(node)}>
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden><path d="M9 3h6M10 3v6L4.5 18.5A2 2 0 0 0 6.2 21.5h11.6a2 2 0 0 0 1.7-3L14 9V3" /></svg>
            Test
          </button>
        )}
        <button type="button" className={`sr-ic${node.left.multiplier !== undefined ? ' on' : ''}`} onClick={() => toggleMult('left')}
          aria-pressed={node.left.multiplier !== undefined} title={node.left.multiplier !== undefined ? 'Remove left ×' : 'Multiply left side'}
          aria-label={node.left.multiplier !== undefined ? 'Remove the left multiplier' : 'Multiply left side'}>×<sub>L</sub></button>
        <button type="button" className={`sr-ic${node.right.multiplier !== undefined ? ' on' : ''}`} onClick={() => toggleMult('right')} disabled={!m.needsRight}
          aria-pressed={node.right.multiplier !== undefined} title={node.right.multiplier !== undefined ? 'Remove right ×' : 'Multiply right side'}
          aria-label={node.right.multiplier !== undefined ? 'Remove the right multiplier' : 'Multiply right side'}>×<sub>R</sub></button>
        <button type="button" className="sr-ic" onClick={() => onAction('dup')} title="Duplicate" aria-label="Duplicate this condition"><Icon name="copy" size={15} /></button>
        <button type="button" className="sr-ic danger" onClick={() => onAction('del')} title="Delete" aria-label="Delete this condition"><Icon name="trash" size={15} /></button>
      </div>
      {errors.length > 0 && <div className="cond-errors sr-err">{[...new Set(errors.map((e) => e.message))].map((t) => <span key={t}>{t}</span>)}</div>}
    </div>
  );
}
