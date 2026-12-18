// Runs the two hand-check strategies through the running app (local, http://localhost:8080) and
// compares every stock with hand_calc.py, which shares no code with the app.
// Usage (the app running, a seed login available):
//   node tools/qs-handcheck/make-files.mjs
//   node tools/qs-handcheck/run-app.mjs
import { readFileSync, writeFileSync } from "node:fs";
import { execFileSync } from "node:child_process";

const API = "http://localhost:8080/api", W = API + "/qualified-stocks/workbench";
const login = async (email, password) => {
  const r = await fetch(API + "/auth/login", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ email, password, consent: true }) });
  const j = await r.json();
  if (!j.success) throw new Error("login: " + j.message);
  return j.data.token;
};
const call = async (tok, method, path, body) => {
  const r = await fetch(W + path, { method, headers: { Authorization: "Bearer " + tok, ...(body && !(body instanceof FormData) ? { "Content-Type": "application/json" } : {}) },
    body: body instanceof FormData ? body : body ? JSON.stringify(body) : undefined });
  const j = await r.json().catch(() => null);
  if (!j?.success) throw new Error(method + " " + path + ": " + r.status + " " + (j?.message ?? ""));
  return j.data;
};
const upload = (tok, name) => {
  const f = new FormData();
  f.append("file", new Blob([readFileSync("tools/qs-handcheck/" + name)], { type: "text/csv" }), name);
  return call(tok, "POST", "/uploads", f);
};
const grp = (op, ...items) => ({ type: "group", op, items });
const rule = (column, op, value, value2) => ({ type: "rule", column, op, value, ...(value2 ? { value2 } : {}) });
const num = (n) => ({ kind: "number", number: n }), txt = (t) => ({ kind: "text", text: t });

const tok = await login(process.env.QS_LOGIN ?? "student1@sta.demo", process.env.QS_PASSWORD ?? "User@123");
await upload(tok, "stocks-2026-12-03.csv");                       // the "previous upload" for crosses
const up = await upload(tok, "stocks-2026-12-04.csv");
const strategies = {
  strategy_1: { name: "Hand check 1 " + Date.now(), base_filter: grp("AND", rule("Price", "gte", num(100))),
    rules: grp("OR", grp("AND", rule("Sector", "eq", txt("banking")), rule("Change %", "between", num(1), num(2.52))),
                     grp("AND", rule("Volume", "gt", num(15000000)), rule("Change %", "gt", num(0)))), telegram_on: false },
  strategy_2: { name: "Hand check 2 " + Date.now(), base_filter: grp("AND", rule("Sector", "ne", txt("Banking"))),
    rules: grp("AND", rule("Change %", "crosses_above", num(1))), telegram_on: false },
};
const hand = JSON.parse(execFileSync("py", ["-3", "-I", "tools/qs-handcheck/hand_calc.py"]).toString());
const rows = [];
let failures = 0;
for (const [key, body] of Object.entries(strategies)) {
  const s = await call(tok, "POST", "/strategies", body);
  const res = await call(tok, "POST", `/strategies/${s.id}/run`, { upload_id: up.upload_id });
  const app = res.stocks.map((x) => x.Symbol).sort();
  const want = hand[key];
  const symbols = ["AXISBANK", "HDFCBANK", "ICICIBANK", "INFY", "ITC", "LT", "RELIANCE", "SBIN", "TCS", "YESBANK"];
  for (const sym of symbols) {
    const a = app.includes(sym), h = want.qualified.includes(sym);
    const matched = res.stocks.find((x) => x.Symbol === sym)?._matched?.join("; ") ?? "";
    rows.push({ strategy: key, rules: s.rules_text, base: s.base_text, stock: sym, hand: h, app: a, result: a === h ? "PASS" : "FAIL", matched });
    if (a !== h) failures++;
  }
  const counts = `${res.total}/${res.after_base}/${res.qualified}`, wantCounts = `${want.total}/${want.after_base}/${want.qualified.length}`;
  rows.push({ strategy: key, rules: "counts total/after base/qualified", base: "", stock: "", hand: wantCounts, app: counts, result: counts === wantCounts ? "PASS" : "FAIL", matched: "" });
  if (counts !== wantCounts) failures++;
}
const csv = (v) => `"${String(v).replace(/"/g, '""')}"`;
writeFileSync("tools/qs-handcheck/handcheck-results.csv",
  "strategy,base filter,rules,stock,hand calculation,app,result,rules matched\r\n" +
  rows.map((r) => [r.strategy, r.base, r.rules, r.stock, r.hand, r.app, r.result, r.matched].map(csv).join(",")).join("\r\n") + "\r\n");
for (const r of rows) console.log(`${r.result}  ${r.strategy}  ${(r.stock || "counts").padEnd(10)} hand=${r.hand}  app=${r.app}`);
console.log(failures ? `${failures} FAILED` : "all match");
process.exitCode = failures ? 1 : 0;
