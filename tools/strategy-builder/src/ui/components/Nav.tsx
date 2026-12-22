// Strategy Builder menu (spec Section 3) with sub-menus.
// Wide screens: left sidebar with expandable sections.
// Medium screens (e.g. a side panel): horizontal menu bar with drop-down sub-menus.
// Narrow phones: a "Menu" button that opens the same tree in a drawer.

import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { STEPS, useEditor } from '../../store/editor';
import { useApp } from '../../store/app';
import { navigate, scrollModuleTop, type Route } from '../../store/router';
import { portalRoot } from '../portal';
import { Icon, type IconName } from './Icon';

interface SubItem {
  key: string;
  label: string;
  hint?: string;
  href?: string;
  onSelect?: () => void;
  active: boolean;
  disabled?: boolean;
  count?: number;
}

interface Section {
  key: string;
  label: string;
  icon: IconName;
  href: string;
  active: boolean;
  badge?: string;
  items: SubItem[];
}

function useMenu(route: Route): Section[] {
  const strategies = useApp((s) => s.strategies);
  const runs = useApp((s) => s.runs);
  const liveCount = useApp((s) => Object.keys(s.live).length);
  const optJobs = useApp((s) => s.optJobs);
  const paperSessions = useApp((s) => s.paperSessions);
  const optRunning = optJobs.some((j) => j.status === 'RUNNING' || j.status === 'QUEUED');
  const latestOpt = optJobs.find((j) => j.status === 'COMPLETED');
  const activePaper = paperSessions.filter((x) => x.status === 'RUNNING').length;
  const ed = useEditor();
  const onCreate = route.name === 'create';
  const editingName = ed.strategyId ? ed.meta.name || 'Untitled strategy' : null;
  const sFilter = route.name === 'strategies' ? route.id ?? '' : null;
  const latest = runs.find((r) => r.status === 'COMPLETED');
  const count = (st: string) => strategies.filter((s) => s.status === st).length;

  const openStep = (i: number) => {
    if (onCreate) { ed.setStep(i); scrollModuleTop(); return; }
    ed.requestStep(i);
    navigate(ed.strategyId ? `#create-${ed.strategyId}` : '#create');
  };

  return [
    // No Create Strategy tab: strategies are made on the one-page Build and Run screen. The wizard's tab
    // shows only while the wizard is open (editing a saved strategy, or an old link), so its steps stay reachable.
    ...(onCreate ? [{
      key: 'create', label: ed.strategyId ? 'Edit strategy' : 'Strategy', icon: 'plus', href: '#create', active: true,
      items: STEPS.map((label, i) => ({
        key: `step-${i}`, label: `${i + 1}. ${label}`, onSelect: () => openStep(i), active: ed.step === i,
        hint: i === 0 && editingName ? `Editing: ${editingName}` : undefined,
      })),
    }] : []),
    {
      key: 'strategies', label: 'My Strategies', icon: 'layers', href: '#strategies', active: route.name === 'strategies',
      items: [
        { key: 'all', label: 'All active', href: '#strategies', active: sFilter === '', count: strategies.filter((s) => s.status !== 'ARCHIVED').length },
        { key: 'draft', label: 'Drafts', href: '#strategies-draft', active: sFilter === 'draft', count: count('DRAFT') },
        { key: 'saved', label: 'Saved', href: '#strategies-saved', active: sFilter === 'saved', count: count('SAVED') },
        { key: 'backtested', label: 'Backtested', href: '#strategies-backtested', active: sFilter === 'backtested', count: count('BACKTESTED') },
        { key: 'paper', label: 'Paper trading', href: '#strategies-paper', active: sFilter === 'paper', count: count('PAPER') },
        { key: 'watchlist', label: '★ Watchlist', href: '#strategies-watchlist', active: sFilter === 'watchlist', count: strategies.filter((s) => s.watched).length },
        { key: 'archived', label: 'Archived', href: '#strategies-archived', active: sFilter === 'archived', count: count('ARCHIVED') },
      ],
    },
    {
      key: 'backtest', label: 'Backtest', icon: 'chart', href: '#backtest',
      active: route.name === 'backtest' || route.name === 'runs' || route.name === 'results' || route.name === 'compare',
      badge: liveCount ? `${liveCount} running` : undefined,
      items: [
        { key: 'new', label: 'New backtest', href: '#backtest', active: route.name === 'backtest' },
        { key: 'runs', label: 'Run history', href: '#runs', active: route.name === 'runs', count: runs.length },
        {
          key: 'latest', label: 'Latest results', href: latest ? `#results-${latest.id}` : undefined, disabled: !latest,
          active: route.name === 'results', hint: latest ? `${latest.strategyName} v${latest.versionNo}` : 'No completed runs yet',
        },
        { key: 'compare', label: 'Compare runs', href: '#compare', active: route.name === 'compare', disabled: runs.filter((r) => r.status === 'COMPLETED').length < 2, hint: runs.filter((r) => r.status === 'COMPLETED').length < 2 ? 'Needs 2 completed runs' : undefined },
      ],
    },
    {
      key: 'optimize', label: 'Optimize', icon: 'sliders', href: '#optimize', active: route.name === 'optimize',
      badge: optRunning ? 'running' : undefined,
      items: [
        { key: 'new', label: 'New optimisation', hint: 'Ranges · IS/OOS · walk-forward', href: '#optimize', active: route.name === 'optimize' && !(route.id ?? '').startsWith('O') },
        {
          key: 'latest', label: 'Latest results', href: latestOpt ? `#optimize-${latestOpt.id}` : undefined, disabled: !latestOpt,
          active: route.name === 'optimize' && (route.id ?? '').startsWith('O'), hint: latestOpt ? `${latestOpt.strategyName} v${latestOpt.versionNo}` : 'None yet', count: optJobs.length || undefined,
        },
      ],
    },
    {
      key: 'paper', label: 'Paper Trading', icon: 'flask', href: '#paper', active: route.name === 'paper',
      badge: activePaper ? `${activePaper} live` : undefined,
      items: [
        { key: 'monitor', label: 'Live signal monitor', href: '#paper', active: route.name === 'paper' && !(route.id ?? '').startsWith('P') },
        ...paperSessions.filter((x) => x.status !== 'STOPPED').slice(0, 3).map((x) => ({
          key: x.id, label: x.strategyName, hint: `v${x.versionNo} · ${x.feed.state === 'live' ? 'live' : x.feed.state} · ${x.cursor}`,
          href: `#paper-${x.id}`, active: route.name === 'paper' && route.id === x.id,
        })),
        { key: 'all', label: 'All sessions', href: '#paper', active: false, count: paperSessions.length },
      ],
    },
  ];
}

function SubLink({ it, onDone }: { it: SubItem; onDone?: () => void }) {
  const cls = `sub-item${it.active ? ' active' : ''}`;
  const body = (
    <>
      <span className="sub-label">{it.label}{it.hint && <span className="sub-hint">{it.hint}</span>}</span>
      {it.count !== undefined && <span className="sub-count">{it.count}</span>}
    </>
  );
  if (it.disabled) return <span className={`${cls} disabled`} aria-disabled="true">{body}</span>;
  if (it.onSelect) {
    return <button type="button" className={cls} aria-current={it.active ? 'page' : undefined} onClick={() => { it.onSelect!(); onDone?.(); }}>{body}</button>;
  }
  return <a href={it.href} className={cls} aria-current={it.active ? 'page' : undefined} onClick={() => onDone?.()}>{body}</a>;
}

/** Vertical tree used by the sidebar and the phone drawer. */
function MenuTree({ sections, onDone }: { sections: Section[]; onDone?: () => void }) {
  const [open, setOpen] = useState<Record<string, boolean>>({});
  const isOpen = (s: Section) => open[s.key] ?? s.active;
  return (
    <ul className="menu-tree" role="list">
      {sections.map((s) => (
        <li key={s.key} className={`menu-section${s.active ? ' active' : ''}`}>
          <div className="menu-row">
            <a href={s.href} className={`nav-item${s.active ? ' active' : ''}`} aria-current={s.active ? 'page' : undefined}
              onClick={() => { setOpen((o) => ({ ...o, [s.key]: true })); onDone?.(); }}>
              <Icon name={s.icon} size={16} />
              <span>{s.label}</span>
              {s.badge && <span className="badge accent">{s.badge}</span>}
            </a>
            <button type="button" className="btn btn-ghost btn-icon btn-sm menu-toggle" aria-expanded={isOpen(s)}
              aria-label={`${isOpen(s) ? 'Collapse' : 'Expand'} ${s.label}`} onClick={() => setOpen((o) => ({ ...o, [s.key]: !isOpen(s) }))}>
              <Icon name={isOpen(s) ? 'chevronDown' : 'chevron'} size={14} />
            </button>
          </div>
          {isOpen(s) && (
            <div className="sub-list" role="list">
              {s.items.map((it) => <SubLink key={it.key} it={it} onDone={onDone} />)}
            </div>
          )}
        </li>
      ))}
    </ul>
  );
}

export function Sidebar({ route }: { route: Route }) {
  const sections = useMenu(route);
  return (
    <aside className="sidenav" aria-label="Strategy Builder menu">
      <div className="brand">
        <div className="brand-mark" aria-hidden>TR</div>
        <div><div className="brand-name">TradeRakshak</div><div className="brand-sub">Strategy Builder</div></div>
      </div>
      <nav aria-label="Main menu"><MenuTree sections={sections} /></nav>
      <div className="nav-foot">
        <span>Simulation only. No orders are ever placed.</span>
      </div>
    </aside>
  );
}

/** Horizontal menu bar with drop-down sub-menus (medium widths). */
export function MenuBar({ route }: { route: Route }) {
  const sections = useMenu(route);
  const [open, setOpen] = useState<string | null>(null);
  const ref = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => { if (ref.current && !e.composedPath().includes(ref.current)) setOpen(null); };
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(null); };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDown); document.removeEventListener('keydown', onKey); };
  }, [open]);
  useEffect(() => setOpen(null), [route]);
  return (
    <nav className="menubar" aria-label="Main menu" ref={ref}>
      {sections.map((s) => (
        <div key={s.key} className="menubar-item">
          <button type="button" className={`menubar-btn${s.active ? ' active' : ''}`} aria-haspopup="true" aria-expanded={open === s.key}
            onClick={() => setOpen(open === s.key ? null : s.key)}>
            <Icon name={s.icon} size={15} />{s.label}
            {s.badge && <span className="dot-live" aria-label={s.badge} />}
            <Icon name="chevronDown" size={12} />
          </button>
          {open === s.key && (
            <div className="menubar-drop" role="menu">
              <a href={s.href} className="sub-item drop-head" onClick={() => setOpen(null)}>
                <span className="sub-label">Open {s.label}</span>
              </a>
              {s.items.map((it) => <SubLink key={it.key} it={it} onDone={() => setOpen(null)} />)}
            </div>
          )}
        </div>
      ))}
    </nav>
  );
}

/** "Menu" button + drawer for phones. */
export function MenuDrawer({ route }: { route: Route }) {
  const sections = useMenu(route);
  const [open, setOpen] = useState(false);
  useEffect(() => setOpen(false), [route]);
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [open]);
  return (
    <>
      <button type="button" className="btn btn-sm menu-button" aria-expanded={open} aria-controls="menu-drawer" onClick={() => setOpen(true)}>
        <Icon name="list" size={16} />Menu
      </button>
      {open && createPortal(
        <div className="drawer-back" onMouseDown={(e) => { if (e.target === e.currentTarget) setOpen(false); }}>
          <div className="drawer" id="menu-drawer" role="dialog" aria-modal="true" aria-label="Menu">
            <div className="row-between" style={{ padding: '4px 4px 12px' }}>
              <div className="brand" style={{ padding: 0 }}>
                <div className="brand-mark" aria-hidden>TR</div>
                <div><div className="brand-name">TradeRakshak</div><div className="brand-sub">Strategy Builder</div></div>
              </div>
              <button className="btn btn-ghost btn-icon" aria-label="Close menu" onClick={() => setOpen(false)}><Icon name="x" /></button>
            </div>
            <MenuTree sections={sections} onDone={() => setOpen(false)} />
          </div>
        </div>,
        portalRoot(),
      )}
    </>
  );
}
