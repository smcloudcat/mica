const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require('typescript');

const src = (file) => path.join(__dirname, '../src', file);

// Hook harness that persists state/memos across renders and runs effects with real cleanup.
function createHookHost() {
  const cells = [];
  const cleanups = new Map();
  let cursor = 0;
  let pending = [];
  const depsEqual = (a, b) => !!a && !!b && a.length === b.length && a.every((v, i) => Object.is(v, b[i]));

  const react = {
    Fragment: Symbol('Fragment'),
    useState(initial) {
      const i = cursor++;
      if (!(i in cells)) cells[i] = { value: typeof initial === 'function' ? initial() : initial };
      const cell = cells[i];
      return [cell.value, (next) => { cell.value = typeof next === 'function' ? next(cell.value) : next; }];
    },
    useMemo(fn, deps) {
      const i = cursor++;
      const cell = cells[i];
      if (cell && depsEqual(cell.deps, deps)) return cell.value;
      const value = fn();
      cells[i] = { value, deps: deps ? [...deps] : undefined };
      return value;
    },
    useRef(initial) {
      const i = cursor++;
      if (!(i in cells)) cells[i] = { current: initial };
      return cells[i];
    },
    useEffect(fn, deps) {
      const i = cursor++;
      const cell = cells[i];
      if (!cell || !depsEqual(cell.deps, deps)) {
        cells[i] = { deps: deps ? [...deps] : undefined, effect: fn };
        pending.push(i);
      }
    },
    useLayoutEffect(fn, deps) {
      react.useEffect(fn, deps);
    },
    useCallback(fn, deps) { return react.useMemo(() => fn, deps); },
    useId() { return `r${cursor++}`; },
  };

  function mountEffects() {
    const todo = pending;
    pending = [];
    for (const i of todo) {
      const prev = cleanups.get(i);
      if (prev) prev();
      const cleanup = cells[i].effect();
      cleanups.set(i, typeof cleanup === 'function' ? cleanup : null);
    }
  }
  function unmount() {
    for (const cleanup of cleanups.values()) if (cleanup) cleanup();
    cleanups.clear();
    pending = [];
  }
  return {
    react,
    begin() { cursor = 0; },
    mountEffects,
    unmount,
    cells,
  };
}

function createEnvironment(startMs) {
  const clock = { nowMs: startMs };
  const RealDate = Date;
  class FakeDate extends RealDate {
    constructor(...args) {
      if (args.length === 0) super(clock.nowMs);
      else super(...args);
    }
    static now() { return clock.nowMs; }
  }
  let timerSeq = 0;
  const timers = new Map();
  const fakeSetTimeout = (fn, ms = 0) => {
    const id = ++timerSeq;
    timers.set(id, { fn, at: clock.nowMs + Number(ms) });
    return id;
  };
  const fakeClearTimeout = (id) => { timers.delete(id); };

  const listeners = { window: new Map(), document: new Map() };
  const addListener = (bag) => (type, fn) => {
    if (!bag.has(type)) bag.set(type, new Set());
    bag.get(type).add(fn);
  };
  const removeListener = (bag) => (type, fn) => { bag.get(type)?.delete(fn); };
  const emit = (target, type) => {
    for (const fn of [...(listeners[target].get(type) || [])]) fn({ type });
  };

  const windowObj = {
    addEventListener: addListener(listeners.window),
    removeEventListener: removeListener(listeners.window),
  };
  const documentObj = {
    hidden: false,
    addEventListener: addListener(listeners.document),
    removeEventListener: removeListener(listeners.document),
  };

  function fireDueTimers() {
    let fired = 0;
    for (let guard = 0; guard < 20; guard++) {
      const due = [...timers.entries()].filter(([, t]) => t.at <= clock.nowMs).sort((a, b) => a[1].at - b[1].at);
      if (!due.length) break;
      for (const [id] of due) timers.delete(id);
      for (const [, t] of due) { t.fn(); fired++; }
    }
    return fired;
  }

  const jsx = (type, props, key) => ({ type, props: props || {}, key });
  const caches = new Map();
  const context = vm.createContext({
    Date: FakeDate,
    URL,
    setTimeout: fakeSetTimeout,
    clearTimeout: fakeClearTimeout,
    window: windowObj,
    document: documentObj,
    console,
    Intl,
    Map,
    Set,
    WeakMap,
    Number,
    Object,
    Array,
    String,
    JSON,
    Math,
    RegExp,
    Error,
  });

  function loadTs(file) {
    if (caches.has(file)) return caches.get(file);
    const js = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
      fileName: file,
      compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX },
    }).outputText;
    const moduleObj = { exports: {} };
    caches.set(file, moduleObj.exports);
    const req = (name) => {
      if (name === 'react') return host.react;
      if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment: host.react.Fragment };
      if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
      if (name.endsWith('.css')) return {};
      if (name.startsWith('.')) {
        let base = path.resolve(path.dirname(file), name);
        for (const candidate of [base, base + '.ts', base + '.tsx', path.join(base, 'index.ts'), path.join(base, 'index.tsx')]) {
          if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
            if (/\.(cjs|mjs|js)$/.test(candidate)) return require(candidate);
            return loadTs(candidate);
          }
        }
      }
      throw new Error(`unexpected import ${name} from ${file}`);
    };
    const fn = new vm.Script(`(function(exports, require, module, __filename, __dirname) {\n${js}\n})`, { filename: file }).runInContext(context);
    fn(moduleObj.exports, req, moduleObj, file, path.dirname(file));
    caches.set(file, moduleObj.exports);
    return moduleObj.exports;
  }

  const host = createHookHost();
  const Fragment = host.react.Fragment;
  const Panel = loadTs(src('LibraryPanel.tsx')).default;

  function expand(node) {
    if (node && typeof node === 'object' && !Array.isArray(node) && typeof node.type === 'function') {
      return expand(node.type(node.props || {}));
    }
    return node;
  }
  function walk(node, visit) {
    node = expand(node);
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) { for (const c of node) walk(c, visit); return; }
    visit(node);
    if (node.props?.children !== undefined) walk(node.props.children, visit);
  }
  const textOf = (node) => {
    node = expand(node);
    if (node == null || typeof node === 'boolean') return '';
    if (typeof node !== 'object') return String(node);
    if (Array.isArray(node)) return node.map(textOf).join('');
    return textOf(node.props?.children);
  };
  const byTestId = (tree, id) => { const out = []; walk(tree, (n) => { if (n.props?.['data-testid'] === id) out.push(n); }); return out; };
  const byClass = (tree, cls) => {
    const out = [];
    walk(tree, (n) => { if (typeof n.props?.className === 'string' && n.props.className.split(/\s+/).includes(cls)) out.push(n); });
    return out;
  };
  const byButtonText = (tree, text) => {
    const out = [];
    walk(tree, (n) => { if (n.type === 'button' && textOf(n).trim() === text) out.push(n); });
    return out;
  };

  function makePanel(initialRows, initialNowMs) {
    const rows = initialRows;
    const props = {
      kind: 'history',
      readOnly: false,
      navigate() {},
      invoke: async () => null,
      state: {
        platform: 'windows', activeId: 't1', historyRevision: 1, bookmarkRevision: 0, searchQueryRevision: 0,
        tabs: [{id:'t1',url:'mica://newtab',documentRevision:0}], history: rows, bookmarks: [], searchQueries: [], settings: {},
      },
    };
    const render = () => {
      host.begin();
      const tree = Panel(props);
      host.mountEffects();
      return tree;
    };
    void initialNowMs;
    return { render, unmount: host.unmount };
  }

  return {
    clock, timers, listeners, emit, fireDueTimers,
    loadTs, byTestId, byClass, byButtonText, textOf, makePanel,
  };
}

test('nextDayRefreshDelay schedules after next local midnight with hourly fallback and clamps bounds', () => {
  const env = createEnvironment(new Date(2026, 11, 26, 23, 59, 50).getTime());
  const lib = env.loadTs(src('library.ts'));
  const at = (h, m, s, ms = 0) => new Date(2026, 11, 26, h, m, s, ms);
  assert.equal(lib.nextDayRefreshDelay(at(23, 59, 50)), 10_100);
  assert.equal(lib.nextDayRefreshDelay(at(0, 0, 0, 50)), 3_600_000);
  assert.equal(lib.nextDayRefreshDelay(at(23, 59, 50), 50), 200);
  const a = at(8, 0, 0).getTime();
  const b = at(23, 59, 59).getTime();
  assert.equal(lib.localDayStart(a), lib.localDayStart(b));
  assert.notEqual(lib.localDayStart(b), lib.localDayStart(b + 2000));
});

test('history crosses midnight via scheduled timer with unchanged rows and range=today, then reset restores yesterday group', () => {
  const day1Night = new Date(2026, 11, 26, 23, 0, 0).getTime();
  const day1Evening = new Date(2026, 11, 26, 20, 30, 0).getTime();
  const env = createEnvironment(new Date(2026, 11, 26, 23, 59, 55).getTime());
  const app = env.makePanel([
    { title: '深夜文档', url: 'https://late.example.com/a', time: day1Night },
    { title: '晚间阅读', url: 'https://evening.example.com/b', time: day1Evening },
  ], 0);

  let tree = app.render();
  env.byTestId(tree, 'history-range')[0].props.onChange({ target: { value: 'today' } });
  tree = app.render();
  assert.equal(env.byClass(tree, 'collection-item').length, 2, 'before midnight both records match today');
  assert.equal(env.textOf(env.byClass(tree, 'library-day')[0]), '今天');

  // Simulate the panel staying open while the clock passes midnight; rows reference and range are untouched.
  env.clock.nowMs = new Date(2026, 11, 27, 0, 0, 0, 150).getTime();
  const fired = env.fireDueTimers();
  assert.ok(fired >= 1, 'scheduled midnight timer must fire after midnight +100ms');
  tree = app.render();

  assert.equal(env.byClass(tree, 'collection-item').length, 0, 'yesterday rows must leave the today filter without a rows change');
  assert.match(env.textOf(env.byTestId(tree, 'library-empty')[0]), /筛选范围内没有记录/);
  assert.match(env.textOf(env.byTestId(tree, 'library-empty')[0]), /当前时间范围或文件夹内暂无记录/);

  env.byButtonText(tree, '重置筛选')[0].props.onClick();
  tree = app.render();
  assert.equal(env.byClass(tree, 'collection-item').length, 2, 'reset filter restores all records');
  assert.equal(env.textOf(env.byClass(tree, 'library-day')[0]), '昨天', 'grouping headings move to yesterday after midnight');
  app.unmount();
});

test('background resume across midnight refreshes on visibilitychange and focus, and unmount cleans listeners and timers', () => {
  const day1Night = new Date(2026, 11, 26, 22, 15, 0).getTime();
  const env = createEnvironment(new Date(2026, 11, 26, 23, 50, 0).getTime());
  const app = env.makePanel([{ title: '睡前页面', url: 'https://sleep.example.com/', time: day1Night }], 0);

  let tree = app.render();
  env.byTestId(tree, 'history-range')[0].props.onChange({ target: { value: 'today' } });
  tree = app.render();
  assert.equal(env.byClass(tree, 'collection-item').length, 1);
  const timersBefore = env.timers.size;
  assert.equal(timersBefore, 1, 'one refresh timer scheduled');
  const listenerCount = [...env.listeners.window.values(), ...env.listeners.document.values()].reduce((n, s) => n + s.size, 0);
  assert.equal(listenerCount, 3);

  // Sleep across midnight without firing JS timers; a plain re-render with same props stays stale until a resume signal.
  env.clock.nowMs = new Date(2026, 11, 27, 8, 0, 0).getTime();
  tree = app.render();
  assert.equal(env.byClass(tree, 'collection-item').length, 1, 'without timer or resume event, stale memo stays unchanged in harness');

  env.emit('document', 'visibilitychange');
  tree = app.render();
  assert.equal(env.byClass(tree, 'collection-item').length, 0, 'visibilitychange on resume refreshes today filter');

  // Jump another day and use window focus only.
  env.clock.nowMs = new Date(2026, 11, 28, 9, 0, 0).getTime();
  env.emit('window', 'focus');
  tree = app.render();
  assert.equal(env.byTestId(tree, 'history-range')[0].props.value, 'today', 'range preference preserved across refresh');

  app.unmount();
  assert.equal(env.timers.size, 0, 'unmount clears pending timers');
  const afterCount = [...env.listeners.window.values(), ...env.listeners.document.values()].reduce((n, s) => n + s.size, 0);
  assert.equal(afterCount, 0, 'unmount removes window/document listeners');
});

test('three empty states stay distinct and one reset brings back a record from four days ago', () => {
  const env = createEnvironment(new Date(2026, 11, 26, 12, 0, 0).getTime());
  const fourDaysAgo = new Date(2026, 11, 22, 10, 0, 0).getTime();
  const app = env.makePanel([{ title: '四天前的资料', url: 'https://archive.example.com/doc', time: fourDaysAgo }], 0);

  let tree = app.render();
  // 1) Keyword mismatch on non-empty library.
  env.byTestId(tree, 'library-query')[0].props.onChange({ target: { value: '完全不存在的关键词xyz' } });
  tree = app.render();
  assert.match(env.textOf(env.byTestId(tree, 'library-empty')[0]), /没有匹配的结果/);
  assert.match(env.textOf(env.byTestId(tree, 'library-empty')[0]), /换个关键词，或重置筛选/);

  // Reset via keyword clear, then pure time filter that excludes the 4-day-old record.
  env.byButtonText(tree, '重置筛选')[0].props.onClick();
  tree = app.render();
  env.byTestId(tree, 'history-range')[0].props.onChange({ target: { value: 'today' } });
  tree = app.render();

  // 2) Filter-empty with no keyword.
  const emptyText = env.textOf(env.byTestId(tree, 'library-empty')[0]);
  assert.match(emptyText, /筛选范围内没有记录/);
  assert.doesNotMatch(emptyText, /换个关键词/);
  assert.equal(env.byButtonText(tree, '重置筛选').length, 1, 'filter-empty state offers one-click reset');

  // Acceptance criterion: 空态点一次「重置筛选」找回 4 天前记录。
  env.byButtonText(tree, '重置筛选')[0].props.onClick();
  tree = app.render();
  assert.equal(env.byClass(tree, 'collection-item').length, 1);
  assert.match(env.textOf(tree), /四天前的资料/);
  assert.equal(env.byTestId(tree, 'history-range')[0].props.value, 'all');
  app.unmount();

  // 3) Truly empty library offers no reset button.
  const emptyEnv = createEnvironment(new Date(2026, 11, 26, 12, 0, 0).getTime());
  const emptyApp = emptyEnv.makePanel([], 0);
  const et = emptyApp.render();
  assert.match(emptyEnv.textOf(et), /还没有浏览足迹/);
  assert.equal(emptyEnv.byButtonText(et, '重置筛选').length, 0);
  emptyApp.unmount();
});

test('history first-screen compaction CSS is scoped to non-selecting history panel and preserves touch targets', () => {
  const css = fs.readFileSync(src('panels.css'), 'utf8');
  const start = css.indexOf('/* 历史首屏紧凑头部');
  assert.ok(start >= 0, 'compact history header CSS block exists');
  const block = css.slice(start);
  // Never force nowrap or width:auto on bookmarks (.library) or selection mode (.is-selecting).
  assert.equal(/\.library\s+\.library-summary\s*\{[^}]*nowrap/.test(block), false, 'must not apply nowrap summary to bookmarks/general library');
  assert.equal(/\.library\s+\.library-summary\s+\.library-actions\s*\{[^}]*width:\s*auto/.test(block), false, 'must not override actions width on bookmarks/general library');
  assert.match(block, /\.library-history \.library-summary:not\(\.is-selecting\)\s*\{[^}]*flex-wrap:\s*nowrap/);
  assert.match(block, /\.library-history \.library-summary:not\(\.is-selecting\) \.library-actions\s*\{[^}]*width:\s*auto/);
  const minHeights = [...block.matchAll(/min-height:\s*(\d+)px/g)].map((m) => Number(m[1]));
  assert.ok(minHeights.length >= 3 && minHeights.every((n) => n >= 40), 'all compact header/summary touch targets stay >= 40px');
  const tsx = fs.readFileSync(src('LibraryPanel.tsx'), 'utf8');
  assert.ok(tsx.includes("history ? 'library library-history' : 'library'"), 'LibraryPanel root carries library-history class for scoped CSS');
});
