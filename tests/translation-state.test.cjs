const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const config = { provider: 'google', endpoint: '', model: '', hasKey: false, locked: false,
  autoTranslate: false, target: 'zh-CN', mode: 'bilingual' };
const tab = { id: 'one', url: 'https://news.example.org/article', documentRevision: 1, loading: false, private: false };
const snapshot = (status = 'translating', patch = {}) => ({ status, total: 3, completed: 1, applied: 1,
  truncated: false, scope: 'page', mode: 'bilingual', target: 'zh-CN', ...patch });
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
const failure = code => new Error('MICA_ACTION_ERROR_V1:' + code);

// Effectful, deterministic hook host. Timers and DOM visibility belong to this instance.
function host(invoke, settings = config) {
  const cells = [], effects = [], timers = new Map(), modules = new Map();
  let cursor = 0, dirty = true, model, now = 0, timerId = 0;
  let props = { tab: { ...tab }, key: 'doc-one', visible: true, panelOpen: false };
  const listeners = new Map();
  const document = { hidden: false, addEventListener(name, fn) { listeners.set(name, fn); }, removeEventListener(name) { listeners.delete(name); } };
  const setTimeout = (fn, delay) => { const id = ++timerId; timers.set(id, { fn, at: now + delay }); return id; };
  const clearTimeout = id => timers.delete(id);
  const react = {
    useState(initial) {
      const index = cursor++;
      if (!(index in cells)) cells[index] = typeof initial === 'function' ? initial() : initial;
      return [cells[index], next => {
        const value = typeof next === 'function' ? next(cells[index]) : next;
        if (!Object.is(value, cells[index])) { cells[index] = value; dirty = true; }
      }];
    },
    useRef(initial) { const index = cursor++; return cells[index] || (cells[index] = { current: initial }); },
    useEffect(effect, deps) {
      const index = cursor++, old = cells[index];
      if (!old || deps.some((value, i) => !Object.is(value, old.deps[i]))) effects.push(() => {
        old?.cleanup?.(); cells[index] = { deps, cleanup: effect() };
      });
    },
  };
  function load(file) {
    const full = path.resolve(__dirname, '../src', file);
    if (modules.has(full)) return modules.get(full);
    const exports = {}; modules.set(full, exports);
    const js = ts.transpileModule(fs.readFileSync(full, 'utf8'), { fileName: full, compilerOptions: {
      target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX,
    } }).outputText;
    const req = name => {
      if (name === 'react') return react;
      if (name === 'react/jsx-runtime') return { jsx: (type, props) => ({ type, props }), jsxs: (type, props) => ({ type, props }) };
      if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
      if (name === './bridge') return { isPreview: false, bridge: { invoke: (action, payload) =>
        action === 'translationSettings' && payload.operation === 'get' ? Promise.resolve(settings) : invoke(action, payload) } };
      if (name === './PageTools') return { pageBinding: (_, tab) => ({ tabId: tab.id, expectedUrl: tab.url, documentRevision: tab.documentRevision, viewportRevision: 1 }) };
      if (name === './ui/IconButton' || name.endsWith('.css')) return {};
      if (name.startsWith('.')) return load(name.slice(2) + '.ts');
      return require(name);
    };
    new Function('exports', 'require', 'setTimeout', 'clearTimeout', 'document', 'window', js)(
      exports, req, setTimeout, clearTimeout, document, { document });
    return exports;
  }
  const api = load('Translation.tsx'), state = load('translation-state.ts');
  function render() {
    dirty = false; cursor = 0;
    model = api.useTranslation({ viewportRevision: 1 }, props.tab, props.key, props.visible, props.panelOpen);
    while (effects.length) effects.shift()();
  }
  async function flush() {
    for (let round = 0; round < 12; round++) { if (dirty) render(); await Promise.resolve(); }
    if (dirty) render();
    return model;
  }
  return {
    api, state, get model() { return model; }, flush,
    async update(next) { props = { ...props, ...next }; dirty = true; return flush(); },
    async hidden(value) { document.hidden = value; listeners.get('visibilitychange')?.(); return flush(); },
    async advance(delay) {
      const end = now + delay;
      while (true) {
        const next = [...timers].filter(([, timer]) => timer.at <= end).sort((a, b) => a[1].at - b[1].at)[0];
        if (!next) break;
        now = next[1].at; timers.delete(next[0]); next[1].fn(); await flush();
      }
      now = end; return flush();
    },
    close() { for (const cell of cells) cell?.cleanup?.(); timers.clear(); },
  };
}

test('translation snapshots validate counts, completion and bounded metadata instead of coercing provider fields', () => {
  const h = host(async () => ({ status: 'idle' }));
  const { translationStatus: parse } = h.state;
  assert.deepEqual(parse({ status: 'idle', secret: 'discard' }), { status: 'idle' });
  assert.equal(parse(snapshot()).completed, 1);
  for (const patch of [{ total: '3' }, { completed: 4 }, { applied: 2 }, { total: 161 }, { truncated: 1 },
    { scope: 'frame' }, { target: 'any' }, { mode: 'html' }, { status: 'done' }, { scope: 'selection' }, { text: 'a'.repeat(6001) },
    { status: ['error'] }, { scope: ['page'] }, { mode: ['bilingual'] }, { target: ['zh-CN'] }])
    assert.equal(parse(snapshot('translating', patch)), null, JSON.stringify(patch));
  assert.equal(parse(snapshot('done', { completed: 3 })).status, 'done');
  assert.equal(parse(snapshot('error', { error: { version: 1, code: 'TIMEOUT', message: 'SECRET' }, secret: 'SECRET' })).error.code, 'TIMEOUT');
  assert.doesNotMatch(JSON.stringify(parse(snapshot('error', { error: 'SECRET https://private.invalid' }))), /SECRET|private\.invalid/);
  assert.equal(parse(snapshot('error', { error: { version: 2, code: 'TIMEOUT' } })).error.code, 'OPERATION_FAILED');
});

test('translation idle has no recurring timer, hidden or covered pages stop polling, resume observes without resending', async () => {
  const calls = []; let status = { status: 'idle' };
  const h = host(async (_action, payload) => { calls.push(payload.operation); return status; }); await h.flush();
  assert.equal(calls.length, 1); await h.advance(10000); assert.equal(calls.length, 1);
  status = snapshot(); await h.model.refreshStatus(); await h.flush(); await h.advance(800);
  assert.equal(calls.length, 4); await h.hidden(true); await h.advance(10000); assert.equal(calls.length, 4);
  await h.hidden(false); assert.equal(calls.length, 5);
  await h.update({ visible: false }); await h.advance(10000); assert.equal(calls.length, 5);
  await h.update({ panelOpen: true }); assert.equal(calls.length, 6);
  status = snapshot('done', { completed: 3 }); await h.advance(400); const complete = calls.length;
  await h.advance(10000); assert.equal(calls.length, complete); assert.ok(calls.every(x => x === 'status')); h.close();
});

test('a late status poll cannot replace a newer command result', async () => {
  const poll = deferred(); let polls = 0;
  const h = host(async (_action, payload) => payload.operation === 'status' && ++polls === 1 ? poll.promise : snapshot('done', { completed: 3 }));
  await h.flush();
  await h.model.command('start'); await h.flush();
  poll.resolve({ status: 'idle' }); await h.flush();
  assert.equal(h.model.value.status, 'done');
  h.close();
});

test('stop owns its result when a pending start subsequently rejects, and duplicate start is suppressed', async () => {
  const start = deferred(), calls = []; let cancelled = false;
  const h = host(async (_action, payload) => {
    calls.push(payload.operation);
    if (payload.operation === 'start') return start.promise;
    if (payload.operation === 'cancel') cancelled = true;
    return cancelled ? snapshot('cancelled') : { status: 'idle' };
  });
  await h.flush();
  const pending = h.model.command('start').catch(error => error);
  await h.flush(); assert.equal(h.model.pending, 'start');
  await h.model.command('start');
  assert.equal(calls.filter(value => value === 'start').length, 1);
  await h.model.command('cancel'); await h.flush();
  start.reject(failure('TIMEOUT')); await pending; await h.flush();
  assert.equal(h.model.value.status, 'cancelled');
  assert.equal(h.model.operationError, null); assert.equal(h.model.pending, null);
  h.close();
});

test('failed status refresh keeps the last progress, has a safe error and recovers without replaying a task', async () => {
  let broken = false, malformed = false, starts = 0;
  const h = host(async (_action, payload) => {
    if (payload.operation === 'start') starts++;
    if (broken) throw failure('BRIDGE_UNAVAILABLE');
    return malformed ? { status: 'done', SECRET: true } : snapshot();
  });
  await h.flush(); broken = true; await h.advance(400);
  assert.equal(h.model.value.completed, 1); assert.equal(h.model.statusError.code, 'BRIDGE_UNAVAILABLE');
  broken = false; malformed = true; h.model.refreshStatus(); await h.flush();
  assert.equal(h.model.value.completed, 1); assert.equal(h.model.statusError.code, 'OPERATION_FAILED');
  malformed = false; h.model.refreshStatus(); await h.flush();
  assert.equal(h.model.statusError, null); assert.equal(starts, 0);
  h.close();
});

test('configuration saves and successful polls do not dismiss an unresolved command error', async () => {
  const h = host(async (action, payload) => {
    if (action === 'translationSettings') return config;
    if (payload.operation === 'start') throw failure('PERMISSION_DENIED');
    return { status: 'idle' };
  });
  await h.flush(); await assert.rejects(h.model.command('start')); await h.flush();
  await h.model.saveConfiguration({ target: 'en' }); await h.flush();
  assert.equal(h.model.operationError.code, 'PERMISSION_DENIED');
  assert.equal(h.model.statusError, null);
  h.close();
});

test('a retired document and disable-reenable cycle cannot leak a late operation error or progress', async () => {
  const start = deferred();
  const h = host(async (_action, payload) => payload.operation === 'start' ? start.promise : { status: 'idle' });
  await h.flush(); const pending = h.model.command('start').catch(error => error); await h.flush();
  await h.update({ key: 'doc-two', tab: { ...tab, documentRevision: 2 } });
  start.reject(failure('NETWORK_FAILED')); await pending; await h.flush();
  assert.equal(h.model.value.status, 'idle'); assert.equal(h.model.operationError, null);
  await h.update({ tab: { ...tab, documentRevision: 2, url: 'mica://newtab' } });
  await h.update({ tab: { ...tab, documentRevision: 2 } });
  assert.equal(h.model.value.status, 'idle'); assert.equal(h.model.pending, null);
  h.close();
});

test('automatic failure is shown once and does not retry after unrelated configuration or status success', async () => {
  let starts = 0;
  const automatic = { ...config, autoTranslate: true };
  const h = host(async (action, payload) => {
    if (action === 'translationSettings') return automatic;
    if (payload.operation === 'start') { starts++; throw failure('NETWORK_BLOCKED'); }
    return { status: 'idle' };
  }, automatic);
  await h.flush(); await h.advance(800);
  assert.equal(starts, 1); assert.equal(h.model.operationError.code, 'NETWORK_BLOCKED');
  await h.model.saveConfiguration({ target: 'en' }); await h.flush(); await h.advance(5000);
  assert.equal(starts, 1); assert.equal(h.model.operationError.code, 'NETWORK_BLOCKED');
  h.close();
});
