import { Injectable, computed, signal } from '@angular/core';

export type ThemeChoice = 'light' | 'dark' | 'contrast' | 'system';
export type AppliedTheme = 'light' | 'dark' | 'contrast';

/** localStorage key. assets/js/theme-init.js reads the same key before Angular starts, so keep them in step. */
export const THEME_STORAGE_KEY = 'tr_theme';
/** A fresh browser opens in the dark trading-terminal theme. */
export const DEFAULT_THEME: ThemeChoice = 'dark';
export const THEME_CHOICES: ThemeChoice[] = ['dark', 'light', 'contrast', 'system'];

/** Colours a canvas chart needs, read from the active theme's tokens. */
export interface ChartPalette {
  bg: string; text: string; grid: string; border: string; cross: string;
  up: string; down: string; line: string; warn: string; analytics: string;
  areaTop: string; areaBottom: string; volUp: string; volDown: string;
}

/**
 * The colour theme. The choice is per browser (localStorage), applied as data-theme on <html>;
 * global.css switches every token from that attribute. "System" follows the device setting and
 * keeps following it while the app is open. High contrast is a dark theme with stronger text,
 * lines and focus, so code that only asks "dark or light?" should use isDark().
 */
@Injectable({ providedIn: 'root' })
export class ThemeService {
  readonly choice = signal<ThemeChoice>(DEFAULT_THEME);
  // Corrected by apply() in the constructor before anything reads it; a value is needed here
  // because the signal is readonly.
  readonly applied = signal<AppliedTheme>('dark');
  /** True for the dark and high-contrast themes. */
  readonly isDark = computed(() => this.applied() !== 'light');

  private readonly media = typeof window !== 'undefined' && window.matchMedia
    ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  constructor() {
    this.choice.set(this.read());
    this.apply();
    this.media?.addEventListener?.('change', () => { if (this.choice() === 'system') this.apply(); });
  }

  set(choice: ThemeChoice): void {
    if (!THEME_CHOICES.includes(choice)) return;
    this.choice.set(choice);
    try { localStorage.setItem(THEME_STORAGE_KEY, choice); } catch { /* private mode: still applies */ }
    this.apply();
  }

  /** Resolved value of a CSS token for code that cannot use var() (charts draw on a canvas). */
  cssVar(name: string, fallback = ''): string {
    if (typeof document === 'undefined') return fallback;
    const v = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    return v || fallback;
  }

  /** The chart colours of the theme now on screen. Call it again after the theme changes. */
  chartPalette(): ChartPalette {
    const v = (n: string, f: string) => this.cssVar(n, f);
    const up = v('--chart-up', '#2dd4bf'), down = v('--chart-down', '#fb7185'), line = v('--chart-line', '#38bdf8');
    const lines = v('--chart-grid-rgb', '148 163 184');
    return {
      bg: v('--chart-bg', '#131f32'), text: v('--chart-text', '#aabbd0'),
      grid: `rgb(${lines} / ${v('--chart-grid-alpha', '.12')})`, border: `rgb(${lines} / .3)`,
      cross: v('--chart-cross', '#94a3b8'), up, down, line,
      warn: v('--warning', '#fbbf24'), analytics: v('--analytics', '#a78bfa'),
      areaTop: withAlpha(line, .32), areaBottom: withAlpha(line, 0),
      volUp: withAlpha(up, .35), volDown: withAlpha(down, .35),
    };
  }

  private read(): ThemeChoice {
    try {
      const v = localStorage.getItem(THEME_STORAGE_KEY) as ThemeChoice | null;
      if (v && THEME_CHOICES.includes(v)) return v;
    } catch { /* ignore */ }
    return DEFAULT_THEME;
  }

  private apply(): void {
    const c = this.choice();
    const t: AppliedTheme = c === 'system' ? (this.media?.matches ? 'dark' : 'light') : c;
    // The attribute first, so anything reacting to the signal reads the new tokens.
    if (typeof document !== 'undefined') {
      document.documentElement.setAttribute('data-theme', t);
      document.querySelector('meta[name="theme-color"]')?.setAttribute('content',
        t === 'light' ? '#ffffff' : t === 'contrast' ? '#000000' : '#0b1220');
    }
    this.applied.set(t);
  }
}

/** #rrggbb (or rgb()) with an alpha, for chart fills. Anything else is returned unchanged. */
export function withAlpha(colour: string, alpha: number): string {
  const c = colour.trim();
  const hex = c.match(/^#([0-9a-f]{6})$/i);
  if (hex) {
    const n = parseInt(hex[1], 16);
    return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${alpha})`;
  }
  const rgb = c.match(/^rgba?\(([^)]+)\)$/i);
  if (rgb) {
    const p = rgb[1].split(/[ ,/]+/).filter(Boolean).slice(0, 3);
    if (p.length === 3) return `rgba(${p.join(',')},${alpha})`;
  }
  return c;
}
