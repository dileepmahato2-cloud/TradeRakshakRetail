// Load test for a local server-like copy. Usage: node load.mjs <base> <test> [args]
//   login <n> <concurrency>                 n logins, measures latency and logins per second
//   api <seconds> <concurrency> <path,...>  hammer light GET endpoints with one token
//   sse <k> <probeSeconds>                  hold k live-update streams open, then time normal requests
import http from 'node:http';

const [, , base = 'http://127.0.0.1:8092', test = 'api', ...args] = process.argv;
const agent = new http.Agent({ keepAlive: true, maxSockets: 2000 });
const U = new URL(base);

function req(method, path, body, token, timeout = 30000) {
  return new Promise((resolve) => {
    const t0 = performance.now();
    const data = body ? JSON.stringify(body) : null;
    const r = http.request({ host: U.hostname, port: U.port, path: '/api' + path, method, agent, timeout,
      headers: { 'content-type': 'application/json', ...(token ? { authorization: 'Bearer ' + token } : {}), ...(data ? { 'content-length': Buffer.byteLength(data) } : {}) } }, (res) => {
      let s = '';
      res.on('data', (c) => (s += c));
      res.on('end', () => resolve({ status: res.statusCode, ms: performance.now() - t0, body: s }));
    });
    r.on('timeout', () => { r.destroy(); resolve({ status: 'timeout', ms: performance.now() - t0 }); });
    r.on('error', (e) => resolve({ status: 'error:' + e.code, ms: performance.now() - t0 }));
    if (data) r.write(data);
    r.end();
  });
}

async function login(email = 'superadmin@traderakshak.local', password = 'Admin@123') {
  const r = await req('POST', '/auth/login', { email, password, consent: true });
  try { return { ...r, token: JSON.parse(r.body).data.token }; } catch { return r; }
}

function stats(list) {
  const ms = list.map((x) => x.ms).sort((a, b) => a - b);
  const q = (p) => ms[Math.min(ms.length - 1, Math.floor(p * ms.length))]?.toFixed(0);
  const codes = {};
  for (const x of list) codes[x.status] = (codes[x.status] || 0) + 1;
  return { n: list.length, p50: q(0.5), p95: q(0.95), max: ms.at(-1)?.toFixed(0), codes };
}

async function pool(n, conc, fn) {
  const out = [];
  let i = 0;
  await Promise.all(Array.from({ length: conc }, async () => { while (i < n) { i++; out.push(await fn()); } }));
  return out;
}

if (test === 'login') {
  const n = +args[0] || 40, conc = +args[1] || 10;
  const t0 = performance.now();
  const res = await pool(n, conc, () => login());
  const secs = (performance.now() - t0) / 1000;
  console.log('login', JSON.stringify(stats(res)), 'logins/s', (n / secs).toFixed(1));
} else if (test === 'api') {
  const secs = +args[0] || 20, conc = +args[1] || 50, paths = (args[2] || '/notification-center/unread-count').split(',');
  const { token } = await login();
  const end = performance.now() + secs * 1000;
  const res = [];
  let k = 0;
  await Promise.all(Array.from({ length: conc }, async () => { while (performance.now() < end) res.push(await req('GET', paths[k++ % paths.length], null, token)); }));
  console.log('api', paths.join(','), 'conc', conc, JSON.stringify(stats(res)), 'req/s', (res.length / secs).toFixed(0));
} else if (test === 'sse') {
  const k = +args[0] || 250, probe = +args[1] || 10;
  const { token } = await login();
  const open = [];
  let ok = 0, failed = 0;
  await Promise.all(Array.from({ length: k }, () => new Promise((resolve) => {
    const r = http.get({ host: U.hostname, port: U.port, path: '/api/live-prices/stream?token=' + encodeURIComponent(token), agent: false, timeout: 15000 }, (res) => {
      if (res.statusCode === 200) ok++; else failed++;
      res.once('data', () => resolve());
      setTimeout(resolve, 15000);
    });
    r.on('timeout', () => { failed++; resolve(); });
    r.on('error', () => { failed++; resolve(); });
    open.push(r);
  })));
  console.log('sse opened ok', ok, 'failed', failed);
  const end = performance.now() + probe * 1000;
  const res = [];
  await Promise.all(Array.from({ length: 5 }, async () => { while (performance.now() < end) res.push(await req('GET', '/notification-center/unread-count', null, token, 15000)); }));
  console.log('while', k, 'streams open:', JSON.stringify(stats(res)));
  for (const r of open) r.destroy();
}
agent.destroy();
