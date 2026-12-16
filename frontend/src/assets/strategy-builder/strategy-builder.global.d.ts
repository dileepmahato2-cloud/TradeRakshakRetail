// Types for dist-embed/script/strategy-builder.js (window.TradeRakshakStrategyBuilder)
interface Window {
  TradeRakshakStrategyBuilder: {
    mount(target: HTMLElement | string, options?: {
      routing?: 'hash' | 'memory';
      initialRoute?: string;
      theme?: 'auto' | 'light' | 'dark';
      examples?: boolean;
      isolate?: boolean;
      /** Makes a call under /api/sb and returns its data; throws {status, message, details} when refused. */
      request?: (method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, body?: unknown) => Promise<unknown>;
      /** Who is signed in; what the browser keeps is kept apart for each. */
      user?: string;
      onRouteChange?: (route: string, replace?: boolean) => void;
    }): { navigate(route: string): void; unmount(): void };
  };
}
