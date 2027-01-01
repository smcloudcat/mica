const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
function load(name) {
  const file = path.join(__dirname, '../src', name + '.ts');
  const output = ts.transpileModule(fs.readFileSync(file, 'utf8'), { compilerOptions: {
    module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022,
  } }).outputText;
  const exports = {};
  new Function('exports', 'require', output)(exports, dependency => load(dependency.slice(2)));
  return exports;
}
const { backupReceipt } = load('backup-receipt');
const code = value => ({ version: 1, code: value, message: 'SECRET https://private.invalid C:\\private', stack: 'SECRET' });
const wire = (key = 'bookmarks', added = 1, skipped = 0, duplicates = 0, capacity = 0) => ({
  added: { [key]: added }, skipped: { [key]: skipped }, duplicates: { [key]: duplicates },
  capacity: { [key]: capacity }, errors: {}, settingsRestored: false, settingsError: null,
});

test('backup receipts distinguish newly imported and duplicate-only completed data', () => {
  for (const raw of [wire(), wire('bookmarks', 0, 1, 1)]) {
    const result = backupReceipt(raw, ['bookmarks'], { bookmarks: 1 }, () => assert.fail());
    assert.equal(result.outcome, 'complete');
    assert.equal(result.title, '导入完成');
    assert.equal(result.rows[0].ok, true);
    assert.equal(result.rows[0].code, undefined);
    assert.equal(result.error, undefined);
    assert.equal(result.retryAllowed, false);
  }
});

test('capacity skips are not called complete and never obscure duplicate or added counts', () => {
  const raw = wire('bookmarks', 1, 3, 1, 2);
  const result = backupReceipt(raw, ['bookmarks'], { bookmarks: 4 }, () => assert.fail());
  assert.equal(result.outcome, 'partial');
  assert.equal(result.rows[0].code, 'CAPACITY_EXCEEDED');
  assert.match(result.message, /新增 1.*跳过 3.*重复 1.*容量不足 2/);
  assert.equal(result.retryAllowed, true);
  assert.equal(backupReceipt(wire('bookmarks', 0, 1, 0, 1), ['bookmarks'], { bookmarks: 1 }, () => false).outcome, 'failed');
});

test('partial receipts render only catalog messages for all native codes and legacy text', () => {
  const { CODES } = require('../shared/action-errors.cjs');
  for (const kind of CODES) {
    const raw = wire('scripts', 1, 1);
    raw.errors.scripts = code(kind);
    const result = backupReceipt(raw, ['scripts'], { scripts: 2 }, () => assert.fail());
    assert.equal(result.rows[0].code, kind);
    assert.equal(result.outcome, kind === 'ROLLBACK_FAILED' ? 'unconfirmed' : 'partial');
    assert.doesNotMatch(JSON.stringify(result), /SECRET|private|https:|stack/);
  }
  const raw = wire('credentials', 0, 1);
  raw.errors.credentials = '密码本保存失败 SECRET https://private.invalid C:\\private';
  const result = backupReceipt(raw, ['credentials'], { credentials: 1 }, () => false);
  assert.equal(result.rows[0].code, 'SAVE_FAILED');
  assert.equal(result.outcome, 'failed');
  assert.doesNotMatch(JSON.stringify(result), /SECRET|private|https:/);
});

test('bad receipts and impossible counts remain unconfirmed and cannot trigger homepage writes or quick retry', () => {
  const base = { ...wire(), startSettings: { layout: 'compact' } };
  const bad = [null, false, [], {}, { ...base, errors: [] }];
  for (const key of ['added', 'skipped', 'duplicates', 'capacity']) {
    for (const value of [undefined, -1, 0.5, '1', Infinity, 10001])
      bad.push({ ...base, [key]: { bookmarks: value } });
  }
  bad.push({ ...base, skipped: { bookmarks: 1 } });
  bad.push({ ...base, duplicates: { bookmarks: 1 } });
  bad.push({ ...base, added: { bookmarks: 0 }, skipped: { bookmarks: 1 }, duplicates: { bookmarks: 1 }, capacity: { bookmarks: 1 } });
  for (const raw of bad) {
    const result = backupReceipt(raw, ['bookmarks', 'startSettings'], { bookmarks: 1, startSettings: 1 }, () => assert.fail('Uncertain commit wrote homepage'));
    assert.equal(result.outcome, 'unconfirmed');
    assert.equal(result.retryAllowed, false);
    assert.match(result.error, /暂勿重复导入/);
  }
});

test('bad error versions and unknown categories never leak fields or trust provider retry flags', () => {
  for (const error of [code('UNKNOWN'), { ...code('SAVE_FAILED'), version: 2 }, { code: 'DISK_FULL', retryable: true }, false]) {
    const raw = wire('scripts', 0, 1);
    raw.errors.scripts = error;
    const result = backupReceipt(raw, ['scripts', 'SECRET', '__proto__', 'scripts'], { scripts: 1 }, () => false);
    assert.equal(result.rows.length, 1);
    assert.equal(result.rows[0].code, 'OPERATION_FAILED');
    assert.doesNotMatch(JSON.stringify(result), /SECRET|private|retryable/);
  }
});

test('settings and homepage failures are independent of already committed categories', () => {
  const raw = { ...wire(), settingsError: code('DISK_FULL'), startSettings: { layout: 'compact' } };
  let saves = 0;
  const result = backupReceipt(raw, ['bookmarks', 'settings', 'startSettings'], { bookmarks: 1, settings: 1, startSettings: 1 }, () => { saves++; throw new Error('SECRET'); });
  assert.equal(saves, 1);
  assert.equal(result.outcome, 'partial');
  assert.deepEqual(result.rows.map(row => row.code), [undefined, 'DISK_FULL', 'SAVE_FAILED']);
  assert.equal(result.rows[0].ok, true);
  assert.doesNotMatch(JSON.stringify(result), /SECRET|private/);
  const success = backupReceipt({ ...wire(), settingsRestored: true, startSettings: {} },
    ['settings', 'startSettings'], { settings: 1, startSettings: 1 }, () => true);
  assert.equal(success.outcome, 'complete');
  assert.match(success.message, /设置已提交/);
});

test('incomplete rollback stops local follow-up writes and never suggests a blind reimport', () => {
  const raw = { ...wire('bookmarks', 0, 1), settingsError: code('ROLLBACK_FAILED'), startSettings: {} };
  raw.errors.bookmarks = code('ROLLBACK_FAILED');
  const result = backupReceipt(raw, ['bookmarks', 'settings', 'startSettings'], { bookmarks: 1, settings: 1, startSettings: 1 }, () => assert.fail());
  assert.equal(result.outcome, 'unconfirmed');
  assert.equal(result.retryAllowed, false);
  assert.equal(result.rows.every(row => !row.ok), true);
  assert.doesNotMatch(result.message, /新增 0|SECRET|private/);
  assert.match(result.error, /核对本机资料/);
});
