// Load test for a local server-like copy. Usage: node load.mjs <base> <test> [args]
//   login <n> <concurrency>                 n logins, measures latency and logins per second
//   api <seconds> <concurrency> <path,...>  hammer light GET endpoints with one token
//   sse <k> <probeSeconds>                  hold k live-update streams open, then time normal requests
//   users <levels> <holdSeconds> <thinkSeconds>
//                                           step up simulated people (e.g. 500,1000,2000,3000): each holds a
//                                           live-update stream and opens the Home page every ~thinkSeconds;
//                                           reports the highest level that stays healthy (see PASS below)
// Sign-in: LOAD_EMAIL and LOAD_PASSWORD. Without them only a 127.0.0.1/localhost run may use the local
// test seed; a test server needs its own test account (never the Super Admin).
import plainHttp from 'node:http';
import https from 'node:https';

const [, , base = 'http://127.0.0.1:8092', test = 'api', ...args] = process.argv;
const U = new URL(base);
// https for a server behind nginx, http for a local copy
const http = U.protocol === 'https:' ? https : plainHttp;
// Connections for ordinary requests. Through nginx (the real server) the app sees one connection per request in
// progress, as nginx holds the browsers' idle ones: LOAD_API_SOCKETS=256 models that. The default 2000 models people
// reaching the app directly, where every idle keep-alive counts against max-connections.
const agent = new http.Agent({ keepAlive: true, maxSockets: +(process.env.LOAD_API_SOCKETS || 2000) });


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

const LOCAL = ['127.0.0.1', 'localhost', '[::1]'].includes(U.hostname);
if (!process.env.LOAD_EMAIL && !LOCAL) { console.error('Set LOAD_EMAIL and LOAD_PASSWORD to a test account on this server.'); process.exit(2); }
async function login(email = process.env.LOAD_EMAIL || 'superadmin@traderakshak.local', password = process.env.LOAD_PASSWORD || 'Admin@123') {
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
} else if (test === 'users') {
  // One simulated person = one open live-update stream + a Home page view every ~think seconds.
  // A page view sends what the Home page sends, all at once, like a browser; page time = the slowest reply.
  const levels = (args[0] || '500,1000,1500,2000,2500,3000').split(',').map(Number);
  const hold = +args[1] || 60, think = +args[2] || 30;
  const PAGE = (process.env.LOAD_PAGE || '/home/summary,/trading/demo-account,/trading/positions/open,/events,' +
    '/notification-center/unread-count,/v1/health-score/current,/v1/health-score/week,/v1/levels/instruments,' +
    '/v1/levels/NIFTY50,/v1/sectors/outlook,/tracker/intel').split(',');
  // PASS: at most 1% failed requests, page p95 at most 3 s, every stream opened and none dropped.
  const MAX_ERR = 0.01, MAX_P95 = 3000;
  const { token, status } = await login();
  if (!token) { console.error('sign-in failed:', status); process.exit(2); }
  const first = await Promise.all(PAGE.map((p) => req('GET', p, null, token)));
  const refused = PAGE.filter((p, i) => first[i].status === 401 || first[i].status === 403);
  if (refused.length) console.log('note: this account is refused', refused.join(', '), '- left out; grant it the Market Health permission to include them.');
  const paths = PAGE.filter((p) => !refused.includes(p));
  const streams = [];
  let dropped = 0, refusedStreams = 0;
  const openStream = () => new Promise((resolve) => {
    const r = http.get({ host: U.hostname, port: U.port, path: '/api/live-prices/stream?token=' + encodeURIComponent(token), agent: false }, (res) => {
      if (res.statusCode !== 200) { refusedStreams++; res.resume(); return resolve(false); }
      res.on('data', () => {});
      res.on('close', () => { if (!r.stopping) dropped++; });
      resolve(true);
    });
    r.on('error', () => { if (!r.stopping) refusedStreams++; resolve(false); });
    setTimeout(() => resolve(false), 15000);
    streams.push(r);
  });
  const rows = [];
  const views = [];
  let best = 0, running = true;
  const person = async () => {
    while (running) {
      await new Promise((ok) => setTimeout(ok, Math.random() * 2 * think * 1000));
      if (!running) break;
      const t0 = performance.now();
      const res = await Promise.all(paths.map((p) => req('GET', p, null, token, 30000)));
      views.push({ ms: performance.now() - t0, n: res.length, codes: res.map((x) => x.status),
                   failed: res.filter((x) => !(x.status >= 200 && x.status < 300)).length });
    }
  };
  const people = [];
  for (const level of levels) {
    // the new people arrive in batches of 100
    for (let i = streams.length; i < level; i += 100) await Promise.all(Array.from({ length: Math.min(100, level - i) }, openStream));
    for (let i = people.length; i < level; i++) people.push(person());
    views.length = 0;
    const drop0 = dropped;
    await new Promise((ok) => setTimeout(ok, hold * 1000));
    const ms = views.map((v) => v.ms).sort((a, b) => a - b);
    const q = (p) => (ms.length ? ms[Math.min(ms.length - 1, Math.floor(p * ms.length))] : NaN);
    const reqs = views.reduce((a, v) => a + v.n, 0), bad = views.reduce((a, v) => a + v.failed, 0);
    const codes = {};
    for (const v of views) for (const c of v.codes) codes[c] = (codes[c] || 0) + 1;
    const row = { people: level, streamsOpen: streams.length - refusedStreams - dropped, streamsRefused: refusedStreams,
      streamsDropped: dropped - drop0, pageViews: views.length, reqPerSec: +(reqs / hold).toFixed(1),
      failedPct: reqs ? +(100 * bad / reqs).toFixed(2) : 0, pageP50ms: Math.round(q(0.5)), pageP95ms: Math.round(q(0.95)),
      pageMaxMs: Math.round(ms.at(-1) || 0) };
    row.pass = views.length > 0 && row.failedPct / 100 <= MAX_ERR && row.pageP95ms <= MAX_P95 && refusedStreams === 0 && row.streamsDropped === 0;
    rows.push(row);
    console.log(JSON.stringify({ ...row, codes }));
    if (!row.pass) break;
    best = level;
  }
  running = false;
  for (const r of streams) { r.stopping = true; r.destroy(); }
  console.table(rows);
  console.log(best ? `Highest level that passed: ${best} people at once` : 'No level passed.');
  process.exit(0);
}
agent.destroy();
