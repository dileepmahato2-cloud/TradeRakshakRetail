/** Phase 6 colour signals (design section 8). Every chip carries its text: colour is never the only signal. */
export const STATUS_LABEL: Record<string, string> = {
  NEW: 'New', ASSIGNED: 'Assigned', IN_PROGRESS: 'In progress', WAITING_ON_USER: 'Waiting on you', RESOLVED: 'Resolved',
  CLOSED: 'Closed', REOPENED: 'Reopened', SUBMITTED: 'Submitted', UNDER_REVIEW: 'Under review', PLANNED: 'Planned',
  RELEASED: 'Released', DECLINED: 'Declined'
};
export const PRIORITY_LABEL: Record<string, string> = { P1: 'P1 Critical', P2: 'P2 High', P3: 'P3 Medium', P4: 'P4 Low' };

export function statusTone(s: string): string {
  switch (s) {
    case 'NEW': case 'ASSIGNED': case 'SUBMITTED': return 'blue';
    case 'IN_PROGRESS': case 'UNDER_REVIEW': return 'amber';
    case 'WAITING_ON_USER': case 'PLANNED': return 'purple';
    case 'RESOLVED': case 'RELEASED': return 'green';
    case 'REOPENED': case 'DECLINED': return 'red';
    default: return 'grey';
  }
}
export function priorityTone(p: string): string { return p === 'P1' ? 'red' : p === 'P2' ? 'amber' : p === 'P3' ? 'blue' : 'grey'; }

/** "1 h 05 m left", "12 m over", "paused". */
export function timeLeft(r: any): string {
  if (!r) return '';
  if (r.paused) return 'paused';
  if (r.minutes_left == null) return '—';
  const m = Math.abs(Number(r.minutes_left)), h = Math.floor(m / 60), mm = m % 60;
  const t = h >= 24 ? `${Math.floor(h / 24)} d ${h % 24} h` : h ? `${h} h ${String(mm).padStart(2, '0')} m` : `${mm} m`;
  return Number(r.minutes_left) < 0 ? `${t} over` : `${t} left`;
}

export const CHIP_CSS = `
  .chip{display:inline-flex;align-items:center;gap:4px;font-size:11.5px;font-weight:700;line-height:1;padding:4px 8px;border-radius:999px;white-space:nowrap;border:1px solid transparent}
  .chip.red{background:#DC2626;color:#fff}.chip.amber{background:#D97706;color:#fff}.chip.green{background:#16A34A;color:#fff}
  .chip.blue{background:#2563EB;color:#fff}.chip.purple{background:#7C3AED;color:#fff}.chip.grey{background:#64748B;color:#fff}
`;
