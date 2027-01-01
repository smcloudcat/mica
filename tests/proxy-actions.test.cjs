const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
const profiles = [{ id: 'fixture', nodes: ['First', 'Second'], selected: 'First' }];
const failure = code => new Error('MICA_ACTION_ERROR_V1:' + code);
function host(invoke) {
  const cells = [], effects = [], modules = new Map();
  let cursor = 0, dirty = true, model, context = 'one', rows = profiles, proxy = { enabled: true, profileId: 'fixture' };
  const react = {
    useState(initial) {
      const i = cursor++; if (!(i in cells)) cells[i] = initial;
      return [cells[i], next => { cells[i] = typeof next === 'function' ? next(cells[i]) : next; dirty = true; }];
    },
    useRef(initial) { const i = cursor++; return cells[i] || (cells[i] = { current: initial }); },
    useEffect(fn, deps) {
      const i = cursor++, old = cells[i];
      if (!old || deps.some((x, j) => !Object.is(x, old.deps[j]))) effects.push(() => { old?.cleanup?.(); cells[i] = { deps, cleanup: fn() }; });
    },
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
  const api = load('proxy-actions');
  async function flush() {
    for (let i = 0; i < 12; i++) {
      if (dirty) { dirty = false; cursor = 0; model = api.useProxyActions(context, rows, proxy); while (effects.length) effects.shift()(); }
      await Promise.resolve();
    }
    return model;
  }
  return { get model() { return model; }, flush, async update(next) {
    context = next.context ?? context; rows = next.profiles ?? rows; proxy = next.proxy ?? proxy; dirty = true; return flush();
  }, close() { for (const cell of cells) cell?.cleanup?.(); } };
}
test('failed switch retains its exact target and retry reconnects it without choosing the saved node', async () => {
  const calls = []; let broken = true;
  const h = host(async (action, payload) => { calls.push([action, payload]); if (broken) throw failure('NETWORK_FAILED'); });
  await h.flush(); await h.model.perform({ action: 'switch', id: 'fixture', node: 'Second' }); await h.flush();
  assert.equal(h.model.failure.error.code, 'NETWORK_FAILED'); assert.equal(h.model.failure.intent.node, 'Second');
  await h.update({ proxy: { enabled: false, blocked: true, profileId: 'fixture' } });
  assert.equal(h.model.failure.error.code, 'NETWORK_FAILED'); broken = false;
  await h.model.retry(); await h.flush();
  assert.deepEqual(calls, [['selectNode', { profileId: 'fixture', node: 'Second' }], ['connectProxy', { id: 'fixture', node: 'Second' }]]);
  assert.equal(h.model.failure, null); h.close();
});
test('duplicate commands are suppressed and cancel owns a late connection failure', async () => {
  const start = deferred(), calls = [];
  const h = host(async action => { calls.push(action); if (action === 'connectProxy') return start.promise; });
  await h.flush(); const pending = h.model.perform({ action: 'connect', id: 'fixture', node: 'First' }); await h.flush();
  await h.model.perform({ action: 'connect', id: 'fixture', node: 'Second' });
  await h.model.perform({ action: 'cancel' }); await h.flush();
  start.reject(failure('TIMEOUT')); await pending; await h.flush();
  assert.deepEqual(calls, ['connectProxy', 'cancelProxyConnection']);
  assert.equal(h.model.failure, null); assert.equal(h.model.pending, null); h.close();
});
test('a cancelled panel owner cannot leak errors into a reopened panel with the same tab', async () => {
  const start = deferred(); const h = host(() => start.promise);
  await h.flush(); const pending = h.model.perform({ action: 'connect', id: 'fixture' }); await h.flush();
  await h.update({ context: '' }); await h.update({ context: 'one' });
  start.reject(failure('NETWORK_FAILED')); await pending; await h.flush();
  assert.equal(h.model.failure, null); assert.equal(h.model.pending, null); h.close();
});
test('removed retry targets are rejected without another native request or first-node fallback', async () => {
  let calls = 0; const h = host(async () => { calls++; throw failure('TIMEOUT'); });
  await h.flush(); await h.model.perform({ action: 'switch', id: 'fixture', node: 'Second' }); await h.flush();
  await h.update({ profiles: [{ id: 'fixture', nodes: ['First'] }], proxy: { enabled: false } });
  await h.model.retry(); await h.flush();
  assert.equal(calls, 1); assert.equal(h.model.failure.error.code, 'INVALID_INPUT'); h.close();
});
test('a failed cancel keeps its own error despite a late successful start', async () => {
  const start = deferred(); const h = host(action => action === 'connectProxy' ? start.promise : Promise.reject(failure('SAVE_FAILED')));
  await h.flush(); const pending = h.model.perform({ action: 'connect', id: 'fixture' }); await h.flush();
  await h.model.perform({ action: 'cancel' }); await h.flush();
  start.resolve(null); await pending; await h.flush();
  assert.equal(h.model.failure.intent.action, 'cancel'); assert.equal(h.model.failure.error.code, 'SAVE_FAILED'); h.close();
});
