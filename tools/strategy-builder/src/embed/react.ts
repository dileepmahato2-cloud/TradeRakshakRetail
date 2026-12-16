// Entry for React / Next.js host applications (React is provided by the host).
//   import { StrategyBuilderHost } from '<path>/strategy-builder/strategy-builder.js';
//   <StrategyBuilderHost initialRoute="#strategies" />
export { StrategyBuilderHost } from './Host';
export { mountStrategyBuilder, type MountOptions, type MountedStrategyBuilder } from './mount';
export type { StrategyBuilderOptions } from '../StrategyBuilder';
