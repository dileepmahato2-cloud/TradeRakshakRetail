"""Reference indicator values from TA-Lib for the indicator audit.

Usage: python -I make_ref.py <in.csv> <out.csv>
Input: trade_date,open,high,low,close,volume (oldest first).
Output: one row per bar with every reference series; empty = TA-Lib gives no value (warm-up).
"""
import sys
import numpy as np
import pandas as pd
import talib

src, dst = sys.argv[1], sys.argv[2]
df = pd.read_csv(src)
df.columns = ["date", "open", "high", "low", "close", "volume"]
o, h, l, c, v = (df[k].to_numpy(dtype=float) for k in ["open", "high", "low", "close", "volume"])

out = pd.DataFrame({"date": df["date"], "open": o, "high": h, "low": l, "close": c, "volume": v})
out["rsi14"] = talib.RSI(c, 14)
out["sma20"] = talib.SMA(c, 20)
out["sma50"] = talib.SMA(c, 50)
out["sma200"] = talib.SMA(c, 200)
out["ema20"] = talib.EMA(c, 20)
out["ema50"] = talib.EMA(c, 50)
out["wma20"] = talib.WMA(c, 20)
m, s, hist = talib.MACD(c, 12, 26, 9)
out["macd"], out["macd_signal"], out["macd_hist"] = m, s, hist
up, mid, lo = talib.BBANDS(c, 20, 2.0, 2.0, 0)          # population SD, like TradingView
out["bb_upper"], out["bb_mid"], out["bb_lower"] = up, mid, lo
out["atr14"] = talib.ATR(h, l, c, 14)
out["adx14"] = talib.ADX(h, l, c, 14)
out["plus_di14"] = talib.PLUS_DI(h, l, c, 14)
out["minus_di14"] = talib.MINUS_DI(h, l, c, 14)
k, d = talib.STOCH(h, l, c, 14, 3, 0, 3, 0)               # slow stochastic 14,3,3 (SMA)
out["stoch_k"], out["stoch_d"] = k, d
r = talib.RSI(c, 14)
sk, sd = talib.STOCH(r, r, r, 14, 3, 0, 3, 0)            # Stoch RSI 14,14,3,3 (TradingView form)
out["stochrsi_k"], out["stochrsi_d"] = sk, sd
sk28, sd28 = talib.STOCH(r, r, r, 28, 3, 0, 3, 0)        # the app's Eligible / F&O form: RSI 14, 28,3,3
out["stochrsi28_k"], out["stochrsi28_d"] = sk28, sd28
out["cci20"] = talib.CCI(h, l, c, 20)
out["willr14"] = talib.WILLR(h, l, c, 14)
out["mfi14"] = talib.MFI(h, l, c, v, 14)
out["obv"] = talib.OBV(c, v)
out["sar"] = talib.SAR(h, l, 0.02, 0.2)

# Supertrend is not in TA-Lib: Pine's ta.supertrend(3, 10), written out from its documented source.
def supertrend(h, l, c, period, mult):
    atr = talib.ATR(h, l, c, period)
    n = len(c)
    st = np.full(n, np.nan)
    dirn = np.full(n, np.nan)
    upper = lower = np.nan
    prev_st = np.nan
    for i in range(n):
        if np.isnan(atr[i]):
            continue
        hl2 = (h[i] + l[i]) / 2
        nu, nl = hl2 + mult * atr[i], hl2 - mult * atr[i]
        if np.isnan(upper):
            upper, lower = nu, nl
            d_ = 1                                       # Pine: na(atr[1]) -> direction 1 (down)
        else:
            lower = nl if (nl > lower or c[i - 1] < lower) else lower
            upper = nu if (nu < upper or c[i - 1] > upper) else upper
            if prev_st == prev_upper:
                d_ = -1 if c[i] > upper else 1
            else:
                d_ = 1 if c[i] < lower else -1
        prev_upper = upper
        prev_st = lower if d_ == -1 else upper
        st[i] = prev_st
        dirn[i] = 1 if d_ == -1 else -1                 # 1 = up trend, like the app
    return st, dirn

st, dr = supertrend(h, l, c, 10, 3.0)
out["supertrend10_3"], out["supertrend_dir"] = st, dr

out.to_csv(dst, index=False, float_format="%.10g")

# Data checks for the report: gaps and suspected splits.
dates = pd.to_datetime(df["date"])
gaps = (dates.diff().dt.days > 4).sum()
big = np.abs(np.diff(c) / c[:-1]) > 0.15
print(f"{src.split('/')[-1]}: bars={len(c)} gaps>4d={gaps} moves>15%={big.sum()} zero_vol={(v == 0).sum()}")
