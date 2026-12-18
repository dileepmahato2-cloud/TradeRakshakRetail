// Application Insights: sign in as each role and check what the server gives and refuses, including edited ids and
// addresses. LOCAL / DEV ONLY (uses the local seed logins). Needs the app running and tools/insights-sample.sql loaded.
//   node tools/insights-roles-check.js [http://localhost:8080/api]
const BASE = process.argv[2] || 'http://localhost:8080/api';
const LOGINS = {
  super: ['superadmin@traderakshak.local', 'Admin@123'],
  institute: ['academy@sta.demo', 'Admin@123'],
  facilitator: ['trainer@sta.demo', 'User@123'],
  student: ['student1@sta.demo', 'User@123'],
  retail: ['subscriber@demo.local', 'User@123'],
  staff: ['compliance@demo.local', 'User@123'],
};
const crypto = require("crypto");
function totp(secret) {
  const a = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; let bits = "";
  for (const c of secret.replace(/=+$/, "").toUpperCase()) bits += a.indexOf(c).toString(2).padStart(5, "0");
  const key = Buffer.from(bits.match(/.{8}/g).map(b => parseInt(b, 2)));
  const t = Buffer.alloc(8); t.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000)));
  const h = crypto.createHmac("sha1", key).update(t).digest(), o = h[h.length - 1] & 15;
  return String((h.readUInt32BE(o) & 0x7fffffff) % 1e6).padStart(6, "0");
}
let pass = 0, fail = 0;
const ok = (cond, what) => { if (cond) { pass++; console.log('  ✔ ' + what); } else { fail++; console.log('  ✕ ' + what); } };

async function login([email, password]) {
  const r = await fetch(BASE + '/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email, password, consent: true }) });
  const j = await r.json().catch(() => ({}));
  if (j?.data?.mfaRequired) {
    // Two-factor is required for logins with real-trading rights. Give the login's secret in TR_TOTP_<NAME>
    // (for example TR_TOTP_SUPERADMIN) to finish signing in; never put a secret in this file.
    const secret = process.env["TR_TOTP_" + email.split("@")[0].replace(/[^a-z0-9]/gi, "").toUpperCase()];
    if (!secret) return null;
    const v = await fetch(BASE + "/auth/mfa/verify", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ ticket: j.data.mfaTicket, code: totp(secret) }) });
    return (await v.json().catch(() => ({})))?.data?.token || null;
  }
  return j?.data?.token || null;
}
async function call(token, path, init = {}) {
  const r = await fetch(BASE + path, { ...init, headers: { ...(init.headers || {}), Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' } });
  const text = await r.text();
  let body; try { body = JSON.parse(text); } catch { body = text; }
  return { status: r.status, body };
}
const refused = s => s === 403 || s === 404;

(async () => {
  const t = {};
  for (const [k, v] of Object.entries(LOGINS)) { t[k] = await login(v); console.log((t[k] ? '● ' : '○ ') + k + ' signed in: ' + !!t[k]); }

  console.log('\nSuper Admin');
  const me = await call(t.super, '/insights/me');
  ok(me.status === 200 && me.body.data.editRules, 'sees Insights and may edit rules');
  for (const p of ['/insights/summary', '/insights/risks', '/insights/support', '/insights/usage', '/insights/sales', '/insights/rules'])
    ok((await call(t.super, p)).status === 200, 'GET ' + p);
  const sum = (await call(t.super, '/insights/summary')).body.data;
  const total = sum.headline[0].count;
  const list = (await call(t.super, '/insights/list?key=u.total')).body.data;
  ok(list.total === total, `Total users card (${total}) equals its list (${list.total})`);
  ok(list.rows.length === Math.min(10, total), '10 rows per page');
  const act = sum.headline[1];
  ok((await call(t.super, '/insights/list?key=u.status&param=active')).body.data.total === act.count, 'Active users card equals its list');
  const page2 = (await call(t.super, '/insights/list?key=u.total&page=2')).body.data;
  ok(page2.page === 2 && JSON.stringify(page2.rows[0]) !== JSON.stringify(list.rows[0]), 'page 2 is different rows');
  const srch = (await call(t.super, '/insights/list?key=u.total&search=sample.insights')).body.data;
  ok(srch.total >= 200 && srch.total < total + 1, 'search narrows the list (' + srch.total + ')');
  const masked = srch.rows.every(r => !r.email || /^.xxx@/.test(r.email)) && srch.rows.every(r => !r.mobile || /^\d\dx+\d{3}$/.test(r.mobile));
  ok(masked, 'email and mobile are masked in lists');
  const past = (await call(t.super, '/insights/summary?asOf=' + new Date(Date.now() - 60 * 864e5).toISOString().slice(0, 10))).body.data;
  ok(past.headline[0].count <= total, 'a past date shows no more users than today');
  const ranged = await call(t.super, '/insights/summary?from=2026-12-01&to=2026-11-01');
  ok(ranged.status === 400, 'a start date after the end date is refused');
  const csv = await call(t.super, '/insights/export?key=u.total&search=sample.insights');
  ok(csv.status === 200 && typeof csv.body === 'string' && csv.body.includes('xxx@sample.insights.local') && !/s\d{3}@sample/.test(csv.body), 'CSV export is masked');
  const uid = srch.rows.find(r => r._user)?._user;
  const ud = await call(t.super, '/insights/user/' + uid);
  ok(ud.status === 200 && ud.body.data.profile.email && !('password' in ud.body.data.profile), 'user detail opens with full email and no password');
  const rules = (await call(t.super, '/insights/rules')).body.data;
  const r0 = rules.find(r => r.rule_key === 'acc_locked');
  const save = await call(t.super, '/insights/rules/acc_locked', { method: 'PUT', body: JSON.stringify({ ...r0, high_from: 7 }) });
  ok(save.status === 200 && save.body.data.high_from === 7, 'a rule edit is saved');
  const bad = await call(t.super, '/insights/rules/acc_locked', { method: 'PUT', body: JSON.stringify({ ...r0, medium_from: 9, high_from: 2 }) });
  ok(bad.status === 400, 'High below Medium is refused');
  await call(t.super, '/insights/rules/acc_locked', { method: 'PUT', body: JSON.stringify(r0) });
  ok((await call(t.super, '/insights/list?key=u.drop')).status === 400, 'an unknown number is refused');
  ok((await call(t.super, '/insights/list?key=u.total&sort=password')).status === 200, 'an unknown sort column falls back safely');
  const tk = (await call(t.super, '/insights/list?key=s.all&from=2026-01-01')).body.data.rows[0];
  const th = await call(t.super, '/insights/thread/issue/' + tk.id);
  ok(th.status === 200 && Array.isArray(th.body.data.messages), 'an issue thread opens');

  console.log('\nInstitute Admin (own institute only)');
  ok((await call(t.institute, '/insights/summary')).status === 200, 'sees the Users section');
  ok(refused((await call(t.institute, '/insights/sales')).status), 'no Enquiries, demos and distributors section');
  const instRetail = (await call(t.institute, '/insights/list?key=u.cat&param=RETAIL')).body.data;
  ok(instRetail.total === 0, 'sees no Retail users');
  ok(refused((await call(t.institute, '/insights/user/9')).status), 'edited id: a Retail user is not found');
  ok(refused((await call(t.institute, '/insights/demo/1')).status), 'edited address: a demo is not found');
  const retailTicket = (await call(t.super, '/insights/list?key=s.all&category=RETAIL&from=2026-01-01')).body.data.rows[0];
  if (retailTicket) ok(refused((await call(t.institute, '/insights/thread/issue/' + retailTicket.id)).status), 'edited id: a Retail user\'s issue is not found');
  ok(refused((await call(t.institute, '/insights/rules/acc_locked', { method: 'PUT', body: JSON.stringify(r0) })).status), 'cannot edit risk rules');

  console.log('\nFacilitator (mapped students only)');
  const fs = await call(t.facilitator, '/insights/summary');
  ok(fs.status === 200, 'sees the Users section');
  const fcards = fs.body.data?.cards || [];
  ok(fcards.filter(c => c.category !== 'INSTITUTE').every(c => c.count === 0 || ['STUDENT'].includes(c.category)), 'only students in the cards');
  ok(refused((await call(t.facilitator, '/insights/user/9')).status), 'edited id: a Retail user is not found');
  ok(refused((await call(t.facilitator, '/insights/export?key=u.total')).status), 'no export permission');

  console.log('\nStudent, Retail (no Insights)');
  for (const k of ['student', 'retail']) {
    ok(refused((await call(t[k], '/insights/me')).status), k + ': no menu');
    ok(refused((await call(t[k], '/insights/list?key=u.total')).status), k + ': edited address refused');
    ok(refused((await call(t[k], '/insights/user/1')).status), k + ': user detail refused');
  }

  console.log('\nEmployee with no Insights permission');
  ok(refused((await call(t.staff, '/insights/summary')).status), 'refused until the Super Admin grants it');

  console.log(`\n${pass} passed, ${fail} failed`);
  process.exit(fail ? 1 : 0);
})().catch(e => { console.error(e); process.exit(2); });
