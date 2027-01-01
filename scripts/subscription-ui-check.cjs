// Exercise URL import in an isolated Electron profile, with an in-memory HTTPS response only.
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const option = name => process.argv.slice(2).find(arg => arg.startsWith(`--${name}=`))?.slice(name.length + 3);
const url = 'https://1.1.1.1/mica-offline-fixture'; // Literal IP: no DNS. HTTPS is stubbed before entering it.
const password = 'local-fixture-only';
const list = [1, 2, 3].map(n => `trojan://fixture@node${n}.example:443#Fixture${n}`).join('\n');
const iv = crypto.randomBytes(16);
const cipher = crypto.createCipheriv('aes-128-cbc', crypto.createHash('md5').update(password).digest(), iv);
const body = Buffer.concat([iv, cipher.update(Buffer.from(list).toString('base64')), cipher.final()]).toString('base64');
assert.ok(body.length >= 200, 'Fixture must trigger the legacy Base64 guard');

async function check(app, profile, legacy) {
  const info = await app.evaluate(({ app }) => ({ dir: app.getPath('userData'), version: app.getVersion() }));
  assert.equal(path.resolve(info.dir), profile, 'Unexpected profile directory');
  const page = await app.firstWindow();
  page.setDefaultTimeout(10000);
  await page.getByTestId('start-page').waitFor();
  await app.evaluate((_, { url, body }) => {
    const https = process.getBuiltinModule('node:https');
    const { PassThrough } = process.getBuiltinModule('node:stream');
    const { EventEmitter } = process.getBuiltinModule('node:events');
    globalThis.micaFixtureRequests = 0;
    https.get = (target, options, callback) => {
      if (target.href !== url) throw new Error('Unexpected fixture request');
      globalThis.micaFixtureRequests++;
      const response = new PassThrough();
      response.statusCode = 200;
      response.headers = { 'content-type': 'text/plain', 'content-length': String(body.length) };
      setImmediate(() => { callback(response); response.end(body); });
      return new EventEmitter();
    };
  }, { url, body });

  const profiles = () => page.evaluate(async () => (await window.mica.invoke('snapshot')).profiles);
  const submit = page.locator('.proxy-form-card form button.primary');
  const secret = page.getByTestId('subscription-secret');
  const format = page.getByLabel('订阅格式');
  async function open() {
    await page.getByTestId('proxy-import-toggle').click();
    await page.locator('.proxy-form-card input[type=url]').fill(url);
  }
  async function rejected(message) {
    await submit.click();
    await page.getByTestId('action-error').filter({ hasText: message }).waitFor();
    assert.equal((await profiles()).length, 0);
  }
  await page.getByTestId('more-menu-button').click();
  await page.getByTestId('more-proxy').click();
  await open();
  if (legacy) {
    assert.equal(await format.count(), 0);
    await rejected('该订阅返回 Base64 格式；暂时只支持原始 Clash YAML');
    console.log(`MICA_LEGACY_SUBSCRIPTION_REPRODUCED version=${info.version} network=fixture`);
    return;
  }

  assert.deepEqual(await format.locator('option').evaluateAll(items => items.map(i => i.value)), ['auto', 'base64', 'aes', 'age']);
  await rejected('需要解密密码');
  await format.selectOption('aes');
  await secret.fill('wrong-fixture-password');
  await rejected('订阅解密失败');
  assert.equal(await secret.inputValue(), '');
  for (const mode of ['aes', 'auto']) {
    if (mode === 'auto') await open();
    assert.equal(await format.inputValue(), mode);
    await secret.fill(password);
    await submit.click();
    await page.locator('.profile-card').waitFor();
    const items = await profiles();
    assert.equal(items.length, 1);
    assert.equal(items[0].count, 3);
    const id = items[0].id;
    const file = path.join(profile, 'profiles', id + '.json');
    const stored = fs.readFileSync(file, 'utf8');
    for (const value of [password, url, body]) assert.ok(!stored.includes(value) && !JSON.stringify(items).includes(value));
    await page.evaluate(id => window.mica.invoke('removeProfile', { id }), id);
    assert.equal(fs.existsSync(file), false);
  }
  assert.equal(await app.evaluate(() => globalThis.micaFixtureRequests), 4);
  console.log(`MICA_SUBSCRIPTION_URL_OK version=${info.version} network=fixture modes=aes,auto rejected=2 nodes=3`);
}

async function run(exe, legacy) {
  const temp = fs.realpathSync(os.tmpdir());
  const profile = fs.mkdtempSync(path.join(temp, 'mica-subscription-ui-'));
  const executablePath = exe ? path.resolve(exe) : undefined;
  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.NODE_OPTIONS;
  let app;
  try {
    app = await _electron.launch({ executablePath, cwd: exe ? path.dirname(executablePath) : root, env,
      args: [...(exe ? [] : [root]), `--user-data-dir=${profile}`], timeout: 25000 });
    await check(app, profile, legacy);
  } finally {
    if (app) await app.close();
    const actual = fs.realpathSync(profile);
    assert.ok(actual === profile && path.dirname(actual) === temp && path.basename(actual).startsWith('mica-subscription-ui-'), 'Profile cleanup refused');
    fs.rmSync(actual, { recursive: true, maxRetries: 5, retryDelay: 300 });
  }
}

async function main() {
  if (option('legacy')) await run(option('legacy'), true);
  await run(option('exe'), false);
}

main().catch(error => { console.error('MICA_SUBSCRIPTION_URL_FAILED', error.message); process.exitCode = 1; });
