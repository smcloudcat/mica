// Runs only inside --feature-test, using the intercepted in-memory feature document.
const assert = require('node:assert/strict');
const { BrowserWindow, dialog, Menu } = require('electron');

async function run({ wc, owner, dispatch, snapshot, eventAfter }) {
  const url = new URL(wc.getURL());
  url.hash = '';
  const address = 'view-source:' + url.href;
  const loadFailures = [];
  const loadEvents = [];
  const originalLoad = BrowserWindow.prototype.loadURL;
  BrowserWindow.prototype.loadURL = function (...args) {
    if (args[0] === address) for (const name of ['dom-ready', 'did-finish-load', 'did-stop-loading', 'did-fail-load', 'will-navigate', 'will-frame-navigate']) {
      this.webContents.once(name, () => loadEvents.push(name));
    }
    const result = originalLoad.apply(this, args);
    if (args[0] === address) result.then(() => loadEvents.push('resolved'), error => loadFailures.push({ code: error.code, errno: error.errno }));
    return result;
  };
  const findViewer = () => BrowserWindow.getAllWindows().find(win => win.webContents.getURL() === address);
  const press = (contents, key, flags = {}) => {
    let prevented = false;
    contents.emit('before-input-event', { preventDefault() { prevented = true; } }, { type: 'keyDown', key, ...flags });
    assert.equal(prevented, true, `Shortcut ${key} not consumed`);
  };
  const menu = () => {
    const original = Menu.prototype.popup;
    let result;
    try {
      Menu.prototype.popup = function () { result = this; };
      wc.emit('context-menu', {}, { pageURL: wc.getURL(), x: 18, y: 32, frame: wc.mainFrame });
    } finally { Menu.prototype.popup = original; }
    return label => {
      const item = result.items.find(item => item.label === label);
      assert.ok(item?.enabled, `Missing menu item: ${label}`);
      return item;
    };
  };
  async function viewer() {
    const deadline = Date.now() + 8000;
    while (Date.now() < deadline) {
      const win = findViewer();
      if (win?.isVisible()) return win;
      await new Promise(resolve => setTimeout(resolve, 40));
    }
    throw new Error('Source window did not open: ' + JSON.stringify({ loadFailures, loadEvents,
      windows: BrowserWindow.getAllWindows().map(win => ({ visible: win.isVisible(),
        source: win.webContents.getURL() === address, loading: win.webContents.isLoading(),
        protocol: win.webContents.getURL().split(':')[0], minimized: win.isMinimized(), bounds: win.getBounds() })) }));
  }
  const originalDialog = dialog.showMessageBox;
  const before = snapshot();
  try {
    await wc.executeJavaScript("document.querySelector('h1').textContent = 'DOM change only'");
    menu()('查看网页源代码').click();
    const win = await viewer();
    const source = win.webContents;
    const prefs = source.getLastWebPreferences();
    assert.ok(prefs.sandbox && prefs.contextIsolation && !prefs.javascript && !prefs.nodeIntegration && !prefs.preload);
    assert.equal(source.session, wc.session);
    assert.ok(!win.getTitle().includes(url.search));
    assert.equal(snapshot().settings.developerMode, false);
    assert.equal(snapshot().historyRevision, before.historyRevision);
    assert.equal(snapshot().tabs.length, before.tabs.length);
    let matches = 0;
    source.on('found-in-page', (_event, result) => { matches = result.matches; });
    await eventAfter(source, 'found-in-page', () => source.findInPage('Local fixture'));
    assert.ok(matches > 0, 'Expected original response rather than changed DOM');
    await eventAfter(win, 'closed', () => press(source, 'Escape'));
    press(wc, 'u', { control: true });
    const second = await viewer();
    assert.notEqual(second, win);
    await eventAfter(second, 'closed', () => press(second.webContents, 'w', { control: true }));
    let confirmations = 0;
    dialog.showMessageBox = async (parent, options) => {
      assert.equal(parent, owner);
      assert.equal(options.defaultId, 0);
      assert.equal(options.cancelId, 0);
      return { response: confirmations++ === 0 ? 0 : 1 };
    };
    press(wc, 'F12');
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(confirmations, 1);
    assert.equal(snapshot().settings.developerMode, false);
    assert.equal(wc.isDevToolsOpened(), false);
    await eventAfter(wc, 'devtools-opened', () => menu()('开启开发者模式并检查…').click());
    assert.equal(snapshot().settings.developerMode, true);
    assert.equal(owner.webContents.isDevToolsOpened(), false);
    menu()('检查元素');
    await eventAfter(wc, 'devtools-closed', () => wc.closeDevTools());
    await eventAfter(wc, 'devtools-opened', () => press(owner.webContents, 'I', { control: true, shift: true }));
    assert.equal(confirmations, 2);
    await eventAfter(wc, 'devtools-closed', () => { void dispatch('settings', { developerMode: false }); });
    console.log('MICA_PAGE_TOOLS_OK source=chromium menu=inspect shortcuts=Ctrl+U,F12,Ctrl+Shift+I confirmation=cancel,accept');
  } finally {
    BrowserWindow.prototype.loadURL = originalLoad;
    dialog.showMessageBox = originalDialog;
    findViewer()?.destroy();
  }
}

module.exports = { run };
