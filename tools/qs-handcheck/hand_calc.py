"""Hand calculation of the Qualified Stocks hand-check strategies, written separately from the app.

It shares no code with TradeRakshak: it reads the two CSV files itself, cleans the numbers itself
and applies the strategies as written below in plain Python. Its answer is compared with the app's.
Usage: python -I tools/qs-handcheck/hand_calc.py   ->  prints JSON {strategy: {counts, qualified}}
"""
import csv
import json
import os

HERE = os.path.dirname(os.path.abspath(__file__))


def to_number(text):
    t = text.replace("₹", "").replace(",", "").replace("%", "").strip()
    return float(t)


def load(name):
    with open(os.path.join(HERE, name), encoding="utf-8") as f:
        rows = {}
        for r in csv.DictReader(f):
            rows[r["Symbol"]] = {"price": to_number(r["Price"]), "sector": r["Sector"].strip().lower(),
                                 "volume": to_number(r["Volume"]), "change": to_number(r["Change %"])}
        return rows


today = load("stocks-2026-12-04.csv")
before = load("stocks-2026-12-03.csv")


def strategy_1(s):
    # Base: Price >= 100.  Rules: (Sector is Banking AND Change % between 1 and 2.52) OR
    #                             (Volume > 15,000,000 AND Change % > 0)
    if not s["price"] >= 100:
        return None
    a = s["sector"] == "banking" and 1 <= s["change"] <= 2.52
    b = s["volume"] > 15_000_000 and s["change"] > 0
    return a or b


def strategy_2(sym, s):
    # Base: Sector is not Banking.  Rule: Change % crosses above 1 since the previous upload
    #   (previous value at or below 1, today's above 1)
    if s["sector"] == "banking":
        return None
    return before[sym]["change"] <= 1 < s["change"]


out = {}
for name, fn in (("strategy_1", lambda sym, s: strategy_1(s)), ("strategy_2", strategy_2)):
    after_base, qualified = 0, []
    for sym, s in today.items():
        r = fn(sym, s)
        if r is None:
            continue
        after_base += 1
        if r:
            qualified.append(sym)
    out[name] = {"total": len(today), "after_base": after_base, "qualified": sorted(qualified)}
print(json.dumps(out))
