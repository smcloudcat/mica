const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const { createElement } = require('react');
const { renderToStaticMarkup } = require('react-dom/server');
const { cleanQuery, normalizeQueries, recordQuery, removeQuery, normalizeVisits, recordVisit, MAX_SEARCH_QUERIES } = require('../shared/history.cjs');
const { enginePrefix, searchUrl, normalizeUrl } = require('../shared/core.cjs');
const source = fs.readFileSync(path.join(__dirname, '../src/library.ts'), 'utf8');
const ui = {};
new Function('exports', 'require', ts.transpileModule(source, {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText)(ui, require);
const hero = {};
new Function('exports', 'require', ts.transpileModule(fs.readFileSync(path.join(__dirname, '../src/HeroSearch.tsx'), 'utf8'), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX },
}).outputText)(hero, name => name === './library' ? ui : require(name));

const now = Date.UTC(2026, 11, 24, 12, 0, 0);
const base = {
  activeId: 'a',
  tabs: [{ id: 'a', url: 'mica://newtab', title: '新标签页' }, { id: 'b', url: 'https://books.example/notes', title: 'Lecture Notes' }],
  bookmarks: [],
  history: [{ url: 'https://mica.example/docs', title: 'Mica Docs', time: now - 1000, visits: 3 }],
  searchQueries: [
    { text: 'mica 浏览器 release', time: now - 2000 },
    { text: 'mica docs', time: now - 3000 },
    { text: 'electron 下载', time: now - 4000 },
  ],
};

test('search engine shortcuts override the engine without leaking into query history', () => {
  assert.deepEqual(enginePrefix('@google mica 浏览器'), { engine: 'google', query: 'mica 浏览器' });
  assert.equal(enginePrefix('@bing'), null);
  assert.equal(enginePrefix('@unknown test'), null);
  assert.equal(searchUrl('@google mica 浏览器', 'bing', 'https://x.example/?q=%s'), 'https://www.google.com/search?q=mica%20%E6%B5%8F%E8%A7%88%E5%99%A8');
  assert.equal(normalizeUrl('@ddg mica 浏览器', 'bing'), 'https://duckduckgo.com/?q=mica%20%E6%B5%8F%E8%A7%88%E5%99%A8');
  assert.equal(normalizeUrl('@bing mica', 'duckduckgo'), 'https://www.bing.com/search?q=mica');
  assert.equal(normalizeUrl('example.com', 'bing'), 'https://example.com/');
  assert.equal(cleanQuery('@google mica 浏览器'), 'mica 浏览器');
  assert.equal(cleanQuery('https://example.com/search?q=mica'), '');
  assert.equal(cleanQuery('example.com'), '');
  assert.equal(cleanQuery('mica://newtab'), '');
  assert.equal(cleanQuery('  mica\u0000  \u202e浏览器  '), 'mica 浏览器');
  assert.equal(cleanQuery('a'.repeat(257)), '');
});

test('query history deduplicates case-insensitively, stays newest-first and is bounded', () => {
  const first = recordQuery([], 'Mica 浏览器', now);
  assert.deepEqual(first.rows, [{ text: 'Mica 浏览器', time: now }]);
  assert.equal(first.changed, true);
  const same = recordQuery(first.rows, 'mica 浏览器', now + 100);
  assert.equal(same.rows.length, 1);
  assert.deepEqual(same.rows[0], { text: 'mica 浏览器', time: now + 100 });
  assert.equal(recordQuery(same.rows, 'mica 浏览器', now + 100).changed, false);
  const many = Array.from({ length: MAX_SEARCH_QUERIES + 20 }, (_, i) => ({ text: `q${i}`, time: now + i }));
  assert.equal(normalizeQueries(many).length, MAX_SEARCH_QUERIES);
  assert.equal(normalizeQueries(many)[0].text, `q${MAX_SEARCH_QUERIES + 19}`);
  assert.deepEqual(normalizeQueries([{ text: 'good', time: now }, { text: '', time: now }, { text: 'bad', time: -1 }]), [{ text: 'good', time: now }]);
  assert.equal(removeQuery(same.rows, 0).length, 0);
  assert.throws(() => removeQuery(same.rows, 5), /重新选择/);
});

test('visit history accumulates repeat counts and preserves legacy rows', () => {
  assert.deepEqual(normalizeVisits([{ url: 'https://a.example/', title: 'A', time: 1 }, { url: 'https://a.example/', title: 'A', time: 2 }]).length, 1);
  const legacy = normalizeVisits([{ url: 'https://a.example/', title: 'A', time: 1 }]);
  assert.equal(legacy[0].visits, 1);
  const second = recordVisit(legacy, { url: 'https://a.example/', title: 'A2', time: now });
  assert.equal(second.rows.length, 1);
  assert.equal(second.rows[0].visits, 2);
  assert.equal(second.rows[0].title, 'A2');
  assert.equal(second.visit, second.rows[0]);
  assert.equal(recordVisit(second.rows, { url: 'https://b.example/', title: 'B', time: now + 1 }).rows[0].visits, 1);
});

test('address suggestions include quick search completion and respect private mode', () => {
  const rows = ui.suggestions('mica', base);
  assert.equal(rows[0].source, 'query');
  assert.equal(rows[0].query, 'mica 浏览器 release');
  assert.equal(ui.completionFor('mica', rows), 'mica 浏览器 release');
  assert.equal(ui.completionFor('mica 浏览器 release', ui.suggestions('mica 浏览器 release', base)), null);
  assert.deepEqual(ui.suggestions('', base).map(r => r.query), base.searchQueries.map(q => q.text));
  assert.equal(ui.suggestions('mica', { ...base, tabs: [{ ...base.tabs[0], isPrivate: true }] }).length, 0);
  assert.equal(ui.suggestions('mica', { ...base, activeId: 'private', tabs: [...base.tabs, { id: 'private', isPrivate: true, url: 'mica://newtab' }] }).length, 0);
  assert.ok(ui.suggestions('example.com', base).every(r => r.source !== 'query'));
  assert.equal(ui.completionFor('mica', ui.suggestions('mica', { ...base, searchQueries: [] })), null);
});

test('history and query filters support date ranges and ordering', () => {
  const day = new Date(2026, 11, 24, 18, 0, 0);
  const items = [
    { url: 'https://a.example/', title: 'A', time: day.getTime() - 1000 },
    { url: 'https://b.example/', title: 'B', time: day.getTime() - 5 * 86400000 },
    { url: 'https://c.example/', title: 'C', time: day.getTime() - 40 * 86400000 },
  ];
  assert.equal(ui.filterRecords(items, '', null, 'recent', 'today', day).length, 1);
  assert.equal(ui.filterRecords(items, '', null, 'recent', 'week', day).length, 2);
  assert.equal(ui.filterRecords(items, '', null, 'recent', 'month', day).length, 2);
  assert.equal(ui.filterRecords(items, '', null, 'recent', 'all', day).length, 3);
  const queries = [
    { text: 'mica 浏览器', time: day.getTime() - 1000 },
    { text: 'mica docs', time: day.getTime() - 5 * 86400000 },
    { text: 'electron', time: day.getTime() - 40 * 86400000 },
  ];
  assert.deepEqual(ui.filterSearchQueries(queries, 'mica', 'recent', 'week', day).map(r => r.item.text), ['mica 浏览器', 'mica docs']);
  assert.deepEqual(ui.filterSearchQueries(queries, '', 'title', 'all', day).map(r => r.item.text), ['electron', 'mica 浏览器', 'mica docs']);
});

test('hero search renders an accessible combobox for quick history input', () => {
  const html = renderToStaticMarkup(createElement(hero.default, {
    state: base, search: '', setSearch() {}, navigate() {}, engine: 'Bing',
  }));
  assert.match(html, /class="hero-search"/);
  assert.match(html, /role="combobox"/);
  assert.match(html, /aria-label="搜索世界"/);
});
