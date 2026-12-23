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
function desktopHarness(t, { ownsProfile = true, timers = { setTimeout, clearTimeout }, logger = console } = {}) {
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
  const sessions = [];
  const session = {
    fromPartition() {
      const calls = [];
      const group = Object.assign(new EventEmitter(), {
        calls, isPersistent: () => false, setPermissionCheckHandler() {}, setPermissionRequestHandler() {},
        webRequest: { onBeforeRequest() {} }, setProxy() {},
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
      if (name === 'electron') return { app, session, WebContentsView: FakeView,
        nativeTheme: { shouldUseDarkColors: false }, ipcMain: { handle() {} } };
      return mainRequire(name);
    },
    __dirname: path.dirname(mainFile), Buffer, TextDecoder, URL, console: logger,
    process: { argv: ['node', 'test'], env: {}, pid: process.pid, platform: 'win32' },
    ...timers,
  };
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(mainFile, 'utf8') + `\nglobalThis.lifecycle = {
    newTab, closeTab, switchTab, navigateTab, initializeTabs, saveSessionState, dispatch, snapshot,
    cleanup() { return lastPrivateCleanup; }, shutdown() { return shutdownPromise; },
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
  return { api: context.lifecycle, app, window, dir, sessions, createdViews: () => createdViews, startup: () => startup() };
}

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
