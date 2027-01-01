const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const Fragment = Symbol('Fragment');
const jsx = (type, props, key) => ({ type, props: props || {}, key });

// Stateful hook host with recursive function-component expansion, so the settings
// panel's nested components (home, group pages, backup wizard) keep their own state.
function createRenderer() {
  const instances = new Map();
  let active = null;
  const react = {
    Fragment,
    useState(initial) {
      const inst = active;
      const i = inst.cursor++;
      if (!(i in inst.cells)) inst.cells[i] = typeof initial === 'function' ? initial() : initial;
      return [inst.cells[i], value => { inst.cells[i] = typeof value === 'function' ? value(inst.cells[i]) : value; }];
    },
    useMemo(fn) { active.cursor++; return fn(); },
    useRef(value) {
      const inst = active;
      const i = inst.cursor++;
      return inst.cells[i] || (inst.cells[i] = { current: value });
    },
    useLayoutEffect() { active.cursor++; },
    useEffect() { active.cursor++; },
    useCallback(fn) { active.cursor++; return fn; },
    useId() { return 'r' + active.cursor++; },
  };
  function expand(node, where) {
    if (node == null || typeof node === 'boolean' || typeof node === 'string' || typeof node === 'number') return node;
    if (Array.isArray(node)) return node.map((child, index) => expand(child, `${where}.${index}`));
    if (typeof node.type === 'function') {
      let inst = instances.get(where);
      if (!inst) { inst = { cells: [], cursor: 0 }; instances.set(where, inst); }
      inst.cursor = 0;
      const previous = active;
      active = inst;
      let out;
      try { out = node.type(node.props); } finally { active = previous; }
      return expand(out, `${where}>`);
    }
    if (node.props && node.props.children !== undefined) {
      return { ...node, props: { ...node.props, children: expand(node.props.children, `${where}.c`) } };
    }
    return node;
  }
  const caches = new Map();
  const stubs = {
    'qrcode.react': { QRCodeSVG: () => null },
    './bridge': { bridge: { invoke: async () => undefined, onEvent: () => () => {} }, isPreview: false, previewPlatform: 'preview' },
  };
  function resolve(base, name) {
    const candidates = [name, name + '.tsx', name + '.ts', name + '/index.tsx', name + '/index.ts'];
    for (const candidate of candidates) {
      const full = path.join(base, candidate);
      if (fs.existsSync(full) && fs.statSync(full).isFile()) return full;
    }
    return null;
  }
  function load(file) {
    const full = path.resolve(file);
    if (caches.has(full)) return caches.get(full);
    const source = fs.readFileSync(full, 'utf8');
    const js = ts.transpileModule(source, { fileName: full, compilerOptions: {
      target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX,
    } }).outputText;
    const exports = {};
    caches.set(full, exports);
    const req = name => {
      if (name === 'react') return react;
      if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment };
      if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
      if (name in stubs) return stubs[name];
      if (name.endsWith('.css')) return {};
      if (name.startsWith('.')) {
        const next = resolve(path.dirname(full), name);
        if (!next) throw new Error(`无法解析 ${name}（来自 ${full}）`);
        if (next.endsWith('.mjs') || next.endsWith('.cjs') || next.endsWith('.js')) return require(next);
        return load(next);
      }
      return require(name);
    };
    new Function('exports', 'require', js)(exports, req);
    return exports;
  }
  return { render: element => expand(element, 'root'), load };
}

const src = file => path.join(__dirname, '../src', file);
const flush = async () => { for (let i = 0; i < 10; i++) await new Promise(resolve => setImmediate(resolve)); };

function walk(node, visit) {
  if (!node || typeof node !== 'object') return;
  if (Array.isArray(node)) { for (const child of node) walk(child, visit); return; }
  visit(node);
  if (node.props?.children !== undefined) walk(node.props.children, visit);
}
function findBy(node, predicate) {
  const found = [];
  walk(node, item => { if (predicate(item)) found.push(item); });
  return found;
}
const textOf = node => {
  if (node == null || typeof node === 'boolean') return '';
  if (typeof node !== 'object') return String(node);
  if (Array.isArray(node)) return node.map(textOf).join('');
  return textOf(node.props?.children);
};
const byTestId = (tree, id) => findBy(tree, node => node.props?.['data-testid'] === id);
const byText = (tree, text) => findBy(tree, node => node.type === 'button' && textOf(node).trim() === text);
const byTag = (tree, tag) => findBy(tree, node => node.type === tag);

// Minimal DOM storage / confirm for the renderer-side helpers.
const storage = new Map();
global.window = {
  localStorage: {
    getItem: key => (storage.has(key) ? storage.get(key) : null),
    setItem: (key, value) => { storage.set(key, String(value)); },
    removeItem: key => { storage.delete(key); },
  },
  confirm: () => true,
};

function baseState(overrides = {}) {
  return {
    platform: 'windows', version: '0.7.2', activeId: 't1', privateAvailable: true, credentialsLocked: false,
    adBlock: { enabled: true, custom: [], allow: [], builtIn: 12 },
    bookmarks: [{ title: 'A', url: 'https://a.example/', time: 1 }],
    history: [
      { title: 'B', url: 'https://b.example/', time: 1 },
      { title: 'C', url: 'https://c.example/', time: 2 },
    ],
    searchQueries: [{ text: 'mica', time: 1 }],
    credentials: [{ id: '1', label: 'X', url: 'https://a.example', host: 'a.example', username: 'u', note: '', updated: 1 }],
    downloads: [], profiles: [], scripts: [],
    proxy: { enabled: false, status: '未连接', coreAvailable: false },
    settings: {
      theme: 'system', connections: 8, searchEngine: 'bing', restoreSession: true,
      developerMode: false, webDebugging: false, downloadLimit: 0, dns: '',
    },
    ...overrides,
  };
}

function panelProps(state, overrides = {}) {
  const calls = { route: [], query: [], panels: [], invoke: [], raw: [], private: 0, home: 0, watch: [] };
  const props = {
    state,
    invoke: async (action, payload) => { calls.invoke.push([action, payload]); return null; },
    invokeRaw: async (action, payload) => { calls.raw.push([action, payload]); return null; },
    route: 'home', query: '', focusId: '', privateMode: false,
    watch: { rows: 2, enabled: true, settings: on => calls.watch.push(on) },
    isPreview: false,
    onRoute: (route, focus) => calls.route.push([route, focus || '']),
    onQuery: query => calls.query.push(query),
    onOpenPanel: panel => calls.panels.push(panel),
    onOpenPrivate: () => { calls.private++; },
    onCustomizeHome: () => { calls.home++; },
    inspectable: false, debugBlocked: false, hasPrivateTabs: false,
    ...overrides,
  };
  return { props, calls };
}

test('settings search matches synonyms, ignores case and padding, and hides Android-only rows elsewhere', () => {
  const app = createRenderer();
  const mod = app.load(src('SettingsPanel.tsx'));
  const ids = (query, platform) => mod.searchSettings(query, platform).map(entry => entry.id);
  assert.ok(ids('dns').includes('dns'));
  assert.ok(ids('DNS').includes('dns'));
  assert.ok(ids('迁移').includes('export-backup'));
  assert.ok(ids('迁移').includes('restore-backup'));
  assert.ok(ids('恢复').includes('restore-backup'));
  assert.ok(ids('备份').includes('export-backup'));
  assert.deepEqual(ids('夜间'), ['theme']);
  assert.ok(ids('书签').includes('bookmarks-io'));
  assert.deepEqual(ids('   '), []);
  assert.deepEqual(ids('zzzz'), []);
  assert.equal(ids('底栏').length, 0, 'Windows 搜索不出现 Android 专属项');
  assert.ok(ids('底栏', 'android').includes('mobile-autohide'));
  assert.ok(ids('加密 dns').includes('dns'), '多词查询要求同时命中');
});

test('settings home shows six groups with live summaries and routes into a section', () => {
  const app = createRenderer();
  const SettingsPanel = app.load(src('SettingsPanel.tsx')).default;
  const state = baseState();
  const { props, calls } = panelProps(state);
  let tree = app.render(jsx(SettingsPanel, props));
  assert.equal(byTestId(tree, 'settings-home').length, 1);
  const groups = byTestId(tree, 'settings-groups')[0];
  const buttons = findBy(groups, node => node.type === 'button');
  assert.equal(buttons.length, 6);
  const summary = id => textOf(findBy(byTestId(tree, `settings-group-${id}`)[0], node => node.type === 'em')[0]);
  assert.equal(summary('appearance'), '跟随系统 · 远山');
  assert.equal(summary('browsing'), 'Bing · 恢复开启');
  assert.equal(summary('privacy'), '拦截开 · 密码本 1 条');
  assert.equal(summary('network'), '未连接 · 系统 DNS');
  assert.equal(summary('migration'), '加密 / 普通 JSON');
  assert.equal(summary('advanced'), 'v0.7.2 · 本地构建');
  assert.match(textOf(byTestId(tree, 'settings-group-appearance')[0]), /外观与首页/);
  const lead = t => textOf(findBy(t, node => node.props?.className === 'settings-home-lead')[0]);
  assert.match(lead(tree), /共 23 项设置与入口/, 'Windows 不把两条 Android 专属设置计入总数');
  const androidHome = app.render(jsx(SettingsPanel, panelProps(baseState({ platform: 'android' })).props));
  assert.match(lead(androidHome), /共 25 项设置与入口/);
  byTestId(tree, 'settings-group-network')[0].props.onClick();
  assert.deepEqual(calls.route, [['network', '']]);
  assert.equal(byTestId(tree, 'settings-section').length, 0, '首页不直接渲染分组卡片');

  // Android adds the gesture rows to the appearance summary list.
  const androidTree = app.render(jsx(SettingsPanel, panelProps(baseState({ platform: 'android' }), { route: 'appearance' }).props));
  assert.equal(byTestId(androidTree, 'settings-section').length, 1);
  assert.match(textOf(androidTree), /滚动时收起底栏/);
});

test('settings search results jump to the matching row, open panels, or offer clear search', () => {
  const app = createRenderer();
  const SettingsPanel = app.load(src('SettingsPanel.tsx')).default;
  const state = baseState();
  const dnsCase = panelProps(state, { query: 'dns' });
  let tree = app.render(jsx(SettingsPanel, dnsCase.props));
  assert.equal(byTestId(tree, 'settings-results').length, 1);
  assert.equal(byTestId(tree, 'settings-groups').length, 0);
  byTestId(tree, 'settings-result-dns')[0].props.onClick();
  assert.deepEqual(dnsCase.calls.route, [['network', 'dns']]);

  const themeCase = panelProps(state, { query: '夜间' });
  tree = app.render(jsx(SettingsPanel, themeCase.props));
  byTestId(tree, 'settings-result-theme')[0].props.onClick();
  assert.deepEqual(themeCase.calls.route, [['appearance', 'theme']]);

  const aboutCase = panelProps(state, { query: '版本' });
  tree = app.render(jsx(SettingsPanel, aboutCase.props));
  byTestId(tree, 'settings-result-about')[0].props.onClick();
  assert.deepEqual(aboutCase.calls.route, [['about', 'about']]);

  const credentialCase = panelProps(state, { query: '密码' });
  tree = app.render(jsx(SettingsPanel, credentialCase.props));
  byTestId(tree, 'settings-result-credentials')[0].props.onClick();
  assert.deepEqual(credentialCase.calls.panels, ['credentials']);

  const typed = panelProps(state, { query: '' });
  tree = app.render(jsx(SettingsPanel, typed.props));
  byTestId(tree, 'settings-search')[0].props.onChange({ target: { value: '迁移' } });
  assert.deepEqual(typed.calls.query, ['迁移']);
  const clearCase = panelProps(state, { query: '迁移' });
  tree = app.render(jsx(SettingsPanel, clearCase.props));
  byTestId(tree, 'settings-search-clear')[0].props.onClick();
  assert.deepEqual(clearCase.calls.query, ['']);

  const empty = panelProps(state, { query: 'zzzz' });
  tree = app.render(jsx(SettingsPanel, empty.props));
  assert.equal(byTestId(tree, 'settings-empty').length, 1);
  assert.match(textOf(byTestId(tree, 'settings-empty')[0]), /没有找到/);
  byTestId(tree, 'settings-empty-clear')[0].props.onClick();
  assert.deepEqual(empty.calls.query, ['']);
});

test('appearance section edits theme, start wallpaper, layout and links with persistence', () => {
  storage.clear();
  const app = createRenderer();
  const SettingsPanel = app.load(src('SettingsPanel.tsx')).default;
  const state = baseState();
  const { props, calls } = panelProps(state, { route: 'appearance' });
  let tree = app.render(jsx(SettingsPanel, props));
  assert.equal(byTestId(tree, 'theme-options').length, 1);
  byTestId(tree, 'theme-dark')[0].props.onClick();
  assert.deepEqual(calls.invoke.at(-1), ['settings', { theme: 'dark' }]);
  assert.equal(byTestId(tree, 'settings-bookmark-bar')[0].props['aria-checked'], true);
  byTestId(tree, 'settings-bookmark-bar')[0].props.onClick();
  assert.deepEqual(calls.invoke.at(-1), ['settings', { bookmarkBar: false }]);
  state.settings.bookmarkBar = false;
  tree = app.render(jsx(SettingsPanel, props));
  assert.equal(byTestId(tree, 'settings-bookmark-bar')[0].props['aria-checked'], false);
  byTestId(tree, 'settings-bookmark-bar')[0].props.onClick();
  assert.deepEqual(calls.invoke.at(-1), ['settings', { bookmarkBar: true }]);
  const wallpaper = byTestId(tree, 'settings-wallpaper-tide')[0];
  assert.equal(wallpaper.props['aria-pressed'], false);
  wallpaper.props.onClick();
  tree = app.render(jsx(SettingsPanel, props));
  assert.equal(byTestId(tree, 'settings-wallpaper-tide')[0].props['aria-pressed'], true);
  assert.equal(JSON.parse(storage.get('mica.start.v1')).wallpaper.kind, 'tide');
  byTestId(tree, 'settings-layout-compact')[0].props.onClick();
  tree = app.render(jsx(SettingsPanel, props));
  assert.equal(JSON.parse(storage.get('mica.start.v1')).layout, 'compact');
  assert.match(textOf(tree), /已保存首页设置/);
  byTestId(tree, 'settings-edit-home')[0].props.onClick();
  assert.equal(calls.home, 1);
});

test('browsing, privacy, network and advanced sections keep existing controls and entries', async () => {
  const app = createRenderer();
  const SettingsPanel = app.load(src('SettingsPanel.tsx')).default;
  const state = baseState();
  const browsing = panelProps(state, { route: 'browsing' });
  let tree = app.render(jsx(SettingsPanel, browsing.props));
  byTestId(tree, 'search-engine')[0].props.onChange({ target: { value: 'duckduckgo' } });
  assert.deepEqual(browsing.calls.invoke.at(-1), ['settings', { searchEngine: 'duckduckgo' }]);
  byTag(tree, 'button').find(button => button.props['aria-label'] === '恢复上次的标签页').props.onClick();
  assert.deepEqual(browsing.calls.invoke.at(-1), ['settings', { restoreSession: false }]);
  byTestId(tree, 'watch-setting')[0].props.onClick();
  assert.deepEqual(browsing.calls.watch, [false]);
  byTestId(tree, 'auto-sleep-toggle')[0].props.onClick();
  assert.deepEqual(browsing.calls.invoke.at(-1), ['settings', { autoSleep: true }]);

  const privacy = panelProps(state, { route: 'privacy' });
  tree = app.render(jsx(SettingsPanel, privacy.props));
  byTestId(tree, 'settings-open-privacy')[0].props.onClick();
  byTestId(tree, 'settings-open-credentials')[0].props.onClick();
  assert.deepEqual(privacy.calls.panels, ['privacy', 'credentials']);
  byTestId(tree, 'settings-open-private')[0].props.onClick();
  assert.equal(privacy.calls.private, 1);
  const noPrivate = panelProps(baseState({ privateAvailable: false }), { route: 'privacy' });
  tree = app.render(jsx(SettingsPanel, noPrivate.props));
  assert.equal(byTestId(tree, 'settings-open-private')[0].props.disabled, true);

  const network = panelProps(state, { route: 'network' });
  tree = app.render(jsx(SettingsPanel, network.props));
  byTag(tree, 'select').find(select => select.props['aria-label'] === '下载连接数').props.onChange({ target: { value: '16' } });
  assert.deepEqual(network.calls.invoke.at(-1), ['settings', { connections: 16 }]);
  byTag(tree, 'select').find(select => select.props['aria-label'] === '整体下载限速').props.onChange({ target: { value: '512' } });
  assert.deepEqual(network.calls.invoke.at(-1), ['settings', { downloadLimit: 512 }]);
  byTestId(tree, 'settings-open-download-folder')[0].props.onClick();
  assert.deepEqual(network.calls.invoke.at(-1), ['openFolder', undefined]);
  byTestId(tree, 'settings-open-proxy')[0].props.onClick();
  assert.deepEqual(network.calls.panels, ['proxy']);
  assert.equal(byTestId(tree, 'dns-input').length, 1);

  const advanced = panelProps(state, { route: 'advanced' });
  tree = app.render(jsx(SettingsPanel, advanced.props));
  byTestId(tree, 'settings-open-scripts')[0].props.onClick();
  assert.deepEqual(advanced.calls.panels, ['scripts']);
  byTestId(tree, 'developer-mode-toggle')[0].props.onClick();
  tree = app.render(jsx(SettingsPanel, advanced.props));
  assert.equal(byTestId(tree, 'developer-confirmation').length, 1);
  await byTestId(tree, 'developer-confirm-enable')[0].props.onClick();
  await flush();
  assert.deepEqual(advanced.calls.invoke.at(-1), ['settings', { developerMode: true }]);
  tree = app.render(jsx(SettingsPanel, advanced.props));
  assert.equal(byTestId(tree, 'developer-confirmation').length, 0);
  byTestId(tree, 'settings-open-about')[0].props.onClick();
  assert.deepEqual(advanced.calls.route, [['about', '']]);
});

test('about page shows version channel, persistent update result and platform notes', async () => {
  const app = createRenderer();
  const SettingsPanel = app.load(src('SettingsPanel.tsx')).default;
  const checkResult = { available: true, version: '0.7.3', url: 'https://github.com/smcloudcat/mica/releases' };
  const invoke = async action => (action === 'checkUpdate' ? checkResult : null);
  const windows = panelProps(baseState(), { route: 'about', invoke });
  let tree = app.render(jsx(SettingsPanel, windows.props));
  assert.equal(textOf(byTestId(tree, 'about-channel')[0]), '本地构建');
  assert.equal(byTestId(tree, 'about-unsigned').length, 1);
  assert.equal(byTestId(tree, 'about-android-channel').length, 0);
  await byTestId(tree, 'check-update')[0].props.onClick();
  await flush();
  tree = app.render(jsx(SettingsPanel, windows.props));
  assert.match(textOf(byTestId(tree, 'update-message')[0]), /发现新版本 0\.7\.3/);
  assert.match(textOf(tree), /前往更新/);

  const dev = panelProps(baseState({ platform: 'android', version: '0.7.2-dev' }), { route: 'about' });
  tree = app.render(jsx(SettingsPanel, dev.props));
  assert.equal(textOf(byTestId(tree, 'about-channel')[0]), '开发');
  assert.equal(byTestId(tree, 'about-unsigned').length, 0);
  assert.equal(byTestId(tree, 'about-android-channel').length, 1);

  const preview = panelProps(baseState({ platform: 'preview' }), { route: 'about', isPreview: true });
  tree = app.render(jsx(SettingsPanel, preview.props));
  assert.equal(textOf(byTestId(tree, 'about-channel')[0]), '预览');
});

test('about only labels an explicit stable build as stable and copies software diagnostics through native code', async () => {
  const app = createRenderer(), calls = [];
  const SettingsPanel = app.load(src('SettingsPanel.tsx')).default;
  const state = baseState({build:{schemaVersion:1,version:'0.7.2',channel:'stable',id:'synthetic-build',builtAt:'2026-12-30T00:00:00.000Z',sourceSha256:'a'.repeat(64)},
    runtime:{applicationId:'cn.czzu.mica',engine:'Chromium',engineVersion:'145.0.0',electron:'45.8.2'}});
  const { props } = panelProps(state,{route:'about',invoke:async(action,payload)=>{calls.push([action,payload]);return {copied:true};}});
  let tree=app.render(jsx(SettingsPanel,props));
  assert.equal(textOf(byTestId(tree,'about-channel')[0]),'稳定');
  assert.equal(textOf(byTestId(tree,'about-build-id')[0]),'synthetic-build');
  await byTestId(tree,'copy-diagnostics')[0].props.onClick(); await flush();
  assert.deepEqual(calls,[['copyDiagnostics',undefined]]);
  tree=app.render(jsx(SettingsPanel,props)); assert.match(textOf(tree),/已复制/);
});

test('export card selects format and categories, estimates size, and only exports picked data', async () => {
  const app = createRenderer();
  const BackupSettings = app.load(src('BackupSettings.tsx')).default;
  const calls = [];
  let reply = { file: 'Mica-backup.json', bytes: 2048, encrypted: false, counts: { settings: 8, startSettings: 1 } };
  const invoke = async (action, payload) => { calls.push([action, payload]); return reply; };
  const props = { state: baseState(), invoke, readOnly: false };
  let tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-export').length, 1);
  assert.equal(byTestId(tree, 'backup-restore').length, 1);
  assert.equal(byTestId(tree, 'backup-format-plain')[0].props['aria-pressed'], true);
  assert.equal(byTestId(tree, 'backup-export-plain').length, 1);
  assert.match(textOf(byTestId(tree, 'backup-estimate')[0]), /将导出 5 类/);
  assert.equal(byTestId(tree, 'export-category-credentials')[0].props.disabled, true, '普通格式不含密码本');
  assert.equal(byTestId(tree, 'export-category-startSettings')[0].props.checked, false, '首页设置默认不勾选');
  assert.match(textOf(byTestId(tree, 'backup-export')[0]), /界面设置 7 项/, '临时网页调试开关不参与导出');

  byTestId(tree, 'export-category-bookmarks')[0].props.onChange({ target: { checked: false } });
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-estimate')[0]), /将导出 4 类/);

  byTestId(tree, 'export-preset-settings')[0].props.onClick();
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-estimate')[0]), /将导出 2 类/);
  await byTestId(tree, 'backup-export-plain')[0].props.onClick();
  await flush();
  let last = calls.at(-1);
  assert.equal(last[0], 'exportBackup');
  assert.equal(last[1].encrypted, false);
  assert.deepEqual(last[1].categories, ['settings', 'startSettings']);
  assert.ok(last[1].startSettings && typeof last[1].startSettings === 'object');
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-message')[0]), /已导出 Mica-backup\.json.*不含密码.*界面设置 8/);

  byTestId(tree, 'export-preset-all')[0].props.onClick();
  byTestId(tree, 'backup-format-encrypted')[0].props.onClick();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'export-category-credentials')[0].props.disabled, false);
  assert.equal(byTestId(tree, 'export-category-credentials')[0].props.checked, true);
  const before = calls.length;
  await byTestId(tree, 'backup-export-encrypted')[0].props.onClick();
  await flush();
  assert.equal(calls.length, before, 'short passphrase must not call native export');
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-error')[0]), /至少 8 位/);
  byTestId(tree, 'passphrase-input')[0].props.onChange({ target: { value: '12345678' } });
  reply = null;
  tree = app.render(jsx(BackupSettings, props));
  await byTestId(tree, 'backup-export-encrypted')[0].props.onClick();
  await flush();
  last = calls.at(-1);
  assert.equal(last[1].encrypted, true);
  assert.equal(last[1].passphrase, '12345678');
  assert.ok(last[1].categories.includes('credentials'));
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-message').length, 0, 'cancelled save writes nothing and shows no receipt');

  reply = { file: '', bytes: 1024, encrypted: true };
  await byTestId(tree, 'backup-export-encrypted')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-message')[0]), /^已导出备份（1\.0 KB，口令加密）/);

  const lockedTree = app.render(jsx(BackupSettings, { state: baseState({ credentialsLocked: true }), invoke, readOnly: false }));
  assert.equal(byTestId(lockedTree, 'backup-format-encrypted')[0].props.disabled, true);
  assert.match(textOf(lockedTree), /密码本已锁定/);
});

test('encrypted export and restore keep separate passphrases and visibility through preview and apply', async () => {
  const app = createRenderer();
  const BackupSettings = app.load(src('BackupSettings.tsx')).default;
  const calls = [];
  const invoke = async (action, payload) => {
    calls.push([action, payload]);
    if (action === 'pickBackupFile') return { token: 'test', encrypted: true, needsPassphrase: true };
    if (action === 'previewBackup') return { token: 'test', encrypted: true, exported: Date.now(), counts: { bookmarks: 1 } };
    if (action === 'exportBackup') return { file: 'new.json', bytes: 200, encrypted: true };
    if (action === 'applyBackup') return { added: { bookmarks: 1 }, skipped: {}, duplicates: {}, capacity: {} };
  };
  const props = { state: baseState(), invoke, readOnly: false };
  const get = id => byTestId(app.render(jsx(BackupSettings, props)), id)[0].props;
  const click = async id => { get(id).onClick(); await flush(); };
  const reveal = card => findBy(get(card).children, n => n.props?.['aria-label'] === '显示口令')[0].props.onClick();

  await click('backup-format-encrypted');
  get('passphrase-input').onChange({ target: { value: 'new-export' } });
  reveal('backup-export');
  await click('backup-import-pick');
  assert.equal(get('restore-passphrase').value, '');
  assert.equal(get('restore-passphrase').type, 'password');
  get('restore-passphrase').onChange({ target: { value: 'old-restore' } });
  assert.equal(get('passphrase-input').value, 'new-export');
  await click('backup-preview');
  assert.equal(calls.at(-1)[1].passphrase, 'old-restore');
  await click('backup-export-encrypted');
  assert.equal(calls.at(-1)[1].passphrase, 'new-export');
  assert.equal(get('passphrase-input').value, '');
  assert.equal(get('passphrase-input').type, 'password');
  get('passphrase-input').onChange({ target: { value: 'another-export' } });
  reveal('backup-export');
  await click('backup-format-plain');
  await click('backup-format-encrypted');
  assert.equal(get('passphrase-input').value, '');
  assert.equal(get('passphrase-input').type, 'password');
  await click('backup-apply');
  assert.equal(calls.at(-1)[0], 'applyBackup');
  assert.equal(calls.at(-1)[1].passphrase, 'old-restore');
  assert.equal('startSettings' in calls.find(([action]) => action === 'exportBackup')[1], false);
});

test('restore distinguishes scripts from replacing the whole home and only writes the selected categories', async () => {
  const app = createRenderer();
  const BackupSettings = app.load(src('BackupSettings.tsx')).default;
  const { startSettings } = require('./fixtures/backup-personalization.json');
  const home = 'mica.start.v1';
  const old = JSON.stringify({ ...startSettings, layout: 'standard', links: [] });
  storage.set(home, old);
  const applied = [];
  const invoke = async (action, payload) => {
    if (action === 'pickBackupFile') return {
      token: 'sample', encrypted: false, exported: Date.now(), counts: { scripts: 2, startSettings: 1 },
      diff: { added: { scripts: 1 }, duplicates: { scripts: 1 }, capacity: { scripts: 0 } },
    };
    if (action === 'applyBackup') {
      applied.push(payload.categories);
      return { added: { scripts: 1 }, skipped: { scripts: 1 }, duplicates: { scripts: 1 }, capacity: { scripts: 0 }, errors: {}, startSettings };
    }
  };
  const props = { state: baseState(), invoke, readOnly: false };
  const get = id => byTestId(app.render(jsx(BackupSettings, props)), id)[0];
  const click = async id => { get(id).props.onClick(); await flush(); };
  const set = (key, checked) => get('restore-category-' + key).props.onChange({ target: { checked } });
  const meta = () => textOf(get('backup-preview-meta'));
  await click('backup-import-pick');
  assert.equal(get('restore-category-startSettings').props.checked, false);
  assert.equal(get('restore-category-scripts').props.checked, true);
  assert.match(textOf(get('backup-preview-result')), /新增 1／重复 1／超额 0.*沿用备份中的启用状态/);
  assert.doesNotMatch(meta(), /将替换/);
  assert.equal(textOf(get('backup-apply')), '合并导入');
  await click('backup-apply');
  assert.equal(storage.get(home), old);
  await click('backup-done');
  await click('backup-import-pick');
  set('startSettings', true);
  assert.match(meta(), /预计新增 1 条，重复 1 条.*将替换本机首页/);
  assert.equal(textOf(get('backup-apply')), '确认导入');
  set('scripts', false);
  assert.doesNotMatch(textOf(get('backup-preview-result')), /预计新增|沿用备份中的启用状态/);
  assert.match(meta(), /将替换本机首页（布局、快捷网站和壁纸）/);
  assert.equal(textOf(get('backup-apply')), '替换首页');
  assert.equal(storage.get(home), old);
  await click('backup-apply');
  assert.deepEqual(applied, [['scripts'], ['startSettings']]);
  assert.deepEqual(JSON.parse(storage.get(home)), startSettings);
  assert.match(textOf(get('backup-receipt')), /首页快捷网站与壁纸已恢复/);
  storage.delete(home);
});

test('restore runs choose → preview diff → receipt, keeps wrong passphrase inline and resets on cancel', async () => {
  const app = createRenderer();
  const BackupSettings = app.load(src('BackupSettings.tsx')).default;
  const calls = [];
  const exported = Date.now();
  let pickResult = {
    token: 'tok-1', encrypted: false, needsPassphrase: false, exported, version: '0.7.1',
    counts: { bookmarks: 2, history: 1, settings: 5 },
    diff: { added: { bookmarks: 1, history: 1 }, duplicates: { bookmarks: 1, history: 0 }, capacity: { bookmarks: 0, history: 0 } },
  };
  let applyReceipt = {
    added: { bookmarks: 1 }, skipped: { bookmarks: 1 }, duplicates: { bookmarks: 1 }, capacity: { bookmarks: 0 },
    errors: {}, settingsRestored: false, settingsError: '', startSettings: null,
  };
  let previewResult = null;
  const invoke = async (action, payload) => {
    calls.push([action, payload]);
    if (action === 'pickBackupFile') return pickResult;
    if (action === 'previewBackup') {
      if (previewResult instanceof Error) throw previewResult;
      return previewResult;
    }
    if (action === 'applyBackup') return applyReceipt;
    return null;
  };
  const props = { state: baseState(), invoke, readOnly: false };
  let tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'restore-step-1')[0].props['aria-current'], 'step');
  await byTestId(tree, 'backup-import-pick')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'restore-step-2')[0].props['aria-current'], 'step');
  assert.equal(byTestId(tree, 'backup-preview-result').length, 1);
  const meta = textOf(byTestId(tree, 'backup-preview-meta')[0]);
  assert.match(meta, /来源版本 v0\.7\.1/);
  assert.match(meta, /预计新增 2 条，重复 1 条，超出容量 0 条/);
  assert.equal(byTestId(tree, 'restore-category-settings')[0].props.checked, false, '覆盖型设置默认不勾选');
  assert.equal(byTestId(tree, 'restore-category-bookmarks')[0].props.checked, true);
  assert.match(textOf(byTestId(tree, 'backup-preview-result')[0]), /新增 1／重复 1／超额 0/);
  assert.match(textOf(byTestId(tree, 'backup-preview-result')[0]), /覆盖型变更/);
  byTestId(tree, 'restore-category-bookmarks')[0].props.onChange({ target: { checked: false } });
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-apply')[0].props.disabled, false, '仍勾选着浏览足迹');
  assert.match(textOf(byTestId(tree, 'backup-preview-meta')[0]), /预计新增 1 条，重复 0 条，超出容量 0 条/);
  byTestId(tree, 'restore-category-history')[0].props.onChange({ target: { checked: false } });
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-apply')[0].props.disabled, true, '未勾选任何类别时禁用合并');
  assert.match(textOf(byTestId(tree, 'backup-preview-meta')[0]), /预计新增 0 条，重复 0 条，超出容量 0 条/);
  byTestId(tree, 'restore-category-settings')[0].props.onChange({ target: { checked: true } });
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(textOf(byTestId(tree, 'backup-apply')[0]), '替换设置');
  assert.match(textOf(byTestId(tree, 'backup-preview-meta')[0]), /将替换本机界面设置/);
  byTestId(tree, 'restore-category-settings')[0].props.onChange({ target: { checked: false } });
  tree = app.render(jsx(BackupSettings, props));
  byTestId(tree, 'restore-category-bookmarks')[0].props.onChange({ target: { checked: true } });
  tree = app.render(jsx(BackupSettings, props));
  await byTestId(tree, 'backup-apply')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-preview-result').length, 0);
  assert.equal(byTestId(tree, 'restore-step-3')[0].props['aria-current'], 'step');
  assert.equal(byTestId(tree, 'backup-receipt').length, 1);
  assert.match(textOf(byTestId(tree, 'backup-receipt')[0]), /新增 1，跳过 1（重复 1，容量不足 0）/);
  assert.match(textOf(byTestId(tree, 'backup-message')[0]), /导入完成：我的收藏：新增 1.*重复 1/);
  byTestId(tree, 'backup-done')[0].props.onClick();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'restore-step-1')[0].props['aria-current'], 'step');
  assert.equal(byTestId(tree, 'backup-receipt').length, 0);

  // Encrypted file: wrong passphrase keeps the pending file and input for retry.
  pickResult = { token: 'tok-2', encrypted: true, needsPassphrase: true };
  tree = app.render(jsx(BackupSettings, props));
  await byTestId(tree, 'backup-import-pick')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-import').length, 1);
  await byTestId(tree, 'backup-preview')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-error')[0]), /至少 8 位/);
  byTestId(tree, 'restore-passphrase')[0].props.onChange({ target: { value: 'wrong-pass' } });
  previewResult = new Error("Error invoking remote method 'mica:invoke': Error: 备份口令错误或文件已损坏");
  tree = app.render(jsx(BackupSettings, props));
  await byTestId(tree, 'backup-preview')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.match(textOf(byTestId(tree, 'backup-error')[0]), /^解密未完成，请检查口令与文件格式后重试。/);
  assert.equal(textOf(byTestId(tree, 'backup-error-code')[0]), 'DECRYPT_FAILED');
  assert.equal(byTestId(tree, 'restore-passphrase')[0].props.value, 'wrong-pass', '错误口令保留输入可原地重试');
  assert.equal(byTestId(tree, 'backup-import').length, 1, '仍停留在选择文件步骤');
  await byTestId(tree, 'backup-export-plain')[0].props.onClick();
  await flush(); tree = app.render(jsx(BackupSettings, props));
  assert.equal(textOf(byTestId(tree, 'backup-error-code')[0]), 'DECRYPT_FAILED', '无关导出不能清除解密错误');
  previewResult = {
    token: 'tok-2', encrypted: true, exported, version: '0.7.2', counts: { credentials: 1 },
    diff: { added: { credentials: 1 }, duplicates: { credentials: 0 }, capacity: { credentials: 0 } },
  };
  tree = app.render(jsx(BackupSettings, props));
  await byTestId(tree, 'backup-preview')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(byTestId(tree, 'backup-preview-result').length, 1);
  assert.match(textOf(byTestId(tree, 'backup-preview-result')[0]), /加密完整备份/);
  assert.equal(byTestId(tree, 'restore-category-credentials')[0].props.checked, true);
  byText(tree, '取消')[0].props.onClick();
  await flush();
  tree = app.render(jsx(BackupSettings, props));
  assert.equal(calls.at(-1)[0], 'cancelBackup');
  assert.equal(byTestId(tree, 'backup-preview-result').length, 0);
  assert.equal(byTestId(tree, 'backup-step-pick').length, 1);
});

test('exportDocument filters categories and plaintext backups never carry credentials', () => {
  const { buildBackup, exportDocument } = require('../shared/backup.cjs');
  const doc = {
    version: '0.7.2', exported: 1700000000000,
    bookmarks: [{ url: 'https://a.example/', title: 'A', time: 1 }],
    history: [{ url: 'https://b.example/', title: 'B', time: 2 }],
    searchQueries: [{ text: 'x', time: 3 }],
    credentials: [{ id: '1', label: 'L', url: 'https://a.example', username: 'u', password: 'secret-value', note: '', updated: 4 }],
    scripts: [], settings: { theme: 'dark' },
    startSettings: { layout: 'compact', wallpaper: { kind: 'tide' }, links: [] },
  };
  const plain = buildBackup(exportDocument(doc, ['bookmarks', 'credentials']), { encrypted: false });
  assert.equal(plain.bookmarks.length, 1);
  assert.equal(plain.history.length, 0);
  assert.equal(plain.credentials.length, 0);
  assert.equal(plain.startSettings, null);
  assert.deepEqual(plain.settings, {});
  const encrypted = buildBackup(exportDocument(doc, ['bookmarks', 'credentials']), { encrypted: true });
  assert.equal(encrypted.credentials.length, 1);
  assert.equal(encrypted.history.length, 0);
  const all = buildBackup(exportDocument(doc, undefined), { encrypted: true });
  assert.equal(all.history.length, 1);
  assert.equal(all.startSettings.layout, 'compact');
});

test('partial restore UI keeps per-category safe codes and never automatically replays an import', async () => {
  const app = createRenderer();
  const BackupSettings = app.load(src('BackupSettings.tsx')).default;
  let applied = 0, picks = 0, rollback = false;
  const invoke = async action => {
    if (action === 'pickBackupFile') {
      picks++;
      return { token: 'receipt', encrypted: false, needsPassphrase: false, exported: Date.now(), counts: { bookmarks: 1, scripts: 1 } };
    }
    if (action === 'applyBackup') {
      applied++;
      return { added: { bookmarks: rollback ? 0 : 1, scripts: 0 }, skipped: { bookmarks: rollback ? 1 : 0, scripts: 1 },
        duplicates: { bookmarks: 0, scripts: 0 }, capacity: { bookmarks: 0, scripts: 0 },
        errors: { scripts: { version: 1, code: rollback ? 'ROLLBACK_FAILED' : 'INVALID_INPUT', message: 'SECRET /private' } },
        settingsRestored: false, settingsError: null };
    }
    return null;
  };
  const props = { state: baseState(), invoke, readOnly: false };
  const get = id => byTestId(app.render(jsx(BackupSettings, props)), id)[0];
  const click = async id => { get(id).props.onClick(); await flush(); };
  await click('backup-import-pick'); await click('backup-apply');
  assert.equal(textOf(get('backup-receipt-title')), '导入部分完成');
  assert.match(textOf(get('backup-receipt-bookmarks')), /新增 1/);
  assert.match(textOf(get('backup-receipt-scripts')), /未写入 1.*INVALID_INPUT/);
  assert.doesNotMatch(textOf(get('backup-receipt')), /SECRET|private/);
  await click('backup-export-plain');
  assert.equal(textOf(get('backup-receipt-title')), '导入部分完成');
  assert.equal(applied, 1);
  await click('backup-retry');
  assert.equal(picks, 2);
  assert.equal(applied, 1, 'Reselecting a file cannot apply it automatically');
  rollback = true;
  await click('backup-apply');
  assert.equal(textOf(get('backup-receipt-title')), '导入结果待核对');
  assert.equal(byTestId(app.render(jsx(BackupSettings, props)), 'backup-retry').length, 0);
  assert.match(textOf(get('backup-error')), /暂勿重复导入/);
  assert.equal(applied, 2);
});
