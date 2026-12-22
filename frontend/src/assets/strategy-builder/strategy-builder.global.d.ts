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
    /** The shared rule builder (Scanner, Chart condition markers, alerts). A rule is a plain JSON object. */
    mountRuleBuilder(target: HTMLElement, options: {
      value?: any; baseTf: string; showUniverse?: boolean; theme?: 'light' | 'dark';
      limits?: { maxClauses?: number; maxDepth?: number; maxCandles?: number; maxMillis?: number };
      onChange: (rule: any) => void;
      /** Judge one filter or bracket on one stock; the host shows the result. */
      onDebug?: (node: any) => void;
      /** Put a piece of the scan on the clipboard; the host shows its own message. */
      onCopyText?: (text: string) => void;
      /** Widths from the timeframe registry; omitted, every width the engine knows is offered. */
      timeframes?: Array<{ code: string; label?: string; usable?: boolean; note?: string; first?: string | null; last?: string | null }>;
      /** Markets a scan may run in; omitted, both are offered. */
      segments?: Array<{ code: string; label?: string; usable?: boolean; note?: string }>;
      /** The simplified Strategy Builder page: the page owns the segment picker; no plain-English box. */
      simple?: boolean;
    }): { update(patch: { value?: any; baseTf?: string; theme?: 'light' | 'dark'; showUniverse?: boolean; limits?: any; timeframes?: any[]; segments?: any[] }): void; unmount(): void };
    ruleTools: {
      emptyRule(tf?: string): any;
      ruleText(rule: any, baseTf: string): string;
      checkRule(rule: any, baseTf: string, limits?: any): Array<{ level: 'error' | 'warning'; message: string; clauseId?: string }>;
      /** A copy with these clause ids switched off (the "ignore" choice). */
      withoutClauses(rule: any, ids: string[]): any;
      catalog(): { indicators: any[]; functions: Array<{ id: string; label: string; help: string }>; comparators: any[]; library: Array<{ key: string; name: string; description: string }> };
      library(tf: string): Array<{ key: string; name: string; description: string; rule: any }>;
      /** One clause in plain English. */
      conditionText(clause: any, baseTf: string): string;
      /** A group in plain English. */
      expressionText(group: any, baseTf: string): string;
      /** Scan text with the timeframe on every clause: pastes back to the same scan. */
      scanText(rule: any): string;
      clauseScanText(clause: any): string;
      /** Checks maths typed in a filter with the safe formula parser (never run as code). */
      checkFormula(text: string): { ok: true; text: string } | { ok: false; error: string; at: number };
      /** Reads scan text; refused with where it stopped. */
      quickFilter(text: string, tf: string): { clauses: any[]; parts: Array<{ text: string; clauses: any[]; problem?: string }>; problems: string[] };
      quickExamples: string[];
      quickHelp: string;
      parseScanText(text: string, defaultTf?: string): { ok: true; condition: any; baseFilter: any; segment: 'CASH' | 'FUTURES' } | { ok: false; error: string; at: number };
    };
  };
}
