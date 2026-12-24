const test = require("node:test");
const assert = require("node:assert/strict");
const { searchTemplate, searchUrl, normalizeUrl } = require("../shared/core.cjs");

test("search templates accept one %s in an HTTP(S) URL outside the host", () => {
  assert.equal(
    searchTemplate("  https://search.mica.example/find?q=%s&lang=zh  "),
    "https://search.mica.example/find?q=%s&lang=zh",
  );
  assert.equal(searchTemplate("http://localhost:8080/s?q=%s"), "http://localhost:8080/s?q=%s");
  assert.equal(searchTemplate("https://search.mica.example/%s"), "https://search.mica.example/%s");
  for (const [value, pattern] of [
    [null, /文本/],
    [42, /文本/],
    ["", /为空/],
    ["   ", /为空/],
    ["https://search.mica.example/?q=" + "x".repeat(2050), /过长/],
    ["https://search.mica.example/?q=%s&a=\nb", /无效字符/],
    ["https://search.mica.example/?q=%s\u0000", /无效字符/],
    ["https://search.mica.example/?q=plain", /一个 %s/],
    ["https://search.mica.example/?q=%s&r=%s", /一个 %s/],
    ["https://%s.example/", /域名/],
    ["https://user:pass@search.example/?q=%s", /HTTP/],
    ["javascript:alert(%s)", /HTTP/],
    ["file:///tmp/%s", /HTTP/],
    ["ftp://search.example/?q=%s", /HTTP/],
    ["not a url %s", /有效的网址/],
  ]) {
    assert.throws(() => searchTemplate(value), pattern, String(value));
  }
});

test("custom search encodes queries and keeps direct URLs on the normal path", () => {
  const template = "https://search.mica.example/find?q=%s";
  assert.equal(
    searchUrl("a b&c/中文", "custom", template),
    "https://search.mica.example/find?q=a%20b%26c%2F%E4%B8%AD%E6%96%87",
  );
  assert.throws(() => searchUrl("x", "custom", ""), /请先/);
  assert.throws(() => searchUrl("x", "custom", "javascript:%s"), /HTTP/);
  assert.equal(
    normalizeUrl("mica browser", "custom", template),
    "https://search.mica.example/find?q=mica%20browser",
  );
  assert.equal(
    normalizeUrl("https://example.org/a b", "custom", template),
    "https://example.org/a%20b",
  );
  assert.equal(
    normalizeUrl("example.com", "custom", template),
    "https://example.com/",
  );
  assert.equal(normalizeUrl("a b", "duckduckgo"), "https://duckduckgo.com/?q=a%20b");
  assert.equal(normalizeUrl("a b", "bing"), "https://www.bing.com/search?q=a%20b");
});
