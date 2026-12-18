# Qualified Stocks Strategy Builder: calculation audit (2026-12-17)

"Strategy Builder" here means the one on the **Qualified Stocks** screen. It runs rules over your
uploaded stock file, after a Base Filter. Only the calculation, its plain-English text, its counts
and its tests were changed. The screen gained only a warning list after an upload and a
"Skipped: missing data" count on the results.

## 1. Where each step happens, in simple words

| Step | Code | How it works |
|---|---|---|
| Read the uploaded columns | `service/qsw/QswFile.java` `read()`, `number()`, `missing()` | Reads the .xlsx or .csv. A column is a **number column** when at least 80% of its filled cells are numbers (Price always is). Numbers are cleaned of commas, spaces, %, ₹/$/€/£, "Rs"/"INR", and "(45)" means −45. Empty, N/A, NA, #N/A, -, —, null and none count as **empty**. |
| Evaluate one rule | `QswRules.evalRule()` | Each rule is data: a column, one of 9 fixed operators, and a number, a text or another column. Numbers are compared as numbers with a small tolerance. Text is compared ignoring case and extra spaces. An empty value makes the rule **false** for that stock, and the stock is flagged "missing data". |
| Combine rules | `QswRules.evalGroup()` | A group joins its items with **one** word, AND or OR. A bracket is a group inside a group, up to 4 levels deep. Every rule is looked at, so the matched list is complete and order cannot matter. An empty bracket is ignored. |
| Base Filter, then rules, then counts | `QswRules.run()`, called by `QswService.run()` | For each stock: Base Filter first; only if it passes are the strategy rules checked. It counts total, after base filter, qualified, skipped for missing data, and no earlier value for "crosses". The run and each qualified stock's matched rules are saved. |
| Plain English | `QswRules.describe()` | Built from the same rule data the evaluator reads, e.g. "RSI is less than 45 OR (Volume is greater than 1,000,000 AND Price is greater than 100)". |

**Precedence (AND before OR):** a group has a single joining word. So "A OR B AND C" can only be
built with an explicit bracket, as either A OR (B AND C) or (A OR B) AND C, and the screen shows
which. There is no hidden precedence to get wrong. Both forms are tested and give different,
correct answers.

**Safety:** no `eval`, `new Function`, script engine or expression parser anywhere, on the server
or in the screen (searched). A rule can only name a column, one of the 9 operators and a value,
and anything else is refused when the strategy is saved.

## 2. What was wrong and is fixed

| # | What was wrong | Example input | Wrong result (before) | Correct result (now) |
|---|---|---|---|---|
| 1 | Empty / N/A / "-" / text in a number column refused the **whole file** | RSI = `N/A` on one row of 500 | Upload refused: "N/A is not a number" | File saved. Rules on RSI are false for that stock, which is counted under "Skipped: missing data". Text like `oops` is listed as a warning. Price must still be a number. |
| 2 | A repeated symbol refused the whole file | AAA on rows 2 and 4 | Upload refused | Warning "AAA appears again (also on row 2); row 4 is used". The latest row is kept, and no stock appears twice. |
| 3 | Number formats not read | `$12.40`, `1 250`, `(45)`, `INR 50`, `50 INR`, `−3` (Unicode minus) | Not a number, which could also flip the column to text | 12.4, 1250, −45, 50, 50, −3 |
| 4 | Placeholders counted against a column being numeric | RSI with 3 × `N/A` out of 10 | Column typed **text**, so "RSI < 45" refused | Column is **number**; the 3 stocks are skipped for missing data |
| 5 | Text compare did not ignore extra inner spaces | Sector `Financial   Services` vs rule "Financial Services" | false | true |
| 6 | Between with two column bounds that came out reversed was silently swapped | Price 100, between High 110 and Low 90 | true (range swapped) | false: a low end above the high end matches nothing. A number range like that is refused when saved, as before. |
| 7 | `>` and `<` had no tolerance while `=` did, so a value equal to the level could be both "=" and ">" | X = 0.1 + 0.2, rule X > 0.3 | true | false (X = 0.3 is true, as before) |
| 8 | Empty bracket inside OR counted as true, so every stock passed (only if an un-cleaned strategy reached the evaluator; saving drops empty brackets) | A OR () with A false | true | false (the empty bracket is ignored) |
| 9 | No count of stocks that failed only because data was missing | 3 of 10 RSI cells empty | Nothing said | "⚠ Skipped: missing data: 3" on screen and in the CSV export (new columns, migration V115) |
| 10 | "Crosses" with no earlier upload failed silently | Stock not in the previous upload | Not qualified, no reason | Not qualified, and "ⓘ N stocks could not be judged on crosses: it needs the same stock in your previous upload" |
| 11 | Plain English did not say what the code does for two operators | between / crosses | "RSI is between 40 and 60", "RSI crosses above 45" | "RSI is between 40 and 60 (both included)", "RSI crosses above 45 since the previous upload" |

## 3. Final table

| Part | Status | Notes |
|---|---|---|
| Operators >, <, >=, <= | Correct (tolerance made consistent, #7) | Boundary tested at 44.99 / 45 / 45.01 |
| = and != on decimals | Correct | Tolerance 1e-9 relative to the size of the numbers: 0.1+0.2 = 0.3, and 45.0001 ≠ 45 |
| = and != on text | **Fixed** (#5) | Case and all extra spaces ignored |
| between | **Fixed** (#6, #11) | Both ends included; min > max refused when saved, and matches nothing when read from columns |
| crosses above / below | Correct formula, **Fixed** reporting (#10, #11) | Previous at or below the level AND now above it (and the opposite). Needs the stock in the previous upload; otherwise not qualified, and counted with a message. |
| Numbers as numbers ("9" vs "10") | Correct | 9 > 10 is false; a column is numeric only when ≥ 80% of its filled cells are numbers |
| Commas, %, currency, spaces | **Fixed** (#3) | ₹ $ € £ Rs INR, Indian and Western commas, inner spaces, (45), Unicode minus |
| Empty / N/A / "-" / non-numeric | **Fixed** (#1, #4, #9) | Rule false for that stock, run never stops, count shown |
| Column vs column, same type | Correct | Number vs text refused when saved and again at run time |
| AND / OR / brackets / deep nesting | Correct (#8 fixed) | 4 levels tested; a 5th level is refused |
| Empty group, single rule, deleted rule | **Fixed** (#8) | |
| Reordering | Correct | 4 orderings × AND/OR × 200 random rows: identical results and matched rules |
| Base Filter first; qualified ≤ after base ≤ total | Correct | Structural in `QswRules.run()`, and tested |
| Matched rules per stock | Correct | Lists every rule that held for that stock (in an OR, a rule inside a failed bracket that held on its own is listed too) |
| Duplicate symbols | **Fixed** (#2) | Warning, latest row used |
| Same data, same result | Correct | 20 repeated runs identical; rows are processed in upload order |
| Plain-English text | **Fixed** (#11) | Built from the same data the evaluator reads |
| No user text run as code | Correct | No eval / new Function / script engine anywhere |
| Speed | Correct | 1,000 stocks parsed and run in 223 ms (limit set at 2 s); counts match a plain hand-written loop |
| The 80% rule for number columns | **Needs your decision** | In a very small file, one junk value can make a column "text". Example: 3 numbers + 1 "oops" = 75%. Rules on that column are then refused with "this column holds text" rather than run. In normal-sized files it behaves as you asked. Options: keep 80%, lower it, or let you set a column's type on upload. |

## 4. Tests

- **Table-driven cases:** `QswCalculationAuditTest` has 133 cases, each with area, rule, input
  row, expected, actual and PASS/FAIL. They cover:
  - every operator at the boundary;
  - the data types and empty values;
  - AND, OR, brackets and reordering;
  - the Base Filter and counts, duplicates and the plain-English text;
  - a 1,000-stock file.

  The table is written to `target/qsw-calculation-cases.csv`; a copy is in
  `screenshots/qualified-stocks/calculation-cases.csv`. **133 of 133 pass.**
- **Changed existing tests:** two existing tests now expect the new behaviour:
  - `QswFileTest`: a duplicate symbol and a non-number cell are warnings, not errors.
  - `QswRulesTest`: the between text says "(both included)".
- **Hand check:** `tools/qs-handcheck/`. It takes the real NSE daily closes of 10 stocks for
  3 and 4 Dec 2026, formatted with ₹, Indian commas and %. It runs two strategies through the
  real app: a Base Filter plus OR of AND brackets with an inclusive between, and a Base Filter
  plus "crosses above" against the previous upload. It then compares them with `hand_calc.py`,
  which shares no code with the app. **20 of 20 stock results and both count lines match**
  (`screenshots/qualified-stocks/handcheck-results.csv`).
- **Full suite:** 1,044 back-end tests pass, 0 fail; the production front-end build succeeds.

## 5. What could not be verified

- **Excel-specific cells:** formulas with errors (`#DIV/0!`), merged cells and dates in number
  columns were not tested with real workbooks. CSV and simple .xlsx were tested.
- **Very large files:** only up to 1,000 stocks for speed. The 10,000-row upload limit was not
  timed end to end through the server.
- **The live check used a student login:** the rules run the same way for every role, and only
  who may see whose data differs (unchanged).
