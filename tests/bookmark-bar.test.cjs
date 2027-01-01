const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');

const cache = new Map();
function load(file) {
  if (cache.has(file)) return cache.get(file);
  const exports = {}; cache.set(file, exports);
  const source = ts.transpileModule(fs.readFileSync(file, 'utf8'), {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS }, fileName: file,
  }).outputText;
  new Function('exports', 'require', source)(exports, name => {
    if (!name.startsWith('.')) return require(name);
    const target = path.resolve(path.dirname(file), name);
    return fs.existsSync(target + '.ts') ? load(target + '.ts') : require(target);
  });
  return exports;
}
const { bookmarkBarEntries, menuLabel, fitBookmarkBar, bookmarkMenuPage } = load(path.join(__dirname, '../src/bookmark-bar.ts'));
const row = (title, url, folder) => ({ title, url, time: 1, ...(folder ? { folder } : {}) });

test('bookmark bar groups existing folders without altering bookmark order or data', () => {
  const source = [row('A', 'https://a.example/'), row('B', 'https://b.example/', '工作'),
    row('C', 'https://c.example/'), row('D', 'https://d.example/', '工作'), row('E', 'https://e.example/', 'AI')];
  const original = structuredClone(source), entries = bookmarkBarEntries(source);
  assert.deepEqual(entries.map(item => item.label), ['A', '工作', 'C', 'AI']);
  assert.deepEqual(entries[1].children.map(item => item.label), ['B', 'D']);
  assert.equal(entries[1].url, undefined);
  assert.deepEqual(source, original);
});

test('bookmark bar accepts only safe web URLs and generates unique native-compatible IDs', () => {
  const unsafe = ['javascript:alert(1)', 'file:///private', 'data:text/html,test', 'https://u:p@a.example/', 'https://appassets.androidplatform.net/'];
  assert.deepEqual(bookmarkBarEntries(unsafe.map(url => row('bad', url))), []);
  const entries = bookmarkBarEntries(Array.from({ length: 2000 }, (_, n) => row('', `https://a.example/${n}`, n % 2 ? 'folder' : undefined)));
  const ids = entries.flatMap(item => [item.id, ...(item.children ?? []).map(child => child.id)]);
  assert.equal(ids.length, new Set(ids).size);
  assert.ok(ids.every(id => /^[a-z-]{1,32}$/.test(id)));
  assert.equal(entries[0].label, 'a.example');
});

test('bookmark menu labels remain within native UTF-16 limits and strip controls and bidi overrides', () => {
  for (const value of ['x'.repeat(1000), '\u{1f4da}'.repeat(100), 'a\u0000\n\u202eb', '']) {
    const label = menuLabel(value);
    assert.ok(label.length <= 76);
    assert.doesNotMatch(label, /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/);
    assert.doesNotMatch(label, /[\ud800-\udbff]$/);
  }
});

test('bookmark bar fit reserves a complete overflow target and never cuts through an item', () => {
  assert.equal(fitBookmarkBar([], 200, 4, 30), 0);
  assert.equal(fitBookmarkBar([80, 100], 184, 4, 30), 2);
  assert.equal(fitBookmarkBar([80, 100, 100], 184, 4, 30), 1);
  assert.equal(fitBookmarkBar([80, 100], 50, 4, 30), 0);
  assert.equal(fitBookmarkBar([80, 100], 0, 4, 30), 0);
  assert.equal(fitBookmarkBar([80, 100, 70], 218, 4, 30), 2);
});

test('large bookmark menus are paginated within native item limits and expose every row', () => {
  const rows = Array.from({ length: 2000 }, (_, i) => i), found = [];
  let page = 0;
  do {
    const current = bookmarkMenuPage(rows, page);
    assert.ok(current.rows.length + 5 <= 24);
    assert.equal(current.previous, page > 0);
    found.push(...current.rows);
    if (!current.next) break;
    page++;
  } while (page < 2000);
  assert.deepEqual(found, rows);
  assert.equal(bookmarkMenuPage(rows, -4).page, 0);
  assert.equal(bookmarkMenuPage(rows, 10000).next, false);
  assert.deepEqual(bookmarkMenuPage([], 1).rows, []);
});

test('bookmark bar visibility survives portable backup normalization without accepting nonbooleans', () => {
  const { buildBackup, parseBackup } = require('../shared/backup.cjs');
  const result = parseBackup(JSON.stringify(buildBackup({ settings: { bookmarkBar: false } }, { encrypted: false })));
  assert.equal(result.data.settings.bookmarkBar, false);
  const invalid = parseBackup(JSON.stringify(buildBackup({ settings: { bookmarkBar: 'false' } }, { encrypted: false })));
  assert.equal(Object.hasOwn(invalid.data.settings, 'bookmarkBar'), false);
});
