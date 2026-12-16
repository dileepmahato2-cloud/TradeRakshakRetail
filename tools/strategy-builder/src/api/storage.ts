// What the browser keeps: an unsaved new strategy, the notification inbox and its settings. Strategies,
// runs and sessions live on the server. Falls back to memory when storage is unavailable.

const ROOT = 'traderakshak.sb.v2.';
let PREFIX = ROOT;

/** Two people using one browser must not see each other's drafts and notifications. */
export function setStorageOwner(owner: string | undefined): void { PREFIX = owner ? `${ROOT}${owner}.` : ROOT; }
const memory = new Map<string, string>();

function backend(): Storage | null {
  try {
    const s = window.localStorage;
    const probe = `${ROOT}probe`;
    s.setItem(probe, '1');
    s.removeItem(probe);
    return s;
  } catch {
    return null;
  }
}

const store = typeof window !== 'undefined' ? backend() : null;

export const storageMode: 'browser' | 'memory' = store ? 'browser' : 'memory';

export function load<T>(key: string, fallback: T): T {
  try {
    const raw = store ? store.getItem(PREFIX + key) : memory.get(PREFIX + key) ?? null;
    return raw ? (JSON.parse(raw) as T) : fallback;
  } catch {
    return fallback;
  }
}

/** Returns false when the write did not fit (quota exceeded). */
export function save<T>(key: string, value: T): boolean {
  const raw = JSON.stringify(value);
  try {
    if (store) store.setItem(PREFIX + key, raw);
    else memory.set(PREFIX + key, raw);
    return true;
  } catch {
    memory.set(PREFIX + key, raw);
    return false;
  }
}

export function remove(key: string): void {
  try { store?.removeItem(PREFIX + key); } catch { /* ignore */ }
  memory.delete(PREFIX + key);
}
