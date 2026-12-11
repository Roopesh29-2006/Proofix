# Relate in the browser: status

The Graph View has an "Ask the graph" panel where Relate 1.6.0 itself runs inside the browser, on the
QuickCart graph.

## Try it

Hosted: `examples/relate/view/` on this repository's GitHub Pages site, once Pages is switched on
(Settings, Pages, Deploy from a branch, root folder). It is not switched on by this change.

On your own machine, from the repository root, with Python installed:

```
python -m http.server 8000 --bind 127.0.0.1
```

Then open `examples/relate/view/` on port 8000 of your machine. Opened by double-click, the page
shows the saved view and the line "Live Relate runs on the hosted page": browsers do not start a
worker from a file on disk.

## What works

- The official `@relate/relate-wasm` 1.6.0 (Apache-2.0), unchanged, in
  `examples/relate/view/vendor/relate-wasm/` with its LICENSE and a NOTICE with checksums. No CDN.
- It loads `examples/relate/quickcart.cypher` into memory in a Web Worker: 147 nodes, 340
  relationships.
- The five questions as buttons with their parameters filled in, an editable Cypher box, a result
  table, Relate's own timing and its error messages.
- Read-only: each query runs in Relate's read access mode, so Relate itself refuses CREATE, MERGE,
  SET, REMOVE and DELETE. A query is stopped by Relate after about 10 seconds (one very large query
  took 17); the page stays usable meanwhile.
- If the WASM file, the worker or the graph cannot be loaded, the panel hides and the saved view
  still works.

Checked in Chrome on Windows, from a local server that used a GitHub Pages style sub-folder, at
desktop and phone width, with each needed file missing in turn, and opened from disk. Not tried on
GitHub Pages itself or in other browsers.

## Parity with native Relate

`npm test` in `examples/relate/view/` (Node, with `relate` on the PATH; nothing to install). Last
result: 11 of 11 pass.

| Compared | Result |
|---|---|
| The five questions: browser build on `quickcart.cypher`, native relate 1.6.0 on `quickcart.rl` | identical rows, columns and order |
| The four Graph View queries: browser build and the saved `data.json` | identical rows, columns and order |
| Five writing statements | refused, graph unchanged |
| Vendored files | match the checksums in NOTICE |

The comparison is of the parsed JSON values, so 53.0 and 53 count as the same number.

## Good to know

- The WASM file is 9.5 MB (about 3.4 MB if the server compresses it). It loads when the page opens.
- The browser build cannot open `.rl` files, so the page uses the `.cypher` that `quickcart.rl` was
  built from. The parity test is what shows the two agree.
- The timing is Relate's own, in the visitor's browser; it says nothing about native speed.
- At most 200 rows are shown; the row count is always the full one.
- `.nojekyll` in the root tells GitHub Pages to serve the files as they are.
- Agent suite on a clean copy: 546 tests, 0 failures, on the third full run. The first two had 1 and
  2 failures in tests that put real load on the machine (`ConfigChatTest`, `RateToolTest`,
  `StepUpRateLimitEndToEndTest`). The same three also failed on a copy without this change, and both
  copies passed once the machine was quieter.
