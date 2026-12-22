// The one rule builder: the Scanner, the Chart's condition markers and alerts all mount this component.
// It is the Strategy Builder's own condition builder in "rule" mode, so a rule is written the same way
// everywhere and judged by the same engine (core/rules.ts).

import { useMemo, useState } from 'react';
import type { Timeframe, TreeNode } from '../../types/strategy';
import {
  BuilderMode, ConditionBuilder, CopyTextCtx, DebugCtx, SegmentsCtx, SimpleCtx, TimeframesCtx,
  type RuleSegment, type SegmentChoice, type TimeframeChoice,
} from '../wizard/ConditionBuilder';
import { checkRule, ruleText, type RuleDefinition, type RuleLimits, DEFAULT_LIMITS } from '../../core/rules';
import { UNIVERSE_LABEL } from '../../core/universe';
import { countEnabled } from '../../core/conditions';

export interface RuleBuilderProps {
  value: RuleDefinition;
  /** The candles the rule is judged on: the chart's timeframe, or the scan's. */
  baseTf: Timeframe;
  onChange: (next: RuleDefinition) => void;
  /** Show the Base Filter universe (scans); a chart judges one stock. */
  showUniverse?: boolean;
  limits?: RuleLimits;
  /** Judge one filter or bracket on one stock. Omitted, no debug button is drawn. */
  onDebug?: (node: TreeNode) => void;
  /** Put a piece of the scan on the clipboard. Omitted, no copy button is drawn. */
  onCopyText?: (text: string) => void;
  /** The widths from the timeframe registry. Omitted, every width the engine knows is offered. */
  timeframes?: TimeframeChoice[];
  /** The markets a scan may run in. Omitted, both are offered. */
  segments?: SegmentChoice[];
  /** The simplified page: the segment is chosen in the page's setup sentence, and there is no plain-English box. */
  simple?: boolean;
}

export function RuleBuilder({ value, baseTf, onChange, showUniverse = false, limits = DEFAULT_LIMITS, onDebug, onCopyText, timeframes, segments, simple = false }: RuleBuilderProps) {
  const problems = useMemo(() => checkRule(value, baseTf, limits), [value, baseTf, limits]);
  const hasBase = countEnabled(value.baseFilter) > 0;
  const [baseOpen, setBaseOpen] = useState(hasBase || showUniverse);
  return (
    <BuilderMode.Provider value="rule">
    <DebugCtx.Provider value={onDebug ?? null}>
    <CopyTextCtx.Provider value={onCopyText ?? null}>
    <TimeframesCtx.Provider value={timeframes ?? null}>
    <SegmentsCtx.Provider value={segments ?? null}>
    <SimpleCtx.Provider value={simple}>
      <div className={`stack rule-builder${simple ? ' simple' : ''}`}>
        <ConditionBuilder root={value.condition} baseTf={baseTf} messages={[]} pathPrefix="condition" verb="Condition met"
          segment={(value.segment as RuleSegment) ?? 'CASH'} onSegment={simple ? undefined : (s) => onChange({ ...value, segment: s })}
          title="When my condition is met"
          description="Add clauses one by one: an indicator and its settings, the timeframe, an operator, and a value or another indicator."
          onChange={(condition) => onChange({ ...value, condition })} />
        <div className="card-lite">
          <button type="button" className="btn btn-ghost btn-sm" aria-expanded={baseOpen} onClick={() => setBaseOpen(!baseOpen)}>
            {baseOpen ? '▾' : '▸'} Base Filter {hasBase ? `(${countEnabled(value.baseFilter)} clause${countEnabled(value.baseFilter) === 1 ? '' : 's'})` : '(optional)'}
          </button>
          {baseOpen && (
            <div className="stack-sm" style={{ marginTop: 8 }}>
              {showUniverse && (
                <label className="row small" style={{ gap: 8 }}>Stocks
                  <select className="select select-sm" style={{ width: 'auto' }} value={value.universe} aria-label="Base Filter universe"
                    onChange={(e) => onChange({ ...value, universe: e.target.value as RuleDefinition['universe'] })}>
                    <option value="ALL">All NSE stocks with prices</option>
                    {(['NIFTY50', 'NIFTY100', 'NIFTY200', 'NIFTY500', 'FNO'] as const).map((u) => <option key={u} value={u}>{UNIVERSE_LABEL[u]}</option>)}
                  </select>
                </label>
              )}
              <ConditionBuilder root={value.baseFilter} baseTf={baseTf} messages={[]} pathPrefix="base" verb="Counted"
                title="Base Filter" description="A candle counts only when these clauses are met too, e.g. Close above 50 or average volume above 1 lakh."
                onChange={(baseFilter) => onChange({ ...value, baseFilter })} />
            </div>
          )}
        </div>
        <div className="stack-sm" aria-live="polite">
          {!simple && <div className="label">In plain English</div>}
          {!simple && <div className="expr">{ruleText(value, baseTf)}</div>}
          {problems.length > 0 && (
            <ul className="cond-errors" style={{ listStyle: 'none', paddingLeft: 0 }}>
              {problems.map((p, i) => <li key={i} className={p.level === 'error' ? 'neg' : 'muted'}>{p.level === 'error' ? '⚠ ' : 'ⓘ '}{p.message}</li>)}
            </ul>
          )}
        </div>
      </div>
    </SimpleCtx.Provider>
    </SegmentsCtx.Provider>
    </TimeframesCtx.Provider>
    </CopyTextCtx.Provider>
    </DebugCtx.Provider>
    </BuilderMode.Provider>
  );
}
