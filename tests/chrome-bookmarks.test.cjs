const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const ts = require('typescript');
const { parseChromeBookmarks, CHROME_BOOKMARKS_BYTES } = require('../shared/chrome-bookmarks.mjs');
const native = require('../desktop/library.cjs');
const compiled = ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/library.ts'), 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
});
const ui = {};
new Function('exports', 'require', compiled.outputText)(ui, require);

const chromeEpoch = (ms) => String((ms + 11644473600000) * 1000);
const fixture = (extra = {}) => ({
  version: 1,
  checksum: 'deadbeef',
  roots: {
    bookmark_bar: {
      type: 'folder', name: 'Bookmarks bar',
      children: [
        { type: 'url', name: 'First site', url: 'https://a.example/path?x=1', date_added: chromeEpoch(1700000000000) },
        { type: 'folder', name: '科研', children: [
          { type: 'folder', name: 'github', children: [
            { type: 'url', name: 'Repo', url: 'https://github.com/example/repo', date_added: chromeEpoch(1700000001000) },
          ] },
        ] },
        { type: 'url', name: 'Local file', url: 'file:///C:/secret.txt', date_added: chromeEpoch(1700000002000) },
        { type: 'url', name: 'Bad auth', url: 'https://user:pw@bad.example/', date_added: chromeEpoch(1700000003000) },
        { type: 'url', name: 'Duplicate', url: 'https://a.example/path?x=1', date_added: chromeEpoch(1700000004000) },
      ],
    },
    other: { type: 'folder', name: 'Other bookmarks', children: [
      { type: 'url', name: '  ', url: 'https://b.example/', date_added: chromeEpoch(1700000005000) },
    ] },
    synced: { type: 'folder', name: 'Mobile', children: [] },
    sync_transaction_version: '7',
    ...extra,
  },
});

test('Chrome Bookmarks JSON projects only public HTTP(S) URLs with innermost folder and epoch time', () => {
  const { records, invalid } = parseChromeBookmarks(JSON.stringify(fixture()));
  assert.equal(invalid, 2);
  assert.equal(records.length, 3);
  assert.deepEqual(records[0], { title: 'First site', url: 'https://a.example/path?x=1', time: 1700000000000 });
  assert.deepEqual(records[1], { title: 'Repo', url: 'https://github.com/example/repo', time: 1700000001000, folder: 'github' });
  assert.equal(records[2].title, 'b.example');
  assert.equal(records[2].folder, undefined);
  assert.equal(records[2].time, 1700000005000);
  const preview = ui.previewImport(JSON.stringify(fixture()), [records[0]]);
  assert.equal(preview.duplicate, 1);
  assert.equal(preview.records.length, 2);
});

test('Chrome Bookmarks parser rejects malformed files and bounds depth and volume', () => {
  for (const bad of ['not json', '{}', JSON.stringify({ version: 2, roots: {} }), JSON.stringify({ version: 1, roots: [] })])
    assert.throws(() => parseChromeBookmarks(bad));
  assert.throws(() => parseChromeBookmarks('x'.repeat(CHROME_BOOKMARKS_BYTES + 1)), /2 MiB/);
  let node = { type: 'url', name: 'Deep', url: 'https://deep.example/', date_added: chromeEpoch(1700000000000) };
  for (let i = 0; i < 20; i++) node = { type: 'folder', name: 'L' + i, children: [node] };
  assert.equal(parseChromeBookmarks(JSON.stringify({ version: 1, roots: { bookmark_bar: node } })).records.length, 0);
  const many = Array.from({ length: 2005 }, (_, i) => ({ type: 'url', name: 'S' + i, url: `https://many.example/${i}`, date_added: chromeEpoch(1700000000000) }));
  assert.equal(parseChromeBookmarks(JSON.stringify({ version: 1, roots: { bookmark_bar: { type: 'folder', name: 'Root', children: many } } })).records.length, 2000);
});

test('native readChromeBookmarks discovers profiles read-only and picks the freshest valid file', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-chrome-profiles-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const chrome = path.join(dir, 'Google', 'Chrome', 'User Data', 'Default');
  const edge = path.join(dir, 'Microsoft', 'Edge', 'User Data', 'Default');
  fs.mkdirSync(chrome, { recursive: true });
  fs.mkdirSync(edge, { recursive: true });
  fs.writeFileSync(path.join(chrome, 'Bookmarks'), JSON.stringify(fixture()));
  fs.writeFileSync(path.join(edge, 'Bookmarks'), 'not json');
  const found = await native.readChromeBookmarks(dir);
  assert.equal(found.name, 'Chrome');
  assert.equal(found.profile, 'Default');
  assert.equal(found.records.length, 3);
  assert.equal(found.invalid, 2);
  assert.equal(await native.readChromeBookmarks(path.join(dir, 'missing')), null);
  assert.equal((await native.chromeCandidates(dir)).length, 2);
});

test('batch remove and move preserve other bookmarks and validate selections', () => {
  const a = { title: 'A', url: 'https://a.example/', time: 1, folder: '读书' };
  const b = { title: 'B', url: 'https://b.example/', time: 2 };
  const c = { title: 'C', url: 'https://c.example/', time: 3, folder: '技术' };
  assert.deepEqual(native.removeByUrls([a, b, c], [a.url, c.url]), [b]);
  assert.deepEqual(native.moveByUrls([a, b, c], [a.url, b.url], '科研'), [
    { ...a, folder: '科研' }, { ...b, folder: '科研' }, c,
  ]);
  assert.deepEqual(native.moveByUrls([a, b], [a.url], ''), [{ title: 'A', url: a.url, time: 1 }, b]);
  for (const urls of [[], [a.url, a.url], ['https://missing.example/'], [1], 'bad'])
    assert.throws(() => native.removeByUrls([a, b], urls));
  assert.throws(() => native.moveByUrls([a, b], [a.url], 'x'.repeat(41)));
});
