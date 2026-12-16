// File export that works both as a normal web app and inside the Claude artifact viewer,
// where pages cannot start downloads themselves and must ask the host ("downloads" capability).

import { notify } from '../notifications/store';

interface DownloadsApi { save(req: { filename: string; data: string | Blob }): Promise<unknown> }
type Host = { use?: (name: string) => Promise<unknown> };

const framed = (() => { try { return window.self !== window.top; } catch { return true; } })();
export const isFramed = () => framed;

let hostDownloads: Promise<DownloadsApi | null> | null = null;

/** Starts resolving the host capability early so a later click does not wait on it. */
export function prepareDownloads(): void {
  if (hostDownloads) return;
  const host = (window as unknown as { claude?: Host }).claude;
  hostDownloads = host?.use
    ? host.use('downloads').then((d) => (d as DownloadsApi | null) ?? null).catch(() => null)
    : Promise.resolve(null);
}

const withTimeout = <T,>(p: Promise<T>, ms: number, fallback: T) =>
  Promise.race([p, new Promise<T>((r) => setTimeout(() => r(fallback), ms))]);

export async function saveFile(filename: string, content: string, mime: string): Promise<boolean> {
  prepareDownloads();
  const api = framed ? await withTimeout(hostDownloads!, 3000, null) : null;
  if (api) {
    try {
      await api.save({ filename, data: content });
      return true;
    } catch (e) {
      const code = (e as { code?: string }).code;
      if (code !== 'declined') {
        notify({ level: 'error', topic: 'system', inbox: false, title: 'Could not save the file', body: (e as { message?: string }).message ?? code });
      }
      return false;
    }
  }
  if (framed) {
    notify({ level: 'warning', topic: 'system', inbox: false, title: 'Downloads are not available in this view', body: 'Open the app in its own browser tab to export files.' });
    return false;
  }
  const url = URL.createObjectURL(new Blob([content], { type: mime }));
  const a = document.createElement('a');
  a.href = url; a.download = filename; a.rel = 'noopener';
  document.body.appendChild(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
  return true;
}
