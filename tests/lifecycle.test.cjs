const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { DownloadManager } = require('../desktop/downloads.cjs');
const vm = require('node:vm');
const { EventEmitter } = require('node:events');
const { createRequire } = require('node:module');
const mainFile = path.resolve(__dirname, '../desktop/main.cjs');
const mainRequire = createRequire(mainFile);

// Run production lifecycle functions without Electron, real profiles or network.
function desktopHarness(t, { ownsProfile = true, coreAvailable = true, timers = { setTimeout, clearTimeout }, logger = console, https, onView, spawn, fetch, net, scriptStorageLimit } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-lifecycle-unit-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  let startup, createdViews = 0;
  const app = new EventEmitter();
  app.switches = new Set();
  app.commandLine = { appendSwitch: name => app.switches.add(name), hasSwitch: name => app.switches.has(name) };
  app.configureHostResolver = options => { app.resolver = options; };
  app.pathReads = 0;
  app.quitCalls = 0;
  app.requestSingleInstanceLock = () => ownsProfile;
  app.quit = () => { app.quitCalls++; };
  app.getPath = () => { app.pathReads++; return dir; };
  app.getVersion = () => '0.2.1';
  app.whenReady = () => ({ then(fn) { startup = fn; } });
  const sessions = [];
  const session = {
    fromPartition() {
      const calls = [];
      const group = Object.assign(new EventEmitter(), {
        calls, isPersistent: () => false, setPermissionCheckHandler() {}, setPermissionRequestHandler() {},
        webRequest: { onBeforeRequest(filter, cb) { this.filter = filter; this.handle = cb; } },
        setProxy(config) { this.route = config; }, clearHostResolverCache() { calls.push('dns'); },
        async resolveProxy() { return this.route.proxyRules?.replace('http://', 'PROXY ') || 'DIRECT'; },
        clearData() { calls.push('data'); }, clearAuthCache() { calls.push('auth'); },
        closeAllConnections() { calls.push('connections'); },
      });
      sessions.push(group);
      return group;
    },
  };
  class FakeContents extends EventEmitter {
    constructor() { super(); this.url = ''; this.closed = false; }
    focus() {}
    setWindowOpenHandler() {}
    isDestroyed() { return this.closed; }
    getURL() { return this.url; }
    setWebRTCIPHandlingPolicy(value) { this.rtcPolicy = value; }
    getWebRTCIPHandlingPolicy() { return this.rtcPolicy || 'default'; }
    getTitle() { return 'Lifecycle fixture'; }
    send(channel, data) { this.emit('sent', channel, data); }
    isLoadingMainFrame() { return false; }
    getZoomFactor() { return this.factor ?? 1; }
    setZoomFactor(factor) { this.factor = factor; }
    findInPage(query, options) { this.query = query; this.options = options; return this.request = (this.request || 0) + 1; }
    stopFindInPage(action) { this.lastStop = action; this.query = ''; }
    stop() {}
    reloadIgnoringCache() { this.reloads = (this.reloads || 0) + 1; }
    closeDevTools() {}
    close() { this.closed = true; }
    loadURL(url) { this.policyAtLoad = this.getWebRTCIPHandlingPolicy(); this.url = url;
      this.mainFrame = { url, origin: new URL(url).origin }; return Promise.resolve(); }
    executeJavaScript(code) { return Promise.resolve(this.jsHook ? this.jsHook(code) : null); }
  }
  class FakeView {
    constructor() { createdViews++; this.webContents = new FakeContents(); onView?.(this.webContents); }
    setBackgroundColor() {}
    getBounds() { return this.bounds || { x: 0, y: 0, width: 0, height: 0 }; }
    setBounds(bounds) { this.bounds = bounds; this.layoutCount = (this.layoutCount || 0) + 1; }
  }
  const clipboard = { text: '', writeText(value) { this.text = value; } };
  const dialog = { nextResponse: 1, calls: [], savePath: null, openPath: null,
    async showMessageBox(...args) { this.calls.push(args.at(-1)); return { response: this.nextResponse }; },
    async showSaveDialog() { return this.savePath ? { canceled: false, filePath: this.savePath } : { canceled: true, filePath: '' }; },
    async showOpenDialog() { return this.openPath ? { canceled: false, filePaths: [this.openPath] } : { canceled: true, filePaths: [] }; } };
  const shell = { opened: [], async openExternal(url) { this.opened.push(url); } };
  const safeStorage = {
    isEncryptionAvailable: () => true,
    encryptString: value => Buffer.from(value, 'utf8'),
    decryptString: buffer => buffer.toString('utf8'),
  };
  const context = {
    require(name) {
      if (name === 'node:fs') return { ...fs, existsSync(file) {
        if (file === path.resolve(path.dirname(mainFile), '../resources/mihomo/windows/mihomo.exe')) return coreAvailable;
        return fs.existsSync(file);
      } };
      if (name === 'node:https' && https) return https;
      if (name === 'node:child_process' && spawn) return { ...mainRequire(name), spawn };
      if (name === 'node:net' && net) return net;
      if (name === '../shared/userscripts.cjs' && scriptStorageLimit)
        return { ...mainRequire(name), MAX_USER_SCRIPT_STORAGE_BYTES: scriptStorageLimit };
      if (name === 'electron') return { app, session, clipboard, dialog, shell, safeStorage, WebContentsView: FakeView,
        nativeTheme: { shouldUseDarkColors: false }, ipcMain: { handle() {}, on() {} } };
      return mainRequire(name);
    },
    __dirname: path.dirname(mainFile), Buffer, TextDecoder, URL, AbortSignal, fetch, console: logger,
    process: { argv: ['node', 'test'], env: {}, pid: process.pid, platform: 'win32', versions: {chrome:'145.0.0',electron:'45.8.2'} },
    ...timers,
  };
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(mainFile, 'utf8') + `\nglobalThis.lifecycle = {
    newTab, closeTab, switchTab, navigateTab, initializeTabs, saveSessionState, dispatch, snapshot, safeFetchExternal,
    emitSnapshot, resetSnapshotDeltas,
    initializeState, initializePartition, restoreProxyConnection, handleProxyLoss, publicLookup,
    cleanup() { return lastPrivateCleanup; }, shutdown() { return shutdownPromise; },
    readyForExternalLinks() { externalLinksReady = true; flushExternalLinks(); },
    tabs() { return state.tabs; }, activeId() { return state.activeId; },
    setWindow(window) { mainWindow = window; },
    delta() { return snapshot(false); },
  };`, context);
  const window = {
    webContents: new FakeContents(), minimized: false, shown: 0, focused: 0,
    isDestroyed() { return false; }, isMinimized() { return this.minimized; },
    isVisible() { return true; }, isFullScreen() { return !!this.fullscreen; },
    setFullScreen(enabled) { this.fullscreen = enabled; },
    getContentBounds() { return { x: 0, y: 0, width: 1080, height: 820 }; },
    restore() { this.minimized = false; }, show() { this.shown++; }, focus() { this.focused++; },
    contentView: { addChildView() {}, removeChildView() {} },
    setBackgroundColor() {},
  };
  context.lifecycle.setWindow(window);
  return { api: context.lifecycle, app, window, dir, sessions, clipboard, dialog, shell, safeStorage, createdViews: () => createdViews, startup: () => startup() };
}

test('native fullscreen events cover the page, survive viewport refresh and exit on Escape, navigation, crash and tab changes', async t => {
  const { api, window } = desktopHarness(t);
  await api.newTab('https://video.example/watch');
  const tab = api.tabs()[0], view = tab.view, wc = view.webContents;
  const viewport = { x: 244, y: 90, width: 836, height: 730, visible: true };
  const setViewport = (visible = true) => api.dispatch('viewport', { ...viewport, visible,
    tabId: api.activeId(), viewportRevision: api.snapshot().viewportRevision });
  await setViewport();
  wc.emit('enter-html-full-screen');
  assert.equal(window.fullscreen, true);
  assert.equal(JSON.stringify(view.bounds), JSON.stringify({ x: 0, y: 0, width: 1080, height: 820 }));
  await setViewport();
  assert.equal(view.bounds.x, 0);
  let prevented = false;
  wc.emit('before-input-event', { preventDefault() { prevented = true; } }, { type: 'keyDown', key: 'Escape' });
  assert.equal(prevented, true);
  assert.equal(window.fullscreen, false);
  assert.equal(view.bounds.y, 90);
  for (const leave of [
    () => api.newTab(),
    () => api.navigateTab(tab, 'https://video.example/next'),
    () => wc.emit('render-process-gone', {}, { reason: 'crashed' }),
    () => setViewport(false),
  ]) {
    api.switchTab(tab.id); tab.error = ''; await setViewport();
    wc.emit('enter-html-full-screen'); assert.equal(window.fullscreen, true);
    await leave(); assert.equal(window.fullscreen, false);
  }
});

test('unchanged native viewport does not reapply bounds and credential summaries only cross delta once per revision', async t => {
  const { api } = desktopHarness(t); await api.newTab('https://render.example/');
  const tab = api.tabs()[0], revision = api.snapshot().viewportRevision;
  const frame = { tabId: tab.id, viewportRevision: revision, x: 210, y: 90, width: 850, height: 700, visible: true };
  await api.dispatch('viewport', frame); const count = tab.view.layoutCount;
  for (let i = 0; i < 20; i++) await api.dispatch('viewport', frame);
  assert.equal(tab.view.layoutCount, count);
  await api.dispatch('viewport', { ...frame, width: 800 }); assert.equal(tab.view.layoutCount, count + 1);
  await api.dispatch('saveCredential', { revision: api.snapshot().credentialRevision,
    credential: { label: 'Synthetic', url: 'https://render.example/', username: 'alice', password: 'fixture-only', note: '' } });
  const full = api.snapshot(); assert.equal(full.credentials.length, 1); assert.ok(!JSON.stringify(full).includes('fixture-only'));
  for (let i = 0; i < 20; i++) assert.equal(Object.hasOwn(api.delta(), 'credentials'), false);
  assert.equal(api.snapshot().credentials.length, 1, 'explicit snapshots remain full');
});

test('Windows library deltas omit unchanged arrays and full queries never consume the first push', async t => {
  const { api, dir } = desktopHarness(t);
  fs.writeFileSync(path.join(dir, 'browser.json'), JSON.stringify({ bookmarks: [{ url: 'https://saved.example/', title: 'Saved', time: 1 }] }));
  fs.writeFileSync(path.join(dir, 'history.json'), JSON.stringify([{ url: 'https://visited.example/', title: 'Visited', time: 2, visits: 3 }]));
  fs.writeFileSync(path.join(dir, 'search-queries.json'), JSON.stringify([{ text: 'saved search', time: 3 }]));
  api.initializeState();
  const keys = ['bookmarks', 'history', 'searchQueries', 'credentials'];
  for (let i = 0; i < 2; i++) {
    const full = api.snapshot(); assert.equal(full.bookmarks.length, 1); assert.equal(full.history[0].visits, 3); assert.equal(full.searchQueries.length, 1);
  }
  const first = api.delta(); for (const key of keys) assert.ok(Array.isArray(first[key]), key);
  for (let i = 0; i < 20; i++) for (const key of keys) assert.equal(Object.hasOwn(api.delta(), key), false, key);
  for (const key of keys) assert.ok(Array.isArray(api.snapshot()[key]), 'Explicit full snapshot: ' + key);
  api.resetSnapshotDeltas();
  api.snapshot();
  const afterQuery = api.delta(); for (const key of keys) assert.ok(Array.isArray(afterQuery[key]), key);
  api.resetSnapshotDeltas();
  const reset = api.delta(); for (const key of keys) assert.ok(Array.isArray(reset[key]), 'Reload: ' + key);
  await api.dispatch('snapshot', {});
  const afterMount = api.delta(); for (const key of keys) assert.ok(Array.isArray(afterMount[key]), 'New listener: ' + key);
});

test('Windows changed collections and empty clears cross the event bridge without resending other arrays', async t => {
  const { api, window, dir } = desktopHarness(t); api.initializeState();
  fs.writeFileSync(path.join(dir, 'search-queries.json'), '[]');
  const messages = []; window.webContents.on('sent', (_, event) => { if (event.type === 'snapshot') messages.push(event.data); });
  api.emitSnapshot(); messages.length = 0;
  await api.dispatch('importBookmarks', { revision: 0, records: [{ url: 'https://saved.example/', title: 'Saved', time: 1 }] });
  assert.equal(messages.at(-1).bookmarks.length, 1);
  for (const key of ['history', 'searchQueries', 'credentials']) assert.equal(Object.hasOwn(messages.at(-1), key), false, key);
  await api.dispatch('removeBookmark', { revision: 1, url: 'https://saved.example/' });
  assert.equal(JSON.stringify(messages.at(-1).bookmarks), '[]');
  await api.dispatch('clearHistory', { revision: 0 });
  assert.equal(JSON.stringify(messages.at(-1).history), '[]'); assert.equal(Object.hasOwn(messages.at(-1), 'bookmarks'), false);
  await api.dispatch('clearSearchQueries', { revision: 0 });
  assert.equal(JSON.stringify(messages.at(-1).searchQueries), '[]'); assert.equal(Object.hasOwn(messages.at(-1), 'history'), false);
});

test('dropped Windows pushes cannot consume the initial library baseline', t => {
  const { api, window } = desktopHarness(t);
  const keys = ['bookmarks', 'history', 'searchQueries', 'credentials'];
  api.setWindow(null); api.emitSnapshot(); api.setWindow(window);
  const messages = []; window.webContents.on('sent', (_, event) => { if (event.type === 'snapshot') messages.push(event.data); });
  api.emitSnapshot(); for (const key of keys) assert.ok(Array.isArray(messages.at(-1)[key]), key);
  api.resetSnapshotDeltas(); window.webContents.closed = true; api.emitSnapshot(); window.webContents.closed = false;
  api.emitSnapshot(); for (const key of keys) assert.ok(Array.isArray(messages.at(-1)[key]), key);
});

test('bookmark file choice cannot complete after navigation starts in the same tab', async t => {
  const { api, dialog } = desktopHarness(t); await api.newTab('https://before.example/');
  let finish; dialog.showOpenDialog = () => new Promise(resolve => { finish = resolve; });
  const pending = api.dispatch('pickBookmarkFile', { tabId: api.activeId(), revision: api.snapshot().bookmarkRevision });
  await api.navigateTab(api.tabs()[0], 'https://after.example/'); finish({ canceled: true, filePaths: [] });
  await assert.rejects(pending, e => e.code === 'STALE_DOCUMENT');
  assert.equal(api.snapshot().bookmarks.length, 0);
});

test('password CSV dispatch imports counts only and refuses stale revisions, private pages and locked vaults', async t => {
  const { api, dialog, dir } = desktopHarness(t);
  api.initializeState();
  await api.newTab();
  const file = path.join(dir, 'passwords.csv');
  fs.writeFileSync(file, 'name,url,username,password,note\nFixture,https://example.com/,fixture,secret-import,\n');
  dialog.openPath = file; dialog.nextResponse = 0;
  assert.equal(await api.dispatch('importCredentialCsv', { revision: 0 }), null);
  assert.equal(api.snapshot().credentials.length, 0);
  dialog.nextResponse = 1;
  const result = await api.dispatch('importCredentialCsv', { revision: 0 });
  assert.equal(result.added, 1);
  assert.equal(api.snapshot().credentialRevision, 1);
  assert.ok(!JSON.stringify(api.snapshot()).includes('secret-import') && !JSON.stringify(result).includes('secret-import'));
  await assert.rejects(api.dispatch('importCredentialCsv', { revision: 0 }), /已变化|已更新/);
  const normal = api.activeId();
  await api.newTab(undefined, true);
  await assert.rejects(api.dispatch('importCredentialCsv', { revision: 1 }), /无痕/);
  api.switchTab(normal);
  await api.newTab('https://other.example/');
  dialog.showMessageBox = async () => { api.switchTab(normal); return { response: 1 }; };
  await assert.rejects(api.dispatch('importCredentialCsv', { revision: 1 }), /已变化/);
  assert.equal(api.snapshot().credentialRevision, 1);
});

test('password CSV dispatch does not open a picker when the existing vault cannot be decrypted', async t => {
  const { api, dialog, dir } = desktopHarness(t);
  fs.writeFileSync(path.join(dir, 'passwords.enc'), 'corrupt ciphertext');
  api.initializeState(); await api.newTab();
  assert.equal(api.snapshot().credentialsLocked, true);
  dialog.showOpenDialog = () => { throw new Error('unexpected file picker'); };
  await assert.rejects(api.dispatch('importCredentialCsv', { revision: 0 }), /锁定/);
  assert.equal(fs.readFileSync(path.join(dir, 'passwords.enc'), 'utf8'), 'corrupt ciphertext');
});

test('password CSV confirmation refuses navigation within the same tab without changing the encrypted vault', async t => {
  const { api, dialog, dir } = desktopHarness(t);
  api.initializeState(); await api.newTab('https://example.com/login');
  await api.dispatch('saveCredential', { revision: 0, credential: { label: 'Original', url: 'https://example.com/', username: 'original', password: 'fixture-original' } });
  const before = fs.readFileSync(path.join(dir, 'passwords.enc'));
  const file = path.join(dir, 'passwords.csv');
  fs.writeFileSync(file, 'name,url,username,password,note\nNew,https://new.example.com/,new,fixture-new,\n');
  dialog.openPath = file;
  dialog.showMessageBox = async () => { await api.navigateTab(api.tabs()[0], 'https://example.com/next'); return { response: 1 }; };
  await assert.rejects(api.dispatch('importCredentialCsv', { revision: 1 }), error => error.code === 'STALE_DOCUMENT');
  assert.equal(api.snapshot().credentials.length, 1); assert.equal(api.snapshot().credentialRevision, 1);
  assert.deepEqual(fs.readFileSync(path.join(dir, 'passwords.enc')), before);
});

test('normal, reopened and private pages restrict WebRTC before navigation, even without a proxy', async t => {
  const { api, app } = desktopHarness(t);
  const policy = 'disable_non_proxied_udp';
  assert.ok(app.switches.has('disable-quic'));
  assert.equal(api.snapshot().proxy.webRtcPolicy, policy);
  await api.newTab();
  const normal = await api.newTab('https://rtc.example/');
  const original = api.tabs().at(-1).view.webContents;
  assert.equal(original.policyAtLoad, policy);
  api.closeTab(normal);
  const reopened = await api.dispatch('reopenTab', { tabId: api.activeId() });
  const restored = api.tabs().find(tab => tab.id === reopened).view.webContents;
  assert.notEqual(restored, original);
  assert.equal(restored.policyAtLoad, policy);
  await api.newTab('https://rtc.example/private', true);
  assert.equal(api.tabs().at(-1).view.webContents.policyAtLoad, policy);
});

test('a failed or ignored WebRTC policy closes the unused view and retry creates a protected one', async t => {
  const views = [];
  const { api } = desktopHarness(t, { onView(wc) {
    views.push(wc);
    if (views.length === 1) wc.setWebRTCIPHandlingPolicy = () => { throw new Error('native failure'); };
    if (views.length === 2) wc.getWebRTCIPHandlingPolicy = () => 'default';
  } });
  const url = 'https://rtc.example/private';
  await api.newTab(url, true);
  const tab = api.tabs()[0];
  for (let i = 0; i < 2; i++) {
    assert.equal(views[i].closed, true);
    assert.equal(views[i].getURL(), '');
    assert.equal(tab.view, null);
    assert.equal(tab.loading, false);
    assert.match(tab.error, /WebRTC/);
    assert.equal(await api.dispatch('reload'), null);
  }
  assert.equal(tab.error, '');
  assert.equal(tab.view.webContents.getURL(), url);
  assert.equal(tab.view.webContents.policyAtLoad, 'disable_non_proxied_udp');
});

test('connection guard restores before normal and private navigation even if the marker is corrupt', async t => {
  const { api, dir, app, sessions, createdViews } = desktopHarness(t);
  const marker = path.join(dir, 'proxy-lock.json');
  fs.writeFileSync(marker, '{');
  api.initializeState();
  await api.initializePartition();
  assert.equal(api.snapshot().proxy.blocked, true);
  assert.equal(app.resolver.secureDnsMode, 'secure');
  await api.newTab('https://blocked.example/');
  await api.newTab('https://blocked.example/private', true);
  assert.equal(createdViews(), 0);
  assert.ok(api.tabs().every(tab => tab.error.includes('已拦截')));
  for (const ses of sessions) {
    assert.equal(ses.route.mode, 'fixed_servers');
    assert.ok(ses.webRequest.filter.urls.includes('wss://*/*'));
    for (const resourceType of ['mainFrame', 'webSocket', 'xhr']) {
      let result;
      ses.webRequest.handle({ resourceType }, options => { result = options; });
      assert.equal(result.cancel, true);
    }
  }
  const check = await api.dispatch('checkNetworkPrivacy');
  assert.ok(check.armed && check.normal === 'blocked' && check.private === 'blocked');
  const unblock = api.dispatch('disconnectProxy');
  await assert.rejects(api.dispatch('settings', { proxyKillSwitch: false }), /切换/);
  await unblock;
  assert.equal(app.resolver.secureDnsMode, 'automatic');
  assert.ok(!fs.existsSync(marker));
  await api.dispatch('reload');
  assert.equal(api.tabs().at(-1).view.webContents.getURL(), 'https://blocked.example/private');
});

function proxyHarness(t) {
  const core = { starts: 0, selected: '', fail: false, ready: null, beforeReady: null };
  let nextPort = 38000;
  const harness = desktopHarness(t, {
    net: { ...require('node:net'), createServer() {
      const probe = new EventEmitter();
      probe.listen = (_options, ready) => { probe.port = nextPort++; queueMicrotask(ready); };
      probe.address = () => ({ port: probe.port }); probe.close = done => done();
      return probe;
    } },
    spawn() {
      core.starts++;
      const proc = new EventEmitter(); proc.exitCode = null;
      proc.kill = () => { proc.exitCode = 0; proc.emit('exit'); return true; };
      core.process = proc;
      return proc;
    },
    async fetch(url, options) {
      if (url.endsWith('/version')) { core.beforeReady?.(); if (core.ready) await core.ready; }
      if (options?.method === 'PUT') {
        if (core.fail) return { ok: false, status: 503 };
        core.selected = JSON.parse(options.body).name;
      }
      return { ok: true, status: 200, json: async () => ({ now: core.selected }) };
    },
  });
  return { ...harness, core };
}
async function addProxyFixture(api) {
  return api.dispatch('importProfile', { yaml: 'proxies:\n' + ['First', 'Second'].map(name =>
    `  - {name: ${name}, type: trojan, server: 1.1.1.1, port: 443, password: fixture-only}`).join('\n') });
}

test('a missing packaged core refuses connection and keeps normal and private requests blocked', async t => {
  const { api, sessions } = desktopHarness(t, { coreAvailable: false });
  api.initializeState(); await api.initializePartition();
  const { id } = await addProxyFixture(api);
  await assert.rejects(api.dispatch('connectProxy', { id }), error => error.code === 'BRIDGE_UNAVAILABLE');
  assert.equal(api.snapshot().proxy.blocked, true);
  assert.equal(api.snapshot().proxy.enabled, false);
  for (const ses of sessions) {
    let response;
    ses.webRequest.handle({ resourceType: 'mainFrame' }, value => { response = value; });
    assert.equal(response.cancel, true);
  }
});

test('connected exit remembers the last successful node and restores before loading saved tabs', async t => {
  const first = proxyHarness(t);
  first.api.initializeState(); await first.api.initializePartition();
  const { id } = await addProxyFixture(first.api);
  await first.api.dispatch('connectProxy', { id });
  await first.api.dispatch('selectNode', { node: 'Second' });
  await first.api.newTab('https://resume.example/');
  const resumeFile = path.join(first.dir, 'proxy-resume.json');
  const saved = JSON.parse(fs.readFileSync(resumeFile, 'utf8'));
  assert.deepEqual(saved, { version: 1, enabled: true, profileId: id, node: 'Second' });
  first.app.emit('before-quit', { preventDefault() {} }); await first.api.shutdown();
  assert.deepEqual(JSON.parse(fs.readFileSync(resumeFile, 'utf8')), saved);
  const next = proxyHarness(t); fs.cpSync(first.dir, next.dir, { recursive: true });
  next.api.initializeState(); await next.api.initializePartition();
  assert.equal(next.api.snapshot().proxy.connecting, true);
  assert.equal(next.createdViews(), 0); assert.equal(next.sessions[0].route.proxyRules, 'http://127.0.0.1:1');
  let release; next.core.ready = new Promise(resolve => { release = resolve; });
  const restore = next.api.restoreProxyConnection();
  await assert.rejects(next.api.dispatch('settings', { proxyKillSwitch: false }), /切换/);
  assert.equal(next.createdViews(), 0);
  let blocked; next.sessions[0].webRequest.handle({ resourceType: 'mainFrame' }, reply => { blocked = reply.cancel; });
  assert.equal(blocked, true);
  release(); await restore;
  assert.equal(next.api.snapshot().proxy.enabled, true);
  assert.equal(next.api.snapshot().proxy.node, 'Second'); assert.equal(next.core.starts, 1);
  await next.api.restoreProxyConnection(); assert.equal(next.core.starts, 1, 'Startup retried more than once');
  await next.api.initializeTabs();
  assert.equal(next.api.tabs()[0].view.webContents.getURL(), 'https://resume.example/');
  assert.equal(next.api.tabs()[0].error, '');
  await next.api.dispatch('disconnectProxy');
});

test('an unsuccessful automatic reconnect stays blocked and explicit disconnect prevents the next reconnect', async t => {
  const first = proxyHarness(t);
  first.api.initializeState(); await first.api.initializePartition();
  const { id } = await addProxyFixture(first.api); await first.api.dispatch('connectProxy', { id });
  first.app.emit('before-quit', { preventDefault() {} }); await first.api.shutdown();
  const next = proxyHarness(t); fs.cpSync(first.dir, next.dir, { recursive: true });
  next.core.fail = true; next.api.initializeState(); await next.api.initializePartition(); await next.api.restoreProxyConnection();
  assert.equal(next.api.snapshot().proxy.blocked, true); assert.equal(next.api.snapshot().proxy.enabled, false);
  assert.match(next.api.snapshot().proxy.status, /自动重连失败/);
  assert.equal(next.sessions[0].route.proxyRules, 'http://127.0.0.1:1');
  await next.api.restoreProxyConnection(); assert.equal(next.core.starts, 1);
  await next.api.dispatch('disconnectProxy');
  assert.equal(next.sessions[0].route.mode, 'system');
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(next.dir, 'proxy-resume.json'), 'utf8')), { version: 1, enabled: false });
  assert.equal(fs.existsSync(path.join(next.dir, 'proxy-lock.json')), false);
  const last = proxyHarness(t); fs.cpSync(next.dir, last.dir, { recursive: true });
  last.api.initializeState(); await last.api.initializePartition(); await last.api.restoreProxyConnection();
  assert.equal(last.core.starts, 0); assert.equal(last.api.snapshot().proxy.enabled, false);
  assert.equal(last.sessions[0].route.mode, 'system');
});

test('saved reconnect intent protects startup even when the previous connection had disabled the kill switch', async t => {
  const first = proxyHarness(t);
  first.api.initializeState(); await first.api.initializePartition();
  await first.api.dispatch('settings', { proxyKillSwitch: false });
  const { id } = await addProxyFixture(first.api); await first.api.dispatch('connectProxy', { id });
  assert.equal(fs.existsSync(path.join(first.dir, 'proxy-lock.json')), false);
  first.app.emit('before-quit', { preventDefault() {} }); await first.api.shutdown();
  const next = proxyHarness(t); fs.cpSync(first.dir, next.dir, { recursive: true });
  next.api.initializeState(); await next.api.initializePartition();
  assert.equal(next.api.snapshot().proxy.connecting, true); assert.equal(next.api.snapshot().proxy.killSwitch, false);
  assert.equal(next.sessions[0].route.proxyRules, 'http://127.0.0.1:1');
  await next.api.restoreProxyConnection(); assert.equal(next.api.snapshot().proxy.enabled, true);
  await next.api.dispatch('disconnectProxy');
});

test('a failed node change preserves the last successful reconnect target', async t => {
  const first = proxyHarness(t);
  first.api.initializeState(); await first.api.initializePartition();
  const { id } = await addProxyFixture(first.api);
  await first.api.dispatch('connectProxy', { id });
  await first.api.dispatch('selectNode', { node: 'Second' });
  first.core.fail = true;
  await assert.rejects(first.api.dispatch('selectNode', { node: 'First' }), /503/);
  assert.equal(JSON.parse(fs.readFileSync(path.join(first.dir, 'proxy-resume.json'), 'utf8')).node, 'Second');
  first.app.emit('before-quit', { preventDefault() {} }); await first.api.shutdown();
  const next = proxyHarness(t); fs.cpSync(first.dir, next.dir, { recursive: true });
  next.api.initializeState(); await next.api.initializePartition(); await next.api.restoreProxyConnection();
  assert.equal(next.api.snapshot().proxy.node, 'Second');
  assert.equal(next.core.selected, 'Second');
  await next.api.dispatch('disconnectProxy');
});

test('an explicit retry can select the failed node without changing the last success first', async t => {
  const { api, core, dir } = proxyHarness(t); api.initializeState(); await api.initializePartition();
  const { id } = await addProxyFixture(api); await api.dispatch('connectProxy', { id });
  core.fail = true; await assert.rejects(api.dispatch('selectNode', { node: 'Second' }), error => error.code === 'NETWORK_FAILED');
  assert.equal(api.snapshot().proxy.blocked, true);
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'proxy-resume.json'))).node, 'First');
  core.fail = false; await api.dispatch('connectProxy', { id, node: 'Second' });
  assert.equal(api.snapshot().proxy.node, 'Second'); assert.equal(api.snapshot().profiles[0].selected, 'Second');
  await api.dispatch('disconnectProxy');
});

test('cancelling an in-flight connection blocks both sessions, ignores late readiness and disarms restart', async t => {
  for (const killSwitch of [true, false]) {
    const { api, core, dir, sessions } = proxyHarness(t); api.initializeState(); await api.initializePartition();
    await api.dispatch('settings', { proxyKillSwitch: killSwitch }); await api.newTab(undefined, true);
    const { id } = await addProxyFixture(api);
    let release, entered; core.ready = new Promise(resolve => { release = resolve; });
    const waiting = new Promise(resolve => { entered = resolve; }); core.beforeReady = entered;
    const connection = api.dispatch('connectProxy', { id }); const rejected = assert.rejects(connection, error => error.code === 'STALE_DOCUMENT');
    await waiting;
    const cancel = api.dispatch('cancelProxyConnection');
    assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'proxy-resume.json'))), { version: 1, enabled: false });
    await assert.rejects(api.dispatch('connectProxy', { id }), error => error.code === 'NETWORK_BLOCKED');
    release(); await cancel; await rejected;
    assert.equal(api.snapshot().proxy.blocked, true); assert.equal(api.snapshot().proxy.enabled, false);
    assert.equal(core.process.exitCode, 0); assert.equal(fs.existsSync(path.join(dir, 'core/runtime.yaml')), false);
    for (const session of sessions) assert.equal(session.route.proxyRules, 'http://127.0.0.1:1');
    assert.equal(fs.existsSync(path.join(dir, 'proxy-lock.json')), true);
    core.ready = null; await api.dispatch('connectProxy', { id, node: 'Second' });
    await api.dispatch('cancelProxyConnection');
    assert.equal(api.snapshot().proxy.enabled, true, 'A stale cancel must not disconnect a committed connection');
    await api.dispatch('disconnectProxy');
  }
});

test('quitting during automatic reconnect stops the owned core without loading tabs or clearing intent', async t => {
  const first = proxyHarness(t);
  first.api.initializeState(); await first.api.initializePartition();
  const { id } = await addProxyFixture(first.api); await first.api.dispatch('connectProxy', { id });
  first.app.emit('before-quit', { preventDefault() {} }); await first.api.shutdown();
  const next = proxyHarness(t); fs.cpSync(first.dir, next.dir, { recursive: true });
  const saved = fs.readFileSync(path.join(next.dir, 'proxy-resume.json'), 'utf8');
  next.api.initializeState(); await next.api.initializePartition();
  let release, started;
  next.core.ready = new Promise(resolve => { release = resolve; });
  const ready = new Promise(resolve => { started = resolve; });
  next.core.beforeReady = started;
  const restore = next.api.restoreProxyConnection();
  await ready;
  next.app.emit('before-quit', { preventDefault() {} });
  release(); await restore; await next.api.shutdown();
  assert.equal(next.core.starts, 1); assert.equal(next.core.process.exitCode, 0);
  assert.equal(next.createdViews(), 0); assert.equal(next.api.snapshot().proxy.enabled, false);
  assert.equal(fs.existsSync(path.join(next.dir, 'core', 'runtime.yaml')), false);
  assert.equal(fs.readFileSync(path.join(next.dir, 'proxy-resume.json'), 'utf8'), saved);
  await next.api.restoreProxyConnection(); assert.equal(next.core.starts, 1);
  assert.equal(next.app.quitCalls, 1);
});

test('strict node lookup refuses fallback, mixed private answers and unsafe unblocking', async t => {
  const { api, dir, sessions } = desktopHarness(t);
  api.initializeState();
  await api.initializePartition();
  const ses = sessions[0];
  const host = 'proxy.example.org';
  let lookups = 0;
  ses.resolveHost = async (name, options) => {
    assert.equal(name, host);
    assert.equal(options.source, 'dns');
    assert.equal(options.cacheUsage, 'disallowed');
    lookups++;
    throw new Error('fixture');
  };
  const { id } = await api.dispatch('importProfile', { yaml: `proxies:\n  - {name: Test, type: trojan, server: ${host}, port: 443, password: test-only}` });
  await assert.rejects(api.dispatch('connectProxy', { id }), /未回退到系统 DNS/);
  assert.equal(lookups, 1);
  assert.ok(api.snapshot().proxy.blocked && fs.existsSync(path.join(dir, 'proxy-lock.json')));
  assert.ok(ses.calls.includes('dns') && ses.calls.includes('connections'));
  for (const [action, payload] of [
    ['settings', { proxyKillSwitch: false }], ['settings', { dns: '1.1.1.1' }], ['checkUpdate', {}],
    ['downloadAction', { command: 'resume' }], ['downloadBatch', { command: 'retry' }], ['removeProfile', { id }],
    ['importProfile', { url: 'https://127.0.0.1/test' }],
  ]) await assert.rejects(api.dispatch(action, payload), /拦截|断开代理/);
  ses.resolveHost = async () => ({ endpoints: [{ address: '1.1.1.1', family: 'ipv4' }, { address: '127.0.0.1', family: 'ipv4' }] });
  await assert.rejects(api.publicLookup(host, true), /私有/);
  ses.resolveProxy = async url => url.startsWith('ws:') ? 'DIRECT' : 'PROXY 127.0.0.1:1';
  assert.equal((await api.dispatch('checkNetworkPrivacy')).normal, 'failed');
  await api.dispatch('disconnectProxy');
});

test('only explicit boolean preferences opt out of the proxy protections', async t => {
  const { api, dir, sessions } = desktopHarness(t);
  api.initializeState();
  await api.initializePartition();
  assert.ok(api.snapshot().proxy.killSwitch && api.snapshot().proxy.dnsProtection);
  await assert.rejects(api.dispatch('settings', { proxyDnsProtection: 'false' }), /开关/);
  await api.dispatch('settings', { proxyKillSwitch: false, proxyDnsProtection: false });
  const { settings } = JSON.parse(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8'));
  assert.equal(settings.proxyKillSwitch, false);
  assert.equal(settings.proxyDnsProtection, false);
  await api.handleProxyLoss('内核已停止');
  assert.equal(sessions[0].route.mode, 'system');
  assert.ok(!api.snapshot().proxy.blocked);
});

test('proxy loss aborts active downloads and pauses queued jobs until an explicit resume', async t => {
  const { api, sessions } = desktopHarness(t);
  api.initializeState();
  await api.initializePartition();
  const signals = [];
  sessions[0].fetch = (_url, { signal }) => new Promise((_, reject) => {
    signals.push(signal);
    signal.addEventListener('abort', () => reject(signal.reason), { once: true });
  });
  const ids = [];
  for (let i = 0; i < 4; i++) ids.push(await api.dispatch('download', { url: `https://download.example/${i}` }));
  const statuses = () => Array.from(api.snapshot().downloads, row => row.status);
  assert.deepEqual(statuses(), ['queued', 'downloading', 'downloading', 'downloading']);
  await api.handleProxyLoss('内核已停止');
  assert.equal(signals.length, 3);
  assert.ok(signals.every(signal => signal.aborted));
  assert.deepEqual(statuses(), Array(4).fill('paused'));
  await assert.rejects(api.dispatch('downloadBatch', { ids, command: 'resume' }), /拦截/);
  await api.dispatch('disconnectProxy');
  assert.equal(signals.length, 3);
  assert.deepEqual(statuses(), Array(4).fill('paused'));
  await api.dispatch('downloadAction', { id: ids[3], command: 'resume' });
  assert.equal(signals.length, 4);
  await api.dispatch('downloadAction', { id: ids[3], command: 'pause' });
  assert.ok(signals[3].aborted);
});

test('subscription HTTP responses preserve binary content and reject empty, partial or oversized bodies before import', async t => {
  const pending = [];
  const https = { get(url, options, callback) {
    const next = pending.shift();
    assert.ok(next, 'Unexpected HTTP request');
    const res = new (require('node:stream').PassThrough)();
    res.statusCode = next.status;
    res.headers = next.headers || {};
    setImmediate(() => {
      callback(res);
      if (!res.destroyed) res.end(next.body);
    });
    return new EventEmitter();
  } };
  const {api,dir} = desktopHarness(t, { https });
  const url = 'https://1.1.1.1/test-only'; // No DNS or sockets; HTTPS is stubbed above.
  for (const status of [204, 205, 206, 304, 404, 503]) {
    pending.push({status});
    await assert.rejects(api.dispatch('importProfile', {url}), new RegExp(`HTTP ${status}`));
  }
  pending.push({status:200});
  await assert.rejects(api.dispatch('importProfile', {url}), /未返回订阅内容/);
  pending.push({status:200, headers:{'content-length':'2097153'}});
  await assert.rejects(api.dispatch('importProfile', {url}), /超过大小限制/);
  pending.push({status:200, body:Buffer.alloc(9)});
  await assert.rejects(api.safeFetchExternal(url, {maxBytes:8}), /超过大小限制/);
  for (const location of ['http://example.com/', 'https://127.0.0.1/', 'https://user@host.example/']) {
    pending.push({status:302, headers:{location}});
    await assert.rejects(api.safeFetchExternal(url), /不安全地址|私有网络/);
  }
  assert.equal(fs.existsSync(path.join(dir, 'profiles')), false);
  const body = Buffer.from([0xff, 0x00, 0x80, 0x20, 0x0a]);
  pending.push({status:307, headers:{location:'/relative'}}, {status:200, body});
  assert.deepEqual(await api.safeFetchExternal(url, {maxBytes:body.length}), body);
  assert.equal(pending.length, 0);
});

test('bookmark edits and imports persist atomically, and never act on stale selections or a private tab', async t => {
  const {api,dir} = desktopHarness(t);
  const id = await api.newTab();
  const url = 'https://books.mica.example/';
  const read = () => JSON.parse(fs.readFileSync(path.join(dir,'browser.json'),'utf8')).bookmarks;
  await api.dispatch('bookmark',{url,tabId:id});
  const original = read();
  const revision = api.snapshot().bookmarkRevision;
  await api.dispatch('editBookmark',{tabId:id,revision,url,title:'Local title',folder:'Notes'});
  assert.deepEqual(read(),[{...original[0],title:'Local title',folder:'Notes'}]);
  await assert.rejects(api.dispatch('removeBookmark',{url,revision}),/已更新/);
  const added = {url:'https://new.example/',title:'Extra',time:123};
  const next = {tabId:id,revision:api.snapshot().bookmarkRevision};
  await assert.rejects(api.dispatch('importBookmarks',{...next,records:[added,added]}));
  assert.equal(read().length,1);
  await api.dispatch('importBookmarks',{...next,records:[added]});
  assert.equal(read().length,2);
  const saved = read();
  const secret = await api.newTab(undefined,true);
  for (const action of ['removeBookmark','editBookmark','importBookmarks','exportBookmarks','pickBookmarkFile','clearHistory','removeHistory']) {
    await assert.rejects(api.dispatch(action,{tabId:secret,url}),/无痕/);
  }
  assert.deepEqual(read(),saved);
  await assert.rejects(api.dispatch('switchTab',{id,expectedUrl:'mica://newtab'}),/目标标签页/);
  api.closeTab(secret);
  await assert.rejects(api.dispatch('switchTab',{id,expectedUrl:url}),/目标标签页/);
});

test('history indices are revision-bound and a late page title cannot resurrect deleted or replaced visits',async t=>{
  const {api,dir} = desktopHarness(t);
  const id = await api.newTab();
  const url = 'https://library.mica.example/page';
  const load = async () => {
    const tab = api.tabs().find(row=>row.id===api.activeId());
    await api.navigateTab(tab,url);
    tab.view.webContents.emit('did-navigate',{},url);
    return tab.view.webContents;
  };
  const first = await load();
  const old = api.snapshot().historyRevision;
  await api.newTab();
  const second = await load();
  second.emit('page-title-updated',{},'Second visit');
  first.emit('page-title-updated',{},'Old title');
  assert.equal(api.snapshot().history[0].title,'Second visit');
  assert.equal(api.snapshot().history[0].visits,2);
  await assert.rejects(api.dispatch('clearHistory',{revision:old}),/已更新/);
  await assert.rejects(api.dispatch('removeHistory',{indices:[0],revision:old}),/已更新/);
  await assert.rejects(api.dispatch('removeHistory',{tabId:id,indices:[0],revision:api.snapshot().historyRevision}),/标签页/);
  assert.equal(api.snapshot().history.length,1);
  await api.dispatch('removeHistory',{indices:[0],revision:api.snapshot().historyRevision});
  second.emit('page-title-updated',{},'Too late');
  assert.equal(api.snapshot().history.length,0);
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir,'history.json'),'utf8')),[]);
  await load();
  await api.dispatch('clearHistory',{revision:api.snapshot().historyRevision});
  assert.equal(api.snapshot().history.length,0);
});

test('search queries persist for ordinary navigation, are revision-bound and never include private input', async t => {
  const {api,dir} = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  await api.navigateTab(tab,'@google mica 浏览器');
  assert.equal(tab.url,'https://www.google.com/search?q=mica%20%E6%B5%8F%E8%A7%88%E5%99%A8');
  assert.equal(api.snapshot().searchQueries[0].text,'mica 浏览器');
  await api.navigateTab(tab,'mica 浏览器');
  assert.equal(api.snapshot().searchQueries.length,1);
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir,'search-queries.json'),'utf8')).length,1);
  await api.navigateTab(tab,'electron 下载');
  const revision = api.snapshot().searchQueryRevision;
  await assert.rejects(api.dispatch('clearSearchQueries',{revision:revision - 1}),/已更新/);
  await api.dispatch('removeSearchQuery',{revision,index:0});
  assert.deepEqual(api.snapshot().searchQueries.map(q => q.text),['mica 浏览器']);
  await api.dispatch('clearSearchQueries',{revision:api.snapshot().searchQueryRevision});
  assert.equal(api.snapshot().searchQueries.length,0);
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir,'search-queries.json'),'utf8')),[]);
  const secret = await api.newTab(undefined,true);
  const privateTab = api.tabs().find(row => row.id === secret);
  await api.navigateTab(privateTab,'private 搜索词');
  assert.equal(api.snapshot().searchQueries.length,0);
  await assert.rejects(api.dispatch('removeSearchQueries',{tabId:secret,revision:api.snapshot().searchQueryRevision,indices:[0]}),/无痕/);
  await assert.rejects(api.dispatch('clearSearchQueries',{tabId:secret,revision:api.snapshot().searchQueryRevision}),/无痕/);
});

test('search selection removes original indices in a single revision and rejects the entire invalid batch', async t => {
  const {api,dir} = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  for (const term of ['测试 甲','测试 乙','测试 丙']) await api.navigateTab(tab,term);
  const revision = api.snapshot().searchQueryRevision;
  const remove = indices => api.dispatch('removeSearchQueries', {tabId:tab.id,revision,indices});
  for (const bad of [[], [0,0], [1,3], [0,'1'], [1.5], [-1], null]) await assert.rejects(remove(bad), /搜索记录/);
  assert.equal(api.snapshot().searchQueryRevision,revision);
  const before = api.snapshot().history;
  await remove([2,0]);
  assert.equal(api.snapshot().searchQueryRevision,revision+1);
  assert.deepEqual(api.snapshot().history,before);
  await assert.rejects(remove([0]),/已更新/);
  const saved = JSON.parse(fs.readFileSync(path.join(dir,'search-queries.json'),'utf8'));
  assert.deepEqual(saved.map(q=>q.text),['测试 乙']);
  await api.dispatch('removeSearchQueries',{tabId:tab.id,revision:revision+1,indices:[0]});
  assert.equal(api.snapshot().searchQueries.length,0);
});

test('custom application schemes require native confirmation and never open script or file URLs', async t => {
  const {api, dialog, shell} = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  await api.navigateTab(tab,'https://links.mica.example/');
  tab.view.webContents.emit('did-navigate',{},'https://links.mica.example/');
  let prevented = false;
  tab.view.webContents.emit('will-navigate',{preventDefault(){ prevented = true; }},'magpie://import?name=Krill&key=demo-token');
  assert.equal(prevented,true);
  await new Promise(r => setTimeout(r,30));
  assert.equal(shell.opened.length,0); // Default choice is cancel, not open.
  dialog.nextResponse = 0;
  tab.view.webContents.emit('will-navigate',{preventDefault(){}},'magpie://import?name=Krill&key=demo-token');
  await new Promise(r => setTimeout(r,30));
  assert.deepEqual(shell.opened,['magpie://import?name=Krill&key=demo-token']);
  for (const bad of ['javascript:alert(1)','file:///C:/Windows/System32/calc.exe','data:text/html,hi','mica://newtab','intent://launch']) {
    let p = false;
    tab.view.webContents.emit('will-navigate',{preventDefault(){ p = true; }},bad);
    assert.equal(p,true);
  }
  await new Promise(r => setTimeout(r,30));
  assert.equal(dialog.calls.length,2);
  assert.equal(shell.opened.length,1);
});

test('credential vault persists encrypted data, keeps secrets out of snapshots and validates identity', async t => {
  const {api, dir, clipboard} = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  await api.navigateTab(tab,'https://accounts.mica.example/login');
  tab.view.webContents.emit('did-navigate',{},'https://accounts.mica.example/login');

  const saved = await api.dispatch('saveCredential',{tabId:tab.id,revision:0,credential:{label:'Mica 账号',url:'https://accounts.mica.example/login',username:'me',password:'Vault-Secret-123'}});
  assert.ok(saved.id);
  const disk = fs.readFileSync(path.join(dir,'passwords.enc'),'utf8');
  assert.ok(!disk.includes('Vault-Secret-123'));
  const snap = api.snapshot();
  assert.equal(snap.credentials.length,1);
  assert.ok(!('password' in snap.credentials[0]) && !JSON.stringify(snap).includes('Vault-Secret-123'));

  await api.dispatch('copyCredential',{tabId:tab.id,id:saved.id});
  assert.equal(clipboard.text,'Vault-Secret-123');
  await assert.rejects(api.dispatch('saveCredential',{tabId:tab.id,revision:0,credential:{label:'x',url:'https://a.example/',username:'u',password:'p'}}),/已更新/);

  // Private mode cannot mutate the vault.
  const secret = await api.newTab(undefined,true);
  await assert.rejects(api.dispatch('saveCredential',{tabId:secret,revision:api.snapshot().credentialRevision,credential:{label:'x',url:'https://a.example/',username:'u',password:'p'}}),/无痕/);
  clipboard.text = '';
  await assert.rejects(api.dispatch('copyCredential',{tabId:secret,id:saved.id}),/无痕/);
  assert.equal(clipboard.text,'');
  await api.closeTab(secret);
  if (api.activeId() !== tab.id) await api.switchTab(tab.id);

  tab.view.webContents.executeJavaScriptInIsolatedWorld = async (world,[{code}]) => {
    assert.equal(world,618);
    return code.includes('("fill",')
    ? { filledUser: true, filledPassword: true, hasPasswordField: true }
    : code.includes('("capture",')
      ? { username: 'captured', password: 'captured-pw' }
      : { kind: 'login', unexpected: 'not public' };
  };
  const common = { tabId:tab.id, viewportRevision:api.snapshot().viewportRevision, documentRevision:tab.documentRevision ?? 0, expectedUrl:tab.url };
  const filled = await api.dispatch('fillCredential',{...common,id:saved.id});
  assert.equal(filled.filledPassword,true);
  const captured = await api.dispatch('captureCredential',common);
  assert.equal(captured.username,'captured');
  assert.equal(captured.url,'https://accounts.mica.example/');
  await assert.rejects(api.dispatch('fillCredential',{...common,expectedUrl:'https://wrong.example/' ,id:saved.id}),/变化|加载/);

  await api.dispatch('removeCredential',{tabId:tab.id,revision:api.snapshot().credentialRevision,id:saved.id});
  assert.equal(api.snapshot().credentials.length,0);
});

test('quick credentials require an active HTTPS tab, exact origin and fresh binding on confirmation', async t => {
  const {api, window} = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  await api.navigateTab(tab,'https://accounts.mica.example/login');
  tab.view.webContents.emit('did-navigate',{},tab.url);
  tab.visible = true;
  window.isFocused = () => true;
  const common = { tabId:tab.id, viewportRevision:api.snapshot().viewportRevision, documentRevision:tab.documentRevision ?? 0, expectedUrl:tab.url };
  let calls = 0;
  tab.view.webContents.executeJavaScriptInIsolatedWorld = async (world,[{code}]) => {
    calls++; assert.equal(world,618); assert.ok(code.includes('("hint",'));
    return {kind:'login', username:'not public', password:'not public'};
  };
  assert.equal(await api.dispatch('credentialHint',common),'login');
  window.isFocused = () => false;
  await assert.rejects(api.dispatch('credentialHint',common),/当前网页/);
  window.isFocused = () => true;
  const credential = {url:tab.url,username:'sample',password:'example-only'};
  const args = {...common, focused:true, revision:0,credential};
  await assert.rejects(api.dispatch('saveCredential',{...args,documentRevision:-1}),/变化/);
  for (const url of ['http://accounts.mica.example/', 'https://accounts.mica.example:444/', 'https://mica.example/']) {
    const credential = {...args.credential,url};
    await assert.rejects(api.dispatch('saveCredential',{...args,credential}),/HTTPS/);
    const {id} = await api.dispatch('saveCredential',{revision:args.revision++,credential});
    await assert.rejects(api.dispatch('fillCredential',{...common,id}),/HTTPS/);
    await assert.rejects(api.dispatch('saveCredential',{...args,credential:{...args.credential,id}}),/HTTPS/);
  }
  assert.equal(calls,1);
});

test('HTTP loopback quick credentials bind the exact host, port and scheme at the native boundary', async t => {
  const { api, window } = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  await api.navigateTab(tab, 'http://localhost:3007/login');
  tab.view.webContents.emit('did-navigate', {}, tab.url);
  tab.visible = true; window.isFocused = () => true;
  const common = { tabId: tab.id, viewportRevision: api.snapshot().viewportRevision,
    documentRevision: tab.documentRevision ?? 0, expectedUrl: tab.url };
  let calls = 0;
  tab.view.webContents.executeJavaScriptInIsolatedWorld = async (world, [{ code }]) => {
    calls++; assert.equal(world, 618);
    return code.includes('("fill",') ? { filledUser: true, filledPassword: true, hasPasswordField: true }
      : code.includes('("capture",') ? { username: 'fixture-local', password: 'fixture-local-only' } : { kind: 'login' };
  };
  assert.equal(await api.dispatch('credentialHint', common), 'login');
  const { id } = await api.dispatch('saveCredential', { ...common, focused: true, revision: 0,
    credential: { url: tab.url, username: 'fixture-local', password: 'fixture-local-only' } });
  assert.equal((await api.dispatch('fillCredential', { ...common, focused: true, id })).filledPassword, true);
  const capture = await api.dispatch('captureCredential', common);
  assert.equal(capture.url, 'http://localhost:3007/');
  assert.equal(capture.username, 'fixture-local');
  const before = calls;
  for (const url of ['http://localhost:3008/', 'https://localhost:3007/', 'http://127.0.0.1:3007/', 'http://localhost.evil.example:3007/']) {
    const { id: other } = await api.dispatch('saveCredential', { revision: api.snapshot().credentialRevision,
      credential: { url, username: 'fixture-local', password: 'fixture-other-only' } });
    await assert.rejects(api.dispatch('fillCredential', { ...common, focused: true, id: other }), /完全匹配/);
  }
  assert.equal(calls, before, 'A different local service reached the page form');
  window.isFocused = () => false;
  await assert.rejects(api.dispatch('credentialHint', common), /当前网页/);
  await assert.rejects(api.dispatch('fillCredential', { ...common, focused: true, id }), /当前网页/);
  window.isFocused = () => true;
  await assert.rejects(api.dispatch('fillCredential', { ...common, documentRevision: -1, focused: true, id }), /变化/);
  assert.ok(!JSON.stringify(api.snapshot()).includes('fixture-local-only'));
});

test('backup export/import encrypts secrets, previews and merges without overwriting', async t => {
  const {api, dir, dialog} = desktopHarness(t);
  await api.newTab();
  const tab = api.tabs().find(row => row.id === api.activeId());
  await api.navigateTab(tab,'https://accounts.mica.example/login');
  tab.view.webContents.emit('did-navigate',{},'https://accounts.mica.example/login');
  await api.dispatch('saveCredential',{tabId:tab.id,revision:0,credential:{label:'Account',url:'https://accounts.mica.example/login',username:'me',password:'{{SECRET_ckyf32mi}}'}});
  await api.dispatch('bookmark',{tabId:tab.id,url:'https://accounts.mica.example/login',title:'Login'});

  const plainPath = path.join(dir,'plain-backup.json'), encPath = path.join(dir,'encrypted-backup.json');
  dialog.savePath = plainPath;
  const plain = await api.dispatch('exportBackup',{tabId:tab.id,encrypted:false,startSettings:{layout:'compact',wallpaper:{kind:'tide'},links:[{name:'A',url:'https://a.example/'}]}});
  assert.equal(plain.encrypted,false);
  assert.equal(plain.counts.startSettings,1);
  assert.ok(!fs.readFileSync(plainPath,'utf8').includes('{{SECRET_ckyf32mi}}'));

  dialog.savePath = encPath;
  const enc = await api.dispatch('exportBackup',{tabId:tab.id,encrypted:true,passphrase:'backup-passphrase',
    startSettings:{layout:'compact',wallpaper:{kind:'tide'},links:[{name:'A',url:'https://a.example/'}]}});
  assert.equal(enc.encrypted,true);
  const encText = fs.readFileSync(encPath,'utf8');
  assert.ok(!encText.includes('{{SECRET_ckyf32mi}}') && !encText.includes('accounts.mica.example'));

  await api.dispatch('removeBookmarks',{tabId:tab.id,revision:api.snapshot().bookmarkRevision,urls:api.snapshot().bookmarks.map(b=>b.url)});
  assert.equal(api.snapshot().bookmarks.length,0);
  dialog.openPath = encPath;
  const picked = await api.dispatch('pickBackupFile',{tabId:tab.id});
  assert.equal(picked.needsPassphrase,true);
  await assert.rejects(api.dispatch('previewBackup',{tabId:tab.id,token:picked.token,passphrase:'wrong-passphrase'}),{code:'DECRYPT_FAILED'});
  const preview = await api.dispatch('previewBackup',{tabId:tab.id,token:picked.token,passphrase:'backup-passphrase'});
  assert.equal(preview.counts.credentials,1);
  const applied = await api.dispatch('applyBackup',{tabId:tab.id,token:picked.token,passphrase:'backup-passphrase',categories:['bookmarks','credentials','startSettings']});
  assert.equal(preview.counts.startSettings,1);
  assert.equal(applied.added.bookmarks,1);
  assert.equal(applied.added.credentials,0);
  assert.equal(api.snapshot().bookmarks.length,1);
  assert.ok(applied.startSettings && applied.startSettings.layout === 'compact');
  await assert.rejects(api.dispatch('applyBackup',{tabId:tab.id,token:picked.token,passphrase:'backup-passphrase'}),/过期/);

  const secret = await api.newTab(undefined,true);
  await assert.rejects(api.dispatch('exportBackup',{tabId:secret,encrypted:false}),/无痕/);
  await assert.rejects(api.dispatch('pickBackupFile',{tabId:secret}),/无痕/);
  await api.closeTab(secret);
});


test('backup receipt distinguishes disk full from an incomplete rollback without reporting success', async t => {
  const txn = mainRequire('./fs-txn.cjs');
  let rollbackFailed = false;
  t.mock.method(txn, 'commitFiles', async () => {
    throw new txn.BackupTransactionError('test failure', 'commit', { code: 'ENOSPC' }, rollbackFailed);
  });
  const { api, dir, dialog } = desktopHarness(t);
  const tabId = await api.newTab();
  dialog.openPath = path.join(dir, 'backup.json');
  fs.writeFileSync(dialog.openPath, JSON.stringify({ format: 'mica-backup-v2',
    bookmarks: [{ title: 'Test', url: 'https://backup.example/', time: Date.now() }] }));
  for (const expected of ['DISK_FULL', 'ROLLBACK_FAILED']) {
    const { token } = await api.dispatch('pickBackupFile', { tabId });
    const receipt = await api.dispatch('applyBackup', { tabId, token, categories: ['bookmarks'] });
    assert.deepEqual(receipt.errors.bookmarks, { version: 1, code: expected });
    assert.equal(receipt.added.bookmarks, 0);
    assert.equal(api.snapshot().bookmarks.length, 0);
    rollbackFailed = true;
  }
});

test('backup partial preparation reports code-only failures and a fresh explicit retry imports only missing data', async t => {
  const { VaultStore } = mainRequire('./vault.cjs');
  const encode = VaultStore.prototype.encode;
  let failVault = true;
  t.mock.method(VaultStore.prototype, 'encode', function(...args) {
    if (failVault) throw Object.assign(new Error('SECRET C:\\private'), { code: 'EACCES' });
    return encode.apply(this, args);
  });
  const { api, dialog, dir } = desktopHarness(t);
  const tabId = await api.newTab();
  const format = mainRequire('../shared/backup.cjs');
  const data = format.buildBackup({
    bookmarks: [{ title: 'Receipt', url: 'https://receipt.example.org/', time: 1798704000000 }],
    credentials: [{ id: 'receipt-credential-1', url: 'https://receipt.example.org/', username: 'fixture', password: 'fixture-password', updated: 1798704000000 }],
  }, { encrypted: true });
  dialog.openPath = path.join(dir, 'receipt.json');
  fs.writeFileSync(dialog.openPath, format.encryptBackup(data, 'synthetic-receipt-passphrase'));
  const apply = async () => api.dispatch('applyBackup', { tabId,
    token: (await api.dispatch('pickBackupFile', { tabId })).token,
    passphrase: 'synthetic-receipt-passphrase', categories: ['bookmarks', 'credentials'] });
  const partial = await apply();
  assert.equal(partial.added.bookmarks, 1);
  assert.equal(partial.added.credentials, 0);
  assert.equal(partial.skipped.credentials, 1);
  assert.deepEqual(partial.errors.credentials, { version: 1, code: 'PERMISSION_DENIED' });
  assert.doesNotMatch(JSON.stringify(partial), /SECRET|private|fixture-password/);
  assert.equal(api.snapshot().bookmarks.length, 1);
  assert.equal(api.snapshot().credentials.length, 0);
  failVault = false;
  const retried = await apply();
  assert.equal(retried.added.bookmarks, 0);
  assert.equal(retried.duplicates.bookmarks, 1);
  assert.equal(retried.added.credentials, 1);
  const repeated = await apply();
  assert.equal(repeated.added.credentials, 0);
  assert.equal(repeated.duplicates.credentials, 1);
});

test('backup script store accounting includes offline validation and storage skips', async t => {
  const { api, dialog, dir } = desktopHarness(t, { scriptStorageLimit: 1024 });
  const tabId = await api.newTab();
  const source = '// ==UserScript==\n// @name Receipt\n// @match https://receipt.example.org/*\n// @grant none\n// ==/UserScript==\n';
  const scripts = [source, source + ' '.repeat(2048), 'not a user script'].map((source, i) => ({
    id: `11111111-1111-4111-8111-${String(i).padStart(12, '0')}`, enabled: false, source,
  }));
  dialog.openPath = path.join(dir, 'script-receipt.json');
  fs.writeFileSync(dialog.openPath, JSON.stringify({ format: 'mica-backup-v2', scripts }));
  const { token, counts } = await api.dispatch('pickBackupFile', { tabId });
  assert.equal(counts.scripts, 3);
  const result = await api.dispatch('applyBackup', { tabId, token, categories: ['scripts'] });
  assert.equal(result.added.scripts, 1);
  assert.equal(result.skipped.scripts, 2);
  assert.equal(result.capacity.scripts, 1);
  assert.equal(result.duplicates.scripts, 0);
  assert.deepEqual(result.errors.scripts, { version: 1, code: 'INVALID_INPUT' });
  assert.equal(result.added.scripts + result.skipped.scripts, counts.scripts);
  assert.equal(api.snapshot().scripts.length, 1);
});

test('an incomplete backup rollback stops settings and homepage follow-up writes', async t => {
  const txn = mainRequire('./fs-txn.cjs');
  t.mock.method(txn, 'commitFiles', async () => {
    throw new txn.BackupTransactionError('SECRET', 'commit', { code: 'ENOSPC' }, true);
  });
  const { api, dialog, dir } = desktopHarness(t);
  const tabId = await api.newTab(), theme = api.snapshot().settings.theme;
  dialog.openPath = path.join(dir, 'rollback-receipt.json');
  fs.writeFileSync(dialog.openPath, JSON.stringify({ format: 'mica-backup-v2',
    bookmarks: [{ title: 'Receipt', url: 'https://receipt.example.org/', time: 1798704000000 }],
    settings: { theme: theme === 'dark' ? 'light' : 'dark' },
    startSettings: { layout: 'compact', wallpaper: { kind: 'tide' }, links: [] },
  }));
  const { token } = await api.dispatch('pickBackupFile', { tabId });
  const result = await api.dispatch('applyBackup', { tabId, token, categories: ['bookmarks', 'settings', 'startSettings'] });
  assert.equal(result.settingsRestored, false);
  assert.deepEqual(result.settingsError, { version: 1, code: 'ROLLBACK_FAILED' });
  assert.deepEqual(result.errors.startSettings, { version: 1, code: 'ROLLBACK_FAILED' });
  assert.equal(result.startSettings, null);
  assert.equal(api.snapshot().settings.theme, theme);
  assert.doesNotMatch(JSON.stringify(result), /SECRET|rollback-receipt/);
});

test('backup apply is all-or-nothing across files and a retry after clearing the fault imports once', async t => {
  const { api, dir, dialog } = desktopHarness(t);
  const local = value => JSON.parse(JSON.stringify(value));
  const home = await api.newTab();
  const tab = { tabId: home };
  const now = 1798113600000;
  await api.dispatch('bookmark', { ...tab, url: 'https://local.example/', title: 'Local' });
  const initialSnap = api.snapshot();
  const backup = {
    format: 'mica-backup-v2', version: '0.8.0', exported: now,
    bookmarks: [{ title: 'Backup A', url: 'https://backup-a.example/', time: now, folder: '导入' }],
    history: [{ title: 'Backup A', url: 'https://backup-a.example/', time: now, visits: 2 }],
    searchQueries: [{ text: '备份关键词', time: now }],
    credentials: [],
    scripts: [{ id: '11111111-1111-4111-8111-111111111111', enabled: false,
      source: '// ==UserScript==\n// @name Backup Script\n// @match https://backup-a.example/*\n// @grant none\n// ==/UserScript==\nconsole.log(1);' }],
    settings: {}, startSettings: null,
  };
  const backupPath = path.join(dir, 'incoming-backup.json');
  fs.writeFileSync(backupPath, JSON.stringify(backup));
  dialog.openPath = backupPath;
  const categories = ['bookmarks', 'history', 'searchQueries', 'scripts'];
  const pick = async () => (await api.dispatch('pickBackupFile', tab)).token;
  const pick2 = async () => {
    dialog.openPath = backupPath;
    return (await api.dispatch('pickBackupFile', tab)).token;
  };

  // Inject a real disk fault: userscripts.json is occupied by a directory, so the
  // staged transaction cannot capture it after staging the other category files.
  const scriptPath = path.join(dir, 'userscripts.json');
  fs.mkdirSync(scriptPath);
  fs.writeFileSync(path.join(scriptPath, 'blocker'), 'x');
  const before = {
    browser: fs.readFileSync(path.join(dir, 'browser.json'), 'utf8'),
    history: fs.existsSync(path.join(dir, 'history.json')) ? fs.readFileSync(path.join(dir, 'history.json'), 'utf8') : null,
    queries: fs.existsSync(path.join(dir, 'search-queries.json')) ? fs.readFileSync(path.join(dir, 'search-queries.json'), 'utf8') : null,
  };
  const failed = await api.dispatch('applyBackup', { ...tab, token: await pick(), categories });
  for (const key of categories) {
    assert.equal(failed.added[key], 0, `${key} must not be reported as imported`);
    assert.ok(failed.skipped[key] >= 1, `${key} is reported as skipped`);
    assert.deepEqual(failed.errors[key], { version: 1, code: 'SAVE_FAILED' });
  }
  assert.equal(failed.added.bookmarks + failed.added.history + failed.added.searchQueries + failed.added.scripts, 0);
  const afterFail = api.snapshot();
  assert.deepEqual(afterFail.bookmarks, initialSnap.bookmarks);
  assert.equal(afterFail.bookmarkRevision, initialSnap.bookmarkRevision);
  assert.equal(afterFail.historyRevision, initialSnap.historyRevision);
  assert.equal(afterFail.searchQueryRevision, initialSnap.searchQueryRevision);
  assert.equal(afterFail.scripts.length, 0);
  assert.equal(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8'), before.browser, 'browser.json rolled back/unchanged');
  for (const [kind, snapshot] of [['history.json', before.history], ['search-queries.json', before.queries]]) {
    const target = path.join(dir, kind);
    if (snapshot === null) assert.equal(fs.existsSync(target), false, `${kind} was not created by the failed transaction`);
    else assert.equal(fs.readFileSync(target, 'utf8'), snapshot, `${kind} unchanged`);
  }
  assert.deepEqual(fs.readdirSync(dir).filter(name => /\.(txn|restore)$/.test(name)), [], 'no transaction leftovers after failure');

  // Clear the fault and retry the same backup: each category imports once.
  fs.rmSync(scriptPath, { recursive: true, force: true });
  const applied = await api.dispatch('applyBackup', { ...tab, token: await pick2(), categories });
  assert.deepEqual(categories.map(key => applied.added[key]), [1, 1, 1, 1]);
  assert.deepEqual(Object.keys(applied.errors), []);
  const done = api.snapshot();
  assert.deepEqual(local(done.bookmarks).map(row => row.url), ['https://local.example/', 'https://backup-a.example/']);
  assert.ok(done.history.some(row => row.url === 'https://backup-a.example/'));
  assert.ok(done.searchQueries.some(row => row.text === '备份关键词'));
  assert.equal(done.scripts.length, 1);
  // Persisted files match the in-memory snapshot, as a cold start would read them.
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8')).bookmarks, local(done.bookmarks));
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'history.json'), 'utf8')), local(done.history));
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'search-queries.json'), 'utf8')), local(done.searchQueries));
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'userscripts.json'), 'utf8'))[0].id, backup.scripts[0].id);
  assert.deepEqual(fs.readdirSync(dir).filter(name => /\.(txn|restore)$/.test(name)), []);

  // Retrying the same file again adds nothing (duplicates only) and does not bump revisions.
  const again = await api.dispatch('applyBackup', { ...tab, token: await pick2(), categories });
  for (const key of categories) {
    assert.equal(again.added[key], 0, `${key} is not duplicated on retry`);
    assert.ok(again.duplicates[key] >= 1);
  }
  assert.equal(api.snapshot().bookmarkRevision, done.bookmarkRevision);
  assert.deepEqual(api.snapshot().bookmarks, done.bookmarks);
  assert.deepEqual(api.snapshot().scripts, done.scripts);
});

test('new and last-closed home tabs do not allocate an uninitialized native page', async (t) => {
  const h = desktopHarness(t);
  const home = await h.api.newTab();
  assert.equal(h.createdViews(), 0);
  assert.equal(h.api.tabs()[0].view, null);
  h.api.closeTab(home);
  assert.equal(h.createdViews(), 0);
  assert.equal(h.api.tabs().length, 1);
  const tab = h.api.tabs()[0];
  await h.api.navigateTab(tab, 'https://lifecycle.mica.example/');
  assert.equal(h.createdViews(), 1, 'first real navigation creates exactly one view');
  const view = tab.view;
  await h.api.navigateTab(tab, 'mica://newtab');
  assert.equal(view.webContents.getURL(), 'about:blank');
  assert.equal(tab.visible, false);
  await h.api.navigateTab(tab, 'https://lifecycle.mica.example/again');
  assert.equal(tab.view, view, 'subsequent navigation reuses the existing page');
  h.api.closeTab(tab.id);
  assert.equal(view.webContents.closed, true);
  assert.equal(h.api.tabs()[0].view, null, 'replacement home remains lazy');
});

test('restored home and duplicate HTTP tabs retain identity and only activate a page on selection', async (t) => {
  const h = desktopHarness(t);
  const ids = Array.from({ length: 3 }, () => require('node:crypto').randomUUID());
  const saved = { schemaVersion: 2, activeId: ids[2], tabs: [
    { id: ids[0], url: 'https://lifecycle.mica.example/', title: 'First' },
    { id: ids[1], url: 'https://lifecycle.mica.example/', title: 'Duplicate' },
    { id: ids[2], url: 'mica://newtab', title: '新标签页' },
  ] };
  fs.writeFileSync(path.join(h.dir, 'session.json'), JSON.stringify(saved));
  await h.api.initializeTabs();
  assert.equal(h.createdViews(), 0);
  assert.equal(h.api.activeId(), ids[2]);
  assert.deepEqual(Array.from(h.api.tabs(), ({ id, url, title }) => ({ id, url, title })), saved.tabs);
  h.api.switchTab(ids[1]);
  assert.equal(h.createdViews(), 1);
  assert.equal(h.api.tabs()[0].view, null);
  assert.equal(h.api.tabs()[1].view.webContents.getURL(), saved.tabs[1].url);
  assert.equal(h.api.activeId(), ids[1]);
});

test('opening a 41st tab cannot silently discard the active tab on restart', async (t) => {
  const h = desktopHarness(t);
  for (let index = 0; index < 40; index++) await h.api.newTab();
  const active = h.api.activeId();
  const file = path.join(h.dir, 'session.json');
  const saved = fs.readFileSync(file, 'utf8');
  assert.equal(JSON.parse(saved).activeId, active);
  await assert.rejects(h.api.newTab('https://lifecycle.mica.example/overflow'), /40/);
  assert.equal(h.api.tabs().length, 40);
  assert.equal(h.api.activeId(), active);
  assert.equal(h.createdViews(), 0);
  assert.equal(fs.readFileSync(file, 'utf8'), saved);
  h.api.closeTab(active);
  assert.notEqual(await h.api.newTab(), active);
  assert.equal(h.api.tabs().length, 40);
});

test('a popup settling after window teardown cannot overwrite the last saved session', async (t) => {
  const h = desktopHarness(t);
  const home = await h.api.newTab();
  const popup = h.api.newTab('https://lifecycle.mica.example/pending');
  const file = path.join(h.dir, 'session.json');
  // Window close persists the current tabs, then closed drops the in-memory views.
  h.api.saveSessionState();
  const saved = fs.readFileSync(file, 'utf8');
  h.api.setWindow(null);
  h.api.tabs().length = 0;
  const id = await popup;
  h.api.saveSessionState();
  assert.deepEqual(JSON.parse(saved).tabs.map(tab => tab.id), [home, id]);
  assert.equal(fs.readFileSync(file, 'utf8'), saved);
  await assert.rejects(h.api.newTab(), /退出/);
});

test('second instance queues a safe URL until tabs are restored and focuses the owning window', async (t) => {
  const h = desktopHarness(t);
  await h.api.newTab();
  const selected = h.api.activeId();
  h.window.minimized = true;
  h.app.emit('second-instance', {}, ['Mica.exe', '--', 'https://external.mica.example/', 'javascript:alert(1)']);
  assert.equal(h.window.minimized, false);
  assert.equal(h.window.shown, 1);
  assert.equal(h.window.focused, 1);
  assert.equal(h.api.tabs().length, 1);
  assert.equal(h.api.activeId(), selected);
  h.api.readyForExternalLinks();
  assert.equal(h.api.tabs().length, 2);
  assert.equal(h.api.tabs()[1].url, 'https://external.mica.example/');
  assert.equal(h.api.tabs()[1].isPrivate, false);
  h.api.readyForExternalLinks();
  assert.equal(h.api.tabs().length, 2, 'queued URL is consumed only once');
});

test('warm external links never replace existing tabs or inherit the private session', async t => {
  const h = desktopHarness(t);
  await h.api.newTab('https://private.example/', true);
  const selected = h.api.activeId();
  h.api.readyForExternalLinks();
  h.app.emit('second-instance', {}, ['Mica.exe', '--', 'http://localhost:8080/', '--dev']);
  assert.equal(h.api.tabs().length, 2);
  assert.equal(h.api.tabs()[0].id, selected);
  assert.equal(h.api.tabs()[0].isPrivate, true);
  assert.equal(h.api.tabs()[1].url, 'http://localhost:8080/');
  assert.equal(h.api.tabs()[1].isPrivate, false);
});

test('non-owning second process exits without initializing or persisting a profile', async (t) => {
  const h = desktopHarness(t, { ownsProfile: false });
  assert.equal(h.app.quitCalls, 1);
  await h.startup();
  let prevented = false;
  h.app.emit('before-quit', { preventDefault() { prevented = true; } });
  assert.equal(prevented, false);
  assert.equal(h.app.pathReads, 0);
  assert.equal(h.createdViews(), 0);
  assert.deepEqual(fs.readdirSync(h.dir), []);
});

test('closing the last private page returns to the last regular tab and waits for current bounds', async (t) => {
  const { api } = desktopHarness(t);
  const a = await api.newTab('https://one.example/');
  const b = await api.newTab('https://two.example/');
  assert.equal(await api.dispatch('switchTab', { id: a }), null);
  const viewport = () => ({ tabId: api.activeId(), viewportRevision: api.snapshot().viewportRevision,
    visible: true, x: 10, y: 20, width: 360, height: 480 });
  const stale = viewport();
  const page = api.tabs()[0];
  await api.dispatch('viewport', stale);
  assert.equal(page.visible, true);
  const secret = await api.newTab(undefined, true);
  const privateViewport = viewport();
  api.closeTab(secret);
  assert.equal(api.activeId(), a, 'not the adjacent regular tab');
  assert.equal(page.visible, false);
  await api.dispatch('viewport', privateViewport);
  await api.dispatch('viewport', stale);
  assert.equal(page.visible, false, 'no A -> private -> A stale viewport');
  await api.dispatch('viewport', viewport());
  assert.equal(page.visible, true);
  await api.dispatch('viewport', { ...viewport(), visible: false });
  api.closeTab(b);
  assert.equal(page.visible, false, 'a background close must not uncover a panel');
  assert.equal(await api.cleanup(), true);
});

test('menu quit waits for all rotations without opening a lazy page, even on repeated quit', async (t) => {
  const h = desktopHarness(t);
  const { api, app, sessions } = h;
  const normal = await api.newTab();
  const first = await api.newTab(undefined, true);
  const old = Promise.withResolvers(), current = Promise.withResolvers();
  sessions[0].clearData = () => old.promise;
  api.closeTab(first);
  await api.newTab('https://private.example/', true);
  const wc = api.tabs()[1].view.webContents;
  sessions[1].closeAllConnections = () => current.promise;
  Object.assign(api.tabs()[0], { restored: true, url: 'https://lazy.example/' });
  let prevented = 0;
  const event = { preventDefault() { prevented++; } };
  app.emit('before-quit', event);
  app.emit('before-quit', event);
  assert.equal(prevented, 2);
  assert.equal(wc.closed, true);
  assert.equal(api.activeId(), normal);
  assert.equal(api.tabs()[0].view, null);
  assert.equal(api.tabs().length, 1);
  assert.deepEqual(sessions[1].calls, ['data', 'auth']);
  await assert.rejects(api.newTab(undefined, true), /退出/);
  current.resolve();
  await api.cleanup();
  assert.equal(app.quitCalls, 0, 'the older wipe is still pending');
  old.resolve();
  await api.shutdown();
  assert.equal(app.quitCalls, 1);
  assert.deepEqual(sessions[0].calls, ['auth', 'connections']);
  assert.doesNotMatch(fs.readFileSync(path.join(h.dir, 'session.json'), 'utf8'), /private\.example/);
});

test('window-first quit waits for a retired group and one throwing cleanup does not skip the rest', async (t) => {
  const errors = [];
  const { api, app, sessions } = desktopHarness(t, { logger: { error: message => errors.push(message) } });
  await api.newTab();
  const id = await api.newTab(undefined, true);
  const pending = Promise.withResolvers();
  sessions[0].clearData = () => { throw new Error('fixture'); };
  sessions[0].closeAllConnections = () => pending.promise;
  api.closeTab(id);
  api.setWindow(null);
  api.tabs().length = 0;
  app.emit('before-quit', { preventDefault() {} });
  assert.deepEqual(sessions[0].calls, ['auth']);
  assert.equal(app.quitCalls, 0);
  pending.resolve();
  assert.equal(await api.cleanup(), false);
  await api.shutdown();
  assert.deepEqual(errors, ['MICA_PRIVATE_CLEANUP_FAILED']);
  assert.equal(app.quitCalls, 1);
});

test('a hung private cleanup has a five-second quit bound and does not invent a normal tab', async (t) => {
  const errors = [];
  let deadline;
  const { api, app, sessions, dir } = desktopHarness(t, {
    logger: { error: message => errors.push(message) },
    timers: { setTimeout(run, ms) { deadline = { run, ms }; return deadline; }, clearTimeout() {} },
  });
  await api.newTab(undefined, true);
  sessions[0].clearAuthCache = () => new Promise(() => {});
  app.emit('before-quit', { preventDefault() {} });
  assert.equal(deadline.ms, 5000);
  assert.equal(api.tabs().length, 0);
  assert.equal(app.quitCalls, 0);
  deadline.run();
  await api.shutdown();
  assert.equal(app.quitCalls, 1);
  assert.deepEqual(errors, ['MICA_PRIVATE_CLEANUP_TIMEOUT']);
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'session.json'), 'utf8')).tabs, []);
});

test('pinning and same-group moves persist without switching or loading a lazy tab', async t => {
  const { api, dir, createdViews } = desktopHarness(t);
  const a = await api.newTab(), b = await api.newTab(), c = await api.newTab(), d = await api.newTab();
  const ids = () => Array.from(api.tabs(), tab => tab.id);
  const saved = () => JSON.parse(fs.readFileSync(path.join(dir, 'session.json'), 'utf8'));
  const revision = api.snapshot().viewportRevision;
  await api.dispatch('setTabPinned', { id: c, pinned: true });
  await api.dispatch('setTabPinned', { id: b, pinned: true });
  assert.deepEqual(ids(), [c,b,a,d]);
  await api.dispatch('moveTab', { id:c, targetId:b });
  await api.dispatch('moveTab', { id:d, targetId:a });
  assert.deepEqual(ids(), [b,c,d,a]);
  await assert.rejects(api.dispatch('setTabPinned', { id:b, pinned:'true' }));
  for (const targetId of [b, a, 'unknown']) await assert.rejects(api.dispatch('moveTab', { id:a, targetId }));
  await api.dispatch('setTabPinned', { id:b, pinned:false });
  assert.deepEqual(ids(), [c,b,d,a]);
  assert.deepEqual(saved().tabs.map(t=>t.id), ids());
  assert.deepEqual(saved().tabs.map(t=>!!t.pinned), [true,false,false,false]);
  assert.equal(saved().activeId, d);
  assert.equal(api.snapshot().viewportRevision, revision);
  assert.equal(createdViews(), 0);
  const secret = await api.newTab(undefined, true);
  await assert.rejects(api.dispatch('setTabPinned', { id:secret, pinned:true }), /无痕/);
  assert.equal(saved().tabs.length,4);
  api.closeTab(secret);
  await api.initializeTabs();
  assert.deepEqual(ids(), [c,b,d,a]);
  assert.equal(api.tabs()[0].pinned,true);
  assert.equal(api.activeId(),d);
});

test('reopen uses fresh IDs, keeps its entry on failed attempts and omits private and home pages', async t => {
  const {api,dir} = desktopHarness(t);
  const home = await api.newTab();
  const page = await api.newTab('https://closed.example/read');
  await api.dispatch('setTabPinned',{id:page,pinned:true});
  const wc = api.tabs()[0].view.webContents;
  api.closeTab(page);
  assert.ok(wc.closed);
  assert.doesNotMatch(fs.readFileSync(path.join(dir,'session.json'),'utf8'),/closed\.example/);
  assert.doesNotMatch(JSON.stringify(api.snapshot()),/closed\.example/);
  assert.equal(api.snapshot().canReopen,true);
  const secret = await api.newTab('https://private.example/',true);
  assert.equal(api.snapshot().canReopen,false);
  await assert.rejects(api.dispatch('reopenTab',{tabId:secret}),/无痕/);
  api.closeTab(secret);
  while (api.tabs().length<40) await api.newTab();
  await assert.rejects(api.dispatch('reopenTab',{tabId:api.activeId()}),/40/);
  api.closeTab(api.activeId());
  await assert.rejects(api.dispatch('reopenTab',{tabId:home}),/切换/);
  const restored = await api.dispatch('reopenTab',{tabId:api.activeId()});
  assert.notEqual(restored,page);
  assert.equal(api.activeId(),restored);
  assert.equal(api.tabs()[0].id,restored);
  assert.equal(api.tabs()[0].pinned,true);
  assert.equal(api.tabs()[0].view.webContents.url,'https://closed.example/read');
  assert.notEqual(api.tabs()[0].view.webContents,wc);
  api.closeTab(home);
  assert.equal(api.snapshot().canReopen,false);
});

test('reopen is LIFO and bounded, and deleting history prunes the corresponding closed URLs', async t => {
  const {api} = desktopHarness(t);
  const home = await api.newTab();
  for (let i=0; i<12; i++) {
    const id = await api.newTab(`https://normal.example/${i}`);
    const tab = api.tabs().find(t=>t.id===id);
    tab.view.webContents.emit('did-navigate',{},tab.url);
    api.closeTab(id);
  }
  await api.dispatch('removeHistory',{revision:api.snapshot().historyRevision, indices:[1]});
  for (const i of [11,9,8,7,6,5,4,3,2]) {
    const id = await api.dispatch('reopenTab',{tabId:api.activeId()});
    assert.equal(api.tabs().find(t=>t.id===id).url,`https://normal.example/${i}`);
  }
  assert.equal(api.snapshot().canReopen,false);
  api.closeTab(api.activeId());
  assert.equal(api.snapshot().canReopen,true);
  await api.dispatch('clearHistory',{revision:api.snapshot().historyRevision});
  api.switchTab(home);
  await assert.rejects(api.dispatch('reopenTab',{tabId:home}),/没有/);
});

function pageFor(api) {
  const snapshot = api.snapshot();
  const tab = snapshot.tabs.find(t=>t.id===snapshot.activeId);
  return {tabId:tab.id,expectedUrl:tab.url,documentRevision:tab.documentRevision,viewportRevision:snapshot.viewportRevision};
}
test('find filters late results; stale, reloaded and private documents cannot copy a different link', async t => {
  const {api,window,clipboard} = desktopHarness(t);
  const id = await api.newTab('https://find.example/');
  const wc = api.tabs()[0].view.webContents;
  const events = [];
  window.webContents.on('sent',(_,e)=>{ if(e.type==='findResult') events.push(e); });
  const payload = {...pageFor(api),direction:'start',token:'q-1',query:'unsaved-search'};
  await api.dispatch('copyLink',{...payload,url:'https://wrong.example/'});
  assert.equal(clipboard.text,'https://find.example/');
  for (const bad of [{query:''},{query:'x'.repeat(201)},{direction:'next'},{token:'!'}, {expectedUrl:'https://changed.example/'}])
    await assert.rejects(api.dispatch('findInPage',{...payload,...bad}));
  await api.dispatch('findInPage', payload);
  assert.doesNotMatch(JSON.stringify(api.snapshot()), /unsaved-search/);
  await api.dispatch('findInPage', {...payload, token:'q-2'});
  await api.dispatch('stopFind', payload);
  const result = requestId => wc.emit('found-in-page', {}, {requestId,finalUpdate:true,matches:4,activeMatchOrdinal:2});
  result(1); result(2);
  assert.deepEqual(events,[{type:'findResult',tabId:id,token:'q-2',active:2,total:4}]);
  await api.dispatch('findInPage',{...payload,token:'q-2',direction:'previous'});
  assert.equal(wc.options.forward,false);
  wc.emit('did-start-navigation',{isMainFrame:true,isSameDocument:false});
  result(3);
  assert.equal(wc.lastStop,'clearSelection');
  assert.equal(events.length,1);
  await assert.rejects(api.dispatch('copyLink',payload), /变化/);
  const old = pageFor(api);
  await api.dispatch('findInPage', {...payload,...old});
  const secret = await api.newTab('https://find.example/secret',true);
  assert.equal(wc.query,'');
  assert.equal(await api.dispatch('stopFind', {...old,token:payload.token}), null);
  await assert.rejects(api.dispatch('copyLink',pageFor(api)),/无痕/);
  api.closeTab(secret);
  await assert.rejects(api.dispatch('setSiteZoom',{...old,zoom:120}), /变化/);
  assert.equal(clipboard.text,'https://find.example/');
});

test('page tools reject stale documents, private pages and arbitrary wallpaper targets', async t => {
  const {api} = desktopHarness(t);
  const source = 'https://public.example.org/story';
  await api.newTab(source + '?key=not-forwarded#top');
  const original = pageFor(api);
  const payload = {...original, operation:'start', target:'en', mode:'bilingual', scope:'page'};
  const wc = api.tabs()[0].view.webContents;
  wc.executeJavaScriptInIsolatedWorld = async () => ({title:'demo',paragraphs:['article'],truncated:false});
  assert.equal((await api.dispatch('readArticle',payload)).title,'demo');
  await assert.rejects(api.dispatch('pickWallpaper',payload),/普通起始页/);
  await assert.rejects(api.dispatch('translatePage',payload),/确认/);
  assert.equal((await api.dispatch('translatePage',{...payload,operation:'status'})).status,'idle');
  assert.equal(api.tabs().length,1);
  assert.equal(api.activeId(),original.tabId);
  await api.newTab(source);
  api.switchTab(original.tabId);
  for (const action of ['readArticle','translatePage','setSiteMedia','clearSiteData']) await assert.rejects(api.dispatch(action,payload),/变化/);
  await api.newTab(source, true);
  for (const action of ['readArticle','translatePage','setSiteMedia','clearSiteData'])
    await assert.rejects(api.dispatch(action,{...payload,...pageFor(api)}),/无痕/);
  assert.equal(api.tabs().length,3);
});

test('native page shortcuts are scoped to the active view and never zoom the chrome', async t => {
  const {api,window} = desktopHarness(t);
  const a = await api.newTab('https://first.example/');
  const first = api.tabs()[0].view.webContents;
  const b = await api.newTab('https://second.example/');
  const current = api.tabs()[1].view.webContents;
  const commands = [];
  window.webContents.on('sent',(_,data)=>{ if(data.type==='ui') commands.push(data.command); });
  function press(wc,key,extra={}) {
    let prevented = false;
    wc.emit('before-input-event',{preventDefault(){ prevented = true; }}, {type:'keyDown',control:true,key,...extra});
    return prevented;
  }
  assert.equal(press(first,'f'),false);
  assert.equal(press(current,'f',{isComposing:true}),false);
  assert.equal(press(current,'f'),true);
  assert.deepEqual(commands,['find']);
  assert.equal(press(current,'+',{shift:true}),true);
  assert.equal(current.getZoomFactor(),1.1);
  assert.equal(first.getZoomFactor(),1);
  assert.equal(window.webContents.getZoomFactor(),1);
  press(current,'0');
  assert.equal(current.getZoomFactor(),1);
  api.closeTab(b);
  press(first,'T',{shift:true,isAutoRepeat:true});
  assert.equal(api.activeId(),a);
  press(first,'T',{shift:true});
  assert.equal(api.tabs().length,2);
  assert.equal(api.tabs()[1].url,'https://second.example/');
  assert.deepEqual(commands,['find','showTab']);
});

test('zoom uses exact hostname across views, isolated private groups and a bounded ordinary file', async t => {
  const {api,dir} = desktopHarness(t);
  const url = 'https://reading.example:8080/path';
  await api.newTab(url);
  await api.newTab('https://cdn.reading.example/');
  await api.newTab('http://reading.example/book');
  const set = zoom=>api.dispatch('setSiteZoom',{...pageFor(api),zoom});
  for (const invalid of [null,'110',210,49,57]) await assert.rejects(set(invalid));
  await set(130);
  const read = () => JSON.parse(fs.readFileSync(path.join(dir,'site-zoom.json'),'utf8'));
  assert.deepEqual(read(),[['reading.example',130]]);
  assert.deepEqual(Array.from(api.tabs(), t=>t.view.webContents.getZoomFactor()), [1.3,1,1.3]);
  const secret = await api.newTab(url,true);
  assert.equal(api.snapshot().tabs.at(-1).zoom,100);
  await set(80);
  assert.equal(api.snapshot().tabs.at(-1).zoom,80);
  assert.equal(api.tabs()[0].view.webContents.getZoomFactor(),1.3);
  assert.deepEqual(read(),[['reading.example',130]]);
  api.closeTab(secret);
  const again = await api.newTab(url,true);
  assert.equal(api.snapshot().tabs.at(-1).zoom,100);
  api.closeTab(again);
  await set(100);
  assert.deepEqual(read(),[]);
  const {SiteZoom} = require('../desktop/page-tools.cjs');
  const zoom = new SiteZoom([['reading.example',130],['bad.example',55],['http://x.example',100],null]);
  assert.equal(zoom.get(url),130);
  assert.equal(zoom.get('https://bad.example'),100);
  assert.throws(()=>zoom.update(url,140,()=>{throw Error('write failed');}));
  assert.equal(zoom.get(url),130);
  for(let i=1;i<=200;i++) zoom.update(`https://reading${i}.example/`,150);
  assert.equal(zoom.get(url),100);
  assert.equal(zoom.sites.size,200);
});

test('download shutdown is idempotent, pauses queued work and rejects new or resumed jobs', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-shutdown-test-'));
  let requests = 0;
  const manager = new DownloadManager({
    directory: path.join(dir, 'files'), statePath: path.join(dir, 'downloads.json'), emit() {},
    fetcher(_url, { signal }) {
      requests++;
      return new Promise((_resolve, reject) => {
        if (signal.aborted) reject(signal.reason);
        else signal.addEventListener('abort', () => reject(signal.reason), { once: true });
      });
    },
  });
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const ids = [];
  for (let i = 0; i < 5; i++) ids.push(await manager.add(`https://downloads.mica.example/${i}`));
  assert.equal(requests, 3);
  assert.equal(manager.running.size, 3);
  const first = manager.shutdown();
  assert.equal(first, manager.shutdown());
  assert.equal(manager.items.every(item => item.status === 'paused'), true);
  await assert.rejects(manager.add('https://downloads.mica.example/late'), /退出/);
  await assert.rejects(manager.action(ids[4], 'resume'), /退出/);
  await first;
  assert.equal(manager.running.size, 0);
  assert.equal(requests, 3, 'queued tasks never start during shutdown');
  const saved = JSON.parse(fs.readFileSync(path.join(dir, 'downloads.json'), 'utf8'));
  assert.equal(saved.length, 5);
  assert.equal(saved.every(item => item.status === 'paused'), true);
  const restarted = new DownloadManager({ directory: path.join(dir, 'files'), statePath: path.join(dir, 'downloads.json'), emit() {}, fetcher() { throw new Error('unexpected request'); } });
  assert.equal(restarted.snapshot().every(item => item.status === 'paused'), true);
  await restarted.shutdown();
});

test('desktop settings validate custom search templates and download caps before saving', async t => {
  const { api, dir } = desktopHarness(t);
  assert.equal(api.snapshot().settings.bookmarkBar, true);
  await api.dispatch('settings', { bookmarkBar: false });
  await api.dispatch('settings', { bookmarkBar: 'true' });
  assert.equal(api.snapshot().settings.bookmarkBar, false);
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8')).settings.bookmarkBar, false);
  await assert.rejects(api.dispatch('settings', { searchEngine: 'custom' }), /搜索模板/);
  for (const searchTemplate of [
    'javascript:%s', 'https://%s.example/', 'https://search.example/?q=plain',
    'https://search.example/?q=%s&r=%s', 'https://user:pass@search.example/?q=%s',
  ])
    await assert.rejects(api.dispatch('settings', { searchTemplate }), undefined, searchTemplate);
  assert.equal(api.snapshot().settings.searchTemplate, '');
  await api.dispatch('settings', { searchTemplate: '  https://search.mica.example/find?q=%s  ' });
  assert.equal(api.snapshot().settings.searchTemplate, 'https://search.mica.example/find?q=%s');
  assert.equal(api.snapshot().settings.searchEngine, 'bing');
  await api.dispatch('settings', { searchEngine: 'custom' });
  assert.equal(api.snapshot().settings.searchEngine, 'custom');
  await assert.rejects(api.dispatch('settings', { searchTemplate: '' }), /自定义搜索需要有效的搜索模板/);
  assert.equal(api.snapshot().settings.searchEngine, 'custom');
  assert.equal(api.snapshot().settings.searchTemplate, 'https://search.mica.example/find?q=%s');
  for (const downloadLimit of [-1, 100, 300, '128', null, 16385, 128.5])
    await assert.rejects(api.dispatch('settings', { downloadLimit }), /无效的下载限速/, String(downloadLimit));
  await api.dispatch('settings', { downloadLimit: 1024 });
  assert.equal(api.snapshot().settings.downloadLimit, 1024);
  const saved = JSON.parse(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8'));
  assert.equal(saved.settings.searchTemplate, 'https://search.mica.example/find?q=%s');
  assert.equal(saved.settings.searchEngine, 'custom');
  assert.equal(saved.settings.downloadLimit, 1024);
  await api.dispatch('settings', { searchEngine: 'bing', searchTemplate: '' });
  assert.equal(api.snapshot().settings.searchEngine, 'bing');
  assert.equal(api.snapshot().settings.searchTemplate, '');
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8')).settings.searchTemplate, '');
});
