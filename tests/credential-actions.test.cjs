const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
const counts = { total: 5, added: 1, duplicate: 1, conflict: 1, invalid: 1, capacity: 1 };
function host(invoke) {
  const cells = [], effects = [], modules = new Map(), gate = { current: false };
  let cursor = 0, dirty = true, model, context = 'one', revision = 2, unavailable = false;
  const react = {
    useState(initial) { const i = cursor++; if (!(i in cells)) cells[i] = initial;
      return [cells[i], next => { cells[i] = typeof next === 'function' ? next(cells[i]) : next; dirty = true; }]; },
    useRef(initial) { const i = cursor++; return cells[i] || (cells[i] = { current: initial }); },
    useEffect(fn, deps) { const i = cursor++, old = cells[i];
      if (!old || deps.some((x, j) => !Object.is(x, old.deps[j]))) effects.push(() => { old?.cleanup?.(); cells[i] = { deps, cleanup: fn() }; }); },
  };
  function load(name) {
    if (modules.has(name)) return modules.get(name);
    const exports = {}; modules.set(name, exports);
    const code = ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', name + '.ts'), 'utf8'), {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
    }).outputText;
    new Function('exports', 'require', code)(exports, dep => dep === 'react' ? react : dep === './bridge' ? { bridge: { invoke } } : load(dep.slice(2)));
    return exports;
  }
  const api = load('credential-actions');
  async function flush() {
    for (let i = 0; i < 12; i++) {
      if (dirty) { dirty = false; cursor = 0; model = api.useCredentialActions(context, revision, 'tab-one', unavailable, gate); while (effects.length) effects.shift()(); }
      await Promise.resolve();
    }
    return model;
  }
  return { api, gate, get model() { return model; }, flush, async update(next) {
    context = next.context ?? context; revision = next.revision ?? revision; unavailable = next.unavailable ?? unavailable; dirty = true; return flush();
  }, close() { for (const cell of cells) cell?.cleanup?.(); } };
}
test('credential receipts validate bounded integer totals and never retain unexpected secret fields', () => {
  const h = host(async () => null);
  assert.deepEqual(h.api.credentialCsvReceipt({ ...counts, password: 'PRIVATE' }), counts);
  for (const row of [null, undefined, {}, { ...counts, total: 4 }, { ...counts, added: -1 }, { ...counts, added: 1.5 },
    { ...counts, total: 10001 }, { ...counts, duplicate: '1' }, { ...counts, capacity: NaN }])
    assert.throws(() => h.api.credentialCsvReceipt(row), e => e.code === 'BRIDGE_UNAVAILABLE' && !e.message.includes('PRIVATE'));
});
test('file cancel and malformed receipt cannot announce success; retry always requests a fresh picker', async () => {
  const calls = []; let result = null;
  const h = host(async (action, payload) => { calls.push([action, payload]); return result; }); await h.flush();
  assert.equal(await h.model.importCsv(), false); await h.flush(); assert.equal(h.model.receipt, null);
  result = { ...counts, total: 9 };
  assert.equal(await h.model.importCsv(), false); await h.flush(); assert.equal(h.model.failures.import.error.code, 'BRIDGE_UNAVAILABLE');
  result = counts; await h.update({ revision: 3 });
  assert.equal(await h.model.importCsv(), true); await h.flush(); assert.equal(h.model.failures.import, undefined);
  assert.deepEqual(h.model.receipt, counts); assert.equal(calls[2][1].revision, 3);
  assert.ok(calls.every(([action, payload]) => action === 'importCredentialCsv' && Object.keys(payload).sort().join() === 'revision,tabId')); h.close();
});
test('synchronous shared guard prevents duplicate mutations and clears after failure', async () => {
  const start = deferred(), calls = []; const h = host((...args) => { calls.push(args); return start.promise; }); await h.flush();
  const pending = h.model.importCsv();
  assert.equal(await h.model.importCsv(), false); assert.equal(await h.model.remove('record-one', 2), false);
  start.reject(new Error('MICA_ACTION_ERROR_V1:DISK_FULL')); await pending; await h.flush();
  assert.equal(calls.length, 1); assert.equal(h.model.failures.import.error.code, 'DISK_FULL'); assert.equal(h.gate.current, false); h.close();
});
test('delete requires the confirmed revision and success cannot clear an unrelated import failure', async () => {
  const calls = []; const h = host(async (action, payload) => { calls.push([action, payload]); if (action === 'importCredentialCsv') throw new Error('MICA_ACTION_ERROR_V1:PERMISSION_DENIED'); return null; });
  await h.flush(); await h.model.importCsv(); await h.flush();
  await h.update({ revision: 4 }); assert.equal(await h.model.remove('record-one', 2), false); await h.flush();
  assert.equal(calls.length, 1); assert.equal(h.model.failures.remove.error.code, 'STALE_DOCUMENT');
  assert.equal(await h.model.remove('record-one', 4), true); await h.flush();
  assert.equal(h.model.failures.remove, undefined); assert.equal(h.model.failures.import.error.code, 'PERMISSION_DENIED'); h.close();
});
test('old panel or document responses never modify a new owner, including same-context reopen', async () => {
  for (const result of ['failure', 'receipt']) {
    const start = deferred(), h = host(() => start.promise); await h.flush(); const pending = h.model.importCsv();
    await h.update({ context: 'two' }); await h.update({ context: 'one' });
    if (result === 'failure') start.reject(new Error('MICA_ACTION_ERROR_V1:TIMEOUT')); else start.resolve(counts);
    await pending; await h.flush(); assert.deepEqual(h.model.failures, {}); assert.equal(h.model.receipt, null); assert.equal(h.model.pending, null); h.close();
  }
});
test('locked or read-only vault never invokes mutations and undefined delete cannot report success', async () => {
  let calls = 0; const h = host(async () => { calls++; }); await h.flush(); await h.update({ unavailable: true });
  assert.equal(await h.model.importCsv(), false); assert.equal(await h.model.remove('record-one', 2), false); assert.equal(calls, 0);
  await h.update({ unavailable: false }); assert.equal(await h.model.remove('record-one', 2), false); await h.flush();
  assert.equal(h.model.failures.remove.error.code, 'BRIDGE_UNAVAILABLE'); h.close();
});
