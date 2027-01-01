const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const Fragment = Symbol('Fragment');
const jsx = (type, props, key) => ({ type, props: props || {}, key });

// 最小函数组件宿主：只跑渲染函数与事件回调，不依赖 DOM（同 ui-kit.test.cjs）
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
    useId() { return 'r' + cursor++; },
  };
  return { cells, react, begin() { cursor = 0; } };
}

const caches = new WeakMap();
function resolve(base, name) {
  const candidates = [name, name + '.tsx', name + '.ts', name + '/index.tsx', name + '/index.ts'];
  for (const candidate of candidates) {
    const full = path.join(base, candidate);
    if (fs.existsSync(full) && fs.statSync(full).isFile()) return full;
  }
  return null;
}
function loadModule(file, host) {
  if (!caches.has(host)) caches.set(host, new Map());
  const cache = caches.get(host);
  if (cache.has(file)) return cache.get(file);
  const source = fs.readFileSync(file, 'utf8');
  const js = ts.transpileModule(source, { fileName: file, compilerOptions: {
    target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX,
  } }).outputText;
  const exports = {};
  cache.set(file, exports);
  const req = name => {
    if (name === 'react') return host.react;
    if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment };
    if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (name.endsWith('.css')) return {};
    if (name.startsWith('.')) {
      const full = resolve(path.dirname(file), name);
      if (!full) throw new Error(`无法解析 ${name}（来自 ${file}）`);
      if (full.endsWith('.mjs') || full.endsWith('.cjs') || full.endsWith('.js')) return require(full);
      return loadModule(full, host);
    }
    return require(name);
  };
  new Function('exports', 'require', js)(exports, req);
  return exports;
}
const src = file => path.join(__dirname, '../src', file);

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
const hasClass = (node, name) => typeof node.props?.className === 'string' && node.props.className.split(/\s+/).includes(name);

function snapshot() {
  return {
    platform: 'windows', version: '0.7.2', activeId: 'a', privateAvailable: false, canReopen: true,
    tabs: [
      { id: 'a', title: 'Mica 双端体验评审', url: 'https://github.com/smcloudcat/mica' },
      { id: 'b', title: 'Android 开发者文档', url: 'https://developer.android.com/guide' },
      { id: 'c', title: '新标签页', url: 'mica://newtab' },
    ],
    settings: {}, bookmarks: [], history: [], searchQueries: [], credentials: [], downloads: [], profiles: [], scripts: [],
    adBlock: { enabled: true, custom: [], allow: [], builtIn: 0 },
    proxy: { enabled: false, status: '未连接', coreAvailable: false },
  };
}

test('MoreMenu: closed trigger exposes menu semantics; items keep the same names as panels and close before acting', () => {
  const host = createHost();
  const { MoreMenu } = loadModule(src('MoreMenu.tsx'), host);
  const calls = [];
  const items = [
    { id: 'proxy', label: '连接与订阅', icon: null, testId: 'more-proxy', onSelect: () => calls.push('proxy') },
    { id: 'downloads', label: '下载中心', icon: null, testId: 'more-downloads', badge: 2, onSelect: () => calls.push('downloads') },
    { id: 'settings', label: '偏好设置', icon: null, testId: 'more-settings', onSelect: () => calls.push('settings') },
  ];
  const opened = [];
  let tree;
  const render = open => { host.begin(); return MoreMenu({ open, onOpenChange: value => opened.push(value), items }); };
  tree = render(false);
  const trigger = byTestId(tree, 'more-menu-button')[0];
  assert.equal(trigger.props.label, '更多', 'IconButton 用 label 生成 aria-label 与提示');
  assert.equal(trigger.props['aria-haspopup'], 'menu');
  assert.equal(trigger.props['aria-expanded'], false);
  assert.equal(trigger.props['aria-controls'], undefined);
  assert.equal(byTestId(tree, 'more-menu').length, 0, '关闭时不渲染菜单');

  trigger.props.onClick();
  assert.deepEqual(opened, [true]);
  trigger.props.onKeyDown({ key: 'ArrowDown', preventDefault() {} });
  assert.deepEqual(opened, [true, true], '未打开时按 ↓ 也打开菜单');

  tree = render(true);
  assert.equal(byTestId(tree, 'more-menu-button')[0].props['aria-expanded'], true);
  const menu = byTestId(tree, 'more-menu')[0];
  assert.equal(menu.props.role, 'menu');
  assert.equal(menu.props['aria-label'], '更多');
  const entries = findBy(menu, node => node.props?.role === 'menuitem');
  assert.deepEqual(entries.map(entry => textOf(entry)), ['连接与订阅', '下载中心2', '偏好设置']);
  assert.deepEqual(entries.map(entry => entry.props['data-testid']), ['more-proxy', 'more-downloads', 'more-settings']);
  assert.equal(entries[0].props.tabIndex, -1, '菜单项由方向键管理焦点');

  entries[2].props.onClick();
  assert.deepEqual(opened, [true, true, false], '选择后先关闭菜单再执行动作');
  assert.deepEqual(calls, ['settings']);

  const prevent = () => {};
  menu.props.onKeyDown({ key: 'ArrowDown', preventDefault: prevent });
  menu.props.onKeyDown({ key: 'Tab', preventDefault: prevent });
  assert.deepEqual(opened, [true, true, false, false], 'Tab 离开时收起菜单');
});

test('TabSidebar: top section holds new tab, overview and tab search; filtering narrows rows and keeps a clear path', () => {
  const host = createHost();
  const { TabSidebar } = loadModule(src('TabWorkspace.tsx'), host);
  const props = {
    state: snapshot(), icons: {}, panelOpen: false, rail: false,
    invoke: async () => null, onShowTab() {}, onPrivate() {}, onOverview() {},
  };
  const render = () => { host.begin(); return TabSidebar(props); };
  let tree = render();
  assert.equal(byTestId(tree, 'sidebar-new-tab').length, 1);
  assert.equal(byTestId(tree, 'new-private').length, 1);
  assert.equal(byTestId(tree, 'open-tab-overview').length, 1);
  assert.equal(byTestId(tree, 'tab-search').length, 1);
  assert.equal(findBy(tree, node => hasClass(node, 'tab-row')).length, 3);
  assert.equal(byTestId(tree, 'tab-count')[0].props.children, '03');
  const rows = findBy(tree, node => hasClass(node, 'tab-row'));
  assert.ok(rows.every(row => findBy(row, node => hasClass(node, 'nav-label')).length >= 1), '标签文字带 nav-label，窄轨隐藏后仍可读');

  const search = () => byTestId(render(), 'tab-search')[0];
  search().props.onChange({ target: { value: 'android' } });
  tree = render();
  const filtered = findBy(tree, node => hasClass(node, 'tab-row'));
  assert.equal(filtered.length, 1, '按标题与站点过滤，忽略大小写');
  assert.equal(filtered[0].props['data-tab-id'], 'b');
  assert.equal(byTestId(tree, 'tab-count')[0].props.children, '1/3');
  assert.equal(byTestId(tree, 'tab-search-clear').length, 1);

  search().props.onChange({ target: { value: '不存在的标签' } });
  tree = render();
  assert.equal(findBy(tree, node => hasClass(node, 'tab-row')).length, 0);
  assert.equal(byTestId(tree, 'tab-search-empty').length, 1);
  assert.match(textOf(byTestId(tree, 'tab-search-empty')[0]), /没有匹配/);

  search().props.onKeyDown({ key: 'Escape', preventDefault() {}, stopPropagation() {}, currentTarget: { blur() {} } });
  tree = render();
  assert.equal(byTestId(tree, 'tab-search')[0].props.value, '');
  assert.equal(findBy(tree, node => hasClass(node, 'tab-row')).length, 3, 'Esc 清空搜索并恢复全部标签');
});

test('TabSidebar: the icon rail suspends the hidden filter and restores its draft when expanded', () => {
  const host = createHost();
  const { TabSidebar } = loadModule(src('TabWorkspace.tsx'), host);
  const state = snapshot();
  const render = (rail = false) => {
    host.begin();
    return TabSidebar({ state, icons: {}, rail, panelOpen: false, invoke: async () => null, onShowTab() {}, onPrivate() {}, onOverview() {} });
  };
  const rows = tree => findBy(tree, node => hasClass(node, 'tab-row')).map(row => row.props['data-tab-id']);
  for (const [query, expected] of [['android', ['b']], ['短窗无结果'.repeat(24), []]]) {
    byTestId(render(), 'tab-search')[0].props.onChange({ target: { value: query } });
    assert.deepEqual(rows(render()), expected);
    const rail = render(true);
    assert.deepEqual(rows(rail), ['a', 'b', 'c']);
    assert.equal(byTestId(rail, 'tab-search-empty').length, 0);
    const expanded = render();
    assert.equal(byTestId(expanded, 'tab-search')[0].props.value, query);
    assert.deepEqual(rows(expanded), expected);
  }
  assert.equal(textOf(byTestId(render(), 'tab-search-empty')[0]), '没有匹配的标签页清除搜索');
  state.platform = 'android';
  assert.match(textOf(byTestId(render(), 'tab-search-empty')[0]), /短窗无结果/);
});

test('TabOverview: cards stay minimal until organize mode; organize enables selection, reorder tools and batch close', async () => {
  const host = createHost();
  const { TabOverview } = loadModule(src('TabWorkspace.tsx'), host);
  const invoked = [];
  const props = {
    state: snapshot(), icons: {}, invoke: async (action, payload) => { invoked.push([action, payload]); return null; },
    onShowTab() {}, onPrivate() {},
  };
  const render = () => { host.begin(); return TabOverview(props); };
  let tree = render();
  assert.equal(byTestId(tree, 'tab-overview').length, 1);
  assert.equal(findBy(tree, node => hasClass(node, 'tab-card')).length, 3);
  assert.equal(findBy(tree, node => hasClass(node, 'tw-check')).length, 0, '常态卡片不显示勾选框');
  assert.equal(findBy(tree, node => hasClass(node, 'tw-card-tools')).length, 0, '排序与置顶不占常态卡片');
  assert.equal(byTestId(tree, 'tab-sleep').length, 0, '休眠入口收进整理模式');
  assert.equal(byTestId(tree, 'tab-close').length, 3, '关闭常驻卡片');
  assert.equal(byTestId(tree, 'tab-menu-button').length, 3, '更多常驻卡片');
  assert.equal(byTestId(tree, 'tab-organize-toggle')[0].props['aria-pressed'], false);

  byTestId(tree, 'tab-organize-toggle')[0].props.onClick();
  tree = render();
  assert.equal(byTestId(tree, 'tab-organize-toggle')[0].props['aria-pressed'], true);
  assert.equal(byTestId(tree, 'tab-organize-bar').length, 1);
  assert.equal(findBy(tree, node => hasClass(node, 'tw-check')).length, 3);
  assert.equal(findBy(tree, node => hasClass(node, 'tw-card-tools')).length, 3);
  assert.equal(byTestId(tree, 'tab-move-next').length, 3);
  assert.equal(findBy(tree, node => typeof node.type === 'function' && node.type.name === 'PinButton').length, 3, '置顶按钮在整理模式出现');
  assert.equal(byTestId(tree, 'tab-sleep').length, 1, '只有可休眠的后台网页显示休眠（当前页与起始页除外）');
  assert.equal(byTestId(tree, 'tab-close-selected')[0].props.disabled, true, '未选择时不能批量关闭');

  byTestId(tree, 'tab-select-all')[0].props.onClick();
  tree = render();
  assert.equal(textOf(byTestId(tree, 'tab-selected-count')[0]), '已选 3 页');
  assert.equal(byTestId(tree, 'tab-close-selected')[0].props.disabled, false);
  assert.equal(textOf(byTestId(tree, 'tab-select-all')[0]), '取消全选');

  const previousWindow = global.window;
  const prompts = [];
  global.window = { ...(previousWindow || {}), confirm: message => { prompts.push(message); return true; } };
  try {
    byTestId(tree, 'tab-close-selected')[0].props.onClick();
    await new Promise(resolve => setImmediate(resolve));
    tree = render();
  } finally {
    global.window = previousWindow;
  }
  assert.equal(prompts.length, 1);
  assert.match(prompts[0], /关闭所选的 3 个标签页/);
  assert.deepEqual(invoked.filter(([action]) => action === 'closeTab').map(([, payload]) => payload.id), ['a', 'b', 'c']);
  assert.equal(textOf(byTestId(tree, 'tab-organize-message')[0]), '已关闭 3 个标签页');
  assert.equal(textOf(byTestId(tree, 'tab-selected-count')[0]), '已选 0 页');

  byTestId(tree, 'tab-organize-toggle')[0].props.onClick();
  tree = render();
  assert.equal(byTestId(tree, 'tab-organize-bar').length, 0, '完成整理后回到常态卡片');
  assert.equal(findBy(tree, node => hasClass(node, 'tw-card-tools')).length, 0);
});

test('AndroidDrawer: groups follow the 0.8.0 order, every entry maps to a panel and private mode pins safety first', () => {
  const host = createHost();
  const { AndroidDrawer, ANDROID_WIDE_QUERY } = loadModule(src('AndroidShell.tsx'), host);
  assert.equal(ANDROID_WIDE_QUERY, '(min-width: 900px)', '平板常驻侧栏门槛为 900px');
  const state = snapshot();
  state.platform = 'android';
  state.tabs[0].blockedCount = 4;
  state.bookmarks = [{ title: 'Mica', url: 'https://github.com/smcloudcat/mica', time: 1 }];
  state.credentials = [{ id: 'c1', label: 'Example', url: 'https://example.org', host: 'example.org', username: 'u', note: '', updated: 1 }];
  state.downloads = [{ id: 'd1', name: 'a.zip', url: 'https://example.org/a.zip', total: 10, received: 2, speed: 1, connections: 2, status: 'downloading' }];
  state.proxy = { enabled: true, status: '运行中', node: '香港 01', coreAvailable: true };
  state.scripts = [{ name: 's', version: '1', description: '', matches: [], excludeMatches: [], requires: [], grants: [], runAt: 'document-end', id: 's1', enabled: true }];
  state.adBlock = { enabled: true, custom: [], allow: [], builtIn: 3 };
  const calls = [];
  const props = {
    state, active: state.tabs[0], privateMode: false, home: false, filterPaused: false, blockedCount: 4,
    bookmarked: true, documentOpen: true, mark: null, closeRef: { current: null },
    onClose: () => calls.push('close'), onHome: () => calls.push('home'), onOpen: panel => calls.push(panel),
    onBookmark: () => calls.push('bookmark'), onToggleTheme: () => calls.push('theme'), resolvedTheme: 'light',
  };
  const render = overrides => { host.begin(); return AndroidDrawer({ ...props, ...overrides }); };
  let tree = render();
  assert.equal(byTestId(tree, 'android-drawer').length, 1);
  const groups = findBy(tree, node => hasClass(node, 'drawer-group'));
  assert.deepEqual(
    groups.map(group => textOf(findBy(group, node => hasClass(node, 'section-label'))[0])),
    ['当前页面', '导航', '设置'],
  );
  const entries = ['tools', 'privacy', 'bookmark', 'home', 'tabs', 'bookmarks', 'history', 'downloads', 'proxy', 'credentials', 'scripts', 'adblock', 'settings', 'theme'];
  for (const id of entries) assert.equal(byTestId(tree, `drawer-${id}`).length, 1, `缺少入口 drawer-${id}`);
  assert.equal(byTestId(tree, 'drawer-safety').length, 0, '普通模式不显示无痕安全入口');
  assert.equal(findBy(tree, node => hasClass(node, 'drawer-row')).length, 14);
  assert.match(textOf(byTestId(tree, 'drawer-downloads')[0]), /下载中心.*1/);
  assert.match(textOf(byTestId(tree, 'drawer-proxy')[0]), /连接与订阅.*已连接 · 香港 01/);
  assert.match(textOf(byTestId(tree, 'drawer-tabs')[0]), /标签页.*3 个/);
  assert.match(textOf(byTestId(tree, 'drawer-bookmark')[0]), /已收藏此页/);
  assert.match(textOf(byTestId(tree, 'drawer-privacy')[0]), /本页隐私与拦截.*已拦截 4 次/);
  assert.match(textOf(byTestId(tree, 'drawer-settings')[0]), /偏好设置/);
  assert.match(textOf(findBy(tree, node => hasClass(node, 'brand'))[0]), /普通/);

  for (const id of ['tools', 'privacy', 'tabs', 'bookmarks', 'history', 'downloads', 'proxy', 'credentials', 'scripts', 'adblock', 'settings']) {
    byTestId(tree, `drawer-${id}`)[0].props.onClick();
  }
  byTestId(tree, 'drawer-bookmark')[0].props.onClick();
  byTestId(tree, 'drawer-theme')[0].props.onClick();
  byTestId(tree, 'drawer-home')[0].props.onClick();
  byTestId(tree, 'drawer-close')[0].props.onClick();
  assert.deepEqual(calls, ['tools', 'privacy', 'tabs', 'bookmarks', 'history', 'downloads', 'proxy', 'credentials', 'scripts', 'privacy', 'settings', 'bookmark', 'theme', 'home', 'close'], '本页隐私与全局隐私都进入隐私面板');

  tree = render({ privateMode: true, filterPaused: true });
  assert.equal(byTestId(tree, 'drawer-safety').length, 1, '无痕模式安全入口置顶');
  assert.equal(byTestId(tree, 'drawer-bookmark').length, 0, '无痕页不能收藏');
  assert.match(textOf(byTestId(tree, 'drawer-privacy')[0]), /本页已暂停拦截/);
  assert.match(textOf(findBy(tree, node => hasClass(node, 'brand'))[0]), /无痕/);
  const safety = byTestId(tree, 'drawer-safety')[0];
  assert.equal(safety.props.className.includes('drawer-safety'), true);
  safety.props.onClick();
  assert.equal(calls[calls.length - 1], 'privacy');

  tree = render({ home: true, documentOpen: false });
  assert.equal(byTestId(tree, 'drawer-tools').length, 0, '起始页没有当前页面组');
  assert.equal(byTestId(tree, 'drawer-privacy').length, 0);
  assert.equal(byTestId(tree, 'drawer-settings').length, 1, '起始页仍可进入设置');
});

test('PanelHeader: Android uses a back button + title; desktop keeps eyebrow + close', () => {
  const host = createHost();
  const { PanelHeader } = loadModule(src('AndroidShell.tsx'), host);
  const calls = [];
  let tree = PanelHeader({ title: '偏好设置', android: true, onClose: () => calls.push('back') });
  assert.equal(byTestId(tree, 'panel-header').length, 1);
  const back = byTestId(tree, 'panel-back')[0];
  assert.equal(back.props.label, '返回');
  assert.equal(back.props.className, 'panel-back');
  assert.equal(textOf(findBy(tree, node => node.type === 'h1')[0]), '偏好设置.');
  assert.equal(findBy(tree, node => hasClass(node, 'eyebrow')).length, 0, 'Android 页头不显示装饰 eyebrow');
  assert.equal(findBy(tree, node => node.props?.label === '返回浏览').length, 0);
  back.props.onClick();
  assert.deepEqual(calls, ['back']);

  tree = PanelHeader({ title: '偏好设置', android: false, onClose: () => {} });
  assert.equal(findBy(tree, node => hasClass(node, 'eyebrow')).length, 1);
  assert.equal(findBy(tree, node => node.props?.label === '返回浏览').length, 1);
  assert.equal(byTestId(tree, 'panel-back').length, 0);
});

test('Android shell stylesheet: 48dp targets, safe-area dock and zero raw colors', () => {
  const css = fs.readFileSync(src('android-shell.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  assert.deepEqual(css.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)|hsla?\([^)]*\)/g) || [], [], 'android-shell.css 只用 tokens.css 变量');
  for (const needle of [
    'min-height: var(--touch-android)',
    'min-height: var(--row-min-android)',
    'min-width: var(--touch-android)',
    '.android-drawer-panel .drawer-row',
    '.android-drawer-panel .section-label',
    '.tabs-trigger .tabs-count',
    'env(safe-area-inset-bottom, 0px)',
    '.panel-header-android',
    'position: sticky',
    'min-width: 900px',
    'max-width: 600px',
    '.app.platform-android.android-wide > .sidebar',
  ]) assert.ok(css.includes(needle), `android-shell.css 缺少 ${needle}`);
  assert.equal((css.match(/\{/g) || []).length, (css.match(/\}/g) || []).length, '花括号必须配平');
});
