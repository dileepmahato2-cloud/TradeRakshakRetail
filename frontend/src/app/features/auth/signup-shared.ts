/** Small helpers shared by the Register and Book a demo forms. */

/** A random id kept in this browser, so the server can limit tries per device. Not personal data. */
export function deviceId(): string {
  try {
    let id = localStorage.getItem('tr_device');
    if (!id) {
      const b = new Uint8Array(12);
      crypto.getRandomValues(b);
      id = Array.from(b, x => x.toString(16).padStart(2, '0')).join('');
      localStorage.setItem('tr_device', id);
    }
    return id;
  } catch { return ''; }
}

export const EMAIL_RE = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;

/** 10 digits starting 6-9; +91 or 91 in front and spaces are allowed. */
export function cleanMobile(v: string): string {
  let d = (v || '').replace(/[\s-]/g, '');
  if (d.startsWith('+91')) d = d.slice(3); else if (d.length === 12 && d.startsWith('91')) d = d.slice(2);
  return d;
}
export function mobileOk(v: string): boolean { return /^[6-9]\d{9}$/.test(cleanMobile(v)); }

/** Same rules as the server: 8+ characters, upper, lower, number. */
export function passwordProblem(p: string): string {
  if (!p || p.length < 8) return 'Use at least 8 characters.';
  if (!/[A-Z]/.test(p)) return 'Add an upper-case letter.';
  if (!/[a-z]/.test(p)) return 'Add a lower-case letter.';
  if (!/\d/.test(p)) return 'Add a number.';
  return '';
}

/** 0-4 and a word, for the strength bar (the word goes with the colour). */
export function strength(p: string): { score: number; word: string } {
  let s = 0;
  if (p.length >= 8) s++;
  if (/[A-Z]/.test(p) && /[a-z]/.test(p)) s++;
  if (/\d/.test(p)) s++;
  if (p.length >= 12 || /[^A-Za-z0-9]/.test(p)) s++;
  if (passwordProblem(p)) s = Math.min(s, 1);
  return { score: s, word: ['Too weak', 'Weak', 'Fair', 'Good', 'Strong'][s] };
}

/** The server's message, or a plain fallback. */
export function errText(err: any, fallback = 'Something went wrong. Please try again.'): string {
  return err?.error?.message || fallback;
}
