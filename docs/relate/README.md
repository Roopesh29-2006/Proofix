# DevBuddy on Relate by Neo4j

DevBuddy stores what it measures about an app - its code, load-test runs, the problems its rules
found, the fixes tried and the proofs of those fixes - as one connected graph in Relate. People and
AI agents can then ask, in Cypher, why the app is slow and see the measured proof.

## See it as a picture

Open `examples/relate/view/index.html` (double-click; no install, no network). It shows checkout
from the endpoint to the database tables, every measured run on a slider, and each proven fix
before and after. Every measured number in it is Relate's answer to a query in
`examples/relate/view/queries/`. What it leaves out, and how to rebuild its data:
`docs/relate/GRAPH-VIEW-STATUS.md`.

## Live in your browser

On the hosted page, `examples/relate/view/` on this repository's GitHub Pages site, Relate itself
runs inside the browser (the official WebAssembly build). Press one of the five questions or write
your own Cypher; nothing is installed and nothing is sent anywhere. The five questions return the
same rows as native relate. How that is tested, and how to serve the page yourself:
`docs/relate/WASM-STATUS.md`.

## Try it without building DevBuddy

From a clone of this repository. Install relate (commands from relatedb.ai), then ask question 1
("why is checkout slow?") and question 5 ("did the fix work?") of the committed QuickCart store.

Windows (PowerShell; open a new terminal after the install so `relate` is on the PATH):

```
irm https://relatedb.ai/install.ps1 | iex
Get-Content examples\relate\questions\1-why-is-it-slow.cypher | relate query --markdown -d examples\relate\quickcart.rl --param method=POST --param path=/checkout
Get-Content examples\relate\questions\5-did-the-fix-work.cypher | relate query --markdown -d examples\relate\quickcart.rl --param kind=MANY_DB_CALLS
```

Linux or macOS (the installer puts `relate` in `~/.local/bin`; add that folder to the PATH if it is not there):

```
curl -sSfL https://relatedb.ai/install.sh | bash
relate query --markdown -d examples/relate/quickcart.rl --param method=POST --param path=/checkout < examples/relate/questions/1-why-is-it-slow.cypher
relate query --markdown -d examples/relate/quickcart.rl --param kind=MANY_DB_CALLS < examples/relate/questions/5-did-the-fix-work.cypher
```

Question 1, expected output:

| slowestRun                         | users | p95Ms    | finding         | at                                               | tbl         | dbCallsPerRequest | callsFromStep | waitShare |
|------------------------------------|-------|----------|-----------------|--------------------------------------------------|-------------|-------------------|---------------|-----------|
| "20261129-152853-eb2bdf-users-100" | 100   | 3084.211 | "POOL_WAIT"     | <null>                                           | <null>      | <null>            | <null>        | 0.892     |
| "20261129-152853-eb2bdf-users-100" | 100   | 3084.211 | "MANY_DB_CALLS" | "com.quickcart.demo.CartItemRepository.findById" | "cart_item" | 53.0              | 50.0          | <null>    |

The slowest measured run of `POST /checkout` (100 users, p95 3,084 ms) spent 89.2% of its time
waiting for a database connection, and made 53 database calls per checkout, 50 of them from
`CartItemRepository.findById` on `cart_item` (an N+1).

Question 5, expected output:

| branch                  | edges              | verdict           | users | beforeP95Ms | afterP95Ms | testsFailedAfter | answersSame | date                             |
|-------------------------|--------------------|-------------------|-------|-------------|------------|------------------|-------------|----------------------------------|
| "feature/angiogram-map" | ["TRIED"]          | "NO REAL CHANGE"  | 100   | 2594.0      | 2417.7     | 0                | true        | "2026-11-28T13:38:14.238539400Z" |
| "fix/batch-cart-items"  | ["FIXES", "TRIED"] | "BROKE SOMETHING" | 100   | 915.6       | 144.9      | 0                | false       | "2026-11-28T08:43:49.139282600Z" |
| "fix/batch-cart-items"  | ["FIXES", "TRIED"] | "PROVEN"          | 100   | 1082.1      | 141.6      | 0                | true        | "2026-11-28T09:23:45.670060800Z" |
| "fix/batch-cart-items"  | ["FIXES", "TRIED"] | "PROVEN"          | 100   | 2026.6      | 299.0      | 0                | true        | "2026-11-29T11:25:05.611899300Z" |
| "fix/pool-only"         | ["TRIED"]          | "IMPROVED"        | 100   | 1126.2      | 601.1      | 0                | true        | "2026-11-28T09:29:43.513333300Z" |

FIXES and TRIED belong to the branch, not to one proof; each row is one proof of that branch. The BROKE SOMETHING row is an earlier version of `fix/batch-cart-items` that was faster but changed the answers (answersSame false); DevBuddy rejected it, and only the later version was PROVEN.

Only `fix/batch-cart-items` FIXES the N+1 (verdict PROVEN, finding gone in the after run). The
other branches only TRIED: `fix/pool-only` made p95 better but the N+1 was still there.

## Agent access (MCP, read-only)

```
relate serve --mcp stdio --database examples/relate/quickcart.rl --read-only
```

Read-only, the server offers only `read_cypher` and `get_schema` (checked with relate 1.6.0); no
tool can change the store. To add it to Claude Code (stdio is the default transport; everything
after `--` is the server command; give the full path to the store):

```
claude mcp add devbuddy-graph -- relate serve --mcp stdio --database <path-to-repo>/examples/relate/quickcart.rl --read-only
```

Then ask, for example: "Using devbuddy-graph, why is POST /checkout slow, and did any fix work?"

## How DevBuddy uses Relate, and why

- One file per app. A `.rl` store is a single file: commit it, share it, open it later, inspect it
  with plain Cypher. It is embedded, so it works offline and the app's data stays on the laptop
  (the relate CLI itself sends anonymous usage metrics unless you run `relate telemetry off`).
- DevBuddy's runner already keeps its code maps and measured runs in Relate (through the Relate
  library); the export reads those maps read-only.
- The export is plain Cypher: `devbuddy graph export` writes `<name>.cypher` (CREATE and MATCH
  statements, every string escaped) and builds `<name>.rl` from it with the relate CLI, run
  without a shell. The `.cypher` is readable and can be loaded into any Cypher database.
- Before anything is written, a guard refuses file paths, host names, addresses, secrets and SQL
  text, naming the node and property but never printing the value.

## Run it on your own app

```
devbuddy graph export --config devbuddy.yml --out myapp.rl
```

Options: `--graph <map.rl>` (by default, the map `devbuddy chat --config` keeps for this app),
`--report <dir>` (more `devbuddy test` reports; `devbuddy-reports/` next to the config is read
anyway), `--relate <path>` (when relate is not on the PATH). The command prints which map it used
and, per layer, what it added or why it skipped it.

| Layer | What it needs |
|---|---|
| L1 code | `target.appDir` in the config: a Java (Spring) app's source |
| L2 runtime | measured runs on the map (`devbuddy chat --config` load tests), or a `devbuddy test` report; tables need Spring Data repositories in the code |
| L3 findings | runs with traces (DevBuddy starts the app with tracing in local mode) |
| L4 proof | `prove_fix` results in DevBuddy's chats on that map |

Honest limits:

- The full graph (L1 to L4) is for Spring Boot apps DevBuddy can start, trace and prove fixes on.
- Other Java apps, or apps DevBuddy cannot start: the code graph (L1), plus rate-test runs if a
  `devbuddy test` report exists.
- The code map reads Java only; for apps in other languages there is no code graph yet.
- Table names come from the code (repository entity, `@Table` or `@Entity` name, or Spring's
  default naming), not from traces: DevBuddy never keeps SQL text. Tables carry `source: 'code'`.
- Only measured numbers are exported. A value that was not measured is left out, never estimated
  (map runs have no p50; a repository method never traced has no `timesPerRequest`).

`examples/relate/petclinic.rl` shows the partial case: Spring PetClinic was rate-tested but never
traced, so it has L1 and L2 only.

## The schema

```
(:Endpoint {method, path}) -[:HANDLED_BY]-> (:Method {class, name}) -[:CALLS]-> (:Method)
(:Method) -[:QUERIES {timesPerRequest}]-> (:Table {name, source: 'code'})
(:Method) -[:CALLS_OUT]-> (:OutsideService {name})
(:Run {id, date, users, seconds}) -[:TESTED {p95, errors}]-> (:Endpoint)
(:Run {id, date, perSecond, p50, p95, p99})            rate-test levels
(:Run) -[:FOUND {measured numbers}]-> (:Finding {kind, role, summary}) -[:AT]-> (:Method)
(:Fix {branch}) -[:PROVED_BY]-> (:Proof {verdict, users, beforeP95, afterP95, tests, answersSame})
(:Proof) -[:BEFORE]-> (:Run)    (:Proof) -[:AFTER]-> (:Run)
(:Fix) -[:FIXES]-> (:Finding)   verdict PROVEN or IMPROVED, and the finding gone in the after run
(:Fix) -[:TRIED]-> (:Finding)   any other proof of a finding that was in the before run
```

## The five questions

Each is a parameterised query in `examples/relate/questions/`; `docs/relate/QUESTIONS.md` shows
each one with its real output on the QuickCart store:

1. Why is `<endpoint>` slow?
2. Which endpoints touch `<table>`?
3. Where else does `<finding kind>` appear?
4. If I change `<class>`, which endpoints are affected?
5. Did the fix for `<finding>` work?
