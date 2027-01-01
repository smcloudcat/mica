const test = require('node:test');
const assert = require('node:assert/strict');
const {
  BACKUP_FORMAT, ENCRYPTED_FORMAT, CATEGORIES,
  checkPassphrase, buildBackup, encryptBackup, decryptBackup, parseBackup, mergeBackup,
} = require('../shared/backup.cjs');

const now = 1798113600000;
const document = () => ({
  version: '0.7.2', exported: now,
  bookmarks: [{ title: 'Docs', url: 'https://mica.example/docs#top', time: now, folder: '开发' }, { title: 'bad', url: 'javascript:alert(1)', time: now }],
  history: [{ title: 'Docs', url: 'https://mica.example/docs', time: now, visits: 3 }],
  searchQueries: [{ text: 'mica 备份', time: now }, { text: '  ', time: now }],
  credentials: [{ id: 'credential-0001', label: 'Docs', url: 'https://mica.example/login', username: 'me', password: '{{SECRET_ckyf32mi}}', note: '', updated: now }],
  scripts: [{ id: '11111111-1111-4111-8111-111111111111', enabled: true, source: '// ==UserScript==\n// @name x\n// @match https://mica.example/*\n// @grant none\n// ==/UserScript==\nconsole.log(1);' }],
  settings: { theme: 'dark', connections: 8, dns: '1.1.1.1', webDebugging: true, unknown: 'ignored' },
  startSettings: { layout: 'compact', wallpaper: { kind: 'tide' }, links: [{ name: 'Docs', url: 'https://mica.example/' }] },
});

test('encrypted backup round-trips across all categories and hides plaintext on disk', () => {
  const data = buildBackup(document(), { encrypted: true });
  assert.equal(data.format, BACKUP_FORMAT);
  assert.equal(data.bookmarks.length, 1);
  assert.equal(data.bookmarks[0].url, 'https://mica.example/docs#top');
  assert.equal(data.credentials.length, 1);
  const container = encryptBackup(data, 'backup-passphrase');
  const parsed = JSON.parse(container);
  assert.equal(parsed.format, ENCRYPTED_FORMAT);
  assert.equal(parsed.iterations, 120000);
  assert.ok(!container.includes('{{SECRET_ckyf32mi}}') && !container.includes('mica.example'));
  const preview = parseBackup(container, 'backup-passphrase');
  assert.equal(preview.encrypted, true);
  assert.deepEqual(preview.counts, { bookmarks: 1, history: 1, searchQueries: 1, credentials: 1, scripts: 1, settings: 3, startSettings: 1 });
  assert.equal(preview.data.settings.webDebugging, undefined);
  assert.equal(preview.data.settings.dns, '1.1.1.1');
  assert.equal(preview.data.startSettings.layout, 'compact');
  assert.throws(() => parseBackup(container, 'wrong-passphrase'), /口令|损坏/);
});

test('decrypts Android-generated backup container (cross-platform wire compatibility)', () => {
  const androidContainer = '{"format":"mica-encrypted-backup-v1","kdf":"PBKDF2-HMAC-SHA256","iterations":120000,"salt":"Y6WwO4tv/t4epTyeshX0kQ==","iv":"79nKMAFU4/3q5P6C","data":"p+CJild7v2ruZ1fm5QDuD9SB5C9F8jXn/faLJhouwn3tu8sSZfptVOz4k53jw/5SjOs3kb0ZZzQJBnhaiY54gRVJD17PPiZYGxfLGeb68cr8ATgyXPxiwTwNra+l4LXIWs7ciTBjForgky49O2bpAMY4I/xO33kBJhjRToVLJyAgLTOoStiVadIyuxTskpjvjr4LkbZfkM1HtMeqhA6zVzHZT+Hp1X+JLjS+5viCbvCCr8Pq"}';
  const preview = parseBackup(androidContainer, 'backup-passphrase');
  assert.equal(preview.encrypted, true);
  assert.equal(preview.exported, 1798113600000);
  assert.equal(preview.data.format, BACKUP_FORMAT);
  assert.equal(preview.counts.bookmarks, 0);
});

test('plaintext backup never carries credentials and rejects crafted plaintext secrets', () => {
  const plain = buildBackup(document(), { encrypted: false });
  assert.equal(plain.credentials.length, 0);
  const result = parseBackup(JSON.stringify(plain));
  assert.equal(result.encrypted, false);
  assert.equal(result.counts.credentials, 0);
  const crafted = JSON.stringify({ ...plain, credentials: document().credentials });
  assert.throws(() => parseBackup(crafted), /明文备份包含密码/);
  assert.throws(() => checkPassphrase('short'), /8–128/);
  assert.throws(() => parseBackup('x'.repeat(9 * 1024 * 1024)), /8 MiB/);
});

test('backup merge deduplicates by category without overwriting existing data', () => {
  const data = buildBackup(document(), { encrypted: true });
  const existing = {
    bookmarks: [{ title: 'Existing', url: 'https://mica.example/docs#top', time: now - 100 }],
    history: [{ title: 'Old', url: 'https://mica.example/docs', time: now - 100, visits: 1 }],
    searchQueries: [{ text: 'mica 备份', time: now - 100 }],
    credentials: [{ id: 'credential-0001', label: 'Existing', url: 'https://mica.example/login', username: 'me', password: 'old', note: '', updated: now - 100 }],
    scripts: [],
  };
  const merged = mergeBackup(existing, data, CATEGORIES);
  assert.equal(merged.next.bookmarks.length, 1);
  assert.equal(merged.next.bookmarks[0].title, 'Existing');
  assert.equal(merged.next.history.length, 1);
  assert.equal(merged.next.searchQueries.length, 1);
  assert.equal(merged.next.credentials.length, 1);
  assert.equal(merged.next.credentials[0].password, 'old');
  assert.equal(merged.next.scripts.length, 1);
  assert.equal(merged.added.scripts, 1);
  assert.equal(merged.settingsRestored, true);
  assert.equal(merged.settings.webDebugging, undefined);
  assert.equal(merged.startSettingsRestored, true);

  const onlyBookmarks = mergeBackup(existing, data, ['bookmarks']);
  assert.equal(onlyBookmarks.next.scripts, undefined);
  assert.equal(onlyBookmarks.settingsRestored, false);
});

test('encrypted backup and merge preserve more than 500 credentials without truncating recovered accounts', () => {
  const template = document().credentials[0];
  const credentials = Array.from({ length: 553 }, (_, n) => ({ ...template, id: 'credential-' + n, username: 'user-' + n }));
  const backup = encryptBackup(buildBackup({ credentials }, { encrypted: true }), 'fixture-backup-passphrase');
  const restored = parseBackup(backup, 'fixture-backup-passphrase');
  assert.equal(restored.counts.credentials, 553);
  assert.deepEqual(restored.data.credentials, credentials);
  const current = credentials.slice(0, 500);
  const merged = mergeBackup({ credentials: current }, restored.data, ['credentials']);
  assert.equal(merged.added.credentials, 53);
  assert.equal(merged.duplicates.credentials, 500);
  assert.equal(merged.capacity.credentials, 0);
  assert.deepEqual(merged.next.credentials, credentials);
  assert.deepEqual(current, credentials.slice(0, 500));
  assert.equal(mergeBackup(merged.next, restored.data, ['credentials']).added.credentials, 0);
});

test('personalization backup preserves offline scripts and ordered links without replacing same-ID scripts', () => {
  const { parseUserScript, validateUserScriptRequires } = require('../shared/userscripts.cjs');
  const { exportDocument } = require('../shared/backup.cjs');
  const sample = require('./fixtures/backup-personalization.json');
  const onlyScripts = buildBackup(exportDocument(sample, ['scripts']));
  assert.equal(onlyScripts.startSettings, null);
  assert.deepEqual(onlyScripts.scripts, sample.scripts);
  const all = buildBackup(sample);
  for (const raw of [JSON.stringify(all), encryptBackup(all, 'test-personalization')]) {
    const { counts, data } = parseBackup(raw, 'test-personalization');
    assert.equal(counts.startSettings, 1);
    assert.equal(counts.scripts, 2);
    assert.deepEqual(data.startSettings, sample.startSettings);
    assert.deepEqual(data.scripts, sample.scripts);
    for (const row of data.scripts) {
      assert.deepEqual(validateUserScriptRequires(parseUserScript(row.source), row.requires), row.requires ?? []);
    }
    const local = { ...sample.scripts[0], enabled: false, source: sample.scripts[0].source.replace('1.0', '1.1') };
    const first = mergeBackup({ scripts: [local] }, data, ['scripts']);
    assert.deepEqual(first.next.scripts, [local, sample.scripts[1]]);
    assert.equal(first.added.scripts, 1);
    assert.equal(first.duplicates.scripts, 1);
    assert.equal(first.startSettings, null);
    const repeat = mergeBackup(first.next, data, ['scripts', 'startSettings']);
    assert.deepEqual(repeat.next.scripts, first.next.scripts);
    assert.equal(repeat.added.scripts, 0);
    assert.equal(repeat.duplicates.scripts, 2);
    assert.deepEqual(repeat.startSettings, sample.startSettings);
  }
});

test('chapter fragments survive wire format, newest history and queries get available slots without evicting local rows', () => {
  const visit = i => ({url:`https://books.example/#${i}`, time:i, title:`Chapter ${i}`});
  const history = Array.from({length:5001}, (_, i) => visit(i+1));
  const data = parseBackup(JSON.stringify(buildBackup({ history, bookmarks:history.slice(0,2),
    searchQueries:[{text:'old',time:1},{text:'new',time:50},{text:'OLD',time:30}] }))).data;
  assert.deepEqual(data.bookmarks.map(b=>b.url),[visit(1).url,visit(2).url]);
  assert.equal(data.history.length,5000);
  assert.equal(data.history.at(-1).time,2);
  const local = { history:history.slice(0,4999), searchQueries:[{text:'local',time:40}] };
  const result = mergeBackup(local,data,['history','searchQueries']);
  assert.deepEqual(result.added,{history:1,searchQueries:2});
  assert.deepEqual(result.duplicates,{history:4998,searchQueries:0});
  assert.deepEqual(result.capacity,{history:1,searchQueries:0});
  assert.deepEqual(result.skipped,{history:4999,searchQueries:0});
  assert.equal(result.next.history[0].url,visit(5001).url);
  assert.equal(result.next.history.at(-1),local.history[0]);
  assert.deepEqual(result.next.searchQueries.map(q=>q.time),[50,40,30]);
  assert.equal(result.next.bookmarks,undefined);
  assert.equal(local.history.length,4999);
  assert.deepEqual(mergeBackup(local,data,[]).next,{});
});

test('encrypted wrapper and overlong URLs respect cross-platform limits', () => {
  const { MAX_PLAIN_BYTES, MAX_BACKUP_BYTES } = require('../shared/backup.cjs');
  // A 6 MiB payload needs ~8 MiB after Base64 plus GCM; final wrapper size is checked explicitly.
  assert.ok(Math.ceil((MAX_PLAIN_BYTES + 16) * 4 / 3) + 180 > MAX_BACKUP_BYTES);
  assert.throws(() => parseBackup('x'.repeat(MAX_BACKUP_BYTES + 1)), /8 MiB/);
  const long = 'https://example.org/' + 'x'.repeat(8192);
  const data = buildBackup({ bookmarks:[{url:long,time:now}] });
  assert.equal(data.bookmarks.length,0);
});
