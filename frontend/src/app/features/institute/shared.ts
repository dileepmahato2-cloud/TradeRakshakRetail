/** Shared by the People, Mapping and Institutes screens. */
export const PEOPLE_STYLES = `
  .wrap{overflow:auto;max-height:66vh}
  th,td{white-space:nowrap}
  thead th{position:sticky;top:0;background:var(--surface-sunken);z-index:1}
  .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:flex-end}
  .bar label{font-size:12px;color:var(--text-muted)}
  .bar .input{display:block;margin-top:3px;width:auto;min-width:170px}
  .bar input[name=search]{min-width:250px}
  .off{color:var(--text-faint)}
  .empty{position:sticky;left:12px;display:inline-block}
  .secret{font-size:15px;font-weight:700;background:var(--surface-sunken);border:1px solid var(--border-strong);border-radius:6px;padding:3px 9px;user-select:all}
  .tabs{display:flex;gap:6px;flex-wrap:wrap;margin-bottom:14px}
  .tab{border:1px solid var(--border-strong);border-radius:8px;padding:8px 14px;font-size:13px;font-weight:600;color:var(--text-2);background:var(--surface-raised);white-space:nowrap}
  .tab.on{background:var(--primary-soft);border-color:var(--primary);color:var(--text)}
  input[type=checkbox]{width:17px;height:17px;accent-color:var(--primary);cursor:pointer}
`;

export function saveText(name: string, text: string) {
  const url = URL.createObjectURL(new Blob([text], { type: 'text/csv;charset=utf-8' })), a = document.createElement('a');
  a.href = url; a.download = name; a.click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}
