// Notification center + toasts.
// - notify() records an entry in the bell inbox (persisted) and shows a toast.
// - Optional browser notifications for backtest completion when the tab is in the background.

import { create } from 'zustand';
import { load, save } from '../api/storage';

export type NoticeLevel = 'info' | 'success' | 'warning' | 'error';

export interface NoticeLink { label: string; href: string }

export interface Notice {
  id: string;
  level: NoticeLevel;
  title: string;
  body?: string;
  ts: string;
  read: boolean;
  link?: NoticeLink;
  /** Category used for filtering and preferences. */
  topic: 'backtest' | 'strategy' | 'data' | 'system';
}

export interface Toast extends Notice { action?: { label: string; run: () => void } }

interface NotifyInput {
  level: NoticeLevel;
  title: string;
  body?: string;
  link?: NoticeLink;
  topic?: Notice['topic'];
  /** false = toast only (not kept in the inbox). */
  inbox?: boolean;
  /** false = inbox only (no toast). */
  toast?: boolean;
  action?: Toast['action'];
  /** Also raise a browser notification when the page is hidden and permission is granted. */
  browser?: boolean;
}

interface Prefs { browser: boolean; topics: Record<Notice['topic'], boolean> }

interface NotificationState {
  items: Notice[];
  toasts: Toast[];
  prefs: Prefs;
  notify: (n: NotifyInput) => string;
  dismissToast: (id: string) => void;
  markRead: (id: string) => void;
  markAllRead: () => void;
  clearAll: () => void;
  setPrefs: (p: Partial<Prefs>) => void;
}

const MAX_ITEMS = 50;
const TOAST_MS: Record<NoticeLevel, number> = { info: 4000, success: 5000, warning: 7000, error: 9000 };
const timers = new Map<string, ReturnType<typeof setTimeout>>();

const defaultPrefs: Prefs = { browser: false, topics: { backtest: true, strategy: true, data: true, system: true } };

export const browserNotificationsSupported = () => {
  if (typeof window === 'undefined' || !('Notification' in window)) return false;
  try { return window.self === window.top; } catch { return false; } // embedded frames cannot ask for permission
};

function raiseBrowserNotification(title: string, body?: string) {
  try {
    if (!browserNotificationsSupported() || Notification.permission !== 'granted') return;
    if (typeof document !== 'undefined' && !document.hidden) return;
    new Notification(title, { body, tag: 'traderakshak-sb' });
  } catch { /* some embedded browsers throw; the in-app notice is enough */ }
}

/** Reads the inbox of whoever is signed in now. */
export function reloadNotifications(): void {
  useNotifications.setState({ items: load<Notice[]>('notifications', []), toasts: [], prefs: { ...defaultPrefs, ...load<Partial<Prefs>>('notificationPrefs', {}) } });
}

export const useNotifications = create<NotificationState>((set, get) => ({
  items: load<Notice[]>('notifications', []),
  toasts: [],
  prefs: { ...defaultPrefs, ...load<Partial<Prefs>>('notificationPrefs', {}) },

  notify(input) {
    const id = Math.random().toString(36).slice(2, 10);
    const topic = input.topic ?? 'system';
    const notice: Notice = {
      id, level: input.level, title: input.title, body: input.body, ts: new Date().toISOString(),
      read: false, link: input.link, topic,
    };
    const { prefs } = get();
    const muted = !prefs.topics[topic] && input.level !== 'error';
    if (input.inbox !== false && !muted) {
      const items = [notice, ...get().items].slice(0, MAX_ITEMS);
      set({ items });
      save('notifications', items);
    }
    if (input.toast !== false && !muted) {
      set({ toasts: [...get().toasts.slice(-3), { ...notice, action: input.action }] });
      timers.set(id, setTimeout(() => get().dismissToast(id), TOAST_MS[input.level]));
    }
    if (input.browser && prefs.browser) raiseBrowserNotification(input.title, input.body);
    return id;
  },

  dismissToast(id) {
    const t = timers.get(id);
    if (t) clearTimeout(t);
    timers.delete(id);
    set({ toasts: get().toasts.filter((x) => x.id !== id) });
  },

  markRead(id) {
    const items = get().items.map((n) => (n.id === id ? { ...n, read: true } : n));
    set({ items });
    save('notifications', items);
  },

  markAllRead() {
    const items = get().items.map((n) => ({ ...n, read: true }));
    set({ items });
    save('notifications', items);
  },

  clearAll() {
    set({ items: [] });
    save('notifications', []);
  },

  setPrefs(p) {
    const prefs = { ...get().prefs, ...p, topics: { ...get().prefs.topics, ...(p.topics ?? {}) } };
    set({ prefs });
    save('notificationPrefs', prefs);
  },
}));

/** Asks the browser for permission; resolves to true when granted. */
export async function requestBrowserPermission(): Promise<boolean> {
  try {
    if (!browserNotificationsSupported()) return false;
    if (Notification.permission === 'granted') return true;
    if (Notification.permission === 'denied') return false;
    return (await Notification.requestPermission()) === 'granted';
  } catch {
    return false;
  }
}

export const notify = (n: NotifyInput) => useNotifications.getState().notify(n);
