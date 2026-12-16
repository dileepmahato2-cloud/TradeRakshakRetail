// One-off migration: scopes every rule of src/styles/app.css under .trsb so the module
// cannot restyle the host application. Run: node scripts/scope-css.mjs
import fs from 'node:fs';
import postcss from 'postcss';

const file = 'src/styles/app.css';
let css = fs.readFileSync(file, 'utf8');

// 1. Drop the old token/base header (replaced by src/styles/tokens.css).
const cut = css.indexOf('.num, td.num, .tabular');
css = css.slice(cut);
// 2. Dark-mode special cases become token driven.
css = css.replace(/@media \(prefers-color-scheme: dark\) \{ :root:not\(\[data-theme=light\]\) \.connector \.seg button\.on \{ color: #0d1320; \} \}\n/, '')
  .replace(/:root\[data-theme=dark\] \.connector \.seg button\.on \{ color: #0d1320; \}\n/, '')
  .replace('.connector .seg button.on { color: #fff; }', '.connector .seg button.on { color: var(--accent-ink); }')
  .replace(/var\(--font\)/g, 'inherit')
  .replace(/\b(spin|toast-in|drawer-in|pulse)\b(?=[ ;])/g, (m) => `trsb-${m}`);

const root = postcss.parse(css);
root.walkRules((rule) => {
  if (rule.parent?.type === 'atrule' && /keyframes/.test(rule.parent.name)) return;
  rule.selectors = rule.selectors.map((sel) => {
    const s = sel.trim();
    if (s === 'body' || s === 'html') return '.trsb';
    if (s.startsWith('.trsb')) return s;
    if (s.startsWith('.drawer-back') || s.startsWith('.drawer')) return `.trsb-portal ${s}`;
    return `.trsb ${s}`;
  });
});
root.walkAtRules('keyframes', (at) => { if (!at.params.startsWith('trsb-')) at.params = `trsb-${at.params}`; });
fs.writeFileSync(file, `/* Strategy Builder components. Every rule is scoped under .trsb (see tokens.css for the theme). */\n${root.toString()}`);
console.log('scoped', file);
