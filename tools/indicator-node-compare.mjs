// Strategy Builder Node engine vs TA-Lib on the audit fixtures. Usage: node node-compare.mjs <dir>
// Strategy Builder Node engine vs TA-Lib on the indicator-audit fixtures (INDICATOR-AUDIT.md).
// Usage, from the project folder: node tools/indicator-node-compare.mjs
import { readFileSync, writeFileSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
const dir = "backend/src/test/resources/indicators";
// engine.mjs ends by starting its stdin loop; a copy without that line exposes its indicators.
const src = readFileSync("backend/src/main/resources/strategy-builder/engine.mjs", "utf8").trimEnd().split(/\r?\n/);
src.pop();
const lib = join(mkdtempSync(join(tmpdir(), "sb-ind-")), "engine-lib.mjs");
writeFileSync(lib, src.join("\n") + "\nexport { INDICATORS };\n");
const { INDICATORS } = await import(pathToFileURL(lib).href);
const ind = (id) => INDICATORS.find((x) => x.id === id);
const run = (id, s, p) => ind(id).compute(s, p);
const PRICE = 0.01, OSC = 0.1, COMPARED = 200;
const fails = [];
for (const sym of ["RELIANCE", "TCS", "YESBANK"]) {
  const lines = readFileSync(`${dir}/${sym}-ref.csv`, "utf8").trim().split(/\r?\n/);
  const head = lines[0].split(",");
  const col = Object.fromEntries(head.map((h) => [h, []]));
  for (const line of lines.slice(1)) line.split(",").forEach((v, j) => col[head[j]].push(v === "" ? NaN : Number(v)));
  const s = { t: col.date, o: col.open, h: col.high, l: col.low, c: col.close, v: col.volume };
  const n = s.c.length;
  const check = (name, ref, tol, got) => {
    let worst = 0;
    for (let i = n - COMPARED; i < n; i++) {
      const g = got[i], w = col[ref][i];
      if (Number.isNaN(g) || Number.isNaN(w)) { worst = Infinity; break; }
      worst = Math.max(worst, Math.abs(g - w));
    }
    const line = `${sym.padEnd(9)} node ${name.padEnd(30)} max diff ${worst === Infinity ? "missing" : worst.toFixed(5)}  tol ${tol}`;
    console.log(line);
    if (!(worst <= tol)) fails.push(line);
  };
  check("RSI(14)", "rsi14", OSC, run("RSI", s, { period: 14 }).value);
  check("SMA(20)", "sma20", PRICE, run("SMA", s, { period: 20 }).value);
  check("EMA(20)", "ema20", PRICE, run("EMA", s, { period: 20 }).value);
  check("WMA(20)", "wma20", PRICE, run("WMA", s, { period: 20 }).value);
  const m = run("MACD", s, { fast: 12, slow: 26, signal: 9 });
  check("MACD line", "macd", PRICE, m.line); check("MACD signal", "macd_signal", PRICE, m.signal); check("MACD hist", "macd_hist", PRICE, m.hist);
  const bb = run("BB", s, { period: 20, mult: 2 });
  check("BB upper", "bb_upper", PRICE, bb.upper); check("BB lower", "bb_lower", PRICE, bb.lower);
  check("ATR(14)", "atr14", PRICE, run("ATR", s, { period: 14 }).value);
  const a = run("ADX", s, { period: 14 });
  check("ADX(14)", "adx14", OSC, a.adx); check("+DI(14)", "plus_di14", OSC, a.plusDi); check("-DI(14)", "minus_di14", OSC, a.minusDi);
  const st = run("STOCH", s, { k: 14, smooth: 3, d: 3 });
  check("Stoch %K 14,3,3", "stoch_k", OSC, st.k); check("Stoch %D 14,3,3", "stoch_d", OSC, st.d);
  const sr = run("STOCHRSI", s, { rsi: 14, stoch: 14, k: 3, d: 3 });
  check("StochRSI %K 14,14,3,3", "stochrsi_k", OSC, sr.k); check("StochRSI %D 14,14,3,3", "stochrsi_d", OSC, sr.d);
  check("CCI(20)", "cci20", OSC, run("CCI", s, { period: 20 }).value);
  check("MFI(14)", "mfi14", OSC, run("MFI", s, { period: 14 }).value);
  const sp = run("SUPERTREND", s, { period: 10, mult: 3 });
  check("Supertrend 10,3", "supertrend10_3", PRICE, sp.value); check("Supertrend direction", "supertrend_dir", 0, sp.direction);
  check("PSAR", "sar", PRICE, run("PSAR", s, { step: 0.02, max: 0.2 }).value);
}
if (fails.length) { console.log("\nOFF TA-LIB:\n" + fails.join("\n")); process.exitCode = 1; }
