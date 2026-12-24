const test = require('node:test');
const assert = require('node:assert/strict');
const { selectionQuery, selectionSearchUrl } = require('../shared/selection.cjs');

test('selectionQuery normalizes whitespace and control characters and caps length', () => {
  assert.equal(selectionQuery('  hello\n\tworld  '), 'hello world');
  assert.equal(selectionQuery('a\u0000b'), 'a b');
  assert.equal(selectionQuery(null), '');
  assert.equal(selectionQuery(' \n\t '), '');
  assert.equal(selectionQuery('a'.repeat(250)).length, 200);
  assert.equal(selectionQuery(`a${'\u202e'}b`), 'a b');
});

test('selectionSearchUrl encodes the query with the configured engine', () => {
  assert.equal(selectionSearchUrl('hello world', 'bing', ''), 'https://www.bing.com/search?q=hello%20world');
  assert.equal(selectionSearchUrl('hello world', 'duckduckgo', ''), 'https://duckduckgo.com/?q=hello%20world');
  assert.equal(selectionSearchUrl('hello world', 'custom', 'https://search.example/?q=%s'), 'https://search.example/?q=hello%20world');
  assert.equal(selectionSearchUrl('   ', 'bing', ''), '');
  assert.throws(() => selectionSearchUrl('query', 'custom', ''), /自定义搜索模板/);
});
