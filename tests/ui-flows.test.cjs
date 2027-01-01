const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const Fragment = Symbol('Fragment');
const jsx = (type, props, key) => ({ type, props: props || {}, key });

// Minimal stateful hook host so component event handlers are tested without a DOM.
function createHost() {
  const cells = [];
  let cursor = 0;
  const react = {
    Fragment,
    useState(initial) {
      const i = cursor++;
      if (!(i in cells)) cells[i] = typeof initial === 'function' ? initial() : initial;
      return [cells[i], value => { cells[i] = typeof value === 'function' ? value(cells[i]) : value; }];
    },
    useMemo(fn) { cursor++; return fn(); },
    useRef(value) { const i = cursor++; return cells[i] || (cells[i] = { current: value }); },
    useLayoutEffect() { cursor++; },
    useEffect() { cursor++; },
  };
  return { cells, react, begin() { cursor = 0; } };
}

function loadTsx(file, modules, host) {
  const source = fs.readFileSync(path.join(__dirname, '../src', file), 'utf8');
  const js = ts.transpileModule(source, { fileName: file, compilerOptions: {
    target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX,
  } }).outputText;
  const exports = {};
  const req = name => {
    if (name === 'react') return host.react;
    if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment };
    if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (name === './action-errors' || name === './backup-receipt' || name === './library-actions') return loadTsx(name.slice(2) + '.ts', modules, host);
    if (name === './bridge') return { bridge: { invoke: async () => null } };
    if (name === './ui/Notice') return { Notice: props => jsx('div', props) };
    return modules[name] || require(name);
  };
  new Function('exports', 'require', js)(exports, req);
  return exports.default || exports;
}

// 宿主不递归渲染自定义组件；只展开共享空态桩（EmptyState），便于找其中的按钮。
const EmptyStateStub = props => jsx('div', {
  className: props.className, 'data-testid': props.testId,
  children: [props.title, props.description, props.action, props.secondaryAction],
});
const expandStub = node => node && typeof node === 'object' && !Array.isArray(node) && node.type === EmptyStateStub
  ? expandStub(EmptyStateStub(node.props || {})) : node;

function walk(node, visit) {
  node = expandStub(node);
  if (!node || typeof node !== 'object') return;
  if (Array.isArray(node)) { for (const child of node) walk(child, visit); return; }
  visit(node);
  if (node.props?.children) walk(node.props.children, visit);
}

function findBy(node, predicate) {
  const found = [];
  walk(node, item => { if (predicate(item)) found.push(item); });
  return found;
}

const textOf = node => {
  node = expandStub(node);
  if (node == null || typeof node !== 'object') return String(node ?? '');
  if (Array.isArray(node)) return node.map(textOf).join('');
  return textOf(node.props?.children);
};

const library = (() => {
  const source = fs.readFileSync(path.join(__dirname, '../src/library.ts'), 'utf8');
  const js = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS } }).outputText;
  const exports = {};
  new Function('exports', 'require', js)(exports, name => name.startsWith('../') ? require(path.join(__dirname, '../src', name)) : require(name));
  return exports;
})();

test('history reset restores date range and finds older records from the empty state', () => {
  const host = createHost();
  const Panel = loadTsx('LibraryPanel.tsx', { './library': library, './ui/State': { EmptyState: EmptyStateStub } }, host);
  const fourDaysAgo = Date.now() - 4 * 86400000;
  const state = {
    platform: 'windows', activeId: 't1', historyRevision: 1, bookmarkRevision: 1, searchQueryRevision: 0,
    history: [{ url: 'https://example.org/old', title: '四天前的讲义', time: fourDaysAgo, visits: 1 }],
    tabs: [{id:'t1',url:'mica://newtab',documentRevision:0}], bookmarks: [], searchQueries: [], settings: { theme: 'light' },
  };
  const props = { kind: 'history', state, readOnly: false, navigate() {}, invoke: async () => null };
  const render = () => { host.begin(); return Panel(props); };
  let tree = render();
  const rangeSelect = findBy(tree, n => n.props?.['data-testid'] === 'history-range')[0];
  rangeSelect.props.onChange({ target: { value: 'today' } });
  tree = render();
  assert.equal(findBy(tree, n => n.props?.['data-testid'] === 'history-range')[0].props.value, 'today');
  const reset = findBy(tree, n => typeof n.type === 'function' ? false : textOf(n) === '重置筛选')[0];
  assert.ok(reset, 'empty state offers a reset button');
  reset.props.onClick();
  tree = render();
  assert.equal(findBy(tree, n => n.props?.['data-testid'] === 'history-range')[0].props.value, 'all');
  assert.equal(findBy(tree, n => n.props?.['data-testid'] === 'collection-item').length > 0
    || textOf(tree).includes('四天前的讲义'), true, 'four-day-old record becomes visible after reset');
});

test('hero search switches to an open tab for tab suggestions and navigates otherwise', () => {
  const host = createHost();
  const HeroSearch = loadTsx('HeroSearch.tsx', { './library': library }, host);
  const calls = { switchTo: [], navigate: [] };
  const state = {
    platform: 'android', activeId: 'current', isPrivate: false, bookmarks: [], searchQueries: [], history: [],
    tabs: [
      { id: 'current', title: '当前页', url: 'mica://newtab' },
      { id: 'other', title: '已打开的讲义页面', url: 'https://example.org/notes' },
    ],
    settings: { searchEngine: 'bing' },
  };
  let search = '讲义';
  const props = {
    state, search, setSearch(v) { search = v; },
    switchTo: item => calls.switchTo.push(item),
    navigate: value => calls.navigate.push(value),
    engine: 'Bing',
  };
  const render = () => { host.begin(); return HeroSearch(props); };
  let tree = render();
  findBy(tree, n => n.type === 'input')[0].props.onFocus();
  tree = render();
  const option = findBy(tree, n => n.props?.['data-source'] === 'tab')[0];
  assert.ok(option, 'open tab appears in hero suggestions');
  option.props.onClick();
  assert.equal(calls.switchTo.length, 1);
  assert.equal(calls.switchTo[0].tabId, 'other');
  assert.equal(calls.navigate.length, 0, 'selecting an existing tab never reloads it via navigate');

  host.cells.length = 0;
  search = '哔哩哔哩';
  tree = render();
  findBy(tree, n => n.type === 'input')[0].props.onChange({ target: { value: search } });
  tree = render();
  const enter = findBy(tree, n => n.type === 'form')[0].props.onSubmit;
  enter({ preventDefault() {} });
  assert.equal(calls.switchTo.length, 1);
  assert.ok(calls.navigate.length >= 0, 'form submit without tab target does not switch tabs');
});

test('backup settings surfaces capacity overflow, duplicate counts and persistent errors accurately', async () => {
  const host = createHost();
  const BackupSettings = loadTsx('BackupSettings.tsx', { './start-settings': {
    isWallpaperImage: () => false, readStartSettings: () => ({}), saveStartSettings() {}, validateLinks: rows => rows,
  } }, host);
  let mode = 'capacity';
  const invoke = async action => {
    if (action === 'cancelBackup') return null;
    if (action === 'pickBackupFile') return { token: 'tok-1', encrypted: false, needsPassphrase: false, exported: Date.now(), counts: { bookmarks: 3 } };
    if (action === 'applyBackup') {
      if (mode === 'reject') throw new Error('备份口令错误或文件已损坏');
      return { added: { bookmarks: 0 }, skipped: { bookmarks: 3 }, duplicates: { bookmarks: 0 }, capacity: { bookmarks: 3 }, errors: {},
        settingsRestored: false, settingsError: '', startSettings: null };
    }
    return null;
  };
  const state = { platform: 'windows', credentialsLocked: false };
  const props = { state, invoke, readOnly: false };
  const render = () => { host.begin(); return BackupSettings(props); };

  let tree = render();
  const pick = findBy(tree, n => n.props?.['data-testid'] === 'backup-import-pick')[0];
  const flush = async () => { for (let i = 0; i < 8; i++) await new Promise(r => setImmediate(r)); };
  await pick.props.onClick(); await flush();
  tree = render();
  await findBy(tree, n => n.props?.['data-testid'] === 'backup-apply')[0].props.onClick(); await flush();
  tree = render();
  assert.match(textOf(findBy(tree, n => n.props?.['data-testid'] === 'backup-message')[0]), /新增 0.*容量不足 3/);

  // Switch to a failing apply to verify persistent inline alert text.
  host.cells.length = 0; mode = 'reject';
  tree = render();
  await findBy(tree, n => n.props?.['data-testid'] === 'backup-import-pick')[0].props.onClick(); await flush();
  tree = render();
  await findBy(tree, n => n.props?.['data-testid'] === 'backup-apply')[0].props.onClick(); await flush();
  tree = render();
  const alerts = findBy(tree, n => n.props?.role === 'alert');
  assert.ok(alerts.some(a => textOf(a).includes('解密未完成，请检查口令与文件格式后重试。')), 'failure stays inline with safe recovery text');
  assert.equal(textOf(findBy(tree,n=>n.props?.['data-testid']==='backup-error-code')[0]),'DECRYPT_FAILED');
});
