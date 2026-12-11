# Graph View: status

## Open it

Double-click `examples/relate/view/index.html`. Keep `data.js` in the same folder. It needs no
install and no network. Checked in Chrome on Windows, opened from disk; not tried in other browsers.

## What works

- The picture: `POST /checkout`, the methods on the way, the tables. Arrow thickness is
  `timesPerRequest`. Click a box for its properties and the Cypher that returned them.
- The slider over all 105 measured runs, sorted by users. The colour is the run's measured p95
  against the 1000 ms goal. The "Too many database calls" badge sits on the method it is at.
- Before / after: both PROVEN proofs of `fix/batch-cart-items` play the before run, then the after
  run, with the verdict. The four other proofs are grey, with their verdicts.
- `GraphViewTest`: asks Relate the four queries again and compares the rows with `data.json`
  (skipped when relate is not installed), checks `data.js` is the same JSON, checks there are no
  network addresses, and checks the goal is the one in `quickcart.devbuddy.yml`.

## What was left out, because the store does not have it

- **Dots scaled to requests per second.** No run in this store has a request rate (`Run` has only
  `id`, `date`, `users`, `seconds`). The dots move slower when the measured p95 is higher, and the
  page says that instead of "Dots are an animation scaled to the measured rate."
- **A colour on every box.** p95 is measured for the whole request, not per method or table, so
  only the endpoint box and the dots are coloured.
- **A thickness on the arrows between methods.** `timesPerRequest` exists only from a method to its
  table. The other arrows are thin, with no number.
- **The `findById` count in the 12 runs where it was not flagged.** The stored 50 is from the latest
  run that measured the method, so in those runs the arrow is dashed with "no count in this run".
  The other arrows' counts also come from the latest run that measured them.
- **A box for "Waiting for a database connection".** This finding has no method in the store, so it
  is in the run's text. It is still there after the fix, and the page shows that.
- **Times for the proof on `main`.** The store has only its verdict, and the page says so.

The 1000 ms goal is not in the store either; it is `targetP95Ms` in `quickcart.devbuddy.yml`.

## Rebuild the data

With `relate` on the PATH, from the repository root (both scripts write the same files):

```
powershell -ExecutionPolicy Bypass -File examples\relate\view\build-data.ps1
bash examples/relate/view/build-data.sh
```

The shell script was run in Git Bash on Windows, not on Linux or macOS.
