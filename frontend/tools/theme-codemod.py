"""
Light-theme codemod for TradeRakshak's frontend.

Every hard-coded colour in a CSS declaration (component `styles`, inline `style="..."`,
`[style.x]` / `[ngStyle]` bindings, global.css) is rewritten as

    var(--<role>-<hex>, <original>)

so the dark theme renders exactly as before (the variable is undefined there and the fallback
is the original colour), and the light theme supplies a counterpart computed from the colour and
its role:

    tx  text (color, fill, caret)       light: darkened until it reads on white (>= 4.5:1)
    bg  background                      light: dark panels become a pale tint of the same hue
    bd  border / outline / stroke       light: dark lines become a soft line of the same hue

White text sitting on a saturated background in the same rule or style attribute (a filled
button, a coloured badge) is left alone: it must stay white in both themes.

Usage:  python tools/theme-codemod.py [--write]
Writes src/assets/styles/theme-light-map.css (the light counterparts) when --write is given.
Idempotent: colours already wrapped are skipped.
"""
import colorsys
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / 'src'
OUT_CSS = SRC / 'assets' / 'styles' / 'theme-light-map.css'
WRITE = '--write' in sys.argv

HEX = r'#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{3})\b'
HEX_RE = re.compile(r'(?<![\w-])(' + HEX + r')')

TEXT_PROPS = {'color', 'fill', 'caret-color', '-webkit-text-fill-color', 'text-decoration-color'}
BG_PROPS = {'background', 'background-color', 'background-image'}
BORDER_PROPS = {'border', 'border-color', 'border-top', 'border-bottom', 'border-left', 'border-right',
                'border-top-color', 'border-bottom-color', 'border-left-color', 'border-right-color',
                'outline', 'outline-color', 'stroke', 'column-rule', 'border-block-end', 'border-inline-start'}


def role_of(prop: str):
    p = re.sub(r'([a-z])([A-Z])', r'\1-\2', prop.strip()).lower()
    if p in TEXT_PROPS:
        return 'tx'
    if p in BG_PROPS:
        return 'bg'
    if p in BORDER_PROPS:
        return 'bd'
    return None


def norm(h: str) -> str:
    h = h.lower().lstrip('#')
    if len(h) == 3:
        h = ''.join(c * 2 for c in h)
    return h


def rgb(h):
    return tuple(int(h[i:i + 2], 16) / 255 for i in (0, 2, 4))


def to_hex(r, g, b):
    return '#%02x%02x%02x' % tuple(max(0, min(255, round(c * 255))) for c in (r, g, b))


def lum(c):
    def ch(v):
        return v / 12.92 if v <= 0.03928 else ((v + 0.055) / 1.055) ** 2.4
    r, g, b = c
    return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)


def contrast(a, b):
    la, lb = lum(a), lum(b)
    hi, lo = max(la, lb), min(la, lb)
    return (hi + 0.05) / (lo + 0.05)


WHITE = (1, 1, 1)
LIGHT_SURFACE = rgb('f4f7fb')


def hls(h):
    r, g, b = rgb(h)
    return colorsys.rgb_to_hls(r, g, b)


def from_hls(h, l, s):
    return to_hex(*colorsys.hls_to_rgb(h, l, s))


def saturated_mid(h: str) -> bool:
    """A filled colour that carries white text: a button, a badge, a bar."""
    hh, l, s = hls(h)
    return s > 0.35 and 0.25 <= l <= 0.62


def light_value(role: str, h: str):
    """The light-theme counterpart, or None when the original already works on white."""
    hh, l, s = hls(h)
    r, g, b = rgb(h)
    chroma = max(r, g, b) - min(r, g, b)
    hsv_s = chroma / max(r, g, b) if max(r, g, b) else 0
    # Slate and blue-grey shades are text or surface colours, not hues: they map to tokens.
    neutral = chroma < 0.12 or (role == 'tx' and l > 0.5 and hsv_s < 0.36 and 0.52 <= hh <= 0.64)
    if role == 'tx':
        c = rgb(h)
        if contrast(c, LIGHT_SURFACE) >= 4.6:
            return None
        if neutral or s < 0.25:
            if l > 0.88:
                return 'var(--text)'
            if l > 0.72:
                return 'var(--text-2)'
            return 'var(--text-muted)'
        # A tint on dark: keep the hue, deepen until it reads on white.
        s2 = min(max(s, 0.5), 0.72)
        l2 = min(l, 0.45)
        while l2 > 0.05 and contrast(rgb(norm(from_hls(hh, l2, s2))), LIGHT_SURFACE) < 4.8:
            l2 -= 0.01
        return from_hls(hh, l2, s2)
    if role == 'bg':
        if l >= 0.62:
            return None
        if saturated_mid(h):
            return None
        if neutral:
            if l < 0.045:
                return 'var(--bg)'
            if l < 0.075:
                return 'var(--surface-sunken)'
            if l < 0.13:
                return 'var(--surface)'
            return 'var(--surface-raised)'
        return from_hls(hh, 0.955, min(s, 0.75))
    if role == 'bd':
        if l >= 0.55:
            return None
        if neutral:
            return 'var(--border-strong)' if l > 0.2 else 'var(--border)'
        if saturated_mid(h) and l >= 0.33:
            return None
        return from_hls(hh, 0.78, min(s, 0.7))
    return None


# ── Rewriting ─────────────────────────────────────────────────────────────────

used = {}  # (role, hex6) -> light value or None
stats = {'wrapped': 0, 'kept_white_on_fill': 0}

DECL_RE = re.compile(r'(?<![\w-])(-?[a-z][a-z-]*)(\s*:\s*)([^;{}"`]*)')


def wrap_value(role, value):
    def rep(m):
        start = m.start()
        before = value[max(0, start - 40):start]
        if re.search(r'var\(--(?:tx|bg|bd)-[0-9a-f]{6},\s*$', before):
            return m.group(0)
        h6 = norm(m.group(1))
        lv = light_value(role, h6)
        used.setdefault((role, h6), lv)
        stats['wrapped'] += 1
        return 'var(--%s-%s, %s)' % (role, h6, m.group(1))
    value = HEX_RE.sub(rep, value)
    if role == 'bg':
        value = RGBA_RE.sub(rep_rgba, value)
    return value


# Dark translucent panels (rgba(15,23,42,.72)) get the same treatment as dark hex backgrounds.
# Pure black is left alone: it is a modal backdrop or a shade, dark on purpose in both themes.
RGBA_RE = re.compile(r'(?<![\w-])rgba\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*([\d.]+)\s*\)')


def rgba_light(h6: str, alpha: str):
    lv = light_value('bg', h6)
    if lv is None:
        return None
    tok = re.fullmatch(r'var\(--([a-z-]+)\)', lv)
    if tok:
        return 'rgb(var(--%s-rgb) / %s)' % (tok.group(1), alpha)
    r, g, b = (int(lv[i:i + 2], 16) for i in (1, 3, 5))
    return 'rgb(%d %d %d / %s)' % (r, g, b, alpha)


def rep_rgba(m):
    r, g, b, a = int(m.group(1)), int(m.group(2)), int(m.group(3)), m.group(4)
    if max(r, g, b) >= 70 or (r, g, b) == (0, 0, 0):
        return m.group(0)
    before = m.string[max(0, m.start() - 40):m.start()]
    if re.search(r'var\(--bga-[0-9a-f]{6}-\d+,\s*$', before):
        return m.group(0)
    h6 = '%02x%02x%02x' % (r, g, b)
    key = '%s-%d' % (h6, round(float(a) * 100))
    stats['wrapped'] += 1
    return 'var(--bga-%s, %s)' % (key, m.group(0))


def block_has_fill(block: str) -> bool:
    for m in DECL_RE.finditer(block):
        if role_of(m.group(1)) != 'bg':
            continue
        v = m.group(3)
        if re.search(r'var\(--(primary|primary-grad|primary-grad-hover|success|danger|warning|accent|brand-grad)\)', v):
            return True
        for hx in re.findall(HEX, v):
            if saturated_mid(norm(hx)):
                return True
    return False


def rewrite_block(block: str) -> str:
    fill = block_has_fill(block)

    def rep(m):
        prop, sep, value = m.group(1), m.group(2), m.group(3)
        role = role_of(prop)
        if not role or not (HEX_RE.search(value) or (role == "bg" and RGBA_RE.search(value))):
            return m.group(0)
        if role == 'tx' and fill:
            # Text on a filled control was chosen against that fill, which keeps its colour in
            # both themes - so the text keeps its colour too (undoing any earlier wrap).
            stats['kept_white_on_fill'] += 1
            return prop + sep + re.sub(r'var\(--tx-[0-9a-f]{6},\s*(' + HEX + r')\)', r'\1', value)
        return prop + sep + wrap_value(role, value)
    return DECL_RE.sub(rep, block)


def rewrite_css(css: str, skip_root=False) -> str:
    out, pos = [], 0
    for m in re.finditer(r'\{([^{}]*)\}', css):
        out.append(css[pos:m.start()])
        prefix = css[max(0, m.start() - 80):m.start()]
        if skip_root and re.search(r':root\s*$', prefix):
            out.append(m.group(0))
        else:
            out.append('{' + rewrite_block(m.group(1)) + '}')
        pos = m.end()
    out.append(css[pos:])
    return ''.join(out)


STYLE_BIND_RE = re.compile(r'\[style\.([a-zA-Z-]+)\]="([^"]*)"')
NGSTYLE_KEY_RE = re.compile(r"'([a-z-]+)'\s*:\s*([^,}]*)")


def rewrite_template(tpl: str) -> str:
    # style="..." attributes
    tpl = re.sub(r'(?<![\w.\[])style="([^"]*)"', lambda m: 'style="' + rewrite_block(m.group(1)) + '"', tpl)

    # [style.color]="cond ? '#22c55e' : '#ef4444'"
    def bind(m):
        role = role_of(m.group(1))
        if not role:
            return m.group(0)
        return '[style.%s]="%s"' % (m.group(1), wrap_value(role, m.group(2)))
    tpl = STYLE_BIND_RE.sub(bind, tpl)

    # [ngStyle]="{'color': '#fff', ...}"
    def ng(m):
        inner = NGSTYLE_KEY_RE.sub(
            lambda k: k.group(0) if not role_of(k.group(1)) else
            "'%s': %s" % (k.group(1), wrap_value(role_of(k.group(1)), k.group(2))), m.group(1))
        return '[ngStyle]="' + inner + '"'
    tpl = re.sub(r'\[ngStyle\]="([^"]*)"', ng, tpl)
    return tpl


METHOD_RE = re.compile(r'\n  (?:(?:private|public|protected|readonly)\s+)*([A-Za-z_]\w*)\s*\([^)]*\)\s*(?::\s*[^{=]+)?\{')


def method_spans(text):
    """(name, body_start, body_end) for class methods indented two spaces."""
    for m in METHOD_RE.finditer(text):
        depth, i = 1, m.end()
        while i < len(text) and depth:
            c = text[i]
            if c == '{':
                depth += 1
            elif c == '}':
                depth -= 1
            i += 1
        yield m.group(1), m.end(), i


# Helpers whose role the template does not reveal to the automatic pass ({{ }} inside a style
# attribute, several roles at once, object properties). A status colour shown as text and as a
# border takes the text role: the darker light-theme value also reads well as a line.
MANUAL_METHODS = {
    'stock-tracker.component.ts': {'jobStatusColor': 'tx', 'pipelineStageColor': 'tx', 'sourceLabel': 'tx',
                                   'vbOrderBg': 'bg', 'vbOrderFg': 'tx'},
    'data-management.component.ts': {'batchBorderColor': 'tx', 'indexBorderColor': 'tx', 'jobColor': 'tx'},
    'stock-ranking.component.ts': {'scoreStroke': 'tx'},
    'strategy-tester.component.ts': {'tiles': 'tx'},
}
# Plain modules returning {color: '#..'} objects that templates bind as text colour.
OBJECT_COLOR_FILES = {'data-status.ts'}


def rewrite_color_methods(text: str, filename: str = '') -> str:
    """Colour helpers: a method whose template use is [style.color]="name(...)" etc."""
    tpl = ''.join(re.findall(r'template\s*:\s*`([^`]*)`', text, flags=re.S))
    roles = {k: {v} for k, v in MANUAL_METHODS.get(filename, {}).items()}
    for prop, expr in STYLE_BIND_RE.findall(tpl):
        role = role_of(prop)
        if not role:
            continue
        for name in re.findall(r'([A-Za-z_]\w*)\(', expr):
            roles.setdefault(name, set()).add(role)
    roles.update({k: {v} for k, v in MANUAL_METHODS.get(filename, {}).items()})
    out, pos = [], 0
    for name, start, end in method_spans(text):
        if start < pos:
            continue  # nested in a method already handled
        r = roles.get(name)
        if not r or len(r) != 1:
            continue
        role = next(iter(r))
        # A helper also called from code (a chart, a canvas) must keep plain colours.
        if name not in MANUAL_METHODS.get(filename, {}) and re.search(r'this\.' + name + r'\(', text):
            print('   skipped (also used in code):', name)
            continue
        body = text[start:end]
        new = re.sub(r"'(" + HEX + r")'", lambda m: "'" + wrap_value(role, m.group(1)) + "'", body)
        new = re.sub(r"'(\d+px solid )(" + HEX + r")'",
                     lambda m: "'" + m.group(1) + wrap_value('bd', m.group(2)) + "'", new)
        out.append(text[pos:start]); out.append(new); pos = end
    out.append(text[pos:])
    return ''.join(out)


def rewrite_ts(text: str, filename: str = '') -> str:
    # styles: [`...`, `...`]
    def styles(m):
        return re.sub(r'`([^`]*)`', lambda b: '`' + rewrite_css(b.group(1)) + '`', m.group(0))
    text = re.sub(r'styles\s*:\s*\[\s*(?:`[^`]*`\s*,?\s*)+\]', styles, text, flags=re.S)
    text = rewrite_color_methods(text, filename)
    if filename in OBJECT_COLOR_FILES:
        text = re.sub(r"(\bcolor:\s*')(" + HEX + r")'", lambda m: m.group(1) + wrap_value('tx', m.group(2)) + "'", text)
    # template: `...`
    text = re.sub(r'(template\s*:\s*`)([^`]*)(`)', lambda m: m.group(1) + rewrite_template(m.group(2)) + m.group(3),
                  text, flags=re.S)
    return text


changed = []
for path in sorted(SRC.rglob('*')):
    if path.suffix not in {'.ts', '.html', '.css'} or path.name.endswith('.spec.ts'):
        continue
    if path == OUT_CSS:
        continue
    text = path.read_text(encoding='utf-8')
    if path.suffix == '.ts':
        new = rewrite_ts(text, path.name)
    elif path.suffix == '.html':
        new = rewrite_template(text)
    else:
        new = rewrite_css(text, skip_root=True)
    if new != text:
        changed.append(path.relative_to(ROOT))
        if WRITE:
            path.write_text(new, encoding='utf-8', newline='')

# The map covers every wrapped colour in the source, not just this run's, so re-running is safe.
everything = set(used)
for path in SRC.rglob('*'):
    if path.suffix in {'.ts', '.html', '.css'} and path != OUT_CSS:
        for role, h6 in re.findall(r'var\(--(tx|bg|bd)-([0-9a-f]{6}),', path.read_text(encoding='utf-8')):
            everything.add((role, h6))
lines = []
translucent = set()
for path in SRC.rglob('*'):
    if path.suffix in {'.ts', '.html', '.css'} and path != OUT_CSS:
        translucent.update(re.findall(r'var\(--bga-([0-9a-f]{6})-(\d+),', path.read_text(encoding='utf-8')))
for h6, pct in sorted(translucent):
    lv = rgba_light(h6, '%.2f' % (int(pct) / 100))
    if lv is not None:
        lines.append('  --bga-%s-%s: %s;' % (h6, pct, lv))
for role, h6 in sorted(everything):
    lv = light_value(role, h6)
    if lv is not None:
        lines.append('  --%s-%s: %s;' % (role, h6, lv))
css = ('/* GENERATED by tools/theme-codemod.py - light-theme counterparts of colours written directly in\n'
       '   components. Dark theme needs nothing here: each var() falls back to the original colour.\n'
       '   Re-run the tool after adding colours; edit a line by hand only to correct a computed value. */\n'
       ':root[data-theme="light"] {\n' + '\n'.join(lines) + '\n}\n')
if WRITE:
    OUT_CSS.write_text(css, encoding='utf-8', newline='\n')

print('files changed:', len(changed))
for c in changed:
    print('  ', c)
print('colours wrapped:', stats['wrapped'], '| white kept on fills:', stats['kept_white_on_fill'],
      '| distinct (role,colour):', len(used), '| light overrides:', len(lines))
if '--show' in sys.argv:
    print(css)
