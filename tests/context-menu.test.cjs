const test = require('node:test');
const assert = require('node:assert/strict');
const { contextMenuTemplate, safeUrl, MAX_COPY } = require('../desktop/context-menu.cjs');

const labels = (items) => items.map(i => i.label || i.type);
const find = (items, label) => items.find(i => i.label === label);
const ctx = {
  privateAvailable: true, developerMode: true, canGoBack: true, canGoForward: true, title: 'Example',
  searchSelection() {}, translateSelection() {}, openLink() {}, copy() {}, bookmarkLink() {},
  download() {}, back() {}, forward() {}, reload() {}, savePage() {}, devTools() {}, viewSource() {}, pageToolsAvailable: true,
};

test('safeUrl accepts only syntactic public HTTP(S) destinations', () => {
  assert.equal(safeUrl('https://example.com/a?b=1#c'), 'https://example.com/a?b=1#c');
  for (const bad of ['file:///C:/x', 'javascript:alert(1)', 'data:image/png;base64,AA',
    'http://127.0.0.1/x', 'https://localhost/x', 'https://user:pw@example.com/', 'mailto:a@b.com', ''])
    assert.equal(safeUrl(bad), '', bad);
});

test('selection menu searches, translates and copies without exposing privileged APIs', () => {
  const calls = [];
  const items = contextMenuTemplate({ selectionText: '  Mica  browser  ', pageURL: 'https://example.com/' }, {
    ...ctx,
    searchSelection: (v) => calls.push(['search', v]),
    translateSelection: (v) => calls.push(['translate', v]),
    copy: (v) => calls.push(['copy', v]),
  });
  assert.deepEqual(labels(items), ['复制', '搜索“Mica browser”', '翻译选中文本',
    'separator', '后退', '前进', '重新加载', '保存网页长截图', '保存网页 PDF', '收藏此页', '复制页面地址',
    'separator', '翻译此页', '查看网页源代码', '检查元素']);
  find(items, '搜索“Mica browser”').click();
  find(items, '翻译选中文本').click();
  assert.deepEqual(calls, [['search', 'Mica browser'], ['translate', undefined]]);
  assert.equal(MAX_COPY, 8192);
  assert.equal(JSON.stringify(items).includes('require'), false);
});

test('source and inspect menus use the bound main document and the clicked coordinates only', () => {
  const calls = [];
  const params = { pageURL: 'https://example.com/', linkURL: 'https://other.example/', x: 31, y: 87 };
  const hooks = { ...ctx, developerMode: false, viewSource: (...args) => calls.push(['source', ...args]),
    devTools: (...args) => calls.push(['tools', ...args]) };
  const items = contextMenuTemplate(params, hooks);
  const source = find(items, '查看网页源代码');
  const enable = find(items, '开启开发者模式并检查…');
  assert.equal(source.accelerator, 'CmdOrCtrl+U');
  assert.equal(enable.accelerator, 'F12');
  source.click();
  enable.click();
  find(contextMenuTemplate(params, { ...hooks, developerMode: true }), '检查元素').click();
  assert.deepEqual(calls, [['source'], ['tools', 31, 87], ['tools', 31, 87]]);
  for (const options of [{ isPrivate: true }, { pageToolsAvailable: false }]) {
    assert.ok(!labels(contextMenuTemplate(params, { ...hooks, ...options })).some(text => /开发者|源代码|检查元素/.test(text)));
  }
});

test('link and image context menus validate destinations and honor private-tab limits', () => {
  const calls = [];
  const params = {
    linkURL: 'https://cdn.example.org/page', linkText: 'Go',
    srcURL: 'https://cdn.example.org/photo.png', mediaType: 'image',
    pageURL: 'https://example.com/',
  };
  const hooks = {
    ...ctx,
    openLink: (url, priv) => calls.push(['open', url, priv]),
    copy: (url) => calls.push(['copy', url]),
    bookmarkLink: (url, title) => calls.push(['bookmark', url, title]),
    download: (url) => calls.push(['download', url]),
  };
  const normal = contextMenuTemplate(params, hooks);
  assert.ok(find(normal, '在新标签页打开链接'));
  assert.ok(find(normal, '在无痕窗口打开链接'));
  assert.ok(find(normal, '收藏此链接'));
  assert.ok(find(normal, '下载图片'));
  find(normal, '在新标签页打开链接').click();
  find(normal, '在无痕窗口打开链接').click();
  find(normal, '复制链接地址').click();
  find(normal, '收藏此链接').click();
  find(normal, '下载图片').click();
  assert.deepEqual(calls, [
    ['open', 'https://cdn.example.org/page', false],
    ['open', 'https://cdn.example.org/page', true],
    ['copy', 'https://cdn.example.org/page'],
    ['bookmark', 'https://cdn.example.org/page', 'Go'],
    ['download', 'https://cdn.example.org/photo.png'],
  ]);

  const privateItems = contextMenuTemplate(params, { ...hooks, isPrivate: true });
  assert.equal(find(privateItems, '在无痕窗口打开链接'), undefined);
  assert.equal(find(privateItems, '收藏此链接'), undefined);
  assert.equal(find(privateItems, '下载图片'), undefined);
  assert.equal(find(privateItems, '保存网页长截图'), undefined);
  assert.equal(find(privateItems, '收藏此页'), undefined);
  assert.equal(find(privateItems, '查看网页源代码'), undefined);
  assert.equal(find(privateItems, '检查元素'), undefined);
  assert.equal(find(privateItems, '翻译此页'), undefined);
  assert.equal(find(contextMenuTemplate({ ...params, selectionText: 'hello' }, { ...hooks, isPrivate: true }), '翻译选中文本'), undefined);

  const unsafe = contextMenuTemplate({ ...params, linkURL: 'file:///C:/evil', srcURL: 'javascript:alert(1)' }, hooks);
  assert.equal(find(unsafe, '在新标签页打开链接'), undefined);
  assert.equal(find(unsafe, '下载图片'), undefined);
});

test('editable and subframe menus restrict roles and page-level actions', () => {
  const editable = contextMenuTemplate({ isEditable: true, editFlags: { canCut: true, canCopy: true, canPaste: false },
    selectionText: 'hello', pageURL: 'https://example.com/' }, ctx);
  assert.equal(find(editable, '剪切').enabled, true);
  assert.equal(find(editable, '粘贴').enabled, false);
  assert.equal(find(editable, '搜索“hello”'), undefined);
  assert.equal(find(editable, '全选').role, 'selectAll');
  const subframe = contextMenuTemplate({ frame: { parent: {} }, linkURL: 'https://example.com/a',
    selectionText: 'word', pageURL: 'https://example.com/' }, ctx);
  assert.ok(find(subframe, '在新标签页打开链接'));
  assert.equal(find(subframe, '重新加载'), undefined);
  assert.equal(find(subframe, '保存网页长截图'), undefined);
  assert.equal(find(subframe, '查看网页源代码'), undefined);
  assert.equal(find(subframe, '检查元素'), undefined);
  assert.equal(find(subframe, '翻译选中文本'), undefined);
  assert.ok(find(contextMenuTemplate({}, ctx), '重新加载'));
});
