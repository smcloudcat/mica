// Offline core-loss and startup-reconnect acceptance; never test fixture-node connectivity.
const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const crypto = require('node:crypto');
const http = require('node:http');
const { once } = require('node:events');
const os = require('node:os');
const path = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const exeArg = process.argv.slice(2).find(arg => arg.startsWith('--exe='))?.slice(6);
const output = path.resolve(process.argv.slice(2).find(arg => arg.startsWith('--out='))?.slice(6) || '.workbuddy/proxy-reconnect-proof');
const screenshots = process.argv.includes('--screenshots') ? output : null;
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Run through scripts/run-isolated-desktop.ps1; no GUI test was started on the daily desktop.');
const blockedRoute = 'PROXY 127.0.0.1:1';

async function check(app, profile) {
  assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile, 'Unexpected profile');
  const win = await app.firstWindow();
  win.setDefaultTimeout(10000);
  await win.getByTestId('start-page').waitFor();
  await app.evaluate(({Menu}) => {
    const original = Menu.prototype.popup;
    Menu.prototype.popup = function(options) {
      const item = globalThis.micaRecoveryMoreChoice && this.getMenuItemById('proxy');
      if (!item) return original.call(this,options);
      globalThis.micaRecoveryMoreChoice = false;
      item.click(); options.callback?.();
    };
  });
  const invoke = (action, payload = {}) => win.evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const proxy = async () => (await invoke('snapshot')).proxy;
  const checkPolicy = async expectedRoute => {
    assert.equal((await proxy()).webRtcPolicy, 'disable_non_proxied_udp');
    const observations = await app.evaluate(async ({ webContents }) => {
      const pages = webContents.getAllWebContents().filter(w => w.getURL().startsWith('https://privacy.mica.example/'));
      return Promise.all(pages.map(async wc => ({ persistent: wc.session.isPersistent(), policy: wc.getWebRTCIPHandlingPolicy(),
        route: await wc.session.resolveProxy('https://offline.mica.example/') })));
    });
    assert.equal(observations.length, 2);
    assert.equal(observations.filter(row => row.persistent).length, 1);
    for (const row of observations) {
      assert.equal(row.policy, 'disable_non_proxied_udp');
      assert.equal(row.route, expectedRoute);
    }
  };
  const resolveProxy = () => app.evaluate(({ session }) => session.fromPartition('persist:mica-browser-v1')
    .resolveProxy('https://offline.mica.example/'));
  const connectedRoute = async () => {
    const route = await resolveProxy();
    assert.match(route, /^PROXY 127\.0\.0\.1:\d{4,5}$/);
    assert.notEqual(route, 'PROXY 127.0.0.1:17890');
    await checkPolicy(route);
  };
  const baseline = await resolveProxy();
  const marker = path.join(profile, 'proxy-lock.json');
  async function panel(expected, label) {
    await app.evaluate(() => { globalThis.micaRecoveryMoreChoice = true; });
    await win.getByTestId('more-menu-button').click();
    if (await win.getByTestId('more-proxy').count()) {
      await app.evaluate(() => { globalThis.micaRecoveryMoreChoice = false; });
      await win.getByTestId('more-proxy').click();
    }
    await win.getByTestId('privacy-check').click();
    const results = win.getByTestId('privacy-results');
    await results.waitFor();
    assert.match(await results.innerText(), expected);
    assert.equal(await results.locator('[data-result="warning"]').count(), 0);
    if (screenshots) {
      const window = await app.browserWindow(win);
      for (const [width, height] of [[1230, 930], [632, 560]]) {
        await window.evaluate((w, size) => w.setSize(...size), [width, height]);
        await win.waitForTimeout(300);
        const page = win.getByTestId('panel-page');
        await page.evaluate(el => { el.scrollTop = 0; });
        assert.ok(await page.evaluate(el => el.scrollWidth <= el.clientWidth + 1));
        await win.screenshot({ path: path.join(screenshots, `${label}-${width}.png`) });
        if (width === 632) {
          await results.scrollIntoViewIfNeeded();
          await win.screenshot({ path: path.join(screenshots, `${label}-results.png`) });
        }
      }
    }
    await win.getByTestId('panel-header').getByRole('button', { name: '返回浏览' }).click();
  }
  const direct = await invoke('checkNetworkPrivacy');
  assert.equal(direct.normal, 'system');
  assert.equal(direct.private, 'idle');
  assert.equal(direct.rtc, 'idle');
  assert.ok(!direct.armed && !direct.secureDns && direct.quicOff);
  for (const key of ['proxyKillSwitch', 'proxyDnsProtection']) {
    assert.equal((await invoke('snapshot')).settings[key], true);
    await invoke('settings', { [key]: false });
    assert.equal((await invoke('snapshot')).settings[key], false);
    await invoke('settings', { [key]: true });
  }
  const first = 'Fixture first', second = 'Fixture second';
  // Public IP syntax passes the real node checks. No page or health check connects to the fixture nodes.
  const yaml = `proxies:\n${[first, second].map(name => `  - {name: ${name}, type: trojan, server: 1.1.1.1, port: 443, password: fixture-only}`).join('\n')}`;
  const { id, count } = await invoke('importProfile', { name: 'Offline core recovery', yaml });
  assert.equal(count, 2);
  const core = path.join(profile, 'core');
  let requests = 0;
  const receiver = http.createServer((_req, res) => { requests++; res.end('loopback'); });
  receiver.listen(0, '127.0.0.1');
  await once(receiver, 'listening');
  const local = `http://127.0.0.1:${receiver.address().port}/`;
  const reach = () => app.evaluate(async ({ webContents }, url) => {
    const pages = webContents.getAllWebContents().filter(w => w.getURL().startsWith('https://privacy.mica.example/'));
    return Promise.all(pages.map(async wc => {
      try { return (await (await wc.session.fetch(url, { cache: 'no-store' })).text()) === 'loopback'; }
      catch { return false; }
    }));
  }, local);
  try {
    // Serve both tabs in memory, including all reloads triggered by the real proxy switch.
    await app.evaluate(({ session, app }) => {
      const intercept = ses => ses.protocol.handle('https', () => new Response('<!doctype html><title>Offline</title>', {
        headers: { 'Content-Type': 'text/html', 'Cache-Control': 'no-store' },
      }));
      intercept(session.fromPartition('persist:mica-browser-v1'));
      app.on('session-created', ses => { if (!ses.isPersistent()) intercept(ses); });
    });
    await invoke('navigate', { input: 'https://privacy.mica.example/normal' });
    await invoke('newTab', { isPrivate: true });
    await invoke('navigate', { input: 'https://privacy.mica.example/private' });
    await invoke('switchTab', { id: (await invoke('snapshot')).tabs.find(tab => !tab.isPrivate).id });
    // Capture only the process spawned by this isolated app with its own runtime directory.
    await app.evaluate((_, core) => {
      const children = process.getBuiltinModule('node:child_process');
      const path = process.getBuiltinModule('node:path');
      const original = children.spawn;
      children.spawn = function (command, args, options) {
        const child = original.call(this, command, args, options);
        if (/^mihomo(?:\.exe)?$/.test(path.basename(command)) && args?.[0] === '-d' && args[1] === core) {
          globalThis.micaFixtureCore = child;
          children.spawn = original;
        }
        return child;
      };
    }, core);
    await invoke('connectProxy', { id });
    assert.ok((await proxy()).enabled && (await proxy()).node === first, 'Fixture core did not connect');
    await connectedRoute();
    const connected = await invoke('checkNetworkPrivacy');
    assert.ok(connected.core && connected.armed && connected.secureDns && connected.quicOff);
    assert.equal(connected.rtc, 'restricted');
    assert.equal(connected.normal, 'proxy');
    assert.equal(connected.private, 'proxy');
    assert.ok(!JSON.stringify(connected).includes(first));
    const config = require('js-yaml').load(fs.readFileSync(path.join(core, 'runtime.yaml'), 'utf8'));
    assert.ok(config.dns.enable && config.dns['respect-rules'] && config.dns.nameserver.every(s => s.startsWith('https://')));
    assert.deepEqual(config.dns.fallback, []);
    await assert.rejects(invoke('settings', { dns: '223.5.5.5' }), /MICA_ACTION_ERROR_V1:INVALID_INPUT/);
    await assert.rejects(invoke('settings', { proxyKillSwitch: false }), /MICA_ACTION_ERROR_V1:NETWORK_BLOCKED/);
    await assert.rejects(invoke('importProfile', { url: 'https://127.0.0.1/fixture' }), /MICA_ACTION_ERROR_V1:NETWORK_BLOCKED/);
    await panel(/节点选择一致/, 'connected');
    assert.deepEqual(await reach(), [true, true]);
    assert.equal(requests, 2);
    assert.ok(await app.evaluate(() => {
      const child = globalThis.micaFixtureCore;
      delete globalThis.micaFixtureCore;
      return child?.exitCode === null && child.kill();
    }), 'Expected a running owned core');
    const deadline = Date.now() + 8000;
    for (;;) {
      if ((await proxy()).blocked && (await resolveProxy()) === blockedRoute && !fs.existsSync(path.join(core, 'runtime.yaml'))) break;
      assert.ok(Date.now() < deadline, 'Application did not block both sessions');
      await sleep(125);
    }
    assert.equal((await proxy()).status, '内核已停止');
    await checkPolicy(blockedRoute);
    assert.deepEqual(await reach(), [false, false]);
    assert.equal(requests, 2);
    await win.getByTestId('proxy-lock-banner').waitFor();
    await panel(/已拦截/, 'blocked');
    await assert.rejects(invoke('removeProfile', { id }), /MICA_ACTION_ERROR_V1:NETWORK_BLOCKED/);
    await assert.rejects(invoke('download', { url: local }), /MICA_ACTION_ERROR_V1:NETWORK_BLOCKED/);
    await assert.rejects(invoke('checkUpdate'), /MICA_ACTION_ERROR_V1:NETWORK_BLOCKED/);
    await assert.rejects(invoke('settings', { dns: '223.5.5.5' }), /MICA_ACTION_ERROR_V1:NETWORK_BLOCKED/);
    assert.ok(fs.existsSync(marker));
    await invoke('connectProxy', { id });
    await invoke('selectNode', { node: second });
    assert.ok((await proxy()).enabled && (await proxy()).node === second, 'Recovery or selection failed');
    await connectedRoute();
    assert.deepEqual(await reach(), [true, true]);
    assert.equal(requests, 4);
  } finally {
    receiver.close();
    await invoke('disconnectProxy');
    await invoke('removeProfile', { id });
  }
  assert.equal(await resolveProxy(), baseline);
  await checkPolicy(baseline);
  assert.ok(!fs.existsSync(path.join(core, 'runtime.yaml')), 'Temporary core configuration remains');
  assert.ok(!fs.existsSync(marker));
  const after = await invoke('checkNetworkPrivacy');
  assert.ok(!after.armed && !after.secureDns && after.normal === 'system');
  console.log('MICA_PROXY_CORE_RECOVERY_OK process=owned fallback=blocked loopback=2/0/2 reconnect=true switched=true outbound=untested');
  if (screenshots) console.log('MICA_NETWORK_SCREENSHOTS', screenshots);
}

async function main() {
  const temp = fs.realpathSync(os.tmpdir());
  const profile = fs.mkdtempSync(path.join(temp, 'mica-proxy-recovery-'));
  const executablePath = exeArg ? path.resolve(exeArg) : undefined;
  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.NODE_OPTIONS;
  let app;
  fs.mkdirSync(output, { recursive: true });
  fs.rmSync(path.join(output, 'acceptance.json'), { force: true });
  try {
    const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
      args: [...(executablePath ? [] : [root]), `--user-data-dir=${profile}`, '--disable-renderer-backgrounding',
        '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 25000 });
    const close = async () => { const owned = app; app = null; await owned.close(); };
    const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(
      ([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
    const snapshot = () => invoke('snapshot');
    const ready = async () => {
      assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
      const win = await app.firstWindow();
      win.setDefaultTimeout(10000);
      await win.getByTestId('start-page').waitFor({ timeout: 25000 });
      return win;
    };
    const checkRoutes = async expected => {
      await app.evaluate(({ app }) => app.once('session-created', ses => { globalThis.micaRecoverySession = ses; }));
      await invoke('newTab', { isPrivate: true });
      const result = await invoke('checkNetworkPrivacy');
      assert.equal(result.normal, expected);
      assert.equal(result.private, expected);
      const routes = await app.evaluate(async ({ session }) => Promise.all(
        [session.fromPartition('persist:mica-browser-v1'), globalThis.micaRecoverySession].map(async ses =>
          Promise.all(['http', 'https', 'ws', 'wss'].map(scheme => ses.resolveProxy(`${scheme}://offline.mica.example/`))))));
      for (const rows of routes) {
        assert.equal(new Set(rows).size, 1);
        if (expected === 'blocked') assert.equal(rows[0], blockedRoute);
        else { assert.match(rows[0], /^PROXY 127\.0\.0\.1:\d{4,5}$/); assert.notEqual(rows[0], blockedRoute); }
      }
      assert.equal(routes[0][0], routes[1][0]);
      assert.ok(result.armed && result.secureDns && result.quicOff);
      return result;
    };
    const screenshot = async (win, label) => {
      const window = await app.browserWindow(win);
      for (const [width, height] of [[1230, 930], [632, 640]]) {
        await window.evaluate((w, size) => w.setSize(...size), [width, height]);
        await win.waitForTimeout(300);
        assert.ok(await win.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1));
        assert.ok(await app.evaluate(async ({ BrowserWindow }) => {
          const pixels = (await BrowserWindow.getAllWindows()[0].webContents.capturePage()).toBitmap();
          const colors = new Set();
          for (let i = 0; i + 3 < pixels.length; i += 400) colors.add(pixels.readUInt32LE(i));
          return colors.size > 20;
        }), 'Blank browser panel');
        await win.screenshot({ path: path.join(output, `${label}-${width}.png`) });
      }
    };
    app = await launch();
    await check(app, profile);
    await invoke('settings', { restoreSession: false });
    const { id } = await invoke('importProfile', { name: 'Restart', yaml: 'proxies:\n' + ['Restart first', 'Restart second'].map(name =>
      `  - {name: ${name}, type: trojan, server: 1.1.1.1, port: 443, password: fixture-only}`).join('\n') });
    await invoke('connectProxy', { id });
    await invoke('selectNode', { node: 'Restart second' });
    const expected = { version: 1, enabled: true, profileId: id, node: 'Restart second' };
    const intent = path.join(profile, 'proxy-resume.json'), marker = path.join(profile, 'proxy-lock.json');
    assert.deepEqual(JSON.parse(fs.readFileSync(intent, 'utf8')), expected);
    await close();
    for (let round = 1; round <= 2; round++) {
      app = await launch();
      const restarted = await ready();
      const proxy = (await snapshot()).proxy;
      assert.ok(proxy.enabled && !proxy.blocked && !proxy.connecting);
      assert.equal(proxy.profileId, id); assert.equal(proxy.node, expected.node);
      assert.equal(await restarted.getByTestId('proxy-lock-banner').count(), 0);
      assert.deepEqual(JSON.parse(fs.readFileSync(intent, 'utf8')), expected);
      assert.equal((await checkRoutes('proxy')).core, true);
      if (round === 1) {
        await app.evaluate(({ Menu }) => {
          const original = Menu.prototype.popup;
          Menu.prototype.popup = function(options) {
            const item = this.getMenuItemById('proxy');
            if (!item) return original.call(this, options);
            Menu.prototype.popup = original;
            item.click(); options.callback?.();
          };
        });
        await restarted.getByTestId('more-menu-button').click();
        if (await restarted.getByTestId('more-proxy').count()) await restarted.getByTestId('more-proxy').click();
        await restarted.getByTestId('proxy-status').getByRole('heading', { name: '已连接', exact: true }).waitFor();
        assert.match(await restarted.getByTestId('proxy-status').innerText(), /Restart second/);
        await screenshot(restarted, 'auto-reconnected');
      }
      await close();
    }
    // The fixture remains selected but now has an invalid private destination.
    // Startup must fail before spawning a core or sending any node traffic.
    assert.match(id, /^[a-f0-9-]+$/);
    const fixtureFile = path.join(profile, 'profiles', id + '.json');
    const fixtureText = fs.readFileSync(fixtureFile, 'utf8');
    const fixture = JSON.parse(fixtureText);
    for (const node of fixture.nodes) node.server = '127.0.0.1';
    fs.writeFileSync(fixtureFile, JSON.stringify(fixture));
    app = await launch();
    const restarted = await ready();
    await restarted.getByTestId('proxy-lock-banner').waitFor();
    assert.match((await snapshot()).proxy.status, /自动重连失败/);
    await checkRoutes('blocked');
    assert.ok(!fs.existsSync(path.join(profile, 'core', 'runtime.yaml')));
    await invoke('switchTab', { id: (await snapshot()).tabs.find(tab => !tab.isPrivate).id });
    await screenshot(restarted, 'reconnect-blocked');
    await restarted.getByTestId('proxy-lock-banner').getByRole('button').click();
    const release = restarted.getByTestId('proxy-unlock');
    restarted.once('dialog', dialog => dialog.dismiss());
    await release.click();
    assert.ok(fs.existsSync(marker));
    assert.deepEqual(JSON.parse(fs.readFileSync(intent, 'utf8')), expected);
    restarted.once('dialog', dialog => dialog.accept());
    await release.click();
    await restarted.getByTestId('proxy-status').getByRole('heading', { name: '未连接', exact: true }).waitFor();
    assert.ok(!fs.existsSync(marker));
    assert.deepEqual(JSON.parse(fs.readFileSync(intent, 'utf8')), { version: 1, enabled: false });
    await close();
    app = await launch();
    await ready();
    const disconnected = (await snapshot()).proxy;
    assert.ok(!disconnected.enabled && !disconnected.blocked && !disconnected.connecting);
    assert.equal((await invoke('checkNetworkPrivacy')).normal, 'system');
    assert.ok(!fs.existsSync(path.join(profile, 'core', 'runtime.yaml')) && !fs.existsSync(marker));
    await close();
    fs.writeFileSync(fixtureFile, fixtureText);
    fs.unlinkSync(intent);
    fs.writeFileSync(marker, JSON.stringify({ profileId: id }));
    app = await launch();
    await ready();
    assert.equal((await snapshot()).proxy.node, expected.node);
    assert.equal((await snapshot()).proxy.enabled, true);
    assert.deepEqual(JSON.parse(fs.readFileSync(intent, 'utf8')), expected);
    const info = await app.evaluate(({ app }) => ({ version: app.getVersion(), executable: app.getPath('exe') }));
    const asar = path.join(path.dirname(info.executable), 'resources', 'app.asar');
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({
      ...info, asarSha256: executablePath ? crypto.createHash('sha256').update(fs.readFileSync(asar)).digest('hex') : null,
      coreLossBlocked: true, loopbackGuard: true, webRtcRestricted: true, automaticReconnect: true,
      repeatedColdStart: true, coldStartRounds: 2, lastSuccessfulNode: true, normalPrivateRoutes: true,
      startupFailureBlocked: true, explicitDisconnectStopsReconnect: true, legacyGuardMigration: true,
      nonblankPanel: true, externalNetwork: false, globalInput: false, dailyProfileUsed: false, remoteNodeConnectivity: 'untested',
    }, null, 2));
    console.log('MICA_PROXY_RECONNECT_OK coldStarts=2 lastNode=true failure=blocked explicitOff=no-reconnect legacy=migrated outbound=untested');
  } finally {
    if (app) await app.close();
    const resolved = fs.realpathSync(profile);
    assert.ok(resolved === profile && path.dirname(resolved) === temp && path.basename(resolved).startsWith('mica-proxy-recovery-'), 'Profile cleanup refused');
    fs.rmSync(resolved, { recursive: true, maxRetries: 5, retryDelay: 300 });
  }
}

main().catch(error => { console.error('MICA_PROXY_CORE_RECOVERY_FAILED', error.message); process.exitCode = 1; });
