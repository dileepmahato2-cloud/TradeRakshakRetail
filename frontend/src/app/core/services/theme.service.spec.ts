import { THEME_STORAGE_KEY, ThemeService, withAlpha } from './theme.service';

/**
 * The three themes and how the rest of the app reads them. High contrast is a dark theme: the
 * charts once asked "=== 'dark'" and would have drawn a white chart inside a black screen.
 */
describe('ThemeService', () => {
  let saved: string | null;
  beforeEach(() => { saved = localStorage.getItem(THEME_STORAGE_KEY); localStorage.removeItem(THEME_STORAGE_KEY); });
  afterEach(() => {
    if (saved === null) localStorage.removeItem(THEME_STORAGE_KEY); else localStorage.setItem(THEME_STORAGE_KEY, saved);
    document.documentElement.setAttribute('data-theme', 'dark');
  });

  it('opens in the dark theme when nothing is saved', () => {
    const t = new ThemeService();
    expect(t.choice()).toBe('dark');
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark');
  });

  it('applies and remembers high contrast, and counts it as dark', () => {
    const t = new ThemeService();
    t.set('contrast');
    expect(document.documentElement.getAttribute('data-theme')).toBe('contrast');
    expect(localStorage.getItem(THEME_STORAGE_KEY)).toBe('contrast');
    expect(t.isDark()).toBeTrue();
    expect(new ThemeService().choice()).toBe('contrast');
  });

  it('counts light as not dark', () => {
    const t = new ThemeService();
    t.set('light');
    expect(t.isDark()).toBeFalse();
  });

  it('ignores an unknown saved or requested theme', () => {
    localStorage.setItem(THEME_STORAGE_KEY, 'neon');
    const t = new ThemeService();
    expect(t.choice()).toBe('dark');
    t.set('neon' as any);
    expect(t.choice()).toBe('dark');
  });

  it('gives charts a complete palette', () => {
    const p = new ThemeService().chartPalette();
    for (const k of ['bg', 'text', 'grid', 'border', 'cross', 'up', 'down', 'line', 'areaTop', 'areaBottom', 'volUp', 'volDown'] as const) {
      expect(p[k]).withContext(k).toBeTruthy();
    }
  });

  it('adds an alpha to hex and rgb colours', () => {
    expect(withAlpha('#2dd4bf', .35)).toBe('rgba(45,212,191,0.35)');
    expect(withAlpha('rgb(251 113 133)', .1)).toBe('rgba(251,113,133,0.1)');
    expect(withAlpha('red', .5)).toBe('red');
  });
});
