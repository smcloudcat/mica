const viewers = new WeakMap();

// Only Chromium constructs the source document. Never load its HTML as a regular
// page or share the browser UI preload, even when a site redirects the request.
async function showPageSource(owner, page, checkPage) {
  const { BrowserWindow, Menu } = require('electron');
  const url = new URL(page.getURL());
  if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) throw new Error('Invalid source');
  // Chromium drops the fragment from view-source URLs. The original page binding still includes it.
  url.hash = '';
  const address = 'view-source:' + url.href;
  const previous = viewers.get(page);
  if (previous && !previous.isDestroyed()) {
    if (previous.webContents.getURL() === address) {
      if (previous.isMinimized()) previous.restore();
      previous.focus();
      return;
    }
    previous.destroy();
  }
  const win = new BrowserWindow({
    show: false, width: 1080, height: 760, minWidth: 380, minHeight: 300,
    title: `网页源代码 · ${url.host} · Mica`,
    webPreferences: {
      session: page.session, sandbox: true, contextIsolation: true, nodeIntegration: false,
      javascript: false, devTools: false, webSecurity: true, spellcheck: false,
    },
  });
  viewers.set(page, win);
  const wc = win.webContents;
  const close = () => { if (!win.isDestroyed()) win.destroy(); };
  const onNavigation = details => { if (details.isMainFrame && !details.isSameDocument) close(); };
  const block = event => event.preventDefault();
  win.setMenu(null);
  owner.once('closed', close);
  page.once('destroyed', close);
  page.on('did-start-navigation', onNavigation);
  win.once('closed', () => {
    owner.removeListener('closed', close);
    page.removeListener('destroyed', close);
    page.removeListener('did-start-navigation', onNavigation);
    if (viewers.get(page) === win) viewers.delete(page);
  });
  wc.setWindowOpenHandler(() => ({ action: 'deny' }));
  wc.on('page-title-updated', block);
  wc.on('will-navigate', block);
  wc.on('will-frame-navigate', block);
  wc.on('will-redirect', block);
  wc.on('context-menu', (_event, params) => {
    Menu.buildFromTemplate([
      { label: '复制', enabled: !!params.editFlags?.canCopy, click: () => wc.copy() },
      { label: '全选', click: () => wc.selectAll() },
    ]).popup({ window: win });
  });
  wc.on('before-input-event', (event, input) => {
    if (input.type !== 'keyDown' || input.isComposing || input.alt) return;
    const key = input.key.toLowerCase();
    const modifier = input.control || input.meta;
    if (key === 'escape' || (modifier && key === 'w')) {
      event.preventDefault();
      win.close();
    } else if (modifier && ['a', 'c'].includes(key)) {
      event.preventDefault();
      if (key === 'a') wc.selectAll();
      else wc.copy();
    }
  });
  try {
    await win.loadURL(address);
    checkPage();
    if (win.isDestroyed() || wc.getURL() !== address) throw new Error('Source changed');
    win.show();
    if (!win.isVisible()) win.showInactive();
  } catch (error) {
    close();
    throw error;
  }
}

module.exports = { showPageSource };
