import { useEffect, useMemo, useState, type ReactNode } from 'react';
import type { ValidationMessage } from '../../types/backtest';
import type {
  Direction, ExitRules, PriceLevel, PriceLevelType, Segment, StrategyDefinition, Timeframe, TradingStyle, UniverseId,
} from '../../types/strategy';
import { countEnabled, expressionText } from '../../core/conditions';
import { isIntraday, TIMEFRAME_LABEL, TIMEFRAME_ORDER } from '../../core/timeframes';
import { LIMITS } from '../../core/validation';
import { NO_DATA_YET, segmentAvailable, styleAvailable, timeframeAvailable } from '../../core/availability';
import { UNIVERSE_LABEL } from '../../core/universe';
import { api } from '../../api/client';
import { config } from '../../api/config';
import { useEditor } from '../../store/editor';
import { Alert, Field, MessageList, NumberInput, Segmented, Switch, Tabs } from '../components/common';
import { Icon } from '../components/Icon';
import { ConditionBuilder, LogicPreview } from './ConditionBuilder';

const pathMsgs = (msgs: ValidationMessage[], prefix: string) => msgs.filter((m) => m.path?.startsWith(prefix));
const firstErr = (msgs: ValidationMessage[], path: string) => msgs.find((m) => m.path === path && m.level === 'error')?.message;

function Choice<T extends string>({ name, value, options, onChange }: {
  name: string; value: T; onChange: (v: T) => void;
  options: Array<{ value: T; title: string; sub?: string; disabled?: boolean }>;
}) {
  return (
    <div className="choice-grid" role="radiogroup" aria-label={name}>
      {options.map((o) => (
        <label key={o.value} className={`choice${value === o.value ? ' selected' : ''}${o.disabled ? ' disabled' : ''}`}>
          <input type="radio" name={name} value={o.value} checked={value === o.value} disabled={o.disabled} onChange={() => onChange(o.value)} />
          <span><span className="choice-title">{o.title}</span>{o.sub && <span className="choice-sub" style={{ display: 'block' }}>{o.sub}</span>}</span>
        </label>
      ))}
    </div>
  );
}

function Section({ title, children, aside }: { title: string; children: ReactNode; aside?: ReactNode }) {
  return (
    <section className="card">
      <div className="card-head"><h2>{title}</h2>{aside}</div>
      <div className="card-body stack">{children}</div>
    </section>
  );
}

// ------------------------------------------------------------------ Step 1: setup

function TagInput({ tags, onChange }: { tags: string[]; onChange: (t: string[]) => void }) {
  const [text, setText] = useState('');
  const add = () => {
    const t = text.trim().replace(/,$/, '');
    if (t && !tags.includes(t) && tags.length < 8) onChange([...tags, t.slice(0, 24)]);
    setText('');
  };
  return (
    <div className="stack-sm">
      <div className="chips">
        {tags.map((t) => (
          <span key={t} className="chip">{t}<button type="button" aria-label={`Remove tag ${t}`} onClick={() => onChange(tags.filter((x) => x !== t))}><Icon name="x" size={12} /></button></span>
        ))}
      </div>
      <input id="tags" className="input" placeholder="Type a tag and press Enter, e.g. Momentum" value={text}
        onChange={(e) => setText(e.target.value)} onBlur={add}
        onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ',') { e.preventDefault(); add(); } }} />
    </div>
  );
}

function SymbolPicker({ selected, onChange, single }: { selected: string[]; onChange: (s: string[]) => void; single: boolean }) {
  const [q, setQ] = useState('');
  const [list, setList] = useState<Array<{ symbol: string; name: string }>>([]);
  useEffect(() => {
    let alive = true;
    const t = setTimeout(() => { api.data.symbols(q.trim()).then((x) => alive && setList(x)).catch(() => alive && setList([])); }, q ? 250 : 0);
    return () => { alive = false; clearTimeout(t); };
  }, [q]);
  const toggle = (sym: string) => {
    if (single) onChange([sym]);
    else onChange(selected.includes(sym) ? selected.filter((x) => x !== sym) : [...selected, sym]);
  };
  return (
    <div className="stack-sm">
      <input className="input" placeholder="Search symbol or company" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Search symbols" />
      <div className="chips" style={{ maxHeight: 160, overflow: 'auto' }}>
        {[...selected.filter((x) => !list.some((s) => s.symbol === x)).map((symbol) => ({ symbol, name: symbol })), ...list].map((s) => (
          <button key={s.symbol} type="button" className={`btn btn-sm${selected.includes(s.symbol) ? ' btn-primary' : ''}`}
            aria-pressed={selected.includes(s.symbol)} onClick={() => toggle(s.symbol)} title={s.name}>{s.symbol}</button>
        ))}
      </div>
      <div className="small muted">{selected.length ? `Selected: ${selected.join(', ')}` : 'Nothing selected yet.'}</div>
    </div>
  );
}

export function SetupStep({ messages }: { messages: ValidationMessage[] }) {
  const { meta, def, setMeta, setSetup } = useEditor();
  const s = def.setup;
  const segOptions: Array<{ value: Segment; title: string; sub?: string; disabled?: boolean }> = [
    { value: 'NSE_EQ', title: 'NSE Equity', sub: 'Cash market' },
    { value: 'NSE_FO', title: 'NSE F&O', sub: 'Stock futures' },
    { value: 'BSE_EQ', title: 'BSE Equity', sub: 'Cash market' },
    { value: 'MCX', title: 'MCX', sub: 'Commodities' },
  ];
  const segments = segOptions.map((o) => (segmentAvailable(o.value) ? o : { ...o, sub: NO_DATA_YET, disabled: true }));
  const universes: UniverseId[] = s.segment === 'NSE_FO' ? ['FNO', 'WATCHLIST', 'SINGLE'] : ['NIFTY50', 'NIFTY100', 'NIFTY200', 'NIFTY500', 'FNO', 'WATCHLIST', 'SINGLE'];
  const cashOvernight = (s.segment === 'NSE_EQ' || s.segment === 'BSE_EQ') && s.style !== 'INTRADAY';

  return (
    <div className="stack">
      <Section title="Strategy details">
        <Field label="Strategy name *" htmlFor="name" error={firstErr(messages, 'meta.name')} hint={`${meta.name.trim().length}/${LIMITS.nameMax} characters`}>
          <input id="name" className={`input${firstErr(messages, 'meta.name') ? ' invalid' : ''}`} maxLength={LIMITS.nameMax} value={meta.name}
            placeholder="e.g. RSI pullback in uptrend" onChange={(e) => setMeta({ name: e.target.value })} />
        </Field>
        <Field label="Description" htmlFor="desc" hint={`${meta.description.length}/${LIMITS.descMax}`}>
          <textarea id="desc" className="textarea" maxLength={LIMITS.descMax} value={meta.description}
            placeholder="What the strategy looks for and why" onChange={(e) => setMeta({ description: e.target.value })} />
        </Field>
        <Field label="Tags" htmlFor="tags"><TagInput tags={meta.tags} onChange={(tags) => setMeta({ tags })} /></Field>
      </Section>

      <Section title="Market">
        <Field label="Market segment" error={firstErr(messages, 'setup.segment')}>
          <Choice name="Market segment" value={s.segment} options={segments}
            onChange={(segment) => setSetup({ segment, universe: segment === 'NSE_FO' ? 'FNO' : s.universe })} />
        </Field>
        <Field label="Trading style" error={firstErr(messages, 'setup.style')}>
          <Choice<TradingStyle> name="Trading style" value={s.style} onChange={(style) => setSetup({
            style,
            timeframe: style === 'INTRADAY' && !isIntraday(s.timeframe) ? '15m' : style !== 'INTRADAY' && style !== 'BTST' && isIntraday(s.timeframe) ? '1D' : s.timeframe,
          })} options={[
            { value: 'INTRADAY', title: 'Intraday', sub: styleAvailable('INTRADAY') ? 'Square off same day' : NO_DATA_YET, disabled: !styleAvailable('INTRADAY') },
            { value: 'BTST', title: 'BTST', sub: 'Buy today, sell tomorrow' },
            { value: 'SWING', title: 'Swing', sub: 'Days to weeks' },
            { value: 'POSITIONAL', title: 'Positional', sub: 'Weeks to months' },
            { value: 'LONG_TERM', title: 'Long-term', sub: 'Months and longer' },
          ]} />
        </Field>
        <Field label="Direction" error={firstErr(messages, 'setup.direction')}
          hint={cashOvernight ? 'Overnight short selling is not allowed in cash equity; Short and Both need Intraday style or F&O.' : undefined}>
          <Choice<Direction> name="Direction" value={s.direction} onChange={(direction) => setSetup({ direction })} options={[
            { value: 'LONG', title: 'Long / Buy' },
            { value: 'SHORT', title: 'Short / Sell', disabled: cashOvernight },
            { value: 'BOTH', title: 'Both', disabled: cashOvernight },
          ]} />
        </Field>
        <div className="grid-2">
          <Field label="Stock universe" htmlFor="universe" error={firstErr(messages, 'setup.universe')}>
            <select id="universe" className="select" value={s.universe} onChange={(e) => setSetup({ universe: e.target.value as UniverseId, symbols: [] })}>
              {universes.map((u) => {
                const info = config.universes.find((x) => x.id === u);
                return <option key={u} value={u} disabled={info?.symbols === 0}>{UNIVERSE_LABEL[u]}{info ? (info.symbols ? ` (${info.symbols})` : ' – list not loaded') : ''}</option>;
              })}
            </select>
          </Field>
          <Field label="Strategy timeframe" htmlFor="tf" error={firstErr(messages, 'setup.timeframe')}
            hint={isIntraday(s.timeframe) ? 'There are no intraday prices yet.' : 'All conditions use this timeframe or a higher one.'}>
            <select id="tf" className="select" value={s.timeframe} onChange={(e) => setSetup({ timeframe: e.target.value as Timeframe })}>
              {TIMEFRAME_ORDER.map((tf) => (
                <option key={tf} value={tf} disabled={!timeframeAvailable(tf)}>{TIMEFRAME_LABEL[tf]}{timeframeAvailable(tf) ? '' : ` – ${NO_DATA_YET.toLowerCase()}`}</option>
              ))}
            </select>
          </Field>
        </div>
        {(s.universe === 'WATCHLIST' || s.universe === 'SINGLE') && (
          <Field label={s.universe === 'SINGLE' ? 'Symbol' : 'Watchlist symbols'} error={firstErr(messages, 'setup.symbols')}>
            <SymbolPicker single={s.universe === 'SINGLE'} selected={s.symbols} onChange={(symbols) => setSetup({ symbols })} />
          </Field>
        )}
        <Alert level="info">{config.universes.find((x) => x.id === s.universe)?.note ?? 'Price coverage is checked for every stock before a backtest.'}</Alert>
      </Section>
    </div>
  );
}

// ------------------------------------------------------------------ Step 2: conditions

export function ConditionsStep({ messages }: { messages: ValidationMessage[] }) {
  const { def, setDef } = useEditor();
  const dir = def.setup.direction;
  const [side, setSide] = useState<'long' | 'short'>(dir === 'SHORT' ? 'short' : 'long');
  const current = dir === 'LONG' ? 'long' : dir === 'SHORT' ? 'short' : side;
  const tabs = [
    ...(dir !== 'SHORT' ? [{ value: 'long' as const, label: <>Long entry <span className="badge">{countEnabled(def.entry.long)}</span></> }] : []),
    ...(dir !== 'LONG' ? [{ value: 'short' as const, label: <>Short entry <span className="badge">{countEnabled(def.entry.short)}</span></> }] : []),
  ];
  return (
    <section className="card">
      <div className="card-body">
        {tabs.length > 1 && <Tabs value={current} onChange={setSide} tabs={tabs} />}
        <ConditionBuilder
          key={current}
          title={current === 'long' ? 'Long entry conditions' : 'Short entry conditions'}
          description="Pick an indicator or price field, an operator, and a value or second indicator. Click AND / OR between rows to choose how they combine."
          verb={current === 'long' ? 'Buy' : 'Sell short'}
          root={def.entry[current]} baseTf={def.setup.timeframe} messages={messages} pathPrefix={`entry.${current}`}
          onChange={(g) => setDef((d) => ({ ...d, entry: { ...d.entry, [current]: g } }))} />
      </div>
    </section>
  );
}

// ------------------------------------------------------------------ Step 3: entry rules

export function EntryStep({ messages }: { messages: ValidationMessage[] }) {
  const { def, setDef } = useEditor();
  const e = def.entry;
  const set = (patch: Partial<StrategyDefinition['entry']>) => setDef((d) => ({ ...d, entry: { ...d.entry, ...patch } }));
  const intraday = isIntraday(def.setup.timeframe);
  return (
    <div className="stack">
      <Section title="Execution model">
        <Field label="Entry timing" hint={e.timing === 'next_open'
          ? 'A signal on a candle’s close is filled at the next candle’s open. Recommended: no look-ahead.'
          : 'Fills at the close of the signal candle. Only realistic if you can trade right at the close.'}>
          <Segmented ariaLabel="Entry timing" value={e.timing} onChange={(timing) => set({ timing })}
            options={[{ value: 'next_open', label: 'Next candle open' }, { value: 'signal_close', label: 'Signal candle close' }]} />
        </Field>
        <div className="grid-3">
          <Field label="Order type (simulation)" htmlFor="ot">
            <select id="ot" className="select" value={e.orderType} onChange={(ev) => set({ orderType: ev.target.value as typeof e.orderType })} disabled={e.timing === 'signal_close'}>
              <option value="market">Market</option>
              <option value="limit">Limit</option>
              <option value="stop">Stop</option>
            </select>
          </Field>
          <Field label="Limit / stop distance" htmlFor="ooff" error={firstErr(messages, 'entry.orderOffsetPct')}
            hint={e.orderType === 'limit' ? 'Below signal close for longs (above for shorts). Order lasts one candle.' : e.orderType === 'stop' ? 'Above signal close for longs (below for shorts). Order lasts one candle.' : 'Not used for market orders.'}>
            <div className="input-affix"><NumberInput id="ooff" value={e.orderOffsetPct} onChange={(orderOffsetPct) => set({ orderOffsetPct })} min={0} max={10} step={0.1} /><span className="affix">%</span></div>
          </Field>
          <Field label="Max entry slippage" htmlFor="mslip" error={firstErr(messages, 'entry.maxSlippagePct')} hint="Caps the simulated slippage on entry fills.">
            <div className="input-affix"><NumberInput id="mslip" value={e.maxSlippagePct} onChange={(maxSlippagePct) => set({ maxSlippagePct })} min={0} max={2} step={0.05} /><span className="affix">%</span></div>
          </Field>
        </div>
        <div className="grid-2">
          <Field label="Entry time window" hint={intraday ? 'New entries only inside this window (IST).' : 'Applies to intraday timeframes only.'}>
            <div className="row">
              <input type="time" className="input" style={{ width: 130 }} value={e.window.from} disabled={!intraday} aria-label="Entry window from"
                onChange={(ev) => set({ window: { ...e.window, from: ev.target.value } })} />
              <span className="muted">to</span>
              <input type="time" className="input" style={{ width: 130 }} value={e.window.to} disabled={!intraday} aria-label="Entry window to"
                onChange={(ev) => set({ window: { ...e.window, to: ev.target.value } })} />
            </div>
          </Field>
          <Field label="Re-entry" htmlFor="reentry" hint="A symbol is never re-entered on the candle that closed its previous trade.">
            <select id="reentry" className="select" value={e.reentry} onChange={(ev) => set({ reentry: ev.target.value as typeof e.reentry })}>
              <option value="allow">Allow after exit</option>
              <option value="once_per_day">One trade per symbol per day</option>
            </select>
          </Field>
        </div>
      </Section>
      <Section title="Entry conditions in use">
        {def.setup.direction !== 'SHORT' && <div className="stack-sm"><div className="label">Long</div><LogicPreview group={def.entry.long} baseTf={def.setup.timeframe} emptyText="No long conditions – add them in Conditions." /></div>}
        {def.setup.direction !== 'LONG' && <div className="stack-sm"><div className="label">Short</div><LogicPreview group={def.entry.short} baseTf={def.setup.timeframe} emptyText="No short conditions – add them in Conditions." /></div>}
      </Section>
    </div>
  );
}

// ------------------------------------------------------------------ Step 4: exits

function LevelEditor({ label, level, onChange, error, defaultValue }: {
  label: string; level: PriceLevel | null; onChange: (l: PriceLevel | null) => void; error?: string; defaultValue: number;
}) {
  return (
    <div className="stack-sm">
      <Switch checked={!!level} onChange={(on) => onChange(on ? { type: 'pct', value: defaultValue } : null)} label={<strong>{label}</strong>} />
      {level && (
        <div className="row">
          <select className="select" style={{ width: 170 }} value={level.type} aria-label={`${label} type`}
            onChange={(e) => onChange({ ...level, type: e.target.value as PriceLevelType })}>
            <option value="pct">% from entry</option>
            <option value="atr">ATR(14) multiple</option>
            <option value="price">Fixed price (₹)</option>
          </select>
          <div className="input-affix" style={{ width: 150 }}>
            <NumberInput value={level.value} onChange={(value) => onChange({ ...level, value })} min={0} step={level.type === 'price' ? 0.05 : 0.1} invalid={!!error} ariaLabel={`${label} value`} />
            <span className="affix">{level.type === 'pct' ? '%' : level.type === 'atr' ? '× ATR' : '₹'}</span>
          </div>
        </div>
      )}
      {error && <div className="err small neg">{error}</div>}
    </div>
  );
}

export function ExitStep({ messages }: { messages: ValidationMessage[] }) {
  const { def, setDef } = useEditor();
  const x = def.exit;
  const set = (patch: Partial<ExitRules>) => setDef((d) => ({ ...d, exit: { ...d.exit, ...patch } }));
  const dir = def.setup.direction;
  const [side, setSide] = useState<'long' | 'short'>(dir === 'SHORT' ? 'short' : 'long');
  const current = dir === 'LONG' ? 'long' : dir === 'SHORT' ? 'short' : side;
  const intraday = isIntraday(def.setup.timeframe);
  const exitErr = firstErr(messages, 'exit');
  const key = current === 'long' ? 'indicatorExitLong' : 'indicatorExitShort';
  return (
    <div className="stack">
      {exitErr && <Alert level="error">{exitErr}</Alert>}
      <Section title="Price-based exits" aside={<span className="small muted">Whichever triggers first closes the trade</span>}>
        <div className="grid-2">
          <LevelEditor label="Stop-loss" level={x.stopLoss} defaultValue={2} onChange={(stopLoss) => set({ stopLoss })} error={firstErr(messages, 'exit.stopLoss')} />
          <LevelEditor label="Target" level={x.target} defaultValue={4} onChange={(target) => set({ target })} error={firstErr(messages, 'exit.target')} />
        </div>
        <div className="divider" />
        <div className="stack-sm">
          <Switch checked={!!x.trailing} onChange={(on) => set({ trailing: on ? { type: 'pct', value: 2, activateAfterPct: 1 } : null })} label={<strong>Trailing stop-loss</strong>} />
          {x.trailing && (
            <div className="row">
              <select className="select" style={{ width: 170 }} value={x.trailing.type} aria-label="Trailing type"
                onChange={(e) => set({ trailing: { ...x.trailing!, type: e.target.value as 'pct' | 'atr' } })}>
                <option value="pct">Trail by %</option>
                <option value="atr">Trail by ATR(14) ×</option>
              </select>
              <NumberInput value={x.trailing.value} onChange={(value) => set({ trailing: { ...x.trailing!, value } })} width={90} ariaLabel="Trailing distance" min={0} step={0.1} />
              <span className="small muted">activate after</span>
              <div className="input-affix" style={{ width: 110 }}><NumberInput value={x.trailing.activateAfterPct} onChange={(activateAfterPct) => set({ trailing: { ...x.trailing!, activateAfterPct } })} ariaLabel="Activate after %" min={0} step={0.1} /><span className="affix">%</span></div>
            </div>
          )}
          {firstErr(messages, 'exit.trailing') && <div className="small neg">{firstErr(messages, 'exit.trailing')}</div>}
        </div>
      </Section>

      <Section title="Time-based exits">
        <div className="grid-3">
          <Field label="Max holding period" htmlFor="mh" error={firstErr(messages, 'exit.maxHoldBars')} hint="Exit at the close after this many candles. Empty = off.">
            <div className="input-affix"><NumberInput id="mh" value={x.maxHoldBars} onChange={(v) => set({ maxHoldBars: Number.isNaN(v) ? null : Math.floor(v) })} min={1} /><span className="affix">bars</span></div>
          </Field>
          <Field label="Time exit (IST)" hint={intraday ? 'Exit open trades at this clock time.' : 'Intraday timeframes only.'}>
            <input type="time" className="input" value={x.timeExit ?? ''} disabled={!intraday} aria-label="Time exit" onChange={(e) => set({ timeExit: e.target.value || null })} />
          </Field>
          <Field label="End-of-session exit" hint={def.setup.style === 'INTRADAY' ? 'Always applied to intraday strategies.' : 'Intraday style only.'}>
            <input type="time" className="input" value={x.eodExit} disabled={def.setup.style !== 'INTRADAY'} aria-label="End of session exit" onChange={(e) => set({ eodExit: e.target.value })} />
          </Field>
        </div>
      </Section>

      <Section title="Signal-based exits">
        <Switch checked={x.oppositeSignal} onChange={(oppositeSignal) => set({ oppositeSignal })} label="Exit on the opposite entry signal" />
        {messages.some((m) => m.code === 'V19') && <div className="small" style={{ color: 'var(--warn)' }}>Opposite-signal exit only has an effect when Direction is Both.</div>}
        {dir === 'BOTH' && <Tabs value={current} onChange={setSide} tabs={[{ value: 'long', label: 'Long exits' }, { value: 'short', label: 'Short exits' }]} />}
        <ConditionBuilder key={key} title={current === 'long' ? 'Indicator exit for long trades (optional)' : 'Indicator exit for short trades (optional)'}
          description="Leave empty for no indicator exit. With next-open timing, the exit fills at the next candle's open."
          verb="Exit"
          root={x[key]} baseTf={def.setup.timeframe} messages={messages} pathPrefix={`exit.${key}`}
          onChange={(g) => set({ [key]: g } as Partial<ExitRules>)} />
      </Section>
    </div>
  );
}

// ------------------------------------------------------------------ Step 5: review

export function ReviewStep({ messages, changeNote, setChangeNote }: { messages: ValidationMessage[]; changeNote: string; setChangeNote: (s: string) => void }) {
  const { meta, def, versionNo, strategyId } = useEditor();
  const s = def.setup;
  const lvl = (l: PriceLevel | null) => (!l ? 'Off' : l.type === 'pct' ? `${l.value}% from entry` : l.type === 'atr' ? `${l.value} × ATR(14)` : `₹${l.value}`);
  const errors = messages.filter((m) => m.level === 'error');
  const summary = useMemo(() => ({
    long: expressionText(def.entry.long, s.timeframe),
    short: expressionText(def.entry.short, s.timeframe),
  }), [def, s.timeframe]);
  return (
    <div className="stack">
      {errors.length ? (
        <Alert level="error" title={`${errors.length} problem${errors.length > 1 ? 's' : ''} to fix before saving`}>Save as draft is still available.</Alert>
      ) : (
        <Alert level="success" title="Ready to save">All checks passed. {strategyId ? `Saving creates v${versionNo + 1} if anything changed.` : 'Saving creates version 1.'}</Alert>
      )}
      <MessageList messages={messages} />
      <div className="grid-2">
        <Section title="Setup">
          <dl className="kv">
            <dt>Name</dt><dd>{meta.name || <span className="neg">Missing</span>}</dd>
            <dt>Tags</dt><dd>{meta.tags.join(', ') || '–'}</dd>
            <dt>Segment</dt><dd>{s.segment.replace('_', ' ')}</dd>
            <dt>Style</dt><dd>{s.style.replace('_', ' ').toLowerCase()}</dd>
            <dt>Direction</dt><dd>{s.direction.toLowerCase()}</dd>
            <dt>Universe</dt><dd>{UNIVERSE_LABEL[s.universe]}{s.symbols.length ? ` (${s.symbols.join(', ')})` : ''}</dd>
            <dt>Timeframe</dt><dd>{TIMEFRAME_LABEL[s.timeframe]}</dd>
          </dl>
        </Section>
        <Section title="Execution & exits">
          <dl className="kv">
            <dt>Entry timing</dt><dd>{def.entry.timing === 'next_open' ? 'Next candle open' : 'Signal candle close'}</dd>
            <dt>Order type</dt><dd>{def.entry.orderType}{def.entry.orderType !== 'market' ? ` (${def.entry.orderOffsetPct}%)` : ''}</dd>
            <dt>Stop-loss</dt><dd>{lvl(def.exit.stopLoss)}</dd>
            <dt>Target</dt><dd>{lvl(def.exit.target)}</dd>
            <dt>Trailing</dt><dd>{def.exit.trailing ? `${def.exit.trailing.value}${def.exit.trailing.type === 'pct' ? '%' : ' × ATR'} after +${def.exit.trailing.activateAfterPct}%` : 'Off'}</dd>
            <dt>Max holding</dt><dd>{def.exit.maxHoldBars ? `${def.exit.maxHoldBars} bars` : 'Off'}</dd>
            <dt>Opposite signal</dt><dd>{def.exit.oppositeSignal ? 'On' : 'Off'}</dd>
          </dl>
        </Section>
      </div>
      <Section title="Logic">
        {s.direction !== 'SHORT' && <div className="stack-sm"><div className="label">Long entry</div><div className="expr">{summary.long || <span className="muted">None</span>}</div></div>}
        {s.direction !== 'LONG' && <div className="stack-sm"><div className="label">Short entry</div><div className="expr">{summary.short || <span className="muted">None</span>}</div></div>}
        {countEnabled(def.exit.indicatorExitLong) > 0 && <div className="stack-sm"><div className="label">Long indicator exit</div><LogicPreview group={def.exit.indicatorExitLong} baseTf={s.timeframe} /></div>}
        {countEnabled(def.exit.indicatorExitShort) > 0 && <div className="stack-sm"><div className="label">Short indicator exit</div><LogicPreview group={def.exit.indicatorExitShort} baseTf={s.timeframe} /></div>}
      </Section>
      <Field label="Change note (optional)" htmlFor="note" hint="Stored with the new version, e.g. “Tightened stop-loss to 1.5%”.">
        <input id="note" className="input" maxLength={200} value={changeNote} onChange={(e) => setChangeNote(e.target.value)} />
      </Field>
    </div>
  );
}

export const stepOfPath = (path?: string): number => {
  if (!path) return 4;
  if (path.startsWith('meta') || path.startsWith('setup')) return 0;
  if (path.startsWith('entry.long') || path.startsWith('entry.short')) return 1;
  if (path.startsWith('entry')) return 2;
  if (path.startsWith('exit')) return 3;
  return 4;
};

export { pathMsgs };
