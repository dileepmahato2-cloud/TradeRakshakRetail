// Types for dist-embed/react/strategy-builder.js
import type { CSSProperties, JSX } from 'react';

export interface StrategyBuilderOptions {
  /** "memory" (default when embedded) never touches your URL; "hash" uses location.hash. */
  routing?: 'hash' | 'memory';
  /** Start screen: "#strategies", "#create", "#backtest", "#runs", "#compare", "#optimize", "#paper", "#strategies-archived" … */
  initialRoute?: string;
  /** "auto" follows your app's dark-mode marker. */
  theme?: 'auto' | 'light' | 'dark';
  /** Add two example strategies on first use (default true). */
  examples?: boolean;
  /** Called on every navigation inside the module, e.g. to update your URL or breadcrumb. */
  onRouteChange?: (route: string) => void;
}

export interface MountOptions extends StrategyBuilderOptions {
  /** Shadow DOM isolation from your app's CSS (default true). */
  isolate?: boolean;
}

export interface MountedStrategyBuilder {
  navigate(route: string): void;
  unmount(): void;
}

export function StrategyBuilderHost(props: MountOptions & { className?: string; style?: CSSProperties }): JSX.Element;
export function mountStrategyBuilder(target: HTMLElement | string, options?: MountOptions): MountedStrategyBuilder;
