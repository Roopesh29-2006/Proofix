# Relate in the browser: plan

The Graph View shows answers saved from Relate. This adds an "Ask the graph" panel where Relate
itself runs inside the browser, on the same graph.

## Checked before building

- The official package is `@relate/relate-wasm` 1.6.0 on npm, Apache-2.0, the same version as the
  native relate CLI used for `quickcart.rl`.
- It loads `examples/relate/quickcart.cypher` in memory (147 nodes, 340 relationships). It opens
  only in-memory or browser-storage databases, not `.rl` files, so the page loads the `.cypher`.
- It can run a statement read-only: the engine itself refuses CREATE, MERGE, SET, DELETE and the
  like. It also has a time limit per statement. The page uses both, instead of guessing from words.

## What gets built

1. `examples/relate/view/vendor/relate-wasm/`: the needed files of the package, unchanged, with
   its license and a NOTICE (source, version, checksums). No CDN.
2. `engine.js`: the five questions with their parameters, loading the graph, asking one query.
   `worker.js` runs it in a Web Worker, so the page never freezes.
3. The panel in `index.html`: five buttons, an editable Cypher box, parameters, Run, a result
   table, Relate's own timing, its error messages.
4. Opened from disk (`file://`), or if WASM fails: the panel is hidden, one line says "Live Relate
   runs on the hosted page", and the saved view works as before.
5. `parity.test.mjs` (Node): the five questions through the same `engine.js` and through the
   native CLI on `quickcart.rl`; the rows must be identical.
6. GitHub Pages: relative paths only, `.nojekyll` so every file is served as it is. Links in the
   READMEs, and `WASM-STATUS.md`.

One commit each: this plan; the vendored package; the engine, worker and parity test; the panel;
links and status after the full agent suite passes on a clean copy.
