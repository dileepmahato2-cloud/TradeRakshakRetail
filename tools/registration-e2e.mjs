// End-to-end check of Register (OTP) and Book a demo against a LOCAL server in demo mode.
// node tools/registration-e2e.mjs [http://localhost:8080/api]
// Needs: OTP_DEMO on (the default), auth.self_registration = true, psql at the path below (to age codes).
// Writes test rows with emails @e2e.reg.local; tools/registration-e2e-cleanup.sql removes them.
import { execFileSync } from 'node:child_process';
import { createHmac } from 'node:crypto';

const API = process.argv[2] || 'http://localhost:8080/api';
const PSQL = 'C:/Program Files/PostgreSQL/18/bin/psql.exe';
const run = Date.now().toString().slice(-6);
let pass = 0, fail = 0;
const ok = (cond, what, extra = '') => { if (cond) { pass++; console.log('  ✔', what); } else { fail++; console.log('  ✘', what, extra); } };
const sql = q => execFileSync(PSQL, ['-w', '-U', 'postgres', '-d', process.env.E2E_DB || 'traderakshak', '-tAc', q], { env: { ...process.env, PGPASSWORD: '123456' } }).toString().trim();

let ipN = 10;
function ip() { return `10.250.${Math.floor(ipN / 250)}.${(ipN++ % 250) + 1}`; }
async function call(method, path, body, { token, from } = {}) {
  const h = { 'Content-Type': 'application/json', 'X-Forwarded-For': from || '10.249.0.1' };
  if (token) h.Authorization = 'Bearer ' + token;
  const r = await fetch(API + path, { method, headers: h, body: body ? JSON.stringify(body) : undefined });
  let j = null; try { j = await r.json(); } catch { /* empty */ }
  return { status: r.status, body: j, data: j?.data, code: j?.error, msg: j?.message };
}
async function challenge(from) {
  const c = (await call('GET', '/auth/challenge', null, { from })).data;
  const [a, b] = c.question.replace('What is ', '').replace('?', '').split(' + ').map(Number);
  return { challengeToken: c.token, challengeAnswer: String(a + b) };
}
async function login(email, password) {
  const r = await call('POST', '/auth/login', { email, password, consent: true });
  return r;
}
// Admin and employee logins that can place real orders must use two-factor: set it up once, then sign in with a code.
function totp(base32, offset = 0) {
  const al = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'; let bits = '';
  for (const c of base32.replace(/=+$/, '').toUpperCase()) bits += al.indexOf(c).toString(2).padStart(5, '0');
  const key = Buffer.from(bits.match(/.{8}/g).map(b => parseInt(b, 2)));
  const ctr = Buffer.alloc(8); ctr.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30000) + offset));
  const h = createHmac('sha1', key).update(ctr).digest(); const o = h[19] & 15;
  return String(((h.readUInt32BE(o) & 0x7fffffff) % 1e6)).padStart(6, '0');
}
const secrets = {};
async function staffLogin(email, password) {
  let r = await login(email, password);
  if (r.data?.mfaRequired && r.data.mfaTicket) {
    if (!secrets[email]) return null;
    r = await call('POST', '/auth/mfa/verify', { ticket: r.data.mfaTicket, code: totp(secrets[email]) });
  }
  const token = r.data?.token;
  if (token && r.data?.mfaSetupRequired) {
    const st = await call('POST', '/security/two-factor/setup', {}, { token });
    secrets[email] = st.data.secret;
    await call('POST', '/security/two-factor/confirm', { code: totp(st.data.secret) }, { token });
  }
  return token;
}
const person = (tag, kind = 'RETAIL') => ({ kind, name: `E2E ${tag} ${run}`, email: `${tag}.${run}@e2e.reg.local`,
  mobile: '9' + String(Math.floor(100000000 + Math.random() * 899999999)), adult: true, terms: true, deviceId: 'e2e-' + tag + run });
async function start(p, from) { return call('POST', '/auth/signup/start', { ...p, ...(await challenge(from)) }, { from }); }
const age = (attemptToken, extra) => sql(`UPDATE otp_code SET ${extra} WHERE purpose='REGISTER' AND owner_id=(SELECT id FROM reg_attempt WHERE token_hash=encode(sha256('${attemptToken}'::bytea),'hex'))`);

async function registerFully(p, password = 'Learn2026x') {
  const from = ip();
  const s = await start(p, from);
  const t = s.data.token;
  await call('POST', '/auth/signup/verify', { token: t, channel: 'EMAIL', code: s.data.demoCodes.email }, { from });
  const v = await call('POST', '/auth/signup/verify', { token: t, channel: 'SMS', code: s.data.demoCodes.mobile }, { from });
  const c = await call('POST', '/auth/signup/complete', { token: t, password }, { from });
  return { s, v, c, token: t, from };
}

console.log('Options and person check');
const opt = await call('GET', '/auth/signup/options');
ok(opt.data?.open === true, 'registration is open', JSON.stringify(opt.body));
ok(opt.data?.demo === true, 'demo mode is on (codes come back for testing)');
ok(JSON.stringify(opt.data?.kinds) === '["RETAIL","DISTRIBUTOR"]', 'only Retail and Distributor');
{
  const from = ip();
  const c = await challenge(from);
  const r = await call('POST', '/auth/signup/start', { ...person('bot'), challengeToken: c.challengeToken, challengeAnswer: String(Number(c.challengeAnswer) + 1) }, { from });
  ok(r.code === 'BOT-CHECK', 'a wrong check answer is refused', r.code);
  const old = await call('POST', '/auth/register', { name: 'x', email: 'x@e2e.reg.local', pan: 'ABCDE1234F', password: 'Learn2026x', consent: true });
  ok(old.status === 400, 'the old one-step PAN registration is closed', old.code);
}

console.log('Field errors');
{
  const from = ip();
  const r = await start({ ...person('fields'), name: ' ', email: 'bad@', mobile: '123', adult: false, terms: false, kind: 'INSTITUTE' }, from);
  const fe = r.body?.fieldErrors || {};
  ok(r.status === 400, 'refused with 400');
  ok(fe.adult === 'You must be 18 or older to register.', 'unticked declaration: "You must be 18 or older to register."', fe.adult);
  ok(fe.name && fe.email && fe.mobile && fe.terms && fe.kind, 'name, email, mobile, terms and kind each have a message', JSON.stringify(fe));
}

console.log('Valid Retail registration');
const retail = person('retail');
let retailCode = '';
{
  const from = ip();
  const s = await start(retail, from);
  ok(s.status === 200 && s.data?.token, 'codes sent', JSON.stringify(s.body));
  ok(s.data?.message === 'If this email or mobile can be used, we have sent a code to each.', 'neutral message');
  ok(/^\d{6}$/.test(s.data?.demoCodes?.email) && /^\d{6}$/.test(s.data?.demoCodes?.mobile), 'two 6-digit demo codes');
  const t = s.data.token;
  const stored = sql(`SELECT count(*) FROM otp_code WHERE code_hash IN ('${s.data.demoCodes.email}','${s.data.demoCodes.mobile}')`);
  ok(stored === '0', 'codes are stored only as a hash');
  const outbox = sql(`SELECT count(*) FROM notification_delivery_log WHERE user_id IS NULL AND status='DEMO' AND recipient IN ('${retail.email}','${retail.mobile}')`);
  ok(outbox === '2', 'both codes are in the Outbox (demo mode)', outbox);
  const wrong = await call('POST', '/auth/signup/verify', { token: t, channel: 'EMAIL', code: s.data.demoCodes.email === '000000' ? '111111' : '000000' }, { from });
  ok(wrong.code === 'OTP-WRONG' && wrong.msg.includes('not right'), 'wrong code: clear message', wrong.msg);
  const early = await call('POST', '/auth/signup/complete', { token: t, password: 'Learn2026x' }, { from });
  ok(early.code === 'REG-NOT-VERIFIED', 'no account before both codes are verified');
  const e = await call('POST', '/auth/signup/verify', { token: t, channel: 'EMAIL', code: s.data.demoCodes.email }, { from });
  ok(e.data?.emailVerified && !e.data?.mobileVerified && !e.data?.userCode, 'email verified, still waiting for mobile');
  const reuse = await call('POST', '/auth/signup/resend', { token: t, channel: 'EMAIL' }, { from });
  ok(reuse.code === 'REG-DONE', 'a verified channel cannot be re-sent');
  const m = await call('POST', '/auth/signup/verify', { token: t, channel: 'SMS', code: s.data.demoCodes.mobile }, { from });
  retailCode = m.data?.userCode || '';
  ok(/^RT-\d{6}$/.test(retailCode), 'user ID RT-xxxxxx after both', retailCode);
  ok(sql(`SELECT count(*) FROM users WHERE lower(email)='${retail.email}'`) === '0', 'still no account before the password');
  const weak = await call('POST', '/auth/signup/complete', { token: t, password: 'learn2026' }, { from });
  ok(weak.body?.fieldErrors?.password === 'Add an upper-case letter.', 'weak password refused', JSON.stringify(weak.body));
  const c = await call('POST', '/auth/signup/complete', { token: t, password: 'Learn2026x' }, { from });
  ok(c.data?.status === 'ACTIVE' && c.data?.userCode === retailCode, 'Retail account is Active at once', JSON.stringify(c.body));
  ok(sql(`SELECT status||'|'||role_code||'|'||username FROM users WHERE lower(email)='${retail.email}'`) === `active|RETAIL|${retailCode}`, 'stored as active RETAIL with the ID as sign-in name');
  ok(!sql(`SELECT password FROM users WHERE lower(email)='${retail.email}'`).includes('Learn2026x'), 'password stored only as a hash');
  const again = await call('POST', '/auth/signup/verify', { token: t, channel: 'EMAIL', code: s.data.demoCodes.email }, { from });
  ok(again.code === 'REG-RESTART', 'a used registration (and its codes) cannot be used again', again.code);
  const idSent = sql(`SELECT count(*) FROM notification_delivery_log WHERE notification_type='REGISTER_DONE' AND recipient IN ('${retail.email}','${retail.mobile}')`);
  ok(idSent === '2', 'user ID sent by email and SMS (Outbox)', idSent);
  for (const [how, name] of [['user ID', retailCode], ['email', retail.email], ['mobile', retail.mobile]]) {
    const l = await login(name, 'Learn2026x');
    ok(l.status === 200 && l.data?.token, `signs in with ${how}`, l.msg);
  }
  ok(Number(sql(`SELECT count(*) FROM audit_log WHERE action IN ('REGISTRATION_STARTED','REGISTRATION_VERIFIED','REGISTERED') AND (target_name='${retailCode}' OR target_type='reg_attempt') AND at > now() - interval '5 minutes'`)) >= 3, 'registration steps are in the audit log');
}

console.log('Expired and reused codes, 5 wrong tries, resend limits');
{
  const from = ip();
  const s = await start(person('expiry'), from);
  const t = s.data.token;
  age(t, "expires_at = now() - interval '1 second'");
  const exp = await call('POST', '/auth/signup/verify', { token: t, channel: 'EMAIL', code: s.data.demoCodes.email }, { from });
  ok(exp.code === 'OTP-EXPIRED' && exp.msg.includes('expired'), 'expired code: clear message', exp.msg);
  const wait = await call('POST', '/auth/signup/resend', { token: t, channel: 'EMAIL' }, { from });
  ok(wait.code === 'OTP-WAIT', 'resend refused within 30 seconds', wait.msg);
  for (let i = 0; i < 3; i++) {
    age(t, "created_at = created_at - interval '31 seconds'");
    const r = await call('POST', '/auth/signup/resend', { token: t, channel: 'SMS' }, { from });
    ok(r.status === 200, `resend ${i + 1} of 3 allowed after 30 s`, r.msg);
  }
  age(t, "created_at = created_at - interval '31 seconds'");
  const fourth = await call('POST', '/auth/signup/resend', { token: t, channel: 'SMS' }, { from });
  ok(fourth.code === 'OTP-RESENDS', 'a 4th resend within the hour is refused', fourth.msg);

  const from2 = ip();
  const s2 = await start(person('tries'), from2);
  const t2 = s2.data.token;
  const bad = s2.data.demoCodes.mobile === '999999' ? '888888' : '999999';
  let last;
  for (let i = 0; i < 5; i++) last = await call('POST', '/auth/signup/verify', { token: t2, channel: 'SMS', code: bad }, { from: from2 });
  ok(last.code === 'OTP-TOO_MANY', 'the 5th wrong try stops it', last.msg);
  const right = await call('POST', '/auth/signup/verify', { token: t2, channel: 'SMS', code: s2.data.demoCodes.mobile }, { from: from2 });
  ok(right.code === 'OTP-TOO_MANY' && right.msg.includes('start again'), 'even the right code no longer works: start again', right.msg);
}

console.log('Already registered email and mobile');
{
  const from = ip();
  const before = sql(`SELECT count(*) FROM notification_delivery_log WHERE notification_type='REGISTER_TRIED' AND recipient='${retail.email}'`);
  const s = await start({ ...person('dup'), email: retail.email, mobile: retail.mobile }, from);
  ok(s.status === 200 && s.data?.message === 'If this email or mobile can be used, we have sent a code to each.', 'same neutral answer as a new person');
  const after = sql(`SELECT count(*) FROM notification_delivery_log WHERE notification_type='REGISTER_TRIED' AND recipient='${retail.email}'`);
  ok(Number(after) === Number(before) + 1, 'the existing owner is told by email');
  const v = await call('POST', '/auth/signup/verify', { token: s.data.token, channel: 'EMAIL', code: '123456' }, { from });
  ok(v.code === 'OTP-WRONG', 'no code can verify a taken address (and it looks like a wrong code)', v.code);
}

console.log('Distributor: approval and rejection');
const admin = await staffLogin('superadmin@traderakshak.local', 'Admin@123');
ok(!!admin, 'Super Admin signs in');
{
  const d1 = person('dist1', 'DISTRIBUTOR');
  const r1 = await registerFully(d1);
  ok(r1.c.data?.status === 'PENDING' && /^REG-\d{6}$/.test(r1.c.data?.reference) && /^DS-\d{6}$/.test(r1.c.data?.userCode), 'Distributor is Pending with REG- reference and DS- ID', JSON.stringify(r1.c.body));
  const l1 = await login(d1.email, 'Learn2026x');
  ok(l1.status !== 200 && l1.msg?.includes('being reviewed'), 'cannot sign in while pending', l1.msg);
  const count = await call('GET', '/registration-desk/pending-count', null, { token: admin });
  ok(count.data >= 1, 'menu count shows waiting applications', String(count.data));
  ok(sql(`SELECT count(*) FROM notification_delivery_log n JOIN users u ON u.id=n.user_id WHERE n.channel='IN_APP' AND u.role_code='SUPER_ADMIN' AND n.notification_type='REGISTRATION_NEW' AND n.subject LIKE '%${r1.c.data.reference}%'`) >= '1', 'Super Admin got a bell notification');
  const list = await call('GET', '/registration-desk?decision=PENDING', null, { token: admin });
  const row = list.data?.rows?.find(x => x.ref_no === r1.c.data.reference);
  ok(!!row, 'appears in the Registrations list');
  const ap = await call('POST', `/registration-desk/${row.id}/approve`, {}, { token: admin });
  ok(ap.data?.decision === 'APPROVED', 'approved');
  const l1b = await login(r1.c.data.userCode, 'Learn2026x');
  ok(l1b.status === 200, 'signs in after approval with the DS- ID', l1b.msg);
  ok(sql(`SELECT count(*) FROM notification_delivery_log WHERE notification_type='REGISTER_APPROVED' AND recipient IN ('${d1.email}','${d1.mobile}')`) === '2', 'approval sent by email and SMS (Outbox)');

  const d2 = person('dist2', 'DISTRIBUTOR');
  const r2 = await registerFully(d2);
  const list2 = await call('GET', '/registration-desk?decision=PENDING', null, { token: admin });
  const row2 = list2.data.rows.find(x => x.ref_no === r2.c.data.reference);
  const noReason = await call('POST', `/registration-desk/${row2.id}/reject`, { reason: ' ' }, { token: admin });
  ok(noReason.status === 400, 'rejection needs a reason');
  const rj = await call('POST', `/registration-desk/${row2.id}/reject`, { reason: 'Please apply through your regional partner.' }, { token: admin });
  ok(rj.data?.decision === 'REJECTED', 'rejected');
  const l2 = await login(d2.email, 'Learn2026x');
  ok(l2.status !== 200 && l2.msg?.includes('Please apply through your regional partner.'), 'the applicant is told the reason at sign-in', l2.msg);
  const twice = await call('POST', `/registration-desk/${row2.id}/approve`, {}, { token: admin });
  ok(twice.code === 'REG-DECIDED', 'a decided application cannot be decided again');
  const student = (await login('student1@sta.demo', 'User@123')).data?.token;
  const sneaky = await call('POST', `/registration-desk/${row2.id}/approve`, {}, { token: student });
  ok(sneaky.status === 403 || sneaky.status === 404, 'a student cannot approve (edited URL)', String(sneaky.status));
  ok(sql(`SELECT count(*) FROM audit_log WHERE action IN ('REGISTRATION_APPROVED','REGISTRATION_REJECTED') AND target_name IN ('${r1.c.data.userCode}','${r2.c.data.userCode}')`) === '2', 'approval and rejection are in the audit log');
}

console.log('Demo booking');
{
  const slots = (await call('GET', '/auth/demo/slots')).data;
  ok(slots.length > 0 && slots.every(d => !d.label.startsWith('Sun')) && slots.every(d => d.slots.length <= 4), 'free slots: Mon-Sat, at most 4 a day', JSON.stringify(slots[0]));
  const slot = slots[slots.length - 1].slots[0].at;
  const from = ip();
  const who = { name: `E2E Demo ${run}`, email: `demo.${run}@e2e.reg.local`, mobile: retail.mobile.replace(/^9/, '8'), mode: 'ONLINE', slot, channel: 'EMAIL', deviceId: 'e2e-demo' };
  const a = await call('POST', '/auth/demo/start', { ...who, ...(await challenge(from)) }, { from });
  ok(a.status === 200 && /^\d{6}$/.test(a.data?.demoCode), 'code sent to the email', JSON.stringify(a.body));
  // Someone else starts on the same slot before the first one confirms.
  const from2 = ip();
  const b = await call('POST', '/auth/demo/start', { ...who, name: 'E2E Other', email: `other.${run}@e2e.reg.local`, ...(await challenge(from2)) }, { from: from2 });
  ok(b.status === 200, 'a second person may start on the same free slot');
  const c1 = await call('POST', '/auth/demo/confirm', { token: a.data.token, code: a.data.demoCode }, { from });
  ok(/^DEMO-\d{6}$/.test(c1.data?.reference) && c1.data?.ics?.includes('BEGIN:VEVENT'), 'booked: reference and calendar file', JSON.stringify(c1.body).slice(0, 200));
  const c2 = await call('POST', '/auth/demo/confirm', { token: b.data.token, code: b.data.demoCode }, { from: from2 });
  ok(c2.code === 'DEMO-TAKEN', 'double booking of one slot is impossible', c2.msg);
  const slots2 = (await call('GET', '/auth/demo/slots')).data;
  ok(!slots2.some(d => d.slots.some(s => s.at === slot)), 'the taken slot is no longer offered');
  const ref = c1.data.reference;
  ok(sql(`SELECT count(*) FROM notification_delivery_log WHERE notification_type='DEMO_BOOKED' AND recipient IN ('${who.email}','${who.mobile}')`) === '2', 'confirmation sent by email and SMS (Outbox)');

  // Reminders: a booking 50 minutes away gets its 1-hour reminder from the scheduled job (runs every 5 min); checked via the columns later.
  const from3 = ip();
  const m = await call('POST', '/auth/demo/manage/start', { ref, contact: who.email, ...(await challenge(from3)) }, { from: from3 });
  ok(m.status === 200 && /^\d{6}$/.test(m.data?.demoCode), 'manage: code sent for the right reference and email');
  const from4 = ip();
  const nobody = await call('POST', '/auth/demo/manage/start', { ref, contact: 'stranger@e2e.reg.local', ...(await challenge(from4)) }, { from: from4 });
  ok(nobody.status === 200 && nobody.data?.message === m.data?.message, 'a wrong contact gets the same answer');
  const nv = await call('POST', '/auth/demo/manage/verify', { token: nobody.data.token, code: '123456' }, { from: from4 });
  ok(nv.code === 'OTP-WRONG', 'and cannot open the booking');
  const mv = await call('POST', '/auth/demo/manage/verify', { token: m.data.token, code: m.data.demoCode }, { from: from3 });
  ok(mv.data?.reference === ref && Array.isArray(mv.data?.slots), 'booking opened with the code');
  const newSlot = slots2[0].slots[0].at;
  const rs = await call('POST', '/auth/demo/manage/reschedule', { token: m.data.token, slot: newSlot }, { from: from3 });
  ok(rs.data?.slot === newSlot.slice(0, 16) || rs.data?.slot?.startsWith(newSlot.slice(0, 16)), 'rescheduled', JSON.stringify(rs.body).slice(0, 200));
  const freed = (await call('GET', '/auth/demo/slots')).data;
  ok(freed.some(d => d.slots.some(s => s.at === slot)), 'the old slot is free again');

  // Desk: Super Admin sees it, assigns an employee; the employee sees only that one.
  const desk = await call('GET', `/demo-desk?q=${ref}`, null, { token: admin });
  const row = desk.data?.rows?.find(x => x.ref_no === ref);
  ok(!!row, 'Super Admin sees the demo in Enquiries and demos');
  const staff = await staffLogin('compliance@demo.local', 'User@123');
  const before = await call('GET', `/demo-desk?q=${ref}`, null, { token: staff });
  ok(before.status === 200 && !before.data.rows.length, 'an employee does not see unassigned demos');
  const staffId = Number(sql(`SELECT id FROM users WHERE email='compliance@demo.local'`));
  const as = await call('PUT', `/demo-desk/${row.id}`, { assignedTo: staffId, status: 'CONFIRMED' }, { token: admin });
  ok(as.data?.status === 'CONFIRMED' && Number(as.data?.assigned_to) === staffId, 'assigned and confirmed');
  const after = await call('GET', `/demo-desk?q=${ref}`, null, { token: staff });
  ok(after.data?.rows?.length === 1, 'the assigned employee now sees it');
  const note = await call('PUT', `/demo-desk/${row.id}`, { status: 'COMPLETED', outcomeNote: 'Walked through the journal and the scanner.' }, { token: staff });
  ok(note.data?.status === 'COMPLETED', 'the assigned employee sets the status and an outcome note');
  const reassign = await call('PUT', `/demo-desk/${row.id}`, { assignedTo: null }, { token: staff });
  ok(reassign.status === 403 || reassign.status === 404, 'but cannot re-assign', String(reassign.status));
  const hist = await call('GET', `/demo-desk/${row.id}/history`, null, { token: admin });
  const acts = (hist.data || []).map(h => h.action);
  ok(['DEMO_BOOKED', 'DEMO_RESCHEDULED', 'DEMO_ASSIGNED', 'DEMO_STATUS', 'DEMO_NOTE'].every(x => acts.includes(x)), 'every change is in the audit history', acts.join(','));
  ok(sql(`SELECT count(*) FROM notification_delivery_log n WHERE n.channel='IN_APP' AND n.user_id=${staffId} AND n.notification_type='DEMO_ASSIGNED'`) >= '1', 'the employee got a bell notification');

  // Cancel a second booking through Manage.
  const s3 = (await call('GET', '/auth/demo/slots')).data[0].slots.slice(-1)[0].at;
  const from5 = ip();
  const d = await call('POST', '/auth/demo/start', { ...who, slot: s3, channel: 'SMS', ...(await challenge(from5)) }, { from: from5 });
  const dc = await call('POST', '/auth/demo/confirm', { token: d.data.token, code: d.data.demoCode }, { from: from5 });
  const from6 = ip();
  const mm = await call('POST', '/auth/demo/manage/start', { ref: dc.data.reference, contact: who.mobile, ...(await challenge(from6)) }, { from: from6 });
  await call('POST', '/auth/demo/manage/verify', { token: mm.data.token, code: mm.data.demoCode }, { from: from6 });
  const cx = await call('POST', '/auth/demo/manage/cancel', { token: mm.data.token }, { from: from6 });
  ok(cx.data?.status === 'CANCELLED', 'cancelled with the reference and a code sent to the mobile');

  // Reminder job, called on a booking due within the hour.
  const near = sql(`INSERT INTO demo_booking (ref_no, full_name, email, mobile, mode, slot_at, verified_by) VALUES ('DEMO-E${run}', 'E2E Reminder', 'rem.${run}@e2e.reg.local', '8000000000', 'ONLINE', (now() AT TIME ZONE 'Asia/Kolkata') + interval '40 minutes', 'EMAIL') RETURNING id`);
  console.log('    (reminder row', near.split('\n')[0], 'added: the job runs every 5 minutes; check reminder_hour_at later)');
}

console.log(`\n${pass} passed, ${fail} failed`);
process.exit(fail ? 1 : 0);
