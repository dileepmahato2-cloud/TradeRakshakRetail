// Formatting helpers (en-IN conventions: lakh/crore grouping, INR).

const inr0 = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 });
const inr2 = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2 });
const num2 = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 2 });
const int = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 0 });

export const fmtInr = (v: number | null | undefined, decimals = false) =>
  v === null || v === undefined || !Number.isFinite(v) ? '–' : (decimals ? inr2 : inr0).format(v);
export const fmtNum = (v: number | null | undefined) => (v === null || v === undefined || !Number.isFinite(v) ? '–' : num2.format(v));
export const fmtInt = (v: number | null | undefined) => (v === null || v === undefined || !Number.isFinite(v) ? '–' : int.format(v));
export const fmtPct = (v: number | null | undefined, digits = 2) =>
  v === null || v === undefined || !Number.isFinite(v) ? '–' : `${v > 0 ? '+' : ''}${v.toFixed(digits)}%`;
export const fmtPctPlain = (v: number | null | undefined, digits = 1) =>
  v === null || v === undefined || !Number.isFinite(v) ? '–' : `${v.toFixed(digits)}%`;

const dateFmt = new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', year: 'numeric', timeZone: 'UTC' });
const dateTimeFmt = new Intl.DateTimeFormat('en-IN', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', timeZone: 'Asia/Kolkata' });

/** Session dates are UTC-midnight of the IST trading date. */
export const fmtDate = (ts: number | string | null | undefined) => {
  if (ts === null || ts === undefined || ts === '') return '–';
  const d = typeof ts === 'number' ? new Date(ts) : new Date(`${ts}${ts.length === 10 ? 'T00:00:00Z' : ''}`);
  return Number.isNaN(d.getTime()) ? '–' : dateFmt.format(d);
};
/** Wall-clock instants (created/updated) shown in IST. */
export const fmtDateTime = (iso: string | null | undefined) => (iso ? `${dateTimeFmt.format(new Date(iso))} IST` : '–');

export function timeAgo(iso: string): string {
  const s = Math.max(0, (Date.now() - new Date(iso).getTime()) / 1000);
  if (s < 45) return 'just now';
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return fmtDateTime(iso);
}

export const signClass = (v: number | null | undefined) => (!v ? '' : v > 0 ? 'pos' : 'neg');
