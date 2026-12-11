// Runs Relate away from the page, so a slow query never freezes it. Fetches only this repository's own files.
import { QUESTIONS, openGraph, ask } from './engine.js';
import { isWasmTrap } from './vendor/relate-wasm/trap.js';

async function file(path) {
  const response = await fetch(new URL(path, import.meta.url));
  if (!response.ok) throw new Error(`${path}: ${response.status}`);
  return response.text();
}

let db;
async function start() {
  const [script, ...queries] = await Promise.all(
    [file('../quickcart.cypher'), ...QUESTIONS.map(q => file('../questions/' + q.file))]);
  db = await openGraph(new URL('./vendor/relate-wasm/relate_bg.wasm', import.meta.url), script);
  const count = query => ask(db, query, {}).rows[0].c;
  postMessage({
    ready: true,
    questions: QUESTIONS.map((q, i) => ({ title: q.title, params: q.params, query: queries[i].trim() })),
    nodes: count('MATCH (n) RETURN count(n) AS c'),
    relationships: count('MATCH ()-[r]->() RETURN count(r) AS c'),
  });
}

onmessage = ({ data }) => {
  try {
    postMessage({ answer: ask(db, data.query, data.params) });
  } catch (e) {
    // After a trap the engine cannot be used again; the page starts a new worker.
    postMessage({ answer: { error: String(e.message || e) }, stopped: isWasmTrap(e) });
  }
};

start().catch(e => postMessage({ failed: String(e.message || e) }));
