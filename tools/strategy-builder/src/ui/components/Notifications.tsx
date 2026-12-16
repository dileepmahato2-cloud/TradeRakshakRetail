import { useEffect, useRef, useState } from 'react';
import {
  browserNotificationsSupported, requestBrowserPermission, useNotifications, type Notice,
} from '../../notifications/store';
import { navigate } from '../../store/router';
import { timeAgo } from '../format';
import { Switch } from './common';
import { Icon } from './Icon';

export function Toasts() {
  const toasts = useNotifications((s) => s.toasts);
  const dismiss = useNotifications((s) => s.dismissToast);
  return (
    <div className="toasts" aria-live="polite" aria-relevant="additions">
      {toasts.map((t) => (
        <div key={t.id} className={`toast ${t.level}`} role={t.level === 'error' ? 'alert' : 'status'}>
          <Icon name={t.level === 'success' ? 'ok' : t.level === 'error' ? 'error' : t.level === 'warning' ? 'alert' : 'info'}
            className={t.level === 'success' ? 'pos' : t.level === 'error' ? 'neg' : ''} />
          <div>
            <div className="t">{t.title}</div>
            {t.body && <div className="b">{t.body}</div>}
            {(t.link || t.action) && (
              <div className="acts">
                {t.link && <button onClick={() => { navigate(t.link!.href); dismiss(t.id); }}>{t.link.label}</button>}
                {t.action && <button onClick={() => { t.action!.run(); dismiss(t.id); }}>{t.action.label}</button>}
              </div>
            )}
          </div>
          <button className="btn btn-ghost btn-icon btn-sm" onClick={() => dismiss(t.id)} aria-label="Dismiss notification"><Icon name="x" size={14} /></button>
        </div>
      ))}
    </div>
  );
}

const TOPIC_LABEL: Record<Notice['topic'], string> = { backtest: 'Backtests', strategy: 'Strategies', data: 'Data', system: 'System' };

export function NotificationBell() {
  const { items, prefs, markRead, markAllRead, clearAll, setPrefs } = useNotifications();
  const [open, setOpen] = useState(false);
  const [showPrefs, setShowPrefs] = useState(false);
  const [filter, setFilter] = useState<'all' | 'unread'>('all');
  const ref = useRef<HTMLDivElement>(null);
  const unread = items.filter((n) => !n.read).length;

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => { if (ref.current && !e.composedPath().includes(ref.current)) setOpen(false); };
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDown); document.removeEventListener('keydown', onKey); };
  }, [open]);

  const toggleBrowser = async (on: boolean) => {
    if (!on) { setPrefs({ browser: false }); return; }
    const ok = await requestBrowserPermission();
    setPrefs({ browser: ok });
    if (!ok) useNotifications.getState().notify({ level: 'warning', topic: 'system', inbox: false, title: 'Browser notifications are blocked', body: 'Allow notifications for this site in your browser settings, then try again.' });
  };

  const list = filter === 'unread' ? items.filter((n) => !n.read) : items;

  return (
    <div ref={ref} style={{ position: 'relative' }}>
      <button className="btn btn-ghost btn-icon bell" aria-label={`Notifications${unread ? `, ${unread} unread` : ''}`} aria-expanded={open} onClick={() => setOpen(!open)}>
        <Icon name="bell" size={18} />
        {unread > 0 && <span className="count">{unread > 9 ? '9+' : unread}</span>}
      </button>
      {open && (
        <div className="panel" role="dialog" aria-label="Notifications">
          <div className="panel-head">
            <h2>Notifications</h2>
            <div className="row">
              <div className="btn-group">
                <button className="btn btn-sm" aria-pressed={filter === 'all'} onClick={() => setFilter('all')}>All</button>
                <button className="btn btn-sm" aria-pressed={filter === 'unread'} onClick={() => setFilter('unread')}>Unread</button>
              </div>
              <button className="btn btn-ghost btn-icon btn-sm" aria-label="Notification settings" aria-pressed={showPrefs} onClick={() => setShowPrefs(!showPrefs)}><Icon name="settings" /></button>
            </div>
          </div>
          {showPrefs && (
            <div className="panel-foot" style={{ borderTop: 0, borderBottom: '1px solid var(--line)' }}>
              <Switch checked={prefs.browser} onChange={toggleBrowser}
                label={<span>Browser alert when a backtest finishes in the background{!browserNotificationsSupported() && <span className="muted"> (not supported here)</span>}</span>} />
              <div className="small muted">Show in-app notifications for:</div>
              <div className="row">
                {(Object.keys(TOPIC_LABEL) as Array<Notice['topic']>).map((t) => (
                  <Switch key={t} checked={prefs.topics[t]} onChange={(v) => setPrefs({ topics: { ...prefs.topics, [t]: v } })} label={TOPIC_LABEL[t]} />
                ))}
              </div>
              <div className="small muted">Errors are always shown.</div>
            </div>
          )}
          <div className="panel-list">
            {list.length === 0 && <div className="empty"><p>{filter === 'unread' ? 'No unread notifications.' : 'You are all caught up.'}</p></div>}
            {list.map((n) => (
              <div key={n.id} className={`notice${n.read ? '' : ' unread'}`} onMouseEnter={() => !n.read && markRead(n.id)}>
                <span className={`dot ${n.level}`} />
                <div>
                  <div className="t">{n.title}</div>
                  {n.body && <div className="b">{n.body}</div>}
                  <div className="m">
                    <span>{timeAgo(n.ts)}</span>
                    <span>{TOPIC_LABEL[n.topic]}</span>
                    {n.link && <a href={n.link.href} onClick={() => { markRead(n.id); setOpen(false); }}>{n.link.label}</a>}
                  </div>
                </div>
              </div>
            ))}
          </div>
          {items.length > 0 && (
            <div className="panel-foot" style={{ display: 'flex', justifyContent: 'space-between' }}>
              <button className="btn btn-sm" onClick={markAllRead} disabled={!unread}>Mark all as read</button>
              <button className="btn btn-sm btn-ghost" onClick={clearAll}>Clear all</button>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
