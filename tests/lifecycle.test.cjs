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
    send(channel, data) { this.emit('sent', channel, data); }
    isLoadingMainFrame() { return false; }
    getZoomFactor() { return this.factor ?? 1; }
    setZoomFactor(factor) { this.factor = factor; }
    findInPage(query, options) { this.query = query; this.options = options; return this.request = (this.request || 0) + 1; }
    stopFindInPage(action) { this.lastStop = action; this.query = ''; }
    stop() {}
    closeDevTools() {}
    close() { this.closed = true; }
    loadURL(url) { this.url = url; return Promise.resolve(); }
    executeJavaScript(code) { return Promise.resolve(this.jsHook ? this.jsHook(code) : null); }
  }
  class FakeView {
    constructor() { createdViews++; this.webContents = new FakeContents(); }
    setBackgroundColor() {}
    setBounds() {}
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
      if (name === 'electron') return { app, session, clipboard, dialog, shell, safeStorage, WebContentsView: FakeView,
        nativeTheme: { shouldUseDarkColors: false }, ipcMain: { handle() {}, on() {} } };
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
    setBackgroundColor() {},
  };
  context.lifecycle.setWindow(window);
  return { api: context.lifecycle, app, window, dir, sessions, clipboard, dialog, shell, safeStorage, createdViews: () => createdViews, startup: () => startup() };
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
  await api.closeTab(secret);
  if (api.activeId() !== tab.id) await api.switchTab(tab.id);

  tab.view.webContents.jsHook = code => code.includes('__micaCredentialForm.fill')
    ? { filledUser: true, filledPassword: true, hasPasswordField: true }
    : code.includes('__micaCredentialForm.capture')
      ? { username: 'captured', password: 'captured-pw' }
      : 'ready';
  const common = { tabId:tab.id, viewportRevision:api.snapshot().viewportRevision, documentRevision:tab.documentRevision ?? 0, expectedUrl:tab.url };
  const filled = await api.dispatch('fillCredential',{...common,id:saved.id});
  assert.equal(filled.filledPassword,true);
  const captured = await api.dispatch('captureCredential',common);
  assert.equal(captured.username,'captured');
  await assert.rejects(api.dispatch('fillCredential',{...common,expectedUrl:'https://wrong.example/' ,id:saved.id}),/变化|加载/);

  await api.dispatch('removeCredential',{tabId:tab.id,revision:api.snapshot().credentialRevision,id:saved.id});
  assert.equal(api.snapshot().credentials.length,0);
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
  await assert.rejects(api.dispatch('previewBackup',{tabId:tab.id,token:picked.token,passphrase:'wrong-passphrase'}),/口令|损坏/);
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
    assert.equal(failed.errors[key], '未能写入本机存储');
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
  const payload = {...original, source, target:'en'};
  const wc = api.tabs()[0].view.webContents;
  wc.executeJavaScriptInIsolatedWorld = async () => ({title:'demo',paragraphs:['article'],truncated:false});
  assert.equal((await api.dispatch('readArticle',payload)).title,'demo');
  await assert.rejects(api.dispatch('pickWallpaper',payload),/普通起始页/);
  await assert.rejects(api.dispatch('translatePage',{...payload,source:'https://elsewhere.example.org/'}),/确认/);
  const translated = await api.dispatch('translatePage',payload);
  assert.equal(translated,api.activeId());
  assert.equal(api.tabs().length,2);
  const url = new URL(api.tabs()[1].url);
  assert.equal(url.hostname,'translate.google.com');
  assert.equal(url.searchParams.get('u'),source);
  assert.doesNotMatch(url.href,/not-forwarded|#top/);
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
