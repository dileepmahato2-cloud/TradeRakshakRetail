// Entry for non-React hosts: one script with React bundled. Styles are inside the script.
//   <div id="strategy-builder"></div>
//   <script src="/strategy-builder/strategy-builder.js"></script>
//   <script>TradeRakshakStrategyBuilder.mount('#strategy-builder', { initialRoute: '#strategies' });</script>
// The same script also mounts the shared rule builder (Scanner, Chart condition markers, alerts):
//   TradeRakshakStrategyBuilder.mountRuleBuilder(element, { baseTf: '1D', onChange })
import { mountStrategyBuilder } from './mount';

export const mount = mountStrategyBuilder;
export { mountRuleBuilder, ruleTools } from './mountRule';
