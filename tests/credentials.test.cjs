const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const vm = require('node:vm');
const { generatePassword, DEFAULT_PASSWORD_OPTIONS } = (() => {
  const ts = require('typescript');
  const src = fs.readFileSync(path.join(__dirname, '../src/password-gen.ts'), 'utf8');
  const out = {};
  new Function('exports', ts.transpileModule(src, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS } }).outputText)(out);
  return out;
})();
const { normalizeVault, upsertCredential, removeCredentialById, publicList, credentialUrl, credentialOrigin, MAX_CREDENTIALS, MAX_VAULT_BYTES } = require('../shared/credentials.cjs');
const { VaultStore } = require('../desktop/vault.cjs');

const now = 1798113600000;
const item = (over = {}) => ({ label: 'GitHub', url: 'https://github.com/login#section', username: 'octo', password: 'Secret-Pass-123', note: '', ...over });

test('credential records validate URLs/secrets, keep password on blank edit and never project secrets', () => {
  const first = upsertCredential([], item(), { now, idFactory: () => 'credential-0001' });
  assert.equal(first.length, 1);
  assert.equal(first[0].url, 'https://github.com/login');
  assert.equal(first[0].label, 'GitHub');
  const projected = publicList(first);
  assert.equal(projected.length, 1);
  assert.ok(!('password' in projected[0]) && JSON.stringify(projected).indexOf('Secret-Pass-123') === -1);
  assert.equal(projected[0].host, 'github.com');
  const edited = upsertCredential(first, { id: 'credential-0001', ...item({ label: ' renamed ', password: '', url: 'https://github.com' }) }, { now: now + 100 });
  assert.equal(edited[0].password, 'Secret-Pass-123');
  assert.equal(edited[0].label, 'renamed');
  const changed = upsertCredential(edited, { id: 'credential-0001', ...item({ password: 'New-Password-9' }) }, { now: now + 200 });
  assert.equal(changed[0].password, 'New-Password-9');
  assert.throws(() => upsertCredential(changed, item({ password: 'bad\u0000' })), /控制字符/);
  assert.throws(() => upsertCredential(changed, item({ url: 'javascript:alert(1)' })), /HTTP/);
  assert.throws(() => removeCredentialById(changed, 'missing-id'), /不存在/);
  assert.throws(() => removeCredentialById(changed, 'missing-id'), error => error.code === 'STALE_DOCUMENT');
  assert.throws(() => removeCredentialById(changed, 'bad'), error => error.code === 'INVALID_INPUT');
  assert.equal(removeCredentialById(changed, 'credential-0001').length, 0);
  assert.equal(credentialUrl('https://example.com/a#b'), 'https://example.com/a');
  const normalized = normalizeVault([item(), item({ password: '' }), null]);
  assert.equal(normalized.length, 1);
});

test('encrypted vault store never writes plaintext and locks on corrupt data without overwriting', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-vault-test-'));
  try {
    const file = path.join(dir, 'passwords.enc');
    // Reversible toy cipher so tests verify base64 ciphertext on disk, never plaintext.
    const fakeSafeStorage = {
      isEncryptionAvailable: () => true,
      encryptString: value => Buffer.from('ENC:' + value, 'utf8').map(b => b ^ 0x5a),
      decryptString: buffer => Buffer.from(buffer.map(b => b ^ 0x5a)).toString('utf8').replace(/^ENC:/, ''),
    };
    const store = new VaultStore({ safeStorage: fakeSafeStorage, file });
    assert.deepEqual(store.load(), { items: [], locked: false });
    const rows = store.save(upsertCredential([], item(), { now, idFactory: () => 'credential-0002' }));
    const disk = fs.readFileSync(file, 'utf8');
    assert.ok(!disk.includes('Secret-Pass-123') && !disk.includes('github.com'));
    const loaded = store.load();
    assert.equal(loaded.locked, false);
    assert.equal(loaded.items[0].password, 'Secret-Pass-123');
    assert.equal(loaded.items.length, 1);

    // Corrupt file stays untouched and locks the store.
    fs.writeFileSync(file, 'not-base64-$$$');
    const broken = store.load();
    assert.equal(broken.locked, true);
    assert.equal(fs.readFileSync(file, 'utf8'), 'not-base64-$$$');
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});

test('expanded vault keeps 10000 encrypted records across loads and allows edits at capacity', t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-vault-capacity-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const safeStorage = {
    isEncryptionAvailable: () => true,
    encryptString: value => Buffer.from(value).map(byte => byte ^ 0x5a),
    decryptString: buffer => Buffer.from(buffer.map(byte => byte ^ 0x5a)).toString('utf8'),
  };
  const file = path.join(dir, 'passwords.enc');
  const store = new VaultStore({ safeStorage, file });
  const rows = normalizeVault(Array.from({ length: MAX_CREDENTIALS }, (_, n) => ({ ...item(),
    id: 'credential-' + n, username: 'user-' + n, password: 'fixture-secret-' + n, updated: now })));
  store.save(rows);
  assert.ok(fs.statSync(file).size > 2 * 1024 * 1024, 'Fixture must exceed the previous encrypted file limit');
  for (let round = 0; round < 2; round++) {
    const loaded = new VaultStore({ safeStorage, file }).load();
    assert.equal(loaded.locked, false);
    assert.deepEqual(loaded.items, rows);
  }
  assert.throws(() => upsertCredential(rows, item()), /10000/);
  const edited = upsertCredential(rows, { id: rows.at(-1).id, ...item({ password: '', label: 'Changed' }) });
  assert.equal(edited.length, MAX_CREDENTIALS);
  assert.equal(edited.at(-1).password, rows.at(-1).password);
  const before = fs.readFileSync(file);
  assert.throws(() => store.save([...rows, rows[0]]), /10000/);
  assert.deepEqual(fs.readFileSync(file), before);
});

test('expanded vault enforces the same encrypted byte limit before save and on load without replacing data', t => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-vault-bytes-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'passwords.enc');
  fs.writeFileSync(file, 'original-encrypted-fixture');
  const store = new VaultStore({ file, safeStorage: {
    isEncryptionAvailable: () => true,
    encryptString: () => Buffer.alloc(MAX_VAULT_BYTES),
    decryptString: () => { throw new Error('Oversized files must not be decrypted'); },
  } });
  assert.throws(() => store.save(upsertCredential([], item())), /8 MiB/);
  assert.equal(fs.readFileSync(file, 'utf8'), 'original-encrypted-fixture');
  fs.truncateSync(file, MAX_VAULT_BYTES + 1);
  assert.deepEqual(store.load(), { items: [], locked: true });
  assert.equal(fs.statSync(file).size, MAX_VAULT_BYTES + 1);
});

test('password generator respects length and character classes and rejects invalid options', () => {
  const pw = generatePassword(DEFAULT_PASSWORD_OPTIONS);
  assert.equal(pw.length, 20);
  assert.match(pw, /[a-z]/);
  assert.match(pw, /[A-Z]/);
  assert.match(pw, /[0-9]/);
  assert.throws(() => generatePassword({ ...DEFAULT_PASSWORD_OPTIONS, length: 4 }), /8 到 64/);
  assert.throws(() => generatePassword({ ...DEFAULT_PASSWORD_OPTIONS, lower: false, upper: false, digits: false, symbols: false }), /至少/);
  let idx = 0;
  const fixed = generatePassword({ length: 8, lower: true, upper: false, digits: false, symbols: false }, () => 0);
  assert.equal(fixed.length, 8);
  assert.match(fixed, /^[a-z]{8}$/);
  void idx;
});

function formFixture(url = 'https://accounts.mica.example/login?test') {
  const location = new URL(url);
  const overrides = [];
  class HTMLFormElement {
    constructor(action) { this.attrs = { action }; }
    get elements() { return inputs.filter(el => el.form === this); }
  }
  const form = new HTMLFormElement(location.href);
  class HTMLInputElement {
    constructor() { this._value = ''; this.reads = 0; }
    get value() { this.reads++; return this._value; }
    set value(v) { this._value = String(v); }
  }
  class FakeInput extends HTMLInputElement {
    constructor(type, attrs = {}, initial = '', visible = true) {
      super(); this.type = type; this.attrs = attrs; this._value = initial; this._visible = visible;
      this.tagName = 'INPUT'; this.disabled = false; this.readOnly = false; this.events = []; this.isConnected = true; this.form = form;
      this.name = attrs.name || ''; this.id = attrs.id || ''; this.placeholder = attrs.placeholder || '';
    }
    getAttribute(k) { return this.attrs[k] ?? null; }
    matches() { return false; }
    closest() { return null; }
    getBoundingClientRect() { return { width: this._visible ? 100 : 0, height: 20 }; }
    focus() { this.focused = true; }
    dispatchEvent(ev) { this.events.push(ev.type); return true; }
  }
  const user = new FakeInput('text', { name: 'login', autocomplete: 'username' }, 'old');
  const hidden = new FakeInput('password', { name: 'hidden' }, 'hidden-pw', false);
  const pass = new FakeInput('password', { name: 'password' }, '');
  const inputs = [user, hidden, pass];
  const document = { activeElement: user, querySelectorAll: selector => selector === '[formaction]' ? overrides : inputs, baseURI: location.href };
  const window = {}; window.top = window;
  class FakeEvent { constructor(type, init) { this.type = type; this.bubbles = init?.bubbles; } }
  const context = vm.createContext({
    document, location, URL, window,
    getComputedStyle: () => ({ display: 'block', visibility: 'visible' }),
    HTMLInputElement, HTMLFormElement, Element: FakeInput, Event: FakeEvent,
  });
  const code = fs.readFileSync(path.join(__dirname, '../shared/credential-form.js'), 'utf8');
  const run = vm.runInContext(code, context);
  return { document, location, inputs, user, hidden, pass, form, FakeInput, window, overrides,
    call: (action, data) => run(action, location.href, true, data) };
}

test('native and UI credential origins allow HTTPS or exact HTTP loopback hosts while preserving scheme and port', () => {
  const ts = require('typescript');
  const source = fs.readFileSync(path.join(__dirname, '../src/CredentialPrompt.tsx'), 'utf8');
  const fn = source.slice(source.indexOf('export function credentialOrigin('), source.indexOf('type Submission ='));
  const out = {};
  new Function('exports', ts.transpileModule(fn, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS } }).outputText)(out);
  for (const value of ['https://accounts.example/login', 'http://localhost:3007/login', 'http://127.0.0.1:3007/login', 'http://[::1]:3007/login']) {
    assert.equal(credentialOrigin(value), new URL(value).origin);
    assert.equal(out.credentialOrigin(value), credentialOrigin(value));
  }
  for (const value of ['', 'file:///localhost/login', 'http://accounts.example/login', 'http://192.168.1.1/login',
    'http://localhost.evil.example:3007/', 'http://sub.localhost:3007/', 'http://127.0.0.2:3007/',
    'http://[::ffff:127.0.0.1]:3007/', 'http://user@localhost:3007/', 'https://user:pass@example.com/']) {
    assert.equal(credentialOrigin(value), '');
    assert.equal(out.credentialOrigin(value), '');
  }
  assert.notEqual(credentialOrigin('http://localhost:3007/'), credentialOrigin('http://localhost:3008/'));
  assert.notEqual(credentialOrigin('http://localhost:3007/'), credentialOrigin('http://127.0.0.1:3007/'));
  assert.notEqual(credentialOrigin('http://localhost:3007/'), credentialOrigin('https://localhost:3007/'));
});

test('loopback form hints never read values, fill only after consent and reject other hosts, ports or protocols', () => {
  for (const host of ['localhost', '127.0.0.1', '[::1]']) {
    const f = formFixture(`http://${host}:3007/login`);
    assert.equal(f.call('hint').kind, 'login');
    assert.ok(f.inputs.every(el => el.reads === 0));
    assert.equal(f.call('fill', { username: 'local-user', password: 'local-fixture-secret' }).filledPassword, true);
    assert.equal(f.pass.value, 'local-fixture-secret');
    for (const target of [`http://${host}:3008/submit`, `https://${host}:3007/submit`, 'http://other.example/submit']) {
      const blocked = formFixture(`http://${host}:3007/login`); blocked.form.attrs.action = target;
      for (const action of ['hint', 'capture', 'fill']) assert.equal(blocked.call(action, { username: 'u', password: 'p' }), null);
      assert.ok(blocked.inputs.every(el => !el.reads && !el.events.length));
    }
  }
});

test('credential hint inspects only field metadata and explicit fill/capture stays in the focused form', () => {
  const {user, hidden, pass, call, inputs, FakeInput} = formFixture();
  const other = new FakeInput('password', {}, 'unrelated');
  other.form = { elements: [] };
  inputs.unshift(other);
  assert.equal(JSON.stringify(call('hint')), '{"kind":"login"}');
  assert.deepEqual(inputs.map(el => el.reads), [0,0,0,0]);
  const result = call('fill', { username: 'alice', password: 'p@ss 123' });
  assert.equal(result.filledUser, true);
  assert.equal(result.filledPassword, true);
  assert.equal(user.value, 'alice');
  assert.equal(pass.value, 'p@ss 123');
  assert.equal(hidden.value, 'hidden-pw');
  assert.deepEqual(user.events, ['input', 'change']);
  assert.equal(other.value, 'unrelated');
  const captured = call('capture');
  assert.equal(captured.username, 'alice');
  assert.equal(captured.password, 'p@ss 123');
});

test('registration checks both new passwords only after consent and never suggests filling an existing password', () => {
  const { inputs, pass, call, FakeInput } = formFixture();
  pass.attrs.autocomplete = 'current-password';
  const fresh = new FakeInput('password', { autocomplete: 'new-password' }, 'fresh');
  const confirm = new FakeInput('password', { autocomplete: 'new-password' }, 'different');
  inputs.push(fresh, confirm);
  assert.equal(call('hint').kind, 'register');
  assert.equal(call('fill', {username: 'test', password: 'old'}), null);
  assert.ok(inputs.every(el => !el.reads && !el.events.length));
  assert.equal(call('capture').mismatch, true);
  confirm.value = 'fresh';
  assert.equal(call('capture').password, 'fresh');
  assert.equal(pass.reads, 0);
});

test('hints and credential operations exclude insecure, embedded, hidden, OTP and cross-origin forms', () => {
  for (const change of [
    f => f.location.protocol = 'http:', f => f.window.top = {}, f => f.pass.readOnly = true,
    f => f.pass.attrs.autocomplete = 'one-time-code', f => f.pass._visible = false,
    f => f.form.attrs.action = 'https://accounts.mica.example:444/login', f => f.document.activeElement = null,
    f => { f.document.baseURI = 'https://other.example/'; f.form.attrs.action = '/relative'; },
    f => f.overrides.push({form: f.form, attrs: {formaction: 'https://other.example/'}}),
  ]) {
    const fixture = formFixture(); change(fixture);
    for (const action of ['hint','capture','fill']) assert.equal(fixture.call(action, {username:'a',password:'b'}),null);
    assert.ok(fixture.inputs.every(el => !el.reads && !el.events.length));
  }
});

test('username input events cannot redirect the password to a replaced field or changed form action', () => {
  for (const change of [f => f.pass.isConnected = false, f => f.pass.type = 'text', f => f.form.attrs.action = 'https://other.example']) {
    const f = formFixture(); f.user.dispatchEvent = () => change(f);
    assert.equal(f.call('fill', { username: 'user', password: 'fixture' }).filledPassword, false);
    assert.equal(f.pass.value, '');
  }
});
