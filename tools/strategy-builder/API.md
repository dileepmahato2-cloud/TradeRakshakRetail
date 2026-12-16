# Strategy Builder API (`/api/sb`)

The contract between the module (`src/api/*.ts`) and the server. Bodies and answers are the types in
`src/types/*.ts`, inside the app's usual `{success, message, data, errorCode}` envelope.

**On every endpoint**
- A login is needed, and the permission in the table. Permissions are the existing "My Logic" ones, so whoever
  may use the Strategy Builder today may use this. They are enforced even while access control only watches.
- Only your own records. Someone else's id answers 404, the same as one that does not exist.
- With `feature.strategy_builder_v2` off, every address here answers 404.
- Errors: 400 unreadable request, 404 not found, 409 not possible in this state, 422 validation (with the module's
  `V…` messages and their paths), 429 a limit was reached, 503 the engine (Node) is not available.

**V** = `my_logic.view`, **C** = `my_logic.create`, **E** = `my_logic.edit`, **D** = `my_logic.delete`.
Stopping or cancelling your own work needs only View, so it stays possible if a permission is taken away meanwhile.

## Catalogue, checks

| # | Method | Path | Needs | Module call | What it does |
|---|---|---|---|---|---|
| 1 | GET | `/catalog/indicators` | V | `catalog.indicators` | Indicators with parameters, defaults and limits |
| 2 | GET | `/config` | V | new: replaces `PLAN_LIMITS`, `DATA_START`, `DATA_END` | Your limits, the dates and timeframes with data, the engine version |
| 3 | POST | `/strategies/validate` | V | `strategies.validate` | Every problem in a definition, by condition path |
| 4 | POST | `/data/coverage` | V | `data.coverage` | Coverage per symbol, gaps, whether a run is allowed |

## Strategies

| # | Method | Path | Needs | Module call | What it does |
|---|---|---|---|---|---|
| 5 | GET | `/strategies` | V | `strategies.list` | Your strategies, newest first, with the last backtest |
| 6 | POST | `/strategies` | C | `strategies.create` | New strategy: a draft, or validated as version 1 |
| 7 | GET | `/strategies/{id}` | V | `strategies.get` | Strategy and its current version |
| 8 | PUT | `/strategies/{id}` | E | `strategies.saveVersion` | Validate; a new version if anything changed |
| 9 | PUT | `/strategies/{id}/draft` | E | `strategies.saveDraft` | Autosave. Never makes a version |
| 10 | POST | `/strategies/{id}/duplicate` | C | `strategies.duplicate` | "Copy of …" at version 1 |
| 11 | PUT | `/strategies/{id}/watched` | E | `strategies.setWatched` | Star or unstar |
| 12 | PUT | `/strategies/{id}/archived` | E | `strategies.setArchived` | Archive or bring back |
| 13 | DELETE | `/strategies/{id}` | D | `strategies.remove` | Drafts and archived ones only. Hidden, not erased |
| 14 | GET | `/strategies/{id}/versions` | V | `strategies.versions` | History; `?compare=v1,v2` returns those two |
| 15 | POST | `/strategies/{id}/versions/{versionId}/restore` | E | `strategies.restoreVersion` | An old version as a new one |

## Backtests

| # | Method | Path | Needs | Module call | What it does |
|---|---|---|---|---|---|
| 16 | POST | `/backtests` | C | `backtests.start` | Validate, check coverage, queue. Answers at once with the run |
| 17 | GET | `/backtests` | V | `backtests.list` | Your runs without trades; `?strategyId=` |
| 18 | GET | `/backtests/{runId}` | V | `backtests.get` | Status, metrics, equity, settings, log, trades |
| 19 | GET | `/backtests/{runId}/trades` | V | (spec section 8) | Ledger by page and filter; `?format=csv` downloads it |
| 20 | POST | `/backtests/{runId}/cancel` | V | `backtests.cancel` | Stop it |
| 21 | DELETE | `/backtests/{runId}` | D | `backtests.remove` | Delete a finished run and its trades |

## Optimisation

| # | Method | Path | Needs | Module call | What it does |
|---|---|---|---|---|---|
| 22 | GET | `/strategies/{id}/tunables` | V | `optimize.tunables` | Parameters of the current version that can be varied |
| 23 | POST | `/optimizations` | C | `optimize.start` | Validate ranges, count combinations, queue |
| 24 | GET | `/optimizations` | V | `optimize.list` | Your jobs without the result tables |
| 25 | GET | `/optimizations/{id}` | V | `optimize.get` | A job with its results |
| 26 | POST | `/optimizations/{id}/cancel` | V | `optimize.cancel` | Stop it |
| 27 | POST | `/optimizations/{id}/variants` | C | `optimize.saveVariant` | One combination as a new strategy |
| 28 | DELETE | `/optimizations/{id}` | D | `optimize.remove` | Delete a finished job |

## Paper trading (simulated fills only; nothing here can reach a broker)

| # | Method | Path | Needs | Module call | What it does |
|---|---|---|---|---|---|
| 29 | POST | `/paper/{versionId}/start` | C | `paper.start` | Start a version that has a completed backtest |
| 30 | POST | `/paper/{versionId}/stop` | V | `paper.stop` | Stop its session |
| 31 | GET | `/paper/sessions` | V | `paper.list` | Your sessions with the latest signals |
| 32 | GET | `/paper/sessions/{id}` | V | `paper.get` | One session: positions, trades, signals, comparison |
| 33 | POST | `/paper/sessions/{id}/pause` | V | `paper.pause` | Pause |
| 34 | POST | `/paper/sessions/{id}/resume` | C | `paper.resume` | Resume |
| 35 | GET | `/data/symbols` | V | `data.symbols` | Stocks with stored prices matching `?q=`, for the watchlist picker |
| 36 | DELETE | `/paper/sessions/{id}` | D | `paper.remove` | Delete a stopped session |

## Progress

| # | Method | Path | Needs | Module call | What it does |
|---|---|---|---|---|---|
| 37 | GET | `/activity` | V | `events.on` | Your open runs, jobs and sessions with progress, and what finished since `?since=` |

The page asks every 2 seconds while a run or optimisation is open, every 15 while only paper sessions are, and not
at all otherwise. The app's live stream (SSE) is not used: it sends everything to everyone and carries the login
token in its address.

## Jobs

A queued row is the job. One worker claims the oldest (`FOR UPDATE SKIP LOCKED`), starts a Node process with the
engine from `src/core` and `src/engine`, sends the definition, settings and candles to its standard input and reads
progress and the result back. Node never gets a database login. One engine job runs at a time on the whole server.
A worker writes a heartbeat; after a restart an interrupted job is tried once more, then marked failed with the reason.

Definitions are checked by the same process (`src/core/validation.ts`), so there is one set of rules. If Node is
missing, drafts still save; saving a version, backtests and paper trading answer 503 and say why.

## Limits (Application Settings, same for every plan for now)

| Setting | Default | Over the limit |
|---|---|---|
| `sb.limit.concurrent_backtests` | 2 queued or running | 429 |
| `sb.limit.stored_runs` | 25 | The oldest finished run goes when a new one starts; never one that an active paper session is compared with |
| `sb.limit.optimization_combinations` | 200 | 422 |
| `sb.limit.stored_optimizations` | 10 | The oldest finished job goes |
| `sb.limit.active_paper_sessions` | 3 | 429 |
| `sb.engine.node_path` | `node` | Where Node is, if it is not on the PATH |
| `sb.engine.memory_mb` | 384 | The most memory one engine process may use |
| `sb.engine.timeout_minutes` | 15 | A longer job is stopped and marked failed |
