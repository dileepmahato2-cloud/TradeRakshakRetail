# Five real trades, with what is behind them

Strategy: **%K crosses below 50 → %K crosses below %D**, Daily, prototype default settings (Stoch RSI 14, 28, 3, 3; stop 1%, target 2%; slippage 0.02%; 20% of ₹25,00,000 per trade, rounded down to whole lots). Backtest run 3, 1 Apr 2025 to 4 Dec 2026, all 214 F&O stocks, local database.

Every figure below is read from the stored daily candles (`broker_market_candles`, broker feed) or recomputed from them with the same engine file the screen uses. Stoch RSI needs about 47 sessions of warm-up, so it is computed over the whole stored history (from 1 Apr 2025), as the backtest does.

## 1. ETERNAL (Eternal): Target profit, Win

| | Date | Time | Price | %K | %D | Why |
|---|---|---|---:|---:|---:|---|
| Short (sell) | 2025-08-28 | Open | 321.14 | 48.10 | 54.25 | %K crosses below 50 |
| Cover (buy) | 2025-08-28 | Intraday | 314.78 | 43.43 | 48.14 | Target profit |

Quantity 7,275 · held 1 candle · gross ₹46,267.35 · charges ₹660.15 · **net ₹45,607.19**

**Daily candles** (the signal candle is marked ◆; the short is filled at the next open):

| Date | Open | High | Low | Close | Volume | %K | %D |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2025-08-21 | 324.60 | 325.90 | 321.00 | 321.80 | 2,20,56,606 | 68.17 | 67.20 |
| 2025-08-22 | 321.80 | 324.00 | 318.25 | 319.10 | 2,28,69,858 | 61.77 | 65.87 |
| 2025-08-25 | 320.00 | 323.80 | 316.55 | 319.25 | 2,08,80,240 | 52.88 | 60.94 |
| ◆ 2025-08-26 | 317.30 | 321.50 | 315.05 | 317.90 | 43,85,03,040 | 48.10 | 54.25 |
| 2025-08-28 | 321.20 | 323.10 | 313.25 | 315.50 | 4,40,20,764 | 43.43 | 48.14 |
| 2025-08-29 | 315.55 | 316.75 | 307.75 | 313.95 | 6,24,41,100 | 26.79 | 39.44 |

**Volume screen on the signal candle 2025-08-26** (all three must hold):

| Condition | Value | Compared with | Holds |
|---|---:|---:|---|
| Volume > 20-session average volume | 43,85,03,040 | 4,68,97,964 | Yes |
| Volume > previous session's volume | 43,85,03,040 | 2,08,80,240 | Yes |
| Close < previous close | 317.90 | 319.25 | Yes |

**Stoch RSI cross on the signal candle:** %K went from 52.88 on 2025-08-25 to 48.10 on 2025-08-26, crossing below 50.

**Prices:** short at the 2025-08-28 open 321.20 less 0.02% slippage = 321.14. Target = entry − 2% = 314.72; that day's low was 313.25; covered at the target plus 0.02% slippage = 314.78.

**Charges** (F&O futures rates in force on the trade dates; value sold ₹23,36,294, bought ₹22,90,025):

| Charge | ₹ |
|---|---:|
| Brokerage | 40.00 |
| STT (sell side) | 467.26 |
| Exchange charges | 80.04 |
| SEBI fee | 4.63 |
| Stamp duty (buy side) | 45.80 |
| GST 18% | 22.44 |
| **Total, recomputed** | **660.16** |
| Total, stored by the backtest | 660.15 |

Gross = (short price − cover price) × quantity = (321.14 − 314.78) × 7,275 = ₹46,269.00.

---

## 2. INDIGO (Interglobe Aviation): Target profit, Win

| | Date | Time | Price | %K | %D | Why |
|---|---|---|---:|---:|---:|---|
| Short (sell) | 2025-12-03 | Open | 5,673.87 | 46.92 | 63.87 | %K crosses below 50 |
| Cover (buy) | 2025-12-04 | Intraday | 5,561.50 | 6.90 | 25.31 | Target profit |

Quantity 450 · held 2 candles · gross ₹50,564.35 · charges ₹717.08 · **net ₹49,847.27**

**Daily candles** (the signal candle is marked ◆; the short is filled at the next open):

| Date | Open | High | Low | Close | Volume | %K | %D |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2025-11-27 | 5,913.00 | 5,959.00 | 5,886.50 | 5,919.00 | 4,72,382 | 67.78 | 60.10 |
| 2025-11-28 | 5,922.00 | 5,936.50 | 5,885.00 | 5,901.50 | 2,73,162 | 77.89 | 68.12 |
| 2025-12-01 | 5,890.00 | 5,916.50 | 5,763.00 | 5,794.00 | 5,86,223 | 66.78 | 70.82 |
| ◆ 2025-12-02 | 5,792.00 | 5,805.50 | 5,680.00 | 5,697.50 | 11,79,053 | 46.92 | 63.87 |
| 2025-12-03 | 5,675.00 | 5,694.00 | 5,570.50 | 5,595.50 | 10,62,464 | 22.10 | 45.27 |
| 2025-12-04 | 5,520.00 | 5,573.00 | 5,397.00 | 5,436.50 | 41,18,078 | 6.90 | 25.31 |
| 2025-12-05 | 5,406.00 | 5,475.00 | 5,265.00 | 5,370.50 | 67,00,523 | 0.00 | 9.67 |

**Volume screen on the signal candle 2025-12-02** (all three must hold):

| Condition | Value | Compared with | Holds |
|---|---:|---:|---|
| Volume > 20-session average volume | 11,79,053 | 7,76,553 | Yes |
| Volume > previous session's volume | 11,79,053 | 5,86,223 | Yes |
| Close < previous close | 5,697.50 | 5,794.00 | Yes |

**Stoch RSI cross on the signal candle:** %K went from 66.78 on 2025-12-01 to 46.92 on 2025-12-02, crossing below 50.

**Prices:** short at the 2025-12-03 open 5,675.00 less 0.02% slippage = 5,673.87. Target = entry − 2% = 5,560.39; that day's low was 5,397.00; covered at the target plus 0.02% slippage = 5,561.50.

**Charges** (F&O futures rates in force on the trade dates; value sold ₹25,53,242, bought ₹25,02,675):

| Charge | ₹ |
|---|---:|
| Brokerage | 40.00 |
| STT (sell side) | 510.65 |
| Exchange charges | 87.47 |
| SEBI fee | 5.06 |
| Stamp duty (buy side) | 50.05 |
| GST 18% | 23.85 |
| **Total, recomputed** | **717.08** |
| Total, stored by the backtest | 717.08 |

Gross = (short price − cover price) × quantity = (5,673.87 − 5,561.50) × 450 = ₹50,566.50.

---

## 3. CIPLA (Cipla): %K crosses below %D, Win

| | Date | Time | Price | %K | %D | Why |
|---|---|---|---:|---:|---:|---|
| Short (sell) | 2025-12-09 | Open | 1,497.30 | 45.70 | 44.64 | %K crosses below 50 |
| Cover (buy) | 2025-12-10 | Open | 1,492.30 | 25.14 | 40.64 | %K crosses below %D |

Quantity 1,700 · held 1 candle · gross ₹8,503.54 · charges ₹716.77 · **net ₹7,786.77**

**Daily candles** (the signal candle is marked ◆; the short is filled at the next open):

| Date | Open | High | Low | Close | Volume | %K | %D |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2025-12-03 | 1,516.70 | 1,522.80 | 1,495.10 | 1,508.00 | 10,34,323 | 24.91 | 26.66 |
| 2025-12-04 | 1,503.10 | 1,525.70 | 1,503.10 | 1,521.00 | 7,26,473 | 37.15 | 29.62 |
| 2025-12-05 | 1,525.00 | 1,528.00 | 1,513.60 | 1,520.80 | 8,13,485 | 51.09 | 37.71 |
| ◆ 2025-12-08 | 1,515.10 | 1,520.50 | 1,494.30 | 1,497.60 | 12,63,559 | 45.70 | 44.64 |
| 2025-12-09 | 1,497.60 | 1,502.40 | 1,486.50 | 1,490.60 | 16,46,840 | 25.14 | 40.64 |
| 2025-12-10 | 1,492.00 | 1,505.70 | 1,484.80 | 1,490.90 | 13,16,274 | 4.01 | 24.95 |
| 2025-12-11 | 1,492.00 | 1,513.40 | 1,492.00 | 1,512.30 | 6,06,130 | 25.35 | 18.17 |

**Volume screen on the signal candle 2025-12-08** (all three must hold):

| Condition | Value | Compared with | Holds |
|---|---:|---:|---|
| Volume > 20-session average volume | 12,63,559 | 11,00,095 | Yes |
| Volume > previous session's volume | 12,63,559 | 8,13,485 | Yes |
| Close < previous close | 1,497.60 | 1,520.80 | Yes |

**Stoch RSI cross on the signal candle:** %K went from 51.09 on 2025-12-05 to 45.70 on 2025-12-08, crossing below 50.

**Prices:** short at the 2025-12-09 open 1,497.60 less 0.02% slippage = 1,497.30. Exit rule: %K crossed below %D on the candle before 2025-12-10; the cover is at the 2025-12-10 open. Covered at the 2025-12-10 open 1,492.00 plus 0.02% slippage = 1,492.30.

**Charges** (F&O futures rates in force on the trade dates; value sold ₹25,45,410, bought ₹25,36,910):

| Charge | ₹ |
|---|---:|
| Brokerage | 40.00 |
| STT (sell side) | 509.08 |
| Exchange charges | 87.92 |
| SEBI fee | 5.08 |
| Stamp duty (buy side) | 50.74 |
| GST 18% | 23.94 |
| **Total, recomputed** | **716.77** |
| Total, stored by the backtest | 716.77 |

Gross = (short price − cover price) × quantity = (1,497.30 − 1,492.30) × 1,700 = ₹8,500.00.

---

## 4. BANDHANBNK (Bandhan Bank): Stop loss, Loss

| | Date | Time | Price | %K | %D | Why |
|---|---|---|---:|---:|---:|---|
| Short (sell) | 2025-09-16 | Open | 162.47 | 45.06 | 54.07 | %K crosses below 50 |
| Cover (buy) | 2025-09-17 | Intraday | 164.12 | 33.53 | 37.32 | Stop loss |

Quantity 14,400 · held 2 candles · gross ₹-23,867.91 · charges ₹663.93 · **net ₹-24,531.83**

**Daily candles** (the signal candle is marked ◆; the short is filled at the next open):

| Date | Open | High | Low | Close | Volume | %K | %D |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2025-09-10 | 165.00 | 168.19 | 164.10 | 166.80 | 32,09,866 | 52.76 | 45.90 |
| 2025-09-11 | 166.70 | 168.75 | 166.14 | 166.59 | 17,25,062 | 58.21 | 51.63 |
| 2025-09-12 | 166.59 | 167.23 | 164.24 | 164.87 | 21,80,973 | 58.94 | 56.64 |
| ◆ 2025-09-15 | 166.00 | 166.17 | 161.80 | 162.14 | 57,50,385 | 45.06 | 54.07 |
| 2025-09-16 | 162.50 | 163.69 | 159.81 | 162.67 | 65,84,222 | 33.37 | 45.79 |
| 2025-09-17 | 163.50 | 164.54 | 162.55 | 164.28 | 46,19,945 | 33.53 | 37.32 |
| 2025-09-18 | 165.35 | 168.88 | 165.17 | 166.91 | 91,98,376 | 48.23 | 38.38 |

**Volume screen on the signal candle 2025-09-15** (all three must hold):

| Condition | Value | Compared with | Holds |
|---|---:|---:|---|
| Volume > 20-session average volume | 57,50,385 | 34,48,927 | Yes |
| Volume > previous session's volume | 57,50,385 | 21,80,973 | Yes |
| Close < previous close | 162.14 | 164.87 | Yes |

**Stoch RSI cross on the signal candle:** %K went from 58.94 on 2025-09-12 to 45.06 on 2025-09-15, crossing below 50.

**Prices:** short at the 2025-09-16 open 162.50 less 0.02% slippage = 162.47. Stop = entry + 1% = 164.09; that day's high was 164.54; covered at the stop plus 0.02% slippage = 164.13.

**Charges** (F&O futures rates in force on the trade dates; value sold ₹23,39,568, bought ₹23,63,328):

| Charge | ₹ |
|---|---:|
| Brokerage | 40.00 |
| STT (sell side) | 467.91 |
| Exchange charges | 81.36 |
| SEBI fee | 4.70 |
| Stamp duty (buy side) | 47.27 |
| GST 18% | 22.69 |
| **Total, recomputed** | **663.93** |
| Total, stored by the backtest | 663.93 |

Gross = (short price − cover price) × quantity = (162.47 − 164.12) × 14,400 = ₹-23,760.00.

---

## 5. DIXON (Dixon Technologies): Stop loss, Loss

| | Date | Time | Price | %K | %D | Why |
|---|---|---|---:|---:|---:|---|
| Short (sell) | 2025-11-25 | Open | 14,659.07 | 37.83 | 53.47 | %K crosses below 50 |
| Cover (buy) | 2025-11-26 | Intraday | 14,808.62 | 28.05 | 29.42 | Stop loss |

Quantity 150 · held 2 candles · gross ₹-22,432.77 · charges ₹626.85 · **net ₹-23,059.62**

**Daily candles** (the signal candle is marked ◆; the short is filled at the next open):

| Date | Open | High | Low | Close | Volume | %K | %D |
|---|---:|---:|---:|---:|---:|---:|---:|
| 2025-11-19 | 15,697.00 | 15,775.00 | 15,366.00 | 15,540.00 | 1,78,897 | 76.53 | 69.84 |
| 2025-11-20 | 15,600.00 | 15,600.00 | 15,264.00 | 15,313.00 | 2,04,503 | 68.63 | 72.47 |
| 2025-11-21 | 15,310.00 | 15,310.00 | 14,921.00 | 14,965.00 | 2,07,477 | 53.96 | 66.37 |
| ◆ 2025-11-24 | 14,965.00 | 14,990.00 | 14,599.00 | 14,669.00 | 2,66,515 | 37.83 | 53.47 |
| 2025-11-25 | 14,662.00 | 14,797.00 | 14,380.00 | 14,401.00 | 2,57,302 | 22.40 | 38.06 |
| 2025-11-26 | 14,473.00 | 14,877.00 | 14,374.00 | 14,825.00 | 2,86,601 | 28.05 | 29.42 |
| 2025-11-27 | 14,860.00 | 14,890.00 | 14,535.00 | 14,643.00 | 1,51,098 | 35.58 | 28.67 |

**Volume screen on the signal candle 2025-11-24** (all three must hold):

| Condition | Value | Compared with | Holds |
|---|---:|---:|---|
| Volume > 20-session average volume | 2,66,515 | 2,40,252 | Yes |
| Volume > previous session's volume | 2,66,515 | 2,07,477 | Yes |
| Close < previous close | 14,669.00 | 14,965.00 | Yes |

**Stoch RSI cross on the signal candle:** %K went from 53.96 on 2025-11-21 to 37.83 on 2025-11-24, crossing below 50.

**Prices:** short at the 2025-11-25 open 14,662.00 less 0.02% slippage = 14,659.07. Stop = entry + 1% = 14,805.66; that day's high was 14,877.00; covered at the stop plus 0.02% slippage = 14,808.62.

**Charges** (F&O futures rates in force on the trade dates; value sold ₹21,98,861, bought ₹22,21,293):

| Charge | ₹ |
|---|---:|
| Brokerage | 40.00 |
| STT (sell side) | 439.77 |
| Exchange charges | 76.47 |
| SEBI fee | 4.42 |
| Stamp duty (buy side) | 44.43 |
| GST 18% | 21.76 |
| **Total, recomputed** | **626.85** |
| Total, stored by the backtest | 626.85 |

Gross = (short price − cover price) × quantity = (14,659.07 − 14,808.62) × 150 = ₹-22,432.50.

---

Recomputed and stored charge totals can differ by a few paise because the table shows prices rounded to two decimals.
