const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const Fragment = Symbol('Fragment');
const jsx = (type, props, key) => ({ type, props: props || {}, key });

// 最小函数组件宿主：只跑渲染函数与事件回调，不依赖 DOM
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

function loadTsx(file, host) {
  const full = path.join(__dirname, '../src', file);
  const source = fs.readFileSync(full, 'utf8');
  const js = ts.transpileModule(source, {
    fileName: file,
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX },
  }).outputText;
  const exports = {};
  const req = name => {
    if (name === 'react') return host.react;
    if (name === 'react/jsx-runtime') return { jsx, jsxs: jsx, Fragment };
    if (name === 'lucide-react') return new Proxy({}, { get: () => () => null });
    if (name.endsWith('.css')) return {};
    if (name.startsWith('./')) return loadTsx(path.posix.join(path.posix.dirname(file), name.slice(2)) + '.tsx', host);
    return require(name);
  };
  new Function('exports', 'require', js)(exports, req);
  return exports;
}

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
  if (node == null || typeof node !== 'object') return String(node ?? '');
  if (Array.isArray(node)) return node.map(textOf).join('');
  return textOf(node.props?.children);
};

test('Button: loading disables repeat submit, keeps label in layout and marks aria-busy', () => {
  const host = createHost();
  const { Button } = loadTsx('ui/Button.tsx', host);
  const idle = Button({ variant: 'primary', children: '保存' });
  assert.equal(idle.type, 'button');
  assert.equal(idle.props.type, 'button');
  assert.match(idle.props.className, /ui-btn-primary/);
  assert.equal(idle.props.disabled, undefined);
  assert.equal(idle.props['aria-busy'], undefined);

  let clicks = 0;
  const busy = Button({ variant: 'danger', loading: true, onClick: () => { clicks += 1; }, children: '删除' });
  assert.match(busy.props.className, /ui-btn-danger/);
  assert.match(busy.props.className, /is-loading/);
  assert.equal(busy.props.disabled, true, '加载中必须禁用，避免重复提交');
  assert.equal(busy.props['aria-busy'], true);
  assert.equal(findBy(busy, node => node.props?.className === 'ui-btn-spinner').length, 1);
  assert.equal(findBy(busy, node => node.props?.className === 'ui-btn-label').length, 1);
  assert.ok(textOf(busy).includes('删除'), '标签留在 DOM 中占位，按钮宽度不塌缩');
  assert.equal(clicks, 0);
});

test('IconButton: label is required for aria-label and tooltip; pressed maps to aria-pressed', () => {
  const host = createHost();
  const { IconButton } = loadTsx('ui/IconButton.tsx', host);
  const toggle = IconButton({ label: '收藏', pressed: true, children: 'star' });
  assert.equal(toggle.props['aria-label'], '收藏');
  assert.equal(toggle.props.title, '收藏');
  assert.equal(toggle.props['aria-pressed'], true);

  const action = IconButton({ label: '刷新', children: 'refresh' });
  assert.equal(action.props['aria-pressed'], undefined, '一次性动作不声明 aria-pressed');
  assert.equal(action.props.className, 'ui-icon-btn');
  const active = IconButton({ label: '当前页', active: true, children: 'dot' });
  assert.match(active.props.className, /is-active/);
});

test('SegmentedControl: aria-pressed reflects value and arrow keys move selection with wrap', () => {
  const host = createHost();
  const { SegmentedControl } = loadTsx('ui/SegmentedControl.tsx', host);
  const calls = [];
  const options = [
    { value: 'light', label: '日间', testId: 'theme-light' },
    { value: 'dark', label: '夜间', testId: 'theme-dark' },
    { value: 'system', label: '跟随系统', testId: 'theme-system' },
  ];
  const props = { label: '界面主题', options, value: 'dark', onChange: value => calls.push(value), testId: 'theme-options' };
  const render = () => { host.begin(); return SegmentedControl(props); };
  let tree = render();
  assert.equal(tree.props.role, 'group');
  assert.equal(tree.props['aria-label'], '界面主题');
  assert.equal(tree.props['data-testid'], 'theme-options');
  let buttons = findBy(tree, node => node.type === 'button');
  assert.deepEqual(buttons.map(button => button.props['aria-pressed']), [false, true, false]);
  assert.deepEqual(buttons.map(button => button.props.tabIndex), [-1, 0, -1]);

  buttons[0].props.onClick();
  assert.deepEqual(calls, ['light']);

  const prevent = () => {};
  buttons[1].props.onKeyDown({ key: 'ArrowRight', preventDefault: prevent });
  assert.deepEqual(calls, ['light', 'system']);
  buttons[2].props.onKeyDown({ key: 'ArrowRight', preventDefault: prevent });
  assert.deepEqual(calls, ['light', 'system', 'light'], '末项向右回到首项');
  buttons[0].props.onKeyDown({ key: 'End', preventDefault: prevent });
  assert.deepEqual(calls, ['light', 'system', 'light', 'system']);
  buttons[2].props.onKeyDown({ key: 'Home', preventDefault: prevent });
  assert.equal(calls.at(-1), 'light');

  props.value = 'light';
  tree = render();
  buttons = findBy(tree, node => node.type === 'button');
  assert.deepEqual(buttons.map(button => button.props['aria-pressed']), [true, false, false]);
  assert.deepEqual(buttons.map(button => button.props.tabIndex), [0, -1, -1]);
});

test('TextField: visible label, persistent error text and aria wiring', () => {
  const host = createHost();
  const { TextField } = loadTsx('ui/TextField.tsx', host);
  const changes = [];
  const props = { label: '备份口令', value: 'abc', onChange: value => changes.push(value), hint: '至少 8 位', error: '口令不正确', placeholder: '输入口令' };
  let tree;
  const render = () => { host.begin(); return TextField(props); };
  tree = render();
  const label = findBy(tree, node => node.type === 'label')[0];
  const input = findBy(tree, node => node.type === 'input')[0];
  assert.equal(label.props.children, '备份口令');
  assert.equal(label.props.htmlFor, input.props.id, '标签与输入框用 htmlFor 绑定');
  assert.ok(input.props.id, '输入框必须有 id');
  assert.equal(input.props.value, 'abc');
  assert.equal(input.props['aria-invalid'], true);
  const described = String(input.props['aria-describedby']).split(' ');
  assert.equal(described.length, 2, 'hint 与 error 都要被描述');
  assert.equal(findBy(tree, node => node.props?.id === described[0])[0].props.children, '至少 8 位');
  const errorNode = findBy(tree, node => node.props?.id === described[1])[0];
  assert.equal(errorNode.props.children, '口令不正确');
  assert.equal(errorNode.props.role, 'alert');
  assert.match(tree.props.className, /has-error/);

  input.props.onChange({ target: { value: 'abcd' } });
  assert.deepEqual(changes, ['abcd'], '出错时仍保留已填内容并可继续输入');

  props.error = undefined;
  tree = render();
  const clean = findBy(tree, node => node.type === 'input')[0];
  assert.equal(clean.props['aria-invalid'], undefined);
  assert.equal(findBy(tree, node => node.props?.role === 'alert').length, 0);
  assert.doesNotMatch(tree.props.className, /has-error/);
});

test('ListRow and Card: three-part row plus card shell', () => {
  const host = createHost();
  const { ListRow, Card } = loadTsx('ui/ListRow.tsx', host);
  const row = ListRow({ title: '一个很长的中文标题', subtitle: 'example.org', meta: '3 次', actions: '⋯', leading: 'icon', testId: 'row' });
  assert.equal(row.props.className, 'ui-row');
  assert.equal(row.props['data-testid'], 'row');
  assert.ok(textOf(row).includes('一个很长的中文标题'));
  assert.ok(textOf(row).includes('example.org'));
  assert.equal(findBy(row, node => node.props?.className === 'ui-row-meta')[0].props.children, '3 次');
  assert.equal(findBy(row, node => node.props?.className === 'ui-row-actions')[0].props.children, '⋯');
  assert.equal(findBy(row, node => node.props?.className === 'ui-row-leading').length, 1);

  const card = Card({ title: '数据与迁移', actions: '按钮', children: '内容' });
  assert.equal(card.type, 'section');
  assert.equal(findBy(card, node => node.type === 'h3')[0].props.children, '数据与迁移');
  assert.ok(textOf(card).includes('内容'));
});

test('Notice: error is announced as alert, success and info as status; tone drives icon', () => {
  const host = createHost();
  const { Notice } = loadTsx('ui/Notice.tsx', host);
  const error = Notice({ tone: 'error', title: '导入失败', children: '备份口令不正确' });
  assert.equal(error.props.role, 'alert');
  assert.equal(error.props['data-tone'], 'error');
  assert.match(error.props.className, /ui-notice-error/);
  assert.equal(findBy(error, node => node.props?.className === 'ui-notice-icon').length, 1);
  const success = Notice({ tone: 'success', children: '已导入 12 条收藏' });
  assert.equal(success.props.role, 'status');
  const info = Notice({ children: '提示' });
  assert.equal(info.props.role, 'status');
  assert.equal(info.props['data-tone'], 'info');
});

test('Overlay: renders nothing when closed; open dialog exposes modal semantics and close affordance', () => {
  const host = createHost();
  const { Overlay } = loadTsx('ui/Overlay.tsx', host);
  assert.equal(Overlay({ open: false, title: '恢复数据', onClose() {}, children: 'x' }), null);

  const tree = Overlay({ open: true, title: '恢复数据', variant: 'sheet', onClose() {}, children: '步骤一', footer: '底部按钮', testId: 'restore' });
  assert.match(tree.props.className, /ui-overlay-backdrop/);
  assert.match(tree.props.className, /ui-overlay-sheet/);
  const dialog = findBy(tree, node => node.props?.role === 'dialog')[0];
  assert.equal(dialog.props['aria-modal'], 'true');
  assert.equal(dialog.props['aria-label'], '恢复数据');
  assert.equal(findBy(dialog, node => node.type === 'h2')[0].props.children, '恢复数据');
  assert.ok(textOf(dialog).includes('步骤一'));
  assert.ok(textOf(dialog).includes('底部按钮'));
  const closeElement = findBy(dialog, node => typeof node.type === 'function' && node.props?.label === '关闭')[0];
  assert.ok(closeElement, '浮层标题栏必须有带无障碍名称的关闭按钮');
  host.begin();
  const close = closeElement.type(closeElement.props);
  assert.equal(close.props['aria-label'], '关闭');
  assert.equal(close.props.onClick !== undefined, true);
});
