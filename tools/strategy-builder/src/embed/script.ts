// Entry for non-React hosts: one script with React bundled. Styles are inside the script.
//   <div id="strategy-builder"></div>
//   <script src="/strategy-builder/strategy-builder.js"></script>
//   <script>TradeRakshakStrategyBuilder.mount('#strategy-builder', { initialRoute: '#strategies' });</script>
import { mountStrategyBuilder } from './mount';

export const mount = mountStrategyBuilder;
