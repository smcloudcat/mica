const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { CredentialSubmissions } = require('../desktop/credential-submissions.cjs');
const tab = () => ({id: 'tab-one', url: 'https://accounts.example.org/login', isPrivate: false});
const submitted = value => ({url: value.url, kind: 'login', username: 'fixture-user', password: 'fixture-password'});
test('submitted credentials are memory-only, wait for the form to disappear and never project a password', () => {
  let time = 1000;
  const manager = new CredentialSubmissions(() => time), page = tab();
  assert.equal(manager.receive(page, submitted(page)), true);
  assert.equal(manager.status(page, [], false, false), null);
  time += 1000;
  assert.equal(manager.status(page, [], true, false), null);
  const pending = manager.status(page, [], false, false);
  assert.equal(pending.username, 'fixture-user'); assert.ok(!JSON.stringify(pending).includes('fixture-password'));
  assert.equal(manager.confirm(page, pending.id, []).password, 'fixture-password');
  manager.clear(page); assert.throws(() => manager.confirm(page, pending.id, []));
});
test('failed login, unchanged saved password, expired attempts, private and other-origin pages never offer saving', () => {
  let time = 1000; const manager = new CredentialSubmissions(() => time), page = tab();
  manager.receive(page, submitted(page)); time += 1000;
  assert.equal(manager.status(page, [], false, true), null); assert.equal(manager.get(page), null);
  manager.receive(page, submitted(page)); time += 1000;
  assert.equal(manager.status(page, [{...submitted(page), url: 'https://accounts.example.org/'}], false, false), null);
  manager.receive(page, submitted(page)); time += 90001;
  assert.equal(manager.status(page, [], false, false), null);
  manager.receive(page, submitted(page)); page.url = 'https://other.example.org/';
  assert.equal(manager.get(page), null);
  page.isPrivate = true; assert.equal(manager.receive(page, submitted(page)), false);
});
test('the monitor never reads on typing, synthetic submissions, disabled capture or failed native validation', () => {
  const listeners = {}, reports = [], reads = [];
  let enabled = true, time = 10000;
  const window = {}; window.top = window;
  const context = vm.createContext({window, location: {protocol: 'https:', href: 'https://accounts.example.org/'},
    document: {visibilityState: 'visible', hasFocus: () => true, addEventListener: (name, fn) => {listeners[name] = fn;}},
    performance: {now: () => time}, Element: class {}});
  const monitor = vm.runInContext(fs.readFileSync(path.join(__dirname, '../shared/credential-monitor.js'), 'utf8'), context);
  monitor(data => reports.push(data), action => {reads.push(action); return action === 'hint' ? {kind: 'login'} : {username: 'u', password: 'p'};}, () => enabled);
  listeners.keydown({isTrusted: true}); assert.deepEqual(reads, []);
  listeners.submit({isTrusted: false, target: {}}); assert.deepEqual(reads, []);
  enabled = false; listeners.submit({isTrusted: true, target: {}}); assert.deepEqual(reads, []);
  enabled = true; time += 3001; listeners.submit({isTrusted: true, target: {}}); assert.deepEqual(reads, []);
  listeners.pointerdown({isTrusted: true}); listeners.submit({isTrusted: true, target: {}});
  assert.deepEqual(reads, ['hint', 'capture']); assert.equal(reports.length, 1);
  listeners.submit({isTrusted: true, target: {}}); assert.equal(reports.length, 1);
});

test('loopback submission candidates preserve the full origin and never reuse another local service record', () => {
  let time = 1000;
  const manager = new CredentialSubmissions(() => time), page = { ...tab(), url: 'http://localhost:3007/login' };
  assert.equal(manager.receive(page, submitted(page)), true); time += 1000;
  const rows = ['http://localhost:3008/', 'https://localhost:3007/', 'http://127.0.0.1:3007/'].map((url, i) => ({
    ...submitted(page), url, id: 'other-local-' + i,
  }));
  const status = manager.status(page, rows, false, false);
  assert.equal(status.origin, 'http://localhost:3007');
  assert.equal(status.previousId, undefined);
  assert.equal(manager.confirm(page, status.id, rows).url, 'http://localhost:3007/');
  page.url = 'http://localhost:3008/success'; assert.equal(manager.get(page), null);
  page.url = 'http://localhost.evil.example/login'; assert.equal(manager.receive(page, submitted(page)), false);
});

test('the submission monitor starts only for HTTPS and literal HTTP loopback pages', () => {
  const source = fs.readFileSync(path.join(__dirname, '../shared/credential-monitor.js'), 'utf8');
  for (const url of ['http://localhost:3007/login', 'http://127.0.0.1:3007/login', 'http://[::1]:3007/login',
    'http://other.example/login', 'http://localhost.evil.example/login', 'http://192.168.0.1/login']) {
    const listeners = {}, reports = [], window = {}; window.top = window;
    const monitor = vm.runInNewContext(source, { URL, window, location: new URL(url),
      document: { visibilityState: 'visible', hasFocus: () => true, addEventListener: (name, fn) => { listeners[name] = fn; } },
      performance: { now: () => 10000 }, Element: class {} });
    monitor(data => reports.push(data), action => action === 'hint' ? { kind: 'login' } : { username: 'u', password: 'p' });
    const allowed = ['localhost', '127.0.0.1', '[::1]'].includes(new URL(url).hostname);
    assert.equal(!!listeners.submit, allowed);
    if (allowed) { listeners.pointerdown({ isTrusted: true }); listeners.submit({ isTrusted: true, target: {} }); }
    assert.equal(reports.length, allowed ? 1 : 0);
  }
});

test('the isolated preload requests a submission monitor for HTTP loopback but not public HTTP or embedded pages', () => {
  const source = fs.readFileSync(path.join(__dirname, '../desktop/page-preload.cjs'), 'utf8').split('// Electron 45')[0];
  for (const url of ['https://accounts.example/login', 'http://localhost:3007/login', 'http://127.0.0.1:3007/login',
    'http://[::1]:3007/login', 'http://accounts.example/login', 'http://localhost.evil.example/login']) {
    for (const embedded of [false, true]) {
      const calls = [], window = {}; window.top = embedded ? {} : window;
      vm.runInNewContext(source, { window, location: new URL(url), require: name => {
        assert.equal(name, 'electron');
        return { ipcRenderer: { on() {}, sendSync: (channel, value) => {
          calls.push({ channel, value });
          return channel === 'mica:credential-monitor' ? { program: 'report({ready:true})', enabled: true } : true;
        } } };
      } });
      const target = new URL(url);
      const allowed = !embedded && (target.protocol === 'https:' || ['localhost', '127.0.0.1', '[::1]'].includes(target.hostname));
      assert.equal(calls.length, allowed ? 2 : 0);
      if (allowed) { assert.equal(calls[0].channel, 'mica:credential-monitor'); assert.equal(calls[1].channel, 'mica:credential-submitted'); }
    }
  }
});
