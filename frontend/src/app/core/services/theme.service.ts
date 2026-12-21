import { Injectable, signal } from '@angular/core';

export type ThemeChoice = 'light' | 'dark' | 'system';
export type AppliedTheme = 'light' | 'dark';

/** localStorage key. index.html reads the same key before Angular starts, so keep them in step. */
export const THEME_STORAGE_KEY = 'tr_theme';
/** A fresh browser opens in the dark theme; the re-skin made dark the default. */
export const DEFAULT_THEME: ThemeChoice = 'dark';

/**
 * The colour theme. The choice is per browser (localStorage), applied as data-theme on <html>;
 * global.css switches every token from that attribute. "System" follows the device setting and
 * keeps following it while the app is open.
 */
@Injectable({ providedIn: 'root' })
export class ThemeService {
  readonly choice = signal<ThemeChoice>(DEFAULT_THEME);
  // Corrected by apply() in the constructor before anything reads it; a value is needed here
  // because the signal is readonly.
  readonly applied = signal<AppliedTheme>('light');

  private readonly media = typeof window !== 'undefined' && window.matchMedia
    ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  constructor() {
    this.choice.set(this.read());
    this.apply();
    this.media?.addEventListener?.('change', () => { if (this.choice() === 'system') this.apply(); });
  }

  set(choice: ThemeChoice): void {
    this.choice.set(choice);
    try { localStorage.setItem(THEME_STORAGE_KEY, choice); } catch { /* private mode: still applies */ }
    this.apply();
  }

  /** Resolved value of a CSS token for code that cannot use var() (chart.js draws on a canvas). */
  cssVar(name: string, fallback = ''): string {
    if (typeof document === 'undefined') return fallback;
    const v = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    return v || fallback;
  }

  private read(): ThemeChoice {
    try {
      const v = localStorage.getItem(THEME_STORAGE_KEY);
      if (v === 'light' || v === 'dark' || v === 'system') return v;
    } catch { /* ignore */ }
    return DEFAULT_THEME;
  }

  private apply(): void {
    const c = this.choice();
    const t: AppliedTheme = c === 'system' ? (this.media?.matches ? 'dark' : 'light') : c;
    this.applied.set(t);
    if (typeof document !== 'undefined') {
      document.documentElement.setAttribute('data-theme', t);
      document.querySelector('meta[name="theme-color"]')?.setAttribute('content', t === 'light' ? '#ffffff' : '#05080f');
    }
  }
}
