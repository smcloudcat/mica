const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const ts = require('typescript');
const exports_ = {};
new Function('exports', ts.transpileModule(fs.readFileSync(require('node:path').join(__dirname, '../src/credential-index.ts'), 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText)(exports_);
const { filterCredentials: filter } = exports_;
const row = (id, url, updated, patch = {}) => ({ id, url, updated, label: id, host: new URL(url).host, username: 'alice', note: '研究 Note', ...patch });
test('credential search keeps exact origin priority, stable update ordering and normalized multiword matches', () => {
  const rows = [row('old', 'https://site.example/', 1), row('new', 'https://other.example/', 3), row('port', 'https://site.example:8443/', 5), row('tie', 'https://other.example/', 3)];
  assert.deepEqual(filter(rows, '', 'https://site.example').map(x => x.id), ['old','port','new','tie']);
  assert.deepEqual(filter(rows, 'ＡＬＩＣＥ 研究', '').map(x => x.id), ['port','new','tie','old']);
  assert.deepEqual(filter(rows, 'note site', 'https://site.example:8443').map(x => x.id), ['port','old']);
  assert.deepEqual(filter(rows, 'absent', ''), []); assert.deepEqual(rows.map(x => x.id), ['old','new','port','tie']);
});
test('credential cached index rebuilds for replacement arrays and never mutates records or leaks fields', () => {
  const original = Object.freeze(row('one', 'http://localhost:3007/login', 1));
  const rows = [original]; assert.equal(filter(rows, '', 'http://localhost:3007')[0], original);
  const replaced = [{ ...original, label: 'Updated', updated: 2 }];
  assert.equal(filter(replaced, 'updated', '')[0], replaced[0]); assert.deepEqual(filter(rows, 'updated', ''), []);
  assert.equal(filter(rows, 'alice', '')[0], original);
});
