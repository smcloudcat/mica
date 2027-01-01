// Offline proxy action acceptance: private desktop, disposable profile, owned local core only.
const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { _electron } = require('playwright');
const root = path.resolve(__dirname, '..');
const arg = name => process.argv.slice(2).find(value => value.startsWith(name + '='))?.slice(name.length + 1);
const executablePath = arg('--exe') ? path.resolve(arg('--exe')) : undefined;
const output = path.resolve(arg('--out') || '.workbuddy/proxy-actions-source');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; daily-desktop GUI testing is refused.');
const digest = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
async function main() {
  assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Keep successful evidence unchanged');
  fs.mkdirSync(output, { recursive: true });
  const temp = fs.realpathSync(os.tmpdir()), profile = fs.mkdtempSync(path.join(temp, 'mica-proxy-actions-'));
  const images = {}; let app;
  const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
    args: [...(executablePath ? [] : [root]), `--user-data-dir=${profile}`, '--disable-renderer-backgrounding',
      '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 30000 });
  const close = async () => { const owned = app; app = null; await owned.close(); };
  const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(
    ([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const snapshot = () => invoke('snapshot');
  const until = async (check, message) => {
    const end = Date.now() + 18000;
    while (Date.now() < end) { if (await check()) return; await new Promise(resolve => setTimeout(resolve, 80)); }
    throw new Error(message);
  };
  const ready = async () => {
    assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
    const page = await app.firstWindow(); page.setDefaultTimeout(15000);
    await page.getByTestId('start-page').waitFor({ timeout: 25000 });
    await app.evaluate(({ BrowserWindow, Menu }) => {
      const win = BrowserWindow.getAllWindows()[0]; win.setMinimumSize(320, 480); win.setSize(1230, 930);
      const popup = Menu.prototype.popup;
      Menu.prototype.popup = function(options) {
        if (!globalThis.micaProxyMenu) return popup.call(this, options);
        globalThis.micaProxyMenu = false; const item = this.getMenuItemById('proxy');
        if (!item) throw new Error('Missing fixture proxy menu'); item.click(); options.callback?.();
      };
      globalThis.micaProxyFixture = { mode: 'ok', entered: false, released: null, gate: null, starts: 0, core: null, cancelledBody: 0 };
      const children = process.getBuiltinModule('node:child_process'), spawn = children.spawn;
      children.spawn = function(command, args, options) {
        const child = spawn.call(this, command, args, options);
        if (/(?:^|[\\/])mihomo(?:\.exe)?$/.test(command)) {
          const state = globalThis.micaProxyFixture; state.starts++; state.core = child;
        }
        return child;
      };
      const fetch = globalThis.fetch;
      globalThis.fetch = async function(url, options) {
        const parsed = new URL(url), state = globalThis.micaProxyFixture;
        if (parsed.hostname !== '127.0.0.1') throw new Error('External fixture request refused');
        if (parsed.pathname === '/version' && state.mode === 'delay') { state.entered = true; await state.gate; }
        if (parsed.pathname === '/proxies/Mica' && options?.method === 'PUT') {
          if (state.mode === 'timeout') throw new Error('SECRET local controller timeout');
          if (state.mode === 'failure') return { ok: false, status: 503, body: { cancel: async () => { state.cancelledBody++; } },
            json() { throw new Error('Error body must not be read'); } };
        }
        return fetch.call(this, url, options);
      };
    });
    return page;
  };
  const mode = value => app.evaluate((_, mode) => {
    const state = globalThis.micaProxyFixture; state.mode = mode; state.entered = false;
    if (mode === 'delay') state.gate = new Promise(resolve => { state.released = resolve; });
  }, value);
  const open = async page => {
    await app.evaluate(() => { globalThis.micaProxyMenu = true; }); await page.getByTestId('more-menu-button').click();
    const fallback = page.getByTestId('more-proxy');
    if (await fallback.isVisible()) { await app.evaluate(() => { globalThis.micaProxyMenu = false; }); await fallback.click(); }
    await page.getByTestId('proxy-status').waitFor();
  };
  const error = async (page, code) => {
    await page.getByTestId('proxy-error-code').filter({ hasText: code }).waitFor();
    assert.doesNotMatch(await page.getByTestId('proxy-action-error').innerText(), /SECRET|Error invoking|127\.0\.0\.1|Bearer/);
  };
  const blocked = async () => {
    await until(async () => (await snapshot()).proxy.blocked === true, 'Missing fail-closed state');
    const report = await invoke('checkNetworkPrivacy');
    assert.equal(report.normal, 'blocked'); assert.equal(report.private, 'blocked');
    assert.ok(!fs.existsSync(path.join(profile, 'core/runtime.yaml')));
    const routes = await app.evaluate(async ({ session }) => session.fromPartition('persist:mica-browser-v1').resolveProxy('https://offline.invalid/'));
    assert.equal(routes, 'PROXY 127.0.0.1:1');
  };
  const connected = async node => {
    await until(async () => { const value = (await snapshot()).proxy; return value.enabled && value.node === node; }, 'Wrong committed node');
    const report = await invoke('checkNetworkPrivacy'); assert.equal(report.normal, 'proxy'); assert.equal(report.private, 'proxy'); assert.equal(report.core, true);
  };
  const capture = async (page, label, target = 'proxy-action-error') => {
    const win = await app.browserWindow(page);
    for (const [width, height] of [[1230, 930], [390, 844]]) {
      await win.evaluate((win, size) => win.setSize(...size), [width, height]);
      await page.getByTestId(target).scrollIntoViewIfNeeded(); await page.waitForTimeout(200);
      assert.ok(await page.getByTestId('panel-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
      const nonblank = await app.evaluate(async ({ BrowserWindow }) => {
        const bitmap = (await BrowserWindow.getAllWindows()[0].webContents.capturePage()).getBitmap();
        let min = 255, max = 0; for (let i = 0; i < bitmap.length; i += 16) { min = Math.min(min, bitmap[i]); max = Math.max(max, bitmap[i]); }
        return max - min > 60;
      });
      assert.ok(nonblank, 'Blank proxy panel'); const name = `${label}-${width}.png`, file = path.join(output, name);
      await page.screenshot({ path: file }); images[name] = digest(file);
    }
    await win.evaluate(win => win.setSize(1230, 930));
  };
  try {
    app = await launch(); let page = await ready();
    const initial = await snapshot(); assert.deepEqual(initial.build, JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'))));
    await invoke('settings', { restoreSession: false });
    const normal = initial.activeId; await invoke('newTab', { isPrivate: true }); await invoke('switchTab', { id: normal });
    const { id } = await invoke('importProfile', { name: 'Offline proxy actions', yaml: 'proxies:\n' + ['First', 'Second'].map(name =>
      `  - {name: ${name}, type: http, server: 1.1.1.1, port: 443}`).join('\n') });
    await open(page); await mode('timeout'); await page.getByTestId('proxy-connect').click(); await error(page, 'TIMEOUT'); await blocked();
    await capture(page, 'proxy-timeout');
    const before = await app.evaluate(() => globalThis.micaProxyFixture.starts); await invoke('snapshot'); await invoke('checkNetworkPrivacy');
    await page.waitForTimeout(300); assert.equal(await app.evaluate(() => globalThis.micaProxyFixture.starts), before);
    assert.equal(await page.getByTestId('proxy-action-error').count(), 1);
    await mode('ok'); await page.getByTestId('proxy-retry').click(); await connected('First');
    await mode('failure'); await page.getByLabel('切换节点').selectOption('Second'); await error(page, 'NETWORK_FAILED'); await blocked();
    assert.match(await page.getByTestId('proxy-action-error').innerText(), /目标节点：Second/);
    assert.equal(JSON.parse(fs.readFileSync(path.join(profile, 'proxy-resume.json'))).node, 'First');
    assert.ok(await app.evaluate(() => globalThis.micaProxyFixture.cancelledBody > 0));
    await capture(page, 'proxy-switch-failed');
    await mode('ok'); await page.getByTestId('proxy-retry').click(); await connected('Second');
    await page.getByTestId('proxy-action-error').waitFor({ state: 'hidden' });
    await mode('delay'); await page.getByLabel('切换节点').selectOption('First');
    await until(() => app.evaluate(() => globalThis.micaProxyFixture.entered), 'Core barrier not entered');
    const starts = await app.evaluate(() => globalThis.micaProxyFixture.starts);
    await page.getByTestId('proxy-cancel').click();
    assert.deepEqual(JSON.parse(fs.readFileSync(path.join(profile, 'proxy-resume.json'))), { version: 1, enabled: false });
    await capture(page, 'proxy-cancelling', 'proxy-status');
    await mode('ok'); await app.evaluate(() => globalThis.micaProxyFixture.released());
    await page.getByTestId('proxy-cancel').waitFor({ state: 'hidden' }); await blocked();
    assert.equal(await app.evaluate(() => globalThis.micaProxyFixture.starts), starts);
    assert.equal(await page.getByTestId('proxy-action-error').count(), 0);
    assert.equal(await app.evaluate(() => {
      const core = globalThis.micaProxyFixture.core; return !!core && (core.exitCode !== null || core.signalCode !== null);
    }), true, 'The owned candidate must have exited');
    await capture(page, 'proxy-cancelled', 'proxy-status');
    const expected = { version: 1, enabled: false }; await close();
    for (let round = 1; round <= 2; round++) {
      app = await launch(); page = await ready();
      assert.deepEqual(JSON.parse(fs.readFileSync(path.join(profile, 'proxy-resume.json'))), expected);
      assert.equal((await snapshot()).proxy.blocked, true); assert.equal(await app.evaluate(() => globalThis.micaProxyFixture.starts), 0);
      assert.ok(!fs.existsSync(path.join(profile, 'core/runtime.yaml')));
      if (round === 1) await close();
    }
    const coldNormal = (await snapshot()).activeId;
    await invoke('newTab', { isPrivate: true }); await invoke('switchTab', { id: coldNormal });
    await open(page); await page.getByTestId('proxy-connect').click(); await connected('Second');
    assert.equal((await snapshot()).profiles.find(row => row.id === id).selected, 'Second');
    await invoke('disconnectProxy'); await invoke('removeProfile', { id });
    const result = { at: new Date().toISOString(), version: initial.version, buildId: initial.build.id, sourceSha256: initial.build.sourceSha256,
      executable: executablePath || null, asarSha256: executablePath ? digest(path.join(path.dirname(executablePath), 'resources/app.asar')) : null,
      buildIdentity: true, proxyErrorCodes: true, timeoutRetry: true, exactNodeRetry: true, lastSuccessPreserved: true,
      unreadErrorBody: true, unrelatedSuccessPreservesError: true, lateCancellation: true, cancellationRemainsBlocked: true,
      cancelStopsReconnect: true, normalPrivateRoutes: true, repeatedColdStart: true, coldStartRounds: 2, nonblankPanel: true, images,
      externalNetwork: false, globalInput: false, dailyProfileUsed: false, remoteNodeConnectivity: 'untested' };
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify(result, null, 2), { flag: 'wx' });
    console.log('MICA_PROXY_ACTIONS_OK codes=stable retry=exact cancel=blocked late=ignored coldStarts=2 outbound=untested');
  } finally {
    if (app) { await app.evaluate(() => globalThis.micaProxyFixture?.released?.()).catch(() => {}); await close(); }
    const owned = fs.realpathSync(profile); assert.equal(path.dirname(owned), temp); assert.ok(path.basename(owned).startsWith('mica-proxy-actions-'));
    fs.rmSync(owned, { recursive: true, force: true });
  }
}
main().catch(error => { console.error('MICA_PROXY_ACTIONS_FAILED', error.message); process.exitCode = 1; });
