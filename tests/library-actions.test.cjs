const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
function host(invoke) {
  const cells = [], effects = [], modules = new Map();
  let cursor = 0, dirty = true, model, context = 'first', revision = 2, unavailable = false;
  const react = {
    useState(value) { const i = cursor++; if (!(i in cells)) cells[i] = value;
      return [cells[i], next => { cells[i] = typeof next === 'function' ? next(cells[i]) : next; dirty = true; }]; },
    useRef(value) { const i = cursor++; return cells[i] || (cells[i] = { current: value }); },
    useEffect(fn, deps) { const i = cursor++, old = cells[i]; if (!old || deps.some((x, j) => !Object.is(x, old.deps[j])))
      effects.push(() => { old?.cleanup?.(); cells[i] = { deps, cleanup: fn() }; }); },
  };
  function load(file) {
    if (modules.has(file)) return modules.get(file);
    const exports = {}; modules.set(file, exports);
    const code = ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src', file + '.ts'), 'utf8'), {
      compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
    }).outputText;
    new Function('exports', 'require', code)(exports, name => name === 'react' ? react : name === './bridge' ? { bridge: { invoke } } : load(name.slice(2)));
    return exports;
  }
  const api = load('library-actions');
  async function flush() {
    for (let n = 0; n < 12; n++) { if (dirty) { dirty = false; cursor = 0; model = api.useLibraryActions(context, revision, unavailable); while (effects.length) effects.shift()(); } await Promise.resolve(); }
    return model;
  }
  return { api, get model() { return model; }, flush, async update(next) {
    context = next.context ?? context; revision = next.revision ?? revision; unavailable = next.unavailable ?? unavailable; dirty = true; return flush();
  }, close() { for (const cell of cells) cell?.cleanup?.(); } };
}
const payload = { revision: 2, tabId: 'tab' };
const identity = value => value;
test('bookmark action receipts reject malformed results, wrong counts and untrusted source labels', () => {
  const { libraryReceipt: valid } = host(() => {}).api;
  assert.equal(valid('importBookmarks', null, 2), true);
  for (const result of [undefined, false, 'null', {}]) assert.equal(valid('importBookmarks', result, 2), false);
  for (const result of [null, undefined, -1, 2.5, '3', 4]) assert.equal(valid('moveBookmarks', result, 3), false);
  assert.equal(valid('removeBookmarks', 0, 0), true);
  assert.equal(valid('removeBookmark', false, 2), false);
  assert.equal(valid('pickBookmarkFile', undefined, 2), false);
  const row = { added: 1, duplicate: 1, invalid: 0, source: 'Chrome' };
  assert.equal(valid('importChromeBookmarks', row, 2), true);
  for (const patch of [{ added: -1 }, { added: 1999 }, { invalid: NaN }, { source: 'PRIVATE' }, { source: ['Chrome'] }])
    assert.equal(valid('importChromeBookmarks', { ...row, ...patch }, 2), false);
});
test('bookmark failures preserve independent scopes and only explicit successful actions clear their own errors', async () => {
  let fail = true, success = 0;
  const h = host(async action => { if (fail) throw new Error('MICA_ACTION_ERROR_V1:DISK_FULL'); return action === 'moveBookmarks' ? 3 : null; }); await h.flush();
  await h.model.run('import', 'importBookmarks', payload, 2, identity, () => success++); await h.flush();
  await h.model.run('edit', 'editBookmark', payload, 2, identity, () => success++); await h.flush();
  assert.equal(h.model.failures.import.error.code, 'DISK_FULL'); assert.equal(success, 0);
  fail = false; await h.model.run('move', 'moveBookmarks', payload, 3, identity, () => success++); await h.flush();
  assert.equal(success, 1); assert.equal(h.model.failures.edit.error.code, 'DISK_FULL');
  await h.model.run('edit', 'editBookmark', payload, 2, identity, () => success++); await h.flush();
  assert.equal(h.model.failures.edit, undefined); assert.equal(h.model.failures.import.error.code, 'DISK_FULL'); h.close();
});
test('bookmark cancelled picker and malformed results never run success callbacks or clear an unresolved error', async () => {
  let value, calls = 0, success = 0;
  const h = host(async () => { calls++; return value; }); await h.flush();
  const run = () => h.model.run('import', 'pickBookmarkFile', payload, 2, identity, () => success++);
  await run(); await h.flush(); assert.equal(h.model.failures.import.error.code, 'BRIDGE_UNAVAILABLE');
  value = null; await run(); await h.flush(); assert.equal(success, 0); assert.equal(h.model.failures.import.error.code, 'BRIDGE_UNAVAILABLE');
  value = 'valid file'; await run(); await h.flush(); assert.equal(success, 1); assert.equal(calls, 3); assert.equal(h.model.failures.import, undefined); h.close();
});
test('bookmark stale confirmation is rejected before native calls and current explicit confirmation can succeed', async () => {
  let calls = 0, success = 0; const h = host(async () => { calls++; return 1; }); await h.flush(); await h.update({ revision: 3 });
  await h.model.run('remove', 'removeBookmarks', payload, 1, identity, () => success++); await h.flush();
  assert.equal(calls, 0); assert.equal(success, 0); assert.equal(h.model.failures.remove.error.code, 'STALE_DOCUMENT');
  await h.model.run('remove', 'removeBookmarks', { ...payload, revision: 3 }, 1, identity, () => success++); await h.flush();
  assert.equal(calls, 1); assert.equal(success, 1); h.close();
});
test('bookmark duplicate click and late callbacks cannot affect a retired or reopened document', async () => {
  let resolve, calls = 0, success = 0;
  const h = host(() => { calls++; return new Promise(done => { resolve = done; }); }); await h.flush();
  const run = () => h.model.run('move', 'moveBookmarks', payload, 2, identity, () => success++);
  const pending = run(); await run(); assert.equal(calls, 1);
  await h.update({ context: 'second' }); await h.update({ context: 'first' }); resolve(2); await pending; await h.flush();
  assert.equal(success, 0); assert.equal(h.model.pending, null); assert.deepEqual(h.model.failures, {});
  await h.update({ unavailable: true }); await run(); assert.equal(calls, 1); h.close();
});
