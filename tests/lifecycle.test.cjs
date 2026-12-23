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
function desktopHarness(t, { ownsProfile = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-lifecycle-unit-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  let startup, createdViews = 0;
  const app = new EventEmitter();
  app.pathReads = 0;
  app.quitCalls = 0;
  app.requestSingleInstanceLock = () => ownsProfile;
  app.quit = () => { app.quitCalls++; };
  app.getPath = () => { app.pathReads++; return dir; };
  app.getVersion = () => '0.2.1';
  app.whenReady = () => ({ then(fn) { startup = fn; } });
  class FakeContents extends EventEmitter {
    constructor() { super(); this.url = ''; this.closed = false; }
    setWindowOpenHandler() {}
    isDestroyed() { return this.closed; }
    getURL() { return this.url; }
    getTitle() { return 'Lifecycle fixture'; }
    send() {}
    stop() {}
    closeDevTools() {}
    close() { this.closed = true; }
    loadURL(url) { this.url = url; return Promise.resolve(); }
  }
  class FakeView {
    constructor() { createdViews++; this.webContents = new FakeContents(); }
    setBackgroundColor() {}
    setBounds() {}
  }
  const context = {
    require(name) {
      if (name === 'electron') return { app, WebContentsView: FakeView,
        nativeTheme: { shouldUseDarkColors: false }, ipcMain: { handle() {} } };
      return mainRequire(name);
    },
    __dirname: path.dirname(mainFile), Buffer, TextDecoder, URL, console,
    process: { argv: ['node', 'test'], env: {}, pid: process.pid, platform: 'win32' },
    setTimeout, clearTimeout,
  };
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(mainFile, 'utf8') + `\nglobalThis.lifecycle = {
    newTab, closeTab, switchTab, navigateTab, initializeTabs, saveSessionState,
    tabs() { return state.tabs; }, activeId() { return state.activeId; },
    setWindow(window) { mainWindow = window; },
  };`, context);
  const window = {
    webContents: new FakeContents(), minimized: false, shown: 0, focused: 0,
    isDestroyed() { return false; }, isMinimized() { return this.minimized; },
    restore() { this.minimized = false; }, show() { this.shown++; }, focus() { this.focused++; },
    contentView: { addChildView() {}, removeChildView() {} },
  };
  context.lifecycle.setWindow(window);
  return { api: context.lifecycle, app, window, dir, createdViews: () => createdViews, startup: () => startup() };
}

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

test('second instance restores the owning window without opening its command-line URL', async (t) => {
  const h = desktopHarness(t);
  await h.api.newTab();
  const selected = h.api.activeId();
  h.window.minimized = true;
  h.app.emit('second-instance', {}, ['Mica.exe', 'https://ignored.mica.example/']);
  assert.equal(h.window.minimized, false);
  assert.equal(h.window.shown, 1);
  assert.equal(h.window.focused, 1);
  assert.equal(h.api.tabs().length, 1);
  assert.equal(h.api.activeId(), selected);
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
