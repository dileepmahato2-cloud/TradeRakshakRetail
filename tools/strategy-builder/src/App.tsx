import { StrategyBuilder } from './StrategyBuilder';

/** Standalone page: own header and sidebar, hash routing, follows the OS light/dark setting. */
export function App() {
  return <StrategyBuilder embedded={false} routing="hash" />;
}
