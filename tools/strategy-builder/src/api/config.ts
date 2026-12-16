// What the server allows and has data for (GET /api/sb/config), read once when the module opens.

import type { UniverseId } from '../types/strategy';
import { call } from './http';

export interface ServerConfig {
  limits: { concurrentBacktests: number; storedRuns: number; optimizationCombos: number; storedOptimizations: number; activePaperSessions: number };
  /** First and last session with stored prices, ISO dates. Null when there are none. */
  data: { start: string | null; end: string | null; source: string };
  universes: Array<{ id: UniverseId; symbols: number; note: string | null }>;
  engineVersion: string | null;
}

export const config: ServerConfig = {
  limits: { concurrentBacktests: 2, storedRuns: 25, optimizationCombos: 200, storedOptimizations: 10, activePaperSessions: 3 },
  data: { start: null, end: null, source: '' },
  universes: [],
  engineVersion: null,
};

export async function loadConfig(): Promise<ServerConfig> { return Object.assign(config, await call<ServerConfig>('GET', '/config')); }

export const dataEnd = (): string => config.data.end ?? new Date().toISOString().slice(0, 10);
