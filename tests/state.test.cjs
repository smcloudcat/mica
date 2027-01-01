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
  let effects = [];
  let cleanups = [];
  const react = {
    Fragment,
    useState(initial) {
      const i = cursor++;
      if (!(i in cells)) cells[i] = typeof initial === 'function' ? initial() : initial;
      return [cells[i], value => { cells[i] = typeof value === 'function' ? value(cells[i]) : value; }];
    },
    useRef(value) { const i = cursor++; return cells[i] || (cells[i] = { current: value }); },
    useMemo(fn) { cursor++; return fn(); },
    useEffect(fn, deps) {
      const i = cursor++;
      const prev = cells[i];
      const changed = !prev || !deps || deps.some((d, k) => d !== prev.deps[k]);
      if (changed) {
        effects.push(() => {
          if (typeof cells[i]?.cleanup === 'function') cells[i].cleanup();
          const cleanup = fn();
          cells[i] = { deps, cleanup: typeof cleanup === 'function' ? cleanup : undefined };
        });
      }
    },
  };
  return {
    react,
    begin() { cursor = 0; effects = []; },
    flushEffects() { const run = effects; effects = []; run.forEach(fn => fn()); },
    dispose() { cells.forEach(cell => { if (typeof cell?.cleanup === 'function') cell.cleanup(); }); cleanups = []; },
  };
}

function loadState(host) {
  const file = path.join(__dirname, '../src/ui/State.tsx');
  const source = fs.readFileSync(file, 'utf8');
  const js = ts.transpileModule(source, {
    fileName: 'State.tsx',
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX },
  }).outputText;
  const exports = {};
  const req = name => {
    if (name === 'react') return host.react;
    if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment };
    if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (name.endsWith('.css')) return {};
    if (name === './Button') return { Button: props => jsx('button', props) };
    throw new Error('unexpected require: ' + name);
  };
  new Function('exports', 'require', js)(exports, req);
  return exports;
}

// 测试宿主内只展开无钩子的 Button 桩；其余状态件由用例直接调用。
const expand = node => node && typeof node === 'object' && !Array.isArray(node) && typeof node.type === 'function'
  ? expand(node.type(node.props || {})) : node;
function walk(node, visit) {
  node = expand(node);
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
  node = expand(node);
  if (node == null || typeof node === 'boolean') return '';
  if (typeof node !== 'object') return String(node);
  if (Array.isArray(node)) return node.map(textOf).join('');
  return textOf(node.props?.children);
};
const byClass = (tree, name) => findBy(tree, node => typeof node.props?.className === 'string' && node.props.className.split(/\s+/).includes(name));
const byTestId = (tree, id) => findBy(tree, node => node.props?.['data-testid'] === id);

test('classifyConnectionCause separates network, DNS and proxy causes', () => {
  const { classifyConnectionCause } = loadState(createHost());
  assert.equal(classifyConnectionCause('网络连接已断开。', { online: false }), 'network');
  assert.equal(classifyConnectionCause('无法解析此网站地址，请检查网络或代理设置。'), 'dns');
  assert.equal(classifyConnectionCause('无法解析此网站，请检查地址或代理设置'), 'dns');
  assert.equal(classifyConnectionCause('网络连接已断开。'), 'network');
  assert.equal(classifyConnectionCause('无法连接网站，请检查网络或代理'), 'network');
  assert.equal(classifyConnectionCause('与网站的连接中断，请稍后重试。'), 'network');
  assert.equal(classifyConnectionCause('ERR_CONNECTION_REFUSED'), 'network');
  // 代理开启时，连接失败优先归为代理（订阅不可用），避免让用户误以为是本机断网
  assert.equal(classifyConnectionCause('无法解析此网站地址，请检查网络或代理设置。', { proxyEnabled: true }), 'proxy');
  assert.equal(classifyConnectionCause('无法启用 WebRTC 直连保护，已停止加载网页', { proxyEnabled: true }), null);
  // 非连接类失败不强行归因
  assert.equal(classifyConnectionCause('网页渲染进程异常，请重新载入。'), null);
  assert.equal(classifyConnectionCause(''), null);
});

test('EmptyState renders icon, reason, next step and compact option', () => {
  const { EmptyState } = loadState(createHost());
  const clicked = [];
  const tree = EmptyState({
    title: '还没有收藏',
    description: '从其他浏览器导入书签。',
    action: jsx('button', { className: 'primary', onClick: () => clicked.push('import'), children: '导入书签' }),
    secondaryAction: jsx('button', { className: 'subtle', children: '收藏当前页' }),
    testId: 'demo-empty',
  });
  assert.ok(textOf(byTestId(tree, 'demo-empty')[0]).includes('还没有收藏'));
  assert.ok(textOf(byTestId(tree, 'demo-empty')[0]).includes('还没有收藏'));
  assert.ok(textOf(tree).includes('从其他浏览器导入书签。'));
  const actions = byClass(tree, 'ui-state-actions')[0];
  const buttons = findBy(actions, node => node.type === 'button');
  assert.deepEqual(buttons.map(b => textOf(b)), ['导入书签', '收藏当前页']);
  buttons[0].props.onClick();
  assert.deepEqual(clicked, ['import']);
  const compact = EmptyState({ title: '无结果', compact: true });
  assert.ok(byClass(compact, 'is-compact').length > 0);
  assert.equal(byClass(compact, 'ui-state-actions').length, 0, '无动作时不渲染按钮区');
});

test('ErrorState keeps the inline reason, retry and secondary entry in place', () => {
  const { ErrorState } = loadState(createHost());
  const retried = [];
  const tree = ErrorState({
    reason: '无法解析此网站地址，请检查网络或代理设置。',
    cause: 'dns',
    onRetry: () => retried.push('retry'),
    secondaryAction: jsx('button', { className: 'ghost', children: '检查连接设置' }),
  });
  assert.equal(tree.props['data-testid'], 'error-state');
  assert.equal(tree.props['data-cause'], 'dns');
  assert.equal(tree.props.role, 'alert', '错误就地持续显示，不依赖 toast');
  assert.ok(textOf(tree).includes('这次没能抵达'));
  assert.ok(textOf(tree).includes('无法解析此网站地址'));
  assert.ok(textOf(tree).includes('检查连接设置'));
  const buttons = findBy(tree, node => node.type === 'button');
  assert.deepEqual(buttons.map(b => textOf(b)), ['重新加载', '检查连接设置']);
  buttons[0].props.onClick();
  assert.deepEqual(retried, ['retry']);
});

test('OfflineBanner names the three causes and only retries on demand', () => {
  const { OfflineBanner, CONNECTION_COPY } = loadState(createHost());
  for (const cause of ['network', 'dns', 'proxy']) {
    const retried = [];
    const tree = OfflineBanner({ cause, onRetry: () => retried.push(cause), testId: 'banner-' + cause });
    assert.equal(tree.props['data-cause'], cause);
    assert.ok(textOf(tree).includes(CONNECTION_COPY[cause].title));
    assert.ok(textOf(tree).includes(CONNECTION_COPY[cause].hint));
    const buttons = findBy(tree, node => node.type === 'button');
    assert.equal(buttons.length, 1);
    assert.equal(buttons[0].props.loading, false);
    assert.equal(retried.length, 0, '横幅出现本身不自动重试或重复提交');
    buttons[0].props.onClick();
    assert.deepEqual(retried, [cause]);
  }
  const titles = new Set(['network', 'dns', 'proxy'].map(c => CONNECTION_COPY[c].title));
  assert.equal(titles.size, 3, '三因标题互不相同');
});

test('SlowLoadProgress waits for thresholds: silent before 400ms, hint, then stop after 1s', async () => {
  const host = createHost();
  const { SlowLoadProgress, SLOW_HINT_MS, SLOW_STOP_MS } = loadState(host);
  assert.equal(SLOW_HINT_MS, 400);
  assert.equal(SLOW_STOP_MS, 1000);
  assert.equal(SlowLoadProgress({ loading: false, onStop() {} }), null, '未加载不占位');
  host.begin();
  assert.equal(SlowLoadProgress({ loading: true, onStop() {} }), null, '400ms 内不打扰');
  host.flushEffects();
  await new Promise(r => setTimeout(r, 460));
  host.begin();
  let tree = SlowLoadProgress({ loading: true, onStop() {} });
  assert.ok(tree, '400ms 后出现非阻塞进度指示');
  assert.equal(tree.props['data-phase'], 'hint');
  assert.equal(findBy(tree, node => node.type === 'button').length, 0, 'hint 阶段还不抢占操作');
  await new Promise(r => setTimeout(r, 620));
  const stopped = [];
  host.begin();
  tree = SlowLoadProgress({ loading: true, onStop: () => stopped.push('stop') });
  assert.equal(tree.props['data-phase'], 'slow');
  const stop = findBy(tree, node => node.type === 'button')[0];
  assert.ok(textOf(stop).includes('停止加载'));
  stop.props.onClick();
  assert.deepEqual(stopped, ['stop']);
  host.dispose();
  host.begin();
  assert.equal(SlowLoadProgress({ loading: false, onStop() {} }), null, '停止后隐藏');
});

test('state components only use design tokens', () => {
  const css = fs.readFileSync(path.join(__dirname, '../src/ui/ui.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '');
  const literals = css.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)|hsla?\([^)]*\)/g) || [];
  assert.deepEqual(literals, [], 'ui.css 不允许色值字面量');
  for (const cls of ['.ui-state', '.ui-empty-state', '.ui-error-state', '.ui-slow-load', '.ui-offline-banner']) {
    assert.ok(css.includes(cls), '缺少状态样式 ' + cls);
  }
  assert.match(css, /prefers-reduced-motion: reduce[\s\S]*ui-slow-track/, '慢加载动效需尊重减弱动效');
});
