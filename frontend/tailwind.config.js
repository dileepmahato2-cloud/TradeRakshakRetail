/** @type {import('tailwindcss').Config} */
const colors = require('tailwindcss/colors');
const plugin = require('tailwindcss/plugin');

/** A colour that resolves to a design token and still honours opacity modifiers (bg-navy/60). */
const token = name => `rgb(var(--${name}-rgb) / <alpha-value>)`;
/** A themed Tailwind shade: dark keeps Tailwind's value, light gets the mapped one. */
const shade = (family, s) => `rgb(var(--tw-${family}-${s}) / <alpha-value>)`;

const rgbTriplet = hex => {
  const h = hex.replace('#', '');
  return [0, 2, 4].map(i => parseInt(h.slice(i, i + 2), 16)).join(' ');
};

// Status families. On the dark theme their light shades (100-400) are text and their dark shades
// (800-950) are panel backgrounds. On white that reverses: text needs the deep shade and a panel
// the pale one. 500-700 are fills and lines that read on both, so they are left alone.
const FAMILIES = ['red', 'orange', 'amber', 'yellow', 'lime', 'green', 'emerald', 'teal', 'cyan', 'sky',
                  'blue', 'indigo', 'violet', 'purple', 'fuchsia', 'pink', 'rose'];
const LIGHT_SHADE = { 50: 900, 100: 900, 200: 800, 300: 700, 400: 700, 800: 100, 900: 50, 950: 50 };
// Yellow, amber, orange and lime are bright even at 700, which misses AA on tinted light panels.
const WARM = ['yellow', 'amber', 'orange', 'lime'];

// Slate: 700-950 are the surface tokens (below). 50-500 are text on dark; on white they become the
// readable greys. 600 is used for both text and fills and already works on white.
const SLATE_LIGHT = { 50: '#0f172a', 100: '#0f172a', 200: '#1e293b', 300: '#334155', 400: '#56657a', 500: '#5a687d' };
// Dark: Tailwind's 500 is too dim for text on the terminal surfaces (3.5:1), so it takes the
// theme's faint text grey. High contrast lifts them again in global.css.
const SLATE_DARK = { 500: '#8a9cb6' };

function themedPalette() {
  const dark = {}, light = {}, extend = {};
  for (const f of FAMILIES) {
    extend[f] = { ...colors[f] };
    for (const [s, to] of Object.entries(LIGHT_SHADE)) {
      dark[`--tw-${f}-${s}`] = rgbTriplet(colors[f][s]);
      light[`--tw-${f}-${s}`] = rgbTriplet(colors[f][WARM.includes(f) && to === 700 ? 800 : to]);
      extend[f][s] = shade(f, s);
    }
  }
  for (const [s, hex] of Object.entries(SLATE_LIGHT)) {
    dark[`--tw-slate-${s}`] = rgbTriplet(SLATE_DARK[s] || colors.slate[s]);
    light[`--tw-slate-${s}`] = rgbTriplet(hex);
  }
  return { dark, light, extend };
}
const palette = themedPalette();

// Tailwind's text-white means "the strongest text" on this dark UI, except on a filled control
// (a blue or green button, a red badge), where it must stay white in both themes.
// Whole class names only: "hover:bg-blue-600" is not a fill until hovered.
const fillClass = c => [`.${c}`, `[class^="${c}/"]`, `[class*=" ${c}/"]`];
const FILLS = FAMILIES.flatMap(f => [500, 600, 700].flatMap(s => fillClass(`bg-${f}-${s}`)))
  .concat(fillClass('bg-slate-600'))
  .concat(['[class^="bg-gradient"]', '[class*=" bg-gradient"]', '.btn-primary', '.btn-danger', '.btn-gold',
          '.btn-blue', '.btn-green', '.btn-success']);

module.exports = {
  content: ['./src/**/*.{html,ts}'],
  theme: {
    extend: {
      colors: {
        // Design tokens from src/assets/styles/global.css.
        navy:  token('bg'),
        card:  token('surface'),
        gold:  token('accent'),
        // The dark slate shades are the app's surfaces and lines, so they follow the tokens too;
        // the lighter shades are text colours and follow the theme through --tw-slate-*.
        slate: {
          ...colors.slate,
          ...Object.fromEntries(Object.keys(SLATE_LIGHT).map(s => [s, shade('slate', s)])),
          700: token('slate-700'),
          800: token('surface-raised'),
          900: token('surface-sunken'),
          950: token('bg-deep'),
        },
        ...palette.extend,
      },
      fontFamily: {
        sans: ['Inter', 'system-ui', '-apple-system', 'Segoe UI', 'Roboto', 'sans-serif'],
      },
    }
  },
  plugins: [
    plugin(({ addBase }) => {
      addBase({
        ':root': palette.dark,
        ':root[data-theme="light"]': palette.light,
        [`:root[data-theme="light"] .text-white:not(${FILLS.join('):not(')})`]: { color: 'var(--text)' },
        [`:root[data-theme="light"] .hover\\:text-white:hover:not(${FILLS.join('):not(')})`]: { color: 'var(--text)' },
        ':root[data-theme="light"] .placeholder-slate-500::placeholder, :root[data-theme="light"] .placeholder-slate-400::placeholder':
          { color: '#8a96a8' },
      });
    }),
  ]
};
