const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { planCredentialCsv, MAX_CSV_BYTES, MAX_CSV_ROWS } = require('../shared/credential-csv.cjs');
const { publicList, normalizeVault, MAX_CREDENTIALS } = require('../shared/credentials.cjs');
const { CredentialCsvImport, readCredentialCsv } = require('../desktop/credential-csv.cjs');
const { NativeActionError, encodeActionError } = require('../shared/action-errors.cjs');

const header = 'name,url,username,password,note\r\n';
const csv = header + 'Example,https://example.com/,fixture@example.com," pw,with""quote ","first line\r\nsecond line"\r\n';
const plan = (text = csv, rows = []) => planCredentialCsv(text, rows, { now: 1798113600000 });

test('Chrome password CSV preserves quoted secrets, Unicode and multiline notes without projecting passwords', () => {
  const result = plan('\ufeff' + csv);
  assert.deepEqual(result.counts, { total: 1, added: 1, duplicate: 0, conflict: 0, invalid: 0, capacity: 0 });
  assert.equal(result.rows[0].password, ' pw,with"quote ');
  assert.equal(result.rows[0].note, 'first line\nsecond line');
  assert.equal(normalizeVault(result.rows)[0].note, result.rows[0].note);
  assert.ok(!JSON.stringify(publicList(result.rows)).includes('pw,with'));
  const unicode = plan(header + '中文站点,https://example.com/,账号,密码,备注\n');
  assert.equal(unicode.rows[0].password, '密码');
});

test('Chrome password CSV accepts an empty note, optional note column and reordered headers', () => {
  assert.equal(plan(header + 'Example,https://example.com/,fixture,secret,\n').rows[0].note, '');
  assert.equal(plan('name,url,username,password\nExample,https://example.com/,,secret\n').rows[0].username, '');
  const result = plan('password,url,NAME,username\nsecret,https://example.com/,Example,fixture\n');
  assert.equal(result.rows[0].label, 'Example');
  assert.equal(result.rows[0].password, 'secret');
  assert.equal(plan(header + 'Example,https://example.com/," user ",secret,\n').rows[0].username, ' user ');
});

test('password CSV import keeps existing and first-in-file accounts on duplicates and conflicts without mutation', () => {
  const original = plan().rows, before = JSON.stringify(original);
  const result = plan(csv + 'Second,https://example.com/login,fixture@example.com,new-password,new-note\r\n' +
    'Third,https://example.com/,other-user,other-password,\r\n' +
    'Third copy,https://example.com/path,other-user,other-password,\r\n', original);
  assert.deepEqual(result.counts, { total: 4, added: 1, duplicate: 2, conflict: 1, invalid: 0, capacity: 0 });
  assert.equal(JSON.stringify(original), before);
  assert.equal(result.rows[0].id, original[0].id);
  assert.equal(result.rows[0].password, original[0].password);
  assert.equal(plan(csv, result.rows).counts.added, 0);
  assert.equal(plan(header + 'Other port,https://example.com:444/,fixture@example.com,other,\n', original).counts.added, 1);
});

test('password CSV counts invalid and over-capacity rows without dropping a valid existing vault', () => {
  const bad = [
    'Bad,javascript:alert(1),user,secret,', 'Empty,https://example.com/,user,,',
    'Short,https://example.com/,user', 'Long,https://example.com/,user,secret,note,extra',
    'Long name' + 'a'.repeat(80) + ',https://example.com/,user,secret,',
    'Bad,https://example.com/,user,"bad\nsecret",',
  ].join('\n');
  const result = plan(header + bad + '\nGood,https://example.com/,good,secret,\n');
  assert.equal(result.counts.invalid, 6);
  assert.equal(result.counts.added, 1);
  const full = Array.from({ length: MAX_CREDENTIALS }, (_, n) => ({ ...result.rows[0], id: 'credential-' + n, username: 'full-' + n }));
  const bounded = plan(csv, full);
  assert.equal(bounded.counts.capacity, 1);
  assert.equal(bounded.rows.length, MAX_CREDENTIALS);
});

test('reimporting a 553-account CSV after the old 500 limit recovers only the missing 53 accounts', () => {
  const records = Array.from({ length: 553 }, (_, n) => `Site,https://example.com/,user-${n},fixture-${n},`);
  const current = plan(header + records.slice(0, 500).join('\n')).rows;
  const before = JSON.stringify(current);
  const result = plan(header + records.join('\n') + '\nInvalid,https://example.com/,invalid,,', current);
  assert.deepEqual(result.counts, { total: 554, added: 53, duplicate: 500, conflict: 0, invalid: 1, capacity: 0 });
  assert.equal(result.rows.length, 553);
  assert.equal(JSON.stringify(current), before);
  assert.deepEqual(result.rows.slice(0, 500), current);
  assert.equal(normalizeVault(result.rows).length, 553);
  const full = plan(header + Array.from({ length: MAX_CREDENTIALS }, (_, n) => `Site,https://example.com/,user-${n},fixture,`).join('\n'));
  assert.equal(full.counts.added, MAX_CREDENTIALS);
  assert.equal(full.counts.capacity, 0);
  assert.equal(normalizeVault(full.rows).length, MAX_CREDENTIALS);
});

test('password CSV rejects malformed headers, quoting and oversized inputs with data-free errors', () => {
  for (const value of ['', 'Example,https://example.com/,user,TOP-SECRET,\n',
    'name,url,username,password,password\n', header + 'Example,https://example.com/,user,"TOP-SECRET,\n',
    header + 'Example,https://example.com/,user,TOP-SECRET,"note"tail\n']) {
    assert.throws(() => plan(value), error => !error.message.includes('TOP-SECRET') && !error.message.includes('https://example.com'));
  }
  assert.throws(() => plan('x'.repeat(MAX_CSV_BYTES + 1)), /2 MiB/);
  assert.throws(() => plan(header + 'E,https://example.com/,u,p,\n'.repeat(MAX_CSV_ROWS + 1)), /10000/);
});

test('password CSV rejects object-property headers and treats matching field values as plain text', () => {
  const original = plan().rows, before = JSON.stringify(original);
  for (const name of ['__proto__', 'constructor', 'prototype']) {
    assert.throws(() => plan(`name,url,username,password,${name}\nExample,https://example.com/,fixture,secret,value\n`, original),
      error => error.code === 'INVALID_INPUT');
    const imported = plan(header + `${name},https://example.net/,${name},secret,${name}\n`);
    assert.equal(imported.rows[0].username, name);
    assert.equal(imported.rows[0].note, name);
    assert.equal(Object.getPrototypeOf(imported.rows[0]), Object.prototype);
  }
  assert.equal(JSON.stringify(original), before);
  assert.equal(Object.getPrototypeOf({}), Object.prototype);
});

function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-csv-unit-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'fixture.csv'); fs.writeFileSync(file, csv);
  let committed = null, valid = true;
  const prompts = [];
  const dialog = { response: 1, cancel: false,
    async showOpenDialog() { return { canceled: this.cancel, filePaths: [file] }; },
    async showMessageBox(_window, options) { prompts.push(options); return { response: this.response }; },
  };
  const args = { dialog, window: {}, current: [], unchanged: () => valid, commit: rows => { committed = rows; } };
  return { file, dialog, prompts, args, committed: () => committed, invalidate: () => { valid = false; } };
}

test('native password CSV import confirms first, exposes counts only, and cancellation never writes', async t => {
  const f = fixture(t), service = new CredentialCsvImport();
  f.dialog.response = 0;
  assert.equal(await service.run(f.args), null);
  assert.equal(f.committed(), null);
  f.dialog.cancel = true;
  assert.equal(await service.run(f.args), null);
  assert.equal(f.prompts.length, 1);
  f.dialog.cancel = false; f.dialog.response = 1;
  const counts = await service.run(f.args);
  assert.equal(counts.added, 1);
  assert.equal(f.committed().length, 1);
  assert.equal(Object.hasOwn(counts, 'rows'), false);
  assert.ok(!JSON.stringify(f.prompts).includes('fixture@example.com') && !JSON.stringify(f.prompts).includes('pw,with'));
  f.args.current = f.committed();
  assert.equal((await service.run(f.args)).duplicate, 1);
  assert.equal(service.busy, false);
});

test('native password CSV import rejects stale confirmations, concurrent requests and failed saves', async t => {
  const f = fixture(t), service = new CredentialCsvImport();
  let release;
  f.dialog.showMessageBox = async () => new Promise(resolve => { release = resolve; });
  const pending = service.run(f.args);
  while (!release) await new Promise(resolve => setTimeout(resolve, 5));
  await assert.rejects(service.run(f.args), /请先完成/);
  f.invalidate(); release({ response: 1 });
  await assert.rejects(pending, /已变化/);
  assert.equal(f.committed(), null); assert.equal(service.busy, false);
  const other = fixture(t);
  other.args.commit = () => { throw new Error('system encryption failed'); };
  await assert.rejects(service.run(other.args), /密码保存失败/);
  assert.equal(service.busy, false);
});

test('native password CSV file reads enforce UTF-8, regular files and byte limits without path disclosure', async t => {
  const f = fixture(t);
  assert.equal(await readCredentialCsv(f.file), csv);
  for (const bytes of [Buffer.from([0xff, 0xfe, 0x61, 0]), Buffer.alloc(MAX_CSV_BYTES + 1, 65)]) {
    fs.writeFileSync(f.file, bytes);
    await assert.rejects(readCredentialCsv(f.file), error => /UTF-8/.test(error.message) && !error.message.includes(f.file));
  }
  await assert.rejects(readCredentialCsv(path.dirname(f.file)), /UTF-8/);
  await assert.rejects(readCredentialCsv(f.file + '-not-found'), error => !error.message.includes(f.file));
});

test('password import preserves typed and filesystem failure codes without sending details or writing on failure', async t => {
  const f = fixture(t), service = new CredentialCsvImport();
  for (const [reason, expected] of [[new NativeActionError('VAULT_LOCKED', 'PRIVATE secret'), 'VAULT_LOCKED'],
    [Object.assign(new Error('PRIVATE path'), { code: 'ENOSPC' }), 'DISK_FULL'],
    [Object.assign(new Error('PRIVATE path'), { code: 'EPERM' }), 'PERMISSION_DENIED'],
    [new Error('PRIVATE unknown encryption failure'), 'SAVE_FAILED']]) {
    f.args.commit = () => { throw reason; };
    await assert.rejects(service.run(f.args), error => {
      assert.deepEqual(encodeActionError(error), { version: 1, code: expected });
      assert.ok(!JSON.stringify(encodeActionError(error)).includes('PRIVATE')); return true;
    });
    assert.equal(service.busy, false); assert.equal(f.committed(), null);
  }
  fs.writeFileSync(f.file, Buffer.alloc(MAX_CSV_BYTES + 1));
  await assert.rejects(readCredentialCsv(f.file), error => error.code === 'CAPACITY_EXCEEDED');
  assert.throws(() => plan('wrong,header'), error => error.code === 'INVALID_INPUT');
  f.invalidate(); await assert.rejects(service.run(f.args), error => error.code === 'STALE_DOCUMENT');
});
