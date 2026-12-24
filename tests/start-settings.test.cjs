const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const { createElement } = require('react');
const { renderToStaticMarkup } = require('react-dom/server');

// Compile only the UI modules under test. Never touch a real browser profile.
function load(file, modules = {}, window = {}) {
  const source = fs.readFileSync(path.join(__dirname, '../src', file), 'utf8');
  const result = ts.transpileModule(source, { fileName: file, compilerOptions: {
    target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX,
  } });
  const ui = {};
  new Function('exports', 'require', 'window', result.outputText)(ui, name => modules[name] ?? require(name), window);
  return ui;
}
const library = load('library.ts');
const ui = load('start-settings.ts', { './library': library });
const { defaultStartSettings, moveLink, validateLinks, isWallpaperImage, readStartSettings, saveStartSettings, START_STORAGE } = ui;
const jpeg = 'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAAAP/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AP//Z';
const png = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAAAAAA6fptVAAAACklEQVR4nGNoAAAAggCBd81ytgAAAABJRU5ErkJggg==';
const link = { name: '图书馆', url: 'https://books.example/' };
const compact = { layout: 'compact', wallpaper: { kind: 'tide' }, links: [link] };

function memory(value) {
  const records = new Map([[START_STORAGE, JSON.stringify(value)], ['unrelated', 'other']]);
  return { records, getItem: key => records.get(key) ?? null, setItem: (key, raw) => records.set(key, raw) };
}

test('start defaults are independent, moves are immutable and out-of-range moves are ignored', () => {
  const original = defaultStartSettings();
  const { links } = original;
  assert.deepEqual(links.map(item => item.name), ['GitHub', '哔哩哔哩', '知乎', '少数派']);
  assert.equal(original.layout, 'standard');
  assert.equal(original.wallpaper.kind, 'mountain');
  assert.deepEqual(moveLink(links, 1, -1), [links[1], links[0], links[2], links[3]]);
  assert.deepEqual(moveLink(links, 2, 1), [links[0], links[1], links[3], links[2]]);
  assert.equal(moveLink(links, 0, -1), links);
  assert.equal(moveLink(links, 3, 1), links);
  assert.deepEqual(original, defaultStartSettings());
  links[0].name = 'edited';
  assert.equal(defaultStartSettings().links[0].name, 'GitHub');
});

test('shortcuts validate web URLs, names, duplicates and the twelve-site limit', () => {
  const duplicate = { ...link, url: 'https://BOOKS.example:443' };
  assert.deepEqual(validateLinks([duplicate]), [link]);
  assert.throws(() => validateLinks([link, duplicate]), /已在/);
  assert.deepEqual(validateLinks([]), []);
  const full = Array.from({ length: 12 }, (_, i) => ({ ...link, url: link.url + i }));
  assert.deepEqual(validateLinks(full), full);
  assert.throws(() => validateLinks([...full, link]), /12/);
  for (const url of ['javascript:void(0)', 'data:text/plain,x', 'file:///doc', 'https://user@books.example/',
    'https://appassets.androidplatform.net/assets/', 'https://a.example/\\x', 'x', link.url + 'x'.repeat(8192), null]) {
    assert.throws(() => validateLinks([{ ...link, url }]), /网址/);
  }
  for (const name of [null, '', ' ', 'x\ny', 'x\u202ey', 'x'.repeat(41)]) {
    assert.throws(() => validateLinks([{ ...link, name }]), /名称/);
  }
});

test('only bounded, complete JPEG data URIs can supply wallpaper', () => {
  assert.equal(isWallpaperImage(jpeg), true);
  for (const value of [null, 7, png, 'https://images.example/photo.jpg', 'file:///x.jpg', 'data:image/svg+xml,<svg/>',
    jpeg.slice(0, -4), jpeg.replace('SkZJ', 'a!bc'), jpeg.replace('SkZJ', 'a\nbc'), jpeg.replace('/9j/', 'iVBO'),
    jpeg.replace('SkZJ', 'A'.repeat(700000))]) {
    assert.equal(isWallpaperImage(value), false);
  }
});

test('read projects supported fields, rejects bad records and leaves storage untouched', () => {
  const defaults = defaultStartSettings();
  const projected = memory({ ...compact, wallpaper: { kind: 'tide', image: jpeg }, links: [{ ...link, icon: png }], unexpected: true });
  assert.deepEqual(readStartSettings(projected), compact);
  for (const invalid of [null, {}, [], { ...compact, layout: 'list' }, { ...compact, links: [null] },
    { ...compact, wallpaper: { kind: '__proto__' } }, { ...compact, wallpaper: { kind: ['mountain'] } },
    { ...compact, wallpaper: { kind: 'custom', image: 'https://example.com/image' } }, { ...compact, links: [link, link] }]) {
    const storage = memory(invalid);
    assert.deepEqual(readStartSettings(storage), defaults);
    assert.equal(storage.getItem(START_STORAGE), JSON.stringify(invalid));
  }
  assert.deepEqual(readStartSettings({ getItem: () => '{broken' }), defaults);
  assert.deepEqual(readStartSettings({ getItem() { throw Error('unavailable'); } }), defaults);
});

test('atomic save round-trips empty and custom starts; failed saves preserve the old value and draft', () => {
  const storage = memory(compact);
  const draft = { layout: 'standard', wallpaper: { kind: 'custom', image: jpeg }, links: [] };
  const original = structuredClone(draft);
  assert.throws(() => saveStartSettings(draft, { setItem() { throw Error('quota'); } }), /quota/);
  assert.deepEqual(draft, original);
  assert.throws(() => saveStartSettings({ ...draft, links: [link, link] }, storage));
  assert.deepEqual(readStartSettings(storage), compact);
  assert.deepEqual(saveStartSettings(draft, storage), original);
  assert.deepEqual(readStartSettings(storage), original);
  saveStartSettings(defaultStartSettings(), storage);
  assert.deepEqual(readStartSettings(storage), defaultStartSettings());
  assert.equal(storage.getItem('unrelated'), 'other');
  assert.equal(storage.records.size, 2);
  assert.ok(!storage.getItem(START_STORAGE).includes(jpeg));
});

test('ordinary home renders only cached origin PNGs, never preloads remote sites or opens a picker', () => {
  const heroSearch = load('HeroSearch.tsx', { './library': library });
  const { StartPage } = load('StartPage.tsx', { './bridge': {}, './start-settings': ui, './library': library, './HeroSearch': heroSearch, './start-page.css': {} });
  const html = renderToStaticMarkup(createElement(StartPage, {
    state: { platform: 'windows', settings: { searchEngine: 'bing' }, downloads: [], proxy: { enabled: false } },
    greeting: '早上好，世界正好。', search: '', setSearch() {}, invoke() { assert.fail('unexpected native request'); },
    navigate() { assert.fail('unexpected navigation'); }, icons: {
      'https://github.com': png, 'https://www.bilibili.com': 'https://images.example/file.png',
      'https://sspai.com': 'data:image/svg+xml,<svg/>', 'http://www.zhihu.com': png,
    },
  }));
  assert.match(html, /class="hero-search"/);
  assert.match(html, /aria-label="搜索世界"/);
  assert.equal((html.match(/data-testid="start-link-\d+"/g) || []).length, 4);
  assert.equal((html.match(/<img /g) || []).length, 1);
  assert.ok(html.includes(png));
  assert.doesNotMatch(html, /(?:src|href)="https?:|images\.example|start-editor/);
});
