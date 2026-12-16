// Browser persistence for the mock API. Falls back to memory when storage is unavailable
// (private mode, sandboxed frames). Replace with the real API in production.

const PREFIX = 'traderakshak.sb.v1.';
const memory = new Map<string, string>();

function backend(): Storage | null {
  try {
    const s = window.localStorage;
    const probe = `${PREFIX}probe`;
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
