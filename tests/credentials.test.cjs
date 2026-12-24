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
const { normalizeVault, upsertCredential, removeCredentialById, publicList, credentialUrl } = require('../shared/credentials.cjs');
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

test('credential form script fills and captures real field values with events', () => {
  class HTMLInputElement {
    constructor() { this._value = ''; }
    get value() { return this._value; }
    set value(v) { this._value = String(v); }
  }
  class FakeInput extends HTMLInputElement {
    constructor(type, attrs = {}, initial = '', visible = true) {
      super(); this.type = type; this.attrs = attrs; this._value = initial; this._visible = visible;
      this.tagName = 'INPUT'; this.disabled = false; this.readOnly = false; this.events = [];
      this.name = attrs.name || ''; this.id = attrs.id || ''; this.placeholder = attrs.placeholder || '';
    }
    getAttribute(k) { return this.attrs[k] ?? null; }
    getClientRects() { return this._visible ? [{}] : []; }
    compareDocumentPosition() { return 4; }
    focus() { this.focused = true; }
    dispatchEvent(ev) { this.events.push(ev.type); return true; }
  }
  const user = new FakeInput('text', { name: 'login', autocomplete: 'username' }, 'old');
  const hidden = new FakeInput('password', { name: 'hidden' }, 'hidden-pw', false);
  const pass = new FakeInput('password', { name: 'password' }, '');
  class FakeEvent { constructor(type, init) { this.type = type; this.bubbles = init?.bubbles; } }
  const context = vm.createContext({
    document: { querySelectorAll: () => [user, hidden, pass] },
    getComputedStyle: () => ({ display: 'block', visibility: 'visible' }),
    HTMLInputElement, Event: FakeEvent, Node: { DOCUMENT_POSITION_FOLLOWING: 4 },
  });
  const code = fs.readFileSync(path.join(__dirname, '../shared/credential-form.js'), 'utf8');
  assert.equal(vm.runInContext(code, context), 'ready');
  const result = vm.runInContext('globalThis.__micaCredentialForm.fill(' + JSON.stringify(JSON.stringify({ username: 'alice', password: 'p@ss 123' })) + ')', context);
  assert.equal(result.filledUser, true);
  assert.equal(result.filledPassword, true);
  assert.equal(user.value, 'alice');
  assert.equal(pass.value, 'p@ss 123');
  assert.equal(hidden.value, 'hidden-pw');
  assert.deepEqual(user.events, ['input', 'change']);
  const captured = vm.runInContext('globalThis.__micaCredentialForm.capture()', context);
  assert.equal(captured.username, 'alice');
  assert.equal(captured.password, 'p@ss 123');
});
