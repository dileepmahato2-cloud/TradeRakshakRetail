// Writes the two upload files for the Qualified Stocks hand check: the real NSE daily closes of
// 10 stocks on 3 Dec 2026 (the "previous upload") and 4 Dec 2026, written the way people type them
// into a spreadsheet: ₹ signs, Indian thousands commas, % signs.
// Usage: node tools/qs-handcheck/make-files.mjs
import { writeFileSync } from "node:fs";

const sector = { AXISBANK: "Banking", HDFCBANK: "Banking", ICICIBANK: "Banking", SBIN: "Banking", YESBANK: "Banking",
  INFY: "IT", TCS: "IT", ITC: "FMCG", LT: "Capital Goods", RELIANCE: "Oil & Gas" };
// symbol: [close, volume, change %], from broker_market_candles (DAILY)
const dec3 = { AXISBANK: [1407.5, 5497801, -0.09], HDFCBANK: [862, 25079972, 0.45], ICICIBANK: [1643, 14556729, -0.42],
  INFY: [1151.8, 7194576, -0.36], ITC: [299, 18358232, -1.48], LT: [4130, 1605473, 0.49], RELIANCE: [1335.7, 25838580, -0.99],
  SBIN: [1116, 9190334, -1.54], TCS: [2500, 2581082, -0.88], YESBANK: [17.4, 70464880, -1.25] };
const dec4 = { AXISBANK: [1443, 12956996, 2.52], HDFCBANK: [862.1, 31061292, 0.01], ICICIBANK: [1663, 11493163, 1.22],
  INFY: [1171.3, 9932814, 1.69], ITC: [302.15, 16022351, 1.05], LT: [4110.7, 950610, -0.47], RELIANCE: [1341.6, 16641669, 0.44],
  SBIN: [1126.9, 11242399, 0.98], TCS: [2546, 3788761, 1.84], YESBANK: [17.6, 92631336, 1.15] };

const inr = (n) => n.toLocaleString("en-IN", { maximumFractionDigits: 2 });   // 1,29,56,996
const file = (data) => "Symbol,Stock Name,Price,Sector,Volume,Change %\r\n" + Object.entries(data)
  .map(([s, [c, v, ch]]) => `${s},${s} Ltd,"₹${inr(c)}",${sector[s]},"${inr(v)}",${ch}%`).join("\r\n") + "\r\n";

writeFileSync("tools/qs-handcheck/stocks-2026-12-03.csv", file(dec3));
writeFileSync("tools/qs-handcheck/stocks-2026-12-04.csv", file(dec4));
console.log("written");
