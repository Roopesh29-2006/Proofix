# Graph View: plan

An offline page that shows the QuickCart Relate store as a picture a non-engineer can read.
Everything lives in `examples/relate/view/`; the export code and `src/main` are not touched.

## What gets built

1. `queries/*.cypher`: four fixed queries (path, runs, findings, proofs).
2. `build-data.ps1` and `build-data.sh`: run the queries with `relate --json` on
   `examples/relate/quickcart.rl` and write `data.json` (the query text and the rows Relate
   returned, nothing else) and `data.js` (the same JSON as a script, because browsers block
   `fetch` of a local file).
3. `index.html`: one page, no libraries, no network, opens by double-click.
4. `GraphViewTest` in the agent's tests: the data equals the queries' real output, and the page
   has no network addresses.
5. Links from `docs/relate/README.md` and the root `README.md`, and `GRAPH-VIEW-STATUS.md`.

## What the store can and cannot say (checked before building)

| Asked for | In the store? | What the page does |
|---|---|---|
| Requests per second of a run | No. `Run` has only `id`, `date`, `users`, `seconds` | Dots are not scaled to a rate. They move slower when the measured p95 is higher, and the page says so |
| p95 per box | Only for the whole request (`TESTED.p95`) | The endpoint box and the dots are coloured; method and table boxes stay neutral |
| `timesPerRequest` on every arrow | Only on method -> table (`QUERIES`) | Those arrows get a thickness; call arrows are thin and marked "count not stored" |
| `timesPerRequest` per run | No. One value, from the latest run that measured the method | A run's own count (`FOUND.stepCallsPerRequest`) is used when it has one. In a run without the finding the arrow is dashed, not drawn as 50 |
| The method a finding is at | `MANY_DB_CALLS` yes, `POOL_WAIT` no | `POOL_WAIT` is shown for the run, not on a box |
| The 1000 ms goal | No | Taken from `quickcart.devbuddy.yml` (`targetP95Ms`), said on the page, and checked by a test |

## Steps, one commit each

1. This plan. 2. Queries, scripts, data and the data tests. 3. The page and its tests.
4. Links and the status file, after the full agent suite passes on a clean copy.
