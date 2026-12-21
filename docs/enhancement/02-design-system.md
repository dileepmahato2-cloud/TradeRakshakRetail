# Phase 2 — Design system

Written up 21 December 2026, after the fact: the work was done across the re-skin and phase 5, and this records what exists rather than proposing something new.

## What the system is

One set of semantic tokens in `frontend/src/assets/styles/global.css`, switched by a single attribute on `<html>`. Nothing in a component decides what "dark" means.

```
<html data-theme="dark">   →  global.css serves the dark values
<html data-theme="light">  →  theme-light-map.css overrides them
```

**89 semantic tokens** in `global.css`. The names say the role, never the colour:

| Group | Tokens |
|---|---|
| Surfaces | `--bg-deep` `--bg` `--surface-sunken` `--surface` `--surface-raised` `--surface-hover` `--table-head` `--card-bg` |
| Lines | `--border` `--border-strong` `--focus-ring` |
| Text | `--text` `--text-2` `--text-muted` `--text-faint` |
| Intent | `--primary` `--primary-hover` `--primary-text` `--primary-soft` `--primary-soft-border` `--accent` `--success` `--success-soft` `--danger` `--danger-soft` `--warning` `--warning-soft` |
| Shape | `--radius-sm` `--radius` `--radius-lg` `--shadow-sm` `--shadow` `--shadow-lg` `--shadow-card` |
| Type | `--font-sans` (Inter) `--font-mono` |
| Layout | `--sidebar-w` `--topbar-h` |
| Brand | `--navy` `--gold` `--blue` `--green` `--red` `--primary-grad` `--brand-grad` `--primary-glow` |

## How a literal colour becomes a themed one

`frontend/tools/theme-codemod.py` rewrites a hardcoded hex as a variable whose **fallback is the dark value**:

```
background:#0e7490            →  background:var(--bg-0e7490, #0e7490)
```

`theme-light-map.css` then supplies the light counterpart. This matters: a component that is never visited by the codemod still renders correctly in dark, because the fallback *is* dark. Light is the override, not the base.

Four roles, from how the colour is used:

| Role | Used for | Light counterpart |
|---|---|---|
| `tx` | text | darkened until it reads on white |
| `bg` | fills | lightened |
| `bd` | borders | lightened, but only to a point |
| `bga` | translucent fills | lightened, alpha kept |

### The deliberate exception
`light_value()` returns `None` for a saturated mid-tone — "a filled colour that carries white text" — and `block_has_fill()` leaves the text literal when it sits on such a fill. So a pairing like

```css
background: var(--bg-7f1d1d, #7f1d1d);
color: #fecaca;
```

is **not** a defect. The fill keeps its colour in both themes because white-ish text on it reads either way; mapping only one half of the pair is what would break it. This was mistaken for a bug during phase 5 and corrected before being reported.

A second consequence, recorded in `05-screens.md`: the codemod assumes a border's literal value is the dark one, so a component that ran its own `:host-context([data-theme=dark])` overrides got its light values read as dark and lightened again. `rules/rule-tree.ts` had exactly that and was brought onto the convention — dark values stated literally, the generated map supplying light.

### Running it
```powershell
py tools/theme-codemod.py
```
from `frontend/`, dry by default; `--write` applies. **It is idempotent** — a second run after a write reports `files changed: 0`, which is how phase 5 measured its own completeness: whatever it rewrites is the drift since it last ran.

| Measure | Before phase 5 | After |
|---|---|---|
| Component files out of step | 29 | **0** |
| Unwrapped colours | 83 | **0** |
| Raw declarations | ~140 | 91 |
| Light-map entries | 133 | 125 |

The 51 variables in the map with no current user are intentional: removing one and then re-adding the colour re-creates it with a different generated name.

## The toggle

`core/services/theme.service.ts` — three choices, `light`, `dark` and `system`, stored per browser in `localStorage` under `tr_theme`. The default is **dark**. `system` follows the device and keeps following it while the app is open.

Applied before anything draws by `assets/js/theme-init.js`, a file rather than an inline script so the Content-Security-Policy can stay `script-src 'self'`. `<html>` carries `data-theme="dark"` as the value that script immediately corrects, so a light-theme reader sees no dark flash. `theme-color` on the meta tag follows, so the browser chrome matches on a phone.

For code that cannot use `var()` — chart.js draws on a canvas — `ThemeService.cssVar(name, fallback)` resolves a token at call time.

## Contrast

WCAG 2.2 AA: 4.5:1 for body text, 3:1 for non-text under 1.4.11. The light values are derived rather than hand-picked, which is what keeps them consistent; where a derived value failed, the colour was changed in `global.css` rather than special-cased in a component.

## Rules this phase established

1. **A component never states a theme.** It states a role, or a literal that the codemod turns into a role. One component with its own `:host-context` overrides is one component that will be wrong after the next palette change.
2. **The maps are generated.** After adding a colour, re-run the codemod; do not hand-edit `theme-light-map.css`.
3. **Colour is never the only signal.** Up and down carry an arrow and a sign as well; severity carries a word and an icon.
4. **Tables scroll, they do not collapse.** Every column stays in the row — no column chooser, no detail sub-row.

## Acceptance

- [x] Tokens for both themes, applied from one attribute
- [x] Toggle with light / dark / system, remembered per browser
- [x] Applied before first paint
- [x] Codemod idempotent, 0 files out of step
- [x] Production build clean after each run
- [ ] Seen side by side on a screen — **not done**: the application cannot boot in this shell
