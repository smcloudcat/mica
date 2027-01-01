const test = require('node:test');
const assert = require('node:assert/strict');
const { Translations, options, texts, result, request, ENDPOINT, LANGUAGES, LIMITS } = require('../desktop/translation.cjs');
const { checkTranslationAsset } = require('../scripts/verify-android.cjs');
const { NativeActionError } = require('../shared/action-errors.cjs');
const url = 'https://news.example.org/story?private=not-forwarded#draft';
const start = { confirmed: true, target: 'zh-CN', scope: 'page', mode: 'bilingual' };
const tick = () => new Promise(resolve => setImmediate(resolve));
async function until(check) {
  for (let i = 0; i < 100; i++) { if (check()) return; await tick(); }
  assert.fail('Translation did not reach its expected state');
}
function harness(fetch, source = ['One', 'Two', 'One']) {
  const commands = [], tab = { id: 'one', url, documentRevision: 1 };
  let current = true;
  const wc = { executeJavaScriptInIsolatedWorld: async (world, [{ code }]) => {
    assert.equal(world, 618);
    const command = JSON.parse(code.slice(code.lastIndexOf(')(') + 2, -1));
    commands.push(command);
    if (command.operation === 'collect') return { texts: source, truncated: false };
    if (command.operation === 'apply') return command.entries.length;
    return true;
  } };
  return { tab, wc, commands, manager: new Translations(fetch), current: () => current, stale() { current = false; } };
}

test('translation requires exact consent, a public HTTPS page and allow-listed modes and languages', () => {
  assert.equal(LANGUAGES.length, 11);
  for (const target of LANGUAGES) assert.deepEqual(options(url, { ...start, target }), { target, scope: 'page', mode: 'bilingual' });
  for (const invalid of [null, false, 'true', 1, undefined]) assert.throws(() => options(url, { ...start, confirmed: invalid }), /确认/);
  for (const invalid of [{ target: 'en&q=private' }, { scope: 'frame' }, { mode: 'html' }])
    assert.throws(() => options(url, { ...start, ...invalid }));
  for (const invalid of ['http://news.example.org', 'https://user:pass@news.example.org', 'https://localhost', 'https://printer',
    'https://127.1', 'https://8.8.8.8', 'https://[::1]', 'https://0x7f000001', 'https://news.example.org.',
    'https://x.internal', 'https://x.local', 'https://a.onion', 'https://a.test', 'https://a.example',
    'https://appassets.androidplatform.net', 'https://sub.appassets.androidplatform.net', 'mica://newtab', 'data:text/plain,a'])
    assert.throws(() => options(invalid, start), invalid);
  assert.deepEqual(options(url, start), { target: 'zh-CN', mode: 'bilingual', scope: 'page' });
});

test('translation bounds every source batch and provider result and treats returned HTML as text', () => {
  assert.equal(LIMITS.segments, 160); assert.equal(LIMITS.characters, 40000);
  assert.equal(texts({ texts: Array(160).fill('a'.repeat(250)), truncated: true }).texts.length, 160);
  for (const invalid of [null, {}, { texts: ['x'], truncated: 1 }, { texts: [1], truncated: false },
    { texts: [' '], truncated: false }, { texts: Array(161).fill('a'), truncated: false },
    { texts: ['a'.repeat(1201)], truncated: false }, { texts: Array(40).fill('a'.repeat(1001)), truncated: false }])
    assert.throws(() => texts(invalid));
  assert.equal(result('[[["Hello ","a"],["world","b"]],null,"en"]'), 'Hello world');
  assert.equal(result('[[["<script>never executed</script>","a"]]]'), '<script>never executed</script>');
  for (const invalid of ['', '{}', '[]', '[[]]', '[[[null]]]', '[[[12]]]', '[[[" "]]]', 'x'.repeat(131073), JSON.stringify([[['x'.repeat(6001)]]])])
    assert.throws(() => result(invalid));
});

test('translation POST contains text only and omits page URLs, credentials, redirects and cache', async () => {
  let calls = 0;
  const signal = new AbortController().signal;
  const session = { fetch: async (endpoint, options) => {
    calls++;
    assert.equal(endpoint, ENDPOINT);
    assert.equal(options.method, 'POST'); assert.equal(options.redirect, 'error');
    assert.equal(options.credentials, 'omit'); assert.equal(options.cache, 'no-store'); assert.equal(options.signal, signal);
    assert.deepEqual(Object.fromEntries(new URLSearchParams(options.body)), { sl: 'auto', tl: 'en', q: 'A private-looking string, explicitly confirmed' });
    assert.doesNotMatch(JSON.stringify(options), /not-forwarded|Referer|Cookie|Authorization/);
    return new Response('[[["Translated","Source"]]]', { headers: { 'Content-Type': 'application/json' } });
  } };
  assert.equal(await request(session, 'A private-looking string, explicitly confirmed', 'en', signal), 'Translated');
  assert.equal(calls, 1);
  for (const response of [new Response('', { status: 429 }), new Response('x', { headers: { 'content-length': '131073' } }),
    new Response('x'.repeat(131073))]) await assert.rejects(request({ fetch: async () => response }, 'a', 'en', signal));
});

test('translation jobs deduplicate text, stay on the original page and can restore', async () => {
  const sent = [];
  const h = harness(async (text, target) => { sent.push({ text, target }); return 'Translated ' + text; });
  assert.deepEqual(h.manager.status(h.tab), { status: 'idle' });
  assert.equal(sent.length, 0);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => h.manager.status(h.tab).status === 'done');
  assert.deepEqual(sent, [{ text: 'One', target: 'zh-CN' }, { text: 'Two', target: 'zh-CN' }]);
  assert.equal(h.manager.status(h.tab).completed, 3);
  assert.equal(h.manager.status(h.tab).applied, 3);
  assert.equal(h.tab.url, url);
  assert.equal(h.commands.filter(row => row.operation === 'apply').flatMap(row => row.entries).length, 3);
  assert.deepEqual(await h.manager.restore(h.tab, h.wc, h.current), { status: 'idle' });
  assert.equal(h.commands.at(-1).operation, 'restore');
});

test('translation cancellation aborts both concurrent requests and never starts a queued request', async () => {
  const signals = [];
  const h = harness((_text, _target, signal) => {
    signals.push(signal);
    return new Promise((_, reject) => signal.addEventListener('abort', () => reject(new Error('private provider error')), { once: true }));
  }, ['One', 'Two', 'Three', 'Four']);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => signals.length === 2);
  h.manager.cancelAll();
  await tick();
  assert.ok(signals.every(signal => signal.aborted));
  assert.equal(signals.length, 2);
  assert.equal(h.manager.status(h.tab).status, 'cancelled');
  assert.equal(h.commands.filter(row => row.operation === 'apply').length, 0);
});

test('late responses from retired documents cannot update a new page or expose provider errors', async () => {
  let resolve;
  const h = harness(() => new Promise(done => { resolve = done; }), ['One']);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => !!resolve);
  h.stale(); resolve('A late response');
  await until(() => h.manager.status(h.tab).status === 'cancelled');
  assert.equal(h.commands.filter(row => row.operation === 'apply').length, 0);
  h.tab.documentRevision++;
  assert.deepEqual(h.manager.status(h.tab), { status: 'idle' });
  const failed = harness(async () => { throw new Error('SECRET page text and response body'); });
  await failed.manager.start(failed.tab, failed.wc, start, failed.current);
  await until(() => failed.manager.status(failed.tab).status === 'error');
  assert.doesNotMatch(JSON.stringify(failed.manager.status(failed.tab)), /SECRET|response body/);
});

test('selection translation returns plain text to browser chrome and does not modify the page', async () => {
  const h = harness(async () => '<img src=x onerror=alert(1)>', ['A selection']);
  await h.manager.start(h.tab, h.wc, { ...start, scope: 'selection' }, h.current);
  await until(() => h.manager.status(h.tab).status === 'done');
  assert.equal(h.manager.status(h.tab).text, '<img src=x onerror=alert(1)>');
  assert.equal(h.manager.status(h.tab).applied, 0);
  assert.equal(h.commands.filter(row => row.operation === 'apply').length, 0);
});

test('Android packages exactly one matching built-in translation script', async () => {
  const source = Buffer.from('bundled translation fixture');
  const entry = (bytes = source) => ({ path: 'assets/translation-page.js', uncompressedSize: bytes.length, buffer: async () => bytes });
  assert.equal(await checkTranslationAsset([entry()], source), true);
  for (const entries of [[], [entry(), entry()], [entry(Buffer.from('old script'))]])
    await assert.rejects(checkTranslationAsset(entries, source));
  for (const name of ['credential-monitor.js', 'credential-form.js']) {
    const bytes = Buffer.from('local fixture'), script = {path: 'assets/' + name, uncompressedSize: bytes.length, buffer: async () => bytes};
    assert.equal(await checkTranslationAsset([script], bytes, name), true);
    await assert.rejects(checkTranslationAsset([], bytes, name));
  }
});

test('missing consent never reads the page and overlapping restore/start is rejected', async () => {
  const h = harness(async () => 'A translation', ['One']);
  assert.throws(() => h.manager.start(h.tab, h.wc, { ...start, confirmed: false }, h.current));
  assert.equal(h.commands.length, 0);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => h.manager.status(h.tab).status === 'done');
  let release;
  const normal = h.wc.executeJavaScriptInIsolatedWorld;
  h.wc.executeJavaScriptInIsolatedWorld = async (...args) => {
    if (args[1][0].code.includes('"operation":"restore"')) return new Promise(resolve => { release = resolve; });
    return normal(...args);
  };
  const restoring = h.manager.restore(h.tab, h.wc, h.current);
  await until(() => !!release);
  await assert.rejects(h.manager.start(h.tab, h.wc, start, h.current), /正在处理/);
  release(true); await restoring;
  assert.deepEqual(h.manager.status(h.tab), { status: 'idle' });
});

test('an old extraction finishing late cannot cancel its replacement job', async () => {
  let releaseOld, releaseNew;
  const h = harness(() => new Promise(resolve => { releaseNew = resolve; }), ['Replacement']);
  const normal = h.wc.executeJavaScriptInIsolatedWorld;
  let first = true;
  h.wc.executeJavaScriptInIsolatedWorld = async (...args) => {
    if (first && args[1][0].code.includes('"operation":"collect"')) {
      first = false;
      return new Promise(resolve => { releaseOld = resolve; });
    }
    return normal(...args);
  };
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => !!releaseOld);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => !!releaseNew);
  releaseOld({ texts: ['Retired'], truncated: false }); await tick(); await tick();
  assert.equal(h.manager.status(h.tab).status, 'translating');
  releaseNew('Replacement translation');
  await until(() => h.manager.status(h.tab).status === 'done');
  assert.equal(h.manager.status(h.tab).completed, 1);
});

test('cancelling during a delayed restore prevents the pending start from reading or sending text', async () => {
  let sent = 0;
  const h = harness(async () => { sent++; return 'Translated'; }, ['One']);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => h.manager.status(h.tab).status === 'done');
  let release;
  const normal = h.wc.executeJavaScriptInIsolatedWorld;
  h.wc.executeJavaScriptInIsolatedWorld = async (...args) => {
    if (args[1][0].code.includes('"operation":"restore"')) return new Promise(resolve => { release = resolve; });
    return normal(...args);
  };
  const pending = h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => !!release);
  h.manager.cancelAll(); release(true);
  await assert.rejects(pending, /重新确认/);
  assert.equal(sent, 1);
  assert.equal(h.commands.filter(row => row.operation === 'collect').length, 1);
});

test('task failures contain stable codes only, preserving timeout, blocked routes and provider rejection', async () => {
  for (const code of ['TIMEOUT', 'NETWORK_BLOCKED', 'NETWORK_FAILED', 'PERMISSION_DENIED', 'CAPACITY_EXCEEDED']) {
    const h = harness(async () => { throw new NativeActionError(code, 'SECRET https://private.invalid/provider'); }, ['One']);
    await h.manager.start(h.tab, h.wc, start, h.current);
    await until(() => h.manager.status(h.tab).status === 'error');
    assert.deepEqual(h.manager.status(h.tab).error, { version: 1, code });
    assert.doesNotMatch(JSON.stringify(h.manager.status(h.tab)), /SECRET|private\.invalid|stack|retryable/);
  }
});

test('malformed page application acknowledgements cannot be reported as a completed translation', async () => {
  for (const ack of [null, false, '1', -1, 1.5, 2, { applied: 1 }]) {
    const h = harness(async () => 'Translated', ['One']);
    const original = h.wc.executeJavaScriptInIsolatedWorld;
    h.wc.executeJavaScriptInIsolatedWorld = async (...args) => args[1][0].code.includes('"operation":"apply"') ? ack : original(...args);
    await h.manager.start(h.tab, h.wc, start, h.current);
    await until(() => ['done', 'error'].includes(h.manager.status(h.tab).status));
    assert.equal(h.manager.status(h.tab).status, 'error');
    assert.deepEqual(h.manager.status(h.tab).error, { version: 1, code: 'INVALID_INPUT' });
    assert.equal(h.manager.status(h.tab).completed, 0);
  }
});

test('failed original-text acknowledgement retains the restorable job and requires an explicit retry', async () => {
  const h = harness(async () => 'Translated', ['One']);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => h.manager.status(h.tab).status === 'done');
  const original = h.wc.executeJavaScriptInIsolatedWorld;
  h.wc.executeJavaScriptInIsolatedWorld = async (...args) => args[1][0].code.includes('"operation":"restore"') ? false : original(...args);
  await assert.rejects(h.manager.restore(h.tab, h.wc, h.current), error => error.code === 'INVALID_INPUT');
  assert.notDeepEqual(h.manager.status(h.tab), { status: 'idle' });
  h.wc.executeJavaScriptInIsolatedWorld = original;
  assert.deepEqual(await h.manager.restore(h.tab, h.wc, h.current), { status: 'idle' });
});

test('translation HTTP failures do not read provider bodies and have stable auth, limit and network causes', async () => {
  for (const [status, code] of [[401, 'PERMISSION_DENIED'], [403, 'PERMISSION_DENIED'], [429, 'CAPACITY_EXCEEDED'], [503, 'NETWORK_FAILED']]) {
    let read = false;
    const response = new Response('SECRET provider body', { status });
    response.text = async () => { read = true; throw new Error('Do not read provider failures'); };
    await assert.rejects(request({ fetch: async () => response }, 'One', 'en', new AbortController().signal), error => error.code === code);
    assert.equal(read, false);
  }
});

test('a timeout keeps acknowledged partial progress and an explicit restore does not replay provider requests', async () => {
  let failSecond, calls = 0;
  const h = harness(async text => {
    calls++;
    if (text === 'Two') return new Promise((_, reject) => { failSecond = reject; });
    return 'Translated ' + text;
  }, ['One', 'Two', 'One']);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => !!failSecond && h.manager.status(h.tab).completed === 2);
  failSecond(new NativeActionError('TIMEOUT', 'SECRET'));
  await until(() => h.manager.status(h.tab).status === 'error');
  const failed = h.manager.status(h.tab);
  assert.equal(failed.total, 3); assert.equal(failed.completed, 2); assert.equal(failed.applied, 2);
  assert.deepEqual(failed.error, { version: 1, code: 'TIMEOUT' });
  assert.equal(calls, 2);
  await h.manager.restore(h.tab, h.wc, h.current); assert.equal(calls, 2);
});

test('the provider timeout abort reason remains TIMEOUT instead of becoming a generic network failure', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const h = harness((_text, _target, signal) => new Promise((_, reject) => {
    signal.addEventListener('abort', () => reject(new Error('aborted')), { once: true });
  }), ['One']);
  await h.manager.start(h.tab, h.wc, start, h.current);
  await until(() => h.manager.status(h.tab).status === 'translating');
  t.mock.timers.tick(20000);
  await until(() => h.manager.status(h.tab).status === 'error');
  assert.deepEqual(h.manager.status(h.tab).error, { version: 1, code: 'TIMEOUT' });
});
