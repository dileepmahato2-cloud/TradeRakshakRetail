// End-to-end checks of Qualified Stocks (upload, table, strategy, results, Telegram, scope) on localhost only.
// Test logins are the seed users of backend/.../DataInitializer.java. Usage: set PGPASSWORD for the local database, then node qs-e2e.mjs <outDir>
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';

const API = 'http://localhost:8080/api';
const W = API + '/qualified-stocks/workbench';
const OUT = process.argv[2] || '.';
const PSQL = 'C:/Program Files/PostgreSQL/18/bin/psql.exe';
const sql = q => execFileSync(PSQL, ['-w', '-U', 'postgres', '-d', 'traderakshak', '-Atc', q], { env: process.env }).toString().replace(/\r\n/g, '\n').trim();
const results = [];
const check = (name, ok, detail = '') => { results.push({ name, ok: !!ok, detail }); console.log((ok ? 'PASS ' : 'FAIL ') + name + (detail ? '  — ' + detail : '')); };

async function login(email, password) {
  const r = await fetch(API + '/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email, password, consent: true }) });
  const j = await r.json();
  if (!j.success) throw new Error('login ' + email + ': ' + j.message);
  return j.data.token;
}
async function call(tok, method, path, body) {
  const r = await fetch(path.startsWith('http') ? path : W + path, { method, headers: { Authorization: 'Bearer ' + tok, ...(body && !(body instanceof FormData) ? { 'Content-Type': 'application/json' } : {}) },
    body: body instanceof FormData ? body : body ? JSON.stringify(body) : undefined });
  const text = await r.text();
  let json = null; try { json = JSON.parse(text); } catch { }
  return { status: r.status, json, text };
}
const file = (name, content, type = 'text/csv') => { const f = new FormData(); f.append('file', new Blob([content], { type }), name); return f; };

// ── Sample data: 55 stocks, deterministic ──
const sectors = ['Banking', 'IT', 'Pharma', 'Auto', 'FMCG'];
const stocks = [];
for (let i = 1; i <= 55; i++) {
  stocks.push({ sym: 'STK' + String(i).padStart(2, '0'), name: 'Sample Company ' + i, price: 50 + i * 17 % 900 + 0.5, sector: sectors[i % 5],
    rsi: 20 + (i * 7) % 60, volume: 200000 + (i * 137000) % 3000000, ema20: 50 + i * 17 % 900 + ((i % 3) - 1) * 5 });
}
const csv = (rows) => 'Symbol,Stock Name,Price,Sector,RSI,Volume,EMA 20\r\n' + rows.map(s => [s.sym, s.name, s.price, s.sector, s.rsi, s.volume, s.ema20].join(',')).join('\r\n') + '\r\n';
const good = csv(stocks.slice(0, 30)) + ',,,,,,\r\n' + csv(stocks.slice(30)).split('\r\n').slice(1).join('\r\n');   // one empty row in the middle
fs.writeFileSync(OUT + '/sample-55-stocks.csv', good);

const tokens = {};
const logins = { sa: ['superadmin@traderakshak.local', 'Admin@123'], inst: ['academy@sta.demo', 'Admin@123'], fac: ['trainer@sta.demo', 'User@123'],
  s1: ['student1@sta.demo', 'User@123'], s2: ['student2@sta.demo', 'User@123'], s3: ['student3@sta.demo', 'User@123'], retail: ['subscriber@demo.local', 'User@123'],
  dist: ['agentl2@demo.local', 'User@123'], staff: ['analyst@demo.local', 'User@123'], fac1: ['trainer@demo.local', 'User@123'], inst1: ['l1admin@demo.local', 'Admin@123'] };

const restore = [];
try {
  for (const [k, [e, p]] of Object.entries(logins)) tokens[k] = await login(e, p);

  // ── 1. Upload: bad files are refused with row numbers; nothing saved ──
  const before = +sql("select count(*) from qsw_upload");
  let r = await call(tokens.s1, 'POST', '/uploads/check', file('x.txt', good));
  check('Wrong file type refused', r.json?.data?.errors?.[0]?.includes('Only Excel'), r.json?.data?.errors?.[0]);
  r = await call(tokens.s1, 'POST', '/uploads/check', file('fake.xlsx', good));
  check('A CSV renamed to .xlsx is refused (content, not name)', !r.json?.data?.ok, r.json?.data?.errors?.[0]);
  r = await call(tokens.s1, 'POST', '/uploads/check', file('fake.csv', Buffer.from([0x50, 0x4b, 3, 4, 1, 2, 3, 4])));
  check('A zip renamed to .csv is refused', !r.json?.data?.ok, r.json?.data?.errors?.[0]);
  r = await call(tokens.s1, 'POST', '/uploads/check', file('missing.csv', 'Ticker,Price\r\nAAA,10\r\n'));
  check('Missing required columns listed', r.json?.data?.errors?.[0]?.includes('Symbol, Stock Name'), r.json?.data?.errors?.[0]);
  const bad = 'Symbol,Stock Name,Price,RSI\r\nAAA,A Ltd,10,40\r\nBBB,B Ltd,abc,41\r\nAAA,A2,12,42\r\nCCC,,5,43\r\nDDD,D,7,44\r\nEEE,E,8,45\r\n';
  r = await call(tokens.s1, 'POST', '/uploads', file('bad.csv', bad));
  const errs = r.json?.data?.errors || [];
  check('Bad rows listed with row numbers and file NOT saved', r.status === 400 && errs.some(e => e.startsWith('Row 3, Price')) && errs.some(e => e.startsWith('Row 4: AAA appears again'))
    && errs.some(e => e.startsWith('Row 5: Stock Name is empty')) && +sql("select count(*) from qsw_upload") === before, errs.join(' | '));
  r = await call(tokens.s1, 'POST', '/uploads/check', file('big.csv', 'x'.repeat(1024 * 1024 + 10)));
  check('Over-size file refused', r.status === 413 || r.status === 400 || !r.json?.data?.ok, 'HTTP ' + r.status + ' ' + (r.json?.message || r.json?.data?.errors?.[0] || ''));

  // ── Good upload: preview + summary ──
  r = await call(tokens.s1, 'POST', '/uploads/check', file('my-stocks.csv', good));
  check('Preview of a good file: 56 read, 55 to save, 1 skipped, 10 preview rows', r.json?.data?.ok && r.json.data.rows_read === 56 && r.json.data.rows_saved === 55
    && r.json.data.rows_skipped === 1 && r.json.data.preview.length === 10, JSON.stringify({ read: r.json?.data?.rows_read, saved: r.json?.data?.rows_saved, skipped: r.json?.data?.skipped_rows }));
  r = await call(tokens.s1, 'POST', '/uploads', file('my-stocks.csv', good));
  const up1 = r.json?.data?.upload_id;
  check('Good file saved', r.status === 200 && up1, r.json?.message);
  const tpl = await fetch(W + '/template', { headers: { Authorization: 'Bearer ' + tokens.s1 } });
  const tplBytes = Buffer.from(await tpl.arrayBuffer());
  check('Sample template downloads as .xlsx', tpl.status === 200 && tplBytes[0] === 0x50 && tplBytes[1] === 0x4b, tplBytes.length + ' bytes');
  r = await call(tokens.s1, 'POST', '/uploads/check', file('template.xlsx', tplBytes, 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'));
  check('The template itself passes validation', r.json?.data?.ok && r.json.data.rows_saved === 3);

  // ── 2. Stock table: 10 per page, sort, search, history ──
  r = await call(tokens.s1, 'GET', `/uploads/${up1}/rows?page=1`);
  check('Table: 55 stocks, 6 pages of 10', r.json?.data?.total === 55 && r.json.data.pages === 6 && r.json.data.rows.length === 10);
  r = await call(tokens.s1, 'GET', `/uploads/${up1}/rows?page=6`);
  check('Last page holds 5', r.json?.data?.rows?.length === 5);
  r = await call(tokens.s1, 'GET', `/uploads/${up1}/rows?page=99`);
  check('Page past the end lands on the last page', r.json?.data?.page === 6);
  r = await call(tokens.s1, 'GET', `/uploads/${up1}/rows?page=1&sort=Price&dir=desc`);
  const prices = r.json.data.rows.map(x => x.Price);
  check('Sort by Price (number) descending', prices.every((p, i) => i === 0 || prices[i - 1] >= p) && prices[0] === Math.max(...stocks.map(s => s.price)), prices.slice(0, 3).join(', '));
  r = await call(tokens.s1, 'GET', `/uploads/${up1}/rows?q=Banking`);
  check('Search finds the 11 Banking stocks', r.json?.data?.total === stocks.filter(s => s.sector === 'Banking').length, 'total ' + r.json?.data?.total);
  r = await call(tokens.s1, 'GET', `/uploads/${up1}/rows?sort=EMA%2020'%3B%20DROP%20TABLE%20qsw_row%3B--`);
  check('A hostile sort name is just an unknown column (no SQL from user text)', r.status === 200 && +sql("select count(*) from qsw_row where upload_id=" + up1) === 55);
  r = await call(tokens.s1, 'GET', '/uploads');
  check('Upload history lists the upload with date, file, uploader, rows', r.json?.data?.[0]?.id === up1 && r.json.data[0].file_name === 'my-stocks.csv' && r.json.data[0].uploaded_by && r.json.data[0].rows_saved === 55);

  // ── 3/4/5. Strategy, base filter, results ──
  const rule = (column, op, value, value2) => ({ type: 'rule', column, op, value, ...(value2 ? { value2 } : {}) });
  const num = n => ({ kind: 'number', number: n }), col = c => ({ kind: 'column', column: c }), txt = t => ({ kind: 'text', text: t });
  const grp = (op, ...items) => ({ type: 'group', op, items });
  const exp = (base, rules) => { const b = stocks.filter(base); return { after: b.length, q: b.filter(rules).map(s => s.sym).sort() }; };

  // AND, with a base filter Sector = Banking
  let body = { name: 'Low RSI high volume', base_filter: grp('AND', rule('Sector', 'eq', txt('Banking'))),
    rules: grp('AND', rule('RSI', 'lt', num(45)), rule('Volume', 'gt', num(1000000))), telegram_on: false };
  r = await call(tokens.s1, 'POST', '/strategies', body);
  const st1 = r.json?.data?.id;
  check('Strategy saved, read out in plain English', r.json?.data?.rules_text === 'RSI is less than 45 AND Volume is greater than 1,000,000', r.json?.data?.rules_text);
  r = await call(tokens.s1, 'POST', `/strategies/${st1}/run`, { upload_id: up1 });
  let e = exp(s => s.sector === 'Banking', s => s.rsi < 45 && s.volume > 1000000);
  const got1 = (r.json?.data?.stocks || []).map(x => x.Symbol).sort();
  check('Base filter then AND rules: counts total/after base/qualified are right', r.json?.data?.total === 55 && r.json.data.after_base === e.after && JSON.stringify(got1) === JSON.stringify(e.q),
    `55 / ${r.json?.data?.after_base} / ${got1.length} (expected ${e.after} / ${e.q.length})`);
  check('Each qualified stock lists the rules it matched', (r.json?.data?.stocks || []).every(x => x._matched.includes('RSI is less than 45') && x._matched.includes('Volume is greater than 1,000,000') && x._matched.includes('Sector is Banking') === false));
  const run1 = r.json?.data?.run_id;

  // OR with a bracket and a column comparison
  body = { name: 'Either signal', base_filter: grp('AND', rule('Price', 'between', num(100), num(500))),
    rules: grp('OR', rule('RSI', 'gte', num(70)), grp('AND', rule('Price', 'gt', col('EMA 20')), rule('Sector', 'ne', txt('IT')))) };
  r = await call(tokens.s1, 'POST', '/strategies', body);
  const st2 = r.json?.data?.id;
  check('OR with brackets reads out with brackets', r.json?.data?.rules_text === 'RSI is greater than or equal to 70 OR (Price is greater than EMA 20 AND Sector is not IT)', r.json?.data?.rules_text);
  r = await call(tokens.s1, 'POST', `/strategies/${st2}/run`, {});
  e = exp(s => s.price >= 100 && s.price <= 500, s => s.rsi >= 70 || (s.price > s.ema20 && s.sector !== 'IT'));
  const got2 = (r.json?.data?.stocks || []).map(x => x.Symbol).sort();
  check('OR + bracket + column comparison + between base filter give the expected stocks', r.json?.data?.after_base === e.after && JSON.stringify(got2) === JSON.stringify(e.q), `${got2.length} vs ${e.q.length}`);

  // Zero results
  body = { name: 'Nothing passes', base_filter: grp('AND'), rules: grp('AND', rule('RSI', 'gt', num(1000))), post_when_empty: false };
  r = await call(tokens.s1, 'POST', '/strategies', body);
  const st3 = r.json?.data?.id;
  r = await call(tokens.s1, 'POST', `/strategies/${st3}/run`, {});
  check('Zero results: qualified 0 and an empty list', r.json?.data?.qualified === 0 && r.json.data.stocks.length === 0);

  // Bad rules refused, banned word refused, duplicate name refused
  r = await call(tokens.s1, 'POST', '/strategies', { name: 'x', rules: grp('AND', rule('RSI', 'drop table', num(1))) });
  check('Unknown operator refused', r.status === 400);
  r = await call(tokens.s1, 'POST', '/strategies', { name: 'Buy the dip', rules: grp('AND', rule('RSI', 'lt', num(30))) });
  check('Strategy name with a banned word refused', r.status === 400 && /cannot use the word/.test(r.json?.message), r.json?.message);
  r = await call(tokens.s1, 'POST', '/strategies', { name: 'low rsi HIGH volume', rules: grp('AND', rule('RSI', 'lt', num(30))) });
  check('Duplicate strategy name refused', r.status === 400, r.json?.message);

  // Edit, clone, delete
  r = await call(tokens.s1, 'PUT', `/strategies/${st3}`, { name: 'Nothing passes v2', base_filter: grp('AND'), rules: grp('AND', rule('RSI', 'gt', num(999))) });
  check('Edit saves', r.json?.data?.name === 'Nothing passes v2');
  r = await call(tokens.s1, 'POST', `/strategies/${st3}/clone`, {});
  const st4 = r.json?.data?.id;
  check('Clone creates "(copy)"', r.json?.data?.name === 'Nothing passes v2 (copy)');
  r = await call(tokens.s1, 'DELETE', `/strategies/${st4}`);
  check('Delete works', r.status === 200 && !(await call(tokens.s1, 'GET', '/strategies')).json.data.some(s => s.id === st4));

  // Crosses above: needs a second upload
  const moved = stocks.map(s => ({ ...s, price: s.sym === 'STK05' ? s.ema20 + 50 : s.price }));
  r = await call(tokens.s1, 'POST', '/uploads', file('my-stocks-day2.csv', csv(moved)));
  const up2 = r.json?.data?.upload_id;
  body = { name: 'Price crosses EMA', base_filter: grp('AND'), rules: grp('AND', rule('Price', 'crosses_above', col('EMA 20'))) };
  r = await call(tokens.s1, 'POST', '/strategies', body);
  const st5 = r.json?.data?.id;
  r = await call(tokens.s1, 'POST', `/strategies/${st5}/run`, { upload_id: up2 });
  const s05 = stocks.find(s => s.sym === 'STK05');
  check('Crosses above compares with the previous upload', (r.json?.data?.stocks || []).some(x => x.Symbol === 'STK05') === (s05.price <= s05.ema20),
    'STK05 before ' + s05.price + ' vs EMA ' + s05.ema20 + '; qualified: ' + (r.json?.data?.stocks || []).map(x => x.Symbol).join(','));

  // Export
  const ex = await fetch(`${W}/runs/${run1}/export`, { headers: { Authorization: 'Bearer ' + tokens.s1 } });
  const exText = await ex.text();
  fs.writeFileSync(OUT + '/result-export.csv', exText);
  check('CSV export: disclaimer, header, one line per qualified stock, rules matched', ex.status === 200 && exText.includes('This is not a buy or sell call') && exText.includes('"Rules matched"')
    && exText.trim().split('\r\n').length === 3 + got1.length, (exText.trim().split('\r\n').length - 3) + ' stock lines');

  // ── 6. Telegram ──
  // No plan end on record: not posted, and the screen says why.
  r = await call(tokens.s1, 'GET', '/context');
  check('Alert access with no plan end date: off, with the reason', r.json?.data?.telegram?.allowed === false && /no end date/.test(r.json.data.telegram.message), r.json?.data?.telegram?.message);
  restore.push("update institutions set subscription_expiry = NULL where id = 2");
  sql("update institutions set subscription_expiry = '2027-03-31' where id = 2");
  r = await call(tokens.s1, 'GET', '/context');
  check('Expiry date and time shown: 31 Mar 2027, 23:59 IST', r.json?.data?.telegram?.allowed === true && r.json.data.telegram.expires_label === '31 Mar 2027, 23:59 IST', r.json?.data?.telegram?.message);
  r = await call(tokens.s1, 'PUT', `/strategies/${st1}`, { name: 'Low RSI high volume', base_filter: grp('AND', rule('Sector', 'eq', txt('Banking'))),
    rules: grp('AND', rule('RSI', 'lt', num(45)), rule('Volume', 'gt', num(1000000))), telegram_on: true });
  r = await call(tokens.s1, 'POST', `/strategies/${st1}/run`, {});
  check('Institute without a channel: not posted, says so', /no Telegram channel yet/.test(r.json?.data?.telegram_result?.message || ''), r.json?.data?.telegram_result?.message);
  restore.push("delete from telegram_institute_channel where institution_id = 2");
  r = await call(tokens.sa, 'PUT', API + '/admin/telegram-alerts/institute-channels/2', { bot_token: '123456789:AAHtestTOKENtestTOKENtestTOKENtest12', chat_id: '-1001234567890' });
  check('Super Admin saves an institute channel; token never returned', r.status === 200 && !JSON.stringify(r.json).includes('AAHtest') && JSON.stringify(r.json).includes('••••st12'));
  const ndlBefore = +sql("select count(*) from notification_delivery_log where notification_type='QS_STRATEGY'");
  r = await call(tokens.s1, 'POST', `/strategies/${st1}/run`, {});
  const posted = r.json?.data?.telegram_result;
  check('Run with Telegram on: posted (demo) to the institute channel', posted?.posted >= 1 && posted.demo === true, posted?.message);
  const msgs = sql("select message from notification_delivery_log where notification_type='QS_STRATEGY' order by id desc limit 1");
  fs.writeFileSync(OUT + '/telegram-message.txt', msgs);
  check('Message format: disclaimer, Date, Strategy, numbered stocks with Symbol/Time/Price', msgs.startsWith('This is not a buy or sell call. It is only for education purpose.\n\nDate: ')
    && /Strategy: Low RSI high volume/.test(msgs) && /1\) Stock name: .+\n   Symbol: STK\d+\n   Time: \d\d:\d\d IST\n   Price: Rs\. [\d,]+\.\d\d/.test(msgs), msgs.split('\n').slice(0, 8).join(' / '));
  check('Message never uses Buy/Sell/Target/Stop-loss outside the disclaimer', !/\b(buy|sell|target|stop[\s-]?loss)\b/i.test(msgs.replace('This is not a buy or sell call. It is only for education purpose.', '')));
  check('Post stored for the owner with the institute target', sql("select user_id||'|'||coalesce(institute_id::text,'')||'|'||telegram_target from notification_delivery_log where notification_type='QS_STRATEGY' order by id desc limit 1") === '12|2|INSTITUTE');
  r = await call(tokens.s1, 'POST', `/strategies/${st1}/run`, {});
  check('Second run the same day: not posted twice', /never posted twice/.test(r.json?.data?.telegram_result?.message || '') && +sql("select count(*) from notification_delivery_log where notification_type='QS_STRATEGY'") === ndlBefore + posted.posted,
    r.json?.data?.telegram_result?.message);
  r = await call(tokens.s1, 'GET', `/runs/${run1}/telegram-preview`);
  check('Telegram-style preview built from the run', r.json?.data?.texts?.[0]?.startsWith('This is not a buy or sell call') && r.json.data.demo === true);
  // 20 per message: a strategy that lets everyone through
  r = await call(tokens.s1, 'POST', '/strategies', { name: 'Everyone', base_filter: grp('AND'), rules: grp('AND', rule('Price', 'gt', num(0))), telegram_on: true });
  const st6 = r.json?.data?.id;
  r = await call(tokens.s1, 'POST', `/strategies/${st6}/run`, { upload_id: up1 });
  const parts = sql("select count(*) from notification_delivery_log where notification_type='QS_STRATEGY' and dedupe_key like 'qsw:" + st6 + ":%'");
  check('55 stocks split into 3 messages of up to 20', +parts === 3, parts + ' messages');
  // Empty with "No stock today"
  r = await call(tokens.s1, 'PUT', `/strategies/${st3}`, { name: 'Nothing passes v2', base_filter: grp('AND'), rules: grp('AND', rule('RSI', 'gt', num(999))), telegram_on: true, post_when_empty: false });
  r = await call(tokens.s1, 'POST', `/strategies/${st3}/run`, {});
  check('Nothing qualified, switch off: nothing posted', /nothing was posted/.test(r.json?.data?.telegram_result?.message || ''), r.json?.data?.telegram_result?.message);
  r = await call(tokens.s1, 'PUT', `/strategies/${st3}`, { name: 'Nothing passes v2', base_filter: grp('AND'), rules: grp('AND', rule('RSI', 'gt', num(999))), telegram_on: true, post_when_empty: true });
  r = await call(tokens.s1, 'POST', `/strategies/${st3}/run`, {});
  check('Nothing qualified, switch on: "No stock today" posted', sql("select message from notification_delivery_log where dedupe_key like 'qsw:" + st3 + ":%' order by id desc limit 1").endsWith('No stock today'));
  // Expired plan
  sql("update institutions set subscription_expiry = '2026-12-01 10:00' where id = 2");
  r = await call(tokens.s1, 'POST', `/strategies/${st5}/run`, {});
  r = await call(tokens.s1, 'PUT', `/strategies/${st5}`, { name: 'Price crosses EMA', base_filter: grp('AND'), rules: grp('AND', rule('Price', 'crosses_above', col('EMA 20'))), telegram_on: true, post_when_empty: true });
  r = await call(tokens.s1, 'POST', `/strategies/${st5}/run`, { upload_id: up2 });
  check('Expired plan: alert refused with the expiry date and time', /expired on 1 Dec 2026, 10:00 IST/.test(r.json?.data?.telegram_result?.message || ''), r.json?.data?.telegram_result?.message);
  sql("update institutions set subscription_expiry = '2027-03-31' where id = 2");
  // Retail posts to the platform channel
  restore.push("update users set plan_expiry = NULL where id = 9");
  sql("update users set plan_expiry = '2027-06-30 18:00' where id = 9");
  r = await call(tokens.retail, 'POST', '/uploads', file('retail.csv', csv(stocks.slice(0, 12))));
  const upR = r.json?.data?.upload_id;
  r = await call(tokens.retail, 'POST', '/strategies', { name: 'Retail test', base_filter: grp('AND'), rules: grp('AND', rule('RSI', 'lt', num(50))), telegram_on: true });
  const stR = r.json?.data?.id;
  r = await call(tokens.retail, 'POST', `/strategies/${stR}/run`, {});
  check('Retail with no platform channel: not posted, says so', /platform Telegram channel is not connected/.test(r.json?.data?.telegram_result?.message || ''), r.json?.data?.telegram_result?.message);
  restore.push('PLATFORM_DISCONNECT');
  await call(tokens.sa, 'PUT', API + '/admin/telegram-alerts', { bot_token: '123456789:AAHplatformTESTplatformTESTplatform99', chat_id: '-1009876543210', opening_note: 'This is not a buy or sell call. It is only for education purpose.', daily_on: false, weekly_on: false, post_when_empty: false });
  sql("delete from notification_delivery_log where dedupe_key like 'qsw:" + stR + ":%'");
  r = await call(tokens.retail, 'POST', `/strategies/${stR}/run`, {});
  check('Retail posts to the platform channel, never an institute one', r.json?.data?.telegram_result?.posted >= 1
    && sql("select telegram_target||'|'||coalesce(institute_id::text,'-') from notification_delivery_log where dedupe_key like 'qsw:" + stR + ":%' limit 1") === 'PLATFORM|-',
    r.json?.data?.telegram_result?.message);
  r = await call(tokens.retail, 'GET', '/context');
  check('Retail sees its own plan expiry: 30 Jun 2027, 18:00 IST', r.json?.data?.telegram?.expires_label === '30 Jun 2027, 18:00 IST', r.json?.data?.telegram?.message);

  // ── 7. Who sees whose data ──
  // Students, retail, distributor: own only, also by id
  for (const k of ['s2', 'retail', 'dist']) {
    const a = await call(tokens[k], 'GET', `/uploads/${up1}/rows`), b = await call(tokens[k], 'GET', `/runs/${run1}`), c = await call(tokens[k], 'GET', `/strategies/${st1}`);
    const d = await fetch(`${W}/runs/${run1}/export`, { headers: { Authorization: 'Bearer ' + tokens[k] } });
    const lists = (await call(tokens[k], 'GET', '/uploads')).json?.data || [], strs = (await call(tokens[k], 'GET', '/strategies')).json?.data || [], posts = (await call(tokens[k], 'GET', '/posts')).json?.data || [];
    const owner = (await call(tokens[k], 'GET', '/uploads?owner=12')).json?.data || [];
    check(`${k}: student1's upload, run, strategy and export by id are "not found"`, [a.status, b.status, c.status, d.status].every(s => s === 404), [a.status, b.status, c.status, d.status].join(','));
    check(`${k}: lists, owner filter and post history hold only their own`, lists.every(u => u.owner_id === lists[0]?.owner_id) && !lists.some(u => u.id === up1)
      && !strs.some(s => s.id === st1) && !posts.some(p => p.owner_id === 12) && owner.length === 0);
    const ctx = (await call(tokens[k], 'GET', '/context')).json?.data;
    check(`${k}: no Owner column or filter (broad = false)`, ctx?.broad === false && !ctx.owners);
  }
  // Editing someone else's strategy by id
  r = await call(tokens.s2, 'PUT', `/strategies/${st1}`, { name: 'hijack', rules: grp('AND', rule('RSI', 'lt', num(1))) });
  check('student2 cannot change student1\'s strategy by id', r.status === 404);
  r = await call(tokens.s2, 'DELETE', `/strategies/${st1}`);
  check('student2 cannot delete it', r.status === 404);
  r = await call(tokens.s2, 'POST', `/strategies/${st1}/run`, {});
  check('student2 cannot run it', r.status === 404);

  // Facilitator: own + mapped students only, read-only
  restore.push("delete from student_facilitator_mapping where facilitator_id = 11");
  sql("insert into student_facilitator_mapping (student_id, facilitator_id, institution_id, changed_by, changed_at) values (12, 11, 2, 1, now()), (13, 11, 2, 1, now())");
  r = await call(tokens.s3, 'POST', '/uploads', file('s3.csv', csv(stocks.slice(0, 5))));
  const upS3 = r.json?.data?.upload_id;
  r = await call(tokens.fac, 'GET', `/uploads/${up1}/rows`);
  check('Facilitator sees a mapped student\'s data, read-only, with the owner\'s name', r.status === 200 && r.json.data.upload.read_only === true && r.json.data.upload.owner === 'Priya Patel', r.json?.data?.upload?.owner);
  r = await call(tokens.fac, 'GET', `/uploads/${upS3}/rows`);
  check('Facilitator cannot see an unmapped student (student3)', r.status === 404);
  r = await call(tokens.fac, 'POST', `/strategies/${st1}/run`, {});
  check('Facilitator cannot run a student\'s strategy (read-only)', r.status === 400 && /read-only/.test(r.json?.message), r.json?.message);
  r = await call(tokens.fac, 'PUT', `/strategies/${st1}`, { name: 'Low RSI high volume', rules: grp('AND', rule('RSI', 'lt', num(1))) });
  check('Facilitator cannot edit it', r.status === 400 && /read-only/.test(r.json?.message));
  r = await call(tokens.fac, 'GET', '/context');
  check('Facilitator gets the Owner filter with the mapped student', r.json?.data?.broad === true && r.json.data.owners.some(o => o.id === 12) && !r.json.data.owners.some(o => o.id === 14));
  r = await call(tokens.fac1, 'GET', `/uploads/${up1}/rows`);
  check('A facilitator of another institute sees nothing of it', r.status === 404);
  const auditView = +sql("select count(*) from audit_log where action = 'QS_VIEW_OTHERS_DATA' and actor_id = 11");
  check('Facilitator opening a student\'s data is in the audit log', auditView >= 1, auditView + ' rows');
  sql("delete from student_facilitator_mapping where facilitator_id = 11 and student_id = 12");
  r = await call(tokens.fac, 'GET', `/uploads/${up1}/rows`);
  check('Student removed from the batch: facilitator loses access at once', r.status === 404);

  // Institute admin: whole institute, can edit; nothing from other institutes or retail
  r = await call(tokens.inst, 'GET', `/uploads/${upS3}/rows`);
  check('Institute Admin sees any student of the institute, can edit', r.status === 200 && r.json.data.upload.read_only === false);
  r = await call(tokens.inst, 'GET', `/uploads/${upR}/rows`);
  check('Institute Admin cannot see a retail user\'s data', r.status === 404);
  r = await call(tokens.inst1, 'GET', `/uploads/${up1}/rows`);
  check('Institute Admin of another institute cannot see it', r.status === 404);
  r = await call(tokens.inst, 'GET', '/posts');
  check('Institute Admin\'s post history: only the institute\'s posts', r.json.data.length > 0 && r.json.data.every(p => p.institute === 'Sahi Traders Academy'));

  // Super Admin: everything
  r = await call(tokens.sa, 'GET', `/uploads/${upR}/rows`);
  const r2 = await call(tokens.sa, 'GET', `/uploads/${up1}/rows`);
  check('Super Admin sees retail and institute data, can edit both', r.status === 200 && r2.status === 200 && !r2.json.data.upload.read_only);

  // Employee without the grant
  r = await call(tokens.staff, 'GET', '/uploads');
  check('Employee without permission: refused', r.status === 403 || r.status === 404, 'HTTP ' + r.status);

  // Suspended user
  restore.push("update users set status = 'active' where id = 14");
  sql("update users set status = 'suspended' where id = 14");
  r = await call(tokens.s3, 'POST', '/uploads', file('s3b.csv', csv(stocks.slice(0, 5))));
  check('Suspended user cannot upload', r.status !== 200, 'HTTP ' + r.status + ' ' + (r.json?.message || ''));
  sql("update users set status = 'active' where id = 14");

  // ── Audit ──
  const acts = sql("select string_agg(distinct action, ',') from audit_log where action like 'QS_%'");
  check('Audit log has uploads, strategy changes, runs, posts, exports and views', ['QS_UPLOAD', 'QS_STRATEGY_CREATED', 'QS_STRATEGY_UPDATED', 'QS_STRATEGY_DELETED', 'QS_STRATEGY_CLONED',
    'QS_STRATEGY_RUN', 'QS_TELEGRAM_POSTED', 'QS_EXPORT', 'QS_VIEW_OTHERS_DATA'].every(a => acts.includes(a)), acts);
  check('No bot token in any log row', +sql("select count(*) from audit_log where detail::text like '%AAHtest%' or detail::text like '%AAHplatform%'") === 0);

  fs.writeFileSync(OUT + '/ids.json', JSON.stringify({ up1, up2, run1, st1, st2, st3, st5, st6, upR, stR, upS3 }));
} finally {
  for (const q of restore.reverse()) {
    try {
      if (q === 'PLATFORM_DISCONNECT') await call(tokens.sa, 'POST', API + '/admin/telegram-alerts/disconnect', {});
      else sql(q);
    } catch (e) { console.log('restore failed: ' + q + ' ' + e.message); }
  }
  const pass = results.filter(r => r.ok).length;
  console.log(`\n${pass} of ${results.length} checks passed`);
  fs.writeFileSync(OUT + '/e2e-results.json', JSON.stringify(results, null, 2));
}
