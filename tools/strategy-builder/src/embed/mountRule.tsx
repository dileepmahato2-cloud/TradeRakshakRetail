import { createRoot } from 'react-dom/client';
import { RuleBuilder } from '../ui/rules/RuleBuilder';
import { setPortalParent } from '../ui/portal';
import { useApp } from '../store/app';
import { catalogMeta } from '../core/indicators';
import { DEFAULT_LIMITS, emptyRule, ruleText, checkRule, withoutClauses, type RuleDefinition, type RuleLimits } from '../core/rules';
import { catalogForRules, LIBRARY } from '../core/ruleCatalog';
import { conditionText, expressionText } from '../core/conditions';
import { parseFormula } from '../core/formula';
import { clauseScanText, parseScanText, scanText } from '../core/ruleTextParse';
import { parseQuickFilter, QUICK_EXAMPLES, QUICK_HELP } from '../core/quickFilter';
import type { Timeframe } from '../types/strategy';
import tokensCss from '../styles/tokens.css?inline';
import appCss from '../styles/app.css?inline';

export interface RuleBuilderMountOptions {
  value?: RuleDefinition;
  baseTf: Timeframe;
  showUniverse?: boolean;
  theme?: 'light' | 'dark';
  limits?: Partial<RuleLimits>;
  onChange: (next: RuleDefinition) => void;
  /** Judge one filter or bracket on one stock; the host shows the result. Omitted, no debug button appears. */
  onDebug?: (node: unknown) => void;
  /** Put a piece of the scan on the clipboard; the host shows its own "Copied" message. */
  onCopyText?: (text: string) => void;
  /** Widths from the timeframe registry, so only loaded ones are offered. */
  timeframes?: Array<{ code: string; label?: string; usable?: boolean; note?: string; first?: string | null; last?: string | null }>;
  /** Markets a scan may run in; omitted, both are offered. */
  segments?: Array<{ code: string; label?: string; usable?: boolean; note?: string }>;
  /** The simplified Strategy Builder page: the page shows the segment in its own setup sentence and has no plain-English box. */
  simple?: boolean;
}

export interface MountedRuleBuilder {
  /** Replace the rule, timeframe, theme or limits shown (e.g. after loading a saved strategy). */
  update: (patch: Partial<Omit<RuleBuilderMountOptions, 'onChange'>>) => void;
  unmount: () => void;
}

const CSS = `${tokensCss}\n${appCss}\n:host { display: block; }\n.trsb { background: transparent; }\n.rule-builder .fn-help ul { margin: 4px 0; padding-left: 0; list-style: none; }`;

/**
 * Renders the shared rule builder into an element of a non-React page (the Angular Chart and Scanner).
 * Shadow DOM keeps its styles and the page's apart; colours follow the theme passed in.
 */
export function mountRuleBuilder(target: HTMLElement, options: RuleBuilderMountOptions): MountedRuleBuilder {
  if (!useApp.getState().catalog.length) useApp.setState({ catalog: catalogMeta() });
  const shadow = target.shadowRoot ?? target.attachShadow({ mode: 'open' });
  shadow.replaceChildren();
  const style = document.createElement('style');
  style.textContent = CSS;
  const container = document.createElement('div');
  shadow.append(style, container);
  setPortalParent(shadow);
  const root = createRoot(container);
  let state = { value: options.value ?? emptyRule(options.baseTf), baseTf: options.baseTf, showUniverse: !!options.showUniverse, simple: !!options.simple, theme: options.theme ?? 'dark', limits: { ...DEFAULT_LIMITS, ...(options.limits ?? {}) } };
  const render = () => root.render(
    <div className={`trsb trsb-embedded ${state.theme === 'dark' ? 'trsb-dark' : 'trsb-light'}`}>
      <RuleBuilder value={state.value} baseTf={state.baseTf} showUniverse={state.showUniverse} limits={state.limits} onDebug={options.onDebug} onCopyText={options.onCopyText} timeframes={options.timeframes} segments={options.segments} simple={state.simple}
        onChange={(v) => { state = { ...state, value: v }; render(); options.onChange(v); }} />
    </div>,
  );
  render();
  return {
    update: (patch) => {
      // a field left out (or undefined) keeps what is shown
      const given = Object.fromEntries(Object.entries(patch).filter(([, v]) => v !== undefined)) as typeof patch;
      state = { ...state, ...given, limits: given.limits ? { ...state.limits, ...given.limits } : state.limits } as typeof state;
      render();
    },
    unmount: () => root.unmount(),
  };
}

/** Pure helpers the host page uses without the engine worker. */
export const ruleTools = { emptyRule, ruleText, checkRule, withoutClauses, catalog: catalogForRules, conditionText, expressionText, scanText, clauseScanText, parseScanText, quickFilter: (text: string, tf: Timeframe) => parseQuickFilter(text, tf), quickExamples: QUICK_EXAMPLES, quickHelp: QUICK_HELP, checkFormula: (text: string) => { const p = parseFormula(text ?? ''); return p.ok ? { ok: true as const, text: p.text } : { ok: false as const, error: p.error, at: p.at }; }, library: (tf: Timeframe) => LIBRARY.map((l) => ({ key: l.key, name: l.name, description: l.description, rule: l.build(tf) })) };
