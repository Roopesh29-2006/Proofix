# Asking DevBuddy's graph questions with Relate

`devbuddy graph export` writes what DevBuddy knows about an app into a Relate store
(`<name>.rl`) and the plain Cypher it was built from (`<name>.cypher`):

```
devbuddy graph export --config devbuddy.yml --out myapp.rl [--graph <map.rl>] [--report <dir>]... [--relate <path>]
```

| Layer | Nodes and relationships | Source in DevBuddy |
|---|---|---|
| L1 code | `(:Endpoint {method, path})-[:HANDLED_BY]->(:Method {class, name})`, `(:Method)-[:CALLS]->(:Method)` | the code map, scanned fresh from `target.appDir` |
| L2 runtime | `(:Run {id, date, users, seconds})-[:TESTED {p95, errors}]->(:Endpoint)`; rate-test levels as `(:Run {id, date, perSecond, p50, p95, p99})`; `(:Method)-[:QUERIES {timesPerRequest}]->(:Table {name, source: 'code'})`; `(:Method)-[:CALLS_OUT]->(:OutsideService {name})` | runs on the saved map, `devbuddy test` reports, repository entities in the code |
| L3 findings | `(:Run)-[:FOUND {measured numbers}]->(:Finding {kind, role, summary})-[:AT]->(:Method)` | DevBuddy's rules on each traced run |
| L4 proof | `(:Fix {branch})-[:PROVED_BY]->(:Proof {verdict, users, beforeP95, afterP95, ...})`, `(:Proof)-[:BEFORE\|AFTER]->(:Run)`, `(:Fix)-[:FIXES\|TRIED]->(:Finding)` | `prove_fix` results in DevBuddy's saved chats for that map |

Every number is a measurement DevBuddy already had. A value that was not measured is left
out (map runs have no p50; a method never traced has no `timesPerRequest`). Table names come
from the code (DevBuddy never keeps SQL text), which is why `Table.source` is `'code'`.
A layer without data is skipped, and the command says why.

Run a question with parameters (PowerShell):

```
relate -d examples\relate\quickcart.rl --param method=POST --param path=/checkout "<query>"
```

In Git Bash, set `MSYS_NO_PATHCONV=1` first, or Bash turns `path=/checkout` into a Windows path.
Read-only MCP access for an agent: `relate serve --mcp stdio --database examples\relate\quickcart.rl --read-only`.

The outputs below are the real answers from `examples/relate/quickcart.rl` (QuickCart demo:
code scanned fresh, runs and proofs from its saved map and chats). It holds:

| label      | nodes |
|------------|-------|
| "Endpoint" | 1     |
| "Finding"  | 2     |
| "Fix"      | 4     |
| "Method"   | 25    |
| "Proof"    | 6     |
| "Run"      | 105   |
| "Table"    | 4     |

## 1. Why is `<endpoint>` slow?

Takes the endpoint's slowest measured run (highest p95) and lists what DevBuddy's rules found in it, the method each finding is at, and the table that method queries. The numbers on `FOUND` are that run's measurements.

```cypher
MATCH (e:Endpoint {method: $method, path: $path})<-[t:TESTED]-(r:Run)
WITH r, t ORDER BY t.p95 DESC LIMIT 1
OPTIONAL MATCH (r)-[f:FOUND]->(x:Finding)
OPTIONAL MATCH (x)-[:AT]->(m:Method)
OPTIONAL MATCH (m)-[q:QUERIES]->(tb:Table)
RETURN r.id AS slowestRun, r.users AS users, t.p95 AS p95Ms, x.kind AS finding,
       m.class + '.' + m.name AS at, tb.name AS tbl, f.callsPerRequest AS dbCallsPerRequest,
       f.stepCallsPerRequest AS callsFromStep, f.selfShare AS waitShare
```

QuickCart, with `--param method=POST --param path=/checkout`:

| slowestRun                         | users | p95Ms    | finding         | at                                               | tbl         | dbCallsPerRequest | callsFromStep | waitShare |
|------------------------------------|-------|----------|-----------------|--------------------------------------------------|-------------|-------------------|---------------|-----------|
| "20261129-152853-eb2bdf-users-100" | 100   | 3084.211 | "POOL_WAIT"     | <null>                                           | <null>      | <null>            | <null>        | 0.892     |
| "20261129-152853-eb2bdf-users-100" | 100   | 3084.211 | "MANY_DB_CALLS" | "com.quickcart.demo.CartItemRepository.findById" | "cart_item" | 53.0              | 50.0          | <null>    |

The slowest run (100 users, p95 3,084 ms) spent 89.2% of its time waiting for a database connection (POOL_WAIT), and made 53 database calls per checkout, 50 of them from `CartItemRepository.findById` on `cart_item`: the N+1.

## 2. Which endpoints touch `<table>`?

Follows `QUERIES` back from the table to the repository methods, then `CALLS` back (up to 25 steps) to the endpoints that reach them. `timesPerRequest` is the measured calls per request from the latest run that measured the method, and is empty when it was never measured.

```cypher
MATCH (tb:Table {name: $table})<-[q:QUERIES]-(m:Method)
MATCH (e:Endpoint)-[:HANDLED_BY]->(:Method)-[:CALLS*0..25]->(m)
RETURN DISTINCT e.method + ' ' + e.path AS endpoint, m.class + '.' + m.name AS via,
       q.timesPerRequest AS timesPerRequest
ORDER BY endpoint, via
```

QuickCart, with `--param table=cart_item`:

| endpoint         | via                                                     | timesPerRequest |
|------------------|---------------------------------------------------------|-----------------|
| "POST /checkout" | "com.quickcart.demo.CartItemRepository.findById"        | 50.0            |
| "POST /checkout" | "com.quickcart.demo.CartItemRepository.findIdsByCartId" | 1.0             |

Only checkout reaches `cart_item`, through two methods; `findById` runs 50 times per request.

## 3. Where else does `<finding kind>` appear?

Every endpoint and method where runs found this kind, with how many runs saw it and when.

```cypher
MATCH (x:Finding {kind: $kind})<-[:FOUND]-(r:Run)-[:TESTED]->(e:Endpoint)
OPTIONAL MATCH (x)-[:AT]->(m:Method)
RETURN e.method + ' ' + e.path AS endpoint, m.class + '.' + m.name AS at,
       count(r) AS runs, min(r.date) AS firstSeen, max(r.date) AS lastSeen
ORDER BY runs DESC
```

QuickCart, with `--param kind=MANY_DB_CALLS`:

| endpoint         | at                                               | runs | firstSeen                  | lastSeen                   |
|------------------|--------------------------------------------------|------|----------------------------|----------------------------|
| "POST /checkout" | "com.quickcart.demo.CartItemRepository.findById" | 93   | "2026-11-26T17:12:45.732Z" | "2026-11-29T11:20:18.929Z" |

93 of the 105 runs saw the N+1 at `findById`, from 26 to 29 November.

## 4. If I change `<class>`, which endpoints are affected?

Every endpoint whose handler reaches a method of the class through `CALLS`.

```cypher
MATCH (m:Method {class: $class})
MATCH (e:Endpoint)-[:HANDLED_BY]->(:Method)-[:CALLS*0..25]->(m)
RETURN e.method + ' ' + e.path AS endpoint, collect(DISTINCT m.name) AS methodsReached
ORDER BY endpoint
```

QuickCart, with `--param class=com.quickcart.demo.CartItemRepository`:

| endpoint         | methodsReached                  |
|------------------|---------------------------------|
| "POST /checkout" | ["findById", "findIdsByCartId"] |

Changing `CartItemRepository` affects `POST /checkout`, through `findById` and `findIdsByCartId`.

## 5. Did the fix for `<finding>` work?

`(:Fix)-[:FIXES]->(:Finding)` only when the proof agrees: its verdict is PROVEN or IMPROVED, and the finding was found in the proof's before run at the compared users and not in the traced after run at the same users. Any other proof of a branch whose before run had the finding gives `(:Fix)-[:TRIED]->(:Finding)`. Each row is one proof with its verdict and measured p95 before and after, next to the edges its branch has.

```cypher
MATCH (fx:Fix)-[rel:FIXES|TRIED]->(x:Finding {kind: $kind})
WITH fx, collect(DISTINCT type(rel)) AS edges
MATCH (fx)-[:PROVED_BY]->(p:Proof)
RETURN fx.branch AS branch, edges, p.verdict AS verdict, p.users AS users,
       p.beforeP95 AS beforeP95Ms, p.afterP95 AS afterP95Ms,
       p.testsAfterFailed AS testsFailedAfter, p.answersSame AS answersSame, p.date AS date
ORDER BY branch, date
```

QuickCart, with `--param kind=MANY_DB_CALLS`:

| branch                  | edges              | verdict           | users | beforeP95Ms | afterP95Ms | testsFailedAfter | answersSame | date                             |
|-------------------------|--------------------|-------------------|-------|-------------|------------|------------------|-------------|----------------------------------|
| "feature/angiogram-map" | ["TRIED"]          | "NO REAL CHANGE"  | 100   | 2594.0      | 2417.7     | 0                | true        | "2026-11-28T13:38:14.238539400Z" |
| "fix/batch-cart-items"  | ["FIXES", "TRIED"] | "BROKE SOMETHING" | 100   | 915.6       | 144.9      | 0                | false       | "2026-11-28T08:43:49.139282600Z" |
| "fix/batch-cart-items"  | ["FIXES", "TRIED"] | "PROVEN"          | 100   | 1082.1      | 141.6      | 0                | true        | "2026-11-28T09:23:45.670060800Z" |
| "fix/batch-cart-items"  | ["FIXES", "TRIED"] | "PROVEN"          | 100   | 2026.6      | 299.0      | 0                | true        | "2026-11-29T11:25:05.611899300Z" |
| "fix/pool-only"         | ["TRIED"]          | "IMPROVED"        | 100   | 1126.2      | 601.1      | 0                | true        | "2026-11-28T09:29:43.513333300Z" |

FIXES and TRIED belong to the branch, not to one proof; each row is one proof of that branch. The BROKE SOMETHING row is an earlier version of `fix/batch-cart-items` that was faster but changed the answers (answersSame false); DevBuddy rejected it, and only the later version was PROVEN.

Only `fix/batch-cart-items` FIXES the N+1: its PROVEN proofs took p95 at 100 users from 1,082 to 142 ms and from 2,027 to 299 ms with the same answers. Its first proof was BROKE SOMETHING (the answers changed), so that branch also has TRIED. `fix/pool-only` IMPROVED p95 but the N+1 was still there, so it only TRIED; `feature/angiogram-map` made NO REAL CHANGE.

## The same questions on another app

`examples/relate/petclinic.rl` is Spring PetClinic. It was rate-tested but never traced and has no
proofs, so it has L1 and L2 only (the export said: L3 skipped, no traced run; L4 skipped, no map).
Question 2 with `--param table=owners` still answers from the code, with no number where nothing
was measured:

| endpoint                                         | via                                                                                      | timesPerRequest |
|--------------------------------------------------|------------------------------------------------------------------------------------------|-----------------|
| "GET /owners"                                    | "org.springframework.samples.petclinic.owner.OwnerRepository.findByLastNameStartingWith" | <null>          |
| "GET /owners/{ownerId}"                          | "org.springframework.samples.petclinic.owner.OwnerRepository.findById"                   | <null>          |
| "POST /owners/new"                               | "org.springframework.samples.petclinic.owner.OwnerRepository.save"                       | <null>          |
| "POST /owners/{ownerId}/edit"                    | "org.springframework.samples.petclinic.owner.OwnerRepository.save"                       | <null>          |
| "POST /owners/{ownerId}/pets/new"                | "org.springframework.samples.petclinic.owner.OwnerRepository.saveAndFlush"               | <null>          |
| "POST /owners/{ownerId}/pets/{petId}/edit"       | "org.springframework.samples.petclinic.owner.OwnerRepository.saveAndFlush"               | <null>          |
| "POST /owners/{ownerId}/pets/{petId}/visits/new" | "org.springframework.samples.petclinic.owner.OwnerRepository.save"                       | <null>          |
