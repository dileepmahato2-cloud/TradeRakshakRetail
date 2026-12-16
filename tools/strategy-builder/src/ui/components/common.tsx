import { useEffect, useId, useRef, type ReactNode } from 'react';
import type { ValidationMessage } from '../../types/backtest';
import type { StrategyStatus } from '../../types/strategy';
import { Icon } from './Icon';

export function Field({ label, hint, error, children, htmlFor }: { label: ReactNode; hint?: ReactNode; error?: string; children: ReactNode; htmlFor?: string }) {
  return (
    <div className="field">
      <label htmlFor={htmlFor}>{label}</label>
      {children}
      {error ? <div className="err" role="alert">{error}</div> : hint ? <div className="hint">{hint}</div> : null}
    </div>
  );
}

/** Number input that keeps partial typing ("1.", "") local and reports parsed numbers. */
export function NumberInput({ value, onChange, min, max, step, className = 'input', id, invalid, ariaLabel, width }: {
  value: number | null | undefined; onChange: (v: number) => void; min?: number; max?: number; step?: number;
  className?: string; id?: string; invalid?: boolean; ariaLabel?: string; width?: number;
}) {
  return (
    <input
      id={id}
      type="number"
      inputMode="decimal"
      className={`${className}${invalid ? ' invalid' : ''}`}
      value={value === null || value === undefined || Number.isNaN(value) ? '' : value}
      min={min} max={max} step={step ?? 'any'}
      aria-label={ariaLabel}
      aria-invalid={invalid || undefined}
      style={width ? { width } : undefined}
      onChange={(e) => onChange(e.target.value === '' ? NaN : Number(e.target.value))}
    />
  );
}

export function Switch({ checked, onChange, label }: { checked: boolean; onChange: (v: boolean) => void; label: ReactNode }) {
  return (
    <label className="switch">
      <input type="checkbox" role="switch" checked={checked} onChange={(e) => onChange(e.target.checked)} />
      <span>{label}</span>
    </label>
  );
}

export function Segmented<T extends string>({ value, options, onChange, ariaLabel }: {
  value: T; options: Array<{ value: T; label: string; disabled?: boolean }>; onChange: (v: T) => void; ariaLabel: string;
}) {
  return (
    <div className="btn-group" role="group" aria-label={ariaLabel}>
      {options.map((o) => (
        <button key={o.value} type="button" className="btn btn-sm" aria-pressed={value === o.value} disabled={o.disabled}
          onClick={() => onChange(o.value)}>{o.label}</button>
      ))}
    </div>
  );
}

const STATUS_LABEL: Record<StrategyStatus, string> = { DRAFT: 'Draft', SAVED: 'Saved', BACKTESTED: 'Backtested', PAPER: 'Paper trading', ARCHIVED: 'Archived' };
const STATUS_CLASS: Record<StrategyStatus, string> = { DRAFT: '', SAVED: 'accent', BACKTESTED: 'pos', PAPER: 'or', ARCHIVED: 'warn' };
export const StatusBadge = ({ status }: { status: StrategyStatus }) => <span className={`badge ${STATUS_CLASS[status]}`}>{STATUS_LABEL[status]}</span>;
export const statusLabel = (s: StrategyStatus) => STATUS_LABEL[s];

export function Alert({ level, children, title }: { level: 'error' | 'warning' | 'info' | 'success'; children?: ReactNode; title?: ReactNode }) {
  const icon = level === 'error' ? 'error' : level === 'warning' ? 'alert' : level === 'success' ? 'ok' : 'info';
  return (
    <div className={`alert ${level}`} role={level === 'error' ? 'alert' : 'status'}>
      <Icon name={icon} />
      <div>{title && <div style={{ fontWeight: 650 }}>{title}</div>}{children}</div>
    </div>
  );
}

export function MessageList({ messages, empty }: { messages: ValidationMessage[]; empty?: ReactNode }) {
  if (!messages.length) return empty ? <>{empty}</> : null;
  const sorted = [...messages].sort((a, b) => (a.level === b.level ? 0 : a.level === 'error' ? -1 : 1));
  return (
    <div className="alert-list">
      {sorted.map((m, i) => (
        <Alert key={`${m.code}-${i}`} level={m.level}><span className="code-pill">{m.code}</span>{m.message}</Alert>
      ))}
    </div>
  );
}

export function Modal({ title, onClose, children, footer, wide }: { title: ReactNode; onClose: () => void; children: ReactNode; footer?: ReactNode; wide?: boolean }) {
  const id = useId();
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const prev = document.activeElement as HTMLElement | null;
    const first = ref.current?.querySelector<HTMLElement>('input, select, textarea, button:not([data-close])');
    first?.focus();
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('keydown', onKey); prev?.focus?.(); };
  }, [onClose]);
  return (
    <div className="modal-back" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className={`modal${wide ? ' wide' : ''}`} role="dialog" aria-modal="true" aria-labelledby={id} ref={ref}>
        <div className="modal-head">
          <h2 id={id}>{title}</h2>
          <button className="btn btn-ghost btn-icon" data-close onClick={onClose} aria-label="Close"><Icon name="x" /></button>
        </div>
        <div className="modal-body">{children}</div>
        {footer && <div className="modal-foot">{footer}</div>}
      </div>
    </div>
  );
}

export function ConfirmModal({ title, body, confirmLabel, danger, onConfirm, onClose }: {
  title: string; body: ReactNode; confirmLabel: string; danger?: boolean; onConfirm: () => void; onClose: () => void;
}) {
  return (
    <Modal title={title} onClose={onClose} footer={<>
      <button className="btn" onClick={onClose}>Cancel</button>
      <button className={`btn ${danger ? 'btn-danger solid' : 'btn-primary'}`} onClick={() => { onConfirm(); onClose(); }}>{confirmLabel}</button>
    </>}>
      <div>{body}</div>
    </Modal>
  );
}

export function Empty({ title, body, action }: { title: string; body?: ReactNode; action?: ReactNode }) {
  return (
    <div className="empty">
      <h3>{title}</h3>
      {body && <p>{body}</p>}
      {action}
    </div>
  );
}

export function Tabs<T extends string>({ value, onChange, tabs }: { value: T; onChange: (v: T) => void; tabs: Array<{ value: T; label: ReactNode }> }) {
  return (
    <div className="tabs" role="tablist">
      {tabs.map((t) => (
        <button key={t.value} role="tab" className="tab" aria-selected={value === t.value} onClick={() => onChange(t.value)}>{t.label}</button>
      ))}
    </div>
  );
}

/** Positions a floating element under an anchor, flipping up when there is no room. */
export function anchoredPosition(anchor: HTMLElement | null, width = 360) {
  if (!anchor) return { top: 0, left: 0 };
  const r = anchor.getBoundingClientRect();
  const vw = window.innerWidth;
  const vh = window.innerHeight;
  const w = Math.min(width, vw - 24);
  const left = Math.max(12, Math.min(r.left, vw - w - 12));
  const below = vh - r.bottom;
  const top = below > 320 || below > r.top ? r.bottom + 6 : Math.max(12, r.top - Math.min(420, vh * 0.7) - 6);
  return { top, left };
}
