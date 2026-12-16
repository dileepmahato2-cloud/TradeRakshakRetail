// How the module reaches the server. The host application passes its own way of making a request
// (mount option `request`), with its login, token refresh and error handling; the module never sees
// a token. Without one, plain fetch to /api/sb is used.

import type { ValidationMessage } from '../types/backtest';

/**
 * Makes one call under /api/sb and returns the `data` of the answer. On a refusal it throws an object
 * with `status`, `message` and, for validation problems, `details`.
 */
export type RequestFn = (method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, body?: unknown) => Promise<unknown>;

export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly details: ValidationMessage[] = []) {
    super(message);
  }
}

const plainFetch: RequestFn = async (method, path, body) => {
  const r = await fetch(`/api/sb${path}`, {
    method, headers: body === undefined ? {} : { 'content-type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body),
  });
  const json = await r.json().catch(() => ({})) as { data?: unknown; message?: string; details?: ValidationMessage[] };
  if (!r.ok) throw { status: r.status, message: json.message, details: json.details };
  return json.data;
};

let request: RequestFn = plainFetch;
export function setRequest(fn?: RequestFn) { request = fn ?? plainFetch; }

const FALLBACK: Record<number, string> = {
  0: 'The server cannot be reached. Check your connection and try again.',
  403: 'Your login may not do this.',
  404: 'Not found.',
};

export async function call<T>(method: Parameters<RequestFn>[0], path: string, body?: unknown): Promise<T> {
  try {
    return await request(method, path, body) as T;
  } catch (e) {
    const x = (e ?? {}) as { status?: number; message?: string; details?: ValidationMessage[] };
    const status = x.status ?? 0;
    throw new ApiError(x.message || FALLBACK[status] || 'The server could not answer. Try again in a moment.', status, x.details ?? []);
  }
}

export const id = (x: string) => encodeURIComponent(x);
