// Relate in the browser build must answer exactly what native Relate answers on quickcart.rl.
// Run: npm test   (in examples/relate/view; needs Node 20 or later, and relate on the PATH)
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { before, test } from 'node:test';
import { QUESTIONS, openGraph, ask } from './engine.js';

const at = path => fileURLToPath(new URL(path, import.meta.url));
const read = path => readFileSync(at(path), 'utf8');

/** The rows native Relate returns, from the committed store. */
function native(query, params) {
  const args = ['query', '--json', '--read-only', '--max-rows', '0', '-d', at('../quickcart.rl')];
  for (const [name, value] of Object.entries(params)) args.push('--param', `${name}=${value}`);
  return JSON.parse(execFileSync('relate', args, { input: query, encoding: 'utf8', stdio: ['pipe', 'pipe', 'ignore'] })).data;
}

/** Same rows, in the same order, with the same columns in the same order. */
function identical(actual, expected) {
  assert.ok(expected.length > 0, 'the query has rows');
  assert.equal(JSON.stringify(actual, null, 1), JSON.stringify(expected, null, 1));
}

let db;
before(async () => {
  db = await openGraph(readFileSync(at('vendor/relate-wasm/relate_bg.wasm')), read('../quickcart.cypher'));
});

for (const q of QUESTIONS) {
  test(`same rows as native relate: ${q.file}`, () => {
    const query = read('../questions/' + q.file);
    const answer = ask(db, query, q.params);
    assert.equal(answer.error, null);
    identical(answer.rows, native(query, q.params));
  });
}

for (const [name, saved] of Object.entries(JSON.parse(read('data.json')))) {
  test(`same rows as the saved view: ${name}`, () => identical(ask(db, saved.cypher, {}).rows, saved.rows));
}

test('a statement that writes is refused, and the graph stays as it was', () => {
  const count = () => ask(db, 'MATCH (n) OPTIONAL MATCH (n)-[r]->() RETURN count(DISTINCT n) AS nodes, count(r) AS rels', {}).rows;
  const before = count();
  for (const write of ['CREATE (:X)', 'MERGE (:X)', 'MATCH (r:Run) SET r.users = 1', 'MATCH (r:Run) REMOVE r.users', 'MATCH (n) DETACH DELETE n']) {
    assert.match(ask(db, write, {}).error, /read access mode/, write);
  }
  assert.deepEqual(count(), before);
});

test('the vendored files are the published ones', () => {
  const sums = [...read('vendor/relate-wasm/NOTICE').matchAll(/^([0-9a-f]{64}) +(\S+)$/gm)];
  assert.equal(sums.length, 6);
  for (const [, sum, file] of sums) {
    assert.equal(createHash('sha256').update(readFileSync(at('vendor/relate-wasm/' + file))).digest('hex'), sum, file);
  }
});
