const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const Fragment = Symbol('Fragment');
const jsx = (type, props, key) => ({ type, props: props || {}, key });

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
    useCallback(fn) { cursor++; return fn; },
    useId() { return 'r' + cursor++; },
  };
  return { cells, react, begin() { cursor = 0; } };
}

const caches = new WeakMap();
const stubs = {
  'qrcode.react': { QRCodeSVG: () => null },
  './bridge': { bridge: { invoke: async () => undefined, onEvent: () => () => {} }, isPreview: false },
};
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
    if (name === './bridge') return { bridge: { invoke: (...args) => host.bridgeInvoke ? host.bridgeInvoke(...args) : Promise.resolve(undefined), onEvent: () => () => {} }, isPreview: false };
    if (name in stubs) return stubs[name];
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
const flush = async () => { for (let i = 0; i < 8; i++) await new Promise(resolve => setImmediate(resolve)); };

// 测试宿主不递归渲染自定义组件；只展开无钩子的共享件（EmptyState），保持旧断言可用。
const expandState = node => node && typeof node === 'object' && !Array.isArray(node)
  && typeof node.type === 'function' && node.type.name === 'EmptyState' ? node.type(node.props || {}) : node;
function walk(node, visit) {
  node = expandState(node);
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
  node = expandState(node);
  if (node == null || typeof node === 'boolean') return '';
  if (typeof node !== 'object') return String(node);
  if (Array.isArray(node)) return node.map(textOf).join('');
  return textOf(node.props?.children);
};
const byTestId = (tree, id) => findBy(tree, node => node.props?.['data-testid'] === id);
const hasClass = (node, name) => typeof node.props?.className === 'string' && node.props.className.split(/\s+/).includes(name);
const byClass = (tree, name) => findBy(tree, node => hasClass(node, name));
const byText = (tree, text) => findBy(tree, node => node.type === 'button' && textOf(node).trim() === text);

function days() {
  const now = new Date();
  const today = now.getTime();
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1, 15, 0).getTime();
  const older = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 5, 9, 0).getTime();
  return { now, today, yesterday, older };
}

function historyState(rows) {
  return {
    platform: 'windows', activeId: 't1', historyRevision: 7, bookmarkRevision: 3, searchQueryRevision: 0,
    tabs: [{id:'t1',url:'mica://newtab',documentRevision:0}], history: rows, bookmarks: [], searchQueries: [], settings: {},
  };
}

test('historyGroup: today, yesterday and older buckets; dayLabel keeps exact dates', () => {
  const host = createHost();
  const library = loadModule(src('library.ts'), host);
  const now = new Date(2026, 11, 25, 12, 0, 0);
  assert.equal(library.historyGroup(new Date(2026, 11, 25, 8, 0).getTime(), now), '今天');
  assert.equal(library.historyGroup(new Date(2026, 11, 24, 23, 59).getTime(), now), '昨天');
  assert.equal(library.historyGroup(new Date(2026, 11, 20, 10, 0).getTime(), now), '更早');
  assert.equal(library.historyGroup(0, now), '日期未知');
  assert.equal(library.dayLabel(new Date(2026, 11, 20, 10, 0).getTime(), now), '2026 年 12 月 20 日');
});

test('LibraryPanel history: third watch tab only with rows, 今天/昨天/更早 groups, row menu and selection toolbar', async () => {
  const host = createHost();
  const LibraryPanel = loadModule(src('LibraryPanel.tsx'), host).default;
  const { today, yesterday, older } = days();
  const state = historyState([
    { url: 'https://www.example.org/today', title: '今天的讲义', time: today, visits: 3 },
    { url: 'https://docs.example.com/guide', title: '昨天的文档', time: yesterday, visits: 1 },
    { url: 'https://old.example.net/a', title: '更早的文章', time: older, visits: 1 },
  ]);
  const nav = [];
  const invoked = [];
  const invoke = async (action, payload) => { invoked.push([action, payload]); return {}; };
  const base = { kind: 'history', state, readOnly: false, navigate: url => nav.push(url), invoke };
  const render = extra => { host.begin(); return LibraryPanel({ ...base, ...extra }); };

  let tree = render();
  assert.equal(byTestId(tree, 'history-tab-visits').length, 1);
  assert.equal(byTestId(tree, 'history-tab-queries').length, 1);
  assert.equal(byTestId(tree, 'history-tab-watch').length, 0, '零条续播时不显示第三分段');
  assert.deepEqual(byClass(tree, 'library-day').map(textOf), ['今天', '昨天', '更早'], '历史按 今天／昨天／更早 分组');
  const rows = byClass(tree, 'collection-item');
  assert.equal(rows.length, 3);
  assert.match(textOf(rows[0]), /今天的讲义.*example\.org · \d{2}:\d{2}/, '行内容为标题 + 域名与时间');
  assert.match(textOf(rows[1]), /docs\.example\.com/);
  assert.equal(byTestId(tree, 'history-menu').length, 3, '每行常驻 ⋯ 菜单');
  assert.equal(byTestId(tree, 'library-empty').length, 0);

  // 有续播记录时出现第三分段，点击后只渲染继续观看节点。
  const watch = { count: 2, enabled: true, node: { type: 'div', props: { 'data-testid': 'watch-stub' } } };
  tree = render({ watch });
  assert.equal(byTestId(tree, 'history-tab-watch').length, 1);
  assert.match(textOf(byTestId(tree, 'history-tab-watch')[0]), /继续观看.*2/);
  byTestId(tree, 'history-tab-watch')[0].props.onClick();
  tree = render({ watch });
  assert.equal(byTestId(tree, 'history-watch-tab').length, 1);
  assert.equal(byTestId(tree, 'watch-stub').length, 1);
  assert.equal(byTestId(tree, 'history-tab-watch')[0].props['aria-selected'], true);
  assert.equal(byTestId(tree, 'library-query').length, 0, '继续观看页不显示搜索与筛选');
  byTestId(tree, 'history-tab-visits')[0].props.onClick();
  tree = render({ watch });
  assert.equal(byTestId(tree, 'collection-item').length, 0);
  assert.equal(byClass(tree, 'collection-item').length, 3);

  // 零条续播但正在查看：保留分段直到离开；关闭偏好后回落访问记录。
  let controlled = render({ watch: { count: 0, enabled: false, node: watch.node }, historyTab: 'watch', onHistoryTab() {} });
  assert.equal(byTestId(controlled, 'history-tab-watch').length, 0, '关闭继续观看且零条时隐藏分段');
  assert.equal(byTestId(controlled, 'library-query').length, 1, '回落到访问记录');
  controlled = render({ watch: { count: 0, enabled: true, node: watch.node }, historyTab: 'watch', onHistoryTab() {} });
  assert.equal(byTestId(controlled, 'history-tab-watch').length, 1);
  assert.equal(byTestId(controlled, 'history-watch-tab').length, 1);

  // 行内 ⋯ 菜单：打开 → 导航；删除 → 确认框 → removeHistory。
  tree = render();
  byTestId(tree, 'history-menu')[0].props.onClick();
  tree = render();
  assert.equal(byClass(tree, 'row-menu').length, 1);
  assert.deepEqual(findBy(byClass(tree, 'row-menu')[0], node => node.props?.role === 'menuitem').map(node => textOf(node).trim()), ['打开', '删除此记录']);
  byTestId(tree, 'history-row-open')[0].props.onClick();
  assert.deepEqual(nav, ['https://www.example.org/today']);
  tree = render();
  assert.equal(byClass(tree, 'row-menu').length, 0, '选择后关闭菜单');
  byTestId(tree, 'history-menu')[0].props.onClick();
  tree = render();
  byTestId(tree, 'history-row-remove')[0].props.onClick();
  tree = render();
  assert.match(textOf(byClass(tree, 'library-prompt')[0]), /删除所选的 1 条历史记录/);
  await byTestId(tree, 'library-confirm')[0].props.onClick();
  await flush();
  const removed = invoked.filter(([action]) => action === 'removeHistory');
  assert.equal(removed.length, 1);
  assert.deepEqual(removed[0][1].indices, [0], '菜单删除只针对该行索引');

  // 选择态工具栏：全选本页 → 已选 n → 删除所选 → 确认。
  const selHost = createHost();
  const Panel2 = loadModule(src('LibraryPanel.tsx'), selHost).default;
  const invoked2 = [];
  const render2 = () => { selHost.begin(); return Panel2({ ...base, invoke: async (action, payload) => { invoked2.push([action, payload]); return {}; } }); };
  tree = render2();
  byTestId(tree, 'history-select')[0].props.onClick();
  tree = render2();
  assert.equal(byClass(tree, 'library-check').filter(node => node.props?.children?.props?.checked).length, 3);
  assert.match(textOf(byClass(tree, 'library-summary')[0]), /已选 3 \/ 3/);
  assert.equal(textOf(byTestId(tree, 'history-select')[0]), '取消全选');
  byTestId(tree, 'history-remove')[0].props.onClick();
  tree = render2();
  assert.match(textOf(byClass(tree, 'library-prompt')[0]), /删除所选的 3 条历史记录/);
  await byTestId(tree, 'library-confirm')[0].props.onClick();
  await flush();
  assert.deepEqual(invoked2.find(([action]) => action === 'removeHistory')[1].indices, [0, 1, 2]);

  // 空库与无匹配是两种空态：只有后者给「重置筛选」。
  const emptyHost = createHost();
  const EmptyPanel = loadModule(src('LibraryPanel.tsx'), emptyHost).default;
  let et = (emptyHost.begin(), EmptyPanel({ ...base, state: historyState([]) }));
  assert.match(textOf(byTestId(et, 'library-empty')[0]), /还没有浏览足迹/);
  assert.equal(byText(et, '重置筛选').length, 0, '空库不提示重置筛选');
  et = (emptyHost.begin(), EmptyPanel({ ...base }));
  byTestId(et, 'library-query')[0].props.onChange({ target: { value: '不存在的关键词' } });
  et = (emptyHost.begin(), EmptyPanel({ ...base }));
  assert.match(textOf(byTestId(et, 'library-empty')[0]), /没有匹配的结果/);
  assert.equal(byText(et, '重置筛选').length, 1);
  byText(et, '重置筛选')[0].props.onClick();
  et = (emptyHost.begin(), EmptyPanel({ ...base }));
  assert.equal(byTestId(et, 'library-query')[0].props.value, '');
  assert.equal(byClass(et, 'collection-item').length, 3);
});

test('LibraryPanel bookmarks: folder groups, row menu (open/edit/move/remove), new folder and empty actions', async () => {
  const host = createHost();
  const LibraryPanel = loadModule(src('LibraryPanel.tsx'), host).default;
  const { today, yesterday, older } = days();
  const bookmarks = [
    { title: '工作台', url: 'https://work.example.com/', time: today, folder: '工作' },
    { title: '阅读清单', url: 'https://read.example.org/a', time: yesterday, folder: '阅读' },
    { title: '未分类页', url: 'https://misc.example.net/', time: older },
    { title: '另一条工作', url: 'https://work.example.com/2', time: older - 1000, folder: '工作' },
  ];
  const state = { ...historyState([]), bookmarks, platform: 'windows' };
  const nav = [];
  const invoked = [];
  const invoke = async (action, payload) => { invoked.push([action, payload]); return action === 'moveBookmarks' ? bookmarks.length : action === 'removeBookmark' ? true : null; };
  host.bridgeInvoke = invoke;
  const base = { kind: 'bookmarks', state, readOnly: false, navigate: url => nav.push(url), invoke };
  const render = extra => { host.begin(); return LibraryPanel({ ...base, ...extra }); };

  let tree = render();
  assert.equal(byTestId(tree, 'library-new-folder').length, 1);
  assert.match(textOf(byTestId(tree, 'library-pick')[0]), /导入书签/);
  assert.match(textOf(byTestId(tree, 'library-export')[0]), /导出全部/);
  assert.equal(byTestId(tree, 'library-chrome').length, 1, 'Windows 显示本机浏览器导入');
  assert.equal(byTestId(tree, 'folder-groups').length, 1, '有文件夹时先给文件夹分组');
  assert.equal(byTestId(tree, 'folder-groups-toggle')[0].props['aria-expanded'], true);
  const groups = byTestId(tree, 'folder-group');
  assert.equal(groups.length, 2);
  assert.match(textOf(groups[0]), /工作.*2 条/);
  assert.match(textOf(byTestId(tree, 'folder-group-uncategorized')[0]), /未分类.*1 条/);
  assert.match(textOf(byTestId(tree, 'library-list-title')[0]), /全部收藏.*4 条/);
  byTestId(tree, 'folder-groups-toggle')[0].props.onClick();
  tree = render();
  assert.equal(byTestId(tree, 'folder-groups-toggle')[0].props['aria-expanded'], false);
  assert.equal(byTestId(tree, 'folder-group').length, 0, '文件夹分组可折叠');
  byTestId(tree, 'folder-groups-toggle')[0].props.onClick();
  tree = render();
  byTestId(tree, 'folder-group')[1].props.onClick();
  tree = render();
  assert.match(textOf(byTestId(tree, 'library-list-title')[0]), /阅读.*1 条/);
  assert.equal(byClass(tree, 'collection-item').length, 1);
  assert.equal(byTestId(tree, 'folder-groups').length, 0, '进入某个文件夹后不再重复显示分组');
  findBy(byClass(tree, 'folder-chips')[0], node => node.type === 'button' && textOf(node) === '全部')[0].props.onClick();
  tree = render();
  assert.equal(byClass(tree, 'collection-item').length, 4, '回到全部收藏');

  // 行内 ⋯ 菜单 → 编辑收藏：沿用 .library-edit 表单与 maxlength。
  tree = render();
  byTestId(tree, 'bookmark-menu')[0].props.onClick();
  tree = render();
  const items = findBy(byClass(tree, 'row-menu')[0], node => node.props?.role === 'menuitem');
  assert.deepEqual(items.map(node => textOf(node).trim()), ['打开', '编辑收藏', '移动到…', '移除收藏']);
  assert.equal(byTestId(tree, 'bookmark-row-edit')[0].props['aria-label'], '编辑收藏');
  byTestId(tree, 'bookmark-row-edit')[0].props.onClick();
  tree = render();
  const form = byClass(tree, 'library-edit')[0];
  const title = findBy(form, node => node.type === 'input' && node.props.maxLength === 160)[0];
  const folder = findBy(form, node => node.type === 'input' && node.props.maxLength === 40)[0];
  title.props.onChange({ target: { value: '工作台 2.0' } });
  tree = render();
  findBy(byClass(tree, 'library-edit')[0], node => node.type === 'input' && node.props.maxLength === 40)[0].props.onChange({ target: { value: '归档' } });
  tree = render();
  await byClass(tree, 'library-edit')[0].props.onSubmit({ preventDefault() {} });
  await flush();
  const edited = invoked.find(([action]) => action === 'editBookmark')[1];
  assert.equal(edited.title, '工作台 2.0');
  assert.equal(edited.folder, '归档');
  assert.equal(edited.revision, 3);

  // 移动到… → 单条 moveBookmarks。
  tree = render();
  byTestId(tree, 'bookmark-menu')[0].props.onClick();
  tree = render();
  byTestId(tree, 'bookmark-row-move')[0].props.onClick();
  tree = render();
  assert.equal(byTestId(tree, 'bookmark-move-form').length, 1);
  const moveInput = findBy(byTestId(tree, 'bookmark-move-form')[0], node => node.type === 'input')[0];
  assert.equal(moveInput.props.value, '工作');
  moveInput.props.onChange({ target: { value: '项目' } });
  tree = render();
  await byTestId(tree, 'bookmark-move-form')[0].props.onSubmit({ preventDefault() {} });
  await flush();
  const moved = invoked.find(([action]) => action === 'moveBookmarks')[1];
  assert.deepEqual(moved.urls, ['https://work.example.com/']);
  assert.equal(moved.folder, '项目');

  // 移除收藏 → 确认框。
  tree = render();
  byTestId(tree, 'bookmark-menu')[0].props.onClick();
  tree = render();
  byTestId(tree, 'bookmark-row-remove')[0].props.onClick();
  tree = render();
  assert.match(textOf(byClass(tree, 'library-prompt')[0]), /移除收藏「工作台」/);
  await byTestId(tree, 'library-confirm')[0].props.onClick();
  await flush();
  assert.equal(invoked.find(([action]) => action === 'removeBookmark')[1].url, 'https://work.example.com/');

  // 新建文件夹：命名后成为批量移动目标，不伪造空文件夹。
  tree = render();
  byTestId(tree, 'library-new-folder')[0].props.onClick();
  tree = render();
  const nameInput = findBy(byTestId(tree, 'library-new-folder-form')[0], node => node.type === 'input')[0];
  nameInput.props.onChange({ target: { value: '  ' } });
  tree = render();
  assert.equal(byText(tree, '创建')[0].props.disabled, true, '空白名称不能创建');
  findBy(byTestId(tree, 'library-new-folder-form')[0], node => node.type === 'input')[0].props.onChange({ target: { value: '项目' } });
  tree = render();
  await byTestId(tree, 'library-new-folder-form')[0].props.onSubmit({ preventDefault() {} });
  tree = render();
  assert.match(textOf(byClass(tree, 'library-message')[0]), /新文件夹「项目」已就绪/);
  byClass(tree, 'library-check')[0].props.children.props.onChange({ target: { checked: true } });
  tree = render();
  assert.equal(findBy(byClass(tree, 'library-move')[0], node => node.type === 'input')[0].props.value, '项目');

  // 空态：导入书签 + 收藏当前页两个动作；Android 不出现本机 Chrome 导入。
  const emptyHost = createHost();
  const EmptyPanel = loadModule(src('LibraryPanel.tsx'), emptyHost).default;
  let emptyState = { ...historyState([]), bookmarks: [], platform: 'android' };
  let et = (emptyHost.begin(), EmptyPanel({ ...base, state: emptyState, canBookmarkCurrent: false, onBookmarkCurrent() {} }));
  assert.match(textOf(byTestId(et, 'library-empty')[0]), /还没有收藏/);
  assert.equal(byTestId(et, 'library-chrome').length, 0, 'Android 不出现本机 Chrome 导入');
  assert.equal(byTestId(et, 'bookmark-current')[0].props.disabled, true, '没有可收藏的普通网页时禁用');
  const emptyActions = byClass(et, 'library-empty-actions')[0];
  assert.deepEqual(findBy(emptyActions, node => node.type === 'button').map(node => textOf(node).trim()), ['导入书签', '收藏当前页']);
  const current = [];
  et = (emptyHost.begin(), EmptyPanel({ ...base, state: emptyState, canBookmarkCurrent: true, onBookmarkCurrent: () => current.push('bookmark') }));
  assert.equal(byTestId(et, 'bookmark-current')[0].props.disabled, false);
  byTestId(et, 'bookmark-current')[0].props.onClick();
  assert.deepEqual(current, ['bookmark']);
  const emptyInvoked = [];
  emptyHost.bridgeInvoke = async (action, payload) => { emptyInvoked.push([action, payload]); return null; };
  et = (emptyHost.begin(), EmptyPanel({ ...base, state: emptyState, invoke: async (action, payload) => { emptyInvoked.push([action, payload]); return null; } }));
  await findBy(byClass(et, 'library-empty-actions')[0], node => node.type === 'button')[0].props.onClick();
  await flush();
  assert.equal(emptyInvoked[0][0], 'pickBookmarkFile');
});

test('PrivacyPanel: site card first, then global rules, then private browsing', async () => {
  const host = createHost();
  const PrivacyPanel = loadModule(src('PrivacyPanel.tsx'), host).default;
  const state = {
    platform: 'windows', activeId: 'a', privateAvailable: true, settings: { webDebugging: false },
    tabs: [{ id: 'a', title: 'Example', url: 'https://news.example.com/x', blockedCount: 4, isPrivate: false }],
    adBlock: { enabled: true, custom: ['ads.example.com'], allow: [], builtIn: 12 },
  };
  const invoked = [];
  const props = {
    state, host: 'news.example.com', openPrivate: async () => {},
    invoke: async (action, payload) => {
      invoked.push([action, payload]);
      if (action === 'setAdBlock') return payload;
      if (action === 'reload') return true;
      return undefined;
    },
    back: () => invoked.push(['back']),
  };
  const render = overrides => { host.begin(); return PrivacyPanel({ ...props, ...overrides }); };

  let tree = render();
  assert.deepEqual(byClass(tree, 'privacy-card').map(node => node.props['data-testid']), ['privacy-site-card', 'privacy-global-card', 'privacy-private-card'], '仅此站点 → 全局规则 → 无痕浏览');
  const site = byTestId(tree, 'privacy-site-card')[0];
  assert.match(textOf(site), /仅此站点.*本页拦截 4 次/);
  assert.match(textOf(site), /news\.example\.com.*此网站正在使用过滤规则/);
  assert.match(textOf(site), /只影响这个域名；其他网站仍按下方全局规则过滤/);
  assert.equal(byTestId(site, 'allow-site').length, 1);
  assert.equal(textOf(byTestId(tree, 'allow-site')[0]), '加入白名单');
  const global = byTestId(tree, 'privacy-global-card')[0];
  assert.match(textOf(global), /全局规则.*内置 12 条域名规则/);
  assert.equal(findBy(global, node => node.type === 'textarea').length, 2);
  assert.equal(findBy(global, node => node.type === 'textarea')[0].props.value, 'ads.example.com');
  assert.match(textOf(byTestId(tree, 'privacy-private-card')[0]), /无痕浏览.*新建无痕页/);

  byTestId(tree, 'allow-site')[0].props.onClick();
  await flush();
  const saved = invoked.find(([action]) => action === 'setAdBlock')[1];
  assert.deepEqual(saved.allow, ['news.example.com'], '加入白名单只追加当前主机');
  tree = render({ state: { ...state, adBlock: { ...state.adBlock, allow: ['news.example.com'] } } });
  assert.equal(textOf(byTestId(tree, 'allow-site')[0]), '恢复拦截');

  // 无站点（起始页）与无痕标签
  tree = render({ host: '', state: { ...state, activeId: 'b', tabs: [...state.tabs, { id: 'b', title: '新标签页', url: 'mica://newtab', isPrivate: false }] } });
  assert.equal(byTestId(tree, 'allow-site').length, 0);
  assert.match(textOf(byTestId(tree, 'privacy-site-card')[0]), /打开一个网页后/);

  const privateState = { ...state, tabs: [{ id: 'a', title: 'Example', url: 'https://news.example.com/x', blockedCount: 0, isPrivate: true }] };
  tree = render({ state: privateState });
  assert.equal(textOf(byTestId(tree, 'allow-site')[0]), '临时放行');
  assert.match(textOf(byTestId(tree, 'privacy-global-card')[0]), /无痕页不保存规则/);
});

test('PageTools: three titled groups with danger zone separated and private pages keep only reading/share notes', () => {
  const host = createHost();
  const { PageTools } = loadModule(src('PageTools.tsx'), host);
  const tab = { id: 'a', title: 'Example', url: 'https://example.com/page', zoom: 100, documentRevision: 1 };
  const state = {
    platform: 'windows', activeId: 'a', siteClearAvailable: true, settings: { theme: 'light' },
    tabs: [tab], adBlock: { enabled: true, custom: [], allow: [], builtIn: 1 },
  };
  const props = { state, tab, invoke: async () => ({}), openFind() {}, back() {}, clearIcon() {} };
  const render = overrides => { host.begin(); return PageTools({ ...props, ...overrides }); };

  let tree = render();
  const groups = byClass(tree, 'tool-group');
  assert.equal(groups.length, 3);
  assert.deepEqual(byClass(tree, 'tool-group-title').map(node => textOf(node)), ['查找与阅读', '分享与保存', '站点'], '三组各有标题');
  for (const group of groups) assert.ok(hasClass(group.props.children[0], 'tool-group-title'), '每组标题位于组首');
  const read = byTestId(tree, 'tool-group-read')[0];
  assert.equal(byTestId(read, 'open-find').length, 1);
  assert.equal(byTestId(read, 'zoom-in').length, 1);
  assert.equal(findBy(read, node => typeof node.type === 'function' && node.type.name === 'ReadingTools').length, 1, '阅读工具归入查找与阅读组');
  const share = byTestId(tree, 'tool-group-share')[0];
  for (const id of ['copy-link', 'search-selection', 'toggle-qr', 'save-png', 'save-viewport', 'copy-viewport', 'save-pdf', 'export-tools']) {
    assert.equal(byTestId(share, id).length, 1, `分享与保存组缺少 ${id}`);
  }
  const site = byTestId(tree, 'tool-group-site')[0];
  assert.equal(byTestId(site, 'toggle-desktop').length, 0, '桌面端不显示请求桌面网站');
  assert.equal(findBy(site, node => typeof node.type === 'function' && node.type.name === 'SiteControls').length, 1, '站点权限与数据归入站点组');

  // 阅读工具与站点权限单独渲染：阅读模式／全屏与危险区分隔。
  const rtHost = createHost();
  const { ReadingTools, SiteControls } = loadModule(src('Reading.tsx'), rtHost);
  let rt = (rtHost.begin(), ReadingTools({ state, tab, busy: false, change: async () => {}, message: '' }));
  assert.equal(byTestId(rt, 'open-reader').length, 1);
  assert.equal(byTestId(rt, 'enter-immersive').length, 0);
  rt = (rtHost.begin(), ReadingTools({ state: { ...state, platform: 'android' }, tab, busy: false, change: async () => {}, message: '' }));
  assert.equal(byTestId(rt, 'enter-immersive').length, 1);
  const sc = (rtHost.begin(), SiteControls({ state, tab, busy: false, change: async () => {}, message: '' }));
  assert.equal(byTestId(sc, 'site-controls').length, 1);
  assert.equal(byTestId(sc, 'site-danger').length, 1, '清理站点数据是独立危险区');
  assert.equal(byTestId(sc, 'clear-site').length, 1);

  // Android：站点组出现桌面网站开关，分享组出现系统分享，不显示复制截图。
  const androidTab = { ...tab, desktopMode: false };
  tree = render({ state: { ...state, platform: 'android' }, tab: androidTab });
  const androidSite = byTestId(tree, 'tool-group-site')[0];
  assert.equal(byTestId(androidSite, 'toggle-desktop').length, 1);
  assert.match(textOf(byTestId(androidSite, 'toggle-desktop')[0]), /请求桌面网站/);
  assert.equal(byTestId(byTestId(tree, 'tool-group-share')[0], 'share-link').length, 1);
  assert.equal(byTestId(tree, 'copy-viewport').length, 0);

  // 无痕页：只保留查找／缩放与无痕说明，不渲染站点组、分享链接或保存工具。
  const privateTab = { ...tab, isPrivate: true };
  tree = render({ tab: privateTab });
  assert.equal(byTestId(tree, 'tool-group-site').length, 0);
  assert.equal(findBy(tree, node => typeof node.type === 'function' && node.type.name === 'ReadingTools').length, 0);
  assert.equal(byTestId(tree, 'toggle-qr').length, 0);
  assert.equal(byTestId(tree, 'export-tools').length, 0);
  assert.equal(byTestId(tree, 'open-find').length, 1);
  assert.match(textOf(byTestId(tree, 'tool-group-share')[0]), /无痕浏览.*此处不提供链接复制、分享或二维码/);
});

test('UserScriptsPanel: import card stays first without scripts; with scripts the list leads and import folds behind it', () => {
  const host = createHost();
  const UserScriptsPanel = loadModule(src('UserScriptsPanel.tsx'), host).default;
  const script = {
    id: 's1', name: '示例脚本', version: '1.0', description: '演示', matches: ['https://example.com/*'],
    excludeMatches: [], requires: [], grants: [], runAt: 'document-end', enabled: false,
  };
  const render = scripts => { host.begin(); return UserScriptsPanel({ scripts, platform: 'windows', notify() {} }); };
  const childIndex = (tree, predicate) => {
    const list = Array.isArray(tree.props.children) ? tree.props.children : [tree.props.children];
    return list.findIndex(child => findBy(child, predicate).length > 0 || (child && predicate(child)));
  };

  let tree = render([]);
  assert.equal(byTestId(tree, 'scripts-panel').length, 1);
  assert.equal(byTestId(tree, 'script-import-secondary').length, 0, '没有脚本时不出现折叠入口');
  assert.equal(byClass(tree, 'script-import-card')[0].props.children[0].props.className, 'card-heading', '无脚本时导入卡保留标题区');
  const importIndex = childIndex(tree, node => node.props?.['data-testid'] === 'script-source');
  const listIndex = childIndex(tree, node => hasClass(node, 'scripts-list-heading'));
  assert.ok(importIndex >= 0 && listIndex > importIndex, '无脚本时导入卡在列表标题之前');
  assert.equal(byTestId(tree, 'script-import').length, 1);
  assert.match(textOf(byClass(tree, 'scripts-empty')[0]), /从一个小小的改动开始/);

  tree = render([script]);
  assert.equal(byTestId(tree, 'script-card').length, 1);
  const secondary = byTestId(tree, 'script-import-secondary')[0];
  assert.equal(secondary.type, 'details');
  const secondaryIndex = childIndex(tree, node => node.props?.['data-testid'] === 'script-import-secondary');
  const listBlockIndex = childIndex(tree, node => hasClass(node, 'script-list'));
  assert.ok(listBlockIndex >= 0 && secondaryIndex > listBlockIndex, '已有脚本时列表在前，导入折叠在后');
  assert.equal(byTestId(secondary, 'script-source').length, 1, '折叠区内仍是完整导入卡');
  assert.equal(byTestId(secondary, 'script-preview').length, 1);
  const summary = findBy(secondary, node => node.type === 'summary')[0];
  assert.equal(textOf(summary), '导入用户脚本查看源码、预览范围后再安装');
  assert.ok(hasClass(summary.props.children[1], 'muted'), '提示文案用 muted 样式跟随标题');
  assert.equal(byClass(secondary, 'card-heading').length, 0, '折叠入口展开后不重复「导入用户脚本」标题区');
});

test('panels stylesheet: tokens only and B4 structures present', () => {
  const css = fs.readFileSync(src('panels.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  assert.deepEqual(css.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)|hsla?\([^)]*\)/g) || [], [], 'panels.css 只用 tokens.css 变量');
  for (const needle of [
    '.library-watch-tab', '.library-new-folder', '.folder-chips', '.library-list-title', '.folder-groups',
    '.folder-groups-toggle', '.folder-group-row', '.collection-more', '.row-menu', '.downloads-empty',
    '.download-group-title', '.download-advanced', '.proxy-node-bar', '.proxy-add', '.privacy-site-row',
    '.tool-group', '.tool-group-title', '.tool-danger', '.script-import-secondary', 'var(--touch-android)',
    '.script-import-secondary > summary::after', '.download-advanced[open] > summary::after', 'summary::-webkit-details-marker',
  ]) assert.ok(css.includes(needle), `panels.css 缺少 ${needle}`);
  assert.equal((css.match(/\{/g) || []).length, (css.match(/\}/g) || []).length, '花括号必须配平');
});
