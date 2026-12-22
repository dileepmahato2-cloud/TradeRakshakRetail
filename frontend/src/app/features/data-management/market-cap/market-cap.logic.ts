/** Pure helpers for the Market Capitalisation section, kept apart so they are tested without a browser. */

export interface McapSegment {
  code: string;            // NSE_CASH
  exchange: string;
  segment: string;
  label: string;           // "NSE · Cash"
  enabled: boolean;
  mcapReader: string | null;
  validationSource: string | null;
  testPassedAt: string | null;
  note: string | null;
  mcapActive: boolean;
  lastReleased?: string | null;
}

/** Indian grouping, two decimals: 1671945.16 -> "16,71,945.16". Null stays a dash, never zero. */
export function inr(v: number | string | null | undefined, digits = 2): string {
  if (v === null || v === undefined || v === '') return '–';
  const n = typeof v === 'number' ? v : Number(v);
  if (!isFinite(n)) return '–';
  return n.toLocaleString('en-IN', { minimumFractionDigits: digits, maximumFractionDigits: digits });
}

/** Whole numbers (issued shares) in Indian grouping. */
export function inrInt(v: number | string | null | undefined): string {
  return inr(v, 0);
}

export const CATEGORY_LABEL: Record<string, string> = { LARGE: 'Large cap', MID: 'Mid cap', SMALL: 'Small cap' };

export function categoryLabel(c: string | null | undefined): string {
  return c ? (CATEGORY_LABEL[c] ?? c) : 'Not in list';
}

/**
 * Whether a segment can be picked in the selector. A switched-off segment, or one with no market-cap reader,
 * is shown greyed out and requests no data.
 */
export function selectable(s: McapSegment): boolean {
  return !!s.enabled && !!s.mcapReader;
}

/** The small tag beside a segment that cannot be picked. */
export function segmentTag(s: McapSegment): string {
  if (!s.enabled) return 'Disabled';
  if (!s.mcapReader) return 'No market cap';
  return '';
}

/** The first segment that can be picked, so the screen opens on real data. */
export function defaultSegment(list: McapSegment[]): string | null {
  return list.find(selectable)?.code ?? null;
}

/** The server's own message for a refused request; a network failure says so plainly. */
export function errorText(e: any, fallback: string): string {
  // The server answers refusals in two shapes: { errorCode, message } and { error: 'E401', message }.
  const body = e?.error;
  const m = body?.message || (typeof body === 'string' ? body : '');
  const code = body?.errorCode || body?.code || (typeof body?.error === 'string' && /^[A-Z]+-?\d+$/.test(body.error) ? body.error : '');
  if (m) return (code ? code + ': ' : '') + m;
  if (e?.status === 0) return 'The server did not answer. Check the connection and try again.';
  return fallback;
}

/** Query parameters for the list, leaving out empty filters. */
export function listParams(p: { segment: string; date?: string; category?: string; categoryType?: string; search?: string;
                                 sort?: string; page?: number; size?: number }): Record<string, string | number> {
  const out: Record<string, string | number> = { segment: p.segment };
  if (p.date) out['date'] = p.date;
  if (p.category) out['category'] = p.category;
  if (p.category && p.categoryType) out['categoryType'] = p.categoryType;
  if (p.search && p.search.trim()) out['search'] = p.search.trim();
  out['sort'] = p.sort || 'mcap,desc';
  out['page'] = p.page ?? 0;
  out['size'] = p.size ?? 50;
  return out;
}

/** Reads a browser File as base64 (without the data: prefix). */
export function fileToBase64(f: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(String(r.result).replace(/^data:[^,]*,/, ''));
    r.onerror = () => reject(r.error);
    r.readAsDataURL(f);
  });
}
