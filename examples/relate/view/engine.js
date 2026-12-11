// Relate (WebAssembly) with the QuickCart graph. Used by worker.js in the browser and by parity.test.mjs in Node.
import init, { RelateDb } from './vendor/relate-wasm/relate.js';
import { parseEnvelope } from './vendor/relate-wasm/envelope.js';

/** The five questions: the file in examples/relate/questions/ and the parameters for QuickCart. */
export const QUESTIONS = [
  { title: 'Why is checkout slow?', file: '1-why-is-it-slow.cypher', params: { method: 'POST', path: '/checkout' } },
  { title: 'What uses the cart_item table?', file: '2-endpoints-touching-table.cypher', params: { table: 'cart_item' } },
  { title: 'Where else are there too many database calls?', file: '3-where-else-finding.cypher', params: { kind: 'MANY_DB_CALLS' } },
  { title: 'What is affected if I change CartItemRepository?', file: '4-endpoints-affected-by-class.cypher', params: { class: 'com.quickcart.demo.CartItemRepository' } },
  { title: 'Did the fix work?', file: '5-did-the-fix-work.cypher', params: { kind: 'MANY_DB_CALLS' } },
];

const SECONDS_PER_QUERY = 10;

/** A new in-memory database built from the exported Cypher script. `wasm` is a URL or the file's bytes. */
export async function openGraph(wasm, script) {
  await init({ module_or_path: wasm });
  const db = new RelateDb();
  for (const envelope of db.executeScript(script)) {
    const { error } = JSON.parse(envelope);
    if (error) throw new Error(error);
  }
  db.setStatementTimeout(SECONDS_PER_QUERY * 1000);
  return db;
}

/** One statement, read-only: Relate itself refuses a statement that would write. Gives Relate's answer, or its `error`. */
export function ask(db, query, params) {
  return parseEnvelope(db.execute(query, JSON.stringify(params), { readOnly: true }));
}
